/*
 * Darkslide — js/ruler.js: the instrument (spec 4). A tape under a fixed red hairline sets every number.
 *
 * DOM it owns: #band (#key-minus, canvas#tape, #key-plus; #tiles in the tape's grid cell is js/lenta.js),
 * #keypad, and the GESTURES of #readout (js/panel.js draws it).
 *
 * PUBLIC, under FilmLab.ui.ruler
 *   init()
 *   aim(id)               the tape shows the selected control (the ruler follows 'select', 'frame' and
 *                         'look' itself; the argument is not needed)
 *   step(dir, gear) -> boolean   dir −1 | +1; gear false or nothing = one coarse step, true = one fine
 *                         step, 'major' = one major graduation. «Бумага» goes to UI.lenta.stepPaper,
 *                         «Плёнка» to UI.lenta.stepFilm. false: nothing moved (the end of the scale)
 *   reset()               the selected control glides to its default in 260 ms (↺, double tap, Backspace)
 *   keypad(open) -> boolean      opens or closes the keypad; false when the control has none
 *   redraw()              measure and draw the tape again (fonts arrived, layout changed)
 *   audio(ctx | null)     the AudioContext of the click on the notch
 *   flat                  { unfold, fold, travel }: the pure arithmetic of the flat spot (tested in Node)
 * Emits 'drag' { on, id } when a tape or readout drag passes its threshold and when it ends.
 *
 * HOW A DRAG WORKS (spec 4.2 with the corrections D3 and E3)
 *   With d the default, u = p(v) − p(d) and F the half width of the flat spot (10 px coarse, 0,6 px fine),
 *   the unfolded coordinate is s = u + F·sgn(u). The finger adds its travel divided by the gear to s;
 *   s is clamped to the ends (so the way back starts at once); u = 0 while |s| ≤ F, else s − F·sgn(s).
 *   The tape is drawn at the unrounded position p(d) + u, so it moves with the finger pixel for pixel
 *   and rests inside the flat spot. The state gets the value on the grid (the gear's step; on «Формат»
 *   and «Градация» in coarse gear the nearest stop or seat), so the picture under the finger is the
 *   picture that stays. On release the tape seats on the committed value in 80 ms.
 *   pointerup ends a gesture first; pointercancel, Escape and a lostpointercapture that comes while
 *   the gesture is still alive cancel it (Chrome sends lostpointercapture after every touch pointerup).
 *
 * No layout is read during a drag: the canvas is measured on 'layout', 'mode' and 'fonts' only.
 * The file loads in Node (nothing touches the DOM before init), for the test of `flat`.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  var LENGTH = 640;                  // every range is 640 px long (spec 4.1)
  var MINUS = '\u2212';

  // ===========================================================================
  // Pure arithmetic of the flat spot («засечка»)
  // ===========================================================================

  function sgn(x) { return x > 0 ? 1 : x < 0 ? -1 : 0; }
  function clamp(x, a, b) { return x < a ? a : x > b ? b : x; }

  var flat = {
    // tape offset from the default -> unfolded coordinate (the default itself is the middle of the spot)
    unfold: function (u, F) { return Math.abs(u) < 1e-6 ? 0 : u + F * sgn(u); },
    // unfolded coordinate -> tape offset: nothing moves for 2F of travel, and nothing jumps at its rims
    fold: function (s, F) { return Math.abs(s) <= F ? 0 : s - F * sgn(s); },
    // the finger travelled t px in this gear; lo and hi are the unfolded ends of the scale
    travel: function (s, t, gear, lo, hi) { return clamp(s + t / gear, lo, hi); }
  };

  // cubic-bezier(x1, y1, x2, y2) as a function of time 0…1 (the reset glide of spec 4.6)
  function bezier(x1, y1, x2, y2) {
    function at(t, a, b) { var m = 1 - t; return 3 * m * m * t * a + 3 * m * t * t * b + t * t * t; }
    return function (x) {
      if (x <= 0) return 0;
      if (x >= 1) return 1;
      var lo = 0, hi = 1, t = x;
      for (var i = 0; i < 24; i++) {
        var cx = at(t, x1, x2);
        if (Math.abs(cx - x) < 1e-4) break;
        if (cx < x) lo = t; else hi = t;
        t = (lo + hi) / 2;
      }
      return at(t, y1, y2);
    };
  }
  var EASE_RESET = bezier(0.2, 0.7, 0.2, 1);

  // ===========================================================================
  // State of the module
  // ===========================================================================

  var D = {};                        // elements
  var C = { line: '#2C2C2C', tick: '#5A5A5A', ink3: '#7A7A7A', ink2: '#A3A3A3', ink: '#EDEDED', safe: '#E8472B' };
  var ctx = null, W = 0, H = 0, ratio = 1, shown = false;
  var cur = { id: null, sc: null, pd: 0, pos: 0, coarse: null, defLabel: '' };   // pos: what stands under the hairline, px on the range
  var G = null;                      // the gesture on the tape or the readout
  var anim = null;                   // a glide of the tape: { kind: 'settle' | 'reset', from, to, t0, dur, id }
  var mag = 0, magTo = 0, magT = 0, fineTimer = 0;   // the magnified drawing of the fine gear, 0…1
  var hairUntil = 0, endUntil = 0, endP = 0;         // the two flashes
  var raf = 0;
  var K = null;                      // the open keypad: { id, sc, text, range, ungrab }
  var lastTap = null, tapTimer = 0;
  var wheelAcc = 0, wheelT = 0, wheelId = null;
  var actx = null, noise = null;

  function now() { return root.performance && root.performance.now ? root.performance.now() : Date.now(); }
  function reduced() {
    try { return !!root.matchMedia && root.matchMedia('(prefers-reduced-motion: reduce)').matches; } catch (e) { return false; }
  }
  function needle() { return UI.state.setting('ruler') === 'needle'; }
  function selected() { return UI.state.frame.sel.control; }
  function later(ms) { root.setTimeout(invalidate, ms); }

  // ===========================================================================
  // «Засечка», the ends, the sound (spec 4.3, correction E19)
  // ===========================================================================

  // Chrome refuses to vibrate before the first finished touch and says so in the console whatever
  // try/catch does, so the call waits until the page has been activated once.
  function buzz(ms) {
    try {
      var n = root.navigator;
      if (n && n.vibrate && n.userActivation && n.userActivation.hasBeenActive) n.vibrate(ms);
    } catch (e) { /* no haptics here */ }
  }

  // 12 ms of noise through a 2 kHz band-pass at −30 dB
  function click() {
    if (!actx || !UI.state.setting('click')) return;
    try {
      if (actx.state === 'suspended' && actx.resume) actx.resume();
      if (!noise || noise.sampleRate !== actx.sampleRate) {
        var n = Math.max(1, Math.round(actx.sampleRate * 0.012));
        noise = actx.createBuffer(1, n, actx.sampleRate);
        var d = noise.getChannelData(0);
        for (var i = 0; i < n; i++) d[i] = (Math.random() * 2 - 1) * (1 - i / n);
      }
      var src = actx.createBufferSource(), f = actx.createBiquadFilter(), g = actx.createGain();
      src.buffer = noise;
      f.type = 'bandpass'; f.frequency.value = 2000; f.Q.value = 1.4;
      g.gain.value = 0.0316;
      src.connect(f); f.connect(g); g.connect(actx.destination);
      src.start();
    } catch (e) { /* silent */ }
  }

  // The context may only be made inside a finished tap. The row «Щелчок на засечке» hands one over;
  // if it does not, or the setting was already on at load, the ruler makes its own in the first
  // pointerup or click (never in pointerdown, which does not count as a tap for a touch).
  function ownAudio() {
    if (actx || !UI.state.setting('click')) return;
    try {
      var A = root.AudioContext || root.webkitAudioContext;
      if (A) actx = new A();
    } catch (e) { actx = null; }
  }

  function notch() {                 // arriving on the default
    hairUntil = now() + 90;
    later(100);
    buzz(10);
    click();
    invalidate();
  }
  function stop(dir) {               // the end of the scale
    if (!cur.sc) return;
    endP = cur.sc.p(dir < 0 ? cur.sc.min : cur.sc.max);
    endUntil = now() + 200;
    later(210);
    buzz(20);
    invalidate();
  }

  // ===========================================================================
  // The canvas
  // ===========================================================================

  // Measures the canvas and lays its backing store on whole device pixels: at a fractional pixel
  // ratio the box of the row is not a whole number of device pixels wide, nor does it start on one,
  // and a resampled hairline is a grey smear. Layout is read here and nowhere else.
  function measure() {
    var cv = D.tape;
    if (!cv) return;
    cv.style.transform = '';
    cv.style.width = '';
    cv.style.height = '';
    var w = cv.clientWidth, h = cv.clientHeight;
    shown = w > 0 && h > 0;
    if (!shown) return;
    var r = clamp(root.devicePixelRatio || 1, 1, 4);
    var box = cv.getBoundingClientRect();
    var bw = Math.round(w * r), bh = Math.round(h * r);
    W = w; H = h; ratio = r;
    if (cv.width !== bw || cv.height !== bh) { cv.width = bw; cv.height = bh; }
    cv.style.width = (bw / r) + 'px';
    cv.style.height = (bh / r) + 'px';
    var dx = (Math.round(box.left * r) - box.left * r) / r, dy = (Math.round(box.top * r) - box.top * r) / r;
    if (Math.abs(dx) > 1e-3 || Math.abs(dy) > 1e-3) cv.style.transform = 'translate(' + dx + 'px,' + dy + 'px)';
    ctx = ctx || cv.getContext('2d');
  }

  function px(v) { return Math.round(v * ratio); }

  // One drawing of the scale. k: 1, or 10 for the magnified tape of the fine gear. fixed: the second
  // drawing («едет стрелка»), where the range spans the window less 12 px on each side.
  function layer(k, alpha, fixed) {
    var g = ctx, sc = cur.sc, r = ratio;
    function X(P) { return fixed ? 12 + P * (W - 24) / LENGTH : W / 2 + k * (P - cur.pos); }
    var one = Math.max(1, Math.round(r)), half = one >> 1, thick = Math.max(1, Math.round(1.5 * r));
    var yb = px(H - 16), bottom = yb + one;
    g.globalAlpha = alpha;

    // the baseline, only as long as the scale: beyond its ends the band is empty
    var b0 = Math.max(0, px(X(0)) - half), b1 = Math.min(D.tape.width, px(X(LENGTH)) - half + one);
    if (b1 > b0) { g.fillStyle = C.line; g.fillRect(b0, yb, b1 - b0, one); }

    var list;
    if (fixed || k === 1) list = cur.coarse;
    else list = sc.ticks('fine', sc.v(cur.pos - W / (2 * k) - 6), sc.v(cur.pos + W / (2 * k) + 6));

    g.font = '400 extra-condensed ' + (12 * r) + 'px "Martian Mono", ui-monospace, monospace';
    g.textAlign = 'center';
    g.textBaseline = 'alphabetic';
    var track = 0.48 * r;            // the code role's .04em; the canvas adds it after the last letter too
    try { g.letterSpacing = track + 'px'; } catch (e) { track = 0; }
    if (g.letterSpacing === undefined) track = 0;
    var yText = px(H - 34);

    for (var i = 0; i < list.length; i++) {
      var t = list[i];
      if (fixed && t.kind === 'minor') continue;
      var x = X(t.p);
      if (x < -48 || x > W + 48) continue;
      var len = t.kind === 'minor' ? 6 : t.kind === 'major' ? 12 : 18;
      g.fillStyle = t.kind === 'minor' ? C.tick : C.ink3;
      g.fillRect(px(x) - half, bottom - px(len), one, px(len));
      if (t.label && (!fixed || t.kind === 'end')) {
        // A numeral is whole or absent: cut at the end of the tape, «−1» would read as «1». On the moving tape
        // it fades over its last 12 px; the end numerals of the fixed scale stand inside the canvas.
        var text = String(t.label).toUpperCase(), xt = x * r, cwid = D.tape.width;
        var wide = (g.measureText(text).width - track) / 2, room = Math.min(xt - wide, cwid - xt - wide);
        if (fixed) xt = clamp(xt, wide, cwid - wide);
        else if (room <= 0) continue;
        g.fillStyle = C.ink3;
        g.globalAlpha = fixed ? alpha : alpha * Math.min(1, room / (12 * r));
        g.fillText(text, xt + track / 2, yText);
        g.globalAlpha = alpha;
      }
    }

    // the default: its notch, the numeral of the second drawing, the triangle under the baseline
    var xd = X(cur.pd), xv = X(cur.pos);
    if (xd > -8 && xd < W + 8) {
      g.fillStyle = C.ink2;
      g.fillRect(Math.round(xd * r - thick / 2), bottom - px(18), thick, px(18));
      if (fixed && xd > 12 + 40 && xd < W - 12 - 40) {
        g.fillStyle = C.ink3;
        g.fillText(cur.defLabel, xd * r + track / 2, yText);
      }
      var cx = Math.round(xd * r - thick / 2) + thick / 2, ya = px(H - 7), yz = px(H - 2), hw = 3 * r;
      g.beginPath();
      g.moveTo(cx, ya); g.lineTo(cx + hw, yz); g.lineTo(cx - hw, yz); g.closePath();
      if (UI.state.get(cur.id) === sc.def) { g.fillStyle = C.ink; g.fill(); }
      else { g.strokeStyle = C.tick; g.lineWidth = one; g.stroke(); }
    }

    // the exposed strip: from the default to the value
    var e0 = clamp(Math.min(xd, xv), 0, W), e1 = clamp(Math.max(xd, xv), 0, W);
    if (e1 - e0 > 0.5) {
      g.fillStyle = C.ink2;
      g.fillRect(px(e0), Math.round(yb + one / 2 - r), px(e1) - px(e0), Math.max(2, Math.round(2 * r)));
    }
    g.globalAlpha = 1;
  }

  function draw(t) {
    var cv = D.tape, g = ctx;
    if (!g || !shown) return;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.clearRect(0, 0, cv.width, cv.height);
    if (!cur.sc) return;
    t = t || now();
    var fixed = needle(), r = ratio, hx;
    if (fixed) { layer(1, 1, true); hx = 12 + cur.pos * (W - 24) / LENGTH; }
    else {
      if (mag < 1) layer(1, 1 - mag, false);
      if (mag > 0) layer(10, mag, false);
      hx = W / 2;
    }
    var one = Math.max(1, Math.round(r)), thick = Math.max(1, Math.round(1.5 * r));

    if (mag > 0) {                   // the tag of the fine gear, at the left end of the tape
      g.globalAlpha = mag;
      g.fillStyle = C.ink2;
      g.textAlign = 'left';
      g.fillText(UI.t('fine.tag'), px(2), px(H >= 80 ? 18 : 15));
      g.globalAlpha = 1;
    }

    // the hairline: the value is what stands under it
    g.fillStyle = t < hairUntil ? C.ink : C.safe;
    g.fillRect(Math.round(hx * r - thick / 2), px(8), thick, px(H - 8) - px(8));

    if (t < endUntil) {              // the end tick answers a hard stop; it lies under the hairline, so it goes on top
      var xe = fixed ? 12 + endP * (W - 24) / LENGTH : W / 2 + (mag > 0.5 ? 10 : 1) * (endP - cur.pos);
      g.fillStyle = C.ink;
      g.fillRect(px(xe) - (one >> 1), px(H - 16) + one - px(18), one, px(18));
    }
  }

  function invalidate() {
    if (!raf && root.requestAnimationFrame) raf = root.requestAnimationFrame(frame);
  }

  // One frame: the finger's last position, the glide, the crossfade, one drawing.
  function frame() {
    raf = 0;
    var t = now(), more = false;
    if (G && G.state === 'drag' && G.dirty) applyDrag(G);
    if (anim) more = stepAnim(t) || more;
    if (mag !== magTo) more = stepMag(t) || more;
    draw(t);
    if (more) invalidate();
  }

  function settle(to) {              // the tape seats on a value: 80 ms, ease-out
    if (reduced() || !shown || Math.abs(to - cur.pos) < 0.02) { anim = null; cur.pos = to; invalidate(); return; }
    anim = { kind: 'settle', from: cur.pos, to: to, t0: now(), dur: 80 };
    invalidate();
  }

  function stepAnim(t) {
    var a = anim, k = clamp((t - a.t0) / a.dur, 0, 1);
    if (a.kind === 'settle') {
      cur.pos = a.from + (a.to - a.from) * (1 - Math.pow(1 - k, 3));
      if (k >= 1) { anim = null; cur.pos = a.to; return false; }
      return true;
    }
    // the reset glide: the picture follows every frame; the state joins it into one step at the end
    if (k >= 1) { endReset(); return false; }
    cur.pos = a.from + (a.to - a.from) * EASE_RESET(k);
    UI.state.set(a.id, cur.sc.round(cur.sc.v(cur.pos), 'fine'), true);
    return true;
  }

  function endReset() {
    var a = anim;
    anim = null;
    if (!a || a.kind !== 'reset') return;
    cur.pos = cur.pd;
    UI.state.reset(a.id);
    notch();
    aria();
  }

  function setMag(to, instant) {
    root.clearTimeout(fineTimer);
    magTo = to;
    magT = now();
    if (instant || reduced()) mag = to;
    invalidate();
  }
  function stepMag(t) {
    var d = (t - magT) / 120;        // the crossfade takes 120 ms
    magT = t;
    mag = magTo > mag ? Math.min(magTo, mag + d) : Math.max(magTo, mag - d);
    return mag !== magTo;
  }
  function fineLater() {             // the magnified tape stays 600 ms after the release
    root.clearTimeout(fineTimer);
    fineTimer = root.setTimeout(function () { setMag(0); }, 600);
  }

  // ===========================================================================
  // Following the state
  // ===========================================================================

  function aim(glide) {
    var st = UI.state, id = selected(), film = st.film();
    var sc = UI.scale(id, film), same = !!sc && cur.sc === sc;
    cur.id = id;
    cur.sc = sc;
    if (!sc) { anim = null; cur.coarse = null; invalidate(); return; }
    if (!same) {
      cur.pd = sc.p(sc.def);
      cur.coarse = sc.ticks('coarse');
      cur.defLabel = String(UI.fmt.cell(id, sc.def, film)).toUpperCase();
      setMag(0, true);
    }
    var to = sc.p(st.get(id));
    if (same && glide) settle(to); else { anim = null; cur.pos = to; invalidate(); }
    aria();
  }

  function aria() {
    var cv = D.tape, sc = cur.sc;
    if (!cv || !sc) return;
    var st = UI.state, r = st.read(cur.id);
    cv.setAttribute('aria-label', st.label(cur.id));
    cv.setAttribute('aria-valuemin', sc.min);
    cv.setAttribute('aria-valuemax', sc.max);
    cv.setAttribute('aria-valuenow', st.get(cur.id));
    cv.setAttribute('aria-valuetext', r.word ? r.num + ' ' + r.word : r.num);
  }

  // Something else changed the frame under the ruler: a gesture, a glide or the keypad has lost its ground.
  function retarget() {
    dropTap();
    if (G && G.state === 'drag') {   // the state has already ended the gesture as a commit
      var g = G;
      g.state = 'dead';
      if (g.fine) fineLater();
      UI.emit('drag', { on: false, id: g.id });
    }
    if (anim && anim.kind === 'reset') anim = null;
    if (K) closeKeypad();
    wheelAcc = 0;
    aim(true);
  }

  // A tap on the readout waits only to see whether a second one follows it. Any other press, or a view
  // that opens, drops it: the keypad must not open over what was pressed next (finding H2).
  function dropTap() {
    root.clearTimeout(tapTimer);
    tapTimer = 0;
    lastTap = null;
  }

  function onValue(e) {
    if (!e || e.id !== cur.id || !cur.sc) return;
    if (G && G.state === 'drag') return;             // the tape is where the finger holds it
    if (anim && anim.kind === 'reset') return;
    settle(cur.sc.p(e.v));
    if (!e.live) aria();
  }

  // ===========================================================================
  // The drag (spec 4.2)
  // ===========================================================================

  function unpress(g) {
    if (g.read) D.readout.classList.remove('is-down');
    try { g.el.releasePointerCapture(g.pid); } catch (e) { /* already released */ }
  }

  function onDown(e) {
    var el = e.currentTarget, read = el === D.readout;
    if (G) { G.multi = true; return; }               // a second pointer is ignored
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (K) return;
    if (UI.pointers && UI.pointers.n > 1) return;
    var L = UI.layout;
    if (L && (e.clientX < 24 || e.clientX > L.W - 24)) return;     // the page's edge guard (spec 6.6)
    var id = selected();
    if (id === 'film') return;
    var t = now();
    root.clearTimeout(tapTimer);
    tapTimer = 0;
    if (anim && anim.kind === 'reset') endReset();
    var dx = lastTap ? e.clientX - lastTap.x : 0, dy = lastTap ? e.clientY - lastTap.y : 0;
    G = {
      el: el, pid: e.pointerId, read: read, state: 'armed', multi: false,
      x0: e.clientX, y0: e.clientY, x: e.clientX, far: 0, shift: !!e.shiftKey,
      second: !!lastTap && t - lastTap.t <= 280 && dx * dx + dy * dy <= 32 * 32
    };
    lastTap = null;
    try { el.setPointerCapture(e.pointerId); } catch (err) { /* a synthetic pointer */ }
    if (read) el.classList.add('is-down');
  }

  function onMove(e) {
    var g = G;
    if (!g || e.pointerId !== g.pid) return;
    if (g.state === 'armed') {
      var dx = Math.abs(e.clientX - g.x0), dy = Math.abs(e.clientY - g.y0);
      g.far = Math.max(g.far, Math.sqrt(dx * dx + dy * dy));
      // 6 px sideways before 10 px vertically, or the gesture is dropped
      if (dx >= 6 && dx / 6 >= dy / 10 && cur.sc) beginDrag(g, e);
      else if (dy >= 10 || dx >= 6) { g.state = 'dead'; unpress(g); return; }
    }
    if (g.state === 'drag') { g.x = e.clientX; g.dirty = true; invalidate(); }
  }

  function beginDrag(g, e) {
    var sc = cur.sc;
    g.state = 'drag';
    g.id = cur.id;
    g.fine = g.read || g.shift || !!e.shiftKey;
    g.gear = g.fine ? 10 : 1;
    g.F = g.fine ? 0.6 : 10;
    g.xa = e.clientX;                // travel counts from here: the tape does not jump by the threshold
    anim = null;
    g.s = flat.unfold(cur.pos - cur.pd, g.F);
    g.lo = flat.unfold(sc.p(sc.min) - cur.pd, g.F);
    g.hi = flat.unfold(sc.p(sc.max) - cur.pd, g.F);
    g.inFlat = Math.abs(g.s) <= g.F;
    g.atEnd = g.s <= g.lo || g.s >= g.hi;
    if (g.fine) setMag(1); else setMag(0, true);
    UI.emit('drag', { on: true, id: g.id });
  }

  function applyDrag(g) {
    var sc = cur.sc;
    g.dirty = false;
    var dx = g.x - g.xa;
    g.xa = g.x;
    // first drawing: the tape follows the finger, pulling left brings larger numbers; second: right is more
    g.s = flat.travel(g.s, needle() ? dx : -dx, g.gear, g.lo, g.hi);
    var u = flat.fold(g.s, g.F);
    cur.pos = cur.pd + u;
    var inFlat = u === 0, atEnd = g.s <= g.lo || g.s >= g.hi;
    var v;
    if (inFlat) v = sc.def;
    else {
      v = sc.v(cur.pos);
      v = sc.named && !g.fine ? sc.snap(v) : sc.round(v, g.fine ? 'fine' : 'coarse');
    }
    UI.state.set(g.id, v, true);
    if (inFlat && !g.inFlat) notch();
    else if (atEnd && !g.atEnd && !inFlat) stop(g.s <= g.lo ? -1 : 1);
    g.inFlat = inFlat;
    g.atEnd = atEnd;
  }

  function onUp(e) {
    var g = G;
    if (!g || e.pointerId !== g.pid) return;
    G = null;                        // first: the lostpointercapture that follows a touch pointerup finds nothing
    unpress(g);
    if (g.state === 'drag') {
      g.x = e.clientX;
      applyDrag(g);
      if (g.fine) fineLater();
      UI.state.commit();             // 'value' (not live) seats the tape through onValue
      UI.emit('drag', { on: false, id: g.id });
      aria();
      return;
    }
    if (g.state !== 'armed' || g.far >= 8 || g.multi) return;
    // a tap. Two of them at most 280 ms and 32 px apart reset; one on the readout opens the keypad
    // after the double-tap window; one on the tape does nothing.
    if (g.second) { R.reset(); return; }
    lastTap = { t: now(), x: e.clientX, y: e.clientY };
    if (g.read) tapTimer = root.setTimeout(function () { tapTimer = 0; R.keypad(true); }, 280);
  }

  // The start value returns and nothing is written. keep: the pointer is still down (Escape), so the
  // gesture stays as a dead one until the finger lifts.
  function cancelGesture(keep) {
    var g = G;
    if (!g) return false;
    var was = g.state;
    if (keep) g.state = 'dead'; else G = null;
    unpress(g);
    if (was === 'drag') {
      if (g.fine) fineLater();
      UI.state.cancel();
      UI.emit('drag', { on: false, id: g.id });
    }
    if (was !== 'dead' && UI.check) UI.check.count('cancelled');
    return was === 'drag';
  }

  function onCancel(e) {
    if (G && e.pointerId === G.pid) cancelGesture(false);
  }

  function bindGesture(el) {
    el.addEventListener('pointerdown', onDown);
    el.addEventListener('pointermove', onMove);
    el.addEventListener('pointerup', onUp);
    el.addEventListener('pointercancel', onCancel);
    el.addEventListener('lostpointercapture', onCancel);
  }

  // ===========================================================================
  // «−» «+», the wheel (spec 4.4, corrections D4 and D22)
  // ===========================================================================

  // Nothing happens at pointerdown: a system back swipe that begins on a key reaches the page as
  // pointerdown and pointercancel. A tap steps at pointerup; a key still down at 400 ms steps then
  // and every 125 ms. The state joins steps less than 800 ms apart into one history step.
  function bindKey(el, dir, icon, label) {
    var timer = 0;
    function halt() { root.clearInterval(timer); timer = 0; }
    el.innerHTML = UI.icon(icon);
    el.setAttribute('aria-label', UI.t(label));
    UI.press(el, {
      holdMs: 400,
      tap: function () { R.step(dir); },
      hold: function () {
        halt();
        if (R.step(dir)) timer = root.setInterval(function () { if (!R.step(dir)) halt(); }, 125);
      },
      release: halt
    });
  }

  // Wheel up is more in both drawings; every full 40 px is one coarse step, the rest is carried.
  function onWheel(e) {
    var id = selected();
    if (K || id === 'film' || id === 'paper') return;          // the tiles scroll by themselves
    e.preventDefault();
    if (G) return;
    var d = e.deltaY || (e.shiftKey ? e.deltaX : 0);            // Shift turns the wheel sideways in Chrome
    if (e.deltaMode === 1) d *= 40; else if (e.deltaMode === 2) d *= 400;
    var t = now();
    if (t - wheelT > 400 || wheelId !== id) wheelAcc = 0;
    wheelT = t;
    wheelId = id;
    wheelAcc -= d;
    for (var n = 0; Math.abs(wheelAcc) >= 40 && n < 8; n++) {
      var dir = wheelAcc > 0 ? 1 : -1;
      wheelAcc -= 40 * dir;
      if (!R.step(dir, !!e.shiftKey)) { wheelAcc = 0; break; }
    }
  }

  // ===========================================================================
  // The keypad (spec 4.7, correction D22)
  // ===========================================================================

  function buildKeypad() {
    var box = D.keypad;
    box.textContent = '';
    function key(cls, role, fn) {
      var b = doc.createElement('button');
      b.type = 'button';
      b.className = 'kp ' + cls + ' ' + role + ' t-bound';
      UI.press(b, { tap: fn });
      box.appendChild(b);
      return b;
    }
    function digit(ch) { key('kp-2', 't-read', function () { type(ch); }).textContent = ch; }
    ['1', '2', '3', '4', '5'].forEach(digit);
    var back = key('kp-2', 't-read', function () { type('back'); });
    back.innerHTML = UI.icon('backspace');
    back.setAttribute('aria-label', UI.t('aria.backspace'));
    ['6', '7', '8', '9', '0'].forEach(digit);
    D.kComma = key('kp-2', 't-read', function () { type(','); });
    D.kComma.textContent = ',';
    D.kSign = key('kp-2', 't-read', function () { type('sign'); });
    D.kSign.textContent = '\u00B1';
    D.kSign.setAttribute('aria-label', UI.t('aria.sign'));
    key('kp-3', 't-word', function () { closeKeypad(); R.reset(); }).textContent = UI.t('kp.reset');
    key('kp-3', 't-word', function () { closeKeypad(); }).textContent = UI.t('kp.cancel');
    key('kp-4 kp-done', 't-word', done).textContent = UI.t('kp.done');
  }

  // While a number is typed the rest of the panel is quiet: ↺ ↶ ↷ are drawn inert (the panel redraws
  // them with every entry, so the mark is set again each time) and are not reachable (onOutside).
  function showEntry() {
    UI.panel.entry(K.text, UI.t('kp.range', K.range));
    [D.reset, D.undo, D.redo].forEach(function (b) { if (b) b.classList.add('is-inert'); });
  }

  function openKeypad() {
    if (K) return true;
    var st = UI.state, id = selected(), film = st.film();
    var c = UI.control(id, film), sc = UI.scale(id, film);
    if (!c || !c.keypad || !sc || G || !UI.panel) return false;
    if (UI.state.ui.hidden && UI.stage) UI.stage.hide(false);    // opened by a key: the interface returns
    if (anim && anim.kind === 'reset') endReset();
    dropTap();
    K = { id: id, sc: sc, text: '', range: UI.fmt.range(id, film), ungrab: null };
    D.kComma.classList.toggle('is-inert', sc.fine >= 1);       // whole-unit controls take no comma
    D.kSign.classList.toggle('is-inert', sc.min >= 0);         // one-sided ranges take no sign
    UI.panel.keypad(true);
    showEntry();
    K.ungrab = UI.keys.grab(onKey);
    return true;
  }

  function closeKeypad() {
    var k = K;
    if (!k) return;
    K = null;
    if (k.ungrab) k.ungrab();
    if (D.reset) D.reset.classList.remove('is-inert');
    UI.panel.keypad(false);          // the panel draws ↶ ↷ and the readout from the state again
  }

  function type(ch) {
    var k = K;
    if (!k) return;
    var s = k.text, neg = s.charAt(0) === MINUS, body = neg ? s.slice(1) : s;
    if (ch === 'back') s = s.slice(0, -1);
    else if (ch === 'sign') { if (k.sc.min >= 0) return; s = neg ? body : MINUS + body; }
    else if (ch === ',') { if (k.sc.fine >= 1 || body.indexOf(',') >= 0) return; s += body === '' ? '0,' : ','; }
    else s += ch;
    if (s.length > 6) return;        // no value of any scale is longer
    k.text = s;
    showEntry();
  }

  // «Готово»: clamps to the range (and says so), rounds to the fine step, writes one step.
  // Text that is not a number («−» alone, nothing) makes it «Отмена».
  function done() {
    var k = K;
    if (!k) return;
    var text = k.text.replace(MINUS, '-').replace(',', '.');
    var v = /\d/.test(text) ? Number(text) : NaN;
    closeKeypad();
    if (!isFinite(v)) return;
    var sc = k.sc, st = UI.state, note = null, was = st.get(k.id);
    if (v > sc.max) note = UI.t('limit', { v: k.range.max });
    else if (v < sc.min) note = UI.t('limit', { v: k.range.min });
    var got = st.set(k.id, sc.round(v, 'fine'), true);
    st.commit();
    if (note) UI.edge.note(note);
    if (got === sc.def && was !== got) notch();
  }

  // Keys while the keypad is open. Escape goes on to the Escape chain; everything else the page would
  // act on (arrows, letters, undo) is taken and dropped, so nothing changes under the typed number.
  function onKey(e) {
    if (!K) return false;
    var k = e.key;
    if (k === 'Escape' || k === 'Tab' || /^F\d+$/.test(k)) return false;
    if (e.ctrlKey || e.metaKey || e.altKey) return e.code === 'KeyZ' || e.code === 'KeyY';
    if (k.length === 1 && k >= '0' && k <= '9') type(k);
    else if (k === ',' || k === '.') type(',');
    else if (k === '-' || k === MINUS) type('sign');
    else if (k === 'Backspace') type('back');
    else if (k === 'Enter') done();
    return true;
  }

  // A tap outside the panel cancels the keypad and does nothing else; inside the panel only the
  // keypad itself and «Было» (which shows and never changes) answer while a number is typed.
  function onOutside(e) {
    var t = e.target;
    if (!t || !t.closest || !t.closest('#readout, #tape')) dropTap();
    if (!K) return;
    if (!t || !t.closest) return;
    if (t.closest('#keypad') || t.closest('#btn-was')) return;
    e.stopPropagation();
    if (!t.closest('#panel')) closeKeypad();
  }

  // ===========================================================================
  // Public
  // ===========================================================================

  var R = UI.ruler = {
    flat: flat,

    init: function () {
      D.tape = doc.getElementById('tape');
      D.readout = doc.getElementById('readout');
      D.band = doc.getElementById('band');
      D.keypad = doc.getElementById('keypad');
      D.reset = doc.getElementById('btn-reset');
      D.undo = doc.getElementById('btn-undo');
      D.redo = doc.getElementById('btn-redo');

      var cs = root.getComputedStyle(doc.documentElement);
      [['line', '--line'], ['tick', '--tick'], ['ink3', '--ink-3'], ['ink2', '--ink-2'], ['ink', '--ink'], ['safe', '--safe']]
        .forEach(function (p) { var v = cs.getPropertyValue(p[1]).trim(); if (v) C[p[0]] = v; });

      bindKey(doc.getElementById('key-minus'), -1, 'minus', 'aria.minus');
      bindKey(doc.getElementById('key-plus'), 1, 'plus', 'aria.plus');

      D.tape.setAttribute('role', 'slider');
      D.tape.setAttribute('data-hit', '');
      bindGesture(D.tape);
      bindGesture(D.readout);
      // a click made by the keyboard or by assistive technology on the readout opens the keypad
      D.readout.addEventListener('click', function (e) { if (e.detail === 0) R.keypad(true); });
      D.band.addEventListener('wheel', onWheel, { passive: false });
      // A press here must leave the focus alone. Cancelling pointerdown takes away the mouse events
      // made up after a touch: without that the «mousedown» of a tap on «Готово» arrives when the keypad
      // is gone, focuses the rail button now under the finger, and the next Enter or Space goes to it.
      [D.band, D.keypad, D.readout].forEach(function (el) {
        el.addEventListener('pointerdown', function (e) { e.preventDefault(); });
      });

      buildKeypad();
      root.addEventListener('pointerdown', onOutside, true);
      UI.onEscape(function () { return !!G && G.state === 'drag' && cancelGesture(true); }, 40);
      UI.onEscape(function () { if (!K) return false; closeKeypad(); return true; }, 30);

      UI.on('layout', R.redraw);
      UI.on('mode', R.redraw);
      UI.on('select', retarget);
      UI.on('frame', retarget);
      UI.on('look', retarget);
      UI.on('value', onValue);
      UI.on('sheet', function (s) { if (s && s.name) dropTap(); });
      UI.on('hidden', dropTap);
      UI.on('pointers', function (p) { if (G && p && p.n > 1) G.multi = true; });
      UI.on('setting', function (s) {
        if (!s) return;
        if (s.key === 'ruler') invalidate();
        if (s.key === 'click' && s.v) ownAudio();      // this runs inside the tap that switched the row on
      });
      function firstTap() {
        ownAudio();
        root.removeEventListener('pointerup', firstTap, true);
        root.removeEventListener('click', firstTap, true);
      }
      root.addEventListener('pointerup', firstTap, true);
      root.addEventListener('click', firstTap, true);

      measure();
      aim(false);
      draw();
    },

    aim: function () { aim(false); },

    step: function (dir, gear) {
      var st = UI.state, id = selected();
      dir = dir < 0 ? -1 : 1;
      if (K || (G && G.state === 'drag')) return false;
      dropTap();
      if (id === 'film') { if (UI.lenta && UI.lenta.stepFilm) UI.lenta.stepFilm(dir); return true; }
      if (id === 'paper') { if (UI.lenta && UI.lenta.stepPaper) UI.lenta.stepPaper(dir); return true; }
      var sc = UI.scale(id, st.film());
      if (!sc) return false;
      if (anim && anim.kind === 'reset') endReset();
      var v = st.get(id);
      var to = gear === 'major' ? sc.page(v, dir) : sc.step(v, dir, gear === true ? 'fine' : 'coarse');
      if (to === v) { stop(dir); return false; }       // a hard stop
      var got = st.set(id, to);
      if (got === sc.def) notch();
      else if (got === sc.min || got === sc.max) stop(dir);
      return true;
    },

    reset: function () {
      var st = UI.state, id = selected();
      if (K) closeKeypad();
      if (id === 'film' || (G && G.state === 'drag') || (anim && anim.kind === 'reset')) return;
      var sc = cur.sc;
      if (id !== cur.id || !sc) { st.reset(id); return; }          // «Бумага»: the usual paper returns
      if (reduced() || !shown || Math.abs(cur.pos - cur.pd) < 0.5) {
        var moved = st.get(id) !== sc.def;
        st.reset(id);
        if (moved) notch();
        return;
      }
      // 260 ms, cubic-bezier(.2,.7,.2,1): the picture follows every frame; one step at the end
      anim = { kind: 'reset', id: id, from: cur.pos, to: cur.pd, t0: now(), dur: 260 };
      invalidate();
    },

    keypad: function (open) {
      if (open) return openKeypad();
      closeKeypad();
      return true;
    },

    redraw: function () { measure(); draw(); },

    audio: function (c) { actx = c || null; noise = null; }
  };
})(typeof window !== 'undefined' ? window : this);
