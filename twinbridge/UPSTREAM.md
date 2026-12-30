# Windows upstream & modifications

- Upstream: https://github.com/Diablo-xxh/TwinBridge
- Base release: **v3.4.0** (commit `ae3081da797da019012bb9a9e98624a5f05bba70`, 2026-12-14)
- License: **MIT** (see `LICENSE` in this folder and the repo root)
- What it is: one keyboard/mouse for two side-by-side Windows PCs over LAN,
  edge switching, F12 snap-back, optional text/screenshot clipboard sync,
  public-key fingerprint pairing over SMB named pipes (C#, .NET Framework).

## Modifications in this repo (v3.5.0) — ported from TwinDesk 3.6.x

Feature behaviour (not code) ported from TwinDesk's latest releases;
implemented fresh for this codebase in `bridge.cs`:

- **Flick file transfer** — copy files in Explorer, press Ctrl+Alt+F, and
  the files are sent to the peer PC over a new authenticated pipe
  (`TwinBridgeCommunityV6Files`), landing in `Downloads\TwinBridge\`
  with sequence checks and a total-size check. A dedicated pipe keeps bulk
  bytes off the 16 ms control loop.
- **Wake the peer PC (Wake-on-LAN)** — Ctrl+Alt+W sends a magic packet;
  the peer's MAC address is exchanged automatically on connect (control
  packet kind 9) and stored in `peer-mac.txt`.
- Version bumped to 3.5.0 (assembly version + status line).
