package com.pocketbridge;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The phone's now-playing session for the laptop Desk page: title/artist
 * plus play/pause/skip. Reading active sessions needs our own notification
 * listener to be enabled (it already is, for mirroring); without it the
 * snapshot simply reports "nothing playing".
 */
final class MediaSessionControl {

    private MediaSessionControl() { }

    private static List<MediaController> controllers(Context context) {
        try {
            MediaSessionManager manager =
                    (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (manager == null) return new ArrayList<>();
            ComponentName listener = new ComponentName(context, PocketBridgeNotificationListener.class);
            List<MediaController> sessions = manager.getActiveSessions(listener);
            return sessions == null ? new ArrayList<>() : sessions;
        } catch (Exception unavailable) {
            return new ArrayList<>();
        }
    }

    /** The session with metadata when there is one, else the first, else null. */
    private static MediaController pick(Context context) {
        List<MediaController> sessions = controllers(context);
        if (sessions.isEmpty()) return null;
        for (MediaController controller : sessions) {
            try {
                if (controller.getMetadata() != null) return controller;
            } catch (Exception ignored) { }
        }
        return sessions.get(0);
    }

    static JSONObject snapshot(Context context) {
        JSONObject out = new JSONObject();
        try {
            out.put("active", false);
        } catch (Exception ignored) { }
        MediaController controller = pick(context);
        if (controller == null) return out;
        try {
            MediaMetadata metadata = controller.getMetadata();
            PlaybackState state = controller.getPlaybackState();
            out.put("active", true)
                    .put("title", metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_TITLE))
                    .put("artist", metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
                    .put("album", metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_ALBUM))
                    .put("duration", metadata == null ? 0 : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION))
                    .put("state", state == null ? -1 : state.getState())
                    .put("playing", state != null && state.getState() == PlaybackState.STATE_PLAYING);
        } catch (Exception ignored) { }
        return out;
    }

    /** play / pause / toggle / next / previous / stop. False when nothing is playing. */
    static boolean control(Context context, String action) {
        MediaController controller = pick(context);
        if (controller == null || action == null) return false;
        try {
            MediaController.TransportControls controls = controller.getTransportControls();
            switch (action) {
                case "play":
                    controls.play();
                    return true;
                case "pause":
                    controls.pause();
                    return true;
                case "toggle": {
                    PlaybackState state = controller.getPlaybackState();
                    if (state != null && state.getState() == PlaybackState.STATE_PLAYING) controls.pause();
                    else controls.play();
                    return true;
                }
                case "next":
                    controls.skipToNext();
                    return true;
                case "previous":
                    controls.skipToPrevious();
                    return true;
                case "stop":
                    controls.stop();
                    return true;
                default:
                    return false;
            }
        } catch (Exception failed) {
            return false;
        }
    }
}
