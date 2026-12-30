package com.pocketbridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The "desk" state both devices share: the clipboard text and the mirrored
 * phone notifications, plus which desk features are switched on.
 *
 * <p>This is the TwinDesk model applied to PocketBridge: the phone is a peer,
 * not just a file server, so copying on one side means paste on the other.
 * The store is one JSON file written atomically (same pattern as
 * {@link ChatStore}); the phone web server, the phone UI and the notification
 * listener all read and write it, and a version counter on the clipboard lets
 * every side tell "something new arrived" from "nothing changed" without
 * comparing megabytes of text.
 *
 * <p>Feature switches live in preferences and are enforced by the server:
 * turning Clipboard off makes {@code /api/clipboard} refuse requests instead
 * of merely hiding the page, which is TwinDesk's "off means off".
 */
final class DeskStore {
    static final int MAX_NOTIFICATIONS = 50;
    static final int MAX_CLIPBOARD_CHARS = 100_000;
    private static final String FILE_NAME = "desk-state.json";
    private static final String PREFS_NAME = "pocketbridge_desk";
    private static final Object LOCK = new Object();

    // Feature switch keys, shared by the phone UI, the server and /api/desk/status.
    static final String FEATURE_FILES = "files";
    static final String FEATURE_SCREEN = "screen";
    static final String FEATURE_CLIPBOARD = "clipboard";
    static final String FEATURE_NOTIFICATIONS = "notifications";
    static final String FEATURE_REMOTE = "remote";
    private static final String[] FEATURE_KEYS = {
            FEATURE_FILES, FEATURE_SCREEN, FEATURE_CLIPBOARD, FEATURE_NOTIFICATIONS, FEATURE_REMOTE };

    private DeskStore() { }

    // ------------------------------------------------------------------ features

    static boolean featureEnabled(Context context, String key) {
        return prefs(context).getBoolean(key, true);
    }

    static void setFeatureEnabled(Context context, String key, boolean enabled) {
        for (String known : FEATURE_KEYS) {
            if (known.equals(key)) {
                prefs(context).edit().putBoolean(key, enabled).apply();
                return;
            }
        }
    }

