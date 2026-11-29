#!/usr/bin/env node
// Service worker route exclusion (phase 4a-2): the phone page's worker
// (app/src/main/assets/www/sw.js) and PocketBridge Desktop's
// (desktopweb/sw.js) answer page navigations only. /api/* (media, downloads,
// file lists, chat, uploads) must always go straight to the network, and
// neither worker may cache anything.
// Run: node tools/test-sw-routes.js
'use strict';
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const root = path.resolve(__dirname, '..');
const PHONE_SW = path.join(root, 'app/src/main/assets/www/sw.js');
const DESKTOP_SW = path.join(root, 'tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0/desktopweb/sw.js');

/** Runs a worker script in a fake ServiceWorkerGlobalScope and returns its listeners. */
function load(file, origin) {
  const listeners = {};
  const fetched = [];
  const self = {
    location: new URL(origin + '/sw.js'),
    addEventListener(type, fn) { listeners[type] = fn; },
    skipWaiting() {},
    clients: { claim: () => Promise.resolve() },
  };
  const sandbox = {
    self, URL, Response: class { constructor(body, init) { this.body = body; this.status = init && init.status; } },
    fetch: (req) => { fetched.push(req.url); return Promise.resolve({ ok: true, url: req.url }); },
    caches: { keys: () => Promise.resolve([]), delete: () => Promise.resolve(true),
              open: () => { throw new Error('a service worker opened a cache'); } },
    Promise, console,
  };
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(file, 'utf8'), sandbox, { filename: file });
  return { listeners, fetched };
}

/** Dispatches a fetch event; true when the worker answered it (respondWith). */
function answers(worker, url, mode, method) {
  let responded = false;
  worker.listeners.fetch({ request: { url, mode, method: method || 'GET' }, respondWith: () => { responded = true; } });
  return responded;
}

let checks = 0;
function check(name, fn) { fn(); checks++; }

const phoneOrigin = 'http://192.168.43.1:43117';
const phone = load(PHONE_SW, phoneOrigin);
const { pbSwHandles } = require(PHONE_SW);

check('phone worker answers the page navigations', () => {
  assert.strictEqual(answers(phone, phoneOrigin + '/', 'navigate'), true);
  assert.strictEqual(answers(phone, phoneOrigin + '/index.html', 'navigate'), true);
  assert.strictEqual(answers(phone, phoneOrigin + '/?code=123456', 'navigate'), true);
});

check('phone worker never answers /api/ (media, downloads, lists, chat, uploads)', () => {
  for (const p of ['/api/files?kind=all&code=1', '/api/media/42?code=1', '/api/media/42?download=1&code=1',
                   '/api/inbox/Trip%2Fa.jpg?download=1', '/api/zip?ids=1', '/api/chat', '/api/upload/start',
                   '/api/upload/abc?offset=0', '/api/upload/batch', '/api/camera/status', '/api/thumb/3']) {
    for (const mode of ['navigate', 'cors', 'no-cors', 'same-origin']) {
      for (const method of ['GET', 'POST', 'PUT', 'HEAD']) {
        assert.strictEqual(answers(phone, phoneOrigin + p, mode, method), false, mode + ' ' + method + ' ' + p);
        assert.strictEqual(pbSwHandles(new URL(phoneOrigin + p), mode, method), false, p);
      }
    }
  }
});

check('phone worker leaves scripts, icons, the share link and other origins alone', () => {
  for (const p of ['/camera-launch.js', '/icon-192.png', '/manifest.webmanifest', '/sw.js', '/share/TOKEN', '/watch-laptop.html']) {
    assert.strictEqual(answers(phone, phoneOrigin + p, 'navigate'), false, p);
    assert.strictEqual(answers(phone, phoneOrigin + p, 'no-cors'), false, p);
  }
  assert.strictEqual(answers(phone, 'http://127.0.0.1:7070/', 'navigate'), false);
  assert.strictEqual(answers(phone, phoneOrigin + '/', 'navigate', 'POST'), false);
});

check('phone worker caches nothing', () => {
  const src = fs.readFileSync(PHONE_SW, 'utf8');
  for (const bad of ['caches.open', 'cache.put', '.addAll(', 'cache.match']) assert.ok(!src.includes(bad), bad);
  assert.strictEqual(typeof phone.listeners.install, 'function');
  assert.strictEqual(typeof phone.listeners.activate, 'function');
});

check('desktop worker skips /api/ navigations (download links) and caches nothing', () => {
  const origin = 'http://127.0.0.1:7071';
  const desktop = load(DESKTOP_SW, origin);
  assert.strictEqual(answers(desktop, origin + '/', 'navigate'), true);
  assert.strictEqual(answers(desktop, origin + '/_desktop/', 'navigate'), true);
  for (const p of ['/api/media/42?download=1', '/api/inbox/a.zip?download=1', '/api/files']) {
    assert.strictEqual(answers(desktop, origin + p, 'navigate'), false, p);
    assert.strictEqual(answers(desktop, origin + p, 'cors'), false, p);
  }
  const src = fs.readFileSync(DESKTOP_SW, 'utf8');
  for (const bad of ['caches.open', 'cache.put', '.addAll(']) assert.ok(!src.includes(bad), bad);
});

check('the page picks the injected phone origin over location.origin', () => {
  const html = fs.readFileSync(path.join(root, 'app/src/main/assets/www/index.html'), 'utf8');
  const start = html.indexOf('const PHONE_ORIGIN = (function pbPhoneOrigin()');
  const end = html.indexOf('})();', start) + '})();'.length;
  assert.ok(start > 0 && end > start, 'PHONE_ORIGIN block');
  const code = html.slice(start, end) + '\nresult = PHONE_ORIGIN;';
  const run = (injected) => {
    const ctx = { window: injected === undefined ? {} : { PB_PHONE_ORIGIN: injected },
                  location: { origin: 'http://127.0.0.1:7071' }, result: null };
    vm.createContext(ctx);
    vm.runInContext(code, ctx);
    return ctx.result;
  };
  assert.strictEqual(run(undefined), 'http://127.0.0.1:7071');
  assert.strictEqual(run('http://192.168.43.1:43117'), 'http://192.168.43.1:43117');
  assert.strictEqual(run('http://[fe80::1]:43117'), 'http://[fe80::1]:43117');
  assert.strictEqual(run('javascript:alert(1)'), 'http://127.0.0.1:7071');
  assert.strictEqual(run('http://x/"><script>'), 'http://127.0.0.1:7071');
  assert.strictEqual(run(42), 'http://127.0.0.1:7071');
});

console.log('OK: ' + checks + ' service worker / phone origin checks');
