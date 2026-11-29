# Installing the phone's Edge page as an app

The page the phone serves (`http://<phone-ip>:43117/`) is an installable web app (PWA) since 0.7.0.1:

- `MediaHttpServer` serves, without the access code (they carry no data):
  `/manifest.webmanifest`, `/sw.js` and the icons `/icon-192.png`, `/icon-512.png`,
  `/icon-maskable-512.png` (all from `app/src/main/assets/www`). The manifest and the
  worker are sent with `Cache-Control: no-cache`, so an app update reaches an installed page;
  icons may be kept for a day.
- `index.html` links the manifest (`<link rel="manifest" href="/manifest.webmanifest" data-pb-manifest>`)
  and registers `/sw.js` with scope `/`.
- The service worker caches nothing. It answers only navigations to the page itself (`/`,
  `/index.html`), and only to show a short "phone not reachable" page when a load fails.
  Every `/api/...` request (file lists, media, downloads, chat, uploads, camera, screen) and
  every other path goes straight to the phone. `tools/test-sw-routes.js` checks this.

## Secure origins: when "Install app" appears

Browsers register service workers, and offer **Install app**, only on a *secure origin*:
`https://...`, `http://localhost` or `http://127.0.0.1`. A page opened at the phone's plain
LAN address, `http://192.168.x.x:43117/`, is not a secure origin, so on a laptop Edge and
Chrome normally show **no** Install app there (`navigator.serviceWorker` is not even
available). The page detects this (`window.isSecureContext`) and simply skips the worker;
everything else works as before.

Supported ways to get an installed app:

1. **PocketBridge Desktop (Windows, the supported route).** It proxies the phone page at
   `http://127.0.0.1:7071/`, which is a secure origin. Desktop replaces the page's manifest
   link with its own (`/_desktop/phone.webmanifest`), registers its own worker
   (`/_desktop/sw.js`), and injects `window.PB_DESKTOP` and `window.PB_PHONE_ORIGIN` (the phone's
   real `http://<ip>:<port>`). The page then leaves its own worker out, and links it builds for
   other windows (the offline screen and camera workspaces) use `PB_PHONE_ORIGIN` instead of
   `location.origin`, which would be Desktop's `127.0.0.1:7071`.
2. **On the phone itself**, a browser opening `http://127.0.0.1:43117/` is on a secure origin
   and can install the page.
3. Developers can mark the LAN address as secure in `edge://flags/#unsafely-treat-insecure-origin-as-secure`
   (testing only; not something to ask users to do).

There is no https on the phone server: a certificate for a changing private address is not
something a browser would trust without manual steps.
