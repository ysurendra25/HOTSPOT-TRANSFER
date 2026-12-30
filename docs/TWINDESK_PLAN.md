# PocketBridge → TwinDesk-like: audit of every version, gap analysis, and build plan

This document is the plan the app is now built against. It was written by
reading, in order:

1. every PocketBridge release note in this repo
   (`README.md` sections for 0.5.9–0.5.9.3 and 0.6.0.3–0.6.0.6, plus
   `RELEASE_NOTES_v0.5.9.4.md` … `RELEASE_NOTES_v0.6.0.6.md`), and
2. the TwinDesk project (https://github.com/InukaAsith/TwinDesk) — its README
   feature pages for computers, Android, and TwinDesk Web.

**Verdict up front:** PocketBridge 0.6.0.6 is *not* TwinDesk-like, and that is
the mismatch. PocketBridge is a phone-as-server media viewer: the phone serves
files and a view-only screen stream to a laptop browser, and a separate
Windows helper is bolted on for laptop files/screen/power. TwinDesk is a
peer-to-peer "one desk": the phone is a full peer of the computer, paired
once, with shared mouse/keyboard, clipboard, notifications, calls/texts,
files/photos, camera and sound — every feature behind its own switch, over
Wi-Fi, hotspot, Wi-Fi Direct, Bluetooth or USB, with no account and no cloud.

This repo is scoped to **Android phone + Windows laptop over a local hotspot /
Wi-Fi** (the name of the project). So the target below is the TwinDesk core
that makes sense for that pair. Mac/Linux/iOS native apps, Mesh
(multi-device at once), the plugin store/AI agents, virtual-display drivers,
Bluetooth/USB transports, `scrcpy`-style single-app windows and SMB mounts are
recorded as later/out-of-scope at the end — not silently dropped, and not
pretended to be done.

---

## 1. What every PocketBridge version actually shipped

| Version | What it added (from the release notes) |
|---|---|
| ≤0.5.9 (in README) | Two connect modes (Wi-Fi mode / phone Hotspot mode), short link + 6-digit code, diagnostics card + alternate links, browse/play/download all media with byte-range seeking, H.264/AAC browser copy when a codec can't play, phone screen → browser (MJPEG, offline), nearby network name + hotspot password where Android allows, Windows helper for PC control, all local-only. |
| 0.5.9 | Four phone tabs (Connect/Screen/Library/Chat), chat on phone + laptop, phone Library tab, laptop screen inside the phone app, screen stream no longer freezes, two-at-a-time video thumbnails, real app icon. |
| 0.5.9.1 | First automated tests (JUnit + real-server HTTP tests + web-page route checker in CI), library `image`/`images` filter bug fixed, uploads checked instead of silently truncated at 16 MB, correct HTTP status lines, normalised chat senders, adaptive/mono launcher icon. |
| 0.5.9.2 | Laptop page gained the same four tabs (last tab remembered), laptop files browsable from the phone Library, album art, screen stream reads Content-Length-safe frames and self-reconnects, `/api/screen/status` diagnostics (frames, age, capture size), 512 KB transfer blocks, immediate refusal of oversized uploads. 39 tests. |
| 0.5.9.3 | Laptop tabs actually switch (CSS specificity fix), removed redundant jump links, media-type chips confined to the Files tab. |
| 0.5.9.4 | 16 MB upload cap removed (streamed, storage-checked, incomplete files deleted — a 15 GB file works if the phone has space), shared files appear in Chat with recipient confirm, Music tab (search/shuffle/prev-next/auto-next), file-size filters + list/grid memory, documents/APKs in Files, centred video + fullscreen + 10 s skips + aspect choices, screen capture no longer restarts when a viewer connects. |
| 0.5.9.5 | Low-latency screen: direct local WebRTC first (host candidates only, no STUN/relay), MJPEG fallback that drains while decoding and drops stale frames, fitted fullscreen; chat attachments from either side with prompts; full Music now-playing (art, queue, seek/volume/shuffle/repeat); 1 MiB transfer blocks. |
| 0.5.9.6 | Phone Library split into "Files on this phone" / "Files on the laptop" with laptop search + type filters; helper lists its shared folder recursively and streams media inline with ranges; helper link pasted once, shared by Screen+Library; hotspot-friendly helper profile (1280 px/10 fps/q60, buffer reuse), phone WebRTC capped 5 Mbps/24 fps; clearer chat attachment cards, one prompt for multi-file shares, queued multi-select uploads. |
| 0.5.9.7 | Universal APK; phone screen captured at native size with rotation following and more WebRTC headroom; browser shows a local preview immediately and labels transport/fallback; helper defaults to native width/30 fps/top quality; originals stream with ranges (no auto-conversion), VLC/external-player actions; chat attachment cards; authenticated Windows power (lock, wake, sleep, 15 s-cancel shutdown). |
| 0.5.9.8 | Power controls moved to Connect; laptop-screen status + JPEG fallback without MediaSource; Play-in-VLC in browser library/chat; Copy for chat text; Play/View actions; video aspect reset to original. |
| 0.5.9.9 | Dark by default + saved light/dark browser theme; Copy in Android chat; installed-player chooser on Android; laptop "Open with" player discovery; video sizing fixes; lower screen-encode load, aligned WebRTC timeouts; confirmed Sleep + fixed Windows sleep. |
| 0.6.0.1 | Video viewer fill fix; chat refresh + "View in Chat" after transfer; removed the broken browser "Open with"; loopback helper links resolved to the hotspot address; phone can pick a Windows folder/path to change the shared folder; lower screen encode load at native resolution. |
| 0.6.0.2 | Fullscreen video stage fills while keeping ratio; native-res WebRTC + JPEG worker dropping stale frames; wait for a decoded WebRTC frame before leaving the JPEG preview, longer hotspot ICE time; fallback status matches the 1280 px/20 fps cap; Windows path normalisation in helper tests. |
| 0.6.0.3 | Freeze fixes: server workers created on demand to 64 with `503 busy` instead of queueing, stuck screen viewers closed, stop closes all sockets, no CPU spin in the screen loop, chat/disk/network off the main thread, atomic chat writes. Laptop files: helper pages with a time budget and skips system folders, phone pages with retries and shows helper errors, hotspot discovery when the pasted address doesn't answer. Screen: full-frame fixes, Content-Length framing, rotation on all Android versions, native-res WebRTC up to 25 Mbps with minimal delay, native JPEG fallback. Power: shutdown privilege enabled, honest results, "Wake & show sign-in" (Windows PIN still required). Laptop screen on phone: muted autoplay allowed, access code on every request, JPEG fallback, display wake. Real wrong-code lockout; typed received files; any-tag release workflow. |
| 0.6.0.4 | Phone Library shows **laptop files only** (search reaches the helper; an exact Windows file path selects its folder); full-screen laptop viewer on Android; camera-only QR sharing (text/small files ≤128 KiB) between phone and helper; user-approved Work-profile ("Clone") section; stable CI signing key note. |
| 0.6.0.5 | Music tab audio-only; video viewer rework (Fit follows source ratio by default, Fill/Stretch/21:9/16:10/16:9/3:2/4:3/square/portrait, speed/volume/PiP, loading/error states, preload=metadata, listeners cleaned between files); chat history larger + scroll position kept + no rebuild of unchanged messages + attachments download only on the recipient's click; "Download to phone" via Android's save picker in background; laptop file list recycled rows off the UI thread. |
| 0.6.0.6 | Re-publish of 0.6.0.5 as the universal APK. |

**Pattern across 0.5.9.4 → 0.6.0.6:** every release polished the same three
things — the browser media viewer, the screen *viewer*, and transfer
robustness. None of them moved the app toward a peer "desk": no clipboard, no
notifications, no remote-input page of its own, no pairing/discovery by name,
no per-feature switches. That is exactly the gap TwinDesk fills.

## 2. The TwinDesk reference (core, phone ↔ computer)

From the TwinDesk README (Android + computers + Web sections):

- **One desk, full peer phone.** The Android phone pairs like a computer and
  gets the same features, plus calls, texts, photos, camera and remote. Pages
  on the phone: Overview, Screen, Files, Remote, Clipboard, Notifications,
  Sound, Media, Camera, General. On the computer: Overview, Connection
  (nearby devices, pairing by code/QR), Share/Receive screen, Apps, Mouse,
  Keyboard, Clipboard, Notifications, File Sharing, Audio, Camera, ReZume,
  Web/AirPlay, Multi-device, Deck, General.
- **Pair once.** Devices find each other (Nearby), pair by comparing a code or
  QR (or tapping Allow on USB), then reconnect by themselves. The current
  link and latency are always shown ("38 ms · Bluetooth").
- **Screens both ways, with control.** Phone screen in a computer window,
  controllable with mouse/keyboard; single Android apps in their own windows;
  computer screen mirrored/extended on the phone/tablet with touch.
- **One mouse and keyboard.** Push the pointer off the edge and it carries
  onto the other device; the keyboard follows. The phone is also a
  touchpad/keyboard/gamepad **Remote** for the computer.
- **Clipboard both ways** — text and pictures, per-direction switches, a
  Quick Settings tile to send it.
- **Notifications both ways** as native notifications; per-app show/hide/mute.
- **Calls and texts on the computer** (answer/decline, dial pad, contacts,
  history; read/reply SMS incl. pictures).
- **Files and photos both ways.** Browse the phone's photos and whole storage
  from the computer (save/upload/rename/delete/drag-drop); shared folders
  appear as a network drive on the other side; "Send to computer" /
  "Copy to computer" in Android's share menu; Flick — throw a file off the
  screen edge; live progress; interrupted large files resume.
- **Camera** (phone front/back camera in a window or as a webcam) and
  **sound/microphone both ways**, media controls (what's playing, seek, skip).
- **Any browser is a device** (TwinDesk Web): type `twindesk.local`, enter the
  code once; the browser then acts as a paired device with screen, files,
  clipboard, remote, camera/mic.
- **Transports:** same Wi-Fi, USB cable, Bluetooth LE, on-demand Wi-Fi Direct,
  phone hotspot. No account, no cloud, no telemetry, encrypted link.
- **Only what you turn on:** every feature starts off behind its own switch.

## 3. Gap matrix — TwinDesk core vs PocketBridge 0.6.0.6

| TwinDesk core feature | PocketBridge 0.6.0.6 | Status |
|---|---|---|
| Overview page naming connection + link + latency | "Connect" page shows link/code/diagnostics, but no paired-PC card, no latency, no link-type line | Partial |
| Pair once (code/QR), auto-reconnect, Nearby discovery | 6-digit code per session for the browser; helper link pasted once and remembered, with /24 scan discovery when it doesn't answer | Partial |
| Type a short name (`twindesk.local`) instead of an IP | Must type/copy the numeric `http://192.168…:43117` link | Missing |
| Phone screen → computer, controllable | Phone screen → laptop browser, **view-only** (WebRTC/MJPEG) | Partial |
| Computer screen → phone, touch control | Helper page in a WebView; touch/mouse/keyboard via the helper page | Partial |
| Single phone apps in windows on the PC | — (full-screen mirror only) | Missing (phase 4) |
| Mouse/keyboard crossing at the screen edge | — | Missing (phase 4) |
| Phone as touchpad/keyboard **Remote** for the PC | Only indirectly, by driving the helper's web page inside a WebView | Partial → rebuilt natively in Phase 1 |
| Shared clipboard text+pictures, per-direction switches | Nothing (only manual Copy buttons in chat/QR flows) | Missing → Phase 1 (text) |
| Notifications phone→PC (native) and PC→phone | Nothing (app posts only its own chat alerts) | Missing → Phase 1 |
| Calls on the PC (answer/decline/dialer/history) | — | Missing (phase 3) |
| Texts (SMS) read/reply on the PC | Chat/Drop ≠ SMS | Missing (phase 3) |
| Browse phone photos + **whole-storage Phone Files** from the PC (save/upload/rename/delete) | Browser shows the media library read-only (play/download/zip); folder browse/rename/delete only on the laptop-folder side via the helper | Partial → Phase 2 |
| Files both ways + live progress | Yes: upload to phone inbox, phone picker → laptop chat, laptop folder on the phone; no unified transfer list, uploads not resumable | Partial → Phase 2 |
| "Send to computer" in Android's share menu | No `ACTION_SEND` entry; must open the app and use its picker | Missing → Phase 1 |
| Drag/Flick files across the screen edge | — | Missing (phase 4) |
| Shared folders as a network drive both ways | Laptop shared folder via helper HTTP; phone "shared folder" is the inbox over HTTP only | Partial (SMB is phase 4) |
| Phone camera in a PC window / as webcam; phone mic | Camera used only for QR scanning | Missing (phase 3) |
| Sound both ways; media (now-playing) control of the phone from the PC | Browser music player plays phone audio in the browser only; no system sound sharing, no media-session control | Partial → Phase 3 |
| Browser as a paired device | Yes in spirit — the phone's web page is the browser device — but each session re-enters the code and there is no name/address shortcut | Partial → Phase 1 (`pocketbridge.local`) |
| Transports: Wi-Fi/hotspot | Wi-Fi mode + phone hotspot mode | Have |
| Transports: Wi-Fi Direct, Bluetooth, USB | — | Missing (phase 4) |
| No account/cloud/telemetry; local-only | Yes, plain HTTP on the local network (not encrypted — documented) | Have (encryption is phase 4) |
| Per-feature switches ("off means off") | All-or-nothing Start/Stop share | Missing → Phase 1 |
| Quick Settings tiles / home shortcuts / persistent notification with Exit | Foreground-service notification exists; no QS tiles | Partial → Phase 2 |
| Extra PocketBridge-only features | Music tab player, Clone/Work-profile tab, camera QR file transfer, VLC/Open-with actions, laptop power controls | Keep — they don't conflict |

## 4. Build plan (phased, against this repo's architecture)

Architecture stays: **Android app (server + UI) ⇄ Windows helper (Go)** over
the hotspot/Wi-Fi, plus the laptop browser page served by the phone. "Peer"
in this architecture means: the phone app talks directly to the helper for
PC-side features (remote input, clipboard, files, screen, power), and the
browser talks to the phone server for phone-side features — both directions
get first-class pages instead of one side being a viewer bolted on.

### Phase 1 — this release (0.7.0.0): Overview, Remote, Desk, pairing by name, feature switches

- [x] **Overview page** (renamed from Connect): paired-computer card showing
      the saved helper address, a live **link + latency** line
      ("Windows PC · 34 ms · hotspot/Wi-Fi"), Forget pairing, and the existing
      connect/diagnostics/power controls kept below.
- [x] **Per-feature switches** on Overview — Files, Screen, Clipboard,
      Notifications, Remote — persisted on the phone and enforced by the
      phone server (`/api/desk/status`, `/api/desk/features`); a switched-off
      feature is refused by the server, not just hidden in the UI.
- [x] **Remote tab**: a native touchpad on the phone driving the Windows
      helper's `/input` (move/click/right/middle/scroll/key/text) — the
      TwinDesk Remote page, without needing the helper WebView.
- [x] **Desk tab**: shared **clipboard** (text) and **notifications**, plus
      the existing chat as the device-to-device Drop.
  - Phone server: `GET/POST /api/clipboard`, `GET/POST /api/notifications`
    (`DeskStore`), gated by the feature switches.
  - Phone clipboard listener forwards copies made on the phone; the Desk page
    can pull/push the current clipboard and apply the laptop's.
  - A `NotificationListenerService` collects phone notifications into the same
    store (user enables it in Android Settings; explained on the page).
  - Windows helper: `/clipboard` hub with the same versioning, synced to the
    real Windows clipboard on Windows (poll + set), so copy in any Windows
    app ↔ paste on the phone and in the browser.
  - Laptop browser gains a **Desk tab** with the clipboard box
    (copy shown text / send text to phone) and the notifications list.
- [x] **"Send to computer" share-sheet entry** (`ACTION_SEND`/`SEND_MULTIPLE`
      activity): files/text shared from any app land in the phone inbox and
      the chat, then reach the laptop like any received file.
- [x] **Pair by short name**: the phone answers mDNS queries for
      **`pocketbridge.local`** on the hotspot/LAN (multicast lock held while
      sharing), so the laptop can open `http://pocketbridge.local:43117`
      instead of the numeric address — the TwinDesk Web pattern.
- [x] Tabs renamed to the TwinDesk phone set: **Overview · Screen · Files ·
      Remote · Desk · Clone** (Clone kept). Phone Library is Files-on-laptop
      already (0.6.0.4); the label now says Files.
- [x] Windows helper page gains a clipboard card synced to the same hub.

Acceptance: unit tests for the desk store (clipboard versioning, notification
cap/order, feature persistence), the remote-input codec and cursor math, the
mDNS packet builder/parser, and real-HTTP tests for the new routes including
"switch off Clipboard → `/api/clipboard` refused"; Go tests for the clipboard
hub; `tools/check-web-page.py` green; GitHub Actions Android + Windows builds.

### Phase 2 — files parity — shipped in 0.8.0.0

Implemented: SAF shared-folder picker + browser (list/download with ranges/
rename/delete/mkdir), raw-body upload with resume `offset`, drop-file upload
onto the Desk page, unified transfer list (`/api/transfers`, `DeskStore`
records), Quick Settings tiles (`ShareTileService`, `RingTileService`).
Pause is API-level only (resume offset); there is no pause button — uploads
are one fetch each, so chunked pause/resume UI remains future work.

- Phone Files browse from the browser: folders under a user-picked shared
  folder (SAF) with rename/delete/mkdir/upload, not just the media library;
  drop-file upload onto the page.
- Unified transfer list (both directions) with progress, pause and resume
  (resumable uploads via offset; downloads already support ranges).
- Shared-folder picker on the phone mirrored by the helper (already partly
  there) + "open laptop folder" shortcut; Quick Settings tiles
  (Send clipboard, Toggle sharing).

### Phase 3 — phone identity on the PC — shipped in 0.8.0.0 (minus call control & audio routing)

Implemented: notification reply/dismiss + per-app mute rules + OTP
auto-copy to the shared clipboard and the helper; SMS threads/messages/send
behind permission + switch; call log + battery/storage status; camera2
720p MJPEG webcam (`/api/camera/stream`); media-session snapshot + transport
control; clipboard pictures (`/clipboard-image` hub on the helper, phone
provider + paste); PC→phone notify queue (`/notify`,
`/notifications/pending`); phone actions (ring/torch/volume/notify).
Not implemented (Android limits, see §Phase 4): answering/declining calls
(default-dialer only on modern Android), phone mic/sound routing.

- Notifications: reply/dismiss actions back to the phone; per-app rules.
- SMS read/reply and calls (answer/decline) from the browser page, behind
  explicit Android permissions and feature switches (sideloaded "full app"
  style, like TwinDesk's).
- Phone camera as a browser/PC webcam window; phone mic/sound routing;
  media-session control (play/pause/seek the phone's audio from the PC).

### Phase 4 — desk behaviours and transports

- Cursor crossing at the screen edge; Flick/drag files across the edge;
  single-app windows (scrcpy-style, needs a control channel — big); transport
  fallbacks Bluetooth/USB/Wi-Fi Direct; encrypted (TLS) links; SMB shared
  folders. Each is a project on its own — planned here so Phase 1–3 don't
  paint the protocol into a corner (versioned JSON APIs, feature switches,
  and the `/api/desk/status` capability line are the seams).

### Explicitly out of scope for this repo

Native macOS/Linux/iOS apps, TwinDesk Mesh (all devices at once), the plugin
store / AI agents / automations, virtual-display drivers, Wake-on-LAN via a
saved MAC (the helper's wake-display already covers signed-in machines),
ReZume tab/document handoff. They are noted so nobody mistakes their absence
for an oversight; the user's plan is the Android-phone + Windows-laptop
hotspot pair.

## 5. What "done" means for Phase 1

**Status: shipped in 0.7.0.0** — CI green (Android unit tests + lint-free APK
build, Windows helper tests/build). The on-device checks in steps 1–5 below
(copy/paste both ways incl. the real Windows clipboard, notification listener,
`pocketbridge.local` resolution) still need one pass on a physical phone +
Windows laptop, since they cannot run in CI.

On a phone + Windows laptop on the phone's hotspot:

1. Start sharing on the phone; on the laptop open
   `http://pocketbridge.local:43117` (or the numeric link), enter the code.
2. Overview shows the paired PC with a live latency after pasting the helper
   link once; Files/Screen/Clipboard/Notifications/Remote switches turn
   features off at the server.
3. Copy text on the phone → it appears in the laptop browser Desk tab and in
   the Windows helper clipboard; copy in a Windows app → paste on the phone.
   Phone notifications (after enabling listener access) list in Desk on both
   sides.
4. Remote tab: finger moves the PC cursor, tap clicks, two fingers scroll,
   key row and type box drive the PC — with the helper running, no WebView.
5. In any Android app, Share → **Send to computer** delivers the file/text to
   the laptop chat/inbox once a share is running.
