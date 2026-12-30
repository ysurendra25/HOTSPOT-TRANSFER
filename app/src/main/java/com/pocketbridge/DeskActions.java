package com.pocketbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;

/**
 * Small device actions for the Desk pages: ring the phone, toggle the
 * torch, set the media volume, post a notification to the phone itself
 * (the PC→phone direction), and the battery/storage facts shown on both
 * Desk pages. Everything here is defensive — a missing capability returns
 * false/empty instead of throwing at the caller.
 */
final class DeskActions {

    private static Ringtone ringtone;
    private static Vibrator vibrator;
    private static Handler ringHandler;
    private static Runnable ringStopper;

    private DeskActions() { }

    /** Rings and vibrates for up to 25 seconds (TwinDesk's "ring my phone"). */
    static synchronized boolean ring(Context context) {
        stopRing();
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            ringtone = uri == null ? null : RingtoneManager.getRingtone(context, uri);
            if (ringtone != null) ringtone.play();
            Vibrator service = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            vibrator = service;
            if (vibrator != null) {
                long[] pattern = {0, 800, 400, 800, 400, 800};
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            }
            if (ringHandler == null) ringHandler = new Handler(Looper.getMainLooper());
            ringStopper = DeskActions::stopRing;
            ringHandler.postDelayed(ringStopper, 25_000);
            return true;
        } catch (Exception failed) {
            return false;
        }
    }

    static synchronized boolean isRinging() {
        try {
            return ringtone != null && ringtone.isPlaying();
        } catch (Exception ignored) {
            return false;
        }
    }

    static synchronized void stopRing() {
        try {
            if (ringHandler != null && ringStopper != null) ringHandler.removeCallbacks(ringStopper);
        } catch (Exception ignored) { }
        try {
            if (ringtone != null && ringtone.isPlaying()) ringtone.stop();
        } catch (Exception ignored) { }
        ringtone = null;
        try {
            if (vibrator != null) vibrator.cancel();
        } catch (Exception ignored) { }
        vibrator = null;
    }

    /** Toggles the camera flash torch on the first camera that has one. */
    static boolean setTorch(Context context, boolean on) {
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return false;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
                Boolean flash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null && flash) {
                    manager.setTorchMode(id, on);
                    return true;
                }
            }
            return false;
        } catch (Exception failed) {
            return false;
        }
    }

    static int volumePercent(Context context) {
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) return 0;
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) return 0;
            return Math.round(100f * audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max);
        } catch (Exception failed) {
            return 0;
        }
    }

    static int setVolumePercent(Context context, int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) {
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * clamped / 100f), 0);
            }
        } catch (Exception ignored) {
            // Report whatever the volume actually is below.
        }
        return volumePercent(context);
    }

    /** Battery charge (percent, charging?) for the Desk status line. */
    static JSONObject batteryJson(Context context) {
        JSONObject battery = new JSONObject();
        try {
            battery.put("percent", -1).put("charging", false);
            Intent sticky = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int percent = (level >= 0 && scale > 0) ? Math.round(100f * level / scale) : -1;
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                battery.put("percent", percent).put("charging", charging);
            }
        } catch (Exception ignored) { }
        return battery;
    }

    static long storageFreeBytes(Context context) {
        try {
            return new StatFs(context.getFilesDir().getAbsolutePath()).getAvailableBytes();
        } catch (Exception failed) {
            return 0;
        }
    }

    /** Posts a notification on the phone itself — the PC→phone direction of the desk. */
    static void postNotification(Context context, String title, String text) {
        try {
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;
            String channelId = "pocketbridge_desk";
            NotificationChannel channel = new NotificationChannel(
                    channelId, "PocketBridge desk", NotificationManager.IMPORTANCE_DEFAULT);
            manager.createNotificationChannel(channel);
            int icon = context.getApplicationInfo().icon;
            if (icon == 0) icon = android.R.drawable.ic_dialog_info;
            String safeTitle = title == null || title.isEmpty() ? "PocketBridge" : title;
            String safeText = text == null ? "" : text;
            Notification notification = new Notification.Builder(context, channelId)
                    .setSmallIcon(icon)
                    .setContentTitle(safeTitle)
                    .setContentText(safeText)
                    .setStyle(new Notification.BigTextStyle().bigText(safeText))
                    .setAutoCancel(true)
                    .build();
            manager.notify((int) (System.currentTimeMillis() & 0x7fffffff), notification);
        } catch (Exception ignored) {
            // A notification that cannot be posted must never break the caller.
        }
    }
}
