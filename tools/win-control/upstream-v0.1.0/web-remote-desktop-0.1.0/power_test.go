package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSleepAcknowledgesBeforeLaptopSuspends(t *testing.T) {
	previous := schedulePowerAction
	defer func() { schedulePowerAction = previous }()
	called := false
	schedulePowerAction = func(action string) { called = action == "sleep" }
	req := httptest.NewRequest("POST", "/power", strings.NewReader(`{"action":"sleep","confirm":true}`))
	res := httptest.NewRecorder()
	powerHandler(res, req)
	if res.Code != http.StatusAccepted {
		t.Fatalf("got %d, want 202", res.Code)
	}
	if !strings.Contains(res.Body.String(), `"scheduled":true`) || !called {
		t.Fatalf("sleep was not acknowledged and scheduled: %s", res.Body.String())
	}
}

func TestPowerHandlerRequiresExplicitConfirmation(t *testing.T) {
	for _, body := range []string{`{"action":"sleep"}`, `{"action":"shutdown"}`} {
		req := httptest.NewRequest("POST", "/power", strings.NewReader(body))
		res := httptest.NewRecorder()
		powerHandler(res, req)
		if res.Code != 400 {
			t.Fatalf("%s: got %d, want 400", body, res.Code)
		}
	}
}

func TestPowerHandlerRejectsUnknownAction(t *testing.T) {
	req := httptest.NewRequest("POST", "/power", strings.NewReader(`{"action":"format-disk","confirm":true}`))
	res := httptest.NewRecorder()
	powerHandler(res, req)
	if res.Code != 400 {
		t.Fatalf("got %d, want 400", res.Code)
	}
}

func TestUnlockActionIsSupported(t *testing.T) {
	if !supportedPowerAction("unlock") {
		t.Fatal("unlock must be accepted so it can wake the sign-in display")
	}
}

func TestLockActionIsForwardedToWindows(t *testing.T) {
	previous := powerActionRunner
	defer func() { powerActionRunner = previous }()
	action := ""
	powerActionRunner = func(value string) error { action = value; return nil }
	req := httptest.NewRequest("POST", "/power", strings.NewReader(`{"action":"lock"}`))
	res := httptest.NewRecorder()
	powerHandler(res, req)
	if res.Code != http.StatusOK || action != "lock" {
		t.Fatalf("got status %d and action %q, want 200 and lock", res.Code, action)
	}
}

func TestModernStandbyNeverUsesSetSuspendState(t *testing.T) {
	caps := make([]byte, systemPowerCapabilitiesSize)
	caps[spcAoAc] = 1
	aoac, s3, ok := parsePowerCapabilities(caps)
	if !ok || !aoac || s3 {
		t.Fatalf("parse AoAc: %v %v %v", aoac, s3, ok)
	}
	if chooseSleepMethod(aoac, s3, ok) != sleepDisplayOff {
		t.Fatal("an S0 low power idle laptop must sleep by turning the display off")
	}
	// Some firmware reports both; AoAc still wins.
	caps[spcSystemS3] = 1
	aoac, s3, ok = parsePowerCapabilities(caps)
	if chooseSleepMethod(aoac, s3, ok) != sleepDisplayOff {
		t.Fatal("AoAc with S3 also reported must still use display-off standby")
	}
	// Classic S3 laptop.
	caps[spcAoAc] = 0
	aoac, s3, ok = parsePowerCapabilities(caps)
	if !s3 || aoac || chooseSleepMethod(aoac, s3, ok) != sleepSuspend {
		t.Fatal("an S3 laptop should use SetSuspendState")
	}
	// Unknown (short buffer or failed call): keep the old path.
	if _, _, ok := parsePowerCapabilities(caps[:20]); ok {
		t.Fatal("short buffer must not parse")
	}
	if chooseSleepMethod(false, false, false) != sleepSuspend {
		t.Fatal("unknown capabilities keep SetSuspendState with the display-off fallback")
	}
}
