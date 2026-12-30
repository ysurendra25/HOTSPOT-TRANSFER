package main

import (
	"encoding/json"
	"net/http"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// Shared clipboard hub, TwinDesk-style. The phone, the laptop browser and
// (on Windows) native apps copying/pasting all meet here: one versioned
// snapshot with the same field names as the phone's DeskStore, so the phone
// can tell "new copy arrived" from "nothing changed" by version and text.
//
// On Windows the hub is kept in step with the real Windows clipboard
// (clipboard_windows.go polls it and hub updates are written back); on other
// platforms the hub is in-memory only, which is enough for tests and for
// browser-to-phone sync.

const maxClipboardChars = 100_000

type clipboardState struct {
	Text      string `json:"text"`
	Source    string `json:"source"`
	Version   int64  `json:"version"`
	UpdatedAt int64  `json:"updatedAt"`
}

var clipboardHub = struct {
	sync.Mutex
	state clipboardState
}{}

func clipboardSnapshot() clipboardState {
	clipboardHub.Lock()
	defer clipboardHub.Unlock()
	return clipboardHub.state
}

// sanitiseClipboardText mirrors the phone's DeskStore.sanitiseClipboard:
// trimmed, empty becomes "", and very long text is cut to the shared cap.
func sanitiseClipboardText(text string) string {
	clean := strings.TrimSpace(text)
	if clean == "" {
		return ""
	}
	if utf8.RuneCountInString(clean) > maxClipboardChars {
		runes := []rune(clean)
		clean = string(runes[:maxClipboardChars])
	}
	return clean
}

func normalizeClipboardSource(source string) string {
	if source == "phone" {
		return "phone"
	}
	return "laptop"
}

// setClipboardHub stores new text and reports whether anything changed.
// Re-setting the same text is not a change, so the phone polling us and us
// polling the Windows clipboard cannot chase each other in a loop.
func setClipboardHub(text, source string) (clipboardState, bool) {
	clean := sanitiseClipboardText(text)
	clipboardHub.Lock()
	defer clipboardHub.Unlock()
	if clean == "" || clean == clipboardHub.state.Text {
		return clipboardHub.state, false
	}
	clipboardHub.state = clipboardState{
		Text:      clean,
		Source:    normalizeClipboardSource(source),
		Version:   clipboardHub.state.Version + 1,
		UpdatedAt: time.Now().UnixMilli(),
	}
	return clipboardHub.state, true
}

func resetClipboardHubForTest() {
	clipboardHub.Lock()
	defer clipboardHub.Unlock()
	clipboardHub.state = clipboardState{}
}

type clipboardRequest struct {
	Text   string `json:"text"`
	Source string `json:"source"`
}

func clipboardHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	switch r.Method {
	case http.MethodGet:
		_ = json.NewEncoder(w).Encode(clipboardSnapshot())
	case http.MethodPost:
		var req clipboardRequest
		body := http.MaxBytesReader(w, r.Body, 2<<20)
		if err := json.NewDecoder(body).Decode(&req); err != nil {
			http.Error(w, `{"error":"bad json"}`, http.StatusBadRequest)
			return
		}
		if sanitiseClipboardText(req.Text) == "" {
			http.Error(w, `{"error":"Clipboard text is empty."}`, http.StatusBadRequest)
			return
		}
		state, changed := setClipboardHub(req.Text, req.Source)
		if changed {
			// Best effort: on Windows this makes the text pasteable in any app.
			setNativeClipboardText(state.Text)
		}
		_ = json.NewEncoder(w).Encode(state)
	default:
		http.Error(w, `{"error":"GET or POST only"}`, http.StatusMethodNotAllowed)
	}
}
