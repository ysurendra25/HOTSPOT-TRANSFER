// PocketBridge Desktop service worker (served from /_desktop/sw.js with
// Service-Worker-Allowed: /). Everything comes live from this laptop's
// 127.0.0.1:7071 server: nothing is cached, so files and chat are never stale.
// A page load that fails (app not running, phone away) gets a short offline
// page instead of the browser's error.
'use strict';
self.addEventListener('install', (event) => { self.skipWaiting(); });
self.addEventListener('activate', (event) => { event.waitUntil(self.clients.claim()); });
self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.mode !== 'navigate') return;
  event.respondWith(fetch(req).catch(() => new Response(
    '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<title>PocketBridge</title><body style="background:#0b1418;color:#e7f4f2;font:16px Segoe UI,system-ui;padding:32px">' +
    '<h1 style="font-size:20px">PocketBridge Desktop is not running</h1>' +
    '<p>Start PocketBridge Desktop from the Start menu, then reload this window.</p>' +
    '<p><a style="color:#22c3a6" href="">Reload</a></p></body>',
    {status: 503, headers: {'Content-Type': 'text/html; charset=utf-8'}})));
});
