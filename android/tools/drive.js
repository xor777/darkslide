#!/usr/bin/env node
/*
 * drive.js: drives a page of the mockup in headless Chrome through the DevTools protocol.
 * No libraries. Starts its own Chrome and its own static file server (127.0.0.1, free port),
 * stops both when done. Real touch or mouse input, screenshots, console and network report.
 *
 *   node drive.js plan.json
 *
 * plan.json
 * {
 *   "root": "/abs/dir",         folder served at http://127.0.0.1:<port>/ (default: ../../prototype from this file)
 *   "size": "412x915",          viewport in CSS px
 *   "dpr": 2.625,               device pixel ratio (default 2)
 *   "mobile": true,             phone emulation with touch input (default true); false = desktop with a mouse
 *   "reducedMotion": false,     emulate prefers-reduced-motion: reduce
 *   "outDir": "/abs/dir",       where screenshots go (default: ./shots next to the plan)
 *   "logs": false,              true: also print console.log / info lines of the page
 *   "flags": [],                extra Chrome flags
 *   "jobs": [ {
 *       "name": "boot",
 *       "path": "index.html",   relative to root; may carry ?query and #hash
 *       "fresh": true,          clear localStorage of the origin before loading (default true)
 *       "wait": 800,            ms to wait after the load event (default 800)
 *       "steps": [ ... ]        see below; run in order
 *   } ]
 * }
 *
 * Steps (one key each; points are [x, y] in CSS px of the viewport, or a CSS selector string,
 * which means the centre of the first matching element; "sel@dx,dy" offsets from that centre):
 *   { "eval": "expression" }            value is printed (promises awaited, JSON)
 *   { "evalFile": "/abs/file.js" }      the same, expression read from a file
 *   { "tap": P }                        quick press and release
 *   { "dblTap": P, "gap": 120 }         two taps, gap ms between them
 *   { "hold": P, "ms": 600 }            press, wait, release
 *   { "down": P } { "move": P } { "up": true }     a press kept between steps (shots and evals may come in between)
 *   { "drag": { "from": P, "to": P, "ms": 400, "steps": 16, "holdBefore": 0, "holdAfter": 0 } }
 *   { "drag": { "from": P, "by": [dx, dy], ... } }
 *   { "pinch": { "at": P, "from": 80, "to": 220, "ms": 400, "steps": 12 } }   two fingers, distance from -> to px (touch only)
 *   { "second": P, "ms": 200 }          a second finger pressed while the first is down (after "down"); both lift at the next "up"
 *   { "wheel": { "at": P, "dy": -120, "dx": 0, "shift": false, "ctrl": false } }
 *   { "key": "Escape" }                 a key press; "Shift+ArrowLeft", "Control+z", "Meta+s" work
 *   { "type": "text" }                  types text into the focused element
 *   { "wait": 300 }
 *   { "shot": "name" }                  PNG of the viewport -> outDir/name.png
 *   { "shot": "name", "clip": [x, y, w, h] }
 *   { "size": "360x640", "dpr": 3 }     change the viewport without reloading
 *   { "media": { "reducedMotion": true } }
 * Notes: in mouse mode "dblTap" sends two clicks but Chrome raises no DOM dblclick event for them: detect double
 * taps from pointer events. Touch input arrives as pointer events with pointerType 'touch'. A hidden page cannot be emulated.
 * After every job: page errors, warnings, uncaught exceptions, failed requests and the list of
 * outside hosts the page asked for.
 */
const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const http = require('http');

const planPath = process.argv[2];
if (!planPath) { console.error('usage: node drive.js plan.json'); process.exit(2); }
const plan = JSON.parse(fs.readFileSync(planPath, 'utf8'));
const ROOT = path.resolve(plan.root || path.join(__dirname, '..', '..', 'prototype'));
const outDir = path.resolve(plan.outDir || path.join(path.dirname(path.resolve(planPath)), 'shots'));
const sleep = ms => new Promise(r => setTimeout(r, ms));
const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.json': 'application/json', '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.svg': 'image/svg+xml',
  '.woff2': 'font/woff2', '.txt': 'text/plain; charset=utf-8', '.md': 'text/plain; charset=utf-8' };

