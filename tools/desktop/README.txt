PocketBridge Desktop @VERSION@ for Windows 10/11 (@ARCH@)
=========================================================

The laptop app for PocketBridge. No internet needed: everything runs over the
phone's Wi-Fi hotspot.

INSTALL
- Setup (recommended): run PocketBridge-Desktop-@VERSION@-win-@ARCH@-setup.exe.
  It installs for this Windows user only (no administrator), adds PocketBridge
  Desktop to the Start menu, and can start it with Windows in the tray.
  Running a newer setup later updates it in place; settings are kept.
  Remove it in Settings > Apps > Installed apps > PocketBridge Desktop.
- Portable: extract the ZIP to a normal folder and run PocketBridge-Desktop.exe.
  Keep WebView2Loader.dll next to it.

START
1. On the phone, open PocketBridge and start Local share (it turns on the
   hotspot and shows the Wi-Fi name, password and a 6-digit code).
2. Connect this laptop to that Wi-Fi. Keep it connected even if Windows says
   "No internet".
3. Start PocketBridge Desktop. It finds the phone by itself (or type the phone
   address, e.g. 192.168.43.1). Enter the 6-digit code from the phone and press
   Save code.
4. Press "Open PocketBridge": the phone's page opens in its own window at
   http://127.0.0.1:7071/, already unlocked: files, chat, sending (also whole
   folders), screen and camera. In that window, Edge's ... menu > Apps >
   "Install this site as an app" pins it to Start and the taskbar.
5. If Windows Firewall asks, allow PocketBridge Desktop. If the phone cannot
   open the laptop link later, press "Allow the phone through Windows
   Firewall..." in the app (one administrator prompt).

WHAT THE APP DOES
- Phone airplane cycle (and on/off): the phone switches airplane mode and its
  hotspot comes back; this laptop rejoins it by itself. Needs PocketBridge 0.7
  on the phone and a one-time grant there (the phone explains it).
- Laptop airplane cycle / on / off, with "Keep Wi-Fi on" to stay on the hotspot.
- Screen share and camera to the phone.
- Laptop files on the phone and the laptop link (with QR) for the phone.
- Lock, Sleep, Restart, Shut down this laptop.
- Tray icon (next to the clock) with the same quick actions. Closing the window
  keeps the app running for the phone; use Quit to stop it.
- Start with Windows, keep the laptop awake (while plugged in / always / never).

WINDOWS SMARTSCREEN
The files are not code-signed, so Windows may say "Windows protected your PC".
Click "More info", then "Run anyway". Check the file first in PowerShell:
  Get-FileHash .\PocketBridge-Desktop-@VERSION@-win-@ARCH@-setup.exe
and compare with SHA256SUMS.txt from the same release.

FILES AND PORTS
Settings, the laptop link token, the phone pairing and logs:
  %LOCALAPPDATA%\PocketBridgeDesktop
Ports: 7070 (phone -> laptop helper, token protected), 7071 (this laptop only).

PocketBridge is Apache-2.0 licensed; see LICENSE.txt and THIRD_PARTY_NOTICES.md.
