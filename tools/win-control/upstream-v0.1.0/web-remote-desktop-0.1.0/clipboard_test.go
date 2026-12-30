package main

import (
	"encoding/json"
	"net/http"
	"testing"
)

func TestClipboardHubVersionsAndDedupes(t *testing.T) {
	resetClipboardHubForTest()
	state, changed := setClipboardHub("  hello desk  ", "phone")
	if !changed || state.Text != "hello desk" || state.Version != 1 || state.Source != "phone" {
		t.Fatalf("first set = %+v changed=%v", state, changed)
	}
	state, changed = setClipboardHub("hello desk", "phone")
	if changed || state.Version != 1 {
		t.Fatalf("same text must not bump the version: %+v changed=%v", state, changed)
	}
	state, changed = setClipboardHub("from the laptop", "anything")
	if !changed || state.Version != 2 || state.Source != "laptop" {
		t.Fatalf("second set = %+v changed=%v", state, changed)
	}
	if _, changed := setClipboardHub("   ", "phone"); changed {
		t.Fatal("empty text must never be stored")
	}
}

func TestClipboardHandlerGetPostAndValidation(t *testing.T) {
	withTestConfig(t, t.TempDir())
	resetClipboardHubForTest()

	if res := serve(t, "GET", "/clipboard", "", nil); res.Code != http.StatusUnauthorized {
		t.Fatalf("clipboard without token: %d", res.Code)
	}

	res := serve(t, "POST", "/clipboard?t="+testToken, `{"text":"shared over HTTP","source":"phone"}`, nil)
	if res.Code != http.StatusOK {
		t.Fatalf("POST /clipboard: %d (%s)", res.Code, res.Body.String())
	}
	var state clipboardState
	if err := json.Unmarshal(res.Body.Bytes(), &state); err != nil {
		t.Fatalf("POST response is not clipboard JSON: %v", err)
	}
	if state.Text != "shared over HTTP" || state.Version != 1 || state.Source != "phone" {
		t.Fatalf("POST response = %+v", state)
	}

	res = serve(t, "GET", "/clipboard?t="+testToken, "", nil)
	if res.Code != http.StatusOK {
		t.Fatalf("GET /clipboard: %d", res.Code)
	}
	state = clipboardState{}
	if err := json.Unmarshal(res.Body.Bytes(), &state); err != nil || state.Text != "shared over HTTP" {
		t.Fatalf("GET response = %+v err=%v", state, err)
	}

	if res := serve(t, "POST", "/clipboard?t="+testToken, `{"text":"  "}`, nil); res.Code != http.StatusBadRequest {
		t.Fatalf("empty clipboard POST should be 400, got %d", res.Code)
	}
	if res := serve(t, "DELETE", "/clipboard?t="+testToken, "", nil); res.Code != http.StatusMethodNotAllowed {
		t.Fatalf("DELETE should be 405, got %d", res.Code)
	}
}
