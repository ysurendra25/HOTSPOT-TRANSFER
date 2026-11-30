# PocketBridge 0.7 — working state

Branch: `pocketbridge-0.7` (from `codex/pocketbridge-next-fix` @ c1542fb, v0.6.0.12).
Never touch `main`, tags or releases from this branch.

## Version numbers
- Branch base: versionName 0.6.0.12, versionCode 36
- Google Drive build (drive-0700.apk, aapt2 dump badging): versionName 0.7.0.0, versionCode 45
- This branch: versionName **0.7.0.1**, versionCode **46**

## Phase 1 (done, commits dcf32e3, 1b1abd8 and the follow-up)
- Screen latency fixes (ScreenEncoderPlan, HardwareEncoders), phone power relay
  (LaptopRelay, LaptopPowerClient, Go phone_relay.go), airplane-mode reset
  (AirplaneController + accessibility service + quick tile).
- phone_relay.go backs off 60 s on HTTP 429 (phone code lockout) instead of retrying.
- Unit tests: ScreenEncoderPlanTest, LaptopRelayTest, LaptopPowerClientTest, Go phase07_test.go.

## Phase 2a (done): downloads and chat actions
- Server: `?download=1` on /api/media and /api/inbox sends `Content-Disposition: attachment`
  with an ASCII `filename` and an RFC 5987 `filename*` (DownloadHeaders). Playback stays `inline`.
  Ranged responses carry a strong ETag and honour If-Range, so Edge can resume.
- /api/zip: stored entries with data descriptors (StoredZip) and an exact Content-Length when
  every file's size is known (ParcelFileDescriptor.getStatSize) and no ZIP64 is needed;
  otherwise the old streaming ZIP without a length. A provider that reports size 0 is asked
  for its real size; a truly empty file gets Content-Length: 0.
- Edge page: every Download (Library cards, viewer Original, Received files, Chat) is a link with
  the download attribute to `?download=1`. Chat buttons by type: video Play / Play in VLC
  (.m3u playlist download) / Download, music Play / Download, other Open / Download.
- Android: laptop/Edge files still land in the private chat inbox, then are copied into system
  Downloads (MediaStore Download/PocketBridge on 10+, app Downloads + DownloadManager
  addCompletedDownload on 8–9) with a progress notification (DownloadPublisher). Chat Download
  does the same (folder picker only as fallback). Play in VLC = ACTION_VIEW to org.videolan.vlc,
  chooser fallback. DownloadManager itself is not used for fetching: it binds to the default
  network and cannot reach a laptop on this phone's hotspot.
- Connect: "Hotspot speed" card (HotspotBand) when sharing over the hotspot: says 2.4 GHz when
  the band can be read (hidden SoftApConfiguration.getBand / WifiConfiguration.apBand via
  reflection), otherwise a "check the band" hint; button opens hotspot/tether settings.
- Tests: DownloadHeadersTest, ChatActionsTest, StoredZipTest, HotspotBandTest, two new
  ServerFunctionalTest cases, tools/test-chat-actions.js; check-web-page.py markers updated.

## Phase 2b (done): Library sort
- Six orders everywhere: name_asc, name_desc, date_desc (default), date_asc, size_desc, size_asc
  (LibrarySort.java; natural, case-insensitive collator: "Ep 2" < "ep 10"; every order ends on a
  unique key, so sorting is total and paging stable).
- Categories: all, videos, music (audio), images, documents, apps, other (MediaTypeClassifier.category;
  "files" = documents+apps+other stays for old clients).
- /api/files?sort=… → MediaRepository.listPage(kind, offset, limit, q, sort). Matching rows (metadata
  only) are read once, sorted in memory and kept as a snapshot keyed by kind/q/sort; offset 0 takes a
  fresh snapshot, later pages reuse it (2 min), so pages never repeat or skip. Reply echoes "sort".
