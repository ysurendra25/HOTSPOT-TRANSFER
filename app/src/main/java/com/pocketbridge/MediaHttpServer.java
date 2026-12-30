package com.pocketbridge;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class MediaHttpServer {
    static final int PORT = 43117;
    private static final int THUMB_TARGET = 480;
    private static final int THUMB_CACHE_BYTES = 24 * 1024 * 1024;
    private static final int PREVIEW_TARGET = 1920;
    private static final int PREVIEW_CACHE_BYTES = 32 * 1024 * 1024;
    // Keeps the request line of a multi-file ZIP download well under the 8 KB header limit.
    static final int MAX_ZIP_FILES = 300;
    private static final int MAX_JSON_BODY_BYTES = 2 * 1024 * 1024;
    static final long MAX_UPLOAD_BYTES = Long.MAX_VALUE;
    private static volatile String laptopHelperLink = "";

    static void setLaptopHelperLink(String link) { laptopHelperLink = link == null ? "" : link.trim(); }

    /** True when a POST body of this declared size may be accepted. */
    static boolean uploadAllowed(long declaredLength) {
        return declaredLength > 0 && declaredLength <= MAX_UPLOAD_BYTES;
    }

    /** Answers 403 when a desk feature (files/screen/clipboard/…) is switched off. */
    private boolean featureOn(OutputStream output, String feature) throws Exception {
        if (DeskStore.featureEnabled(context, feature)) return true;
        String label;
        switch (feature) {
            case DeskStore.FEATURE_FILES: label = "Files are"; break;
            case DeskStore.FEATURE_NOTIFICATIONS: label = "Notifications are"; break;
            case DeskStore.FEATURE_CLIPBOARD: label = "Clipboard sync is"; break;
            case DeskStore.FEATURE_SCREEN: label = "Screen sharing is"; break;
            default: label = "Remote is"; break;
        }
        respond(output, 403, "application/json; charset=utf-8",
                new JSONObject().put("error", label + " switched off on the phone (Overview).").toString(), null);
        return false;
    }

    static boolean hasEnoughStorage(long availableBytes, long requiredBytes) {
        return requiredBytes > 0 && availableBytes >= requiredBytes;
    }

    // A six digit code is short enough to type on a laptop, so it is rate limited.
    private static final int MAX_BAD_CODES_PER_WINDOW = 20;
    private static final long BAD_CODE_WINDOW_MS = 60_000L;
    private final Context context;
    private final String code;
    private final String token;
    private final MediaRepository media;
    private volatile CameraStreamer cameraStreamer;
    private final VideoCompatibility videoCompatibility;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger badCodes = new AtomicInteger(0);
    private volatile long badCodeWindowStart = 0L;
    private final ExecutorService clients = newClientPool();
    /** Every open client socket, so stop() can end streams that are still playing. */
    private final Set<Socket> openSockets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Open screen streams, oldest first. A reconnecting viewer replaces the oldest. */
    private final java.util.concurrent.ConcurrentLinkedDeque<Socket> screenStreams = new java.util.concurrent.ConcurrentLinkedDeque<>();
    /** When a screen-stream write started, per socket; the watchdog closes stuck ones. */
    private final Map<Socket, Long> streamWrites = new java.util.concurrent.ConcurrentHashMap<>();
    static final int MAX_SCREEN_STREAMS = 2;
    static final long STUCK_STREAM_WRITE_MS = 10_000L;
    private Thread watchdogThread;
    private final LruCache<String, byte[]> thumbCache = new LruCache<String, byte[]>(THUMB_CACHE_BYTES) {
        @Override protected int sizeOf(String key, byte[] value) { return value == null ? 0 : value.length; }
    };
    private static final java.util.concurrent.Semaphore THUMB_SLOTS = new java.util.concurrent.Semaphore(2);
    private final LruCache<String, byte[]> previewCache = new LruCache<String, byte[]>(PREVIEW_CACHE_BYTES) {
        @Override protected int sizeOf(String key, byte[] value) { return value == null ? 0 : value.length; }
    };
    private ServerSocket serverSocket;
    private Thread acceptThread;

    MediaHttpServer(Context context, String code, String token) {
        this.context = context.getApplicationContext();
        this.code = code;
        this.token = token;
        this.media = new MediaRepository(context);
        this.videoCompatibility = new VideoCompatibility(context);
    }

    static final int MAX_CLIENT_THREADS = 64;

    /**
     * Workers for client connections. Long-lived streams (the screen, a playing
     * video, a big download) each hold a worker for as long as they run. With a
     * fixed 16 workers and a waiting queue, a few streams plus a gallery of
     * thumbnails left every new request queued behind them, so the laptop page
     * and the phone's own checks hung. Workers are now created on demand up to
     * a hard cap; past the cap a request gets an immediate 503 instead of
     * waiting forever.
     */
    private static ExecutorService newClientPool() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(8, MAX_CLIENT_THREADS, 30L, TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "PocketBridge-http-client");
                    thread.setDaemon(true);
                    return thread;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    void start() throws Exception {
        // setReuseAddress lets a quick restart rebind the port instead of failing
        // with "Address already in use" while the old socket is still closing.
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("0.0.0.0", PORT), 24);
        running.set(true);
        acceptThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Socket socket = serverSocket.accept();
                    socket.setSoTimeout(40000);
                    socket.setTcpNoDelay(true);
                    // Keep screen-stream latency bounded when a phone hotspot is slow.
                    // A large TCP queue makes the viewer show frames several seconds late.
                    socket.setSendBufferSize(128 * 1024);
                    openSockets.add(socket);
                    try {
                        clients.execute(() -> handle(socket));
                    } catch (RejectedExecutionException rejected) {
                        rejectBusy(socket);
                    }
                } catch (Exception error) {
                    if (running.get()) android.util.Log.e("PocketBridge", "HTTP accept failed", error);
                }
            }
        }, "PocketBridge-http");
        acceptThread.start();
        watchdogThread = new Thread(this::watchStreams, "PocketBridge-stream-watchdog");
        watchdogThread.setDaemon(true);
        watchdogThread.start();
    }

    /** Every worker is busy: answer at once rather than leave the browser hanging. */
    private void rejectBusy(Socket socket) {
        try (Socket closing = socket) {
            closing.setSoTimeout(1000);
            OutputStream output = closing.getOutputStream();
            respond(output, 503, "application/json; charset=utf-8",
                    "{\"error\":\"The phone is busy with other transfers. Try again in a moment.\"}", "Retry-After: 2\r\n");
        } catch (Exception ignored) {
        } finally {
            openSockets.remove(socket);
        }
    }

    /**
     * A screen viewer that stops reading (a laptop that slept, a closed lid, a
     * dropped hotspot) leaves the phone blocked in a socket write that has no
     * timeout. Close any screen stream whose write has been stuck too long so
     * its worker and its JPEG encoder are released.
     */
    private void watchStreams() {
        while (running.get()) {
            try { Thread.sleep(2000); } catch (InterruptedException interrupted) { return; }
            long now = android.os.SystemClock.elapsedRealtime();
            for (Map.Entry<Socket, Long> entry : streamWrites.entrySet()) {
                if (now - entry.getValue() > STUCK_STREAM_WRITE_MS) {
                    android.util.Log.w("PocketBridge", "Closing a screen stream whose viewer stopped reading");
                    try { entry.getKey().close(); } catch (IOException ignored) { }
                    streamWrites.remove(entry.getKey());
                }
            }
        }
    }

    /** Number of client sockets currently open; used by tests to catch leaks. */
    int openConnectionCount() { return openSockets.size(); }

    void stop() {
        running.set(false);
        try { if (cameraStreamer != null) cameraStreamer.stop(); } catch (Exception ignored) { }
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        // Blocking socket I/O ignores thread interrupts, so a playing video or a
        // screen stream would outlive the share unless its socket is closed.
        for (Socket socket : openSockets) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        openSockets.clear();
        if (watchdogThread != null) watchdogThread.interrupt();
        clients.shutdownNow();
        thumbCache.evictAll();
        previewCache.evictAll();
    }

    private void handle(Socket socket) {
        try {
            handleRequest(socket);
        } finally {
            openSockets.remove(socket);
            streamWrites.remove(socket);
        }
    }

    private void handleRequest(Socket socket) {
        try (Socket ignored = socket;
             BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(socket.getOutputStream())) {
            String requestLine = readLine(input, 8192);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { respond(output, 400, "text/plain", "Bad request", null); return; }
            String method = parts[0].toUpperCase(Locale.ROOT);
            Uri target = Uri.parse("http://local" + parts[1]);
            String path = Uri.decode(target.getEncodedPath());
            Map<String, String> headers = readHeaders(input);
            String lengthText = headers.get("content-length");
            // Keep the declared size for validation; clamp only what is read into
            // memory. Clamping first used to hide an oversized upload, which was then
            // silently truncated and reported as a success.
            long declaredLength = 0L;
            try { if (lengthText != null) declaredLength = Long.parseLong(lengthText.trim()); } catch (Exception ignoredLength) { }
            // Refuse an oversized body before reading it. Reading first would tie up a
            // worker for the whole socket timeout while a too-large upload drained.
            boolean uploadRequest = method.equals("POST") && (path.equals("/api/upload") || path.equals("/api/files/upload"));
            long maxRequestBytes = uploadRequest ? MAX_UPLOAD_BYTES : MAX_JSON_BODY_BYTES;
            if (method.equals("POST") && declaredLength > maxRequestBytes) {
                respond(output, 413, "application/json; charset=utf-8",
                        uploadRequest ? "{\"error\":\"Upload must include a valid, non-empty file size.\"}" : "{\"error\":\"Request body is too large.\"}", null);
                return;
            }
            int contentLength = uploadRequest ? 0 : (int) Math.max(0, declaredLength);
            byte[] body = method.equals("POST") && !uploadRequest ? readBytes(input, contentLength) : new byte[0];

            // The page itself carries no data, so it loads before the code is entered.
            if (path.equals("/") || path.equals("/index.html")) {
                respond(output, 200, "text/html; charset=utf-8", page(false), "Cache-Control: no-store\r\n");
                return;
            }
            // Old links that embedded the long token keep working.
            if (path.startsWith("/share/")) {
                String requestToken = path.substring("/share/".length());
                if (!constantTimeEquals(requestToken, token)) {
                    respond(output, 403, "text/plain; charset=utf-8", "This share link is invalid or expired.", null);
                    return;
                }
                respond(output, 200, "text/html; charset=utf-8", page(true), "Cache-Control: no-store\r\n");
                return;
            }
            if (path.equals("/health")) { respond(output, 200, "application/json", "{\"ok\":true}", null); return; }
            if (path.equals("/favicon.ico")) { writeHead(output, 204, "text/plain", 0, null, null); output.flush(); return; }

            // While locked out, no six-digit code is checked at all, not even the
            // right one; otherwise the lockout only slowed a guesser down without
            // stopping one. The long token (from the phone's own link) still works.
            if (looksLikeCodeAttempt(target) && !hasTokenCredential(target, headers) && codesLockedOut()) {
                respond(output, 429, "application/json; charset=utf-8",
                        "{\"error\":\"Too many wrong codes. Wait a minute and try again.\"}", "Retry-After: 60\r\n");
                return;
            }
            if (!authorized(target, headers)) {
                if (looksLikeCodeAttempt(target) && registerBadCode()) {
                    respond(output, 429, "application/json; charset=utf-8",
                            "{\"error\":\"Too many wrong codes. Wait a minute and try again.\"}", "Retry-After: 60\r\n");
                    return;
                }
                respond(output, 403, "application/json; charset=utf-8",
                        "{\"error\":\"Enter the code shown in PocketBridge on the phone.\"}", null);
                return;
            }

            if (path.equals("/api/open-vlc") && method.equals("GET")) {
                String helper = laptopHelperLink;
                Uri helperUri = Uri.parse(helper);
                String helperToken = helperUri.getQueryParameter("t");
                String mediaUrl = target.getQueryParameter("url");
                if (!"http".equalsIgnoreCase(helperUri.getScheme()) || helperUri.getHost() == null
                        || helperToken == null || helperToken.isEmpty() || mediaUrl == null
                        || !(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://"))) {
                    respond(output, 503, "text/plain; charset=utf-8",
                            "Paste and start the Windows helper link in Connect before using VLC.", null);
                    return;
                }
                String launch = helperUri.buildUpon().path("/open-vlc").clearQuery()
                        .appendQueryParameter("t", helperToken).appendQueryParameter("url", mediaUrl).build().toString();
                respond(output, 302, "text/plain; charset=utf-8", "Opening VLC",
                        "Location: " + launch + "\r\n");
                return;
            }

            if (path.equals("/api/open-with") && method.equals("GET")) {
                String helper = laptopHelperLink;
                Uri helperUri = Uri.parse(helper);
                String helperToken = helperUri.getQueryParameter("t");
                String mediaUrl = target.getQueryParameter("url");
                if (!"http".equalsIgnoreCase(helperUri.getScheme()) || helperUri.getHost() == null
                        || helperToken == null || helperToken.isEmpty() || mediaUrl == null
                        || !(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://"))) {
                    respond(output, 503, "text/plain; charset=utf-8",
                            "Start the Windows helper and paste its current link in Connect to choose a laptop player.", null);
                    return;
                }
                String launch = helperUri.buildUpon().path("/open-with").clearQuery()
                        .appendQueryParameter("t", helperToken).appendQueryParameter("url", mediaUrl).build().toString();
                respond(output, 302, "text/plain; charset=utf-8", "Choose a player",
                        "Location: " + launch + "\r\n");
                return;
            }

            if (path.equals("/api/upload") && method.equals("POST")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                if (!uploadAllowed(declaredLength)) {
                    respond(output, 413, "application/json; charset=utf-8", "{\"error\":\"Upload must include a valid, non-empty file size.\"}", null);
                    return;
                }
                String requested = target.getQueryParameter("name");
                String safeName = requested == null ? "shared-file" : requested.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
                if (safeName.isEmpty() || safeName.equals(".") || safeName.equals("..")) safeName = "shared-file";
                File inbox = new File(context.getFilesDir(), "received");
                if (!inbox.exists() && !inbox.mkdirs()) {
                    respond(output, 500, "application/json; charset=utf-8", "{\"error\":\"Could not create the receive folder.\"}", null);
                    return;
                }
                if (!hasEnoughStorage(inbox.getUsableSpace(), declaredLength)) {
                    respond(output, 507, "application/json; charset=utf-8", "{\"error\":\"The phone needs more free storage for this file.\"}", null);
                    return;
                }
                File destination = new File(inbox, System.currentTimeMillis() + "-" + safeName);
                long receivedBytes = 0;
                try (java.io.FileOutputStream file = new java.io.FileOutputStream(destination)) {
                    // A 1 MiB streaming buffer keeps multi-gigabyte hotspot uploads
                    // from paying a read/write round trip for every 64 KiB chunk.
                    byte[] buffer = new byte[1024 * 1024];
                    while (receivedBytes < declaredLength) {
                        int read = input.read(buffer, 0, (int) Math.min(buffer.length, declaredLength - receivedBytes));
                        if (read < 0) throw new IOException("The upload ended early.");
                        if (!hasEnoughStorage(inbox.getUsableSpace(), read)) throw new StorageFullException();
                        file.write(buffer, 0, read);
                        receivedBytes += read;
                        long remaining = declaredLength - receivedBytes;
                        if (remaining > 0 && !hasEnoughStorage(inbox.getUsableSpace(), remaining)) throw new StorageFullException();
                    }
                    file.getFD().sync();
                } catch (Exception uploadError) {
                    // Never leave a truncated file in the recipient's inbox.
                    //noinspection ResultOfMethodCallIgnored
                    destination.delete();
                    int status = uploadError instanceof StorageFullException ? 507 : 400;
                    String message = status == 507 ? "The phone ran out of free storage. Free space and try again." : "The upload did not finish. Try sending the file again.";
                    respond(output, status, "application/json; charset=utf-8", new JSONObject().put("error", message).toString(), null);
                    return;
                }
                ChatStore.appendFile(context, safeName, destination.getName(), receivedBytes, "laptop");
                rememberTransfer(safeName, "upload", receivedBytes, true);
                respond(output, 201, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("name", safeName).put("bytes", receivedBytes).toString(), null);
                return;
            }
            if (path.equals("/api/inbox") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                File inbox = new File(context.getFilesDir(), "received");
                org.json.JSONArray received = new org.json.JSONArray();
                File[] entries = inbox.listFiles(File::isFile);
                if (entries != null) {
                    java.util.Arrays.sort(entries, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                    for (File entry : entries) received.put(new JSONObject().put("name", entry.getName().replaceFirst("^[0-9]+-", ""))
                            .put("id", entry.getName()).put("size", entry.length()).put("modified", entry.lastModified()));
                }
                respond(output, 200, "application/json; charset=utf-8", new JSONObject().put("files", received).toString(), null);
                return;
            }
            if (path.equals("/api/messages") && method.equals("GET")) {
                String json = new JSONObject().put("messages", ChatStore.read(context)).toString();
                respond(output, 200, "application/json; charset=utf-8", json, "Cache-Control: no-store\r\n");
                return;
            }
            if (path.equals("/api/messages") && method.equals("POST")) {
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String text = request.optString("text", "").trim();
                if (text.isEmpty() || text.length() > 2000) {
                    respond(output, 400, "application/json; charset=utf-8", "{\"error\":\"Message must be between 1 and 2000 characters.\"}", null);
                    return;
                }
                ChatStore.append(context, text, request.optString("from", "laptop"));
                respond(output, 201, "application/json; charset=utf-8", "{\"ok\":true}", null);
                return;
            }
            if (routeDesk(socket, output, input, target, path, method, headers, body, declaredLength)) return;
            // The desk: shared clipboard + mirrored notifications + feature switches.
            // A switched-off feature is refused here, not just hidden in the UI.
            if (path.equals("/api/desk/status") && method.equals("GET")) {
                DeskStore.Clipboard clip = DeskStore.clipboard(context);
                JSONObject status = new JSONObject()
                        .put("ok", true)
                        .put("name", MdnsResponder.HOSTNAME)
                        .put("port", PORT)
                        .put("features", DeskStore.featuresJson(context))
                        .put("clipboardVersion", clip.version)
                        .put("clipboardSource", clip.source)
                        .put("notifications", DeskStore.notifications(context).length())
                        .put("battery", DeskActions.batteryJson(context))
                        .put("sharedFolder", DeskStore.sharedFolderName(context))
                        .put("helperLinked", !laptopHelperLink.isEmpty());
                respond(output, 200, "application/json; charset=utf-8", status.toString(), null);
                return;
            }
            if (path.equals("/api/desk/features") && method.equals("POST")) {
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String[] keys = {DeskStore.FEATURE_FILES, DeskStore.FEATURE_SCREEN,
                        DeskStore.FEATURE_CLIPBOARD, DeskStore.FEATURE_NOTIFICATIONS, DeskStore.FEATURE_REMOTE,
                        DeskStore.FEATURE_MESSAGES, DeskStore.FEATURE_CALLS,
                        DeskStore.FEATURE_CAMERA, DeskStore.FEATURE_MEDIA};
                for (String key : keys) {
                    if (request.has(key)) DeskStore.setFeatureEnabled(context, key, request.optBoolean(key, true));
                }
                respond(output, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("features", DeskStore.featuresJson(context)).toString(), null);
                return;
            }
            if (path.equals("/api/clipboard") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_CLIPBOARD)) return;
                respond(output, 200, "application/json; charset=utf-8",
                        DeskStore.clipboard(context).toJson().toString(), "Cache-Control: no-store\r\n");
                return;
            }
            if (path.equals("/api/clipboard") && method.equals("POST")) {
                if (!featureOn(output, DeskStore.FEATURE_CLIPBOARD)) return;
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String text = DeskStore.sanitiseClipboard(request.optString("text", ""));
                if (text == null) {
                    respond(output, 400, "application/json; charset=utf-8",
                            "{\"error\":\"Clipboard text is empty.\"}", null);
                    return;
                }
                DeskStore.Clipboard clip = DeskStore.setClipboard(context, text,
                        request.optString("source", "laptop"));
                respond(output, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("clipboard", clip.toJson()).toString(), null);
                return;
            }
            if (path.equals("/api/notifications") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_NOTIFICATIONS)) return;
                respond(output, 200, "application/json; charset=utf-8",
                        new JSONObject().put("notifications", DeskStore.notifications(context)).toString(),
                        "Cache-Control: no-store\r\n");
                return;
            }
            if (path.equals("/api/notifications") && method.equals("POST")) {
                if (!featureOn(output, DeskStore.FEATURE_NOTIFICATIONS)) return;
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                boolean added = DeskStore.addNotification(context,
                        request.optString("title", ""), request.optString("text", ""),
                        request.optString("package", ""));
                if (!added) {
                    respond(output, 400, "application/json; charset=utf-8",
                            "{\"error\":\"Notification needs a title or text.\"}", null);
                    return;
                }
                respond(output, 201, "application/json; charset=utf-8", "{\"ok\":true}", null);
                return;
            }
            if (path.startsWith("/api/inbox/") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String id = Uri.decode(path.substring("/api/inbox/".length()));
                if (id.contains("/") || id.contains("\\") || id.contains("..")) {
                    respond(output, 400, "text/plain", "Invalid file name", null); return;
                }
                File received = new File(new File(context.getFilesDir(), "received"), id);
                if (!received.isFile()) { respond(output, 404, "text/plain", "Received file not found", null); return; }
                String receivedName = id.replaceFirst("^[0-9]+-", "");
                // The real type lets the phone and the laptop open a received photo,
                // video or PDF directly instead of only offering a download.
                streamFile(output, method, headers, received, MediaTypeClassifier.mimeType(receivedName, null), receivedName);
                return;
            }

            if (path.startsWith("/api/video/compatible/") && (method.equals("GET") || method.equals("HEAD"))) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String key = Uri.decode(path.substring("/api/video/compatible/".length()));
                MediaRepository.Item item = media.find(key);
                if (item == null || !"video".equals(item.kind)) {
                    respond(output, 404, "application/json; charset=utf-8", "{\"error\":\"Video not found or media access is missing.\"}", null);
                    return;
                }
                try {
                    File compatible = videoCompatibility.makeBrowserCopy(item);
                    streamFile(output, method, headers, compatible, "video/mp4", item.name + ".browser.mp4");
                } catch (Exception conversionError) {
                    JSONObject failure = new JSONObject().put("error", conversionError.getMessage() == null
                            ? "The phone could not prepare this video for browser playback." : conversionError.getMessage());
                    respond(output, 422, "application/json; charset=utf-8", failure.toString(), null);
                } catch (LinkageError missingNativeCodec) {
                    respond(output, 422, "application/json; charset=utf-8",
                            "{\"error\":\"Video conversion is not available for this phone's processor. Download the original video instead.\"}", null);
                }
                return;
            }

            if (path.equals("/api/session") && method.equals("GET")) {
                respond(output, 200, "application/json", "{\"ok\":true}", null);
                return;
            }
            if (path.equals("/api/files") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String kind = target.getQueryParameter("kind");
                if (kind == null) kind = "all";
                int offset = queryInt(target, "offset", 0, 0, 20_000);
                int limit = queryInt(target, "limit", 120, 1, 5_000);
                MediaRepository.Page page = media.listPage(kind, offset, limit);
                JSONObject response = new JSONObject()
                        .put("files", media.listJson(page))
                        .put("nextOffset", page.nextOffset)
                        .put("hasMore", page.hasMore)
                        .put("access", media.accessJson());
                respond(output, 200, "application/json; charset=utf-8", response.toString(), null);
                return;
            }
            if (path.startsWith("/api/thumb/") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String key = Uri.decode(path.substring("/api/thumb/".length()));
                MediaRepository.Item item = media.find(key);
                if (item == null) { respond(output, 404, "text/plain", "Media not found or permission is missing", null); return; }
                byte[] preview = thumbnail(item);
                if (preview == null) { respond(output, 404, "text/plain", "No preview available", null); return; }
                writeHead(output, 200, "image/jpeg", preview.length,
                        "Cache-Control: private, max-age=3600\r\n", null);
                output.write(preview);
                output.flush();
                return;
            }
            if (path.startsWith("/api/preview/") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String key = Uri.decode(path.substring("/api/preview/".length()));
                MediaRepository.Item item = media.find(key);
                if (item == null) { respond(output, 404, "text/plain", "Media not found or permission is missing", null); return; }
                byte[] picture = preview(item);
                if (picture == null) { respond(output, 404, "text/plain", "No preview available", null); return; }
                writeHead(output, 200, "image/jpeg", picture.length,
                        "Cache-Control: private, max-age=3600\r\n", null);
                output.write(picture);
                output.flush();
                return;
            }
            if (path.equals("/api/zip") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                streamZip(output, target);
                return;
            }
            if (path.startsWith("/api/media/") && (method.equals("GET") || method.equals("HEAD"))) {
                if (!featureOn(output, DeskStore.FEATURE_FILES)) return;
                String key = Uri.decode(path.substring("/api/media/".length()));
                MediaRepository.Item item = media.find(key);
                if (item == null) { respond(output, 404, "text/plain", "Media not found or permission is missing", null); return; }
                streamMedia(output, method, headers, item);
                return;
            }
            if (path.equals("/api/screen/status") && method.equals("GET")) {
                JSONObject state = new JSONObject().put("ready", ScreenCaptureService.isRunning())
                        .put("iceState", ScreenCaptureService.getIceState())
                        .put("frames", ScreenCaptureService.framesSent())
                        .put("lastFrameAgeMs", ScreenCaptureService.lastFrameAgeMs())
                        .put("capture", ScreenCaptureService.captureDescription());
                String setupError = ScreenCaptureService.getSetupError();
                if (setupError != null) state.put("error", setupError);
                String offerError = ScreenCaptureService.getLastOfferError();
                if (offerError != null) state.put("offerError", offerError);
                respond(output, 200, "application/json; charset=utf-8", state.toString(), null);
                return;
            }
            if (path.equals("/api/screen/mjpeg") && method.equals("GET")) {
                if (!featureOn(output, DeskStore.FEATURE_SCREEN)) return;
                if (!ScreenCaptureService.isRunning()) {
                    String setupError = ScreenCaptureService.getSetupError();
                    JSONObject refusal = new JSONObject().put("error", setupError == null || setupError.isEmpty()
                            ? "Start Share phone screen on the phone and approve Android's capture prompt first."
                            : setupError);
                    respond(output, 409, "application/json; charset=utf-8", refusal.toString(), null);
                    return;
                }
                // WebRTC is the low-latency path. Only allocate and encode JPEGs
                // while a browser is actually reading the compatibility stream.
                ScreenCaptureService.mjpegViewerStarted();
                screenStreams.addLast(socket);
                // One laptop reconnecting must not pile up streams: past the limit
                // the oldest stream is closed and its worker returns to the pool.
                while (screenStreams.size() > MAX_SCREEN_STREAMS) {
                    Socket oldest = screenStreams.pollFirst();
                    if (oldest == null || oldest == socket) break;
                    try { oldest.close(); } catch (IOException ignoredClose) { }
                }
                try {
                    streamScreen(socket, output);
                } finally {
                    screenStreams.remove(socket);
                    streamWrites.remove(socket);
                    ScreenCaptureService.mjpegViewerEnded();
                }
                return;
            }
            if (path.equals("/api/screen/offer") && method.equals("POST")) {
                if (!featureOn(output, DeskStore.FEATURE_SCREEN)) return;
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String sdp = request.optString("sdp", "");
                String answer = ScreenCaptureService.answerOffer(sdp);
                if (answer == null) {
                    String error = ScreenCaptureService.getLastOfferError();
                    JSONObject failure = new JSONObject().put("error", error == null
                            ? "Screen setup did not finish. Restart screen sharing on the phone and try again."
                            : error);
                    respond(output, 409, "application/json; charset=utf-8", failure.toString(), null);
                    return;
                }
                JSONObject response = new JSONObject().put("type", "answer").put("sdp", answer);
                respond(output, 200, "application/json", response.toString(), null);
                return;
            }
            if (path.equals("/api/screen/stop") && method.equals("POST")) {
                ScreenCaptureService.stopPeer();
                respond(output, 200, "application/json", "{\"ok\":true}", null);
                return;
            }
            respond(output, 404, "text/plain; charset=utf-8", "Not found", null);
        } catch (Exception error) {
            android.util.Log.w("PocketBridge", "HTTP client closed", error);
        }
    }

    /**
     * @param withToken only the legacy /share/<token> link embeds the long token;
     *                  the plain / page must never leak it, because anyone on the
     *                  network can load / and read the source.
     */
    private String page(boolean withToken) throws Exception {
        byte[] html;
        try (InputStream asset = context.getAssets().open("www/index.html")) { html = readAll(asset); }
        return new String(html, StandardCharsets.UTF_8).replace("__POCKETBRIDGE_TOKEN__", withToken ? token : "");
    }

    /** Accepts the short code, the legacy long token, or a bearer token. */
    private boolean authorized(Uri target, Map<String, String> headers) {
        String suppliedCode = target.getQueryParameter("code");
        if (suppliedCode != null && constantTimeEquals(code, suppliedCode.trim())) return true;
        String suppliedToken = target.getQueryParameter("token");
        if (suppliedToken != null && constantTimeEquals(token, suppliedToken)) return true;
        String auth = headers.get("authorization");
        return auth != null && constantTimeEquals("Bearer " + token, auth);
    }

    private static boolean looksLikeCodeAttempt(Uri target) {
        String suppliedCode = target.getQueryParameter("code");
        return suppliedCode != null && !suppliedCode.trim().isEmpty();
    }

    private boolean hasTokenCredential(Uri target, Map<String, String> headers) {
        String suppliedToken = target.getQueryParameter("token");
        if (suppliedToken != null && constantTimeEquals(token, suppliedToken)) return true;
        String auth = headers.get("authorization");
        return auth != null && constantTimeEquals("Bearer " + token, auth);
    }

    /** Counts one wrong code; true when that makes the window go over the limit. */
    private synchronized boolean registerBadCode() {
        long now = System.currentTimeMillis();
        if (now - badCodeWindowStart > BAD_CODE_WINDOW_MS) {
            badCodeWindowStart = now;
            badCodes.set(0);
        }
        return badCodes.incrementAndGet() > MAX_BAD_CODES_PER_WINDOW;
    }

    /** True while the wrong-code limit for the current window has been passed. */
    private synchronized boolean codesLockedOut() {
        long now = System.currentTimeMillis();
        if (now - badCodeWindowStart > BAD_CODE_WINDOW_MS) {
            badCodeWindowStart = now;
            badCodes.set(0);
            return false;
        }
        return badCodes.get() > MAX_BAD_CODES_PER_WINDOW;
    }

    /** Cached JPEG preview so the browser grid never downloads full-size originals. */
    private byte[] thumbnail(MediaRepository.Item item) {
        byte[] cached = thumbCache.get(item.key);
        if (cached != null) return cached;
        byte[] built = buildThumbnail(item);
        if (built != null) thumbCache.put(item.key, built);
        return built;
    }

    /** Larger JPEG for the photo viewer, cached separately from the grid thumbnails. */
    private byte[] preview(MediaRepository.Item item) {
        byte[] cached = previewCache.get(item.key);
        if (cached != null) return cached;
        byte[] built = buildPreview(item);
        if (built != null) previewCache.put(item.key, built);
        return built;
    }

    private byte[] buildThumbnail(MediaRepository.Item item) {
        // One page can ask for a hundred thumbnails at once. Running a decoder for
        // each of them in parallel exhausts the phone's memory, which is what made
        // video previews fail to load. Build at most two at a time.
        THUMB_SLOTS.acquireUninterruptibly();
        try {
            return buildThumbnailNow(item);
        } finally {
            THUMB_SLOTS.release();
        }
    }

    private byte[] buildThumbnailNow(MediaRepository.Item item) {
        try {
            if ("video".equals(item.kind)) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    try {
                        Bitmap frame = context.getContentResolver().loadThumbnail(item.uri,
                                new android.util.Size(THUMB_TARGET * 2, THUMB_TARGET * 2), null);
                        if (frame != null) return compress(orient(null, frame, THUMB_TARGET, false), 82);
                    } catch (Exception ignored) { /* vendor providers can omit MediaStore previews */ }
                }
                return videoFrameThumbnail(item);
            }
            if ("audio".equals(item.kind)) return audioArtwork(item);
            Bitmap bitmap = decodeImage(item, THUMB_TARGET, false);
            if (bitmap == null && android.os.Build.VERSION.SDK_INT >= 29) {
                // Formats BitmapFactory cannot read (some HEIC or AVIF files) usually
                // still have a thumbnail in the media store.
                try {
                    bitmap = context.getContentResolver().loadThumbnail(item.uri,
                            new android.util.Size(THUMB_TARGET * 2, THUMB_TARGET * 2), null);
                } catch (Exception ignored) { }
                if (bitmap != null) return compress(orient(null, bitmap, THUMB_TARGET, false), 82);
            }
            if (bitmap == null) return null;
            return compress(orient(item, bitmap, THUMB_TARGET, false), 82);
        } catch (Exception | OutOfMemoryError error) {
            return null;
        }
    }

    /** Album art embedded in an audio file, so music shows a picture like videos do. */
    private byte[] audioArtwork(MediaRepository.Item item) {
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        try {
            try { retriever.setDataSource(context, item.uri); }
            catch (Exception uriFailed) {
                try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(item.uri, "r")) {
                    if (descriptor == null) return null;
                    retriever.setDataSource(descriptor.getFileDescriptor());
                }
            }
            byte[] embedded = retriever.getEmbeddedPicture();
            if (embedded == null || embedded.length == 0) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(embedded, 0, embedded.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_TARGET) sample *= 2;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            Bitmap art = BitmapFactory.decodeByteArray(embedded, 0, embedded.length, options);
            if (art == null) return null;
            return compress(orient(null, art, THUMB_TARGET, false), 82);
        } catch (Exception | OutOfMemoryError error) {
            return null;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    private byte[] buildPreview(MediaRepository.Item item) {
        try {
            Bitmap bitmap = decodeImage(item, PREVIEW_TARGET, true);
            if (bitmap == null && android.os.Build.VERSION.SDK_INT >= 29) {
                try {
                    bitmap = context.getContentResolver().loadThumbnail(item.uri,
                            new android.util.Size(PREVIEW_TARGET, PREVIEW_TARGET), null);
                } catch (Exception ignored) { }
                if (bitmap != null) return compress(orient(null, bitmap, PREVIEW_TARGET, true), 86);
            }
            if (bitmap == null) return null;
            return compress(orient(item, bitmap, PREVIEW_TARGET, true), 86);
        } catch (Exception | OutOfMemoryError error) {
            return null;
        }
    }

    /**
     * Decodes an image that is still at least {@code target} pixels on the chosen
     * side: the shorter side for grid thumbnails, the longer side for the viewer.
     */
    private Bitmap decodeImage(MediaRepository.Item item, int target, boolean longSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream probe = context.getContentResolver().openInputStream(item.uri)) {
            if (probe == null) return null;
            BitmapFactory.decodeStream(probe, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (true) {
            int w = bounds.outWidth / (sample * 2);
            int h = bounds.outHeight / (sample * 2);
            int side = longSide ? Math.max(w, h) : Math.min(w, h);
            if (side < target) break;
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try (InputStream stream = context.getContentResolver().openInputStream(item.uri)) {
            if (stream == null) return null;
            return BitmapFactory.decodeStream(stream, null, options);
        }
    }

    /**
     * Applies the EXIF rotation (when an item is given) and shrinks the bitmap so
     * the chosen side equals {@code target}. Bitmaps already smaller are kept.
     */
    private Bitmap orient(MediaRepository.Item item, Bitmap source, int target, boolean longSide) {
        if (source.getConfig() == Bitmap.Config.HARDWARE) {
            // Hardware bitmaps cannot be resized or rotated on the CPU; make a software copy first.
            Bitmap software = source.copy(Bitmap.Config.ARGB_8888, false);
            if (software == null) return source;
            source.recycle();
            source = software;
        }
        int rotation = item == null ? 0 : readRotation(item);
        int side = longSide ? Math.max(source.getWidth(), source.getHeight()) : Math.min(source.getWidth(), source.getHeight());
        float scale = side > target ? (float) target / side : 1f;
        if (rotation == 0 && scale == 1f) return source;
        Matrix matrix = new Matrix();
        if (rotation != 0) matrix.postRotate(rotation);
        if (scale != 1f) matrix.postScale(scale, scale);
        Bitmap result = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
        if (result != source) source.recycle();
        return result;
    }

    /** Uses a frame from the original video when the device's thumbnail provider fails. */
    private byte[] videoFrameThumbnail(MediaRepository.Item item) {
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        boolean prepared = false;
        try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(item.uri, "r")) {
            // Some providers hand back a pipe instead of a real file, and a descriptor
            // that cannot seek makes the retriever fail. Fall back to the content URI,
            // which lets Android resolve it itself.
            if (descriptor != null) {
                try { retriever.setDataSource(descriptor.getFileDescriptor()); prepared = true; }
                catch (Exception ignoredDescriptor) { prepared = false; }
            }
            if (!prepared) {
                try { retriever.setDataSource(context, item.uri); prepared = true; }
                catch (Exception ignoredUri) { return null; }
            }
            // A frame a little way in avoids the black or fading-in first frame
            // that many videos start with.
            long timeUs = 0;
            try {
                long durationMs = Long.parseLong(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                timeUs = durationMs > 2000 ? 1_000_000L : durationMs * 500L;
            } catch (Exception ignoredDuration) { }
            Bitmap frame = retriever.getFrameAtTime(timeUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null && timeUs != 0) frame = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) {
                // A video whose only sync frames sit far away can still be read with
                // the non-sync option, which decodes forward from the nearest keyframe.
                frame = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST);
            }
            if (frame == null) return null;
            return compress(orient(null, frame, THUMB_TARGET, false), 82);
        } catch (Exception | OutOfMemoryError error) {
            return null;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    private int readRotation(MediaRepository.Item item) {
        try (InputStream stream = context.getContentResolver().openInputStream(item.uri)) {
            if (stream == null) return 0;
            android.media.ExifInterface exif = new android.media.ExifInterface(stream);
            int orientation = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL);
            if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_270) return 270;
            return 0;
        } catch (Exception error) {
            return 0;
        }
    }

    private static byte[] compress(Bitmap bitmap, int quality) {
        if (bitmap == null) return null;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out);
            return out.toByteArray();
        } catch (Exception error) {
            return null;
        } finally {
            bitmap.recycle();
        }
    }

    private void streamMedia(OutputStream output, String method, Map<String, String> headers, MediaRepository.Item item) throws Exception {
        long total = Math.max(0, item.size);
        if (total == 0) {
            // A provider can expose a readable file but omit its size. Do not
            // send Content-Length: 0, which makes video playback fail instantly.
            String safeName = item.name.replace("\"", "_").replace("\r", "_").replace("\n", "_");
            writeHead(output, 200, item.mime, -1,
                    "Content-Disposition: inline; filename=\"" + safeName + "\"\r\n", null);
            output.flush();
            if (!method.equals("HEAD")) copyMediaRange(output, item, 0, Long.MAX_VALUE);
            return;
        }
        ByteRange range = ByteRange.parse(headers.get("range"), total);
        if (range.unsatisfiable) {
            writeHead(output, 416, "text/plain", 0, "Content-Range: bytes */" + total + "\r\n", null);
            return;
        }
        long start = range.start;
        long end = range.end;
        boolean partial = range.partial;
        long length = total == 0 ? 0 : end - start + 1;
        String safeName = item.name.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String encodedName = URLEncoder.encode(item.name, "UTF-8").replace("+", "%20");
        String extra = "Accept-Ranges: bytes\r\nCache-Control: private, max-age=300\r\nContent-Disposition: inline; filename=\"" + safeName + "\"; filename*=UTF-8''" + encodedName + "\r\n";
        if (partial) extra += "Content-Range: bytes " + start + "-" + end + "/" + total + "\r\n";
        writeHead(output, partial ? 206 : 200, item.mime, length, extra, null);
        output.flush();
        if (method.equals("HEAD") || length == 0) return;
        copyMediaRange(output, item, start, length);
    }

    private void streamFile(OutputStream output, String method, Map<String, String> headers, File file,
                            String mime, String downloadName) throws Exception {
        long total = file.length();
        ByteRange range = ByteRange.parse(headers.get("range"), total);
        if (range.unsatisfiable) {
            writeHead(output, 416, "text/plain", 0, "Content-Range: bytes */" + total + "\r\n", null);
            return;
        }
        long length = total == 0 ? 0 : range.end - range.start + 1;
        String safeName = downloadName.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String extra = "Accept-Ranges: bytes\r\nCache-Control: private, max-age=3600\r\nContent-Disposition: inline; filename=\"" + safeName + "\"\r\n";
        if (range.partial) extra += "Content-Range: bytes " + range.start + "-" + range.end + "/" + total + "\r\n";
        writeHead(output, range.partial ? 206 : 200, mime, length, extra, null);
        output.flush();
        if (method.equals("HEAD") || length == 0) return;
        try (FileInputStream input = new FileInputStream(file)) {
            input.getChannel().position(range.start);
            copyBytes(input, output, length);
        }
    }

    /**
     * Sends the newest JPEG frame whenever one is ready. Frames produced while
     * a write is still going are skipped, never queued, so a slow link shows a
     * lower frame rate instead of an ever-growing delay.
     */
    private void streamScreen(Socket socket, OutputStream output) throws Exception {
        // Do not stop/start the MediaProjection capture on viewer connection.
        // Rebuilding its virtual display stalls the first frame on some phones.
        ScreenCaptureService.JpegFrame frame = ScreenCaptureService.awaitJpegFrame(-1, 6000);
        if (frame == null) {
            respond(output, 503, "application/json; charset=utf-8",
                    "{\"error\":\"Android did not produce a screen frame. Stop screen sharing on the phone, start it again, and retry.\"}", null);
            return;
        }
        writeHead(output, 200, "multipart/x-mixed-replace; boundary=pocketbridge-frame", -1,
                "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n", null);
        long lastSequence = frame.sequence;
        byte[] lastBytes = frame.bytes;
        timedFrameWrite(socket, output, lastBytes);
        long lastWrite = android.os.SystemClock.elapsedRealtime();
        while (running.get() && ScreenCaptureService.isRunning() && !socket.isClosed()) {
            ScreenCaptureService.JpegFrame next = ScreenCaptureService.awaitJpegFrame(lastSequence, 250);
            if (next == null && ScreenCaptureService.mjpegViewers() > 0) {
                // The encoder can be switched off by a direct WebRTC viewer
                // connecting; this viewer still needs it.
                ScreenCaptureService.prepareMjpegFallback();
            }
            boolean wrote = false;
            if (next != null) {
                lastSequence = next.sequence;
                lastBytes = next.bytes;
                timedFrameWrite(socket, output, lastBytes);
                lastWrite = android.os.SystemClock.elapsedRealtime();
                wrote = true;
            }
            // Android only hands over a frame when the screen changes, so a still
            // screen would leave the browser on one frozen picture and could let
            // the connection look dead. Repeat the last picture now and then.
            if (!wrote && android.os.SystemClock.elapsedRealtime() - lastWrite >= 700) {
                timedFrameWrite(socket, output, lastBytes);
                lastWrite = android.os.SystemClock.elapsedRealtime();
            }
        }
        output.write("--pocketbridge-frame--\r\n".getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    private void timedFrameWrite(Socket socket, OutputStream output, byte[] jpeg) throws IOException {
        streamWrites.put(socket, android.os.SystemClock.elapsedRealtime());
        try {
            writeMjpegFrame(output, jpeg);
        } finally {
            streamWrites.remove(socket);
        }
    }

    static void writeMjpegFrame(OutputStream output, byte[] jpeg) throws IOException {
        output.write("--pocketbridge-frame\r\nContent-Type: image/jpeg\r\nContent-Length: ".getBytes(StandardCharsets.US_ASCII));
        output.write(Integer.toString(jpeg.length).getBytes(StandardCharsets.US_ASCII));
        output.write("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        output.write(jpeg);
        output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    /**
     * Streams the chosen files as one ZIP so a whole selection downloads in a
     * single click. Photos and videos are already compressed, so entries are
     * written without recompression, which keeps the phone fast.
     */
    private void streamZip(OutputStream output, Uri target) throws Exception {
        String ids = target.getQueryParameter("ids");
        List<MediaRepository.Item> items = new ArrayList<>();
        if (ids != null) {
            for (String id : ids.split(",")) {
                if (items.size() >= MAX_ZIP_FILES) break;
                MediaRepository.Item item = media.find(id.trim());
                if (item != null) items.add(item);
            }
        }
        if (items.isEmpty()) {
            respond(output, 404, "application/json; charset=utf-8", "{\"error\":\"None of the selected files are available.\"}", null);
            return;
        }
        // The size is not known up front, so the body runs until the connection closes.
        writeHead(output, 200, "application/zip", -1,
                "Content-Disposition: attachment; filename=\"PocketBridge-files.zip\"\r\n", null);
        output.flush();
        ZipOutputStream zip = new ZipOutputStream(output);
        zip.setLevel(Deflater.NO_COMPRESSION);
        Set<String> used = new HashSet<>();
        for (MediaRepository.Item item : items) {
            zip.putNextEntry(new ZipEntry(uniqueEntryName(item.name, used)));
            copyMediaRange(zip, item, 0, Long.MAX_VALUE);
            zip.closeEntry();
        }
        zip.finish();
        output.flush();
    }

    static String uniqueEntryName(String name, Set<String> used) {
        String clean = name == null ? "file" : name.replace('/', '_').replace('\\', '_').trim();
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) clean = "file";
        String candidate = clean;
        int dot = clean.lastIndexOf('.');
        String base = dot > 0 ? clean.substring(0, dot) : clean;
        String extension = dot > 0 ? clean.substring(dot) : "";
        int counter = 2;
        while (!used.add(candidate)) candidate = base + " (" + counter++ + ")" + extension;
        return candidate;
    }

    private void copyMediaRange(OutputStream output, MediaRepository.Item item, long start, long length) throws Exception {
        ParcelFileDescriptor descriptor = null;
        FileInputStream file = null;
        try {
            try { descriptor = context.getContentResolver().openFileDescriptor(item.uri, "r"); }
            catch (IOException unavailableDescriptor) { /* fall back to the stream API */ }
            if (descriptor != null) {
                file = new FileInputStream(descriptor.getFileDescriptor());
                FileChannel channel = file.getChannel();
                boolean seekable = false;
                try { channel.position(start); seekable = true; }
                catch (IOException notSeekable) { /* provider returned a pipe */ }
                if (seekable) {
                    copyBytes(file, output, length);
                    return;
                }
            }
        } finally {
            try { if (file != null) file.close(); } catch (Exception ignored) { }
            try { if (descriptor != null) descriptor.close(); } catch (Exception ignored) { }
        }
        try (InputStream fallback = context.getContentResolver().openInputStream(item.uri)) {
            if (fallback == null) return;
            skipFully(fallback, start);
            copyBytes(fallback, output, length);
        }
    }

    private static void copyBytes(InputStream input, OutputStream output, long length) throws IOException {
        byte[] buffer = new byte[512 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) break;
            output.write(buffer, 0, read);
            remaining -= read;
        }
        output.flush();
    }

    private static void skipFully(InputStream input, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped <= 0) { if (input.read() < 0) break; skipped = 1; }
            remaining -= skipped;
        }
    }

    private static int queryInt(Uri target, String name, int fallback, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(target.getQueryParameter(name)))); }
        catch (Exception ignored) { return fallback; }
    }

    static final class ByteRange {
        final long start;
        final long end;
        final boolean partial;
        final boolean unsatisfiable;

        private ByteRange(long start, long end, boolean partial, boolean unsatisfiable) {
            this.start = start; this.end = end; this.partial = partial; this.unsatisfiable = unsatisfiable;
        }

        static ByteRange parse(String header, long total) {
            if (header == null || !header.startsWith("bytes=") || total <= 0 || header.indexOf(',') >= 0) {
                return new ByteRange(0, Math.max(0, total - 1), false, false);
            }
            String[] bounds = header.substring(6).trim().split("-", 2);
            if (bounds.length != 2) return new ByteRange(0, Math.max(0, total - 1), false, false);
            try {
                long start;
                long end;
                if (bounds[0].isEmpty()) {
                    long suffix = Long.parseLong(bounds[1]);
                    if (suffix <= 0) return new ByteRange(0, 0, false, true);
                    start = Math.max(0, total - suffix);
                    end = total - 1;
                } else {
                    start = Long.parseLong(bounds[0]);
                    end = bounds[1].isEmpty() ? total - 1 : Math.min(total - 1, Long.parseLong(bounds[1]));
                }
                if (start < 0 || start >= total || end < start) return new ByteRange(0, 0, false, true);
                return new ByteRange(start, end, true, false);
            } catch (NumberFormatException malformed) {
                return new ByteRange(0, Math.max(0, total - 1), false, false);
            }
        }
    }

    private static void respond(OutputStream output, int status, String contentType, String body, String extra) throws Exception {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        writeHead(output, status, contentType, data.length, extra, null);
        output.write(data);
        output.flush();
    }

    static String reasonPhrase(int status) {
        switch (status) {
            case 200: return "OK";
            case 302: return "Found";
            case 201: return "Created";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 413: return "Payload Too Large";
            case 416: return "Range Not Satisfiable";
            case 422: return "Unprocessable Entity";
            case 429: return "Too Many Requests";
            case 500: return "Internal Server Error";
            case 503: return "Service Unavailable";
            default: return status >= 500 ? "Server Error" : "Bad Request";
        }
    }

    static void writeHead(OutputStream output, int status, String type, long length, String extra, String unused) throws Exception {
        String reason = reasonPhrase(status);
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n" +
                "Content-Type: " + type + "\r\n" +
                (length >= 0 ? "Content-Length: " + length + "\r\n" : "") +
                ((extra != null && extra.toLowerCase(java.util.Locale.ROOT).contains("cache-control:")) ? "" : "Cache-Control: no-store\r\n") +
                "Connection: close\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                (extra == null ? "" : extra) + "\r\n";
        output.write(headers.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> readHeaders(InputStream input) throws Exception {
        Map<String, String> headers = new HashMap<>();
        String line;
        int count = 0;
        while ((line = readLine(input, 8192)) != null && !line.isEmpty() && count++ < 100) {
            int colon = line.indexOf(':');
            if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
        }
        return headers;
    }

    private static String readLine(InputStream input, int limit) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') break;
            if (value != '\r') output.write(value);
            if (output.size() > limit) throw new IllegalArgumentException("HTTP header line too long");
        }
        if (value == -1 && output.size() == 0) return null;
        return output.toString("UTF-8");
    }

    private static byte[] readBytes(InputStream input, int length) throws Exception {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(result, offset, length - offset);
            if (read < 0) break;
            offset += read;
        }
        if (offset == length) return result;
        byte[] shortened = new byte[offset];
        System.arraycopy(result, 0, shortened, 0, offset);
        return shortened;
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    private static final class StorageFullException extends IOException {
        StorageFullException() { super("Not enough free storage for the remaining file."); }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) return false;
        return java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ desk routes (phone features for the PC)

    private static final String JSON_CT = "application/json; charset=utf-8";

    private static JSONObject parseBody(byte[] body) {
        if (body == null || body.length == 0) return new JSONObject();
        try {
            return new JSONObject(new String(body, StandardCharsets.UTF_8));
        } catch (Exception invalid) {
            return new JSONObject();
        }
    }

    private static void jsonOut(OutputStream output, int status, String json) throws Exception {
        respond(output, status, JSON_CT, json, "Cache-Control: no-store\r\n");
    }

    private static void jsonError(OutputStream output, int status, String message) throws Exception {
        jsonOut(output, status, new JSONObject().put("error", message).toString());
    }

    private static String parentOf(String sub) {
        if (sub == null) return "";
        String cleaned = sub.replace('\\', '/');
        while (cleaned.endsWith("/")) cleaned = cleaned.substring(0, cleaned.length() - 1);
        int slash = cleaned.lastIndexOf('/');
        return slash <= 0 ? "" : cleaned.substring(0, slash);
    }

    private static String lastSegment(String sub) {
        if (sub == null) return "";
        String cleaned = sub.replace('\\', '/');
        while (cleaned.endsWith("/")) cleaned = cleaned.substring(0, cleaned.length() - 1);
        int slash = cleaned.lastIndexOf('/');
        return slash < 0 ? cleaned : cleaned.substring(slash + 1);
    }

    private void rememberTransfer(String name, String direction, long size, boolean ok) {
        try {
            DeskStore.recordTransfer(context, name, direction, size, ok);
        } catch (Exception ignored) {
            // The transfer itself already succeeded; bookkeeping must not fail it.
        }
    }

    /** Routes that serve phone-side desk features. Returns true when handled. */
    private boolean routeDesk(Socket socket, OutputStream output, BufferedInputStream input, Uri target, String path,
                              String method, Map<String, String> headers, byte[] body,
                              long declaredLength) throws Exception {
        path = path.length() > 1 && path.endsWith("/")
                ? path.substring(0, path.length() - 1) : path;
        if (path.equals("/api/transfers")) {
            if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
            jsonOut(output, 200, new JSONObject()
                    .put("transfers", DeskStore.transfers(context)).toString());
            return true;
        }
        if (path.startsWith("/api/files")) {
            if (!featureOn(output, DeskStore.FEATURE_FILES)) return true;
            return routePhoneFiles(socket, input, target, path, method, headers, body, declaredLength);
        }
        if (path.startsWith("/api/desk/action/")) {
            return routeDeskAction(output, path, method, body);
        }
        if (path.startsWith("/api/sms") || path.startsWith("/api/calls")) {
            boolean sms = path.startsWith("/api/sms");
            if (!featureOn(output, sms ? DeskStore.FEATURE_MESSAGES : DeskStore.FEATURE_CALLS)) return true;
            return routeTelephony(output, target, path, method, body, sms);
        }
        if (path.equals("/api/camera/stream")) {
            if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
            if (!featureOn(output, DeskStore.FEATURE_CAMERA)) return true;
            streamCamera(socket, output);
            return true;
        }
        if (path.equals("/api/media")) {
            if (!featureOn(output, DeskStore.FEATURE_MEDIA)) return true;
            if (method.equals("GET")) {
                jsonOut(output, 200, MediaSessionControl.snapshot(context).toString());
            } else if (method.equals("POST")) {
                JSONObject request = parseBody(body);
                boolean ok = MediaSessionControl.control(context, request.optString("action", ""));
                jsonOut(output, ok ? 200 : 400, new JSONObject()
                        .put("ok", ok).put("session", MediaSessionControl.snapshot(context)).toString());
            } else {
                jsonError(output, 405, "GET or POST only.");
            }
            return true;
        }
        if (path.equals("/api/notification/dismiss") || path.equals("/api/notification/reply")) {
            if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
            if (!featureOn(output, DeskStore.FEATURE_NOTIFICATIONS)) return true;
            JSONObject request = parseBody(body);
            String key = request.optString("key", "");
            String pkg = request.optString("package", "");
            int id = request.optInt("id", 0);
            String tag = request.optString("tag", "");
            boolean ok = path.endsWith("dismiss")
                    ? PocketBridgeNotificationListener.dismiss(key, pkg, id, tag)
                    : PocketBridgeNotificationListener.reply(key, pkg, id, tag, request.optString("text", ""));
            if (ok) {
                jsonOut(output, 200, "{\"ok\":true}");
            } else {
                jsonError(output, 404,
                        "That notification is no longer on the phone (or reply is unavailable).");
            }
            return true;
        }
        if (path.equals("/api/notifications/rules")) {
            if (method.equals("GET")) {
                org.json.JSONArray muted = new org.json.JSONArray();
                for (String pkg : DeskStore.mutedPackages(context)) muted.put(pkg);
                jsonOut(output, 200, new JSONObject().put("muted", muted).toString());
                return true;
            }
            if (!method.equals("POST")) { jsonError(output, 405, "GET or POST only."); return true; }
            JSONObject request = parseBody(body);
            String pkg = request.optString("package", "");
            if (pkg.isEmpty()) { jsonError(output, 400, "A package name is required."); return true; }
            DeskStore.setMuted(context, pkg, request.optBoolean("muted", false));
            jsonOut(output, 200, "{\"ok\":true}");
            return true;
        }
        return false;
    }

    private boolean routeDeskAction(OutputStream output, String path, String method, byte[] body) throws Exception {
        switch (path) {
            case "/api/desk/action/notify": {
                if (!featureOn(output, DeskStore.FEATURE_NOTIFICATIONS)) return true;
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                JSONObject request = parseBody(body);
                String title = request.optString("title", "PocketBridge");
                String text = request.optString("text", "");
                if (title.trim().isEmpty() && text.trim().isEmpty()) {
                    jsonError(output, 400, "Nothing to show.");
                    return true;
                }
                DeskActions.postNotification(context, title, text);
                jsonOut(output, 200, "{\"ok\":true}");
                return true;
            }
            case "/api/desk/action/ring": {
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                boolean ok = DeskActions.ring(context);
                jsonOut(output, ok ? 200 : 500, new JSONObject().put("ok", ok).toString());
                return true;
            }
            case "/api/desk/action/stop-ring": {
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                DeskActions.stopRing();
                jsonOut(output, 200, "{\"ok\":true}");
                return true;
            }
            case "/api/desk/action/torch": {
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                boolean on = parseBody(body).optBoolean("on", false);
                boolean ok = DeskActions.setTorch(context, on);
                jsonOut(output, ok ? 200 : 500, new JSONObject().put("ok", ok).put("on", on).toString());
                return true;
            }
            case "/api/desk/action/volume": {
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                JSONObject request = parseBody(body);
                int percent = request.has("percent") ? request.optInt("percent", -1) : -1;
                int level = percent < 0 ? DeskActions.volumePercent(context)
                        : DeskActions.setVolumePercent(context, percent);
                jsonOut(output, 200, new JSONObject().put("ok", true).put("percent", level).toString());
                return true;
            }
            default:
                return false;
        }
    }

    private boolean routeTelephony(OutputStream output, Uri target, String path, String method,
                                   byte[] body, boolean sms) throws Exception {
        if (sms) {
            if (path.equals("/api/sms/threads")) {
                if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
                try {
                    jsonOut(output, 200, new JSONObject().put("threads", PhoneTelephony.threads(context)).toString());
                } catch (SecurityException denied) {
                    jsonError(output, 403, "SMS access is not granted on the phone yet — allow it in PocketBridge (Overview).");
                }
                return true;
            }
            if (path.equals("/api/sms/messages")) {
                if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
                String threadText = target.getQueryParameter("thread");
                long threadId;
                try {
                    threadId = Long.parseLong(threadText == null ? "" : threadText.trim());
                } catch (Exception invalid) {
                    jsonError(output, 400, "A numeric thread id is required.");
                    return true;
                }
                try {
                    jsonOut(output, 200, new JSONObject()
                            .put("messages", PhoneTelephony.threadMessages(context, threadId, 200)).toString());
                } catch (SecurityException denied) {
                    jsonError(output, 403, "SMS access is not granted on the phone yet — allow it in PocketBridge (Overview).");
                }
                return true;
            }
            if (path.equals("/api/sms/send")) {
                if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
                JSONObject request = parseBody(body);
                String to = request.optString("to", "");
                String text = request.optString("text", "");
                if (to.trim().isEmpty() || text.trim().isEmpty()) {
                    jsonError(output, 400, "A number and a message are required.");
                    return true;
                }
                try {
                    PhoneTelephony.sendSms(context, to, text);
                    jsonOut(output, 200, "{\"ok\":true}");
                } catch (SecurityException denied) {
                    jsonError(output, 403, "SMS access is not granted on the phone yet — allow it in PocketBridge (Overview).");
                } catch (Exception failed) {
                    jsonError(output, 500, failed.getMessage() == null ? "Sending failed." : failed.getMessage());
                }
                return true;
            }
            return false;
        }
        if (path.equals("/api/calls")) {
            if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
            try {
                jsonOut(output, 200, new JSONObject()
                        .put("calls", PhoneTelephony.calls(context, 100))
                        .put("battery", DeskActions.batteryJson(context))
                        .put("storageFree", DeskActions.storageFreeBytes(context)).toString());
            } catch (SecurityException denied) {
                jsonError(output, 403, "Call log access is not granted on the phone yet — allow it in PocketBridge (Overview).");
            }
            return true;
        }
        return false;
    }

    /** Resolves a shared-folder path, writing the right error and returning null on trouble. */
    private DocumentFile resolveShared(OutputStream output, String sub) throws Exception {
        if (PhoneFolder.cleanSegments(sub) == null) {
            jsonError(output, 400, "That path is not valid inside the shared folder.");
            return null;
        }
        if (PhoneFolder.root(context) == null) {
            jsonError(output, 409, "No shared folder is picked on the phone yet — pick one in PocketBridge (Files).");
            return null;
        }
        DocumentFile file = PhoneFolder.resolve(context, sub);
        if (file == null) {
            jsonError(output, 404, "That was not found in the shared folder.");
        }
        return file;
    }

    private void sendListing(OutputStream output, String sub) throws Exception {
        jsonOut(output, 200, new JSONObject()
                .put("path", sub == null ? "" : sub)
                .put("sharedFolder", DeskStore.sharedFolderName(context))
                .put("entries", PhoneFolder.list(context, sub == null ? "" : sub)).toString());
    }

    private boolean routePhoneFiles(Socket socket, BufferedInputStream input, Uri target, String path,
                                    String method, Map<String, String> headers, byte[] body,
                                    long declaredLength) throws Exception {
        OutputStream output = output;
        if (path.equals("/api/files/status")) {
            if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
            jsonOut(output, 200, new JSONObject()
                    .put("sharedFolder", DeskStore.sharedFolderName(context))
                    .put("sharedFolderSet", PhoneFolder.root(context) != null)
                    .put("storageFree", DeskActions.storageFreeBytes(context))
                    .put("battery", DeskActions.batteryJson(context)).toString());
            return true;
        }
        if (path.equals("/api/files/list")) {
            if (!method.equals("GET")) { jsonError(output, 405, "GET only."); return true; }
            String sub = target.getQueryParameter("path");
            if (sub == null) sub = "";
            if (PhoneFolder.root(context) == null) {
                jsonError(output, 409, "No shared folder is picked on the phone yet — pick one in PocketBridge (Files).");
                return true;
            }
            try {
                sendListing(output, sub);
            } catch (IllegalArgumentException bad) {
                jsonError(output, 400, bad.getMessage());
            } catch (IOException missing) {
                jsonError(output, 404, "That folder was not found in the shared folder.");
            }
            return true;
        }
        if (path.equals("/api/files/download")) {
            if (!method.equals("GET") && !method.equals("HEAD")) { jsonError(output, 405, "GET only."); return true; }
            String sub = target.getQueryParameter("path");
            if (sub == null || sub.isEmpty()) { jsonError(output, 400, "A file path is required."); return true; }
            DocumentFile file = resolveShared(output, sub);
            if (file == null) return true;
            if (!file.isFile()) { jsonError(output, 400, "That is a folder, not a file."); return true; }
            streamSharedFile(output, method, headers, file);
            return true;
        }
        if (path.equals("/api/files/mkdir")) {
            if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
            String sub = parseBody(body).optString("path", "");
            String name = PhoneFolder.safeName(lastSegment(sub));
            if (name == null) { jsonError(output, 400, "A folder name is required."); return true; }
            String parentSub = parentOf(sub);
            DocumentFile parent = resolveShared(output, parentSub);
            if (parent == null) return true;
            try {
                PhoneFolder.findOrCreateFolder(parent, name);
                sendListing(output, parentSub);
            } catch (IllegalArgumentException bad) {
                jsonError(output, 400, bad.getMessage());
            } catch (IOException failed) {
                jsonError(output, 500, "Could not create that folder.");
            }
            return true;
        }
        if (path.equals("/api/files/rename")) {
            if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
            JSONObject request = parseBody(body);
            String sub = request.optString("path", "");
            String name = PhoneFolder.safeName(request.optString("name", ""));
            if (sub.isEmpty() || name == null) { jsonError(output, 400, "A path and a new plain name are required."); return true; }
            DocumentFile file = resolveShared(output, sub);
            if (file == null) return true;
            boolean renamed;
            try {
                renamed = file.renameTo(name);
            } catch (Exception failed) {
                renamed = false;
            }
            if (!renamed) { jsonError(output, 500, "The phone's storage would not rename that."); return true; }
            try {
                sendListing(output, parentOf(sub));
            } catch (Exception listed) {
                jsonOut(output, 200, "{\"ok\":true}");
            }
            return true;
        }
        if (path.equals("/api/files/delete")) {
            if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
            String sub = parseBody(body).optString("path", "");
            if (sub.isEmpty()) { jsonError(output, 400, "A path is required."); return true; }
            DocumentFile file = resolveShared(output, sub);
            if (file == null) return true;
            boolean deleted;
            try {
                deleted = file.delete();
            } catch (Exception failed) {
                deleted = false;
            }
            if (!deleted) { jsonError(output, 500, "The phone's storage would not delete that."); return true; }
            try {
                sendListing(output, parentOf(sub));
            } catch (Exception listed) {
                jsonOut(output, 200, "{\"ok\":true}");
            }
            return true;
        }
        if (path.equals("/api/files/upload")) {
            if (!method.equals("POST")) { jsonError(output, 405, "POST only."); return true; }
            handleSharedUpload(output, input, target, declaredLength);
            return true;
        }
        return false;
    }

    /** Laptop → shared folder upload: raw body, optional resume offset. */
    private void handleSharedUpload(OutputStream output, BufferedInputStream input, Uri target,
                                    long declaredLength) throws Exception {
        if (!uploadAllowed(declaredLength)) {
            jsonError(output, 413, "Upload must include a valid, non-empty file size.");
            return;
        }
        String name = PhoneFolder.safeName(target.getQueryParameter("name"));
        if (name == null) { jsonError(output, 400, "A file name is required."); return; }
        String dest = target.getQueryParameter("dest");
        if (dest == null) dest = "";
        long offset = 0;
        try {
            String offsetText = target.getQueryParameter("offset");
            if (offsetText != null && !offsetText.trim().isEmpty()) {
                offset = Math.max(0, Long.parseLong(offsetText.trim()));
            }
        } catch (Exception invalid) {
            jsonError(output, 400, "Invalid resume offset.");
            return;
        }
        DocumentFile folder = resolveShared(output, dest);
        if (folder == null) return;
        if (!folder.isDirectory()) { jsonError(output, 400, "The destination is not a folder."); return; }
        DocumentFile created;
        try {
            created = offset > 0 ? folder.findFile(name) : null;
            if (created != null && created.isDirectory()) created = null;
            if (created == null && offset == 0) created = PhoneFolder.findOrCreateFile(context, folder, name);
            if (created == null) {
                jsonError(output, 409, "Resume offset given but the file is not there yet — upload it from the start.");
                return;
            }
        } catch (IllegalArgumentException bad) {
            jsonError(output, 400, bad.getMessage());
            return;
        } catch (IOException failed) {
            jsonError(output, 500, "Could not create the file in the shared folder.");
            return;
        }
        long received = 0;
        try (OutputStream stored = PhoneFolder.openWrite(context, created, offset > 0)) {
            byte[] buffer = new byte[256 * 1024];
            while (received < declaredLength) {
                int read = input.read(buffer, 0, (int) Math.min(buffer.length, declaredLength - received));
                if (read < 0) throw new IOException("The upload ended early.");
                stored.write(buffer, 0, read);
                received += read;
            }
        } catch (Exception failed) {
            try { if (offset == 0) created.delete(); } catch (Exception ignored) { }
            jsonError(output, 400, "The upload did not finish writing.");
            return;
        }
        long total = offset + received;
        rememberTransfer(name, "upload", total, true);
        jsonOut(output, 200, new JSONObject()
                .put("ok", true).put("name", name).put("size", total).put("received", received).toString());
    }

    /** Streams one shared-folder file with byte-range support (resume-friendly downloads). */
    private void streamSharedFile(OutputStream output, String method, Map<String, String> headers,
                                  DocumentFile file) throws Exception {
        long total = PhoneFolder.length(context, file);
        ByteRange range = ByteRange.parse(headers.get("range"), total);
        if (range.unsatisfiable) {
            writeHead(output, 416, "text/plain", 0, "Content-Range: bytes */" + total + "\r\n", null);
            output.flush();
            return;
        }
        long length = total == 0 ? 0 : range.end - range.start + 1;
        String name = file.getName() == null ? "file" : file.getName();
        String safeName = name.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String extra = "Accept-Ranges: bytes\r\nCache-Control: private, max-age=300\r\n"
                + "Content-Disposition: attachment; filename=\"" + safeName + "\"\r\n";
        if (range.partial) {
            extra += "Content-Range: bytes " + range.start + "-" + range.end + "/" + total + "\r\n";
        }
        writeHead(output, range.partial ? 206 : 200, MediaTypeClassifier.mimeType(name, null), length, extra, null);
        output.flush();
        if (!method.equals("HEAD") && length > 0) {
            try (InputStream stream = PhoneFolder.openRead(context, file)) {
                PhoneFolder.copyRange(stream, output, range.start, length);
                output.flush();
            } catch (IOException ignored) {
                // Client went away mid-download; nothing to salvage.
            }
        }
        if (!method.equals("HEAD")) rememberTransfer(name, "download", total, true);
    }

    /** MJPEG of the phone camera while the Camera feature is on. */
    private void streamCamera(Socket socket, OutputStream output) throws Exception {
        CameraStreamer streamer = cameraStreamer();
        if (!streamer.isRunning()) streamer.start(context);
        boolean ready;
        try {
            ready = streamer.awaitRunning(3000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            ready = false;
        }
        if (!ready) {
            jsonError(output, 503, "The phone camera could not start — grant the camera permission in PocketBridge (Overview) and try again.");
            return;
        }
        writeHead(output, 200, "multipart/x-mixed-replace; boundary=pocketbridge-frame", -1,
                "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n", null);
        output.flush();
        long lastSequence = streamer.sequence();
        byte[] lastBytes = streamer.latest();
        if (lastBytes != null) writeMjpegFrame(output, lastBytes);
        while (running.get() && !socket.isClosed()
                && DeskStore.featureEnabled(context, DeskStore.FEATURE_CAMERA)) {
            byte[] next;
            try {
                next = streamer.awaitFrame(lastSequence, 1500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
            if (next != null) {
                lastSequence = streamer.sequence();
                lastBytes = next;
                try {
                    writeMjpegFrame(output, next);
                } catch (IOException gone) {
                    break;
                }
            }
        }
    }

    private synchronized CameraStreamer cameraStreamer() {
        if (cameraStreamer == null) cameraStreamer = new CameraStreamer();
        return cameraStreamer;
    }
}
