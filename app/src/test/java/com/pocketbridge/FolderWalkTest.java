package com.pocketbridge;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Send folder: the DocumentsContract walk keeps paths relative to the picked folder's parent. */
public class FolderWalkTest {
    /** A fake document tree: id -> children. */
    private static final class Tree implements FolderWalk.Lister {
        final Map<String, List<FolderWalk.Entry>> children = new HashMap<>();
        int listed;
        Tree dir(String parent, String id, String name) { add(parent, new FolderWalk.Entry(id, name, FolderWalk.MIME_DIR, 0, 0)); children.putIfAbsent(id, new ArrayList<>()); return this; }
        Tree file(String parent, String id, String name, long size) { add(parent, new FolderWalk.Entry(id, name, "image/jpeg", size, 1700000000000L)); return this; }
        private void add(String parent, FolderWalk.Entry entry) { children.computeIfAbsent(parent, k -> new ArrayList<>()).add(entry); }
        @Override public List<FolderWalk.Entry> children(String id) throws IOException {
            listed++;
            List<FolderWalk.Entry> list = children.get(id);
            if (list == null) throw new IOException("no such folder " + id);
            return list;
        }
    }

    private static List<String> paths(FolderWalk.Result result) {
        List<String> out = new ArrayList<>();
        for (FolderWalk.File file : result.files) out.add(file.relPath);
        return out;
    }

    @Test public void nestedFoldersKeepTheirRelativePathsInNaturalOrder() throws Exception {
        Tree tree = new Tree();
        tree.children.put("root", new ArrayList<>());
        tree.file("root", "f10", "img 10.jpg", 10)
            .file("root", "f2", "img 2.jpg", 2)
            .dir("root", "d1", "day 1")
            .file("d1", "d1a", "a.jpg", 5)
            .dir("d1", "d1x", "empty")
            .dir("root", "d2", "Day 2")
            .file("d2", "d2b", "b.jpg", 7);
        FolderWalk.Result result = FolderWalk.walk(tree, "root", "Trip", null);
        assertEquals("Trip", result.folder);
        assertEquals(java.util.Arrays.asList("Trip/day 1/a.jpg", "Trip/Day 2/b.jpg", "Trip/img 2.jpg", "Trip/img 10.jpg"), paths(result));
        assertEquals(24, result.bytes);
        assertEquals(0, result.skipped);
        assertEquals("d1a", result.files.get(0).documentId);
        assertEquals("a.jpg", result.files.get(0).name);
        assertEquals(1700000000000L, result.files.get(0).lastModified);
        for (FolderWalk.File file : result.files) assertEquals(file.relPath, RelPath.sanitize(file.relPath));
    }

    @Test public void unsafeNamesAreCleanedAndNeverEscapeTheFolder() throws Exception {
        Tree tree = new Tree();
        tree.children.put("root", new ArrayList<>());
        tree.file("root", "a", "..", 1)
            .file("root", "b", "con.txt", 1)
            .file("root", "c", "what?.txt", 1)
            .dir("root", "d", "../..")
            .file("d", "e", "x.jpg", 1);
        FolderWalk.Result result = FolderWalk.walk(tree, "root", "../Pics:", null);
        for (FolderWalk.File file : result.files) {
            assertTrue(file.relPath, file.relPath.startsWith(result.folder + "/"));
            assertTrue(file.relPath, !file.relPath.contains("..") && !file.relPath.contains("?") && !file.relPath.contains(":"));
        }
        assertTrue(paths(result).contains(result.folder + "/_con.txt"));
        assertEquals(4, result.files.size());
    }

    @Test public void tooDeepIsSkippedNotSent() throws Exception {
        Tree tree = new Tree();
        tree.children.put("l0", new ArrayList<>());
        String parent = "l0";
        for (int depth = 1; depth <= RelPath.MAX_DEPTH + 2; depth++) {
            tree.dir(parent, "l" + depth, "level" + depth);
            tree.file("l" + depth, "f" + depth, "f.txt", 1);
            parent = "l" + depth;
        }
        FolderWalk.Result result = FolderWalk.walk(tree, "l0", "Deep", null);
        for (FolderWalk.File file : result.files) assertTrue(file.relPath.split("/").length <= RelPath.MAX_DEPTH);
        assertTrue(result.skipped > 0);
        assertEquals(RelPath.MAX_DEPTH - 2, result.files.size());
    }

    @Test public void aCancelledWalkStops() throws Exception {
        Tree tree = new Tree();
        tree.children.put("root", new ArrayList<>());
        tree.dir("root", "d", "d").file("d", "x", "x", 1);
        try {
            FolderWalk.walk(tree, "root", "R", () -> true);
            fail("expected the walk to stop");
        } catch (java.io.InterruptedIOException expected) {
            assertEquals(0, tree.listed);
        }
    }
}
