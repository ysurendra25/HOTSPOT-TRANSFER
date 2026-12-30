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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The desk store: clipboard versioning, the notification cap and feature switches. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeskStoreTest {

    private Context context;

    @Before public void resetDesk() {
        context = RuntimeEnvironment.getApplication();
        new File(context.getFilesDir(), "desk-state.json").delete();
        context.getSharedPreferences("pocketbridge_desk", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test public void clipboardStartsEmptyAndVersionsOnlyOnChange() {
        DeskStore.Clipboard empty = DeskStore.clipboard(context);
        assertEquals("", empty.text);
        assertEquals(0, empty.version);

        DeskStore.Clipboard first = DeskStore.setClipboard(context, "  hello desk  ", "phone");
        assertEquals("hello desk", first.text);
        assertEquals(1, first.version);
        assertEquals("phone", first.source);

        DeskStore.Clipboard same = DeskStore.setClipboard(context, "hello desk", "laptop");
        assertEquals(1, same.version);
        assertEquals("phone", same.source);

        DeskStore.Clipboard next = DeskStore.setClipboard(context, "from the laptop", "laptop");
        assertEquals(2, next.version);
        assertEquals("laptop", next.source);
        assertEquals("from the laptop", DeskStore.clipboard(context).text);
    }

    @Test public void clipboardRejectsEmptyAndCapsLongText() {
        assertEquals(1, DeskStore.setClipboard(context, "x", "web").version);
        DeskStore.Clipboard afterEmpty = DeskStore.setClipboard(context, "   ", "phone");
        assertEquals(1, afterEmpty.version);
        assertEquals("web", afterEmpty.source);

        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < DeskStore.MAX_CLIPBOARD_CHARS + 500; i++) longText.append('a');
        DeskStore.Clipboard capped = DeskStore.setClipboard(context, longText.toString(), "laptop");
        assertEquals(DeskStore.MAX_CLIPBOARD_CHARS, capped.text.length());
    }

    @Test public void notificationsAreCappedOldestFirstAndSkippable() {
        assertEquals(0, DeskStore.notifications(context).length());
        assertFalse(DeskStore.addNotification(context, "", "  ", "com.example"));
        for (int i = 0; i < DeskStore.MAX_NOTIFICATIONS + 10; i++) {
            assertTrue(DeskStore.addNotification(context, "T" + i, "body " + i, "com.example"));
        }
        JSONArray items = DeskStore.notifications(context);
        assertEquals(DeskStore.MAX_NOTIFICATIONS, items.length());
        assertEquals("T10", items.optJSONObject(0).optString("title"));
        assertEquals("T" + (DeskStore.MAX_NOTIFICATIONS + 9),
                items.optJSONObject(items.length() - 1).optString("title"));
    }

    @Test public void featuresDefaultOnAndPersistTheSwitches() {
        assertTrue(DeskStore.featureEnabled(context, DeskStore.FEATURE_CLIPBOARD));
        assertTrue(DeskStore.featuresJson(context).optBoolean(DeskStore.FEATURE_FILES, false));
        DeskStore.setFeatureEnabled(context, DeskStore.FEATURE_CLIPBOARD, false);
        assertFalse(DeskStore.featureEnabled(context, DeskStore.FEATURE_CLIPBOARD));
        assertFalse(DeskStore.featuresJson(context).optBoolean(DeskStore.FEATURE_CLIPBOARD, true));
        assertTrue(DeskStore.featuresJson(context).optBoolean(DeskStore.FEATURE_REMOTE, false));
        DeskStore.setFeatureEnabled(context, "nonsense", false);
        assertFalse(DeskStore.featuresJson(context).has("nonsense"));
    }

    @Test public void notificationsRespectTheSwitch() {
        DeskStore.setFeatureEnabled(context, DeskStore.FEATURE_NOTIFICATIONS, false);
        assertFalse(DeskStore.addNotification(context, "Hi", "there", "com.example"));
        assertEquals(0, DeskStore.notifications(context).length());
    }
}
