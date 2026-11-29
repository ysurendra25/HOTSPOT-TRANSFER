// PocketBridge Desktop control page (served at http://127.0.0.1:7071/_desktop/).
// Every action goes to /_desktop/api/*; writes carry X-PB-Desktop: 1, which
// a page on another site cannot send without a CORS preflight this server
// never grants.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const API = '/_desktop/api/';
  const say = (el, text, kind) => { el.textContent = text || ''; el.className = 'status' + (kind ? ' ' + kind : ''); };
  async function api(name, body) {
    const init = body === undefined
      ? {cache: 'no-store'}
      : {method: 'POST', cache: 'no-store', headers: {'Content-Type': 'application/json', 'X-PB-Desktop': '1'}, body: JSON.stringify(body)};
    const r = await fetch(API + name, init);
    let j = {};
    try { j = await r.json(); } catch (_) {}
    j._status = r.status;
    return j;
  }
  let state = {};
  async function refresh() {
    try { state = await api('state'); } catch (_) {
      $('phoneChip').textContent = 'PocketBridge Desktop is not running';
      return;
    }
    $('ver').textContent = state.version || '';
    if (state.phone && document.activeElement !== $('addr')) $('addr').value = state.phone;
    if (document.activeElement !== $('keepWifi')) $('keepWifi').checked = !!state.keepWifi;
    if (document.activeElement !== $('autostart')) $('autostart').checked = !!state.autostart;
    if (document.activeElement !== $('keepAwake') && state.keepAwake) $('keepAwake').value = state.keepAwake;
    const chip = $('phoneChip');
    chip.textContent = state.phone
      ? 'Phone: ' + state.phone + (state.paired ? ' · paired' + (state.relay ? ' · ' + state.relay : '') : ' · enter code')
      : (state.discovering ? 'Phone: searching…' : 'Phone: not found');
    chip.className = 'chip' + (state.phone && state.paired ? ' on' : '');
    const links = state.helperLinks || [];
    $('links').textContent = links.length ? links.join('\n') : "No hotspot address yet. Connect this laptop to the phone's Wi-Fi hotspot.";
    if (state.helperError) say($('helperStatus'), 'Laptop helper (port 7070) is not running: ' + state.helperError, 'bad');
    else say($('helperStatus'), '');
    $('openPhone').disabled = !state.paired;
  }
  async function busy(btn, fn) { btn.disabled = true; try { await fn(); } catch (e) { console.error(e); } finally { btn.disabled = false; } }

  $('find').onclick = () => busy($('find'), async () => {
    const typed = $('addr').value.trim();
    say($('connStatus'), typed && typed !== state.phone ? 'Checking ' + typed + '…' : 'Looking for the phone on this Wi-Fi…');
    const j = await api('find', typed && typed !== state.phone ? {address: typed} : {});
    say($('connStatus'), j.message || (j.ok ? 'Found.' : 'Not found.'), j.ok ? 'ok' : 'bad');
    if (j.ok && !j.paired) $('code').focus();
    refresh();
  });
  $('save').onclick = () => busy($('save'), async () => {
    const body = {code: $('code').value.trim()};
    const typed = $('addr').value.trim();
    if (typed && typed !== state.phone) body.address = typed;
    say($('connStatus'), 'Checking the code with the phone…');
    const j = await api('pair', body);
    say($('connStatus'), j.message || (j.ok ? 'Paired.' : 'Not paired.'), j.ok ? 'ok' : 'bad');
    if (j.ok) $('code').value = '';
    refresh();
  });
  $('code').addEventListener('keydown', e => { if (e.key === 'Enter') $('save').click(); });
  $('keepWifi').onchange = () => api('prefs', {keepWifi: $('keepWifi').checked});

  async function open(what, out) {
    const j = await api('open', {what});
    say(out, j.message || '', j.ok ? 'ok' : 'bad');
    return j.ok;
  }
  $('openPhone').onclick = () => busy($('openPhone'), () => open('phone', $('connStatus')));
  $('openScreen').onclick = () => busy($('openScreen'), () => open('screen', $('shareStatus')));
  $('openCamera').onclick = () => busy($('openCamera'), () => open('camera', $('shareStatus')));
  $('openFiles').onclick = () => busy($('openFiles'), () => open('files', $('shareStatus')));
  $('showLink').onclick = () => {
    const box = $('linkBox');
    box.hidden = !box.hidden;
    if (!box.hidden) $('qr').src = API + 'helper-qr.png?' + Date.now();
  };
  $('copyLink').onclick = async () => {
    const l = (state.helperLinks || [])[0];
    if (!l) return;
    try { await navigator.clipboard.writeText(l); say($('shareStatus'), 'Link copied.', 'ok'); } catch (_) { say($('shareStatus'), l); }
  };

  const sleep = ms => new Promise(r => setTimeout(r, ms));
  async function waitForPhone(out, prefix) {
    const started = Date.now();
    const head = prefix ? prefix + '\n' : '';
    await sleep(1500);
    while (Date.now() - started < 90000) {
      say(out, head + 'Reconnecting… ' + Math.round((Date.now() - started) / 1000) + ' s', 'warn');
      try {
        const p = await api('ping');
        if (p.reachable) {
          say(out, head + 'Phone reachable again.' + (p.authorized ? '' : ' Enter the phone code again if it changed.'), 'ok');
          return true;
        }
      } catch (_) {}
      await sleep(800);
    }
    say(out, head + 'The phone is not back yet. Check that its hotspot is on and this laptop rejoined it, then press Find phone.', 'bad');
    return false;
  }
  async function phoneAir(action, btn) {
    const out = $('phoneAirStatus');
    await busy(btn, async () => {
      say(out, action === 'cycle' ? 'Switching phone airplane mode on and off…' : 'Asking the phone…');
      let j;
      try { j = await api('phone-airplane', {action}); } catch (e) { j = {message: 'Could not reach PocketBridge Desktop.'}; }
      const kind = j.setupNeeded ? 'warn' : (j.ok ? 'ok' : 'bad');
      say(out, (j.setupNeeded ? 'One-time setup needed on the phone:\n' : '') + (j.message || ''), kind);
      if (j.ok && j.reconnecting) await waitForPhone(out, j.message);
    });
  }
  $('phoneCycle').onclick = () => phoneAir('cycle', $('phoneCycle'));
  $('phoneOn').onclick = () => {
    if (confirm("Turn the phone's airplane mode on? Its hotspot goes off, so this laptop loses the phone until airplane mode is turned off on the phone.")) phoneAir('on', $('phoneOn'));
  };
  $('phoneOff').onclick = () => phoneAir('off', $('phoneOff'));

  async function laptopAir(action, btn) {
    const out = $('laptopAirStatus');
    const keepWifi = $('keepWifi').checked;
    if (action === 'on' && !keepWifi && !confirm('Turn laptop airplane mode on? Wi-Fi goes off and the phone link drops until you turn it off here.')) return;
    await busy(btn, async () => {
      say(out, action === 'cycle' ? 'Switching laptop radios off and back on…' : 'Working…');
      const j = await api('laptop-airplane', {action, keepWifi});
      say(out, j.message || '', j.ok ? 'ok' : 'bad');
      if (j.ok && !keepWifi && (action === 'cycle' || action === 'off') && state.phone) await waitForPhone(out, j.message);
    });
  }
  $('laptopCycle').onclick = () => laptopAir('cycle', $('laptopCycle'));
  $('laptopOn').onclick = () => laptopAir('on', $('laptopOn'));
  $('laptopOff').onclick = () => laptopAir('off', $('laptopOff'));

  document.querySelectorAll('[data-power]').forEach(btn => btn.onclick = () => {
    const action = btn.dataset.power;
    const ask = {sleep: 'Put the laptop to sleep?', restart: 'Restart the laptop now? Unsaved work may be lost.', shutdown: 'Shut down the laptop now? Unsaved work may be lost.'}[action];
    if (ask && !confirm(ask)) return;
    busy(btn, async () => {
      const j = await api('laptop-power', {action, confirm: true});
      say($('powerStatus'), j.message || j.error || '', j.ok ? 'ok' : 'bad');
    });
  });

  $('autostart').onchange = async () => {
    const j = await api('autostart', {on: $('autostart').checked});
    say($('appStatus'), j.message || '', j.ok ? 'ok' : 'bad');
    $('autostart').checked = !!j.on;
  };
  $('keepAwake').onchange = async () => {
    const j = await api('keep-awake', {mode: $('keepAwake').value});
    say($('appStatus'), j.message || '', j.ok ? 'ok' : 'bad');
  };
  $('firewall').onclick = () => busy($('firewall'), async () => {
    const j = await api('firewall', {});
    say($('appStatus'), j.message || '', j.ok ? 'ok' : 'bad');
  });
  $('quit').onclick = async () => {
    if (!confirm('Stop PocketBridge Desktop? The phone loses laptop files, screen and power controls until you start it again.')) return;
    const j = await api('quit', {});
    say($('appStatus'), j.message || '', 'ok');
  };

  if ('serviceWorker' in navigator) navigator.serviceWorker.register('/_desktop/sw.js', {scope: '/'}).catch(() => {});
  if (new URLSearchParams(location.search).has('pair')) say($('connStatus'), 'Pair the phone first: find it, then enter the 6-digit code shown in PocketBridge on the phone.', 'warn');
  refresh();
  setInterval(refresh, 4000);
})();
