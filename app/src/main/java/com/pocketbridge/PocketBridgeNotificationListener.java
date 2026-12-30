package com.pocketbridge;

import android.app.Notification;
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
 */
public final class PocketBridgeNotificationListener extends NotificationListenerService {

    @Override
    public void onNotificationPosted(StatusBarNotification entry) {
        if (entry == null) return;
        String packageName = entry.getPackageName();
        if (getPackageName().equals(packageName)) return;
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
        DeskStore.addNotification(this, title, text, packageName);
    }

    private static String charSequenceText(Bundle extras, String key) {
        if (extras == null) return "";
        CharSequence value = extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification entry) {
        // Mirrored copies are a short recent-list, not a live mirror: dismissing
        // on the phone does not need to erase the laptop's copy.
    }
}
