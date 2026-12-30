package com.pocketbridge;

import android.content.Context;

import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Phase 2/3 desk extras: privacy-first feature defaults, the transfer list,
 * per-app notification muting, clipboard pictures and one-time-code spotting.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeskExtrasTest {

    private Context context;

    @Before public void resetDesk() {
        context = RuntimeEnvironment.getApplication();
        new File(context.getFilesDir(), "desk-state.json").delete();
        new File(context.getFilesDir(), "clipboard-image.png").delete();
        context.getSharedPreferences("pocketbridge_desk", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test public void phoneIdentityFeaturesStartOff() {
        assertFalse(DeskStore.featureEnabled(context, DeskStore.FEATURE_MESSAGES));
        assertFalse(DeskStore.featureEnabled(context, DeskStore.FEATURE_CALLS));
        assertFalse(DeskStore.featureEnabled(context, DeskStore.FEATURE_CAMERA));
        assertFalse(DeskStore.featureEnabled(context, DeskStore.FEATURE_MEDIA));
        // The Phase 1 desk stays on by default, as before.
        assertTrue(DeskStore.featureEnabled(context, DeskStore.FEATURE_FILES));
        assertTrue(DeskStore.featureEnabled(context, DeskStore.FEATURE_CLIPBOARD));
        assertTrue(DeskStore.featuresJson(context).has(DeskStore.FEATURE_CAMERA));

        DeskStore.setFeatureEnabled(context, DeskStore.FEATURE_CAMERA, true);
        assertTrue(DeskStore.featureEnabled(context, DeskStore.FEATURE_CAMERA));
    }

    @Test public void transfersAreNewestFirstAndCapped() {
        DeskStore.recordTransfer(context, "first.txt", "download", 10, true);
        DeskStore.recordTransfer(context, "second.txt", "upload", 20, true);
        JSONArray items = DeskStore.transfers(context);
        assertEquals(2, items.length());
        assertEquals("second.txt", items.optJSONObject(0).optString("name"));
        assertEquals("upload", items.optJSONObject(0).optString("direction"));
        assertEquals("first.txt", items.optJSONObject(1).optString("name"));

        for (int i = 0; i < 40; i++) {
            DeskStore.recordTransfer(context, "bulk-" + i, "upload", i, true);
        }
        assertEquals(30, DeskStore.transfers(context).length());
    }

    @Test public void mutedPackagesNeverMirror() {
        DeskStore.setMuted(context, "com.noisy.app", true);
        assertTrue(DeskStore.isMuted(context, "com.noisy.app"));
        assertFalse(DeskStore.isMuted(context, "com.quiet.app"));
        assertFalse(DeskStore.addNotification(context, "Sale!", "50% off", "com.noisy.app"));

        // Unmuting lets the same app through again, and empty input never mirrors.
        DeskStore.setMuted(context, "com.noisy.app", false);
        assertFalse(DeskStore.isMuted(context, "com.noisy.app"));
        assertTrue(DeskStore.addNotification(context, "Sale!", "50% off", "com.noisy.app"));
        assertFalse(DeskStore.addNotification(context, "", "", "com.quiet.app"));
    }

    @Test public void richNotificationsKeepReplyIdentity() {
        boolean added = DeskStore.addNotification(context, "Mum", "Dinner at 7?", "com.chat.app",
                "0|com.chat.app|42|null", 42, "", true, false);
        assertTrue(added);
        {
            JSONArray items = DeskStore.notifications(context);
            assertEquals(1, items.length());
            assertEquals("0|com.chat.app|42|null", items.optJSONObject(0).optString("key"));
            assertEquals(42, items.optJSONObject(0).optInt("id"));
            assertTrue(items.optJSONObject(0).optBoolean("replyable"));
            assertEquals("com.chat.app", items.optJSONObject(0).optString("package"));
        }
    }

    @Test public void clipboardImageVersionsOnlyOnNewBytes() {
        byte[] first = {(byte) 0x89, 'P', 'N', 'G', 1};
        byte[] second = {(byte) 0x89, 'P', 'N', 'G', 2};
        DeskStore.ClipboardImage stored = DeskStore.setClipboardImage(context, first, "phone", 3, 4);
        assertEquals(1, stored.version);
        assertEquals(first.length, stored.bytes);
        assertArrayEquals(first, DeskStore.clipboardImageBytes(context));

        DeskStore.ClipboardImage again = DeskStore.setClipboardImage(context,
                Arrays.copyOf(first, first.length), "laptop", 3, 4);
        assertEquals(1, again.version);
        assertEquals("phone", again.source);

        DeskStore.ClipboardImage changed = DeskStore.setClipboardImage(context, second, "laptop", 5, 6);
        assertEquals(2, changed.version);
        assertEquals("laptop", changed.source);
    }

    @Test public void oneTimeCodesAreSpottedOnlyWithAKeyword() {
        assertEquals("482913", DeskStore.detectOtp("Your verification code is 482913. Do not share it."));
        assertEquals("482913", DeskStore.detectOtp("482913 is your code"));
        assertEquals("9911", DeskStore.detectOtp("OTP: 9911"));
        assertNull(DeskStore.detectOtp("Order 482913 shipped today"));
        assertNull(DeskStore.detectOtp("Dinner at 7, call me"));
        assertNull(DeskStore.detectOtp(null));
    }

    @Test public void sharedFolderPathsCannotEscape() {
        assertNull(PhoneFolder.cleanSegments("../outside"));
        assertNull(PhoneFolder.cleanSegments("a/../../b"));
        assertNull(PhoneFolder.cleanSegments("a\\b"));
        assertArrayEquals(new String[]{"Photos", "2026"}, PhoneFolder.cleanSegments("/Photos/2026/"));
        assertEquals(0, PhoneFolder.cleanSegments("").length);
        assertNull(PhoneFolder.safeName("a/b"));
        assertNull(PhoneFolder.safeName(".."));
        assertEquals("report.pdf", PhoneFolder.safeName(" report.pdf "));
    }
}
