# PocketBridge 0.8.0.0 — files parity and the phone's identity on the PC

Phase 2 and Phase 3 of [docs/TWINDESK_PLAN.md](docs/TWINDESK_PLAN.md): the
laptop browser can now work in a folder you pick on the phone, read and
answer the phone's texts, see its calls, watch through its camera, control
what it is playing, and reach its notifications properly — reply, dismiss
and mute included. Everything new is behind its own switch on the phone's
Overview tab ("off means off" at the server, as before), and the
privacy-sensitive switches start off.

## What's new

- **Shared folder (Files parity).** Pick any folder on the phone
  (Library tab → "Choose shared folder"); the laptop Desk tab then browses
  it with open, download (byte ranges, so downloads resume), rename,
  delete, new-folder and upload — including dropping files straight onto
  the page. Uploads accept a resume offset, so an interrupted transfer can
  continue instead of restarting. Paths are confined to the picked tree.
- **Unified transfer list.** Both directions (to the phone, to the laptop)
  are recorded and shown on the Desk tab with size and status.
- **Quick Settings tiles.** "PocketBridge share" opens the app from the
  shade; "Ring phone" rings this phone for find-my-phone moments (tap
  again to stop), the same ring the Desk tab can trigger.
- **Notifications you can act on.** Mirrored notifications carry Dismiss,
  Reply (typed from the laptop into the original notification) and
  "Mute this app" per-app rules. One-time codes are spotted, copied to the
  shared clipboard and pushed to the paired laptop automatically.
- **Texts (SMS).** Read conversations and send replies/new texts from the
  Desk tab. Needs the Messages switch on plus SMS permission.
- **Calls & phone status.** Recent call log with battery and free-space
  status on the Desk tab. Needs the Calls switch on plus call-log
  permission.
- **Phone camera as a webcam.** "Show phone camera" streams the phone's
  rear camera (720p MJPEG) into the Desk tab; the camera turns off with
  the view and with the feature switch. Needs the Camera switch on plus
  the camera permission.
- **Media control.** See what is playing on the phone and
  play/pause/next/previous/stop it from the Desk tab.
- **Phone actions.** Ring the phone, toggle its torch, set its media
  volume, and post a notification on the phone from the laptop — plus the
  PC → phone direction of the helper (`/notify` queue, drained on the
  phone's next clipboard sync).
- **Clipboard pictures.** Copy a picture on the phone or on the laptop and
  it lands on the shared clipboard the same way text does: the Windows
  helper has a `/clipboard-image` hub, the laptop browser pastes/sends
  pictures from its clipboard tray, and the phone copies the shared
  picture onto its own clipboard for pasting anywhere (long-press Paste).

## Notes

- Answering/declining calls from the browser and mic/sound routing are
  not in this release: modern Android restricts call answering to the
  default dialer/phone app, and audio routing needs a half-duplex channel
  the hotspot link does not carry yet. Both remain Phase 4 items in the
  plan, along with TLS links and the other transports.
- The link is still plain HTTP protected by the six-digit code and token,
  as in every earlier release; it is meant for your own hotspot.
- On-device checks still needed once on a physical phone + Windows
  laptop: SAF folder pick/browse/upload, SMS/call permissions, camera
  stream, notification reply/dismiss, QS tiles, picture paste.
