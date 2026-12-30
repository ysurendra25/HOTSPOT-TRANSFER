package com.pocketbridge;

import org.json.JSONObject;

/**
 * The phone-as-touchpad protocol: the JSON events the Windows helper's
 * {@code /input} and {@code /ws} handlers already accept (see
 * {@code InputEvent} in the helper's main.go), built in one place so the
 * Remote page, tests and any future caller agree on the exact field names.
 *
 * <p>Mouse positions are normalised 0..1 over the streamed display, matching
 * the helper. The touchpad itself is relative — a finger drag moves a
 * virtual cursor by a scaled delta — which is how the virtual cursor below
 * clamps and moves; the numbers here are pure math so they can be unit
 * tested without a device.
 */
final class RemoteInput {

    private RemoteInput() { }

    /** A virtual touchpad cursor in normalised coordinates, clamped to the screen. */
    static final class Cursor {
        double x = 0.5;
        double y = 0.5;

        /** Moves by a drag delta measured in pixels over a pad of the given size. */
        void drag(double deltaXPx, double deltaYPx, double padWidthPx, double padHeightPx, double sensitivity) {
            if (padWidthPx <= 0 || padHeightPx <= 0) return;
            x = clamp01(x + deltaXPx / padWidthPx * sensitivity);
            y = clamp01(y + deltaYPx / padHeightPx * sensitivity);
        }

        JSONObject moveJson() {
            return put(put(base("move"), "x", x), "y", y);
        }
    }

    static double clamp01(double value) {
        if (Double.isNaN(value) || value < 0) return 0;
        if (value > 1) return 1;
        return value;
    }

    static JSONObject move(double x, double y) {
        return put(put(base("move"), "x", clamp01(x)), "y", clamp01(y));
    }

    static JSONObject click(double x, double y, String button, boolean doubleClick) {
        return put(put(put(base(doubleClick ? "dblclick" : "click"), "x", clamp01(x)),
                "y", clamp01(y)), "button", normalizeButton(button));
    }

    static JSONObject scroll(double x, double y, int deltaNotches) {
        return put(put(put(base("scroll"), "x", clamp01(x)), "y", clamp01(y)), "delta", deltaNotches);
    }

    /** A named key press: Enter, Backspace, Tab, ArrowUp, Escape, F5, media keys… */
    static JSONObject key(String keyName, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        JSONObject event = put(base("key"), "key", keyName == null ? "" : keyName);
        return withModifiers(event, ctrl, alt, shift, meta);
    }

    /** Literal text to type on the PC (unicode), optionally with Ctrl held for shortcuts. */
    static JSONObject text(String text, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        JSONObject event = put(base("text"), "text", text == null ? "" : text);
        return withModifiers(event, ctrl, alt, shift, meta);
    }

    static JSONObject ping() {
        return base("ping");
    }

    static String normalizeButton(String button) {
        if ("right".equalsIgnoreCase(button) || "middle".equalsIgnoreCase(button)) {
            return button.toLowerCase(java.util.Locale.ROOT);
        }
        return "left";
    }

    private static JSONObject base(String type) {
        return put(new JSONObject(), "type", type);
    }

    /**
     * JSONObject.put declares a checked JSONException on Android. These
     * events are best-effort (a dropped field beats a crashed touchpad), so
     * every put goes through here and simply drops the field on failure.
     */
    private static JSONObject put(JSONObject event, String key, Object value) {
        try { event.put(key, value); } catch (Exception ignored) { }
        return event;
    }

    private static JSONObject withModifiers(JSONObject event, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        if (ctrl) put(event, "ctrl", true);
        if (alt) put(event, "alt", true);
        if (shift) put(event, "shift", true);
        if (meta) put(event, "meta", true);
        return event;
    }
}
