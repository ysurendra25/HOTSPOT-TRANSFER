package com.pocketbridge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Walks a folder the user picked (ACTION_OPEN_DOCUMENT_TREE) and lists every
 * file with its path below the folder's parent: picking "Trip" gives
 * "Trip/a.jpg", "Trip/day 1/b.jpg". The listing itself comes from a
 * {@link Lister} (DocumentsContract on the phone, a fake in tests), so the
 * walk is plain Java. Paths go through {@link RelPath#sanitize}; anything
 * deeper than {@link RelPath#MAX_DEPTH} levels or past {@link #MAX_FILES}
 * files is counted as skipped, not sent.
 */
final class FolderWalk {
    static final String MIME_DIR = "vnd.android.document/directory";
    static final int MAX_FILES = 100_000;

    /** One child of a folder, as DocumentsContract reports it. */
    static final class Entry {
        final String documentId;
        final String name;
        final String mime;
        final long size;
        final long lastModified;
        Entry(String documentId, String name, String mime, long size, long lastModified) {
            this.documentId = documentId; this.name = name; this.mime = mime; this.size = size; this.lastModified = lastModified;
        }
        boolean folder() { return MIME_DIR.equals(mime); }
    }

    interface Lister {
        List<Entry> children(String documentId) throws IOException;
    }

    /** A file to send: its document id and the path it keeps. */
    static final class File {
        final String documentId;
        final String relPath;
        final String name;
        final long size;
        final long lastModified;
        File(String documentId, String relPath, String name, long size, long lastModified) {
            this.documentId = documentId; this.relPath = relPath; this.name = name; this.size = size; this.lastModified = lastModified;
        }
    }

    static final class Result {
        final String folder;
        final List<File> files = new ArrayList<>();
        int skipped;
        long bytes;
        Result(String folder) { this.folder = folder; }
    }

    interface Cancel { boolean cancelled(); }

    private FolderWalk() { }

    /**
     * @param rootId   the picked folder's document id
     * @param rootName its display name, the first path segment
     */
    static Result walk(Lister lister, String rootId, String rootName, Cancel cancel) throws IOException {
        String top = RelPath.sanitize(rootName);
        if (top == null || top.contains("/")) top = "Folder";
        Result result = new Result(top);
        visit(lister, rootId, top, 1, result, cancel);
        return result;
    }

    private static void visit(Lister lister, String id, String prefix, int depth, Result result, Cancel cancel) throws IOException {
        if (cancel != null && cancel.cancelled()) throw new java.io.InterruptedIOException("Folder reading cancelled.");
        List<Entry> children = new ArrayList<>(lister.children(id));
        // Stable order: names compared like LibrarySort does, so "2" comes before "10".
        children.sort((a, b) -> LibrarySort.NaturalOrder.INSTANCE.compare(a.name, b.name));
        for (Entry child : children) {
            String segment = RelPath.sanitize(child.name);
            if (segment == null || segment.contains("/")) segment = segment == null ? "unnamed" : segment.replace('/', '_');
            String path = prefix + "/" + segment;
            if (child.folder()) {
                if (depth + 1 > RelPath.MAX_DEPTH) { result.skipped++; continue; }
                visit(lister, child.documentId, path, depth + 1, result, cancel);
                continue;
            }
            if (depth + 1 > RelPath.MAX_DEPTH || result.files.size() >= MAX_FILES || RelPath.sanitize(path) == null) {
                result.skipped++;
                continue;
            }
            result.files.add(new File(child.documentId, path, segment, child.size, child.lastModified));
            if (child.size > 0) result.bytes += child.size;
        }
    }
}
