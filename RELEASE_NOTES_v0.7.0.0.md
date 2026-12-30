# PocketBridge 0.7.0.0 — one desk: phone + laptop as peers

PocketBridge grows from a phone file/screen viewer into a TwinDesk-style
desk for an Android phone and a Windows laptop on the same hotspot or Wi-Fi.
The full audit of every earlier version against TwinDesk, the gap list, and
the phased plan are in [docs/TWINDESK_PLAN.md](docs/TWINDESK_PLAN.md).

## What's new

- **Overview, pairing and link+latency.** The first tab is now Overview. Paste
  the Windows helper's link once and the PC stays paired: Overview shows the
  paired computer and, on **Check paired computer**, its live delay
  ("Windows PC · 12 ms · Phone hotspot"). Forget pairing is one tap.
- **Desk feature switches.** Files, Screen, Clipboard, Notifications and
  Remote each have a switch on Overview. Off means off — the phone server
  refuses that feature (`/api/desk/status`, `/api/desk/features`), so a
  visitor on the hotspot can't use what you've turned off.
- **Remote tab.** This phone is now the laptop's touchpad and keyboard:
  drag to move, tap to click, hold for right-click, two fingers to scroll,
  plus Esc/Tab/Enter/arrows, Ctrl+C/V/A, Alt+Tab and a type box — sent
  straight to the Windows helper, no WebView needed.
- **Desk tab: shared clipboard and notifications.** Copy text on the phone
  and paste it on the laptop (and the other way round). The Windows helper
  keeps its clipboard in step with real Windows apps, the laptop browser's
  new Desk tab shares the same clipboard, and phone notifications can be
  mirrored to the Desk page and the browser (enable PocketBridge in Android
  Settings → Notification access; it is explained on the page). The chat
  stays as the drop between the two devices.
- **"Send to computer" share-sheet entry.** Share any photo, video, document
  or text from any Android app straight into PocketBridge's received folder
  and chat for the laptop.
- **Type `pocketbridge.local`.** While sharing, the phone answers mDNS for
  `pocketbridge.local`, so the laptop can open
  `http://pocketbridge.local:43117` instead of the numeric address (or keep
  using the numeric link — both work).
- **Tabs renamed to the desk set:** Overview · Screen · Files · Remote ·
  Desk · Clone. The browser page gains a Desk tab; Files/Music/Chat keep
  their 0.6.0.5 behaviour.

## Verification

New unit tests cover the desk store (clipboard versioning, notification
cap/order, feature persistence), the Remote input codec and cursor math,
the mDNS packets, and real-HTTP tests for `/api/clipboard`,
`/api/notifications` and the feature switches (including "off is refused");
Go tests cover the helper clipboard hub. `tools/check-web-page.py` covers
the new routes and Desk tab. The release workflows run Android tests/lint/
builds and the Windows helper tests/build; clipboard sync with real
Windows apps, the notification listener and `pocketbridge.local` name
resolution still need a check on a physical phone + hotspot, because CI has
no Android device or Windows desktop clipboard.
