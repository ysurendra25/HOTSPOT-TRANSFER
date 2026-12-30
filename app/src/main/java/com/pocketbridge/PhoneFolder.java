package com.pocketbridge;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.webkit.MimeTypeMap;

import androidx.documentfile.provider.DocumentFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The user-picked shared folder on the phone (SAF tree URI), browsed and
 * written from the laptop browser: list, download (with ranges), upload
 * (with resume offsets), mkdir, rename and delete. Every path is confined
 * to the picked tree — segments are validated before any DocumentFile walk,
 * so a request can never escape into the rest of the phone's storage.
 */
final class PhoneFolder {

    private PhoneFolder() { }

    /** The shared-folder root, or null when none is picked (or it went away). */
    static DocumentFile root(Context context) {
        String uri = DeskStore.sharedFolderUri(context);
        if (uri == null || uri.isEmpty()) return null;
        try {
            return DocumentFile.fromTreeUri(context, Uri.parse(uri));
        } catch (Exception invalid) {
            return null;
        }
    }

    /**
     * Splits a relative browser path into safe segments. Returns null for
     * anything that tries to leave the tree (..), uses backslashes, or has
     * control characters. Empty path means the root.
     */
    static String[] cleanSegments(String path) {
        if (path == null || path.trim().isEmpty()) return new String[0];
        String[] raw = path.split("/");
        List<String> out = new ArrayList<>();
        for (String part : raw) {
            String segment = part.trim();
            if (segment.isEmpty()) continue;
            if (segment.equals(".") || segment.equals("..")) return null;
            if (segment.indexOf('\\') >= 0) return null;
            for (int i = 0; i < segment.length(); i++) {
                if (segment.charAt(i) < 0x20) return null;
            }
            out.add(segment);
        }
        return out.toArray(new String[0]);
    }

    /** One folder-entry name (no separators), or null when it is not a plain name. */
    static String safeName(String name) {
        if (name == null) return null;
        String clean = name.trim();
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) return null;
        if (clean.indexOf('/') >= 0 || clean.indexOf('\\') >= 0) return null;
        for (int i = 0; i < clean.length(); i++) {
            if (clean.charAt(i) < 0x20) return null;
        }
        return clean;
    }

    /** Walks from the root along validated segments; null when any step is missing. */
    static DocumentFile resolve(Context context, String[] segments) {
        DocumentFile current = root(context);
        if (current == null) return null;
        for (String segment : segments) {
            DocumentFile next = current.findFile(segment);
            if (next == null) return null;
            current = next;
        }
        return current;
    }

    static DocumentFile resolve(Context context, String path) {
        String[] segments = cleanSegments(path);
        if (segments == null) return null;
        return resolve(context, segments);
    }

    private static String joinPath(String parentPath, String name) {
        String parent = parentPath == null ? "" : parentPath.replaceAll("^/|/$", "");
        return parent.isEmpty() ? name : parent + "/" + name;
    }

    /** One directory listing as JSON entries (folders first, then by name). */
    static JSONArray list(Context context, String path) throws IOException {
        String[] segments = cleanSegments(path);
        if (segments == null) throw new IllegalArgumentException("That folder path is not valid.");
        DocumentFile folder = resolve(context, segments);
        if (folder == null) throw new IOException("folder not found");
        if (!folder.isDirectory()) throw new IllegalArgumentException("That is not a folder.");
        DocumentFile[] children = folder.listFiles();
        List<DocumentFile> entries = new ArrayList<>();
        if (children != null) Collections.addAll(entries, children);
        entries.sort(Comparator
                .comparing((DocumentFile doc) -> !doc.isDirectory())
                .thenComparing(doc -> doc.getName() == null ? "" : doc.getName().toLowerCase(Locale.ROOT)));
        JSONArray result = new JSONArray();
        for (DocumentFile entry : entries) {
            String name = entry.getName() == null ? "" : entry.getName();
            JSONObject item = new JSONObject();
            try {
                item.put("name", name)
                        .put("path", joinPath(path, name))
                        .put("dir", entry.isDirectory())
                        .put("size", entry.isDirectory() ? 0 : length(context, entry))
                        .put("modified", entry.lastModified());
            } catch (Exception invalid) {
                continue;
            }
            result.put(item);
        }
        return result;
    }

    /** Byte length of a document (stat size when the provider knows it, else the DocumentFile length). */
    static long length(Context context, DocumentFile doc) {
        try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(doc.getUri(), "r")) {
            if (descriptor != null) {
                long size = descriptor.getStatSize();
                if (size >= 0) return size;
            }
        } catch (Exception ignored) { }
        return Math.max(0, doc.length());
    }

    static InputStream openRead(Context context, DocumentFile doc) throws IOException {
        InputStream stream = context.getContentResolver().openInputStream(doc.getUri());
        if (stream == null) throw new FileNotFoundException("Could not open that file.");
        return stream;
    }

    static OutputStream openWrite(Context context, DocumentFile doc, boolean append) throws IOException {
        OutputStream stream = context.getContentResolver().openOutputStream(doc.getUri(), append ? "wa" : "wt");
        if (stream == null) throw new IOException("Could not open that file for writing.");
        return stream;
    }

    /** Skips exactly {@code start} bytes (streams cannot always seek) and copies {@code length} bytes. */
    static void copyRange(InputStream input, OutputStream output, long start, long length) throws IOException {
        long skipped = 0;
        while (skipped < start) {
            long skippedNow = input.skip(start - skipped);
            if (skippedNow <= 0) {
                if (input.read() < 0) return;
                skippedNow = 1;
            }
            skipped += skippedNow;
        }
        byte[] buffer = new byte[64 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) return;
            output.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static String mimeFor(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "application/octet-stream";
        String mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return mime == null ? "application/octet-stream" : mime;
    }

    /** The named file inside a folder if present (and not a folder), else a newly created one. */
    static DocumentFile findOrCreateFile(Context context, DocumentFile folder, String name) throws IOException {
        DocumentFile existing = folder.findFile(name);
        if (existing != null) {
            if (existing.isDirectory()) throw new IllegalArgumentException("A folder already has that name.");
            return existing;
        }
        DocumentFile created = folder.createFile(mimeFor(name), name);
        if (created == null) throw new IOException("Could not create that file in the shared folder.");
        return created;
    }

    /** The named subfolder if present, else a newly created one. */
    static DocumentFile findOrCreateFolder(DocumentFile folder, String name) throws IOException {
        DocumentFile existing = folder.findFile(name);
        if (existing != null) {
            if (!existing.isDirectory()) throw new IllegalArgumentException("A file already has that name.");
            return existing;
        }
        DocumentFile created = folder.createDirectory(name);
        if (created == null) throw new IOException("Could not create that folder.");
        return created;
    }
}
