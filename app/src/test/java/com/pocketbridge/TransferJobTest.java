package com.pocketbridge;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** TransferJob: the send plan (batches, singles, done files skipped), unique paths, JSON and resume. */
public class TransferJobTest {
    private static final long MIB = 1024 * 1024;

    private static TransferJob job(long... sizes) {
        TransferJob job = TransferJob.send("job1", TransferJob.TO_LAPTOP, "the laptop", "http://192.168.43.2:7070", null, "tok");
        for (int i = 0; i < sizes.length; i++) {
            job.items.add(new TransferJob.Item("content://docs/" + i, "", "f" + i + ".bin", sizes[i], 1000 + i));
        }
        return job;
    }

    @Test public void smallFilesGoInBatchesAndBigOnesAlone() {
        TransferJob job = job(10, 3 * MIB, 20, 2 * MIB, 30);
        List<TransferJob.Step> steps = job.plan(true);
        assertEquals(2, steps.size());
        assertTrue(steps.get(0).batch);
        assertEquals(Arrays.asList(0, 2, 3, 4), steps.get(0).items);
        assertEquals(Arrays.asList("f0.bin", "f2.bin", "f3.bin", "f4.bin"), steps.get(0).paths);
        assertFalse(steps.get(1).batch);
        assertEquals(Arrays.asList(1), steps.get(1).items);
    }

    @Test public void batchesAreCappedByCountAndBytes() {
        long[] many = new long[TransferJob.BATCH_MAX_FILES + 10];
        Arrays.fill(many, 1);
        List<TransferJob.Step> steps = job(many).plan(true);
        assertEquals(2, steps.size());
        assertEquals(TransferJob.BATCH_MAX_FILES, steps.get(0).items.size());
        assertEquals(10, steps.get(1).items.size());

        long[] heavy = new long[40];
        Arrays.fill(heavy, 2 * MIB); // 16 per 32 MiB batch
        steps = job(heavy).plan(true);
        assertEquals(3, steps.size());
        assertEquals(16, steps.get(0).items.size());
        assertEquals(16, steps.get(1).items.size());
        assertEquals(8, steps.get(2).items.size());
        for (TransferJob.Step step : steps) {
            long bytes = 0;
            for (int i : step.items) bytes += heavy[i];
            assertTrue(bytes <= TransferJob.BATCH_MAX_BYTES);
        }
    }

    @Test public void aBatchOfOneIsSentAloneAndOldReceiversGetNoBatches() {
        List<TransferJob.Step> steps = job(5, 4 * MIB).plan(true);
        assertEquals(2, steps.size());
        assertFalse(steps.get(0).batch);
        assertEquals(Arrays.asList(0), steps.get(0).items);
        steps = job(5, 6, 7).plan(false);
        assertEquals(3, steps.size());
        for (TransferJob.Step step : steps) assertFalse(step.batch);
    }

    @Test public void doneFilesAreLeftOutAndThePlanIsStable() {
        TransferJob job = job(1, 2, 3, 9 * MIB, 10 * MIB);
        List<TransferJob.Step> first = job.plan(true);
        job.items.get(0).done = true;
        job.items.get(1).done = true;
        job.items.get(2).done = true;
        job.items.get(3).done = true;
        List<TransferJob.Step> resumed = job.plan(true);
        assertEquals(1, resumed.size());
        assertEquals(Arrays.asList(4), resumed.get(0).items);
        assertEquals(first.get(first.size() - 1).paths, resumed.get(0).paths);
        assertEquals(1 + 2 + 3 + 9 * MIB, job.doneBytes());
        assertEquals(4, job.doneCount());
    }

    @Test public void pathsKeepFoldersAndAreUniqueWithinAJob() {
        TransferJob job = job();
        job.items.add(new TransferJob.Item("u1", "", "a.jpg", 1, 0));
        job.items.add(new TransferJob.Item("u2", "", "A.jpg", 1, 0));
        job.items.add(new TransferJob.Item("u3", "Trip/day 1/a.jpg", "a.jpg", 1, 0));
        job.items.add(new TransferJob.Item("u4", "Trip/day 1/a.jpg", "a.jpg", 1, 0));
        job.items.add(new TransferJob.Item("u5", "", "bad:name?.txt", 1, 0));
        List<String> paths = job.paths();
        assertEquals("a.jpg", paths.get(0));
        assertEquals("2-A.jpg", paths.get(1));
        assertEquals("Trip/day 1/a.jpg", paths.get(2));
        assertEquals("Trip/day 1/2-a.jpg", paths.get(3));
        assertFalse(paths.get(4).contains(":"));
        assertFalse(paths.get(4).contains("?"));
    }

    @Test public void jsonRoundTripKeepsEverything() {
        TransferJob job = job(5, 7);
        job.folder = "Trip";
        job.grants.add("content://tree/1");
        job.items.get(1).done = true;
        job.state = TransferJob.PAUSED;
        job.message = "Paused";
        TransferJob back = TransferJob.parse(job.encode());
        assertNotNull(back);
        assertEquals(job.encode(), back.encode());
        assertTrue(back.items.get(1).done);
        assertEquals("folder Trip (2 files)", back.title());
        assertNull(TransferJob.parse("{not json"));
    }

    @Test public void validityRejectsWhatTheServiceCannotRun() {
        assertTrue(job(1).valid());
        assertFalse(job().valid()); // no items
        TransferJob badId = job(1);
        badId.id = "../x";
        assertFalse(badId.valid());
        TransferJob badBase = job(1);
        badBase.base = "file:///sdcard";
        assertFalse(badBase.valid());
        TransferJob inbox = TransferJob.send("j", TransferJob.TO_INBOX, "", "", null, null);
        inbox.items.add(new TransferJob.Item("u", "F/a", "a", 1, 0));
        assertTrue(inbox.valid());
        assertTrue(TransferJob.download("d1", "http://192.168.43.2:7070/files/a.mkv", "a.mkv", 10).valid());
        assertFalse(TransferJob.download("d1", "content://x", "a", 10).valid());
    }

    @Test public void aResendAdoptsWhatTheEarlierAttemptFinished() {
        TransferJob earlier = job(5, 6, 7);
        earlier.items.get(0).done = true;
        earlier.items.get(2).done = true;
        TransferJob again = TransferJob.send("job1", TransferJob.TO_LAPTOP, "the laptop", "http://192.168.43.2:7070", null, "tok");
        for (int i = 0; i < 3; i++) again.items.add(new TransferJob.Item("content://docs/" + i, "", "", -1, 0));
        again.adoptProgress(earlier);
        assertTrue(again.items.get(0).done);
        assertFalse(again.items.get(1).done);
        assertTrue(again.items.get(2).done);
        assertEquals(6, again.items.get(1).size);
        assertEquals("f1.bin", again.items.get(1).name);
        assertEquals(TransferJob.stableId("a", "b"), TransferJob.stableId("a", "b"));
        assertFalse(TransferJob.stableId("a", "b").equals(TransferJob.stableId("a", "c")));
        assertTrue(TransferJob.stableId("x").matches("[0-9a-f]{24}"));
        List<String> none = new ArrayList<>();
        assertEquals(0, none.size());
    }
}