- Edge page: sort select in the toolbar + visible sort buttons under the category tabs (Files tab),
  choice per category in localStorage (pb_sort_<kind>). Edge-shared files now carry lastModified.
- Android: laptop-file and Edge-shared lists get category chips (All/Videos/Music/Photos/Docs/Apps/Other)
  and a "Sort: … ▾" menu, saved per category in SharedPreferences("library", sort_<kind>); the sort is
  also sent to the helper's /files so its 5000-row cap keeps the right rows.
- Go helper: /files?sort=… (files_sort.go), echoes "sort".
- The other phone's files are listed only by the Edge page (a phone browser opening this phone's link),
  so the web sort covers them. The app itself has no own-phone media list.
- Tests: LibrarySortTest, ServerFunctionalTest.libraryEchoesTheSortItApplied, Go files_sort_test.go,
  tools/test-library-sort.js; check-web-page.py markers.

## Phase 2c (done in code, needs devices): camera approval
- CameraCall (phone server): idle → requested → accepted | declined | expired (30 s) → live → stopped.
  Asking counts as the asker's consent; the other side must accept. Fresh id per request; stale ids
  get 410; offers before both accepted get 409. Either side's stop ends it for both.
- Routes: GET /api/camera/status; POST /api/camera/request {name}, /respond {id, accept},
  /offer {id, sdp}, /stop {id}. All return the call state (CORS only for the helper's localhost page).
- CameraSessionService starts when this phone consents (request/accept, from the app after the Android
  camera permission), but opens the camera only once both accepted; follows CameraCall (mode host) or
  PeerCameraLink (mode peer). answerOffer waits up to 15 s for the camera instead of refusing (old
  signaling-order failure). Front/back switch, mirrored front preview, live flag on ICE connected,
  ICE failed → call stopped.
- Phone↔phone: PeerCameraLink polls the other phone's /api/camera/status (1 s) with its link + code
  (Copy phone link and access code); the calling phone sends the offer, the other phone's server answers.
- Edge: hotspot page Camera section polls status, shows Accept/Decline, LIVE badge, End call; Accept and
  Request open the helper's /capture-camera window (secure localhost, getUserMedia only after both
  accepted; screen source waits for a click because getDisplayMedia needs one).
- Notifications: CameraCallNotifier shows a high-priority Accept/Decline notification when the app is
  in the background (Accept opens the app for the permission prompt; Decline answers directly).
- WebRTC fixes: no STUN/TURN, UDP host candidates only (TCP/srflx/relay stripped; mDNS kept), TCP
  candidates off, GATHER_ONCE, max-bundle; hardware H.264 first (ScreenEncoderPlan.preferCodecs on the
  offer the phone answers; Edge setCodecPreferences), camera bitrates 300–3000 kbps.
- Go helper /phone-signal forwards request/respond/offer/stop bodies for /offline-camera.
- Tests: CameraCallTest, CameraSdpTest (host-only, H.264 first, link parsing), ServerFunctionalTest
  camera cases, Go phone_signal_camera_test.go.

## Phase 3a (done): transfer engine, Android side
- Core (pure Java, unit tested): TransferPlan (range split, Range/Content-Range maths, 1..16 MiB adaptive
  chunks, 2..6 connections via Concurrency), BufferPool (bounded 1 MiB buffers, HEAP/DIRECT pools),
  ResumeManifest (PBRESUME 1: size, validator, done ranges; merge, missing, atomic temp+fsync+rename),
  RelPath (safe folder paths: no ../, drive letters, reserved chars or Windows device names; depth 32;
  unique " (2)" names), BatchStream (PBB1: "PBB1" | u16 len, path, u64 size, bytes ... | u16 0).
- UploadSessions: resumable uploads in filesDir/uploads/<id>.data + <id>.pbresume. id = first 32 hex of
  SHA-256(name\nsize\nlastModified\nrelPath), so the same client file always resumes. Sparse
  preallocation (setLength), positional FileChannel writes from BufferPool.HEAP, force() then manifest save
  every 64 MiB or 2 s (and on a dropped connection, keeping the bytes that did arrive). Free space checked
  once at start (507). finish renames into received/<relPath> (or received/edge-<id>-<name>), clash -> " (2)",
  restores lastModified. Sessions are reloaded from disk after a restart; stale ones (7 days) pruned at start.
