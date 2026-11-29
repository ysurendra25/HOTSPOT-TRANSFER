// PocketBridge phone page service worker, served by the phone at /sw.js
// (scope /). It exists so a browser can install the page as an app; it
// caches nothing. Only navigations to the page itself (/ and /index.html)
// go through it, so a load that fails (phone away, sharing stopped) shows a
// short offline page instead of the browser's error. Every other request,
// /api/* above all (file lists, media, downloads, chat, uploads, camera and
// screen), goes straight to the phone and is never stored.
//
// Browsers register service workers, and offer "Install app", only on a
// secure origin: http://127.0.0.1 / localhost (the phone's own browser, or
// PocketBridge Desktop's 127.0.0.1:7071 proxy) or https. A plain
// http://192.168.x.x page normally gets neither; see docs/EDGE_INSTALL.md.
'use strict';

/** True only for the page navigations this worker answers. */
function pbSwHandles(url, mode, method) {
  if (method !== 'GET' || mode !== 'navigate') return false;
  if (url.pathname.startsWith('/api/')) return false;
  return url.pathname === '/' || url.pathname === '/index.html';
}

function pbOfflinePage() {
  return new Response(
    '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<title>PocketBridge</title><body style="background:#091318;color:#e7f0f2;font:16px system-ui,Segoe UI,sans-serif;padding:32px">' +
    '<h1 style="font-size:20px">The phone is not reachable</h1>' +
    '<p>Start Wi-Fi or hotspot sharing in PocketBridge on the phone and stay on the same network, then reload.</p>' +
    '<p><a style="color:#24b68d" href="">Reload</a></p></body>',
    {status: 503, headers: {'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store'}});
}

if (typeof self !== 'undefined' && typeof self.addEventListener === 'function') {
  self.addEventListener('install', () => { self.skipWaiting(); });
  self.addEventListener('activate', (event) => {
    // Nothing is ever cached; drop anything an older worker might have left.
    const clear = (typeof caches !== 'undefined')
      ? caches.keys().then((keys) => Promise.all(keys.map((key) => caches.delete(key)))) : Promise.resolve();
    event.waitUntil(clear.then(() => self.clients.claim()));
  });
  self.addEventListener('fetch', (event) => {
    const req = event.request;
    let url;
    try { url = new URL(req.url); } catch (_) { return; }
    if (url.origin !== self.location.origin || !pbSwHandles(url, req.mode, req.method)) return;
    event.respondWith(fetch(req).catch(pbOfflinePage));
  });
}

if (typeof module !== 'undefined' && module.exports) module.exports = { pbSwHandles };
