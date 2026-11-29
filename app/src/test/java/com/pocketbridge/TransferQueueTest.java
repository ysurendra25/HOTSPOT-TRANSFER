package com.pocketbridge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The saved transfer queue: what survives a killed process and how it resumes. */
public class TransferQueueTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static TransferJob send(String id) {
        TransferJob job = TransferJob.send(id, TransferJob.TO_PEER, "the other phone", "http://192.168.43.3:43117", "123456", null);
        job.items.add(new TransferJob.Item("content://docs/" + id, "", "a.bin", 10, 1));
        return job;
    }

    @Test public void aJobCutOffWhileRunningComesBackPausedAndResumes() throws Exception {
        File file = new File(temp.getRoot(), "transfers/queue.json");
        TransferQueue queue = new TransferQueue(file);
        queue.put(send("one"));
        TransferJob running = queue.takeNext();
        assertEquals("one", running.id);
        assertEquals(TransferJob.RUNNING, running.state);
        running.items.get(0).done = true;
        queue.save();
        // The process dies here. A new process loads the file.
        TransferQueue reloaded = new TransferQueue(file);
        TransferJob paused = reloaded.get("one");
        assertEquals(TransferJob.PAUSED, paused.state);
        assertTrue(paused.items.get(0).done);
        assertTrue(reloaded.hasPaused());
        assertFalse(reloaded.hasQueued());
        assertEquals(1, reloaded.requeue(null, false));
        assertEquals("one", reloaded.takeNext().id);
    }

    @Test public void failedAndCancelledWaitForRetryOnlyByIdDoneIsDropped() throws Exception {
        TransferQueue queue = new TransferQueue(new File(temp.getRoot(), "q.json"));
        TransferJob failed = send("f");
        TransferJob cancelled = send("c");
        TransferJob done = send("d");
        queue.put(failed);
        queue.put(cancelled);
        queue.put(done);
        failed.state = TransferJob.FAILED;
        cancelled.state = TransferJob.CANCELLED;
        done.state = TransferJob.DONE;
        queue.update(done);
        assertNull(queue.get("d"));
        assertEquals(0, queue.requeue(null, false)); // app opening does not retry failures
        assertEquals(1, queue.requeue("c", true));   // Resume button
        assertEquals(1, queue.requeue("f", true));   // Retry button
        assertEquals(TransferJob.QUEUED, queue.get("f").state);
    }

    @Test public void markActivePausesForTheTimeLimitAndPruneKeepsFailuresBounded() throws Exception {
        File file = new File(temp.getRoot(), "q.json");
        TransferQueue queue = new TransferQueue(file);
        queue.put(send("a"));
        queue.put(send("b"));
        queue.takeNext();
        assertEquals(2, queue.markActive(null, TransferJob.PAUSED, TransferService.TIME_LIMIT_MESSAGE));
        TransferQueue reloaded = new TransferQueue(file);
        assertEquals(TransferService.TIME_LIMIT_MESSAGE, reloaded.get("a").message);
        assertEquals(TransferJob.PAUSED, reloaded.get("b").state);

        for (int i = 0; i < TransferQueue.MAX_KEPT_FAILED + 5; i++) {
            TransferJob job = send("x" + i);
            job.state = TransferJob.FAILED;
            job.updatedAt = System.currentTimeMillis();
            queue.put(job);
        }
        TransferJob old = send("old");
        old.state = TransferJob.FAILED;
        old.updatedAt = System.currentTimeMillis() - TransferQueue.KEEP_FAILED_MS - 1;
        queue.put(old);
        queue.prune(System.currentTimeMillis());
        assertNull(queue.get("old"));
        int failed = 0;
        for (TransferJob job : queue.all()) if (TransferJob.FAILED.equals(job.state)) failed++;
        assertEquals(TransferQueue.MAX_KEPT_FAILED, failed);
        assertNotNull(queue.get("a"));
    }

    @Test public void aDamagedFileLosesTheListNotTheApp() throws Exception {
        File file = new File(temp.getRoot(), "q.json");
        java.nio.file.Files.write(file.toPath(), "{\"jobs\":[{\"id\":\"../bad\"},".getBytes("UTF-8"));
        TransferQueue queue = new TransferQueue(file);
        assertTrue(queue.all().isEmpty());
        queue.put(send("ok"));
        assertNotNull(new TransferQueue(file).get("ok"));
    }

    @Test public void grantsStayWhileAnyUnfinishedJobNeedsThem() throws Exception {
        TransferQueue queue = new TransferQueue(new File(temp.getRoot(), "q.json"));
        TransferJob a = send("a");
        a.grants.add("content://tree/1");
        TransferJob b = send("b");
        b.grants.add("content://tree/1");
        queue.put(a);
        queue.put(b);
        a.state = TransferJob.DONE;
        queue.update(a);
        assertTrue(queue.grantsInUse().contains("content://tree/1"));
        b.state = TransferJob.DONE;
        queue.update(b);
        assertFalse(queue.grantsInUse().contains("content://tree/1"));
    }
}
