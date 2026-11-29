package com.pocketbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import androidx.core.app.ServiceCompat;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs sends (ChunkedUploader: picked files and folders to the laptop helper
 * or the other phone, or copies into this phone's inbox for Edge) and laptop
 * downloads (RangedDownloader through LaptopFileTransfer) in a foreground
 * service of type dataSync, so a long transfer keeps going when the activity
 * is closed. One job runs at a time, from {@link TransferQueue}.
 *
 * <p>Progress: an ongoing notification (percent, MB/s, Cancel) and
 * {@link TransferStatus} for the activity.
 *
 * <p>Stopping: Cancel stops the job (what arrived stays on the receiver, so
 * sending the same files again resumes). Android 15 limits dataSync services to
 * 6 hours a day; {@link #onTimeout(int, int)} then pauses the job and stops the
 * service at once. A paused job (time limit, or the process killed) resumes the
 * next time the app opens ({@link #resumePending}) or when Android restarts the
 * sticky service, from where it stopped: finished files are marked done in the
 * saved queue, the receiver reports which ranges it is missing, and a download
 * continues from its .part manifest.
 */
public final class TransferService extends Service {
    static final String ACTION_SEND = "com.pocketbridge.transfer.SEND";
    static final String ACTION_DOWNLOAD = "com.pocketbridge.transfer.DOWNLOAD";
    static final String ACTION_CANCEL = "com.pocketbridge.transfer.CANCEL";
    static final String ACTION_RESUME = "com.pocketbridge.transfer.RESUME";
    static final String EXTRA_JOB = "job";
    static final String EXTRA_JOB_ID = "job_id";

    static final String CHANNEL_ID = "pocketbridge_transfers";
    static final int NOTIFICATION_ID = 7301;
    static final int PAUSED_NOTIFICATION_ID = 7302;

    static final String TIME_LIMIT_MESSAGE = "Paused: Android allows background transfers about 6 hours a day. "
            + "Open PocketBridge to continue where it stopped.";

    /** What one start intent asks for; parsed apart from the service so it can be tested. */
    static final class Command {
        final String action;
        final TransferJob job;
        final String jobId;
        Command(String action, TransferJob job, String jobId) { this.action = action; this.job = job; this.jobId = jobId; }
    }

    /**
     * SEND and DOWNLOAD need a valid job; CANCEL and RESUME take an optional job
     * id (none = all). A null intent is Android restarting the sticky service:
     * resume. Anything else is null (ignored).
     */
    static Command parse(Intent intent) {
        if (intent == null) return new Command(ACTION_RESUME, null, null);
        String action = intent.getAction();
        if (ACTION_SEND.equals(action) || ACTION_DOWNLOAD.equals(action)) {
            TransferJob job = TransferJob.parse(intent.getStringExtra(EXTRA_JOB));
            if (job == null || !job.valid()) return null;
            if (ACTION_SEND.equals(action) != job.isSend()) return null;
            job.state = TransferJob.QUEUED;
            job.message = "";
            return new Command(action, job, job.id);
        }
        if (ACTION_CANCEL.equals(action) || ACTION_RESUME.equals(action)) {
            return new Command(action, null, intent.getStringExtra(EXTRA_JOB_ID));
        }
        return null;
    }

    static Intent sendIntent(Context context, TransferJob job) {
        return new Intent(context, TransferService.class).setAction(job.isSend() ? ACTION_SEND : ACTION_DOWNLOAD)
                .putExtra(EXTRA_JOB, job.encode());
    }

    static Intent cancelIntent(Context context, String jobId) {
        return new Intent(context, TransferService.class).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB_ID, jobId);
    }

    static Intent resumeIntent(Context context, String jobId) {
        return new Intent(context, TransferService.class).setAction(ACTION_RESUME).putExtra(EXTRA_JOB_ID, jobId);
    }

    static File queueFile(Context context) { return new File(new File(context.getFilesDir(), "transfers"), "queue.json"); }

    private static TransferQueue sharedQueue;

    /** One queue per process: the service and the activity see the same jobs. */
    static synchronized TransferQueue queue(Context context) {
        if (sharedQueue == null) sharedQueue = new TransferQueue(queueFile(context.getApplicationContext()));
        return sharedQueue;
    }

    /** Tests only: forget the in-memory queue so the next call reloads the file (a new process). */
    static synchronized void resetForTest() { sharedQueue = null; }

    /** Starts the service when a paused job is waiting (the app was opened). True when it did. */
    static boolean resumePending(Context context) {
        TransferQueue queue = queue(context);
        if (!queue.hasPaused() && !queue.hasQueued()) return false;
        try {
            Intent intent = resumeIntent(context, null);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
            return true;
        } catch (RuntimeException notAllowed) {
            return false;
        }
    }

    // ---------------------------------------------------------------- service

    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "PocketBridge-transfer");
        thread.setDaemon(true);
        return thread;
    });
    private TransferQueue queue;
    private NotificationManager notifications;
    private volatile Running current;
    private volatile boolean looping;
    private volatile boolean foreground;

    /** The job on the worker thread and what stops it. */
    private static final class Running {
        final TransferJob job;
        volatile ChunkedUploader uploader;
        volatile RangedDownloader downloader;
        /** null, CANCELLED or PAUSED: why it was stopped. */
        volatile String stopAs;
        volatile String stopMessage = "";
        Running(TransferJob job) { this.job = job; }
        boolean stopped() { return stopAs != null; }
        /** The first reason wins: a Cancel is not turned into a pause by the service stopping. */
        synchronized void stop(String as, String message) {
            if (stopAs == null) {
                stopMessage = message == null ? "" : message;
                stopAs = as;
            }
            ChunkedUploader up = uploader;
            if (up != null) up.stop();
            RangedDownloader down = downloader;
            if (down != null) down.stop();
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        queue = queue(this);
        notifications = getSystemService(NotificationManager.class);
        if (notifications != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Transfers", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Progress of files sent to or downloaded from the laptop and the other phone.");
            notifications.createNotificationChannel(channel);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Command command = parse(intent);
        if (command != null) handle(command);
        // A Cancel comes through startService (the notification action, the app),
        // never startForegroundService: with nothing left to run it just stops.
        if (command != null && ACTION_CANCEL.equals(command.action) && !foreground) {
            if (current == null && !queue.hasQueued()) stopSelf();
            return START_NOT_STICKY;
        }
        // Every start must reach startForeground (Android kills a started-foreground
        // service that does not), even one that ends up with nothing to do.
        if (!goForeground()) {
            queue.markActive(null, TransferJob.PAUSED, "Android did not allow the transfer to run in the background now. "
                    + "Open PocketBridge to continue where it stopped.");
            postPaused(TIME_LIMIT_MESSAGE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (queue.hasQueued()) startLoop();
        else if (current == null) finish();
        return START_STICKY;
    }

    /** Applies one command to the queue (and the running job). */
    void handle(Command command) {
        switch (command.action) {
            case ACTION_SEND:
            case ACTION_DOWNLOAD:
                Running running = current;
                if (running != null && running.job.id.equals(command.job.id)) break; // already running
                command.job.adoptProgress(queue.get(command.job.id));
                queue.put(command.job);
                publish(command.job, 0, command.job.totalBytes(), 0);
                break;
            case ACTION_CANCEL: {
                Running now = current;
                if (now != null && (command.jobId == null || now.job.id.equals(command.jobId))) {
                    now.stop(TransferJob.CANCELLED, "Cancelled. Send the same files again to continue where they stopped.");
                }
                // Queued jobs that never started are dropped; a paused one is cancelled too.
                for (TransferJob job : queue.all()) {
                    if (command.jobId != null && !job.id.equals(command.jobId)) continue;
                    if (now != null && job == now.job) continue;
                    if (job.active() || TransferJob.PAUSED.equals(job.state)) {
                        job.state = TransferJob.CANCELLED;
                        job.message = "Cancelled.";
                        publish(job, job.doneBytes(), job.totalBytes(), 0);
                        queue.update(job);
                    }
                }
                if (notifications != null) notifications.cancel(PAUSED_NOTIFICATION_ID);
                break;
            }
            case ACTION_RESUME:
                queue.requeue(command.jobId, command.jobId != null);
                if (notifications != null) notifications.cancel(PAUSED_NOTIFICATION_ID);
                break;
            default:
                break;
        }
    }

    private boolean goForeground() {
        if (foreground) return true;
        Notification notification = progressNotification(null, 0, -1, 0);
        try {
            int type = Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
            foreground = true;
            return true;
        } catch (RuntimeException notAllowed) {
            // ForegroundServiceStartNotAllowedException (12+), including Android 15's
            // dataSync time limit being used up for today.
            return false;
        }
    }

    private void startLoop() {
        if (looping) return;
        looping = true;
        worker.execute(this::loop);
    }

    private void loop() {
        try {
            TransferJob job;
            while ((job = queue.takeNext()) != null) {
                Running running = new Running(job);
                current = running;
                // Cancelled between being taken from the queue and becoming current.
                if (TransferJob.CANCELLED.equals(job.state)) running.stop(TransferJob.CANCELLED, job.message);
                run(running);
                current = null;
            }
        } finally {
            looping = false;
            if (queue.hasQueued()) startLoop();
            else finish();
        }
    }

    private void finish() {
        if (current != null || queue.hasQueued()) return;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        foreground = false;
        stopSelf();
    }

    /**
     * Android 15+: the dataSync time for today is used up. The service must stop
     * within seconds; the job is paused (not failed) so it resumes later.
     */
    @Override public void onTimeout(int startId, int fgsType) {
        pauseForTimeLimit();
    }

    /** Android 14 calls this form (shortService only); handled the same way. */
    @Override public void onTimeout(int startId) {
        pauseForTimeLimit();
    }

    void pauseForTimeLimit() {
        Running running = current;
        if (running != null) running.stop(TransferJob.PAUSED, TIME_LIMIT_MESSAGE);
        queue.markActive(null, TransferJob.PAUSED, TIME_LIMIT_MESSAGE);
        postPaused(TIME_LIMIT_MESSAGE);
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        foreground = false;
        stopSelf();
    }

    @Override public void onDestroy() {
        Running running = current;
        if (running != null) {
            running.stop(TransferJob.PAUSED, "Stopped. It continues where it stopped when PocketBridge opens.");
        }
        queue.markActive(null, TransferJob.PAUSED, "Stopped. It continues where it stopped when PocketBridge opens.");
        worker.shutdown();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- jobs

    private void run(Running running) {
        TransferJob job = running.job;
        Meter meter = new Meter(job);
        try {
            if (running.stopped()) throw new java.io.InterruptedIOException("stopped");
            publish(job, job.doneBytes(), job.totalBytes(), 0);
            if (job.isDownload()) download(running, meter);
            else if (TransferJob.TO_INBOX.equals(job.target)) keepOnPhone(running, meter);
            else send(running, meter);
            if (running.stopped()) throw new java.io.InterruptedIOException("stopped");
            job.state = TransferJob.DONE;
            if (job.message.isEmpty()) job.message = meter.summary();
        } catch (Exception error) {
            if (running.stopped()) {
                job.state = running.stopAs;
                job.message = running.stopMessage;
            } else {
                job.state = TransferJob.FAILED;
                job.message = error.getMessage() == null ? "The transfer stopped." : error.getMessage();
            }
        }
        if (job.finished()) releaseGrants(job);
        queue.update(job);
        publish(job, job.isDownload() ? meter.done : job.doneBytes(), job.totalBytes(), meter.rate());
        if (TransferJob.PAUSED.equals(job.state)) postPaused(job.message);
        else postResult(job);
    }

    /** Laptop or other phone: probe, batches of small files, then each big file. */
    private void send(Running running, Meter meter) throws Exception {
        TransferJob job = running.job;
        ChunkedUploader uploader = new ChunkedUploader(job.base, job.code.isEmpty() ? null : job.code,
                job.token.isEmpty() ? null : job.token);
        running.uploader = uploader;
        if (running.stopped()) uploader.stop();
        boolean resumable = uploader.probe();
        if (!resumable && !job.phonePeer()) {
            // An older helper has no upload route: keep the old way.
            keepOnPhone(running, meter);
            job.message = "The laptop helper is an older version. The files are in this phone's shared inbox for Edge instead; "
                    + "update the helper for direct sending.";
            return;
        }
        for (TransferJob.Item item : job.items) if (!item.done) UriSources.describe(this, item);
        queue.save();
        meter.total = job.totalBytes();
        meter.base = job.doneBytes();
        for (TransferJob.Step step : job.plan(resumable)) {
            if (running.stopped()) return;
            long before = job.doneBytes();
            if (step.batch) {
                List<ChunkedUploader.Source> sources = new ArrayList<>();
                for (int index : step.items) sources.add(UriSources.source(this, job.items.get(index)));
                uploader.uploadBatchSources(sources, step.paths, (done, length) -> meter.at(before + Math.min(done, length)));
            } else {
                TransferJob.Item item = job.items.get(step.items.get(0));
                ChunkedUploader.Source source = UriSources.source(this, item);
                ChunkedUploader.Progress progress = (done, total) -> meter.at(before + done);
                if (!resumable) uploader.uploadLegacy(source, progress); // older phone: no folders
                else uploader.send(source, item.relPath.isEmpty() ? "" : step.paths.get(0), progress, job.phonePeer());
            }
            for (int index : step.items) job.items.get(index).done = true;
            queue.save();
            meter.at(job.doneBytes());
        }
        String files = job.items.size() == 1 ? "1 file" : job.items.size() + " files";
        String sent = job.folder.isEmpty() ? "Sent " + files : "Sent folder " + job.folder + " (" + files + ")";
        job.message = String.format(Locale.ROOT, "%s to %s (%.1f MB/s).", sent, job.label, meter.rate() / 1e6);
        ChatStore.append(this, job.message, "phone");
    }

    /** Copies into this phone's received/ inbox for Edge, folders kept. */
    private void keepOnPhone(Running running, Meter meter) throws Exception {
        TransferJob job = running.job;
        for (TransferJob.Item item : job.items) if (!item.done) UriSources.describe(this, item);
        meter.total = job.totalBytes();
        meter.base = job.doneBytes();
        boolean eachInChat = job.items.size() <= 20;
        for (TransferJob.Item item : job.items) {
            if (item.done) continue;
            if (running.stopped()) return;
            long before = job.doneBytes();
            String id = UriSources.copyToInbox(this, Uri.parse(item.uri), item.relPath, item.name, item.size,
                    (done, total) -> meter.at(before + done), running::stopped);
            if (eachInChat) ChatStore.appendFile(this, item.name, id, Math.max(0, item.size), "phone");
            item.done = true;
            queue.save();
            meter.at(job.doneBytes());
        }
        if (!eachInChat) {
            ChatStore.append(this, "Shared " + job.title() + ". Open Received files in Edge.", "phone");
        }
        job.message = "Ready in the shared inbox for Edge: " + job.title() + ".";
    }

    private void download(Running running, Meter meter) throws Exception {
        TransferJob job = running.job;
        String name = LaptopFileTransfer.safeName(job.name);
        meter.total = Math.max(0, job.size);
        File received = LaptopFileTransfer.download(this, job.url, new File(getFilesDir(), "received"), job.name, job.size,
                (done, total) -> { if (total > 0) meter.total = total; meter.at(done); },
                downloader -> { running.downloader = downloader; if (running.stopped()) downloader.stop(); });
        long bytes = received.length();
        ChatStore.appendFile(this, name, received.getName(), bytes, "laptop");
        String mime = MediaTypeClassifier.mimeType(job.name, null);
        DownloadPublisher.Notifier notifier = new DownloadPublisher.Notifier(this, name);
        try {
            Uri saved = DownloadPublisher.publish(this, received, job.name, mime, notifier.stage("Saving"));
            notifier.done(saved, mime);
            job.message = "Saved to Downloads and added to Share chat.";
        } catch (Exception notPublished) {
            String why = notPublished.getMessage() == null ? "storage error" : notPublished.getMessage();
            notifier.failed(why);
            job.message = "Saved in Share chat, but not in Downloads: " + why;
        }
    }

    private void releaseGrants(TransferJob job) {
        java.util.Set<String> inUse = queue.grantsInUse();
        for (String grant : job.grants) {
            if (inUse.contains(grant)) continue;
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(grant), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException notHeld) { /* the grant was never persisted */ }
        }
    }

    // ---------------------------------------------------------------- progress

    /** Bytes done and MB/s for one run of a job (bytes resumed from earlier runs do not count as speed). */
    private final class Meter {
        final TransferJob job;
        final long startedAt = SystemClock.elapsedRealtime();
        volatile long base;
        volatile long total;
        volatile long done;
        long lastUi;
        Meter(TransferJob job) { this.job = job; this.total = job.totalBytes(); this.base = job.doneBytes(); this.done = base; }

        synchronized void at(long value) {
            done = value;
            long now = SystemClock.elapsedRealtime();
            if (now - lastUi < 1000 && (total <= 0 || value < total)) return;
            lastUi = now;
            publish(job, value, total, rate());
        }

        double rate() {
            double seconds = Math.max(0.001, (SystemClock.elapsedRealtime() - startedAt) / 1000.0);
            return Math.max(0, done - base) / seconds;
        }

        String summary() { return String.format(Locale.ROOT, "Done (%.1f MB/s).", rate() / 1e6); }
    }

    private void publish(TransferJob job, long done, long total, double rate) {
        TransferStatus.publish(new TransferStatus.Snapshot(job, done, total, rate));
        if (notifications != null && foreground && TransferJob.RUNNING.equals(job.state)) {
            notifications.notify(NOTIFICATION_ID, progressNotification(job, done, total, rate));
        }
    }

    static String progressText(long done, long total, double bytesPerSecond) {
        String speed = String.format(Locale.ROOT, "%.1f MB/s", bytesPerSecond / 1e6);
        if (total <= 0) return mb(done) + " · " + speed;
        int percent = (int) Math.min(100, done * 100 / total);
        return percent + "% · " + mb(done) + " of " + mb(total) + " · " + speed;
    }

    private static String mb(long bytes) {
        if (bytes >= 1_000_000_000L) return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    private Notification progressNotification(TransferJob job, long done, long total, double rate) {
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(job != null && job.isDownload() ? android.R.drawable.stat_sys_download : android.R.drawable.stat_sys_upload)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp());
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (job == null) {
            builder.setContentTitle("Preparing transfer…").setProgress(0, 0, true);
        } else {
            String title = job.isDownload() ? "Downloading " + job.name : "Sending " + job.title() + " to " + job.label;
            int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
            builder.setContentTitle(title)
                    .setContentText(progressText(done, total, rate))
                    .setProgress(100, percent, total <= 0);
            PendingIntent cancel = PendingIntent.getService(this, 1, cancelIntent(this, job.id),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null, "Cancel", cancel).build());
        }
        return builder.build();
    }

    private PendingIntent openApp() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void postPaused(String message) {
        if (notifications == null) return;
        notifications.notify(PAUSED_NOTIFICATION_ID, new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Transfer paused")
                .setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build());
    }

    private void postResult(TransferJob job) {
        if (notifications == null || TransferJob.CANCELLED.equals(job.state)) return;
        boolean ok = TransferJob.DONE.equals(job.state);
        // A download's own "Saved to Downloads" notification already says it.
        if (ok && job.isDownload()) return;
        notifications.notify(PAUSED_NOTIFICATION_ID + 1 + Math.abs(job.id.hashCode() % 1000), new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(ok ? android.R.drawable.stat_sys_upload_done : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? "Transfer finished" : "Transfer stopped")
                .setContentText(job.message)
                .setStyle(new Notification.BigTextStyle().bigText(job.message))
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build());
    }
}
