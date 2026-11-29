package com.pocketbridge;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/** Picked documents as upload sources, folder listing, and copies into this phone's inbox. */
final class UriSources {
    private UriSources() { }

    /** A picked document as an upload source: positional reads through its descriptor. */
    static final class UriSource implements ChunkedUploader.Source {
        final ContentResolver resolver;
        final Uri uri;
        final String name;
        final long size;
        final long lastModified;
        UriSource(ContentResolver resolver, Uri uri, String name, long size, long lastModified) {
            this.resolver = resolver; this.uri = uri; this.name = name; this.size = size; this.lastModified = lastModified;
        }
        @Override public String name() { return name; }
        @Override public long size() { return size; }
        @Override public long lastModified() { return lastModified; }
        @SuppressWarnings("resource")
        @Override public FileChannel open() throws IOException {
            ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r");
            if (descriptor == null) throw new IOException("Android could not open " + name + ".");
            // Closing the channel closes the stream, which closes the descriptor.
            return new ParcelFileDescriptor.AutoCloseInputStream(descriptor).getChannel();
        }
    }

    /** Fills in name, size and lastModified (part of the resume key) the first time a job runs. */
    static void describe(Context context, TransferJob.Item item) {
        if (item.resolved() && item.name != null && !item.name.isEmpty()) return;
        ContentResolver resolver = context.getContentResolver();
        Uri uri = Uri.parse(item.uri);
        String name = item.name == null || item.name.isEmpty() ? "shared-file" : item.name;
        long size = -1, modified = item.lastModified;
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                int modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                if (nameColumn >= 0 && cursor.getString(nameColumn) != null) name = cursor.getString(nameColumn);
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn);
                if (modifiedColumn >= 0 && !cursor.isNull(modifiedColumn)) modified = cursor.getLong(modifiedColumn);
            }
        } catch (RuntimeException unreadable) { /* fall back to the descriptor size */ }
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r")) {
            if (descriptor != null && descriptor.getStatSize() >= 0) size = descriptor.getStatSize();
        } catch (IOException | RuntimeException ignored) { }
        item.name = name;
        item.lastModified = modified;
        if (size >= 0) item.size = size;
    }

    /**
     * The upload source for an item. A document that cannot be read by
     * position (a pipe from a cloud provider, unknown size) is copied to the
     * cache first and sent from there (still resumable by its key).
     */
    static ChunkedUploader.Source source(Context context, TransferJob.Item item) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = Uri.parse(item.uri);
        long statSize = -1;
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r")) {
            if (descriptor != null) statSize = descriptor.getStatSize();
        }
        if (statSize >= 0) {
            item.size = statSize;
            return new UriSource(resolver, uri, item.name, statSize, item.lastModified);
        }
        File folder = new File(context.getCacheDir(), "outgoing");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Could not prepare " + item.name + ".");
        File copy = new File(folder, UploadSessions.sessionId(uri + "\n" + item.size + "\n" + item.lastModified) + ".bin");
        if (!copy.isFile() || (item.size >= 0 && copy.length() != item.size)) {
            try (InputStream input = resolver.openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(copy)) {
                if (input == null) throw new IOException("Android could not open " + item.name + ".");
                byte[] buffer = new byte[1024 * 1024];
                for (int read; (read = input.read(buffer)) != -1; ) output.write(buffer, 0, read);
            }
        }
        item.size = copy.length();
        final String name = item.name;
        final long modified = item.lastModified;
        return new ChunkedUploader.Source() {
            @Override public String name() { return name; }
            @Override public long size() { return copy.length(); }
            @Override public long lastModified() { return modified; }
            @SuppressWarnings("resource")
            @Override public FileChannel open() throws IOException { return new FileInputStream(copy).getChannel(); }
        };
    }

    /** DocumentsContract children of a picked tree, for {@link FolderWalk}. */
    static FolderWalk.Lister treeLister(Context context, Uri tree) {
        ContentResolver resolver = context.getContentResolver();
        String[] columns = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED };
        return documentId -> {
            List<FolderWalk.Entry> entries = new ArrayList<>();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId);
            try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
                if (cursor == null) throw new IOException("Android could not list the folder.");
                while (cursor.moveToNext()) {
                    entries.add(new FolderWalk.Entry(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                            cursor.isNull(3) ? -1 : cursor.getLong(3), cursor.isNull(4) ? 0 : cursor.getLong(4)));
                }
            } catch (RuntimeException denied) {
                throw new IOException("Android could not list the folder: " + denied.getMessage(), denied);
            }
            return entries;
        };
    }

    /** Walks a picked tree into a send job's items (document Uris with their folder paths). */
    static FolderWalk.Result walkTree(Context context, Uri tree, FolderWalk.Cancel cancel) throws IOException {
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String rootName = "Folder";
        Uri rootDocument = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
        try (Cursor cursor = context.getContentResolver().query(rootDocument,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) rootName = cursor.getString(0);
        } catch (RuntimeException ignored) { }
        return FolderWalk.walk(treeLister(context, tree), rootId, rootName, cancel);
    }

    static List<TransferJob.Item> items(Uri tree, FolderWalk.Result walk) {
        List<TransferJob.Item> items = new ArrayList<>();
        for (FolderWalk.File file : walk.files) {
            Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, file.documentId);
            items.add(new TransferJob.Item(document.toString(), file.relPath, file.name, file.size, file.lastModified));
        }
        return items;
    }

    /**
     * Copies a document into this phone's received/ inbox (Keep for Edge, and
     * the fallback for an older laptop helper). A folder path is kept
     * ("Trip/a.jpg", " (2)" on a clash); a picked file gets "<time>-<name>".
     * Returns the inbox id (path below received/).
     */
    static String copyToInbox(Context context, Uri uri, String relPath, String name, long expected,
                              ChunkedUploader.Progress progress, java.util.function.BooleanSupplier stopped) throws IOException {
        File inbox = new File(context.getFilesDir(), "received");
        if (!inbox.exists() && !inbox.mkdirs()) throw new IOException("Could not create the receive folder.");
        if (expected > 0 && inbox.getUsableSpace() < expected) throw new IOException("The phone does not have enough free storage for this file.");
        File target;
        if (relPath != null && !relPath.isEmpty()) target = RelPath.unique(RelPath.resolve(inbox, relPath));
        else target = new File(inbox, System.currentTimeMillis() + "-" + LaptopFileTransfer.safeName(name));
        long copied = 0;
        boolean ok = false;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(target)) {
            if (input == null) throw new IOException("Could not open " + name + ".");
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (stopped != null && stopped.getAsBoolean()) throw new java.io.InterruptedIOException("Cancelled.");
                copied += read;
                if (inbox.getUsableSpace() < read) throw new IOException("The phone ran out of storage while copying.");
                output.write(buffer, 0, read);
                if (expected >= copied && inbox.getUsableSpace() < expected - copied) {
                    throw new IOException("The phone ran out of free storage while copying.");
                }
                if (progress != null) progress.update(copied, expected);
            }
            output.getFD().sync();
            ok = true;
        } finally {
            if (!ok) { //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
        String id = inbox.toURI().relativize(target.toURI()).getPath();
        return id.isEmpty() ? target.getName() : id;
    }
}
