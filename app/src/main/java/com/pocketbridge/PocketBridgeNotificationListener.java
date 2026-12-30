package com.pocketbridge;

import android.app.Notification;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Collects this phone's notifications into the desk store so the laptop
 * browser and the Desk page can show them, TwinDesk/Phone-Link style.
 *
 * <p>Android only runs this service after the user enables PocketBridge in
 * Settings → Notification access; the app explains that on the Desk page and
 * never asks silently. Our own notifications are skipped (the chat alerts
 * would mirror themselves), as are ongoing foreground-service notices.
 *
 * <p>Per-app mute rules are honoured here (a muted app never reaches the
 * desk store), likely one-time codes are copied to the shared clipboard,
 * and the Desk pages can dismiss a notification or type a reply into it
 * through the actions the original notification carries.
 */
public final class PocketBridgeNotificationListener extends NotificationListenerService {

    private static volatile PocketBridgeNotificationListener instance;

    static PocketBridgeNotificationListener instance() {
        return instance;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification entry) {
        if (entry == null) return;
        String packageName = entry.getPackageName();
        if (getPackageName().equals(packageName)) return;
        if (DeskStore.isMuted(this, packageName)) return;
        Notification notification = entry.getNotification();
        if (notification == null) return;
        if ((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0
                && (notification.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return;
        Bundle extras = notification.extras;
        // Notification titles/text arrive as CharSequences, not Strings:
        // Bundle.getString returns null for them, which would lose every title.
        String title = charSequenceText(extras, Notification.EXTRA_TITLE);
        String text = charSequenceText(extras, Notification.EXTRA_BIG_TEXT);
        if (text.isEmpty()) {
            text = charSequenceText(extras, Notification.EXTRA_TEXT);
        }
        String otp = DeskStore.detectOtp(title + " " + text);
        boolean added = DeskStore.addNotification(this, title, text, packageName,
                entry.getKey(), entry.getId(), entry.getTag() == null ? "" : entry.getTag(),
                hasReplyAction(notification), otp != null);
        if (added && otp != null) {
            DeskStore.setClipboard(this, otp, "phone");
            pushOtpToHelper(otp);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification entry) {
        // Mirrored copies are a short recent-list, not a live mirror: dismissing
        // on the phone does not need to erase the laptop's copy.
    }

    private static boolean hasReplyAction(Notification notification) {
        try {
            if (notification.actions == null) return false;
            for (Notification.Action action : notification.actions) {
                if (action.getRemoteInputs() != null && action.getRemoteInputs().length > 0) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private void pushOtpToHelper(String otp) {
        String raw = DeskStore.savedHelperLink(this);
        if (raw == null || raw.trim().isEmpty()) return;
        Thread worker = new Thread(() -> {
            try {
                HelperLink link = HelperClient.resolve(raw, null);
                HelperClient.postClipboard(link, otp, "phone");
            } catch (Exception ignored) {
                // The clipboard still holds the code on this phone.
            }
        }, "PocketBridge-otp-push");
        worker.setDaemon(true);
        worker.start();
    }

    private static String charSequenceText(Bundle extras, String key) {
        if (extras == null) return "";
        CharSequence value = extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }

    // ------------------------------------------------------------ remote dismiss / reply

    /** Finds an active notification by key first, then by package + id + tag. */
    private StatusBarNotification findEntry(String key, String packageName, int id, String tag) {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return null;
            if (key != null && !key.isEmpty()) {
                for (StatusBarNotification entry : active) {
                    if (key.equals(entry.getKey())) return entry;
                }
            }
            if (packageName != null && !packageName.isEmpty()) {
                for (StatusBarNotification entry : active) {
                    String entryTag = entry.getTag() == null ? "" : entry.getTag();
                    if (packageName.equals(entry.getPackageName()) && entry.getId() == id
                            && entryTag.equals(tag == null ? "" : tag)) {
                        return entry;
                    }
                }
            }
        } catch (Exception ignored) {
            // Listener not connected (anymore): nothing to act on.
        }
        return null;
    }

    private boolean replyTo(StatusBarNotification entry, String text) {
        Notification notification = entry.getNotification();
        if (notification == null || notification.actions == null) return false;
        for (Notification.Action action : notification.actions) {
            RemoteInput[] inputs = action.getRemoteInputs();
            if (inputs == null || inputs.length == 0 || action.actionIntent == null) continue;
            try {
                Bundle results = new Bundle();
                for (RemoteInput input : inputs) {
                    results.putCharSequence(input.getResultKey(), text);
                }
                Intent intent = new Intent();
                RemoteInput.addResultsToIntent(inputs, intent, results);
                action.actionIntent.send(getApplicationContext(), 0, intent);
                return true;
            } catch (Exception ignored) {
                // Try the next reply-capable action.
            }
        }
        return false;
    }

    /** Dismisses a phone notification from the Desk pages. False when it is not active. */
    static boolean dismiss(String key, String packageName, int id, String tag) {
        PocketBridgeNotificationListener listener = instance;
        if (listener == null) return false;
        StatusBarNotification entry = listener.findEntry(key, packageName, id, tag);
        if (entry == null) return false;
        try {
            listener.cancelNotification(entry.getKey());
            return true;
        } catch (Exception failed) {
            return false;
        }
    }

    /** Types a reply into a phone notification from the Desk pages. False when not replyable/active. */
    static boolean reply(String key, String packageName, int id, String tag, String text) {
        PocketBridgeNotificationListener listener = instance;
        if (listener == null || text == null || text.trim().isEmpty()) return false;
        StatusBarNotification entry = listener.findEntry(key, packageName, id, tag);
        if (entry == null) return false;
        return listener.replyTo(entry, text.trim());
    }
}
