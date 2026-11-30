package com.pocketbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.NotificationManager;
import android.provider.Settings;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** /api/airplane on the phone: status, on/off, the airplane on -> off -> hotspot cycle and its guided fallback. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AirplaneControllerTest {
    private Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AirplaneController.finishCycle("idle");
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0);
    }

    @After public void tearDown() { AirplaneController.finishCycle("idle"); }

    private JSONObject post(String action) throws Exception {
        return AirplaneController.handleApi(app, "POST", new JSONObject().put("action", action).put("from", "edge"));
    }

    /** Robolectric starts with a mobile network that never goes away; with none, the setting is trusted. */
    private void noMobileNetwork() {
        shadowOf(app.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
    }

    @Test public void radiosThatIgnoreTheSettingAreDetectedAndTheSettingIsPutBack() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        // The default Robolectric mobile network stays up: like a phone whose radios ignore the setting.
        JSONObject on = post("on");
        assertTrue(on.getBoolean("manual"));
        assertEquals(0, airplane());
        assertTrue(AirplaneController.status(app).getString("lastResult").contains("ignores the airplane setting"));
    }

    private int airplane() { return Settings.Global.getInt(app.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, -1); }

    @Test public void statusDescribesThePhoneAndTheRouteItWouldUse() throws Exception {
        JSONObject state = AirplaneController.handleApi(app, "GET", new JSONObject());
        assertEquals("phone", state.getString("side"));
        assertFalse(state.getBoolean("on"));
        assertEquals("guided", state.getString("method"));
        assertFalse(state.getBoolean("automatic"));
        assertFalse(state.getBoolean("cycling"));
        assertTrue(state.getString("adbCommand").contains("WRITE_SECURE_SETTINGS"));
    }

    @Test public void onAndOffWithoutThePermissionShowTheGuideInsteadOfPretending() throws Exception {
        JSONObject already = post("off");
        assertEquals("already off", already.getString("result"));
        JSONObject on = post("on");
        assertTrue(on.getBoolean("manual"));
        assertEquals(0, airplane());
        NotificationManager notifications = app.getSystemService(NotificationManager.class);
        assertEquals(1, shadowOf(notifications).getAllNotifications().size());
    }

    @Test public void onAndOffWithSecureSettingsSwitchTheSetting() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        noMobileNetwork();
        assertEquals("secure-settings", AirplaneController.method(app));
        assertEquals("switched on automatically", post("on").getString("result"));
        assertEquals(1, airplane());
        assertEquals("switched off automatically", post("off").getString("result"));
        assertEquals(0, airplane());
    }

    @Test public void cycleTurnsAirplaneOnThenOffThenAsksForTheHotspot() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        noMobileNetwork();
        JSONObject started = post("cycle");
        assertTrue(started.getBoolean("started"));
        // A second request while one runs is refused, not queued.
        JSONObject again = post("cycle");
        assertFalse(again.getBoolean("ok"));
        assertEquals(409, again.getInt("httpStatus"));
        boolean sawOn = false;
        long deadline = System.currentTimeMillis() + 20_000;
        String step = "";
        while (System.currentTimeMillis() < deadline) {
            if (airplane() == 1) sawOn = true;
            step = AirplaneController.status(app).getString("step");
            String result = AirplaneController.status(app).getString("lastResult");
            if (result.contains("hotspot")) break;
            Thread.sleep(50);
        }
        assertTrue("airplane mode went on during the cycle", sawOn);
        assertEquals("airplane mode is off again", 0, airplane());
        assertEquals("the hotspot step comes last", "hotspot", step);
        // Robolectric has no hotspot, so the phone is asked to switch it back on.
        assertTrue(AirplaneController.status(app).getString("lastResult").contains("Turn the hotspot back on"));
    }

    @Test public void cycleWithNoAutomaticRouteHandsOverToTheGuidedScreen() throws Exception {
        assertTrue(post("cycle").getBoolean("started"));
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && !"guided".equals(AirplaneController.status(app).getString("step"))) Thread.sleep(50);
        assertEquals("guided", AirplaneController.status(app).getString("step"));
        assertEquals(0, airplane());
    }
}
