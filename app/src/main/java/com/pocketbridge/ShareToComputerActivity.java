package com.pocketbridge;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * "Send to computer" in Android's share menu (TwinDesk's share-sheet entry).
 *
 * <p>Any app can share a photo, video, document or plain text here; the
 * content is copied into the same received folder the laptop browser already
 * reads, and a card is added to the shared chat so the laptop side sees it
 * with the sender, type and size. With a share running the laptop can open
 * it straight away; without one the copy is kept and is there next time a
 * share starts — the toast says which happened.
 */
public final class ShareToComputerActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        List<Uri> streams = new ArrayList<>();
        String sharedText = null;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = streamExtra(intent);
            if (stream != null) streams.add(stream);
            else sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> shared = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (shared != null) streams.addAll(shared);
        }
        final List<Uri> files = streams;
        final String text = sharedText;
        if (files.isEmpty() && (text == null || text.trim().isEmpty())) {
            Toast.makeText(this, "Nothing to send.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        Thread worker = new Thread(() -> {
            int sent = 0;
            if (text != null && !text.trim().isEmpty()) {
                String clean = DeskStore.sanitiseClipboard(text);
                if (clean != null) {
                    DeskStore.setClipboard(this, clean, "phone");
                    ChatStore.append(this, clean, "phone");
                    sent++;
                }
            }
            for (Uri uri : files) {
                if (copyToInbox(uri)) sent++;
            }
            final int count = sent;
            runOnUiThread(() -> {
                if (count > 0) {
                    Toast.makeText(this, count == 1 ? "Sent to PocketBridge received folder. Start a share to open it on the laptop."
                            : "Sent " + count + " items to PocketBridge. Start a share to open them on the laptop.",
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "Could not read that shared item.", Toast.LENGTH_LONG).show();
                }
                finish();
            });
        }, "PocketBridge-share-sheet");
        worker.setDaemon(true);
        worker.start();
    }

    private Uri streamExtra(Intent intent) {
        try {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Copies one shared content URI into the received folder and records it in chat. */
    private boolean copyToInbox(Uri uri) {
        if (uri == null) return false;
        String name = displayName(uri);
        File inbox = new File(getFilesDir(), "received");
        if (!inbox.exists() && !inbox.mkdirs()) return false;
        File destination = new File(inbox, System.currentTimeMillis() + "-" + name);
        long bytes = 0;
        try (InputStream input = getContentResolver().openInputStream(uri);
             OutputStream output = new java.io.FileOutputStream(destination)) {
            if (input == null) throw new java.io.IOException("no stream");
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                bytes += read;
            }
        } catch (Exception failed) {
            //noinspection ResultOfMethodCallIgnored
            destination.delete();
            return false;
        }
        ChatStore.appendFile(this, name, destination.getName(), bytes, "phone");
        return true;
    }

    private String displayName(Uri uri) {
        String name = null;
        try (android.database.Cursor cursor = getContentResolver()
                .query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
            }
        } catch (Exception ignored) { }
        if (name == null || name.trim().isEmpty()) {
            String path = uri.getLastPathSegment();
            name = path == null || path.isEmpty() ? "shared-file" : path;
        }
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) safe = "shared-file";
        return safe;
    }
}
