package com.pocketbridge;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What TransferService is doing, for the UI to observe: the activity adds a
 * listener while it is visible and gets the last snapshot at once, so a
 * transfer that started before the activity was (re)created still shows its
 * progress. Listeners are called on the service's worker thread.
 */
final class TransferStatus {
    static final class Snapshot {
        final String jobId;
        final String kind;
        final String state;
        final String title;
        final String label;
        final String message;
        /** Download url, so the laptop list can mark the row. */
        final String url;
        final long done;
        final long total;
        final double bytesPerSecond;

        Snapshot(TransferJob job, long done, long total, double bytesPerSecond) {
            this.jobId = job.id; this.kind = job.kind; this.state = job.state; this.title = job.title();
            this.label = job.label; this.message = job.message; this.url = job.url;
            this.done = done; this.total = total; this.bytesPerSecond = bytesPerSecond;
        }

        boolean running() { return TransferJob.RUNNING.equals(state) || TransferJob.QUEUED.equals(state); }
    }

    interface Listener { void changed(Snapshot snapshot); }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Snapshot last;

    private TransferStatus() { }

    static void publish(Snapshot snapshot) {
        last = snapshot;
        for (Listener listener : LISTENERS) {
            try { listener.changed(snapshot); } catch (RuntimeException ignored) { /* a broken listener must not stop the transfer */ }
        }
    }

    static Snapshot last() { return last; }

    static void addListener(Listener listener) {
        LISTENERS.addIfAbsent(listener);
        Snapshot current = last;
        if (current != null) listener.changed(current);
    }

    static void removeListener(Listener listener) { LISTENERS.remove(listener); }

    /** Tests only. */
    static void reset() { LISTENERS.clear(); last = null; }
}
