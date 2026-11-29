# PocketBridge Desktop (Windows)

The installable laptop app. It is the Windows helper in
`tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0` built with
`-X main.appMode=desktop` (the portable helper exe does the same with `--desktop`).

## What runs

- The helper on `:7070`, unchanged (the phone reaches the laptop through it).
  Its config, log and link file live in `%LOCALAPPDATA%\PocketBridgeDesktop`.
- A control server on `127.0.0.1:7071` (loopback peers and an exact
  `127.0.0.1:7071` / `localhost:7071` Host only):
  - `/_desktop/` – the control page, its manifest, service worker and icons
    (strict CSP, no inline script).
  - `/_desktop/api/*` – `state`, `pair` (checks the code with the phone's
    `/api/session`), `find` (saved phone, then every address of this laptop's
    private /24s, `.1` first, on port 43117 `/health`), `ping`, `prefs`
    (keep Wi-Fi), `laptop-power`, `laptop-airplane` (on/off/cycle, keep
    Wi-Fi), `phone-airplane` (cycle/on/off via the phone's `/api/airplane`,
    the laptop keeps rejoining the hotspot), `open` (phone, screen, camera,
    files, desktop), `autostart`, `keep-awake`, `firewall`, `helper-qr.png`,
    `show`, `quit`. Every non-GET needs `X-PB-Desktop: 1` and a JSON body.
  - everything else – reverse-proxied to the paired phone with its code put in
    the query (a stale `code` is replaced; `token` requests are left alone).
    The phone page gets the install manifest, the service worker and the code
    in its `localStorage` key, so it opens unlocked and Edge offers
    "Install this site as an app". Cross-site writes are refused (Origin /
    Sec-Fetch-Site), the phone's CORS headers and cookies are dropped, and
    streams are not buffered.
- The control window: WebView2 in a child process (`--window`), so a WebView2
  failure cannot stop the helper; an Edge `--app` window when the WebView2
  runtime is missing or the child fails. The phone page, screen share and
  camera open in Edge app windows (default profile, so installing the phone
  page works normally).
- A tray icon: open, phone page, phone airplane cycle, laptop airplane cycle,
  screen, camera, lock, Start with Windows, quit. Click opens the window.
- AppUserModelID `PocketBridge.Desktop` on the process and (via
  `--stamp-shortcut <lnk>`) on the Start menu and desktop shortcuts.
- Start with Windows: `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`,
  value `PocketBridge Desktop` = `"<exe>" --hidden`.
- Single instance: a second start finds 7071 taken, asks the running copy to
  show its window and exits. `--quit` asks it to quit (exit 0 = one was
  running, 5 = none).

## Build

```
bash tools/desktop/build-desktop.sh          # -> build/desktop/
```

Needs Go 1.26+, `go install github.com/tc-hib/go-winres@v0.3.3`, makensis 3.x
(`apt install nsis`) and python3. It produces, for x64 and arm64, the per-user
setup (`installer.nsi`) and a portable ZIP with `PocketBridge-Desktop.exe`,
`WebView2Loader.dll`, `README.txt`, `LICENSE.txt` and `THIRD_PARTY_NOTICES.md`.
The release workflow's `windows-desktop` job runs the same script.

`make-icons.py` redraws `icon.ico` and the page icons from the Android launcher
icon; `winres.json` holds the exe icon, manifest and version (keep it equal to
`versionName`).

## Installer

Per user, no administrator: `%LOCALAPPDATA%\Programs\PocketBridge Desktop`,
Start menu entry (with the AppUserModelID), optional desktop shortcut, Start
with Windows checkbox (on), uninstaller in Settings > Apps. Running a newer
setup upgrades in place: the running copy is asked to quit (then killed if it
hangs), files are replaced, earlier choices are kept, and a silent (`/S`)
upgrade restarts a copy that was running. The arm64 setup refuses non-ARM64
PCs; the x64 setup refuses 32-bit Windows and suggests the arm64 build on
ARM64. The firewall rule needs an administrator, so the app offers it as a
button (one UAC prompt) instead of the installer adding it.