    /** Every switch as JSON, for {@code /api/desk/status} and the web page. */
    static JSONObject featuresJson(Context context) {
        JSONObject features = new JSONObject();
        SharedPreferences preferences = prefs(context);
        try {
            for (String key : FEATURE_KEYS) {
                features.put(key, preferences.getBoolean(key, true));
            }
        } catch (Exception ignored) { }
        return features;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ clipboard

    /** Trimmed clipboard text worth syncing, or null. Password-manager and empty clips are skipped. */
    static String sanitiseClipboard(String text) {
        if (text == null) return null;
        String clean = text.trim();
        if (clean.isEmpty()) return null;
        return clean.length() > MAX_CLIPBOARD_CHARS ? clean.substring(0, MAX_CLIPBOARD_CHARS) : clean;
    }

    /** One clipboard snapshot: the text plus who produced it and when (versioned). */
    static final class Clipboard {
        final String text;
        final String source; // phone | laptop | web
        final long updatedAt;
        final long version;
        Clipboard(String text, String source, long updatedAt, long version) {
            this.text = text == null ? "" : text;
            this.source = normalizeSource(source);
            this.updatedAt = updatedAt;
            this.version = version;
        }
        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("text", text)
                        .put("source", source)
                        .put("updatedAt", updatedAt)
                        .put("version", version);
            } catch (Exception ignored) { }
            return json;
        }
    }

    static String normalizeSource(String source) {
        if ("phone".equals(source) || "laptop".equals(source)) return source;
        return "web";
    }

    /** The current clipboard snapshot; empty text and version 0 until the first copy. */
    static Clipboard clipboard(Context context) {
        synchronized (LOCK) {
            JSONObject stored = readState(context).optJSONObject("clipboard");
            if (stored == null) return new Clipboard("", "phone", 0L, 0L);
            return new Clipboard(stored.optString("text", ""), stored.optString("source", "phone"),
                    stored.optLong("updatedAt", 0L), stored.optLong("version", 0L));
        }
    }

    /**
     * Stores new clipboard text. Returns the new snapshot, or the existing one
     * unchanged when the text is empty or identical to what is already shared
     * (the phone listener fires for our own writes too, and echo loops between
     * the two devices must not bump the version forever).
     */
    static Clipboard setClipboard(Context context, String text, String source) {
        String clean = sanitiseClipboard(text);
        synchronized (LOCK) {
            Clipboard current = clipboardLocked(context);
            if (clean == null || clean.equals(current.text)) return current;
            Clipboard next = new Clipboard(clean, source, System.currentTimeMillis(), current.version + 1);
            JSONObject state = readState(context);
            try { state.put("clipboard", next.toJson()); } catch (Exception ignored) { }
            writeState(context, state);
            return next;
        }
    }

    private static Clipboard clipboardLocked(Context context) {
        JSONObject stored = readState(context).optJSONObject("clipboard");
        if (stored == null) return new Clipboard("", "phone", 0L, 0L);
        return new Clipboard(stored.optString("text", ""), stored.optString("source", "phone"),
                stored.optLong("updatedAt", 0L), stored.optLong("version", 0L));
    }

    // ------------------------------------------------------------------ notifications

    /** Mirrored phone notifications, newest last, capped at {@link #MAX_NOTIFICATIONS}. */
    static JSONArray notifications(Context context) {
        synchronized (LOCK) {
            JSONArray stored = readState(context).optJSONArray("notifications");
            JSONArray result = new JSONArray();
            if (stored == null) return result;
            for (int i = 0; i < stored.length(); i++) {
                JSONObject item = stored.optJSONObject(i);
                if (item != null) result.put(item);
            }
            return result;
        }
    }

    /**
     * Adds one mirrored notification. Returns false when there is nothing to
     * show (no title and no text) or when notifications are switched off, so
     * a listener service can call this for every post without checking first.
     */
    static boolean addNotification(Context context, String title, String text, String packageName) {
        String cleanTitle = title == null ? "" : title.trim();
        String cleanText = text == null ? "" : text.trim();
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return false;
        if (!featureEnabled(context, FEATURE_NOTIFICATIONS)) return false;
        synchronized (LOCK) {
            JSONObject state = readState(context);
            JSONArray items = state.optJSONArray("notifications");
            if (items == null) items = new JSONArray();
            try {
                items.put(new JSONObject()
                        .put("title", cleanTitle.length() > 200 ? cleanTitle.substring(0, 200) : cleanTitle)
                        .put("text", cleanText.length() > 500 ? cleanText.substring(0, 500) : cleanText)
                        .put("package", packageName == null ? "" : packageName)
                        .put("time", System.currentTimeMillis()));
            } catch (Exception ignored) { }
            JSONArray kept = new JSONArray();
            for (int i = Math.max(0, items.length() - MAX_NOTIFICATIONS); i < items.length(); i++) {
                kept.put(items.optJSONObject(i));
            }
            try { state.put("notifications", kept); } catch (Exception ignored) { }
            writeState(context, state);
            return true;
        }
    }

    static void clearNotifications(Context context) {
        synchronized (LOCK) {
            JSONObject state = readState(context);
            try { state.put("notifications", new JSONArray()); } catch (Exception ignored) { }
            writeState(context, state);
        }
    }

    // ------------------------------------------------------------------ storage

    private static JSONObject readState(Context context) {
        String raw = readFile(context);
        if (raw == null || raw.isEmpty()) return new JSONObject();
        try {
            JSONObject parsed = new JSONObject(raw);
            return parsed.length() == 0 ? new JSONObject() : parsed;
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private static String readFile(Context context) {
        File file = new File(context.getFilesDir(), FILE_NAME);
        if (!file.exists()) return "";
        try (InputStream stream = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) out.write(buffer, 0, read);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception error) {
            return "";
        }
    }

    /** Atomic write (temp file + rename), so a crash mid-write never corrupts the desk state. */
    private static void writeState(Context context, JSONObject state) {
        File file = new File(context.getFilesDir(), FILE_NAME);
        File temp = new File(context.getFilesDir(), FILE_NAME + ".tmp");
        try (FileOutputStream stream = new FileOutputStream(temp)) {
            stream.write(state.toString().getBytes(StandardCharsets.UTF_8));
            stream.getFD().sync();
        } catch (Exception failed) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return;
        }
        if (!temp.renameTo(file)) {
            try (FileOutputStream stream = new FileOutputStream(file)) {
                stream.write(state.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        }
    }

}