- MediaHttpServer routes (same code/token auth): POST /api/upload/start {name,size,lastModified,relPath}
  -> {id,received,missing:[[a,b]],chunk,connections,resumed}; PUT /api/upload/{id}?offset=N (raw body);
  GET / DELETE /api/upload/{id}; POST /api/upload/{id}/finish -> {id (inbox id), name, bytes};
  POST /api/upload/batch (PBB1 body, folders kept; <=20 files one chat entry each, else one chat line).
- Transport: HTTP/1.1 keep-alive (Connection: keep-alive, Keep-Alive: timeout=40) only for upload routes
  and media/inbox responses of known length; everything else still closes. SO_RCVBUF 4 MiB set before
  bind; bulk responses (>= 1 MiB) get SO_SNDBUF 4 MiB and TCP_NODELAY off; NODELAY back on for the next
  request on a kept-alive socket (control/screen keep NODELAY). 40 s idle: socket read timeout plus a
  watchdog that closes a bulk send with no progress for 40 s. Legacy /api/upload checks free space once.
  A short read on a kept-alive response now closes instead of leaving the client waiting.
- /api/inbox lists received/ recursively: id = path below received/ ("Trip/day 1/a.jpg"), plus "folder".
  /api/inbox/{id} accepts nested ids (encoded or plain slashes), checked by EdgeInbox.validId/resolve;
  ReceivedFileProvider and the chat actions use the same check. ?download=1, ETag and If-Range unchanged.
- RangedDownloader (client): probe "Range: bytes=0-0"; 206 -> size + strong ETag, preallocate .part,
  2..6 adaptive workers with Range + If-Range, manifest beside the part (.part.pbresume) for resume;
  a 200 to If-Range (or a different ETag/size) = source changed -> restart (max 2); a 200 to the probe =
  no ranges -> single stream from that response. LaptopFileTransfer uses it with a stable hidden part
  name (.pb-<hash of url-without-query, size, name>-<name>.part) so a retry resumes.
- DownloadPublisher copies into Downloads with FileChannel.transferTo (stream fallback).
- ChunkedUploader (client, phone->laptop helper once 3b lands, phone->phone now): start, parallel PUTs of
  the missing ranges (retry asks the receiver for what is still missing), finish; uploadBatch for PBB1.
  Not wired into MainActivity yet (no UI entry point).
- Tests: TransferPlanTest, BufferPoolTest, ResumeManifestTest, RelPathTest, BatchStreamTest,
  UploadSessionsTest, RangedDownloaderTest (+ RangeHttpServer test server), TransferServerTest
  (routes, mid-range interruption + resume, folders, keep-alive, ETag/If-Range unchanged, 48 MiB loopback
  upload + parallel download with equal SHA-256). Full suite: 213 tests, 0 failures. Lint 0 errors.

