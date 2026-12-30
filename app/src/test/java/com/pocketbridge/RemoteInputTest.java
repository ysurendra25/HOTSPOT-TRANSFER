package com.pocketbridge;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The Remote touchpad protocol: the exact JSON the Windows helper accepts. */
public class RemoteInputTest {

    @Test public void moveClampsToTheScreen() {
        JSONObject event = RemoteInput.move(1.4, -0.2);
        assertEquals("move", event.optString("type"));
        assertEquals(1.0, event.optDouble("x"), 0.0001);
        assertEquals(0.0, event.optDouble("y"), 0.0001);
        assertEquals(0.5, RemoteInput.move(Double.NaN, 0.5).optDouble("y"), 0.0001);
    }

    @Test public void clickButtonsAreNormalised() {
        assertEquals("right", RemoteInput.click(0.5, 0.5, "RIGHT", false).optString("button"));
        assertEquals("middle", RemoteInput.click(0.5, 0.5, "middle", false).optString("button"));
        assertEquals("left", RemoteInput.click(0.5, 0.5, "whatever", false).optString("button"));
        assertEquals("click", RemoteInput.click(0.5, 0.5, "left", false).optString("type"));
        assertEquals("dblclick", RemoteInput.click(0.5, 0.5, "left", true).optString("type"));
    }

    @Test public void keysAndTextCarryModifiersOnlyWhenHeld() {
        JSONObject plain = RemoteInput.key("Enter", false, false, false, false);
        assertEquals("key", plain.optString("type"));
        assertEquals("Enter", plain.optString("key"));
        assertFalse(plain.has("ctrl"));

        JSONObject combo = RemoteInput.text("c", true, false, false, false);
        assertEquals("text", combo.optString("type"));
        assertEquals("c", combo.optString("text"));
        assertTrue(combo.optBoolean("ctrl"));
        assertFalse(combo.has("alt"));
    }

    @Test public void virtualCursorDragsAndClamps() {
        RemoteInput.Cursor cursor = new RemoteInput.Cursor();
        assertEquals(0.5, cursor.x, 0.0001);
        cursor.drag(100, 0, 200, 200, 1.0);
        assertEquals(1.0, cursor.x, 0.0001);
        cursor.drag(0, -1000, 200, 200, 1.0);
        assertEquals(0.0, cursor.y, 0.0001);
        cursor.drag(10, 10, 0, 0, 1.0);
        assertEquals(1.0, cursor.x, 0.0001);
        JSONObject move = cursor.moveJson();
        assertEquals("move", move.optString("type"));
        assertEquals(1.0, move.optDouble("x"), 0.0001);
    }

    @Test public void pingHasNoExtraFields() {
        assertEquals("ping", RemoteInput.ping().optString("type"));
        assertEquals(1, RemoteInput.ping().length());
    }
}
