/*
 * Darkslide — js/proba.js: the test strip «Проба».
 *
 * Five values of the selected control side by side on the photo itself: five vertical bands, each its
 * own part of the frame; for «Виньетка», which only shows on a whole frame, five small whole prints.
 *
 * How it is made. #gl keeps no frame, so each value is set, rendered and copied in ONE task
 * (setParams or setStrength, render(), drawImage), then the true values are put back and rendered.
 * canvas#proba has the CSS box and the backing size of #gl, and a band is copied to the same backing
 * coordinates it came from: no pixel is resampled, the copy lies exactly on the picture. The copies are
 * kept on a canvas of our own and faded in from the left inside #proba (120 ms each, 24 ms apart).
 *
 * DOM it owns: canvas#proba; it adds div#proba-caps (the value captions) to #stage. The tag
 * «ПРОБА: ЗЕРНО» goes through UI.stage.tag(text | null) when the stage has it, else into #tag-hold.
 *
 * PUBLIC, under FilmLab.ui.proba:
 *   init()
 *   open() -> boolean     the test strip of the selected control; false when it has none, when a pointer
 *                         is down or when the engine has no picture
 *   close()               every closing path ends here
 *   isOpen                boolean
 *   ms                    how long the last opening held the page (render, copies, restore), ms
 * Bus: 'busy' { on, why: 'proba' } while it is open (thumbnails pause).
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  var FADE = 120, STAGGER = 24, GAP = 6, CAP = 24;
  var FIELD = '#111111';

  var canvas = null, ctx = null, caps = null;
  var keep = null, kctx = null;      // the five copies, in the backing coordinates of #gl
  var parts = [];                    // per value: { v, box: backing px [x, y, w, h], css: [x, y, w, h] }
  var area = null;                   // backing px [x, y, w, h] of what the strip covers
  var prints = false;                // the whole-frame variant
  var ctlId = null;
  var raf = 0, t0 = 0, tidy = 0;

  function reduced() {
    return !!(root.matchMedia && root.matchMedia('(prefers-reduced-motion: reduce)').matches);
  }

  // The free rect of the stage in CSS px, as the stage published it with the padding it gave the engine.
  function freeRect() {
    var L = UI.layout, cs = root.getComputedStyle(doc.getElementById('stage'));
    function read(name, fallback) {
      var v = parseFloat(cs.getPropertyValue(name));
      return isFinite(v) ? v : fallback;
    }
    var left = L.wide ? 24 : 0;
    var top = read('--free-top', L.wide ? 24 : L.top + 8);
    var bottom = read('--free-bottom', L.wide ? 24 : L.panel + L.gap);
    var right = read('--free-right', L.wide ? L.col + 24 : 0);
    return { l: left, t: top, r: L.W - right, b: L.H - bottom };
  }

  function tag(text) {
    var st = UI.stage;
    if (st && typeof st.tag === 'function') { st.tag(text); return; }
    var el = doc.getElementById('tag-hold');
    if (!el) return;
    if (text) el.textContent = text;
    el.classList.toggle('is-proba', !!text);
    el.classList.toggle('is-on', !!text);          // the stage's own class for a shown tag
  }

  // ---------------------------------------------------------------------------
  // Drawing
  // ---------------------------------------------------------------------------

  function paint(t) {
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    for (var i = 0; i < parts.length; i++) {
      var a = Math.max(0, Math.min(1, (t - i * STAGGER) / FADE)), b = parts[i].box;
      if (a <= 0) continue;
      ctx.globalAlpha = a;
      if (prints && i === 0) { ctx.fillStyle = FIELD; ctx.fillRect(area[0], area[1], area[2], area[3]); }
      if (!prints && i > 0) {                      // the 1 px of field before this band
        var p = parts[i - 1].box;
        ctx.fillStyle = FIELD;
        ctx.fillRect(p[0] + p[2], b[1], b[0] - p[0] - p[2], b[3]);
      }
      ctx.drawImage(keep, b[0], b[1], b[2], b[3], b[0], b[1], b[2], b[3]);
    }
    ctx.globalAlpha = 1;
  }

  function tick() {
    var t = root.performance.now() - t0;
    paint(t);
    raf = t < FADE + 4 * STAGGER ? root.requestAnimationFrame(tick) : 0;
  }

  function captions(film, current) {
    caps.textContent = '';
    caps.classList.remove('is-on');
    caps.classList.toggle('is-prints', prints);
    parts.forEach(function (p, i) {
      var el = caps.appendChild(doc.createElement('span'));
      if (Math.abs(p.v - current) < 1e-9) el.appendChild(doc.createElement('i'));
      el.appendChild(doc.createTextNode(UI.fmt.cell(ctlId, p.v, film)));
      el.style.left = p.css[0] + 'px';
      el.style.width = p.css[2] + 'px';
      // bands: a veil strip at the bottom of the band; prints: the value under the print
      el.style.top = (prints ? p.css[1] + p.css[3] + 6 : p.css[1] + p.css[3] - CAP) + 'px';
      el.style.transitionDelay = (reduced() ? 0 : i * STAGGER) + 'ms';
    });
    void caps.offsetWidth;                         // the transition needs the start state laid out
    caps.classList.add('is-on');
  }

  // ---------------------------------------------------------------------------
  // Opening
  // ---------------------------------------------------------------------------

  var waiting = false;         // the strip of «Формат» opens when the photo has come to 100 %

  function arrived() {
    if (waiting && open()) return;
    waiting = false;
    UI.stage.far();
  }

  function open() {
    var engine = UI.stage && UI.stage.engine, S = UI.state;
    if (P.isOpen) return true;
    if (!engine || engine.isLost() || !engine.hasSource()) return false;
    if (UI.pointers && UI.pointers.n > 0) return false;        // the strip is made with no pointer down
    var id = S.sel && S.sel.control ? S.sel.control : (S.frame.sel && S.frame.sel.control);
    // On the whole photo five formats look alike: their strip is cut from the photo at 100 %, once it is there.
    if (id === 'grainSize' && UI.stage.near) {
      waiting = true;
      if (!UI.stage.near(arrived)) return true;
      waiting = false;
    }
    // a hold or «Проявление» may have view-only values in the engine: the strip is made from the state's
    if (UI.stage.settle) UI.stage.settle(id === 'grainSize');
    // the interface may still be on its way back: the photo stands where it will stay before it is measured
    if (UI.stage.pad) UI.stage.pad();

    var film = S.film(), frame = S.frame;
    var now = S.get(id), values = UI.probaSteps(id, now, film);
    if (!values) return false;

    var start = root.performance.now();
    var gl = doc.getElementById('gl');
    var s = gl.width / gl.clientWidth, W = gl.width, H = gl.height;
    var F = freeRect(), i, e, r, x0, y0, x1, y1;

    root.clearTimeout(tidy);
    canvas.width = W; canvas.height = H;           // re-read at each opening: the store may have changed
    if (!keep) { keep = doc.createElement('canvas'); kctx = keep.getContext('2d'); }
    keep.width = W; keep.height = H;
    ctlId = id;
    prints = id === 'vignette';
    parts = [];

    function show(v) {
      e = UI.toEngine(UI.frameWith(frame, id, v));
      engine.setParams(e.params);
      engine.setStrength(e.strength);
      engine.render();
    }

    try {
      if (!prints) {
        // the visible part of the photo: where the image sits, cut to the free rect, in backing pixels
        r = engine.imageRect();
        x0 = Math.round(Math.max(r.x, F.l) * s);
        y0 = Math.round(Math.max(r.y, F.t) * s);
        x1 = Math.min(Math.round((r.x + r.width) * s), Math.round(F.r * s), W);
        y1 = Math.min(Math.round((r.y + r.height) * s), Math.round(F.b * s), H);
        if (x1 - x0 < 10 || y1 - y0 < 2) return false;
        area = [x0, y0, x1 - x0, y1 - y0];
        var g = Math.max(1, Math.round(s)), span = x1 - x0 + g;
        for (i = 0; i < 5; i++) {
          var bx = x0 + Math.round(i * span / 5), bw = x0 + Math.round((i + 1) * span / 5) - g - bx;
          show(values[i]);
          kctx.drawImage(gl, bx, y0, bw, y1 - y0, bx, y0, bw, y1 - y0);
          parts.push({ v: values[i], box: [bx, y0, bw, y1 - y0], css: [bx / s, y0 / s, bw / s, (y1 - y0) / s] });
        }
      } else {
        // five whole prints in a row: the padding makes the photo fit one tile, at zoom 1
        var view = engine.getView(), tw = (F.r - F.l - 16 - 4 * GAP) / 5;
        // the field covers all of the stage that is seen: a zoomed photo reaches past the free rect
        area = [0, 0, Math.round((UI.layout.W - (UI.layout.wide && !S.ui.hidden ? UI.layout.col : 0)) * s), H];
        engine.setView({ zoom: 1, cx: 0.5, cy: 0.5 });
        try {
          for (i = 0; i < 5; i++) {
            var left = F.l + 8 + i * (tw + GAP);
            engine.setPadding({ top: F.t + 8, right: UI.layout.W - left - tw, bottom: UI.layout.H - F.b + 8 + CAP + 6, left: left });
            show(values[i]);
            r = engine.imageRect();
            x0 = Math.round(r.x * s); y0 = Math.round(r.y * s);
            x1 = Math.round((r.x + r.width) * s); y1 = Math.round((r.y + r.height) * s);
            kctx.drawImage(gl, x0, y0, x1 - x0, y1 - y0, x0, y0, x1 - x0, y1 - y0);
            parts.push({ v: values[i], box: [x0, y0, x1 - x0, y1 - y0], css: [left, r.y, tw, r.height] });
          }
        } finally {
          engine.setPadding({ top: F.t, right: UI.layout.W - F.r, bottom: UI.layout.H - F.b, left: F.l });
          engine.setView({ zoom: view.zoom, cx: view.cx, cy: view.cy });
        }
      }
    } finally {
      // the true values again, and the frame the strip will fade in over
      e = UI.toEngine(frame);
      engine.setParams(e.params);
      engine.setStrength(e.strength);
      engine.render();
    }

    P.isOpen = true;
    canvas.classList.add('is-on');
    captions(film, now);
    tag(UI.t('tag.proba', { CODE: UI.fmt.name(id, film) }));
    UI.emit('busy', { on: true, why: 'proba' });
    t0 = root.performance.now();
    if (reduced()) paint(1e6); else { paint(0); raf = root.requestAnimationFrame(tick); }
    P.ms = Math.round((root.performance.now() - start) * 10) / 10;
    return true;
  }

  function close(why) {
    if (why !== 'view') waiting = false;           // the glide to 100 % says 'view' all the way
    if (!P.isOpen) return;
    P.isOpen = false;
    if (raf) { root.cancelAnimationFrame(raf); raf = 0; }
    canvas.classList.remove('is-on');              // fades out in 120 ms (css/io.css)
    caps.textContent = '';
    caps.classList.remove('is-on');
    tag(null);
    UI.emit('busy', { on: false, why: 'proba' });
    tidy = root.setTimeout(function () {           // let the copies go once the fade is over
      if (P.isOpen) return;
      canvas.width = canvas.height = 0;
      if (keep) keep.width = keep.height = 0;
    }, 200);
  }

  function take(i) {
    var id = ctlId, v = parts[i].v;
    close();
    UI.state.set(id, v, true);                     // live, then commit: a step of its own, never merged
    UI.state.commit();
  }

  function hit(x, y) {
    for (var i = 0; i < parts.length; i++) {
      var c = parts[i].css;
      if (x >= c[0] && x < c[0] + c[2] && y >= c[1] && y < c[1] + c[3] + (prints ? 6 + CAP : 0)) return i;
    }
    return -1;
  }

  var P = UI.proba = {
    isOpen: false,
    ms: 0,

    init: function () {
      canvas = doc.getElementById('proba');
      ctx = canvas.getContext('2d');
      canvas.width = canvas.height = 0;
      caps = doc.createElement('div');
      caps.id = 'proba-caps';
      canvas.parentNode.insertBefore(caps, canvas.nextSibling);

      UI.press(canvas, {
        tap: function (e) {
          if (!P.isOpen) return;
          var box = canvas.getBoundingClientRect(), i = hit(e.clientX - box.left, e.clientY - box.top);
          if (i >= 0) take(i); else close();       // a tap beside the strip only closes it
        }
      });
      // The strip lies on the stage: the stage's own gestures (hide, zoom, hold) must not see these.
      ['pointerdown', 'pointermove', 'pointerup', 'pointercancel', 'click', 'dblclick', 'wheel'].forEach(function (type) {
        canvas.addEventListener(type, function (e) { e.stopPropagation(); });
      });
      // Any press elsewhere closes it unchanged; the button «Проба» closes it by its own tap.
      root.addEventListener('pointerdown', function (e) {
        waiting = false;
        if (!P.isOpen || e.target === canvas) return;
        if (e.target && e.target.closest && e.target.closest('#btn-proba')) return;
        close();
      }, true);

      UI.onEscape(function () { if (!P.isOpen) return false; close(); return true; }, 20);
      // whatever changes the picture or its place makes the copies untrue
      ['frame', 'look', 'value', 'select', 'history', 'layout', 'sheet', 'hidden', 'view', 'engine'].forEach(function (type) {
        UI.on(type, function () { close(type); });
      });
    },
    open: open,
    close: close
  };
})(typeof window !== 'undefined' ? window : this);
