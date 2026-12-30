package main

import (
	"bytes"
	"encoding/json"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"strings"
	"testing"
)

func mustPNG(t *testing.T, w, h int, c color.Color) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, c)
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatalf("encode png: %v", err)
	}
	return buf.Bytes()
}

func TestClipboardImageHubVersionsAndDedupes(t *testing.T) {
	resetClipboardImageHubForTest()
	first := mustPNG(t, 4, 3, color.RGBA{R: 255, A: 255})
	state, changed := setClipboardImageHub(first, "phone", 4, 3)
	if !changed || state.Version != 1 || state.Source != "phone" || state.Width != 4 || state.Height != 3 {
		t.Fatalf("first set = %+v changed=%v", state, changed)
	}
	state, changed = setClipboardImageHub(first, "phone", 4, 3)
	if changed || state.Version != 1 {
		t.Fatalf("identical bytes must not bump the version: %+v changed=%v", state, changed)
	}
	second := mustPNG(t, 2, 2, color.RGBA{G: 255, A: 255})
	state, changed = setClipboardImageHub(second, "laptop", 2, 2)
	if !changed || state.Version != 2 || state.Source != "laptop" {
		t.Fatalf("second set = %+v changed=%v", state, changed)
	}
}

func TestClipboardImageHandlersRoundTrip(t *testing.T) {
	withTestConfig(t, t.TempDir())
	resetClipboardImageHubForTest()

	// Nothing shared yet: metadata and data are both 404.
	if res := serve(t, "GET", "/clipboard-image?t="+testToken, "", nil); res.Code != http.StatusNotFound {
		t.Fatalf("empty meta: %d", res.Code)
	}
	if res := serve(t, "GET", "/clipboard-image/data?t="+testToken, "", nil); res.Code != http.StatusNotFound {
		t.Fatalf("empty data: %d", res.Code)
	}
	// Unauthenticated callers still get 401.
	if res := serve(t, "GET", "/clipboard-image", "", nil); res.Code != http.StatusUnauthorized {
		t.Fatalf("meta without token: %d", res.Code)
	}

	data := mustPNG(t, 5, 5, color.RGBA{B: 255, A: 255})
	res := serve(t, "POST", "/clipboard-image?t="+testToken+"&source=phone", string(data), nil)
	if res.Code != http.StatusOK {
		t.Fatalf("POST image: %d (%s)", res.Code, res.Body.String())
	}
	var meta clipboardImageState
	if err := json.Unmarshal(res.Body.Bytes(), &meta); err != nil {
		t.Fatalf("meta json: %v", err)
	}
	if meta.Version != 1 || meta.Source != "phone" || meta.Width != 5 || meta.Height != 5 || meta.Bytes != len(data) {
		t.Fatalf("meta = %+v", meta)
	}

	res = serve(t, "GET", "/clipboard-image/data?t="+testToken, "", nil)
	if res.Code != http.StatusOK || !bytes.Equal(res.Body.Bytes(), data) {
		t.Fatalf("GET data: %d, equal=%v", res.Code, bytes.Equal(res.Body.Bytes(), data))
	}
	if ct := res.Header().Get("Content-Type"); ct != "image/png" {
		t.Fatalf("data content type: %q", ct)
	}

	// Non-PNG bodies are refused.
	res = serve(t, "POST", "/clipboard-image?t="+testToken, "", strings.NewReader("not a png"))
	if res.Code != http.StatusBadRequest {
		t.Fatalf("non-png POST: %d", res.Code)
	}
}

func TestNotifyQueueDrainsOnce(t *testing.T) {
	withTestConfig(t, t.TempDir())
	resetPendingNotificationsForTest()

	res := serve(t, "POST", "/notify?t="+testToken, `{"title":"Hi","text":"from the laptop"}`, nil)
	if res.Code != http.StatusOK {
		t.Fatalf("POST /notify: %d (%s)", res.Code, res.Body.String())
	}
	res = serve(t, "POST", "/notify?t="+testToken, `{"title":"","text":""}`, nil)
	if res.Code != http.StatusBadRequest {
		t.Fatalf("empty notify: %d", res.Code)
	}

	res = serve(t, "GET", "/notifications/pending?t="+testToken, "", nil)
	if res.Code != http.StatusOK {
		t.Fatalf("GET pending: %d", res.Code)
	}
	var payload struct {
		Notifications []pendingNotification `json:"notifications"`
	}
	if err := json.Unmarshal(res.Body.Bytes(), &payload); err != nil {
		t.Fatalf("pending json: %v", err)
	}
	if len(payload.Notifications) != 1 || payload.Notifications[0].Text != "from the laptop" {
		t.Fatalf("pending = %+v", payload.Notifications)
	}
	// Drained: the next poll sees an empty list, not a repeat.
	res = serve(t, "GET", "/notifications/pending?t="+testToken, "", nil)
	if err := json.Unmarshal(res.Body.Bytes(), &payload); err != nil {
		t.Fatalf("pending json 2: %v", err)
	}
	if len(payload.Notifications) != 0 {
		t.Fatalf("second poll must be empty, got %+v", payload.Notifications)
	}
}
