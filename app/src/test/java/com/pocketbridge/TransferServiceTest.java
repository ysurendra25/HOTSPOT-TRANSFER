package com.pocketbridge;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowService;

import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * TransferService: what each start intent does, Cancel while a send is stuck
 * on the network, Android 15's onTimeout, and resuming a job after the
 * process was killed. No device: the receiver is a local socket that accepts
 * and never answers, so the job is "running" until it is stopped.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TransferServiceTest {
    private Application app;
    private ServerSocket silent;
    private final List<Socket> accepted = new CopyOnWriteArrayList<>();
    private final List<TransferStatus.Snapshot> seen = new CopyOnWriteArrayList<>();
    private final TransferStatus.Listener listener = seen::add;

    @Before public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        TransferService.resetForTest();
        TransferStatus.reset();
        //noinspection ResultOfMethodCallIgnored
        TransferService.queueFile(app).delete();
        silent = new ServerSocket(0);
        Thread acceptor = new Thread(() -> {
            try { while (true) accepted.add(silent.accept()); } catch (Exception closed) { /* test over */ }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        TransferStatus.addListener(listener);
    }

    @After public void tearDown() throws Exception {
        TransferStatus.reset();
        silent.close();
        for (Socket socket : accepted) socket.close();
        TransferService.resetForTest();
    }

    private TransferJob stuckSend(String id) {
        TransferJob job = TransferJob.send(id, TransferJob.TO_LAPTOP, "the laptop",
                "http://127.0.0.1:" + silent.getLocalPort(), null, "token");
        job.items.add(new TransferJob.Item("content://com.example.docs/document/1", "", "movie.mkv", 5_000_000_000L, 1));
        return job;
    }

    private TransferStatus.Snapshot waitFor(String jobId, String state) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < until) {
            for (TransferStatus.Snapshot snapshot : seen) {
                if (snapshot.jobId.equals(jobId) && snapshot.state.equals(state)) return snapshot;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("job " + jobId + " never reached " + state + "; saw " + states());
    }

    private String states() {
        List<String> out = new ArrayList<>();
        for (TransferStatus.Snapshot snapshot : seen) out.add(snapshot.jobId + ":" + snapshot.state);
        return out.toString();
    }

    private void waitForConnection() throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (accepted.isEmpty() && System.nanoTime() < until) Thread.sleep(10);
        assertFalse("the service never reached the receiver", accepted.isEmpty());
    }

    // ------------------------------------------------------------ intents

    @Test public void intentsAreParsedStrictly() {
        TransferJob job = stuckSend("abc");
        TransferService.Command send = TransferService.parse(TransferService.sendIntent(app, job));
        assertNotNull(send);
        assertEquals(TransferService.ACTION_SEND, send.action);
        assertEquals("abc", send.job.id);
        assertEquals(TransferJob.QUEUED, send.job.state);

        TransferJob download = TransferJob.download("d1", "http://192.168.43.2:7070/files/a.mkv?t=x", "a.mkv", 100);
        Intent downloadIntent = TransferService.sendIntent(app, download);
        assertEquals(TransferService.ACTION_DOWNLOAD, downloadIntent.getAction());
        assertEquals(TransferService.ACTION_DOWNLOAD, TransferService.parse(downloadIntent).action);

        // A send job under the download action, a broken job, an unknown action: ignored.
        assertNull(TransferService.parse(new Intent(TransferService.ACTION_DOWNLOAD).putExtra(TransferService.EXTRA_JOB, job.encode())));
        assertNull(TransferService.parse(new Intent(TransferService.ACTION_SEND).putExtra(TransferService.EXTRA_JOB, "{")));
        TransferJob noItems = TransferJob.send("x", TransferJob.TO_LAPTOP, "", "http://h:1", null, null);
        assertNull(TransferService.parse(new Intent(TransferService.ACTION_SEND).putExtra(TransferService.EXTRA_JOB, noItems.encode())));
        assertNull(TransferService.parse(new Intent("com.pocketbridge.transfer.OTHER")));

        TransferService.Command cancel = TransferService.parse(TransferService.cancelIntent(app, "abc"));
        assertEquals(TransferService.ACTION_CANCEL, cancel.action);
        assertEquals("abc", cancel.jobId);
        assertNull(TransferService.parse(TransferService.resumeIntent(app, null)).jobId);
        // Android restarting the sticky service after a kill: resume.
        assertEquals(TransferService.ACTION_RESUME, TransferService.parse(null).action);
    }

    @Test public void aSendRunsInTheForegroundAsDataSyncAndCancelStopsIt() throws Exception {
        ServiceController<TransferService> controller = Robolectric.buildService(TransferService.class).create();
        TransferService service = controller.get();
        TransferJob job = stuckSend("job1");
        service.onStartCommand(TransferService.sendIntent(app, job), 0, 1);
        waitFor("job1", TransferJob.RUNNING);
        waitForConnection();

        ShadowService shadow = Shadows.shadowOf(service);
        assertTrue(shadow.isLastForegroundNotificationAttached());
        assertEquals(TransferService.NOTIFICATION_ID, shadow.getLastForegroundNotificationId());
        assertNotNull(shadow.getLastForegroundNotification());
        // The progress notification (same id as the foreground one) has a Cancel action.
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        Notification progress = Shadows.shadowOf(manager).getNotification(TransferService.NOTIFICATION_ID);
        assertNotNull(progress);
        boolean hadCancel = false;
        if (progress.actions != null) {
            for (Notification.Action action : progress.actions) hadCancel |= "Cancel".contentEquals(action.title);
        }
        assertTrue("a Cancel action on the transfer notification", hadCancel);

        // Cancel, as the notification action or the dialog sends it.
        service.onStartCommand(TransferService.cancelIntent(app, "job1"), 0, 2);
        TransferStatus.Snapshot cancelled = waitFor("job1", TransferJob.CANCELLED);
        assertTrue(cancelled.message, cancelled.message.contains("continue where they stopped"));
        TransferJob saved = new TransferQueue(TransferService.queueFile(app)).get("job1");
        assertEquals(TransferJob.CANCELLED, saved.state);


        // Resume puts the cancelled job back in the queue: the same job (done files kept).
        TransferService.resetForTest();
        service = Robolectric.buildService(TransferService.class).create().get();
        seen.clear();
        service.onStartCommand(TransferService.resumeIntent(app, "job1"), 0, 3);
        waitFor("job1", TransferJob.RUNNING);
        service.onStartCommand(TransferService.cancelIntent(app, null), 0, 4);
        waitFor("job1", TransferJob.CANCELLED);
    }

    @Test public void cancellingAQueuedJobDropsItBeforeItStarts() throws Exception {
        TransferService service = Robolectric.buildService(TransferService.class).create().get();
        service.onStartCommand(TransferService.sendIntent(app, stuckSend("first")), 0, 1);
        waitFor("first", TransferJob.RUNNING);
        service.onStartCommand(TransferService.sendIntent(app, stuckSend("second")), 0, 2);
        service.onStartCommand(TransferService.cancelIntent(app, "second"), 0, 3);
        waitFor("second", TransferJob.CANCELLED);
        assertEquals(TransferJob.RUNNING, TransferService.queue(app).get("first").state);
        service.onStartCommand(TransferService.cancelIntent(app, "first"), 0, 4);
        waitFor("first", TransferJob.CANCELLED);
        for (TransferStatus.Snapshot snapshot : seen) {
            assertFalse("second must never run", snapshot.jobId.equals("second") && snapshot.state.equals(TransferJob.RUNNING));
        }
    }

    @Test public void android15TimeoutPausesCleanlyAndTheJobResumesNextTime() throws Exception {
        ServiceController<TransferService> controller = Robolectric.buildService(TransferService.class).create();
        TransferService service = controller.get();
        service.onStartCommand(TransferService.sendIntent(app, stuckSend("long")), 0, 1);
        waitFor("long", TransferJob.RUNNING);
        waitForConnection();

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        TransferStatus.Snapshot paused = waitFor("long", TransferJob.PAUSED);
        assertEquals(TransferService.TIME_LIMIT_MESSAGE, paused.message);
        ShadowService shadow = Shadows.shadowOf(service);
        assertTrue(shadow.isStoppedBySelf());
        assertTrue(shadow.isForegroundStopped());
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        assertNotNull(Shadows.shadowOf(manager).getNotification(TransferService.PAUSED_NOTIFICATION_ID));

        // A new process (or the app opening) finds it paused and starts the service again.
        TransferService.resetForTest();
        TransferJob reloaded = TransferService.queue(app).get("long");
        assertEquals(TransferJob.PAUSED, reloaded.state);
        Shadows.shadowOf(app).clearStartedServices();
        assertTrue(TransferService.resumePending(app));
        Intent restart = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(restart);
        assertEquals(TransferService.ACTION_RESUME, restart.getAction());
        assertNull(restart.getStringExtra(TransferService.EXTRA_JOB_ID));

        TransferService again = Robolectric.buildService(TransferService.class).create().get();
        seen.clear();
        again.onStartCommand(restart, 0, 1);
        waitFor("long", TransferJob.RUNNING);
        again.onStartCommand(TransferService.cancelIntent(app, "long"), 0, 2);
        waitFor("long", TransferJob.CANCELLED);
    }

    @Test public void aJobRunningWhenTheProcessDiedIsResumedByTheStickyRestart() throws Exception {
        // Saved by a process that was then killed mid-send.
        TransferQueue before = new TransferQueue(TransferService.queueFile(app));
        before.put(stuckSend("killed"));
        assertEquals("killed", before.takeNext().id);
        TransferService.resetForTest();

        TransferService service = Robolectric.buildService(TransferService.class).create().get();
        // Android restarts a START_STICKY service with a null intent.
        assertEquals(android.app.Service.START_STICKY, service.onStartCommand(null, 0, 1));
        waitFor("killed", TransferJob.RUNNING);
        service.onStartCommand(TransferService.cancelIntent(app, "killed"), 0, 2);
        waitFor("killed", TransferJob.CANCELLED);
    }

    @Test public void theManifestDeclaresADataSyncService() throws Exception {
        android.content.pm.ServiceInfo info = app.getPackageManager().getServiceInfo(
                new android.content.ComponentName(app, TransferService.class), 0);
        assertFalse(info.exported);
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.getForegroundServiceType());
    }

    @Test public void nothingToDoStopsTheService() {
        TransferService service = Robolectric.buildService(TransferService.class).create().get();
        service.onStartCommand(TransferService.resumeIntent(app, null), 0, 1);
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
        assertFalse(TransferService.resumePending(app));
    }

    @Test public void progressTextShowsPercentSizeAndSpeed() {
        assertEquals("50% · 50.0 MB of 100.0 MB · 12.5 MB/s", TransferService.progressText(50_000_000, 100_000_000, 12_500_000));
        assertEquals("1.50 GB · 0.0 MB/s", TransferService.progressText(1_500_000_000L, -1, 0));
    }
}
