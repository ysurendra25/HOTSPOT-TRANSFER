package com.pocketbridge;

/** Dimension helpers shared by the full-resolution WebRTC path and JPEG fallback. */
final class ScreenCaptureSizing {
    private ScreenCaptureSizing() { }

    static int[] evenSize(int width, int height) {
        return new int[]{evenAtMost(width), evenAtMost(height)};
    }

    static int[] fitWithinMaxEdge(int width, int height, int maxEdge) {
        if (maxEdge < 2) throw new IllegalArgumentException("maxEdge must be at least 2");
        int[] source = evenSize(width, height);
        float scale = Math.min(1f, (float) maxEdge / Math.max(source[0], source[1]));
        int scaledWidth = Math.round(source[0] * scale / 2f) * 2;
        int scaledHeight = Math.round(source[1] * scale / 2f) * 2;
        return evenSize(scaledWidth, scaledHeight);
    }

    /**
     * Full display size in pixels (status and navigation bars included), as the
     * MediaProjection virtual display needs it. API 31+ reads the display window context's
     * maximum WindowMetrics; older releases, or a refused window context, use the
     * deprecated Display.getRealMetrics.
     */
    static int[] realDisplaySize(android.content.Context context, android.view.Display display) {
        if (display != null && android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                android.content.Context windowContext = context.createWindowContext(display,
                        android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                android.graphics.Rect bounds = windowContext.getSystemService(android.view.WindowManager.class)
                        .getMaximumWindowMetrics().getBounds();
                if (bounds.width() > 0 && bounds.height() > 0) return new int[]{bounds.width(), bounds.height()};
            } catch (RuntimeException ignored) {
                // Fall through to the metrics path.
            }
        }
        return legacyRealSize(context, display);
    }

    @SuppressWarnings("deprecation") // API 26-30: no createWindowContext(Display, ...).
    private static int[] legacyRealSize(android.content.Context context, android.view.Display display) {
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        if (display != null) display.getRealMetrics(metrics);
        else metrics.setTo(context.getResources().getDisplayMetrics());
        return new int[]{metrics.widthPixels, metrics.heightPixels};
    }

    private static int evenAtMost(int value) {
        return Math.max(2, value / 2 * 2);
    }
}
