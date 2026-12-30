# TwinDesk upstream copy — modifications happen here

This folder is a verbatim copy of the latest **TwinDesk** release, taken
2026-12-30 so it can be modified in this repo per the owner's requirements,
given one by one.

- Upstream: https://github.com/InukaAsith/TwinDesk
- Release: **v3.6.5** ("Introducing Flick, Faster and lighter application,
  Performance improvements", 2026-12-29)
- Commit: `e8d920def01af51afb7ab27480f2dd48850ee930`
- License: **GPL-3.0** (see `LICENSE` in this folder and the upstream
  `THIRD_PARTY_NOTICES`). Modifications in this folder stay under GPL-3.0.
- Taken parts: `android/` (Android app), `windows/` (Windows laptop app),
  `windows-helper/` (native Windows helper), `shared/` (code shared between
  the apps), plus the upstream root docs (`README.md`, `CHANGELOG.md`,
  `PRIVACY.md`, `SECURITY.md`, `THIRD_PARTY_NOTICES`, `LICENSE`).
  Not taken: macOS/Linux/iOS apps, `native/`, `relay/`, `web/`, packaging.
- The upstream `.git` directory was removed; this copy is tracked as part
  of the PocketBridge repository from this commit onward. PocketBridge's
  own app (`app/`) and Go helper (`tools/win-control/`) are untouched.

To re-sync with a newer upstream release, re-clone the tag and copy the
same folders over, then note the new commit here.