## Phase 3b (done): Go helper, Edge page, app wiring, benchmarks, docs
- Go helper (upload.go): same upload protocol as the phone (start / PUT ?offset= / GET / DELETE / finish /
  PBB1 batch) under /api/upload/, files land in <shared folder>/PocketBridge (state in
  .pocketbridge-uploads/<id>.data + .pbresume, PBRESUME 1, session id identical to the phone's). Sparse
  Truncate, WriteAt from a sync.Pool of 1 MiB buffers, sync then manifest every 64 MiB / 2 s and on a dropped
  read, 507 free-space check (GetDiskFreeSpaceEx / Statfs), 7-day prune, mtime restored, " (2)" on clash.
  safeRelPath refuses .., absolute/UNC paths, drive letters and device names (CON..LPT9, CONIN$/CONOUT$).
  auth also accepts "Authorization: Bearer <token>" (the app's ChunkedUploader). fileHandler sends a strong
  ETag "pb-<size hex>-<mtime ns hex>" (ServeFile honours If-Range). CORS: GET/HEAD/POST/PUT/DELETE/OPTIONS,
  allows Range/If-Range/Authorization, exposes ETag/Content-Range/Accept-Ranges/Content-Disposition.
  Tests upload_test.go (loopback 24 MiB upload + 4-way ranged download SHA-256, resume after a dropped PUT and
  a restart, escapes, batch, prune, 507); transfer_bench_test.go (PB_BENCH_4G=1 for 4 GB).
- Edge page: "Transfer engine" section (pbUploadChunked 2-4 PUTs x 4-16 MiB, retry via status route,
  PBB1 batches for files <= 2 MiB, legacy POST on 404, pbDownloadRanged with showSaveFilePicker + positional
  createWritable for files >= 32 MiB, else the ?download=1 link). "Choose files" (multiple) + "Send folder"
  (webkitdirectory, keeps webkitRelativePath). Fixed bottom progress toast with % + MB/s + Cancel; download
  links carry data-size. check-web-page.py: route constants (UPLOAD_ROUTE/BATCH_ROUTE) + 3b markers.
  tools/test-transfer-plan.js (planner, PBB1 bytes, retry, legacy fallback).
- App: picked files (Send button and chat Attach) -> chooser: Laptop (saved helper link) / Other phone
  (PeerCameraLink target) / Keep on this phone for Edge (old behaviour; also used directly when neither is
  set). sendToReceiver: probe (start size:-1 -> 400 new, 404/405 old), small files in one PBB1 batch
  (uploadBatchSources), others ChunkedUploader.send; progress dialog with MB/s, Cancel (stop() disconnects),
  Retry/Resume dialog (same keys -> resumes). Old helper -> files go to the phone inbox + message; old phone
  -> legacy POST. ChunkedUploader now takes a Source (File or content Uri via ParcelFileDescriptor; non-seekable
  documents are copied to cache/outgoing first). Runs on phoneUploadQueue in the activity (no foreground
  service yet).
- Tests: TransferServerTest +4 (probe, legacy fallback, cancel then resume, source batch); TransferBenchmarkTest
  (gated, -Ppocketbridge.bench=true). Full suite 220 tests (3 skipped = gated benchmark), 0 failures; lint
  0 errors (136 warnings); assembleDebug OK; go vet (linux + windows/amd64), go test, Windows amd64 build OK.
- docs/TRANSFER_ENGINE.md (protocol, endpoints, back-compat, resume format, migration) and
  docs/TRANSFER_BENCHMARKS.md (loopback, 2 CPUs, numbers).

## Phase 4a-1 (done): PocketBridge Desktop, the installable Windows app
- Desktop mode of the helper package (tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0):
  `-X main.appMode=desktop` or `--desktop`. desktop.go (portable core), desktop_windows.go (tray, WebView2,
  Edge, registry, AUMID, COM shortcut stamp, firewall), desktop_other.go (stand-ins), desktopweb/ (page,
  desktop.js, manifest.webmanifest, phone.webmanifest, sw.js, icons). main.go split into openHelper /
  serveHelper / runHelper; dataDir() = exe folder (portable) or %LOCALAPPDATA%\PocketBridgeDesktop (desktop).
- Helper stays on :7070. Control server 127.0.0.1:7071: loopback peers + exact Host (127.0.0.1/localhost/[::1]:7071);
  /_desktop/api/* needs X-PB-Desktop: 1 and JSON on non-GET. APIs: state, pair (/api/session code check, 403/429
  mapped), find (saved phone, then all private /24 addresses, .1/.254 first, /health on 43117, 48 at a time),
  ping, prefs (keepWifi, forget), laptop-power, laptop-airplane on/off/cycle with keep-Wi-Fi (radios script can
  skip WiFi), phone-airplane cycle/on/off (phone /api/airplane + hotspot rejoin), open phone/screen/camera/files/
  desktop, autostart, keep-awake, firewall (one UAC netsh rule, profile any), helper-qr.png, show, quit.
- All other paths reverse-proxy to the paired phone: paired code replaces any `code` (token requests untouched),
  Cookie/Referer/X-PB-Desktop dropped, Origin rewritten, phone ACAO/Set-Cookie stripped, cross-site writes refused
  (Origin / Sec-Fetch-Site), FlushInterval -1. "/" gets the phone manifest, the service worker (scope /) and the
  code in localStorage['pocketbridge_code'] so the page opens unlocked and Edge offers Install app.
- Windows: control window = WebView2 (jchv/go-webview2) in a `--window` child process (exit 3 or an early failure
  -> Edge --app window from then on); phone page / screen / camera open in Edge --app windows (default profile);
  offline-screen and offline-camera now prefill the code from the URL fragment. Tray (fyne.io/systray): open,
  phone page, phone/laptop airplane cycle, screen, camera, lock, Start with Windows (checkbox), quit; click opens.
  AUMID PocketBridge.Desktop (SetCurrentProcessExplicitAppUserModelID + `--stamp-shortcut <lnk>` via IShellLink/
  IPropertyStore). Autostart: HKCU Run "PocketBridge Desktop" = "<exe>" --hidden. Single instance on :7071
  (second start -> /_desktop/api/show). `--quit` exits 0 if it stopped a copy, 5 if none.
- tools/desktop: make-icons.py (from the launcher icon), icon.ico, winres.json (0.7.0.1, per-monitor-v2 manifest,
  common controls v6), installer.nsi (per user, Start menu + optional desktop shortcut, autostart checkbox,
  uninstaller, upgrade in place keeping choices, quits/kills the running copy, silent upgrade relaunches it, arm64
  refuses non-ARM64, x64 refuses 32-bit), build-desktop.sh (x64+arm64 setup + zip, bundles WebView2Loader.dll in
  both), README.txt (shipped), README.md (dev).
- release.yml: windows-desktop job (ubuntu, apt nsis, go-winres v0.3.3, version check vs versionName/helperVersion/
  winres.json, vet linux+windows amd64/arm64, go test, build); publish needs it; SHA256SUMS covers *.apk *.zip *.exe
  and fails if the universal APK or any of the four desktop assets is missing.
- tools/win-control/dist/pc-remote.exe removed, dist/ ignored. app/build.gradle.kts: helper inputs include desktopweb/**.
- TwinDesk (GPL-3.0) used for ideas only; PocketBridge is Apache-2.0, so no TwinDesk code was copied
  (THIRD_PARTY_NOTICES.md says so). New notices + THIRD_PARTY_LICENSES: go-webview2 (MIT), go-winloader (ISC),
  WebView2Loader.dll (Microsoft BSD-style), systray (Apache-2.0), NSIS stub (zlib).
- Tests: desktop_test.go (20 tests: Host check, header/JSON rule, pages + CSP + SW scope + manifests, unpaired proxy,
  pairing + saved prefs, find, code injection, page rewrite, cross-site refusal, streaming, phone down, phone/laptop
  airplane, power, open windows, settings, args, address validation, candidates). go vet linux + windows amd64/arm64,
  go test, Windows test binary compiles. Nothing was run on Windows: tray, WebView2, shortcut stamping, registry,
  firewall and the installer are untested on a real PC.
- Built locally (not committed): PocketBridge-Desktop-0.7.0.1-win-{x64,arm64}-setup.exe / .zip.

## Phase 4a-2 (done): TransferService, Send folder, installable phone page
- TransferService (foreground service, foregroundServiceType dataSync; FOREGROUND_SERVICE_DATA_SYNC; started with
  ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC); androidx.core:core 1.13.1 added for ServiceCompat).
  Runs every app send (ChunkedUploader: Send files, Send folder, chat Attach to the laptop / other phone, and the
  inbox copy for Keep-for-Edge folders and old helpers) and every laptop download (LaptopFileTransfer/RangedDownloader)
  that MainActivity used to run on its own executors. Intents: SEND / DOWNLOAD (job JSON), CANCEL / RESUME (job id or
  all); null intent (sticky restart) = resume. Parsing is TransferService.parse (strict: invalid jobs ignored).
- TransferJob (items: uri, relPath, name, size, lastModified, done; plan(): PBB1 batches <= 500 files / 32 MiB of
  files <= 2 MiB, others alone, done items skipped, unique paths; stableId so a resend adopts finished items).
  TransferQueue = files/transfers/queue.json (temp+fsync+rename after every change; RUNNING on load -> PAUSED;
  done dropped; failed/cancelled kept 7 days / max 20 for Retry / Resume).
- Progress: ongoing notification (percent, MB, MB/s, Cancel action, opens the app) + TransferStatus listeners;
  MainActivity observes in onResume/onPause: send dialog (bar, MB/s, Cancel, Hide), laptop list download marks,
  result toasts, Retry/Resume dialog (RESUME by job id). POST_NOTIFICATIONS requested on 13+ when a transfer starts.
- Stopping: Cancel stops uploader/downloader at once (ChunkedUploader.stop and new RangedDownloader.stop keep closing
  connections for 2 s, so a request that was still connecting cannot hang for its 40 s read timeout).
  Android 15 onTimeout(startId, fgsType) (and onTimeout(startId)) pauses every active job, posts "Transfer paused",
  stopForeground + stopSelf at once. A refused start (ForegroundServiceStartNotAllowedException) pauses the same way.
  Paused jobs resume on the sticky restart or when the app opens (TransferService.resumePending in onResume).
  Picked documents/trees get takePersistableUriPermission (released when the job is done and unused).
- Send folder: button next to Send ("Send files" | "Send folder"), ACTION_OPEN_DOCUMENT_TREE, FolderWalk over
  DocumentsContract (UriSources.treeLister; natural order, RelPath rules, depth 32, 100 000 files, skipped count),
  paths "<folder>/<sub>/<name>", same Laptop / Other phone / Keep-for-Edge chooser; Keep-for-Edge copies into
  received/<path>. MainActivity's UriSource/sourceFor moved to UriSources.
- Installable phone page: MediaHttpServer serves /manifest.webmanifest, /sw.js (no-cache) and /icon-192.png,
  /icon-512.png, /icon-maskable-512.png (1 day) without the code; index.html links the manifest (data-pb-manifest)
  and registers /sw.js only when !window.PB_DESKTOP && isSecureContext. sw.js caches nothing (activate clears any
  cache) and answers only GET navigations to / and /index.html (offline page on failure); /api/* never.
  Desktop sw.js now also skips /api/ navigations. docs/EDGE_INSTALL.md: plain http://192.168.x.x is not a secure
  origin, so no Install app there; Desktop's 127.0.0.1:7071 proxy is the supported route (127.0.0.1 on the phone also works).
- Known gap fixed: Desktop's injectPhonePage(page, code, phoneOrigin) now injects window.PB_DESKTOP=1 and
  window.PB_PHONE_ORIGIN (JSON-escaped phone base) and removes the page's own manifest link; the page's offline
  workspace link uses PHONE_ORIGIN (validated http(s)://host[:port], else location.origin).
- Tests: TransferServiceTest (Robolectric sdk 34: intents, dataSync manifest type, foreground + Cancel action,
  Cancel while stuck on the network, cancelling a queued job, onTimeout pause + resumePending + restart, sticky
  null-intent resume, nothing-to-do stop, progress text), TransferQueueTest, TransferJobTest, FolderWalkTest,
  ServerFunctionalTest.installFilesAreServedWithoutTheCodeAndThePageLinksThem, tools/test-sw-routes.js (both
  workers + PHONE_ORIGIN), check-web-page.py install markers, Go TestInjectPhonePageReplacesOwnManifest + updated
  rewrite test. Results: 246 unit tests (3 skipped = gated benchmark), 0 failures; lint 0 errors (142 warnings);
  assembleDebug OK (aapt2 shows FOREGROUND_SERVICE_DATA_SYNC and TransferService foregroundServiceType=0x1);
  go vet linux + windows amd64/arm64, go test OK; check-web-page.py OK; node --check on every tools/*.js|mjs,
  www/*.js, desktopweb/*.js; node tools/test-*.js pass (test-edge-presentation.mjs still needs msedge.exe).
- Not run on a device: notification permission flow, a real 6-hour onTimeout, process death + sticky restart,
  SAF trees from real providers (Drive/SD card), Edge install over 127.0.0.1:7071.
- Small known edges: a Keep-for-Edge folder copy cut off by a process kill can leave one partial file and the resumed
  copy lands as " (2)"; a file named ".." and a folder named "../.." in one folder both become "unnamed".

## Phase 4b (done): line-by-line review + fixes
- docs/REVIEW_0.7.0.1.md: one row per feature (status PASS / FIXED / NEEDS-DEVICE / BLOCKER, evidence, exact device check).
- Fixes: Windows CI (desktop stop() race: platform Quit before close(quit); test reads count under lock); Modern
  Standby sleep (power_standby.go: CallNtPowerInformation SystemPowerCapabilities, AoAc byte 20 -> display off, never
  SetSuspendState; unknown -> old path); chat = ListView in a non-scrolling tab (no nested ScrollView), title hidden on
  Chat, compact controls, Clear confirms; IntentCompat.getParcelableExtra; display size via createWindowContext +
  getMaximumWindowMetrics on API 31+ (getRealMetrics below); channel-only Notification.Builder; big Edge downloads open
  the save dialog in Downloads (startIn); android-tests.yml also runs on pocketbridge-* pushes; gofmt helper.
- New tests: AirplaneControllerTest (6), ScreenCaptureDisplaySizeTest (3), MainActivityTabsTest chat-history test,
  Go TestModernStandbyNeverUsesSetSuspendState.
- Results: 256 unit tests (3 skipped = gated benchmark), 0 failures; lint 0 errors; assembleDebug + assembleRelease OK;
  go vet linux+windows amd64/arm64, go test (linux arm64 native, linux amd64 under qemu), Windows test binaries compile;
  build-desktop.sh x64+arm64 setup/zip OK; check-web-page.py, node --check, tools/test-*.js OK. GitHub CI on the branch
  head: Android tests + Windows helper green.
- RELEASE BLOCKER (M2): drive-0700.apk is signed by CN=PocketBridge (cert SHA-256 eed93b26...7f69b8); GitHub releases
  (release.yml secret key) are CN=PocketBridge Release (f62259f6...08a4d0). A release.yml APK cannot update the Drive
  0.7.0.0 in place. Decide in 4c: sign with the 0.7.0.0 key, ask 0.7.0.0 users to uninstall, or a v3.1 rotation lineage.
- Not device-tested: everything. README + RELEASE_NOTES_v0.7.0.1.md say so.

## Build environment notes (sandbox, not committed)
- The sandbox is aarch64: Temurin JDK 17 aarch64 in /tmp/jdk, Go 1.26 arm64 in /tmp/go (the helper is
  built during preBuild), Android SDK in /tmp/sdk (platforms 35/36, build-tools 35/36, via sdkmanager),
  qemu-user 11 (Debian .deb, extracted) runs the x86 build-tools aapt2 with an x86 glibc + libgcc root
  (/tmp/x86root) through the /tmp/aapt2 wrapper (`-Pandroid.aapt2FromMavenOverride=/tmp/aapt2`).
- The sandbox proxy needs credentials that Java tools do not send on CONNECT, so a tiny local forwarder
  (/tmp/fwdproxy.py on 127.0.0.1:3128) adds them; Java uses it through system properties and a JKS
  truststore built from the sandbox CA bundle. GRADLE_USER_HOME=/tmp/gradle-home holds those properties
  and an init script with Google's Maven Central mirror; it also sets Robolectric LEGACY graphics/sqlite,
  Conscrypt OFF, and the mirror as Robolectric's repo (android-all is downloaded once, not offline).
- Long Gradle runs: start them detached (`setsid nohup /tmp/test-x86.sh ... &`) and poll /tmp/test.rc; a full
  test + lint + assemble chain is in /tmp/full.sh (logs /tmp/full-*.log, rc /tmp/full-*.rc).
- 4a-1 run rebuilt only what it needed: Go 1.27.4 arm64 in /tmp/go, /tmp/env.sh (PATH, GOPATH=/tmp/gopath,
  GOFLAGS=-mod=mod, GOTOOLCHAIN=local), NSIS 3.11 from Debian trixie debs (nsis_3.11-1_arm64 + nsis-common)
  extracted to /tmp/nsisroot with the /tmp/makensis wrapper (sets NSISDIR), go-winres v0.3.3 in /tmp/gopath/bin.
  Go reaches the network through HTTPS_PROXY directly; the fwdproxy/JDK/SDK were not rebuilt (no Android work).
- 4b run rebuilt /tmp again from /workspace/work/pb-07/env (Go 1.27.4 arm64 and Temurin 17 aarch64 re-downloaded; certs split
  into /tmp/truststore.jks; same qemu/x86root/NSIS debs; /tmp/gradle-home/init.d/mirror.gradle). Never `pkill -f full.sh`
  or `pgrep -f gradle | kill` from a shell whose own command line contains that text: it kills the shell.
- 4a-2 run rebuilt the Android env from scratch (scripts kept in /workspace/work/pb-07/env/: fwdproxy.py, sdk.sh,
  proxyopts.txt, mirror.gradle, gradle-home.properties, env.sh, build.sh, test-x86.sh, full.sh, aapt2): Temurin 17
  aarch64 -> /tmp/jdk; fwdproxy on 127.0.0.1:3128; /tmp/truststore.jks from /etc/ssl/certs/combined-ca.crt; SDK via
  the persistent cmdline-tools in /workspace/work/tools/android with --proxy=http --proxy_host=127.0.0.1
  --proxy_port=3128 (JAVA_OPTS alone is not enough) -> platforms 35/36, build-tools 35.0.0/36.0.0; qemu-user
  11.1.3+ds-3 arm64 .deb -> /tmp/qemu; x86 root from trixie libc6 2.41-12+deb13u5, libgcc-s1 + libstdc++6 14.2.0-19
  (amd64) -> /tmp/x86root (+ lib64/ld-linux-x86-64.so.2 and lib -> usr/lib links); /tmp/aapt2 runs build-tools
  36.0.0 aapt2 under qemu.
- /tmp/env.sh, /tmp/build.sh <tasks> (log /tmp/build.log, rc /tmp/build.rc), /tmp/test-x86.sh [--tests X]
  (log /tmp/test.log, rc /tmp/test.rc). gradlew is not executable on this file system: run `bash ./gradlew`.

## Next
- 4c: release (resolve the signing-key blocker first; tag v0.7.0.1 only then) + Google Drive upload.
- Still open before/with 4c: device checks listed in docs/REVIEW_0.7.0.1.md, incl. the first run of PocketBridge Desktop
  on a real Windows 10/11 x64 and ARM64 PC (tray, AUMID grouping, autostart, installer upgrade).
- Carry-overs: device tests over a real hotspot (parallel vs single stream on Wi-Fi); "Download from laptop" in
  the app already uses RangedDownloader (3a).

## Known test notes
- tools/test-edge-presentation.mjs launches msedge.exe and only runs on Windows (fails in the sandbox
  with ENOENT, before and after these changes).

