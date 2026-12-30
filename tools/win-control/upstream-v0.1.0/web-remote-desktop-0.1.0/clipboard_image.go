package main

import (
	"bytes"
	"encoding/json"
	"image/png"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Shared clipboard pictures and the PC → phone notification queue.
//
// Pictures mirror the text hub in clipboard.go: one versioned PNG snapshot
// with the same field names as the phone's DeskStore, so the phone can tell
// "new picture" from "nothing changed" by version and bytes. The picture is
// deliberately hub-only for now: the laptop browser pastes it with
// navigator.clipboard (ClipboardItem), which needs no native Win32 DIB
// conversion, and the phone polls the hub the same way it polls /clipboard.
//
// /notify queues a notification the phone shows on its next poll of
// /notifications/pending (which drains the queue). That is the PC → phone
// direction of the desk: "show this on my phone".

const maxClipboardImageBytes = 12 << 20

var pngMagic = []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}

type clipboardImageState struct {
	Source    string `json:"source"`
	Version   int64  `json:"version"`
	UpdatedAt int64  `json:"updatedAt"`
	Width     int    `json:"width"`
	Height    int    `json:"height"`
	Bytes     int    `json:"bytes"`
}

var clipboardImageHub = struct {
	sync.Mutex
	png   []byte
	state clipboardImageState
}{}

func clipboardImageSnapshot() (clipboardImageState, []byte) {
	clipboardImageHub.Lock()
	defer clipboardImageHub.Unlock()
	cp := make([]byte, len(clipboardImageHub.png))
	copy(cp, clipboardImageHub.png)
	return clipboardImageHub.state, cp
}

// setClipboardImageHub stores a PNG and reports whether anything changed.
// Re-setting identical bytes is not a change (same echo rule as text).
func setClipboardImageHub(data []byte, source string, width, height int) (clipboardImageState, bool) {
	clipboardImageHub.Lock()
	defer clipboardImageHub.Unlock()
	if len(data) == 0 || bytes.Equal(data, clipboardImageHub.png) {
		return clipboardImageHub.state, false
	}
	cp := make([]byte, len(data))
	copy(cp, data)
	clipboardImageHub.png = cp
	clipboardImageHub.state = clipboardImageState{
		Source:    normalizeClipboardSource(source),
		Version:   clipboardImageHub.state.Version + 1,
		UpdatedAt: time.Now().UnixMilli(),
		Width:     width,
		Height:    height,
		Bytes:     len(data),
	}
	return clipboardImageHub.state, true
}

func resetClipboardImageHubForTest() {
	clipboardImageHub.Lock()
	defer clipboardImageHub.Unlock()
	clipboardImageHub.png = nil
	clipboardImageHub.state = clipboardImageState{}
}

// clipboardImageHandler serves the picture metadata and accepts new pictures:
//   GET  /clipboard-image            -> metadata JSON (404 when none shared)
//   POST /clipboard-image?source=... -> stores a PNG body
func clipboardImageHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	switch r.Method {
	case http.MethodGet:
		state, data := clipboardImageSnapshot()
		if len(data) == 0 {
			w.Header().Set("Content-Type", "application/json")
			http.Error(w, `{"error":"No picture has been shared yet."}`, http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(state)
	case http.MethodPost:
		body := http.MaxBytesReader(w, r.Body, maxClipboardImageBytes)
		data, err := io.ReadAll(body)
		if err != nil || len(data) == 0 {
			http.Error(w, `{"error":"Empty picture."}`, http.StatusBadRequest)
			return
		}
		if !bytes.HasPrefix(data, pngMagic) {
			http.Error(w, `{"error":"Only PNG pictures can be shared."}`, http.StatusBadRequest)
			return
		}
		width, height := 0, 0
		if cfg, derr := png.DecodeConfig(bytes.NewReader(data)); derr == nil {
			width, height = cfg.Width, cfg.Height
		}
		state, _ := setClipboardImageHub(data, r.URL.Query().Get("source"), width, height)
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(state)
	default:
		http.Error(w, `{"error":"GET or POST only"}`, http.StatusMethodNotAllowed)
	}
}

// clipboardImageDataHandler serves the PNG bytes themselves.
func clipboardImageDataHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, `{"error":"GET only"}`, http.StatusMethodNotAllowed)
		return
	}
	_, data := clipboardImageSnapshot()
	if len(data) == 0 {
		w.Header().Set("Content-Type", "application/json")
		http.Error(w, `{"error":"No picture has been shared yet."}`, http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.Itoa(len(data)))
	if r.Method == http.MethodGet {
		_, _ = w.Write(data)
	}
}

// ------------------------------------------------------------ PC → phone notifications

type pendingNotification struct {
	Title string `json:"title"`
	Text  string `json:"text"`
	At    int64  `json:"at"`
}

var pendingNotifyQueue = struct {
	sync.Mutex
	items []pendingNotification
}{}

func queuePendingNotification(title, text string) {
	title = strings.TrimSpace(title)
	text = strings.TrimSpace(text)
	if title == "" && text == "" {
		return
	}
	pendingNotifyQueue.Lock()
	defer pendingNotifyQueue.Unlock()
	pendingNotifyQueue.items = append(pendingNotifyQueue.items, pendingNotification{
		Title: title, Text: text, At: time.Now().UnixMilli(),
	})
	if len(pendingNotifyQueue.items) > 50 {
		pendingNotifyQueue.items = pendingNotifyQueue.items[len(pendingNotifyQueue.items)-50:]
	}
}

func drainPendingNotifications() []pendingNotification {
	pendingNotifyQueue.Lock()
	defer pendingNotifyQueue.Unlock()
	items := pendingNotifyQueue.items
	pendingNotifyQueue.items = nil
	if items == nil {
		items = []pendingNotification{}
	}
	return items
}

func resetPendingNotificationsForTest() {
	pendingNotifyQueue.Lock()
	defer pendingNotifyQueue.Unlock()
	pendingNotifyQueue.items = nil
}

type notifyRequest struct {
	Title string `json:"title"`
	Text  string `json:"text"`
}

// notifyHandler queues a notification for the phone (POST /notify).
func notifyHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	if r.Method != http.MethodPost {
		http.Error(w, `{"error":"POST only"}`, http.StatusMethodNotAllowed)
		return
	}
	var req notifyRequest
	body := http.MaxBytesReader(w, r.Body, 64<<10)
	if err := json.NewDecoder(body).Decode(&req); err != nil {
		http.Error(w, `{"error":"bad json"}`, http.StatusBadRequest)
		return
	}
	if strings.TrimSpace(req.Title) == "" && strings.TrimSpace(req.Text) == "" {
		http.Error(w, `{"error":"Nothing to show."}`, http.StatusBadRequest)
		return
	}
	queuePendingNotification(req.Title, req.Text)
	_ = json.NewEncoder(w).Encode(map[string]bool{"ok": true})
}

// pendingNotificationsHandler drains the queue for the phone's next poll.
func pendingNotificationsHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	if r.Method != http.MethodGet {
		http.Error(w, `{"error":"GET only"}`, http.StatusMethodNotAllowed)
		return
	}
	_ = json.NewEncoder(w).Encode(map[string]interface{}{
		"notifications": drainPendingNotifications(),
	})
}
