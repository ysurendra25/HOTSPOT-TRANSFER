package com.pocketbridge;

import android.content.Context;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The desk routes over real HTTP: shared clipboard and mirrored
 * notifications between the laptop browser and the phone, and the feature
 * switches refusing work at the server when they are off.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeskRoutesTest {

    private static final String CODE = "123456";
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final String BASE = "http://127.0.0.1:" + MediaHttpServer.PORT;

    private MediaHttpServer server;
    private Context context;

    @Before public void startServer() throws Exception {
        context = RuntimeEnvironment.getApplication();
        new File(context.getFilesDir(), "desk-state.json").delete();
        context.getSharedPreferences("pocketbridge_desk", Context.MODE_PRIVATE).edit().clear().commit();
        server = new MediaHttpServer(context, CODE, TOKEN);
        server.start();
        waitUntilListening();
    }

    @After public void stopServer() {
        if (server != null) server.stop();
        context.getSharedPreferences("pocketbridge_desk", Context.MODE_PRIVATE).edit().clear().commit();
        new File(context.getFilesDir(), "desk-state.json").delete();
    }

    private void waitUntilListening() throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            try {
                if (send("GET", "/health", null).status == 200) return;
            } catch (Exception notYet) {
                Thread.sleep(50);
            }
        }
        throw new IllegalStateException("the test server never started listening");
    }

    private static final class Response {
        final int status;
        final String body;
        Response(int status, String body) { this.status = status; this.body = body; }
        JSONObject json() throws Exception { return new JSONObject(body); }
    }

    private static Response send(String method, String path, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(BASE + path).openConnection();
        connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Connection", "close");
        if (body != null) {
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
        }
        int status = connection.getResponseCode();
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = stream == null ? "" : readAll(stream);
        connection.disconnect();
        return new Response(status, text);
    }

    private static String readAll(InputStream stream) throws Exception {
        try (InputStream input = stream) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String withCode(String path) {
        return path + (path.contains("?") ? "&" : "?") + "code=" + CODE;
    }

    @Test public void clipboardRoundTripsBetweenBrowserAndPhone() throws Exception {
        assertEquals(403, send("GET", "/api/clipboard", null).status);
        JSONObject empty = send("GET", withCode("/api/clipboard"), null).json();
        assertEquals("", empty.optString("text"));
        assertEquals(0, empty.optLong("version"));

        Response posted = send("POST", withCode("/api/clipboard"),
                "{\"text\":\"copied on the laptop\",\"source\":\"laptop\"}");
        assertEquals(200, posted.status);
        assertEquals(1, posted.json().optJSONObject("clipboard").optLong("version"));

        JSONObject read = send("GET", withCode("/api/clipboard"), null).json();
        assertEquals("copied on the laptop", read.optString("text"));
        assertEquals("laptop", read.optString("source"));

        // The same text again does not bump the shared version.
        send("POST", withCode("/api/clipboard"), "{\"text\":\"copied on the laptop\"}");
        assertEquals(1, send("GET", withCode("/api/clipboard"), null).json().optLong("version"));

        assertEquals(400, send("POST", withCode("/api/clipboard"), "{\"text\":\"  \"}").status);

        JSONObject status = send("GET", withCode("/api/desk/status"), null).json();
        assertEquals(1, status.optLong("clipboardVersion"));
        assertTrue(status.optJSONObject("features").optBoolean("clipboard"));
        assertEquals("pocketbridge.local", status.optString("name"));
    }

    @Test public void notificationsPostAndReadBack() throws Exception {
        assertEquals(403, send("GET", "/api/notifications", null).status);
        assertEquals(201, send("POST", withCode("/api/notifications"),
                "{\"title\":\"WhatsApp\",\"text\":\"on my way\",\"package\":\"com.whatsapp\"}").status);
        assertEquals(400, send("POST", withCode("/api/notifications"), "{}").status);

        JSONObject data = send("GET", withCode("/api/notifications"), null).json();
        assertEquals(1, data.optJSONArray("notifications").length());
        assertEquals("WhatsApp",
                data.optJSONArray("notifications").optJSONObject(0).optString("title"));

        JSONObject status = send("GET", withCode("/api/desk/status"), null).json();
        assertEquals(1, status.optInt("notifications"));
    }

    @Test public void switchingAFeatureOffRefusesItAtTheServer() throws Exception {
        send("POST", withCode("/api/clipboard"), "{\"text\":\"keep me\"}");
        Response switched = send("POST", withCode("/api/desk/features"), "{\"clipboard\":false,\"files\":false}");
        assertEquals(200, switched.status);
        assertFalse(switched.json().optJSONObject("features").optBoolean("clipboard"));

        assertEquals(403, send("GET", withCode("/api/clipboard"), null).status);
        assertEquals(403, send("POST", withCode("/api/clipboard"), "{\"text\":\"nope\"}").status);
        assertEquals(403, send("GET", withCode("/api/files"), null).status);
        assertTrue(send("GET", withCode("/api/notifications"), null).status == 200);

        send("POST", withCode("/api/desk/features"), "{\"clipboard\":true,\"files\":true}");
        assertEquals(200, send("GET", withCode("/api/clipboard"), null).status);
        assertEquals("keep me", send("GET", withCode("/api/clipboard"), null).json().optString("text"));
    }
}
