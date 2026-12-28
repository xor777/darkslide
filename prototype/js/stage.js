/*
 * Darkslide — js/stage.js: the photo and everything that happens on it.
 *
 * The stage owns the engine. Nobody else sets its padding, view, compare or pixel ratio for good; a
 * module that borrows the engine for one task («Проба») puts back what it changed in that task.
 *
 * How it draws. One animation-frame loop of its own (never the engine's requestRender), so that in
 * every frame that draws the photo the hairline #hair follows in the same frame and UI.perf.frame()
 * is called. No frame is requested while nothing changes.
 *
 * Values in the engine. `truth` is what the state says (UI.toEngine of the current frame). Two things
 * may lay view-only values over it, never both: «Проявление» and a hold. Both end by
 * putting `truth` back; neither touches the state or the history.
 *
 * Zoom. The engine's zoom is relative to the fit, and the fit changes with the padding. While
 * zoomed the stage keeps the view the user asked for together with the fit it was set at (`want`) and
 * re-derives the engine's zoom in every frame of a padding tween, so the picture keeps its scale on
 * screen when the interface hides or a sheet opens.
 *
 * «Формат» at 100 %. With the whole photo on the screen a grain of any format is about one pixel, so while
 * grainSize changes the stage shows the photo at the scale of the double tap, about the middle of what is
 * seen (`loupe`), and goes back when the change ends: a drag at its end, a discrete change 1200 ms after
 * the last one. A photo the user has enlarged already stays as it is, and a zoom or pan of the user's
 * meanwhile keeps the view. The loupe is never stored as the frame's view. «Проба» of «Формат» is cut from
 * the enlarged photo too: js/proba.js asks for it (near), and it goes back like after a discrete change.
 * Undo, redo and whatever else says 'look' do not enlarge.
 *
 * Gestures on #stage come from Pointer Events only: pointerup settles a gesture and
 * forgets the pointer; pointercancel, or lostpointercapture of a pointer still known, cancels it. No
 * click, dblclick or mousedown is listened to.
 *
 * PUBLIC, under FilmLab.ui.stage:
 *   init() -> boolean        false when the engine could not start (js/app.js then shows stage.nogl)
 *   engine                   the engine, or null
 *   sync()                   look, parameters and strength of the current frame into the engine, one frame
 *   pad(name, animate) -> { top, right, bottom, left }
 *                            'shown' | 'hidden' | nothing (what the page is in now); animate: 300 ms tween
 *   plate(text | null)       a line in the middle of the free rect, or none
 *   shots                    { frameId: ImageData 96 px } of frames, taken when they were last left
 *   hide(on)                 hide or show the interface; no argument: toggle. Emits 'hidden' { on }
 *   hold(kind, arg)          'was' | 'control', id | 'place', placeId | 'film', spec ('none': the original).
 *                            Shows, never changes
 *   release()                ends any hold; safe when nothing is held
 *   was(ms)                  the original for ms
 *   zoomToggle(x, y)         fit <-> 1:1 about a point of the page (no point: the middle of the free rect)
 *   fit()                    back to fit
 *   holding                  the kind of the hold in force, or null
 *   settle()                 every view-only value out of the engine at once, and the loupe of «Формат»
 *                            (before a module reads the engine or lays something over the photo);
 *                            settle(true) leaves the loupe
 *   near(fn) -> boolean      the loupe for the strip of «Формат»: true when the photo stands ready, false when
 *                            it glides there, and fn is called on arrival; far() lets it go 1200 ms later
 *   tag(text | null)         the tag «ПРОБА: …» of the test strip, kept while the strip is open
 * Bus events emitted: 'hidden' { on }, 'view' { zoom }, 'engine' { kind }, 'busy' { on, why } with why
 * 'develop' | 'tween' | 'hold' | 'open' | 'lost'.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var doc = root.document;
  var engine = null, canvas = null, stageEl = null;
  var el = {};                 // hair, tagHold, tagZoom, zoomText, dot, hist, plate
  var cw = 1, ch = 1;          // CSS size of the canvas, read at init and on 'layout' only
  var srcW = 1, srcH = 1;      // size of the picture the engine holds
  var sheet = null;            // the last 'sheet' event of an open view that wants the photo above it
  var ownSource = null;        // the source of the own photo, kept so that 'own' can be reopened
  var current = null;          // the source object the engine holds (it is not copied)
  var currentId = null;        // the frame that source belongs to
  var opening = 0;             // animation frame of a pending source swap
  var hiddenNow = false;
  var truth = null;            // { film, paper, params, strength } of the state
  var padNow = null;           // the padding in the engine
  var want = null;             // { zoom, cx, cy, k }: the view asked for while zoomed, k the fit it was set at
  var zoomNow = 1;

  var EASE = bezier(0.2, 0.8, 0.2, 1);           // --ease
  var DEVELOP = bezier(0.5, 0, 0.15, 1);         // of «Проявление»
  function linear(k) { return k; }

  function now() { return root.performance.now(); }
  var mq = root.matchMedia ? root.matchMedia('(prefers-reduced-motion: reduce)') : null;
  function reduced() { return !!(mq && mq.matches); }
  function rho() { return Math.min(root.devicePixelRatio || 1, 2); }

  // cubic-bezier(x1, y1, x2, y2) as a function of time 0..1 (Newton, then bisection)
  function bezier(x1, y1, x2, y2) {
    function a(p, q) { return 1 - 3 * q + 3 * p; }
    function b(p, q) { return 3 * q - 6 * p; }
    function c(p) { return 3 * p; }
    function at(t, p, q) { return ((a(p, q) * t + b(p, q)) * t + c(p)) * t; }
    function slope(t, p, q) { return 3 * a(p, q) * t * t + 2 * b(p, q) * t + c(p); }
    return function (x) {
      if (x <= 0) return 0;
      if (x >= 1) return 1;
      var t = x, i, d, lo = 0, hi = 1;
      for (i = 0; i < 6; i++) {
        d = slope(t, x1, x2);
        if (Math.abs(d) < 1e-4) break;
        t -= (at(t, x1, x2) - x) / d;
      }
      if (!(t >= 0 && t <= 1) || Math.abs(at(t, x1, x2) - x) > 1e-4) {
        t = x;
        for (i = 0; i < 24; i++) {
          if (at(t, x1, x2) < x) lo = t; else hi = t;
          t = (lo + hi) / 2;
        }
      }
      return at(t, y1, y2);
    };
  }

  // ---------------------------------------------------------------------------
  // The frame loop and named tweens
  // ---------------------------------------------------------------------------

  var raf = 0, dirty = false, anims = [];

  function kick() { if (!raf) raf = root.requestAnimationFrame(frame); }
  function request() { dirty = true; kick(); }

  function frame(t) {
    raf = 0;
    var list = anims.slice(), i, a, k;
    for (i = 0; i < list.length; i++) {
      a = list[i];
      if (anims.indexOf(a) < 0) continue;              // stopped by an earlier one in this frame
      k = a.dur > 0 ? Math.min(1, Math.max(0, (t - a.t0) / a.dur)) : 1;
      a.step(a.ease(k));
      dirty = true;
      if (k >= 1) {
        anims.splice(anims.indexOf(a), 1);
        if (a.done) a.done();
      }
    }
    if (dirty) draw();
    if (anims.length) kick();
  }

  // One frame now: the photo, then the hairline in the same frame, then the performance watch.
  function draw() {
    dirty = false;
    if (!engine) return;
    engine.render();
    hair();
    if (UI.perf) UI.perf.frame();
  }

  function stop(name) {
    for (var i = anims.length - 1; i >= 0; i--) if (anims[i].name === name) anims.splice(i, 1);
  }
  // Replaces a tween of the same name. With reduced motion, or no duration, it is over at once.
  function tween(name, dur, ease, step, done) {
    stop(name);
    if (reduced() || !(dur > 0)) {
      step(1);
      if (done) done();
      request();
      return;
    }
    anims.push({ name: name, t0: now(), dur: dur, ease: ease, step: step, done: done });
    kick();
  }

  var busyWhy = {};
  function busy(on, why) {
    if (!!busyWhy[why] === on) return;
    busyWhy[why] = on;
    UI.emit('busy', { on: on, why: why });
  }

  // ---------------------------------------------------------------------------
  // Padding per state, its tween, the zoom that survives it
  // ---------------------------------------------------------------------------

  function padFor(name) {
    var L = UI.layout;
    var hidden = name === 'hidden' || (!name && hiddenNow);
    if (L.wide) {
      return hidden ? { top: 24, right: 24, bottom: 24, left: 24 }
                    : { top: 24, right: L.col + 24, bottom: 24, left: 24 };
    }
    if (hidden) return { top: 0, right: 0, bottom: 0, left: 0 };
    var bottom = L.panel + L.gap;
    if (name !== 'shown' && sheet && sheet.pad && sheet.h > 0) bottom = sheet.h + 8;
    return { top: L.top + 8, right: 0, bottom: bottom, left: 0 };
  }

  // The fit of 6.2 for a padding: CSS px per image pixel at zoom 1.
  function fitOf(p) {
    return Math.min(Math.max(1, cw - p.left - p.right) / srcW, Math.max(1, ch - p.top - p.bottom) / srcH);
  }

  // Where the whole photo stands for a padding, at zoom 1.
  function fitRect(p) {
    var k = fitOf(p), w = srcW * k, h = srcH * k;
    return { x: p.left + (cw - p.left - p.right - w) / 2, y: p.top + (ch - p.top - p.bottom - h) / 2, w: w, h: h };
  }

  // Into the engine. setPadding clamps the engine's view for good, so while zoomed the view is set again
  // from what the user asked for, at the same scale on screen.
  function setPad(p) {
    padNow = p;
    engine.setPadding(p);
    if (want) {
      engine.setView({ zoom: want.zoom * want.k / fitOf(p), cx: want.cx, cy: want.cy });
      showZoom(false);
    }
  }

  // Where things of the stage stand: the free rect for the plate, the visible part of the stage for
  // the zoom tag. Set once per change, to the target; CSS moves them.
  function cssVars(p, name) {
    var L = UI.layout, st = stageEl.style;
    var hidden = name === 'hidden' || (!name && hiddenNow);
    st.setProperty('--free-top', p.top + 'px');
    st.setProperty('--free-bottom', p.bottom + 'px');
    st.setProperty('--free-right', p.right + 'px');
    st.setProperty('--vis-top', (hidden || L.wide ? 0 : L.top) + 'px');
    st.setProperty('--vis-right', (!hidden && L.wide ? L.col : 0) + 'px');
    // on the phone the tap strip above the panel is opaque field: the histogram stands above it
    st.setProperty('--vis-bottom', (hidden || L.wide ? 0 : Math.max(L.panel + L.gap, p.bottom)) + 'px');
    plates.p = p;
    plates.vis = { top: hidden || L.wide ? 0 : L.top, right: !hidden && L.wide ? L.col : 0,
                   bottom: hidden || L.wide ? 0 : Math.max(L.panel + L.gap, p.bottom), left: 0 };
    plates();
  }

  // The hold tag and the histogram lie wholly on the photo while all of it is seen (zoom 1), else in the
  // corners of the visible stage. Worked out from the target padding, never from a frame of a tween.
  function plates() {
    var vis = plates.vis, st = stageEl.style;
    if (!vis) return;
    var r = zoomed() ? null : fitRect(plates.p);
    st.setProperty('--pic-top', (r ? Math.max(vis.top, r.y) : vis.top) + 'px');
    st.setProperty('--pic-left', (r ? Math.max(vis.left, r.x) : vis.left) + 'px');
    st.setProperty('--pic-right', (r ? Math.max(vis.right, cw - r.x - r.w) : vis.right) + 'px');
    st.setProperty('--pic-bottom', (r ? Math.max(vis.bottom, ch - r.y - r.h) : vis.bottom) + 'px');
  }

  function same(a, b) {
    return !!a && !!b && a.top === b.top && a.right === b.right && a.bottom === b.bottom && a.left === b.left;
  }

  function pad(name, animate) {
    var to = padFor(name);
    cssVars(to, name);
    if (!engine) return to;
    if (animate && padNow && !same(padNow, to) && !reduced()) {
      var from = padNow;
      busy(true, 'tween');
      // At zoom 1 the rectangle of the photo glides, not the four paddings: with those the fit turns from
      // limited by height to limited by width on the way, and the photo hops the wrong way first.
      var a = want ? null : fitRect(from), b = a && fitRect(to);
      tween('pad', 300, EASE, function (k) {
        if (a) {
          var x = a.x + (b.x - a.x) * k, y = a.y + (b.y - a.y) * k;
          setPad({ top: y, left: x, right: cw - x - (a.w + (b.w - a.w) * k), bottom: ch - y - (a.h + (b.h - a.h) * k) });
          return;
        }
        setPad({
          top: from.top + (to.top - from.top) * k, right: from.right + (to.right - from.right) * k,
          bottom: from.bottom + (to.bottom - from.bottom) * k, left: from.left + (to.left - from.left) * k
        });
      }, function () { setPad(to); busy(false, 'tween'); });
    } else {
      stop('pad');
      busy(false, 'tween');
      setPad(to);
      request();
    }
    return to;
  }

  // ---------------------------------------------------------------------------
  // The hairline round the photo
  // ---------------------------------------------------------------------------

  var hairKey = '', hairOn = false;

  function hair() {
    var r = engine.imageRect(), p = padNow, show = false;
    if (r.width > 0 && p) {
      show = r.x >= p.left - 0.75 && r.y >= p.top - 0.75 &&
             r.x + r.width <= cw - p.right + 0.75 && r.y + r.height <= ch - p.bottom + 0.75;
    }
    if (show) {
      // the drawn right and bottom edges are rounded to pixels of the backing store
      var sx = canvas.width / cw, sy = canvas.height / ch;
      var R = Math.round((r.x + r.width) * sx) / sx, B = Math.round((r.y + r.height) * sy) / sy;
      var key = r.x + ',' + r.y + ',' + R + ',' + B;
      if (key !== hairKey) {
        hairKey = key;
        el.hair.style.transform = 'translate(' + (r.x - 1) + 'px,' + (r.y - 1) + 'px)';
        el.hair.style.width = (R - r.x + 2) + 'px';
        el.hair.style.height = (B - r.y + 2) + 'px';
      }
    }
    if (show !== hairOn) {
      hairOn = show;
      el.hair.classList.toggle('is-on', show);
    }
  }

  // ---------------------------------------------------------------------------
  // Source, look, values
  // ---------------------------------------------------------------------------

  function sceneById(id) {
    var list = FilmLab.scenes || [];
    for (var i = 0; i < list.length; i++) if (list[i].id === id) return list[i];
    return null;
  }

  function closeBitmap(src) {
    try { if (src && src.base && typeof src.base.close === 'function') src.base.close(); } catch (e) { /* gone already */ }
  }

  // Throws when there is no picture to set, or the engine refuses it.
  function setSource(frameId, given) {
    var src = null, scene = null;
    if (frameId === 'own') {
      src = given || ownSource;
    } else {
      scene = sceneById(frameId) || (FilmLab.scenes || [])[0];
      if (scene) src = scene.render();
    }
    if (!src) throw new Error('no source for the frame ' + frameId);
    engine.setSource(src);
    current = src;
    currentId = frameId;
    srcW = src.width > 0 ? src.width : (src.base.width || 1);
    srcH = src.height > 0 ? src.height : (src.base.height || 1);
    if (scene) scene.release();          // the engine holds the layers now; the scene need not
  }

  // A film never goes in without its paper: UI.toEngine gives both.
  function toEngine(look) {
    engine.setLook({ film: look.film, paper: look.paper });
    engine.setParams(look.params);
    engine.setStrength(look.strength);
  }

  function readTruth() { truth = UI.toEngine(UI.state.frame); }

  // The state's values into the engine; a hold in force stays on top of them.
  function push() {
    readTruth();
    if (held && held.kind !== 'was') {
      held.target = holdTarget(held.kind, held.arg) || truth;
      if (held.kind === 'film') toEngine(held.target); else mixInto(held.target, held.mix);
    } else {
      toEngine(truth);
    }
  }

  function sync() {
    if (!engine) return;
    endDevelop();
    push();
    request();
  }

  // The timed look at the original ends when the user acts on the picture: no change is made blind.
  function endTimed() { if (timed) release(); }

  function onValue(e) {
    if (!engine) return;
    endTimed();
    endDevelop();
    push();
    request();
    if (e && !e.live) histSoon();
  }

  function onLook() {
    endTimed();
    sync();
    histSoon();
  }

  // ---------------------------------------------------------------------------
  // «Проявление» (slides start one stop over)
  // ---------------------------------------------------------------------------

  var developing = null;       // the start values, while the frame develops

  function developStart() {
    developing = null;
    if (!truth || !truth.strength || reduced() || doc.visibilityState !== 'visible') return false;   // an original does not develop
    var p = truth.params;
    developing = truth.film && truth.film.type === 'slide' ? { exposure: p.exposure + 1.0 }
                                                             : { print: p.print + 1.2, grade: p.grade - 0.4 };
    engine.setParams(developing);        // the caller draws this first frame in its own task
    busy(true, 'develop');
    var from = developing;
    tween('develop', 1200, DEVELOP, function (k) {
      var o = {}, key;
      for (key in from) o[key] = from[key] + (truth.params[key] - from[key]) * k;
      engine.setParams(o);
    }, function () {
      developing = null;
      engine.setParams(truth.params);
      busy(false, 'develop');
      histSoon();
    });
    return true;
  }

  function endDevelop() {
    if (!developing) return;
    stop('develop');
    developing = null;
    engine.setParams(truth.params);
    busy(false, 'develop');
    request();
    histSoon();
  }

  // ---------------------------------------------------------------------------
  // Compare and holds
  // ---------------------------------------------------------------------------

  var held = null;             // { kind, arg, target, mix } while something is held
  var cmp = 0;                 // the compare share in the engine
  var back = null;             // { target, mix } of a glide on its way back
  var wasTimer = 0;
  var timed = false;           // the hold in force is the timed look of was(ms), with no finger on it

  function holdTarget(kind, arg) {
    try {
      if (kind === 'film') return UI.state.lookFor(arg);
      return UI.toEngine(UI.frameWithout(UI.state.frame, kind, arg));
    } catch (e) {
      console.error('[darkslide] a hold could not be worked out', e);
      return null;
    }
  }

  // truth + (target - truth) * k for every number; the look itself cannot glide.
  function mixInto(target, k) {
    var o = {}, key, a = truth.params, b = target.params;
    for (key in a) o[key] = typeof a[key] === 'number' && typeof b[key] === 'number' ? a[key] + (b[key] - a[key]) * k : a[key];
    engine.setLook({ film: k > 0 ? target.film : truth.film, paper: k > 0 ? target.paper : truth.paper });
    engine.setParams(o);
    engine.setStrength(truth.strength + (target.strength - truth.strength) * k);
  }

  // The tag says what is shown. For the five controls whose neutral is a value, not an absence, it
  // names the value.
  function holdTag(kind, arg) {
    var film = UI.state.film();
    if (kind === 'was') return UI.t('tag.was');
    if (kind === 'place') {
      var place = UI.place(arg, film);
      return UI.t('tag.without', { NAME: String(place ? place.label : arg).toUpperCase() });
    }
    if (kind === 'control') {
      var c = UI.control(arg, film);
      var names = arg === 'strength' || arg === 'paper' || arg === 'grainSize' || arg === 'halationRadius' ||
                  (c && c.kind === 'seats');
      if (names) {
        var shown = { NAME: UI.fmt.name(arg, film),
                      VALUE: String(UI.fmt.cell(arg, UI.neutralOf(arg, film), film)).toUpperCase() };
        // the deck has no id for this pattern yet (asked of the integration pass): name, colon, value
        return UI.has('tag.shown') ? UI.t('tag.shown', shown) : shown.NAME + ': ' + shown.VALUE;
      }
      return UI.t('tag.without', { NAME: UI.fmt.name(arg, film) });
    }
    // a film peek: a catalogue film, or an own recipe by its name
    var spec = typeof arg === 'string' ? (arg.indexOf('own:') === 0 ? { own: Number(arg.slice(4)) } : { film: arg }) : (arg || {});
    if (spec.own !== undefined) {
      var own = UI.state.ownById(Number(spec.own));
      return UI.t('tag.proba', { CODE: String(own ? own.name : '').toUpperCase() });
    }
    return UI.t('tag.proba', { CODE: UI.fmt.code('film', spec.film) });
  }

  var probaTag = null;         // the tag of «Проба» (UI.stage.tag): it stays while the strip is open

  function showTag(text) {
    if (!text && probaTag) text = probaTag;          // a hold that ends over an open test strip gives the tag back
    if (text) el.tagHold.textContent = text;
    el.tagHold.classList.toggle('is-on', !!text);
  }

  // Everything view-only out of the engine now, without a glide: a module is about to read the engine
  // (an export, a test strip, an opening) and must find the values of the state there.
  function settle() {
    endDevelop();
    root.clearTimeout(wasTimer);
    timed = false;
    if (held) { held = null; S.holding = null; showTag(null); }
    snapBack();
    busy(false, 'hold');
  }

  // Everything view-only out of the engine at once (a new hold, a frame change).
  function snapBack() {
    stop('hold');
    back = null;
    if (cmp) { cmp = 0; engine.setCompare(0); }
    if (truth) toEngine(truth);
  }

  function hold(kind, arg) {
    if (!engine || !truth) return false;
    // «Плёнка» as a cell or a place: there is nothing to take away but the film, so the original
    if ((kind === 'control' || kind === 'place') && arg === 'film') kind = 'was';
    root.clearTimeout(wasTimer);
    timed = false;
    endDevelop();
    var target = null;
    if (kind !== 'was') {
      target = holdTarget(kind, arg);
      if (!target) return false;
    }
    var cmpFrom = held && held.kind === 'was' || (!held && !back) ? cmp : 0;
    snapBack();
    held = { kind: kind, arg: arg, target: target, mix: 0 };
    S.holding = kind;
    busy(true, 'hold');
    showTag(holdTag(kind, arg));
    var h = held;
    if (kind === 'was') {
      tween('hold', 180 * (1 - cmpFrom), linear, function (k) {
        cmp = cmpFrom + (1 - cmpFrom) * k;
        engine.setCompare(cmp);
      });
    } else if (kind === 'film') {
      h.mix = 1;
      toEngine(target);
      request();
    } else {
      tween('hold', 150, EASE, function (k) { h.mix = k; mixInto(h.target, k); });
    }
    return true;
  }

  function release() {
    root.clearTimeout(wasTimer);
    timed = false;
    if (!held) return;
    var h = held;
    held = null;
    S.holding = null;
    showTag(null);
    function over() { back = null; toEngine(truth); busy(false, 'hold'); histSoon(); }
    if (h.kind === 'was') {
      var c0 = cmp;
      tween('hold', 150 * c0, linear, function (k) { cmp = c0 * (1 - k); engine.setCompare(cmp); },
        function () { cmp = 0; engine.setCompare(0); busy(false, 'hold'); });
    } else if (h.kind === 'film') {
      stop('hold');
      over();
      request();
    } else {
      var m0 = h.mix;
      back = h;
      tween('hold', 120 * m0, EASE, function (k) { h.mix = m0 * (1 - k); mixInto(h.target, h.mix); }, over);
    }
  }

  // ---------------------------------------------------------------------------
  // Zoom and pan
  // ---------------------------------------------------------------------------

  function zoomed() { return zoomNow > 1.001; }

  // After any change of the engine's view: the tag, the event; `store` when the user made the change.
  function showZoom(store) {
    var v = engine.getView(), was = zoomNow;
    zoomNow = v.zoom;
    if (was > 1.001 !== zoomed()) plates();
    if (store) {
      want = zoomed() ? { zoom: v.zoom, cx: v.cx, cy: v.cy, k: fitOf(padNow) } : null;
      if (!loupe) UI.state.setView(want ? { zoom: v.zoom, cx: v.cx, cy: v.cy } : null);
    }
    var on = zoomed();
    if (on) {
      var z1 = 1 / (fitOf(padNow) * rho());            // one image pixel per pixel of the backing store
      var text = UI.t('tag.zoom', { n: Math.round(100 * v.zoom / z1) });
      if (el.zoomText.textContent !== text) el.zoomText.textContent = text;
    }
    if (el.tagZoom.classList.contains('is-on') !== on) el.tagZoom.classList.toggle('is-on', on);
    if (Math.abs(was - zoomNow) > 1e-6) UI.emit('view', { zoom: zoomNow });
  }

  function centre() {
    return { x: padNow.left + (cw - padNow.left - padNow.right) / 2, y: padNow.top + (ch - padNow.top - padNow.bottom) / 2 };
  }

  function zoomAbout(x, y, z) {
    var v = engine.getView(), r = engine.imageRect();
    if (!(r.width > 0)) return;
    var A = centre(), uw = r.width / v.zoom, uh = r.height / v.zoom;
    z = Math.min(Math.max(z, 1), v.maxZoom);
    var u = v.cx + (x - A.x) / (uw * v.zoom), w = v.cy + (y - A.y) / (uh * v.zoom);
    engine.setView({ zoom: z, cx: u - (x - A.x) / (uw * z), cy: w - (y - A.y) / (uh * z) });
    showZoom(true);
    request();
  }

  function panBy(dx, dy) {
    if (!zoomed()) return;
    var v = engine.getView(), r = engine.imageRect();
    if (!(r.width > 0)) return;
    engine.setView({ zoom: v.zoom, cx: v.cx - dx / r.width, cy: v.cy - dy / r.height });
    showZoom(true);
    request();
  }

  // A zoom that glides: geometric in the zoom, so the picture grows evenly.
  function zoomTo(x, y, z, done) {
    var z0 = engine.getView().zoom;
    if (!(z0 > 0) || Math.abs(z - z0) < 1e-6) { if (done) done(); return; }
    tween('zoom', 200, EASE, function (k) { zoomAbout(x, y, z0 * Math.pow(z / z0, k)); }, done);
  }

  function fit() { mine(); whole(); }

  function whole(done) {
    if (!engine || !zoomed()) { if (done) done(); return; }
    var A = centre(), r = engine.imageRect();
    // about the point of the picture that stands in the middle now, so the way back is straight
    zoomTo(Math.min(Math.max(A.x, r.x), r.x + r.width), Math.min(Math.max(A.y, r.y), r.y + r.height), 1, done);
  }

  // The zoom of the double tap: one image pixel per pixel of the screen; a small photo twice its fit.
  function closeUp() {
    var z1 = 1 / (fitOf(padNow) * rho());
    return z1 < 1.25 ? 2 : z1;
  }

  // ---- «Формат» at 100 % ----

  var LOUPE_MS = 1200;         // how long a discrete change holds it
  var loupe = null;            // { timer, back, ready }: the photo is enlarged for «Формат»; back: it is on its way
                               // back; ready: called once when it stands enlarged
  var formatDrag = false;      // «Формат» is being dragged

  function loupeOn() {
    if (!engine || !engine.hasSource()) return;
    if (loupe) {
      root.clearTimeout(loupe.timer);
      if (!loupe.back) return;
      loupe.back = false;
    } else {
      if (zoomed()) return;                          // enlarged by the user: nothing moves
      loupe = { timer: 0, back: false, ready: null };
    }
    var A = centre(), l = loupe;
    zoomTo(A.x, A.y, closeUp(), function () {
      var fn = l.ready;
      l.ready = null;
      if (fn && loupe === l) fn();
    });
  }

  // For the strip of «Формат»: true when the photo stands as the strip needs it (enlarged, or as the user
  // has it); false when it is on its way there, and then fn is called on arrival.
  function near(fn) {
    loupeOn();
    if (!loupe || !anims.some(function (a) { return a.name === 'zoom'; })) return true;
    loupe.ready = fn;
    return false;
  }

  function loupeOff() {
    if (!loupe || loupe.back) return;
    root.clearTimeout(loupe.timer);
    loupe.back = true;
    var l = loupe;
    whole(function () { if (loupe === l) loupe = null; });
  }

  function loupeLater() {
    if (!loupe || loupe.back) return;
    root.clearTimeout(loupe.timer);
    loupe.timer = root.setTimeout(loupeOff, LOUPE_MS);
  }

  // The user takes the view over: there is no way back to run, and from now on it is the frame's own view.
  function mine() {
    if (!loupe) return;
    root.clearTimeout(loupe.timer);
    loupe = null;
    stop('zoom');
    showZoom(true);
  }

  // The whole photo at once: something is about to be laid over it, or it is about to go.
  function loupeDrop() {
    if (!loupe) return;
    root.clearTimeout(loupe.timer);
    stop('zoom');
    engine.setView({ zoom: 1, cx: 0.5, cy: 0.5 });
    showZoom(true);
    loupe = null;
  }

  // Every change of «Формат» outside a drag: a stop, «−» «+», keys, keypad, wheel, a pick of «Проба», the glide
  // of a reset.
  function onFormat(e) {
    if (!e || e.id !== 'grainSize' || e.cancelled || formatDrag) return;
    loupeOn();
    loupeLater();
  }

  function zoomToggle(x, y) {
    if (!engine || !engine.hasSource()) return;
    endDevelop();
    if (zoomed()) { fit(); return; }
    mine();
    var A = centre();
    zoomTo(typeof x === 'number' ? x : A.x, typeof y === 'number' ? y : A.y, closeUp());
  }

  // ---------------------------------------------------------------------------
  // Hide and show
  // ---------------------------------------------------------------------------

  function hide(on) {
    if (!engine) return false;
    on = on === undefined ? !hiddenNow : !!on;
    if (on === hiddenNow) return hiddenNow;
    dropTap();
    if (on) {
      // nothing may stay open over an interface that is gone
      if (UI.proba && UI.proba.isOpen) UI.proba.close();
      if (!UI.layout.wide && UI.sheets && UI.sheets.name) UI.sheets.close();
    }
    hiddenNow = on;
    UI.state.ui.hidden = on;
    el.dot.classList.toggle('is-on', on);
    UI.emit('hidden', { on: on });
    pad(undefined, true);
    return on;
  }

  // ---------------------------------------------------------------------------
  // Gestures on #stage
  // ---------------------------------------------------------------------------

  var ptrs = {}, nPtr = 0;     // the pointers of the stage: id -> { x, y }
  var g = null;                // { kind: 'press' | 'pan' | 'pinch' | 'dead', … }
  var lastTap = null, tapTimer = 0;

  function cancelled() { if (UI.check) UI.check.count('cancelled'); }

  // A tap on the photo waits only to see whether a second one follows it there. Whatever the user does
  // next elsewhere drops it: the control pressed last wins.
  function dropTap() {
    root.clearTimeout(tapTimer);
    tapTimer = 0;
    lastTap = null;
  }

  function tapActs() {
    tapTimer = 0;
    lastTap = null;
    if (UI.proba && UI.proba.isOpen) { UI.proba.close(); return; }
    if (!UI.layout.wide && UI.sheets && UI.sheets.name) { UI.sheets.close(); return; }
    hide();
  }

  function endHoldOfPhoto() {
    release();
    if (UI.edge) UI.edge.hint('cell');           // after the user's own first hold; once ever
  }

  function onDown(e) {
    if (e.target !== stageEl || !engine) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (nPtr >= 2 || ptrs[e.pointerId]) return;
    // a finger that rests elsewhere on the page (a tape drag): the photo ignores this one
    if (nPtr === 0 && UI.pointers && UI.pointers.n > 1) { cancelled(); return; }
    ptrs[e.pointerId] = { x: e.clientX, y: e.clientY };
    nPtr++;
    try { stageEl.setPointerCapture(e.pointerId); } catch (err) { /* a synthetic pointer */ }
    if (!loupe) stop('zoom');            // the loupe of «Формат» goes on until this turns out to be a zoom or a pan

    if (nPtr === 2) {
      // a second pointer ends a hold, drops the tap and starts a pinch
      if (g && g.kind === 'press') {
        root.clearTimeout(g.timer);
        if (g.held) endHoldOfPhoto();
      }
      dropTap();
      mine();
      g = { kind: 'pinch' };
      return;
    }

    var t = now(), second = false;
    if (lastTap && tapTimer) {
      var dx = e.clientX - lastTap.x, dy = e.clientY - lastTap.y;
      second = t - lastTap.t <= 280 && dx * dx + dy * dy <= 32 * 32;
      if (second) { root.clearTimeout(tapTimer); tapTimer = 0; }   // the first tap will not act: nothing fades
    }
    var press = g = {
      kind: 'press', id: e.pointerId, x0: e.clientX, y0: e.clientY, t0: t, second: second, held: false,
      guard: e.clientX >= 24 && e.clientX <= cw - 24,              // no drag starts in the side guards
      timer: root.setTimeout(function () {
        if (g !== press) return;
        press.held = true;
        hold('was');
      }, 250)
    };
  }

  function onMove(e) {
    var p = ptrs[e.pointerId];
    if (!p || !g) return;
    var x = e.clientX, y = e.clientY;

    if (g.kind === 'pinch') {
      var ids = Object.keys(ptrs);
      if (ids.length < 2) return;
      var a = ptrs[ids[0]], b = ptrs[ids[1]];
      var d0 = Math.hypot(a.x - b.x, a.y - b.y), mx0 = (a.x + b.x) / 2, my0 = (a.y + b.y) / 2;
      p.x = x; p.y = y;
      var d1 = Math.hypot(a.x - b.x, a.y - b.y), mx1 = (a.x + b.x) / 2, my1 = (a.y + b.y) / 2;
      panBy(mx1 - mx0, my1 - my0);
      if (d0 > 1 && d1 > 1) zoomAbout(mx1, my1, engine.getView().zoom * d1 / d0);
      return;
    }

    if (g.kind === 'press') {
      var tx = x - g.x0, ty = y - g.y0, d2 = tx * tx + ty * ty;
      var canPan = zoomed() && g.guard;
      // an engaged hold on a photo at fit ignores travel, like every hold of the page
      if (g.held && !canPan) return;
      if ((d2 >= 36 && canPan && !g.held) || d2 >= 64) {
        root.clearTimeout(g.timer);
        // on a zoomed photo 8 px of travel ends the hold and the gesture goes on as a pan
        if (g.held) endHoldOfPhoto(); else if (!canPan) cancelled();
        g = { kind: canPan ? 'pan' : 'dead' };
        if (canPan) mine();
        p.x = x; p.y = y;                // the pan starts here: nothing jumps by the threshold
      }
      return;
    }

    if (g.kind === 'pan') {
      panBy(x - p.x, y - p.y);
      p.x = x; p.y = y;
    }
  }

  function forget(e) {
    delete ptrs[e.pointerId];
    nPtr--;
    try { stageEl.releasePointerCapture(e.pointerId); } catch (err) { /* released already */ }
  }

  function onUp(e) {
    if (!ptrs[e.pointerId]) return;
    forget(e);                           // first: the lostpointercapture that follows finds nothing
    var was = g;
    g = nPtr ? { kind: zoomed() ? 'pan' : 'dead' } : null;     // after a pinch the finger that stays pans on
    if (!was || was.kind !== 'press') return;
    root.clearTimeout(was.timer);
    if (was.held) { endHoldOfPhoto(); return; }                 // the release of a hold does nothing else
    var t = now();
    if (t - was.t0 >= 250) return;
    if (was.second) {
      lastTap = null;
      zoomToggle(e.clientX, e.clientY);
    } else {
      // acts 280 ms later, unless a second tap has begun: a double tap never flashes the interface
      lastTap = { t: t, x: e.clientX, y: e.clientY };
      root.clearTimeout(tapTimer);
      tapTimer = root.setTimeout(tapActs, 280);
    }
  }

  function onCancel(e) {
    if (!ptrs[e.pointerId]) return;      // settled by pointerup already
    forget(e);
    var was = g;
    g = nPtr ? { kind: 'dead' } : null;
    if (was && was.kind === 'press') {
      root.clearTimeout(was.timer);
      if (was.held) release();
    }
    cancelled();
  }

  function onWheel(e) {
    if (e.target !== stageEl || !engine || !engine.hasSource()) return;
    e.preventDefault();
    endDevelop();
    mine();
    stop('zoom');
    var dy = e.deltaMode === 1 ? e.deltaY * 16 : e.deltaY;
    zoomAbout(e.clientX, e.clientY, engine.getView().zoom * Math.exp(-0.002 * dy));
  }

  // ---------------------------------------------------------------------------
  // Opening a frame
  // ---------------------------------------------------------------------------

  function onFrame(f) {
    if (!engine || !f) return;
    endDevelop();
    if (loupe) { root.clearTimeout(loupe.timer); stop('zoom'); loupe = null; }
    formatDrag = false;
    if (held) { held = null; S.holding = null; showTag(null); busy(false, 'hold'); }
    snapBack();
    // The tray picture of the frame being left, as it was left: the engine still holds its picture and
    // `truth` its values. (Grain and «Сила» cannot show: the engine draws thumbnails without them; a photo
    // that is all original stays one.)
    if (f.prev && truth && currentId === f.prev && engine.hasSource() && !engine.isLost()) {
      try {
        S.shots[f.prev] = engine.renderThumb({ film: truth.film, paper: truth.paper, size: 96, params: truth.params, strength: truth.strength ? 1 : 0 });
      } catch (e) { /* the tray keeps its outline */ }
    }
    S.plate(UI.t('stage.opening'));
    busy(true, 'open');
    if (opening) root.cancelAnimationFrame(opening);
    opening = root.requestAnimationFrame(function () {
      opening = 0;
      var id = UI.state.frameId, before = ownSource, ok = true;
      try {
        setSource(id, f.source);
        if (id === 'own' && f.source) {
          ownSource = f.source;
          if (before && before !== f.source) closeBitmap(before);   // only now: it is no longer the source
        }
      } catch (e) {
        ok = false;
        console.error('[darkslide] the frame could not be opened', e);
      }
      if (!ok) { openFailed(id, f); return; }
      if (ownSource && id !== 'own' && !UI.state.ownPhoto()) {
        // the state has forgotten the own photo (it was lost, or its successor failed): so does the stage
        closeBitmap(ownSource);
        ownSource = null;
        delete S.shots.own;
      }
      stop('zoom');
      want = null;
      plates();                          // another picture, another rectangle
      readTruth();
      toEngine(truth);
      engine.setView(UI.state.view());
      showZoom(false);
      var v = engine.getView();
      want = zoomed() ? { zoom: v.zoom, cx: v.cx, cy: v.cy, k: fitOf(padNow) } : null;
      developStart();
      draw();                            // one task: source, look, values, view, the first frame
      S.plate(null);
      busy(false, 'open');
      if (!developing) histSoon();
    });
  }

  // The new picture did not go in. If the engine lost the old one on the way, it gets it back first;
  // then the state returns to a frame that has a picture, and only then the line says what happened.
  function openFailed(id, f) {
    S.plate(null);
    busy(false, 'open');
    if (!engine.hasSource() && currentId) {
      try { setSource(currentId, currentId === 'own' ? ownSource : null); toEngine(truth); draw(); }
      catch (e) { console.error('[darkslide] the previous picture could not be set again', e); }
    }
    if (id === 'own') {
      if (f.source) closeBitmap(f.source);
      // the state has let go of the previous own photo already: its frame cannot come back
      if (currentId !== 'own' && ownSource) { closeBitmap(ownSource); }
      if (currentId !== 'own') ownSource = null;
      if (UI.edge) UI.edge.fail(UI.t(f.source ? 'open.type' : 'src.lost'));
      UI.state.closeOwn();               // -> 'frame': the last demo frame opens
    } else if (UI.edge) {
      UI.edge.fail(UI.t('src.lost'));
    }
  }

  // ---------------------------------------------------------------------------
  // Layout, sheets
  // ---------------------------------------------------------------------------

  // Inside the ResizeObserver callback of js/app.js: resize, padding and the frame in one task.
  function onLayout() {
    if (!engine) return;
    cw = canvas.clientWidth || 1;
    ch = canvas.clientHeight || 1;
    engine.resize();
    stop('pad');
    busy(false, 'tween');
    var p = padFor();
    cssVars(p);
    setPad(p);
    draw();
  }

  function onSheet(s) {
    sheet = s && s.name && s.pad ? s : null;
    if (s && s.name) dropTap();
    if (!engine) return;
    if (hiddenNow && s && s.name) { hide(false); return; }      // a view opened by a key: the interface returns
    pad(undefined, true);
  }

  // ---------------------------------------------------------------------------
  // The engine's own news
  // ---------------------------------------------------------------------------

  var lostTimer = 0;

  function onEngine(kind) {
    if (kind === 'lost') {
      S.plate(UI.t('stage.restoring'));
      busy(true, 'lost');
      root.clearTimeout(lostTimer);
      lostTimer = root.setTimeout(function () {
        S.plate(null);
        if (UI.edge) UI.edge.fail(UI.t('ctx.fail'));
      }, 8000);
    } else if (kind === 'restored' || kind === 'sourcelost') {
      root.clearTimeout(lostTimer);
      S.plate(null);
      busy(false, 'lost');
      if (kind === 'sourcelost') {
        // comes in place of 'restored': the picture has to be given again, then all the same
        try {
          setSource(UI.state.frameId, null);
          kind = 'restored';
        } catch (e) {
          console.error('[darkslide] the picture could not be set again', e);
          ownSource = null;
          if (UI.edge) UI.edge.fail(UI.t('src.lost'));
          UI.state.closeOwn();           // -> 'frame': the last demo frame opens
        }
      }
      if (truth) push();
      if (want) engine.setView({ zoom: want.zoom * want.k / fitOf(padNow), cx: want.cx, cy: want.cy });
      request();
      histSoon();
    }
    UI.emit('engine', { kind: kind });
  }

  // ---------------------------------------------------------------------------
  // The drag pixel ratio
  // ---------------------------------------------------------------------------

  var lowered = false;

  function onDrag(d) {
    if (!engine || !d) return;
    if (d.id === 'grainSize') {
      formatDrag = !!d.on;
      if (d.on) loupeOn(); else loupeOff();
    }
    if (d.on) {
      dropTap();
      endTimed();
      var tier = UI.perf ? UI.perf.tier : 2;
      var z1 = 1 / (fitOf(padNow) * rho());
      // grain is drawn true (its contrast follows the ratio), and so is a photo at 1:1 or closer
      if (tier >= 2 || d.id === 'grain' || d.id === 'grainSize' || zoomNow >= z1 - 1e-6) return;
      lowered = true;
      engine.setPixelRatio(Math.max(0.5, rho() * tier / 2));
      draw();                            // the same task: a new backing store is empty
    } else if (lowered) {
      lowered = false;
      engine.setPixelRatio(2);
      draw();
    }
  }

  // ---------------------------------------------------------------------------
  // The histogram
  // ---------------------------------------------------------------------------

  var histTimer = 0, tokens = null;

  function histOn() { return !!UI.state.setting('histogram'); }

  // Read when nothing is held, moved or developing: readHistogram takes the engine's values as they are.
  function histSoon() {
    root.clearTimeout(histTimer);
    if (!engine || !el.hist) return;
    if (!histOn()) { el.hist.classList.remove('is-on'); return; }
    histTimer = root.setTimeout(histDraw, 150);
  }

  function histDraw() {
    if (!histOn() || !engine.hasSource() || engine.isLost()) return;
    // a later event asks again: the release of the pointer, the end of a hold or of «Проявление»
    if (held || back || developing || cmp || (UI.pointers && UI.pointers.n > 0)) return;
    var h;
    try { h = engine.readHistogram(); } catch (e) { return; }
    if (!tokens) {
      var cs = root.getComputedStyle(stageEl);
      tokens = {};
      ['--ink-3', '--data-r', '--data-g', '--data-b', '--safe', '--tick'].forEach(function (n) {
        tokens[n] = cs.getPropertyValue(n).trim() || '#7A7A7A';
      });
    }
    var c = el.hist, s = 2, W = 112, H = 48, top = 2, base = 38;
    if (c.width !== W * s) { c.width = W * s; c.height = H * s; }
    var ctx = c.getContext('2d'), i, total = 0, peak = 1;
    ctx.setTransform(s, 0, 0, s, 0, 0);
    ctx.clearRect(0, 0, W, H);
    for (i = 0; i < 64; i++) total += h.l[i];
    // the scale ignores the two end bins: a clipped frame must not flatten the rest
    ['l', 'r', 'g', 'b'].forEach(function (key) { for (i = 1; i < 63; i++) if (h[key][i] > peak) peak = h[key][i]; });
    function yOf(n) { return base - Math.min(1, n / peak) * (base - top); }
    ctx.fillStyle = tokens['--ink-3'];
    ctx.beginPath();
    ctx.moveTo(0, base);
    for (i = 0; i < 64; i++) ctx.lineTo((i + 0.5) * W / 64, yOf(h.l[i]));
    ctx.lineTo(W, base);
    ctx.closePath();
    ctx.globalAlpha = 0.6;
    ctx.fill();
    ctx.globalAlpha = 1;
    ctx.lineWidth = 1;
    [['r', '--data-r'], ['g', '--data-g'], ['b', '--data-b']].forEach(function (pair) {
      ctx.strokeStyle = tokens[pair[1]];
      ctx.beginPath();
      for (i = 0; i < 64; i++) {
        var x = (i + 0.5) * W / 64, y = yOf(h[pair[0]][i]);
        if (i) ctx.lineTo(x, y); else ctx.moveTo(x, y);
      }
      ctx.stroke();
    });
    // two lamps at the ends: the first or last bin holds more than 0,5 % of the frame
    [[3, h.l[0]], [W - 3, h.l[63]]].forEach(function (lamp) {
      ctx.fillStyle = total > 0 && lamp[1] / total > 0.005 ? tokens['--safe'] : tokens['--tick'];
      ctx.beginPath();
      ctx.arc(lamp[0], 44, 3, 0, Math.PI * 2);
      ctx.fill();
    });
    c.classList.add('is-on');
  }

  // ---------------------------------------------------------------------------
  // Public
  // ---------------------------------------------------------------------------

  var S = UI.stage = {
    engine: null,
    shots: {},
    holding: null,

    init: function () {
      canvas = doc.getElementById('gl');
      stageEl = doc.getElementById('stage');
      el.hair = doc.getElementById('hair');
      el.tagHold = doc.getElementById('tag-hold');
      el.tagZoom = doc.getElementById('tag-zoom');
      el.dot = doc.getElementById('dot');
      el.hist = doc.getElementById('hist');
      hiddenNow = !!(UI.state.ui && UI.state.ui.hidden);
      cw = canvas.clientWidth || 1;
      ch = canvas.clientHeight || 1;
      var p0 = padFor();
      try {
        engine = FilmLab.createEngine(canvas, {
          background: [0.0667, 0.0667, 0.0667],
          padding: p0,
          maxPixelRatio: 2
        });
      } catch (e) {
        engine = null;
        S.engine = null;
        return false;                    // no WebGL 2: js/app.js shows the line stage.nogl
      }
      S.engine = engine;
      engine.onChange = onEngine;
      padNow = p0;
      cssVars(p0);
      setSource(UI.state.frameId, null);
      plates();
      readTruth();
      toEngine(truth);
      engine.setView(UI.state.view());

      // the tags: text and classes only, no layout is read
      el.tagHold.className = 't-code t-fixed';
      el.zoomText = doc.createElement('span');
      el.zoomText.className = 't-code t-fixed';
      el.tagZoom.appendChild(el.zoomText);
      el.tagZoom.setAttribute('aria-label', UI.t('aria.zoom'));
      UI.press(el.tagZoom, { tap: function () { fit(); } });
      ['left', 'right'].forEach(function (side) {
        var i = doc.createElement('i');
        i.className = 'guard guard-' + side;      // «Проверка» tints the bands where no pan starts
        stageEl.appendChild(i);
      });

      showZoom(false);
      var v = engine.getView();
      want = zoomed() ? { zoom: v.zoom, cx: v.cx, cy: v.cy, k: fitOf(padNow) } : null;
      developStart();                    // on a visible page the first frame is its first frame
      draw();                            // the first frame of the page, inside the boot task

      stageEl.addEventListener('pointerdown', onDown);
      stageEl.addEventListener('pointermove', onMove);
      stageEl.addEventListener('pointerup', onUp);
      stageEl.addEventListener('pointercancel', onCancel);
      stageEl.addEventListener('lostpointercapture', onCancel);
      stageEl.addEventListener('wheel', onWheel, { passive: false });
      // any touch ends «Проявление» at once, wherever it lands
      root.addEventListener('pointerdown', endDevelop, true);
      root.addEventListener('pointerdown', function (e) { if (e.target !== stageEl) dropTap(); }, true);
      doc.addEventListener('visibilitychange', function () {
        if (doc.visibilityState !== 'visible') { endDevelop(); release(); }
      });
      root.addEventListener('blur', release);

      UI.on('value', onValue);
      UI.on('value', onFormat);
      // the way back over the bare photo brings the interface, over an enlarged one the whole photo
      UI.onEscape(function () { if (!hiddenNow) return false; hide(false); return true; }, 5);
      UI.onEscape(function () { if (!zoomed() || loupe) return false; fit(); return true; }, 4);
      UI.on('look', onLook);
      UI.on('frame', onFrame);
      UI.on('layout', onLayout);
      UI.on('sheet', onSheet);
      UI.on('drag', onDrag);
      // io and proba read the engine right after saying so: no hold or «Проявление» may be in it then
      UI.on('busy', function (b) { if (b && b.on && (b.why === 'export' || b.why === 'proba')) settle(); });
      UI.on('busy', function (b) { if (b && !b.on && b.why === 'proba') loupeLater(); });
      UI.on('commit', histSoon);
      UI.on('pointers', function (p) { if (p && p.n === 0 && histOn()) histSoon(); });
      UI.on('setting', function (s) { if (s && s.key === 'histogram') histSoon(); });

      if (hiddenNow) {
        el.dot.classList.add('is-on');
        UI.emit('hidden', { on: true });
      }
      if (!developing) histSoon();
      return true;
    },

    sync: sync,
    pad: pad,

    plate: function (text) {
      var plate = doc.getElementById('plate');
      if (!plate) return;
      plate.textContent = '';
      if (text) {
        var span = doc.createElement('span');
        span.textContent = text;
        plate.appendChild(span);
      }
      plate.classList.toggle('is-on', !!text);
    },

    hide: hide,
    hold: hold,
    release: release,
    settle: function (keepLoupe) { if (!keepLoupe) loupeDrop(); settle(); },
    near: near,
    far: loupeLater,

    // For js/proba.js: the tag of the test strip, in the stage's own tag (null takes it away)
    tag: function (text) {
      probaTag = text ? String(text) : null;
      el.tagHold.classList.toggle('is-proba', !!probaTag);
      showTag(held ? el.tagHold.textContent : null);
    },

    was: function (ms) {
      if (!hold('was')) return;
      timed = true;
      wasTimer = root.setTimeout(release, ms > 0 ? ms : 700);
    },

    zoomToggle: zoomToggle,
    fit: fit
  };
})(typeof window !== 'undefined' ? window : this);