function startServer() {
  return new Promise((res, rej) => {
    const srv = http.createServer((req, rsp) => {
      let p;
      try { p = decodeURIComponent(req.url.split('?')[0].split('#')[0]); } catch (e) { p = '/'; }
      if (p === '/favicon.ico') { rsp.writeHead(204); rsp.end(); return; }
      if (p.endsWith('/')) p += 'index.html';
      const file = path.normalize(path.join(ROOT, p));
      if (!file.startsWith(ROOT + path.sep) && file !== ROOT) { rsp.writeHead(403); rsp.end('forbidden'); return; }
      fs.readFile(file, (err, data) => {
        if (err) { rsp.writeHead(404, { 'Content-Type': 'text/plain' }); rsp.end('not found'); return; }
        rsp.writeHead(200, { 'Content-Type': TYPES[path.extname(file).toLowerCase()] || 'application/octet-stream', 'Cache-Control': 'no-store' });
        rsp.end(data);
      });
    });
    srv.on('error', rej);
    srv.listen(0, '127.0.0.1', () => res(srv));
  });
}

(async () => {
  fs.mkdirSync(outDir, { recursive: true });
  const profile = fs.mkdtempSync(path.join(require('os').tmpdir(), 'drive-profile-'));
  const srv = await startServer();
  const origin = 'http://127.0.0.1:' + srv.address().port;
  let [W, H] = String(plan.size || '412x915').split('x').map(Number);
  let dpr = Number(plan.dpr || 2);
  const mobile = plan.mobile !== false;
  const chrome = spawn(process.env.CHROME_BIN || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', [
    '--headless=new', '--user-data-dir=' + profile, '--no-first-run', '--no-default-browser-check', '--disable-extensions',
    '--remote-debugging-port=0', '--hide-scrollbars', '--window-size=' + Math.max(W, 500) + ',' + (H + 120),
    '--autoplay-policy=no-user-gesture-required'
  ].concat(plan.flags || []).concat(['about:blank']), { stdio: ['ignore', 'ignore', 'pipe'] });
  let wsUrl = null, errText = '';
  chrome.stderr.on('data', d => { errText += d; const m = /DevTools listening on (ws:\/\/\S+)/.exec(errText); if (m) wsUrl = m[1]; });
  let failed = null;
  try {
    for (let i = 0; i < 200 && !wsUrl; i++) await sleep(100);
    if (!wsUrl) throw new Error('no DevTools address\n' + errText.slice(0, 1000));
    const ws = new WebSocket(wsUrl);
    await new Promise((res, rej) => { ws.onopen = res; ws.onerror = e => rej(new Error('websocket: ' + (e.message || e.type))); });
    let nextId = 1; const pending = new Map(); let events = [];
    ws.onmessage = ev => {
      const msg = JSON.parse(ev.data);
      if (msg.id && pending.has(msg.id)) { const p = pending.get(msg.id); pending.delete(msg.id); if (msg.error) p.rej(new Error(msg.error.message)); else p.res(msg.result); }
      else if (msg.method) events.push(msg);
    };
    const send = (method, params, sessionId) => new Promise((res, rej) => {
      const id = nextId++; pending.set(id, { res, rej });
      ws.send(JSON.stringify(Object.assign({ id, method, params: params || {} }, sessionId ? { sessionId } : {})));
    });
    const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
    const s = (m, p) => send(m, p, sessionId);
    await s('Page.enable'); await s('Runtime.enable'); await s('Log.enable'); await s('Network.enable');
    const setMetrics = async () => {
      await s('Emulation.setDeviceMetricsOverride', { width: W, height: H, deviceScaleFactor: dpr, mobile: mobile,
        screenWidth: W, screenHeight: H });
      await s('Emulation.setTouchEmulationEnabled', mobile ? { enabled: true, maxTouchPoints: 5 } : { enabled: false });
    };
    await setMetrics();
    const setMedia = async (reduced) => s('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: reduced ? 'reduce' : 'no-preference' }] });
    await setMedia(!!plan.reducedMotion);
    await s('Page.setLifecycleEventsEnabled', { enabled: true });

    const ev = async (expression) => {
      const r = await s('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true, userGesture: true });
      if (r.exceptionDetails) return { error: JSON.stringify(r.exceptionDetails.exception && (r.exceptionDetails.exception.description || r.exceptionDetails.exception.value) || r.exceptionDetails.text).slice(0, 3000) };
      return { value: r.result.value };
    };
    const point = async (P) => {
      if (Array.isArray(P)) return P;
      let sel = String(P), dx = 0, dy = 0;
      const m = /^(.*)@(-?[\d.]+),(-?[\d.]+)$/.exec(sel);
      if (m) { sel = m[1]; dx = Number(m[2]); dy = Number(m[3]); }
      const r = await ev('(function(){var e=document.querySelector(' + JSON.stringify(sel) + ');if(!e)return null;var r=e.getBoundingClientRect();return [r.left+r.width/2,r.top+r.height/2,r.width,r.height];})()');
      if (r.error || !r.value) throw new Error('no element for selector ' + sel);
      if (r.value[2] === 0 || r.value[3] === 0) throw new Error('element has no size: ' + sel);
      return [r.value[0] + dx, r.value[1] + dy];
    };
    let held = null;      // the point kept down between steps
    const touch = (type, pts) => s('Input.dispatchTouchEvent', { type, touchPoints: pts.map((p, i) => ({ x: Math.round(p[0] * 100) / 100, y: Math.round(p[1] * 100) / 100, id: p[2] === undefined ? i : p[2], radiusX: 6, radiusY: 6, force: 1 })) });
    const mouse = (type, p, extra) => s('Input.dispatchMouseEvent', Object.assign({ type, x: p[0], y: p[1], button: type === 'mouseMoved' && !held ? 'none' : 'left', buttons: type === 'mouseReleased' ? 0 : (held || type === 'mousePressed' ? 1 : 0), clickCount: 1, pointerType: 'mouse' }, extra || {}));
    const down = async (p) => { held = p; if (mobile) await touch('touchStart', [p]); else { await mouse('mouseMoved', p, { button: 'none', buttons: 0 }); await mouse('mousePressed', p); } };
    const move = async (p) => { if (mobile) await touch('touchMove', [p]); else await mouse('mouseMoved', p); held = p; };
    const up = async () => { const p = held || [0, 0]; if (mobile) await touch('touchEnd', []); else await mouse('mouseReleased', p); held = null; };
    const MODS = { Alt: 1, Control: 2, Meta: 4, Shift: 8 };
    const KEYS = { Escape: [27, 'Escape'], Enter: [13, 'Enter'], Backspace: [8, 'Backspace'], Delete: [46, 'Delete'], Tab: [9, 'Tab'], ' ': [32, 'Space'], Space: [32, 'Space'],
      ArrowLeft: [37, 'ArrowLeft'], ArrowRight: [39, 'ArrowRight'], ArrowUp: [38, 'ArrowUp'], ArrowDown: [40, 'ArrowDown'], PageUp: [33, 'PageUp'], PageDown: [34, 'PageDown'] };
    const key = async (combo, phase) => {
      const parts = String(combo).split('+'); let k = parts.pop(); if (k === '' ) k = '+';
      let modifiers = 0; for (const m of parts) modifiers |= MODS[m] || 0;
      let code, vk, keyName = k, text;
      if (KEYS[k]) { vk = KEYS[k][0]; code = KEYS[k][1]; keyName = k === 'Space' ? ' ' : k; if (k === 'Enter') text = '\r'; if (k === 'Space' || k === ' ') text = ' '; }
      else if (k.length === 1) { const up1 = k.toUpperCase(); vk = up1.charCodeAt(0); code = /[a-z]/i.test(k) ? 'Key' + up1 : (/[0-9]/.test(k) ? 'Digit' + k : ({ '[': 'BracketLeft', ']': 'BracketRight', ',': 'Comma', '.': 'Period', '-': 'Minus' })[k] || ''); if (!(modifiers & 6)) text = (modifiers & 8) ? up1 : k; keyName = (modifiers & 8) ? up1 : k; }
      const base = { modifiers, key: keyName, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk };
      if (phase !== 'up') await s('Input.dispatchKeyEvent', Object.assign({ type: text ? 'keyDown' : 'rawKeyDown', text }, base));
      if (phase !== 'down') await s('Input.dispatchKeyEvent', Object.assign({ type: 'keyUp' }, base));
    };

    for (const job of plan.jobs) {
      events = [];
      await s('Page.navigate', { url: 'about:blank' }); await sleep(80);
      if (job.fresh !== false) { try { await s('Storage.clearDataForOrigin', { origin, storageTypes: 'local_storage,session_storage,indexeddb,cache_storage' }); } catch (e) { /* ignore */ } }
      events = [];
      const url = origin + '/' + String(job.path || 'index.html').replace(/^\//, '');
      await s('Page.navigate', { url });
      for (let i = 0; i < 600; i++) { if (events.some(e => e.method === 'Page.loadEventFired')) break; await sleep(25); }
      await sleep(job.wait === undefined ? 800 : job.wait);
      let out = '=== [' + (job.name || job.path || 'job') + '] ' + W + 'x' + H + ' @' + dpr + (mobile ? ' touch' : ' mouse') + '  ' + url.replace(origin, '');
      const say = t => { out += '\n' + t; };
      for (const st of (job.steps || [])) {
        try {
          if (st.eval !== undefined || st.evalFile) {
            const r = await ev(st.evalFile ? fs.readFileSync(st.evalFile, 'utf8') : st.eval);
            say('  eval> ' + (r.error ? 'ERROR ' + r.error : (typeof r.value === 'string' ? r.value : JSON.stringify(r.value))));
          } else if (st.tap !== undefined) { const p = await point(st.tap); await down(p); await sleep(st.ms || 40); await up(); await sleep(st.after === undefined ? 60 : st.after); }
          else if (st.dblTap !== undefined) { const p = await point(st.dblTap); await down(p); await sleep(40); await up(); await sleep(st.gap || 120); await down(p); await sleep(40); await up(); await sleep(60); }
          else if (st.hold !== undefined) { const p = await point(st.hold); await down(p); await sleep(st.ms || 600); await up(); await sleep(60); }
          else if (st.down !== undefined) { await down(await point(st.down)); }
          else if (st.move !== undefined) { await move(await point(st.move)); }
          else if (st.up !== undefined) { await up(); }
          else if (st.second !== undefined) { const p2 = await point(st.second); const p1 = held; if (!p1) throw new Error('"second" needs a finger down'); await touch('touchMove', [[p1[0], p1[1], 0], [p2[0], p2[1], 1]]); await sleep(st.ms || 200); await touch('touchMove', [[p1[0], p1[1], 0]]); await sleep(40); }
          else if (st.drag) {
            const d = st.drag; const a = await point(d.from); const b = d.to !== undefined ? await point(d.to) : [a[0] + d.by[0], a[1] + d.by[1]];
            const n = d.steps || 16, ms = d.ms === undefined ? 400 : d.ms;
            await down(a); if (d.holdBefore) await sleep(d.holdBefore);
            for (let i = 1; i <= n; i++) { await move([a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n]); await sleep(ms / n); }
            if (d.holdAfter) await sleep(d.holdAfter);
            if (!d.keep) await up();
            await sleep(60);
          } else if (st.pinch) {
            const q = st.pinch; const c = await point(q.at); const n = q.steps || 12, ms = q.ms === undefined ? 400 : q.ms;
            const pts = dist => [[c[0] - dist / 2, c[1], 0], [c[0] + dist / 2, c[1], 1]];
            await touch('touchStart', pts(q.from));
            for (let i = 1; i <= n; i++) { await touch('touchMove', pts(q.from + (q.to - q.from) * i / n)); await sleep(ms / n); }
            await touch('touchEnd', []); await sleep(60);
          } else if (st.wheel) {
            const w = st.wheel; const p = await point(w.at);
            await s('Input.dispatchMouseEvent', { type: 'mouseWheel', x: p[0], y: p[1], deltaX: w.dx || 0, deltaY: w.dy || 0, modifiers: (w.shift ? 8 : 0) | (w.ctrl ? 2 : 0), pointerType: 'mouse' });
            await sleep(60);
          } else if (st.key !== undefined) { await key(st.key, st.phase); await sleep(st.after === undefined ? 60 : st.after); }
          else if (st.type !== undefined) { await s('Input.insertText', { text: String(st.type) }); await sleep(40); }
          else if (st.wait !== undefined) { await sleep(st.wait); }
          else if (st.size) { [W, H] = String(st.size).split('x').map(Number); if (st.dpr) dpr = Number(st.dpr); await setMetrics(); await sleep(250); }
          else if (st.media) { await setMedia(!!st.media.reducedMotion); await sleep(60); }
          else if (st.shot) {
            const params = { format: 'png', captureBeyondViewport: false };
            if (st.clip) params.clip = { x: st.clip[0], y: st.clip[1], width: st.clip[2], height: st.clip[3], scale: 1 };
            const shot = await s('Page.captureScreenshot', params);
            const f = path.join(outDir, st.shot + '.png'); fs.writeFileSync(f, Buffer.from(shot.data, 'base64')); say('  shot> ' + f);
          } else say('  ?? unknown step ' + JSON.stringify(st));
        } catch (e) { say('  STEP FAILED ' + JSON.stringify(st).slice(0, 200) + ' :: ' + e.message); if (held) { try { await up(); } catch (e2) { /* ignore */ } } }
      }
      const errs = events.filter(e => e.method === 'Runtime.exceptionThrown' ||
        (e.method === 'Runtime.consoleAPICalled' && (plan.logs || e.params.type === 'error' || e.params.type === 'warning' || e.params.type === 'assert')) ||
        (e.method === 'Log.entryAdded' && (e.params.entry.level === 'error' || e.params.entry.level === 'warning')));
      say('  page errors/warnings: ' + errs.filter(e => !(e.method === 'Runtime.consoleAPICalled' && (e.params.type === 'log' || e.params.type === 'info' || e.params.type === 'debug'))).length);
      for (const e of errs.slice(0, 40)) {
        if (e.method === 'Runtime.exceptionThrown') { const d = e.params.exceptionDetails; say('  EXCEPTION ' + ((d.exception && d.exception.description) || d.text || '').slice(0, 700) + ' @' + (d.url || '') + ':' + d.lineNumber); }
        else if (e.method === 'Runtime.consoleAPICalled') say('  console.' + e.params.type + ' ' + e.params.args.map(a => a.value !== undefined ? (typeof a.value === 'string' ? a.value : JSON.stringify(a.value)) : (a.description || a.type)).join(' ').slice(0, 700));
        else say('  LOG ' + e.params.entry.level + ' ' + (e.params.entry.text || '').slice(0, 500) + ' ' + (e.params.entry.url || ''));
      }
      const reqs = events.filter(e => e.method === 'Network.requestWillBeSent').map(e => e.params.request.url);
      const hosts = {}; for (const u of reqs) { try { const h = new URL(u).host; if (u.indexOf(origin) !== 0 && !/^(data|blob|about):/.test(u)) hosts[h] = (hosts[h] || 0) + 1; } catch (e) { /* ignore */ } }
      const fails = events.filter(e => e.method === 'Network.loadingFailed' && !e.params.canceled).length;
      const bad = events.filter(e => e.method === 'Network.responseReceived' && e.params.response.status >= 400).map(e => e.params.response.status + ' ' + e.params.response.url);
      say('  outside hosts: ' + (Object.keys(hosts).length ? JSON.stringify(hosts) : 'none') + ' | failed requests: ' + fails + (bad.length ? ' | bad responses: ' + bad.slice(0, 6).join(', ') : ''));
      console.log(out);
    }
    try { await send('Browser.close'); } catch (e) { /* already gone */ }
  } catch (e) { failed = e; }
  await sleep(300);
  if (chrome.exitCode === null) chrome.kill();      // only the Chrome this script started
  srv.close();
  await sleep(200);
  try { fs.rmSync(profile, { recursive: true, force: true }); } catch (e) { /* leave it */ }
  if (failed) { console.error('FAILED: ' + failed.message); process.exit(1); }
  process.exit(0);
})();
