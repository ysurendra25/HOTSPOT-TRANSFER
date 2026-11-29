package com.pocketbridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The transfers TransferService runs, saved after every change (temp file,
 * fsync, rename) so they survive the process being killed. A job that was
 * RUNNING when the file was last saved and is loaded by a new process was cut
 * off: it comes back as PAUSED and resumes.
 */
final class TransferQueue {
    /** Done jobs are dropped; failed and cancelled ones are kept this long for Retry / Resume. */
    static final long KEEP_FAILED_MS = 7L * 24 * 60 * 60 * 1000;
    static final int MAX_KEPT_FAILED = 20;

    private final File file;
    private final List<TransferJob> jobs = new ArrayList<>();

    TransferQueue(File file) {
        this.file = file;
        load();
    }

    private void load() {
        if (!file.isFile()) return;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            JSONArray list = new JSONObject(new String(bytes, StandardCharsets.UTF_8)).optJSONArray("jobs");
            if (list == null) return;
            for (int i = 0; i < list.length(); i++) {
                JSONObject json = list.optJSONObject(i);
                TransferJob job = json == null ? null : TransferJob.fromJson(json);
                if (job == null || !job.valid()) continue;
                if (TransferJob.RUNNING.equals(job.state)) {
                    job.state = TransferJob.PAUSED;
                    job.message = "Stopped when PocketBridge was closed. It continues where it stopped.";
                }
                jobs.add(job);
            }
        } catch (IOException | JSONException unreadable) {
            // A damaged queue file loses the list, never the received data.
            jobs.clear();
        }
    }

    synchronized List<TransferJob> all() { return new ArrayList<>(jobs); }

    synchronized TransferJob get(String id) {
        for (TransferJob job : jobs) if (job.id.equals(id)) return job;
        return null;
    }

    /** Adds a job, or replaces the one with the same id (a resend resumes it). */
    synchronized void put(TransferJob job) {
        if (job.updatedAt == 0) job.updatedAt = System.currentTimeMillis();
        for (int i = 0; i < jobs.size(); i++) {
            if (jobs.get(i).id.equals(job.id)) { jobs.set(i, job); save(); return; }
        }
        jobs.add(job);
        save();
    }

    /** The first QUEUED job, marked RUNNING; null when there is none. */
    synchronized TransferJob takeNext() {
        for (TransferJob job : jobs) {
            if (TransferJob.QUEUED.equals(job.state)) {
                job.state = TransferJob.RUNNING;
                job.message = "";
                job.updatedAt = System.currentTimeMillis();
                save();
                return job;
            }
        }
        return null;
    }

    synchronized boolean hasQueued() {
        for (TransferJob job : jobs) if (TransferJob.QUEUED.equals(job.state)) return true;
        return false;
    }

    synchronized boolean hasPaused() {
        for (TransferJob job : jobs) if (TransferJob.PAUSED.equals(job.state)) return true;
        return false;
    }

    /** PAUSED (and, with {@code failedToo}, FAILED) jobs go back in the queue. Returns how many. */
    synchronized int requeue(String onlyId, boolean failedToo) {
        int count = 0;
        for (TransferJob job : jobs) {
            if (onlyId != null && !job.id.equals(onlyId)) continue;
            boolean paused = TransferJob.PAUSED.equals(job.state);
            boolean failed = TransferJob.FAILED.equals(job.state) || (onlyId != null && TransferJob.CANCELLED.equals(job.state));
            if (paused || (failedToo && failed)) {
                job.state = TransferJob.QUEUED;
                job.message = "";
                count++;
            }
        }
        if (count > 0) save();
        return count;
    }

    /** Queued or running jobs become {@code state} with {@code message}; returns how many. */
    synchronized int markActive(String onlyId, String state, String message) {
        int count = 0;
        for (TransferJob job : jobs) {
            if (onlyId != null && !job.id.equals(onlyId)) continue;
            if (!job.active()) continue;
            job.state = state;
            job.message = message;
            job.updatedAt = System.currentTimeMillis();
            count++;
        }
        if (count > 0) save();
        return count;
    }

    /** Records a job's new state and drops finished and old failed jobs. */
    synchronized void update(TransferJob job) {
        job.updatedAt = System.currentTimeMillis();
        prune(job.updatedAt);
        save();
    }

    synchronized void prune(long now) {
        int failed = 0;
        for (int i = jobs.size() - 1; i >= 0; i--) {
            TransferJob job = jobs.get(i);
            if (job.finished()) { jobs.remove(i); continue; }
            if (TransferJob.FAILED.equals(job.state) || TransferJob.CANCELLED.equals(job.state)) {
                if (now - job.updatedAt > KEEP_FAILED_MS || ++failed > MAX_KEPT_FAILED) jobs.remove(i);
            }
        }
    }

    /** Uris still needed by any job that is not finished. */
    synchronized java.util.Set<String> grantsInUse() {
        java.util.Set<String> used = new java.util.HashSet<>();
        for (TransferJob job : jobs) if (!job.finished()) used.addAll(job.grants);
        return used;
    }

    synchronized void save() {
        JSONArray list = new JSONArray();
        try {
            for (Iterator<TransferJob> it = jobs.iterator(); it.hasNext(); ) list.put(it.next().toJson());
            byte[] bytes = new JSONObject().put("version", 1).put("jobs", list).toString().getBytes(StandardCharsets.UTF_8);
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
            File temp = new File(file.getPath() + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temp)) {
                output.write(bytes);
                output.getFD().sync();
            }
            if (!temp.renameTo(file)) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        } catch (IOException | JSONException unsaved) {
            // The transfer itself still runs; only resuming after a kill is lost.
        }
    }
}
