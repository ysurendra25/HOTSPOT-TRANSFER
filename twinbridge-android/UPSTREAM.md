# Android upstream & modifications

- Upstream: https://github.com/ysue1x/TwinBridge
- Taken: `master` at commit `522101102b007cd478548ec634d25cb14c9c7803`
  (upstream release "1.0", 2026-07-18), copied 2026-12-30.
- **License warning:** the upstream repository has **no LICENSE file**, so
  by default all rights are reserved by its author. This copy is included
  at the repository owner's instruction — verify the upstream author's
  permission before redistributing, forking, or publishing builds of the
  Android part.
- What it is: Android phone-to-phone tool — Fastboot/Adb debugging over
  USB-OTG, and Wi-Fi file/text transfer with NSD discovery and history.
  Kotlin + Jetpack Compose, AGP 9.2.1, JDK 21, `applicationId`
  `com.twinbridge.yss`.
- Modification in this repo: **Flick swipe-to-send** (behaviour ported from
  TwinDesk 3.6.x) — in `ui/transfer/TransferScreen.kt`, swiping a
  transfer-history record sideways throws it to the connected peer:
  received files are sent back from `/sdcard/TwinBridge/receive/`, text
  records are re-sent.
