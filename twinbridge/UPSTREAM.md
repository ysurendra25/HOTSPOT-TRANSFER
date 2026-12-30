# TwinBridge upstream copy — modifications happen here

This folder is a verbatim copy of the latest **TwinBridge** release, taken
2026-12-30 so it can be modified in this repo per the owner's requirements,
given one by one.

- Upstream: https://github.com/Diablo-xxh/TwinBridge
- Release: **v3.4.0** (Windows x64 portable, 2026-12-14)
- Commit: `ae3081da797da019012bb9a9e98624a5f05bba70`
- License: **MIT** (see `LICENSE` in this folder)
- What it is: one keyboard/mouse for two side-by-side Windows PCs over LAN —
  push the cursor to the shared screen edge to switch control, F12 to snap
  back, optional text/screenshot clipboard sync, public-key fingerprint
  pairing over SMB named pipes. C# / .NET Framework 4.8, sources:
  `bridge.cs`, `Pairing.cs`, `check.cs`, `inputtest.cs`, plus `build.ps1` /
  `setup.ps1` / `check.ps1`.
- The upstream `.git` directory was removed; this copy is tracked as part
  of this repository from this commit onward. PocketBridge (`app/`,
  `tools/win-control/`) and the vendored TwinDesk (`twindesk/`) are
  untouched.

Note: there is also an unrelated Android phone-to-phone app named
TwinBridge (`ysue1x/TwinBridge`, Kotlin/Compose, Fastboot + Wi-Fi file
transfer). It is **not** taken here; say the word if that one is wanted
instead or as well.
