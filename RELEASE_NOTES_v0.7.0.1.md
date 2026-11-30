# PocketBridge 0.7.0.1

**Read this first: nothing in this release has been tested on a real phone, a Windows PC or a real hotspot.**
Everything below is covered by automated tests: Android unit tests on Robolectric, Go tests on Linux and on the Windows CI runner, and Node checks of the web page. These tests cannot show how it behaves on your hardware. Please report anything that does not work.

Android: versionName 0.7.0.1, versionCode 46. Windows: PocketBridge Desktop 0.7.0.1 (x64 and ARM64 installers, portable ZIPs).

## Upgrading
- **From 0.6.0.12 (GitHub release):** installs directly over it. Your chat history and received files are kept.
- **On the 0.7.0.0 test build from Google Drive? Uninstall it first.** That build was signed with a different key from the GitHub releases, so Android will not install 0.7.0.1 over it ("App not installed" / package conflicts). Uninstalling 0.7.0.0 **deletes its chat history and received files**, so copy anything you want to keep (for example from the Received files list to Downloads) before you uninstall. Then install this APK.
- 0.7.0.1 is signed with the same release key as v0.6.0.11 and v0.6.0.12 (`CN=PocketBridge Release`, certificate SHA-256 `f62259f6…08a4d0`), and later GitHub releases will be too.

## What changed

### Screen sharing
- The phone encodes with hardware H.264 when it can, so laptops see less lag.
- The laptop's Edge presenter sends at native resolution, with a 12 Mbps ceiling.
- On Android 12 and newer, the capture size comes from the modern window-metrics API. Older Android versions use the previous call.

### Laptop power from the phone
- Lock, wake, sleep, restart and shut down.
- **Sleep on Modern Standby laptops:** most current Windows laptops have no classic sleep state (S0 low power idle). The helper now detects this and turns the display off, which is how Windows enters standby on these machines. It no longer calls the old suspend function on them, which could fail or hibernate instead.

### Airplane-mode reset
- From the phone, the Windows app or Edge: airplane on, airplane off, then the hotspot comes back on, and the laptop rejoins.
- It is automatic after a one-time adb grant or with the accessibility option. Otherwise the phone walks you through the steps.

### Files and transfers
- Six sort orders everywhere: name A–Z and Z–A, newest, oldest, largest, smallest.
- Downloads go to Edge's Downloads or the phone's Download/PocketBridge folder.
- Big Edge downloads (32 MB and over) use parallel connections. The save dialog now opens in Downloads.
- Resumable, parallel transfers in both directions, folders keep their structure, and many small files are sent as one batch.
- Transfers keep running in a background service.

### Chat
- **The message list scrolls on its own.** It used to be a scrolling box inside a scrolling page, so dragging often moved the page instead and older messages were hard to reach.
- The big title is hidden on the Chat tab so the messages get more room, and the controls are more compact.
- "Clear" now asks before it deletes the conversation.
- The chat keeps the last 100 messages, as before.
- File buttons by type: video gets Play, Play in VLC and Download; music gets Play and Download; other files get Open and Download.

### Camera
- Two-way camera calls need approval on both sides. No camera turns on until both sides have accepted.

### Windows app (PocketBridge Desktop)
- Installable app with a tray icon, an optional start with Windows, and a window for pairing and controls.
- It has not been run on a real Windows PC yet.

### Under the hood
- The Clone feature is gone completely.
- Deprecated Android calls were updated where it was cheap to do so.
- The Windows helper's tests pass on the Windows CI runner again. A timing race in one test was fixed.

## Known limits
- Nothing has been device-tested. See docs/REVIEW_0.7.0.1.md for the exact manual check for each feature.
- Plain `http://192.168.x.x` pages cannot be installed as an app in Edge. Use PocketBridge Desktop instead (see docs/EDGE_INSTALL.md).
