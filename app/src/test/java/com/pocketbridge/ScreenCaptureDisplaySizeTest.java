package com.pocketbridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.util.DisplayMetrics;
import android.view.Display;

import org.robolectric.RuntimeEnvironment;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** ScreenCaptureSizing.realDisplaySize: WindowMetrics on 31+, getRealMetrics before. */
@RunWith(RobolectricTestRunner.class)
public class ScreenCaptureDisplaySizeTest {
    @SuppressWarnings("deprecation")
    private static int[] expected(Display display) {
        DisplayMetrics m = new DisplayMetrics();
        display.getRealMetrics(m);
        return new int[]{m.widthPixels, m.heightPixels};
    }

    private static Display defaultDisplay(Context context) {
        return context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
    }

    @Config(sdk = 34, qualifiers = "w411dp-h891dp-xxhdpi")
    @Test public void api34UsesWindowMetricsAndMatchesTheRealDisplay() {
        Context context = RuntimeEnvironment.getApplication();
        Display display = defaultDisplay(context);
        int[] size = ScreenCaptureSizing.realDisplaySize(context, display);
        assertTrue(size[0] > 0 && size[1] > size[0]);
        assertArrayEquals(expected(display), size);
    }

    @Config(sdk = 30, qualifiers = "w411dp-h891dp-xxhdpi")
    @Test public void api30FallsBackToRealMetrics() {
        Context context = RuntimeEnvironment.getApplication();
        Display display = defaultDisplay(context);
        assertArrayEquals(expected(display), ScreenCaptureSizing.realDisplaySize(context, display));
    }

    @Config(sdk = 34)
    @Test public void noDisplayUsesTheResourcesMetrics() {
        Context context = RuntimeEnvironment.getApplication();
        DisplayMetrics m = context.getResources().getDisplayMetrics();
        assertArrayEquals(new int[]{m.widthPixels, m.heightPixels}, ScreenCaptureSizing.realDisplaySize(context, null));
    }
}
