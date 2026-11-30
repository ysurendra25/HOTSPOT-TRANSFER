// Run manually with a local Edge/Chromium binary. The laptop source is a changing
// canvas. This exercises the production peers, opener bridge, and decoded frames
// without asking for a person's real screen. Android tests cover the HTTP server.
import assert from 'node:assert/strict';
import http from 'node:http';
import {readFile, mkdtemp, rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {checkPlayer} from './test-edge-player.mjs';

const sleep = ms => new Promise(done => setTimeout(done, ms));
const root = new URL('../', import.meta.url);
const source = name => readFile(new URL(name, root), 'utf8');
const app = 'app/src/main/assets/www/';
const hotspotPage = await source(app + 'index.html');
const presentPage = await source('tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0/web/present.html');
const browserJS = await source(app + 'laptop-cast.js');
const cameraJS = await source(app + 'camera-launch.js');
const viewerPage = await source(app + 'watch-laptop.html');
const clips = new Map();
for (const name of ['landscape','portrait','long-film']) clips.set(name, await readFile(new URL('tools/fixtures/' + name + '.webm', root)));

async function serve(handler) {
  const server = http.createServer(async (req, res) => {
    try { await handler(req, res); } catch (error) { res.writeHead(500); res.end(error.message); }
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return server;
}
let viewer = '', offer = '', answer = '', active = false, wantsPreview=false, jpeg='', frameNumber=0;
let permitOffer = false;
function exchange(data) {
  switch (data.action) {
    case 'start': active = true; return {publisher:'sender'};
    case 'preview': wantsPreview=true;return {session:active?'session':'',frameNumber,jpeg:active?jpeg:''};
    case 'frame': assert.equal(data.publisher,'sender');jpeg=data.jpeg;frameNumber++;return {};
    case 'poll': assert.equal(data.publisher,'sender');return {viewer,needsFrame:wantsPreview,offer:viewer !== data.previous ? offer : ''};
    case 'answer': answer = data.sdp; return {};
    case 'stop': active = false; viewer = offer = answer = ''; return {};
    case 'view': return {session:active ? 'session' : '', viewer, answer};
    case 'offer': if (!permitOffer) throw new Error('Direct transport unavailable'); offer = data.sdp; viewer = 'viewer'; return {session:'session', viewer};
    case 'leave': viewer = offer = answer = ''; return {};
    default: throw new Error('unexpected action');
  }
}
function html(res, body) { res.setHeader('Content-Type','text/html; charset=utf-8'); res.end(body); }
const signalJS = await source('tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0/web/capture-signal.js');
const cameraPage = await source('tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0/web/camera.html');
let receiveCamera;
// The phone's CameraCall (phase 2c): the laptop asks, the phone accepts on the next
// status poll, media starts only once both accepted, offer -> answer + live, stop ends it.
let cameraCall = {state:'idle', id:'', requester:'', phoneAccepted:false, remoteAccepted:false, expiresInMs:0};
const cameraLog = [];
async function cameraSignal(action, data) {
  cameraLog.push(action);
  if (action === 'status') {
    if (cameraCall.state === 'requested') cameraCall = {...cameraCall, state:'accepted', phoneAccepted:true, expiresInMs:0};
  } else if (action === 'request') {
    cameraCall = {state:'requested', id:'call-' + cameraLog.length, requester:'remote', phoneAccepted:false, remoteAccepted:true, expiresInMs:30000};
  } else if (action === 'offer') {
    assert.equal(data.id, cameraCall.id); assert.equal(cameraCall.state, 'accepted');
    assert.ok(cameraCall.phoneAccepted && cameraCall.remoteAccepted, 'offer before both sides accepted');
    const answer = await receiveCamera(data.sdp);
    cameraCall = {...cameraCall, state:'live'};
    return {...cameraCall, type:'answer', sdp:answer.sdp};
  } else if (action === 'stop') {
    cameraCall = {...cameraCall, state:'stopped', reason:'Camera call ended.'};
  } else if (action !== 'respond') throw new Error('unexpected camera action ' + action);
  return cameraCall;
}
const helper = await serve(async (req, res) => {
  if(req.url === '/phone-signal') {
    let body = ''; for await (const chunk of req) body += chunk;
    const message = JSON.parse(body);
    assert.equal(message.phone, hotspotOrigin); assert.equal(message.code,'123456');
    res.setHeader('Content-Type','application/json');
    if (message.feature === 'camera') res.end(JSON.stringify(await cameraSignal(message.action, message.data || {})));
    else res.end(JSON.stringify(exchange(message.data)));
  } else if(req.url === '/capture-signal.js') {
    res.setHeader('Content-Type','text/javascript'); res.end(signalJS);
  } else html(res, req.url.startsWith('/offline-camera') ? cameraPage : presentPage);
});
const helperOrigin = 'http://127.0.0.1:' + helper.address().port;
// A loopback-only HTTP proxy represents the phone's hotspot IP. This exercises
// a genuinely insecure browser origin without binding a test server to Wi-Fi.
const hotspotOrigin = 'http://192.168.49.1:43117';
let listedFiles = [], suppliedBytes = null, jobSent = false, fileOwner = '';
const phone = await serve(async (req, res) => {
  const url = new URL(req.url, 'http://127.0.0.1');
  if (url.hostname !== '127.0.0.1' && url.origin !== hotspotOrigin) {
    res.writeHead(404); res.end(); return;
  }
  const path = url.pathname;
  if (path === '/laptop-cast.js' || path === '/camera-launch.js') {
    res.setHeader('Content-Type','text/javascript');
    res.end((path === '/laptop-cast.js' ? browserJS : cameraJS).replace('__PB_HELPER_PORT__', String(helper.address().port)));
  } else if ((path.startsWith('/api/') || path === '/watch-laptop.html') && url.searchParams.get('code') !== '123456') {
    res.writeHead(403); res.end();
  } else if (path === '/api/edge-files') {
    let body = '';
    for await (const chunk of req) body += chunk;
    const message = JSON.parse(body);
    let reply = {};
    if (message.action === 'publish') { listedFiles = message.files; fileOwner = message.owner; }
    else if (message.owner !== fileOwner) { res.writeHead(403); res.end('{}'); return; }
    else if (message.action === 'stop') listedFiles = [];
    else if (message.action === 'next') {
      const movie = listedFiles.find(f => f.name === 'long-film.webm');
      if (movie && !jobSent) { jobSent = true; reply = {job:'read', file:movie.id, offset:1500, size:901}; }
      else await sleep(150);
    }
    res.setHeader('Content-Type','application/json');res.end(JSON.stringify(reply));
  } else if (path === '/api/edge-chunk/read') {
    assert.equal(req.headers['x-edge-owner'], fileOwner);
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    suppliedBytes = Buffer.concat(chunks);
    res.end('{}');
  } else if (path === '/api/laptop-cast') {
    let body = '';
    for await (const chunk of req) body += chunk;
    res.setHeader('Content-Type','application/json');
    res.end(JSON.stringify(exchange(JSON.parse(body))));
  } else if (path === '/watch-laptop.html') {
    html(res, viewerPage);
  } else if (path === '/api/files') {
    res.setHeader('Content-Type','application/json');
    const files = [...clips].map(([id, bytes]) => ({id, name:id + '.webm', kind:'video', size:bytes.length, url:'/api/media/' + id}));
    files.push({id:'unsupported', name:'Unsupported codec', kind:'video', url:'/api/media/unsupported'});
    res.end(JSON.stringify({files}));
  } else if (path === '/api/messages') {
    res.setHeader('Content-Type','application/json');
    res.end(JSON.stringify({messages:[{time:1, from:'phone', attachment:{id:'landscape', name:'Clip.webm', mime:'video/webm'}}]}));
  } else if (path === '/api/media/unsupported') {
    res.setHeader('Content-Type','video/mp4'); res.end('Unsupported container fixture');
  } else if (path === '/api/video/compatible/unsupported' || path === '/api/inbox/landscape' ||
             (path.startsWith('/api/media/') && clips.has(path.slice('/api/media/'.length)))) {
    const bytes = clips.get(path.split('/').pop()) || clips.get('landscape');
    const range = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range || '');
    const start = range ? Number(range[1]) : 0;
    const end = range && range[2] ? Math.min(Number(range[2]),bytes.length-1) : bytes.length-1;
    res.setHeader('Accept-Ranges','bytes'); res.setHeader('Content-Type','video/webm');
    if (range) { res.statusCode=206; res.setHeader('Content-Range',`bytes ${start}-${end}/${bytes.length}`); }
    res.setHeader('Content-Length',end-start+1); res.end(bytes.subarray(start,end+1));
  } else if (path.startsWith('/api/')) {
    res.setHeader('Content-Type','application/json'); res.end('{}');
  } else {
    html(res, hotspotPage);
  }
});
const origin = 'http://127.0.0.1:' + phone.address().port;
const profile = await mkdtemp(join(tmpdir(), 'pocketbridge-presentation-'));
const executable = process.env.PB_EDGE_BIN || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const edge = spawn(executable, ['--headless=new','--no-first-run','--disable-extensions',
  '--proxy-server=' + origin, '--proxy-bypass-list=localhost;127.0.0.1',
  '--disable-background-timer-throttling','--disable-renderer-backgrounding','--disable-backgrounding-occluded-windows',
  '--remote-debugging-port=0','--user-data-dir=' + profile,'about:blank'],
  {windowsHide:true, stdio:'ignore'});
const errors = [];
async function waitFor(fn, ms=16000) {
  const stop = Date.now() + ms;
  let last;
  while (Date.now() < stop) {
    try { const result = await fn(); if (result) return result; } catch (error) { last = error; }
    await sleep(120);
  }
  throw new Error('Timed out waiting for browser state. ' + (last?.message || '') + errors.join('\n'));
}
const sockets = [];
async function client(target, enableRuntime = true) {
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  sockets.push(ws);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
  const pending = new Map();
  let counter = 0;
  ws.onmessage = event => {
    const msg = JSON.parse(event.data);
    if (msg.method === 'Runtime.exceptionThrown') errors.push(JSON.stringify(msg.params.exceptionDetails));
    if (msg.id) { const cb = pending.get(msg.id); if (cb) { pending.delete(msg.id); cb(msg); } }
  };
  function command(method, params = {}) {
    const id = ++counter;
    return new Promise((resolve, reject) => {
      pending.set(id, msg => msg.error ? reject(new Error(msg.error.message)) : resolve(msg.result));
      ws.send(JSON.stringify({id, method, params}));
    });
  }
  async function evaluate(expression) {
    const reply = await command('Runtime.evaluate', {expression, userGesture:true, awaitPromise:true, returnByValue:true});
    if (reply.exceptionDetails) throw new Error(reply.exceptionDetails.exception?.description || reply.exceptionDetails.text);
    return reply.result.value;
  }
  if (enableRuntime) await command('Runtime.enable');
  return {command, evaluate};
}
let browser;
try {
  const port = await waitFor(async () => (await readFile(join(profile,'DevToolsActivePort'),'utf8')).split(/\r?\n/)[0]);
  const debug = 'http://127.0.0.1:' + port;
  const list = async () => (await fetch(debug + '/json/list')).json();
  const create = async url => client(await (await fetch(debug + '/json/new?' + encodeURIComponent(url), {method:'PUT'})).json());
  const page = await create(hotspotOrigin);
  await waitFor(() => page.evaluate('document.readyState === "complete" && !!document.querySelector("#unlockBtn")'));
  assert.equal(await page.evaluate('window.isSecureContext'), false);
  await page.evaluate(`document.querySelector('#codeInput').value = '123456'; document.querySelector('#unlockBtn').click()`);
  await waitFor(() => page.evaluate("document.querySelector('#app').style.display === 'block'"));
  await page.evaluate("document.querySelector('#tabbar [data-tab=connect]').click()");
  const {root: dom} = await page.command('DOM.getDocument');
  const {nodeId} = await page.command('DOM.querySelector',{nodeId:dom.nodeId,selector:'#edgeFolderPicker'});
  await page.command('DOM.setFileInputFiles',{nodeId, files:[fileURLToPath(new URL('tools/fixtures/', root))]});
  await waitFor(() => suppliedBytes);
  assert.equal(listedFiles.find(f => f.name === 'long-film.webm').path,'fixtures/long-film.webm');
  assert.deepEqual(suppliedBytes, clips.get('long-film').subarray(1500,2401));
  await page.evaluate("document.querySelector('#stopEdgeFiles').click()");
  await waitFor(() => !listedFiles.length);
  console.log('Edge shared the selected folder, served the requested original bytes and withdrew it on stop.');
  await checkPlayer(page, waitFor);
  await page.evaluate(`document.querySelector('#tabbar [data-tab="screen"]').click()`);
  assert.equal(await page.evaluate("document.querySelector('#shareLaptopScreen').checkVisibility()"), true);
  await page.evaluate("document.querySelector('#shareLaptopScreen').click()");
  assert.equal(await page.evaluate("document.querySelector('#helperSetup').open"), true);
  await page.evaluate("document.querySelector('#offlineWorkspace').click()");
  const popup = await client(await waitFor(async () => (await list()).find(x => x.url.startsWith(helperOrigin))));
  await waitFor(() => popup.evaluate("!!document.querySelector('#code')"));
  await popup.evaluate("document.querySelector('#code').value = '123456'");
  await waitFor(() => popup.evaluate('document.querySelector("#start")?.disabled === false'));
  await popup.evaluate(`navigator.mediaDevices.getDisplayMedia = async () => { throw new DOMException('Cancelled', 'NotAllowedError'); };
    document.querySelector('#start').click();`);
  await waitFor(() => popup.evaluate("!document.querySelector('#start').disabled && document.querySelector('#status').textContent.includes('No screen was shared')"));
  assert.equal(active, false);
  // Only this isolated browser tab supplies a synthetic test source to the sender.
  await popup.evaluate(`navigator.mediaDevices.getDisplayMedia = async () => {
    const canvas = document.createElement('canvas'); canvas.width = 320; canvas.height = 180;
    const ctx = canvas.getContext('2d'); let frame = 0;
    const draw = () => { ctx.fillStyle = frame++ % 2 ? 'rgb(255,0,0)' : 'rgb(0,0,255)'; ctx.fillRect(0,0,320,180); };
    draw(); window.testTimer = setInterval(draw, 120); return canvas.captureStream(12); };
    document.querySelector('#start').click();`);
  const view = await create(origin + '/watch-laptop.html?code=123456');
  await waitFor(()=>view.evaluate("!document.querySelector('#preview').hidden && document.querySelector('#preview').naturalWidth === 320"));
  permitOffer = true;
  await waitFor(() => view.evaluate('document.querySelector("video")?.videoWidth === 320'), 36000);
  assert.ok(await view.evaluate("document.querySelector('#preview') !== null"));
  const decoded = await view.evaluate(`(async () => {
    const v=document.querySelector('video'), c=document.createElement('canvas'), ctx=c.getContext('2d');
    const colours=new Set();
    for(let i=0;i<16;i++){ctx.drawImage(v,0,0,1,1);const pix=ctx.getImageData(0,0,1,1).data;
      colours.add(pix[0]>pix[2]?'red':'blue'); await new Promise(r=>setTimeout(r,90));}
    return [...colours].sort();})()`);
  assert.deepEqual(decoded, ['blue','red']);
  await popup.evaluate('document.querySelector("#stop").click()');
  await waitFor(() => view.evaluate('document.querySelector("video").srcObject === null'));
  assert.equal(active, false);
  await page.evaluate("document.querySelector('#tabbar [data-tab=camera]').click(); document.querySelector('#launchCamera').click(); document.querySelector('#offlineWorkspace').click()");
  const camera = await client(await waitFor(async () => (await list()).find(t=>t.url.startsWith(helperOrigin+'/offline-camera'))));
  receiveCamera = sdp => view.evaluate(`(async()=>{
    const pc = window.cameraPeer = new RTCPeerConnection({iceServers:[]});
    pc.ontrack = e=>{document.querySelector('video').srcObject=new MediaStream([e.track]);};
    await pc.setRemoteDescription({type:'offer',sdp:${JSON.stringify(sdp)}});
    const canvas=document.createElement('canvas');canvas.width=96;canvas.height=64;
    const paint=()=>canvas.getContext('2d').fillRect(0,0,96,64);paint();window.cameraPaint=setInterval(paint,100);
    const feed=canvas.captureStream(10);pc.addTrack(feed.getVideoTracks()[0],feed);
    await pc.setLocalDescription(await pc.createAnswer());
    while(pc.iceGatheringState!=='complete')await new Promise(r=>setTimeout(r,60));
    return {sdp:pc.localDescription.sdp};
  })()`);
  await camera.evaluate(`document.querySelector('#code').value='123456';document.querySelector('#source').value='screen';
    navigator.mediaDevices.getDisplayMedia=async()=>{const c=document.createElement('canvas');c.width=160;c.height=90;
      setInterval(()=>c.getContext('2d').fillRect(0,0,160,90),100);return c.captureStream(10)};
    document.querySelector('#connect').click()`);
  // Both sides accepted. A screen source needs a user activation for the picker: when the
  // connect click's activation has expired the page asks for one more click.
  const needsClick = await waitFor(async () => cameraLog.includes('offer') ? 'live' :
    (await camera.evaluate("document.querySelector('#connect').textContent==='Choose what to share' && !document.querySelector('#connect').disabled")) ? 'click' : '');
  if (needsClick === 'click') await camera.evaluate("document.querySelector('#connect').click()");
  await waitFor(()=>camera.evaluate("document.querySelector('#remote').videoWidth===96"),25000);
  await waitFor(()=>view.evaluate("document.querySelector('video').videoWidth===160"),25000);
  await camera.evaluate("document.querySelector('#stop').click()");
  await waitFor(() => cameraCall.state === 'stopped');
  console.log('Edge: offline Camera workspace sent the selected display and decoded the returning phone-camera fixture.');
  assert.deepEqual(errors, []);
  console.log('Edge: approved synthetic presenter, decoded changing 320×180 frames on receiver and cleared on stop.');
  browser = await client(await (await fetch(debug + '/json/version')).json(), false);
} finally {
  if (browser) browser.command('Browser.close').catch(() => {});
  await sleep(400);
  sockets.forEach(ws => ws.close());
  edge.kill();
  phone.closeAllConnections(); phone.close(); helper.closeAllConnections(); helper.close();
  await rm(profile, {force:true,recursive:true,maxRetries:8,retryDelay:250}).catch(() => {});
}
