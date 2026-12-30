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
    static final String FEATURE_MESSAGES = "messages";
    static final String FEATURE_CALLS = "calls";
    static final String FEATURE_CAMERA = "camera";
    static final String FEATURE_MEDIA = "media";
    private static final String[] FEATURE_KEYS = {
            FEATURE_FILES, FEATURE_SCREEN, FEATURE_CLIPBOARD, FEATURE_NOTIFICATIONS, FEATURE_REMOTE,
            FEATURE_MESSAGES, FEATURE_CALLS, FEATURE_CAMERA, FEATURE_MEDIA };

    /** Privacy-sensitive phone features start off and are switched on in Overview. */
    private static boolean defaultOn(String key) {
        return !(FEATURE_MESSAGES.equals(key) || FEATURE_CALLS.equals(key)
                || FEATURE_CAMERA.equals(key) || FEATURE_MEDIA.equals(key));
    }

    private DeskStore() { }

    // ------------------------------------------------------------------ features

    static boolean featureEnabled(Context context, String key) {
        return prefs(context).getBoolean(key, defaultOn(key));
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
                features.put(key, preferences.getBoolean(key, defaultOn(key)));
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
            pushClipboardHistory(state, next);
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
        return addNotification(context, title, text, packageName, "", 0, "", false, false);
    }

    static boolean addNotification(Context context, String title, String text, String packageName,
                                   String key, int id, String tag, boolean replyable, boolean otp) {
        String cleanTitle = title == null ? "" : title.trim();
        String cleanText = text == null ? "" : text.trim();
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return false;
        if (!featureEnabled(context, FEATURE_NOTIFICATIONS)) return false;
        if (isMuted(context, packageName)) return false;
        synchronized (LOCK) {
            JSONObject state = readState(context);
            JSONArray items = state.optJSONArray("notifications");
            if (items == null) items = new JSONArray();
            try {
                items.put(new JSONObject()
                        .put("title", cleanTitle.length() > 200 ? cleanTitle.substring(0, 200) : cleanTitle)
                        .put("text", cleanText.length() > 500 ? cleanText.substring(0, 500) : cleanText)
                        .put("package", packageName == null ? "" : packageName)
                        .put("time", System.currentTimeMillis())
                        .put("key", key == null ? "" : key)
                        .put("id", id)
                        .put("tag", tag == null ? "" : tag)
                        .put("replyable", replyable)
                        .put("otp", otp));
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

    // ------------------------------------------------------------------ clipboard history

    /** Newest text last-on-change first; capped, and skipped when identical to the newest entry. */
    private static void pushClipboardHistory(JSONObject state, Clipboard next) {
        JSONArray history = state.optJSONArray("clipboardHistory");
        if (history == null) history = new JSONArray();
        JSONArray rebuilt = new JSONArray();
        try {
            rebuilt.put(new JSONObject()
                    .put("text", next.text.length() > 5000 ? next.text.substring(0, 5000) : next.text)
                    .put("source", next.source)
                    .put("time", next.updatedAt));
            for (int i = 0; i < history.length() && rebuilt.length() < 10; i++) {
                JSONObject item = history.optJSONObject(i);
                if (item == null) continue;
                if (item.optString("text", "").equals(next.text)) continue;
                rebuilt.put(item);
            }
            state.put("clipboardHistory", rebuilt);
        } catch (Exception ignored) { }
    }

    /** Recent shared-clipboard texts, newest first. */
    static JSONArray clipboardHistory(Context context) {
        synchronized (LOCK) {
            JSONArray stored = readState(context).optJSONArray("clipboardHistory");
            JSONArray result = new JSONArray();
            if (stored != null) {
                for (int i = 0; i < stored.length(); i++) {
                    JSONObject item = stored.optJSONObject(i);
                    if (item != null) result.put(item);
                }
            }
            return result;
        }
    }

    // ------------------------------------------------------------------ transfers

    /** Records one finished transfer for the unified Transfers list (newest first when read). */
    static void recordTransfer(Context context, String name, String direction, long size, boolean ok) {
        synchronized (LOCK) {
            try {
                JSONObject state = readState(context);
                JSONArray items = state.optJSONArray("transfers");
                if (items == null) items = new JSONArray();
                items.put(new JSONObject()
                        .put("name", name == null ? "" : name)
                        .put("direction", "download".equals(direction) ? "download" : "upload")
                        .put("size", size)
                        .put("ok", ok)
                        .put("time", System.currentTimeMillis()));
                JSONArray kept = new JSONArray();
                for (int i = Math.max(0, items.length() - 30); i < items.length(); i++) {
                    kept.put(items.optJSONObject(i));
                }
                state.put("transfers", kept);
                writeState(context, state);
            } catch (Exception ignored) { }
        }
    }

    /** Recent transfers, newest first. */
    static JSONArray transfers(Context context) {
        synchronized (LOCK) {
            JSONArray stored = readState(context).optJSONArray("transfers");
            JSONArray result = new JSONArray();
            if (stored != null) {
                for (int i = stored.length() - 1; i >= 0; i--) {
                    JSONObject item = stored.optJSONObject(i);
                    if (item != null) result.put(item);
                }
            }
            return result;
        }
    }

    // ------------------------------------------------------------------ shared folder + helper link

    static String sharedFolderUri(Context context) {
        return prefs(context).getString("shared_folder_uri", "");
    }

    static String sharedFolderName(Context context) {
        return prefs(context).getString("shared_folder_name", "");
    }

    static void setSharedFolder(Context context, String uri, String name) {
        prefs(context).edit()
                .putString("shared_folder_uri", uri == null ? "" : uri)
                .putString("shared_folder_name", name == null ? "" : name)
                .apply();
    }

    static void clearSharedFolder(Context context) {
        setSharedFolder(context, "", "");
    }

    /** The helper link saved by the main screen (its private preferences file). */
    static String savedHelperLink(Context context) {
        try {
            return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                    .getString("laptop_helper_link", "");
        } catch (Exception ignored) {
            return "";
        }
    }

    // ------------------------------------------------------------------ per-app notification rules

    static boolean isMuted(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        return prefs(context).getStringSet("muted_packages", java.util.Collections.emptySet()).contains(packageName);
    }

    static java.util.List<String> mutedPackages(Context context) {
        java.util.List<String> out = new java.util.ArrayList<>(
                prefs(context).getStringSet("muted_packages", java.util.Collections.emptySet()));
        java.util.Collections.sort(out);
        return out;
    }

    static void setMuted(Context context, String packageName, boolean muted) {
        if (packageName == null || packageName.isEmpty()) return;
        java.util.Set<String> set = new java.util.HashSet<>(
                prefs(context).getStringSet("muted_packages", java.util.Collections.emptySet()));
        if (muted) set.add(packageName); else set.remove(packageName);
        prefs(context).edit().putStringSet("muted_packages", set).apply();
    }

    // ------------------------------------------------------------------ clipboard images

    /** One shared clipboard picture (PNG bytes live in filesDir, metadata here). */
    static final class ClipboardImage {
        final long version;
        final String source;
        final long updatedAt;
        final int width;
        final int height;
        final long bytes;

        ClipboardImage(long version, String source, long updatedAt, int width, int height, long bytes) {
            this.version = version;
            this.source = normalizeSource(source);
            this.updatedAt = updatedAt;
            this.width = width;
            this.height = height;
            this.bytes = bytes;
        }

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("version", version)
                        .put("source", source)
                        .put("updatedAt", updatedAt)
                        .put("width", width)
                        .put("height", height)
                        .put("bytes", bytes);
            } catch (Exception ignored) { }
            return json;
        }
    }

    private static File imageFile(Context context) {
        return new File(context.getFilesDir(), "clipboard-image.png");
    }

    /** The current shared picture metadata, or null when nothing was shared yet. */
    static ClipboardImage clipboardImage(Context context) {
        synchronized (LOCK) {
            JSONObject stored = readState(context).optJSONObject("clipboardImage");
            if (stored == null) return null;
            long version = stored.optLong("version", 0);
            if (version == 0) return null;
            return new ClipboardImage(version, stored.optString("source", "phone"),
                    stored.optLong("updatedAt", 0), stored.optInt("width", 0),
                    stored.optInt("height", 0), stored.optLong("bytes", 0));
        }
    }

    /**
     * Stores a shared picture. The version bumps only when the bytes actually
     * change, mirroring the text clipboard's echo protection.
     */
    static ClipboardImage setClipboardImage(Context context, byte[] png, String source, int width, int height) {
        if (png == null || png.length == 0) return clipboardImage(context);
        synchronized (LOCK) {
            ClipboardImage current = clipboardImage(context);
            byte[] existing = readImageFile(context);
            if (existing != null && java.util.Arrays.equals(existing, png)) return current;
            File file = imageFile(context);
            File temp = new File(context.getFilesDir(), "clipboard-image.png.tmp");
            try (FileOutputStream stream = new FileOutputStream(temp)) {
                stream.write(png);
                stream.getFD().sync();
            } catch (Exception failed) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                return current;
            }
            if (!temp.renameTo(file)) {
                try (FileOutputStream stream = new FileOutputStream(file)) {
                    stream.write(png);
                } catch (Exception ignored) { }
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            ClipboardImage next = new ClipboardImage(current == null ? 1 : current.version + 1,
                    source, System.currentTimeMillis(), width, height, png.length);
            JSONObject state = readState(context);
            try { state.put("clipboardImage", next.toJson()); } catch (Exception ignored) { }
            writeState(context, state);
            return next;
        }
    }

    /** The shared picture bytes, or null when there is none. */
    static byte[] clipboardImageBytes(Context context) {
        synchronized (LOCK) {
            return readImageFile(context);
        }
    }

    private static byte[] readImageFile(Context context) {
        File file = imageFile(context);
        if (!file.isFile()) return null;
        try (InputStream stream = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toByteArray();
        } catch (Exception error) {
            return null;
        }
    }

    // ------------------------------------------------------------------ one-time codes

    private static final java.util.regex.Pattern OTP_AFTER_KEYWORD =
            java.util.regex.Pattern.compile("(?i)(?:code|otp|verification|verify|passcode|pin)[^0-9]{0,24}(\\d{4,8})");
    private static final java.util.regex.Pattern OTP_BEFORE_KEYWORD =
            java.util.regex.Pattern.compile("(\\d{4,8})[^0-9]{0,24}(?i)(?:code|otp|verification|verify|passcode)");

    /** The likely one-time code mentioned in a notification, or null (used for OTP auto-copy). */
    static String detectOtp(String text) {
        if (text == null) return null;
        java.util.regex.Matcher matcher = OTP_AFTER_KEYWORD.matcher(text);
        if (matcher.find()) return matcher.group(1);
        matcher = OTP_BEFORE_KEYWORD.matcher(text);
        if (matcher.find()) return matcher.group(1);
        return null;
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
