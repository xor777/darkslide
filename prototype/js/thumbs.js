/*
 * Darkslide — js/thumbs.js: the thumbnail queue and cache. Owner: films.
 *
 * Every film frame of the strip and of the contact sheet is a <canvas width="192" height="192">
 * that asks for its picture with want(). A picture is the current photo through that film (or own
 * recipe) exactly as applying it would print it: UI.state.lookFor(spec) gives film, paper and the
 * thirteen parameters, and all of them are passed, so nothing is left to the engine's state of the
 * moment (grain is ignored and strength is full by the engine's own rules). The picture of
 * «Оригинал» is the photo as shot: strength 0 is passed.
 *
 * Queue: at most two pictures per animation frame in one renderThumbs call at 192 px; frames on
 * screen first (strip, then sheet), grouped by the halation radius each uses, the photo's own radius
 * first, so the glow is rebuilt at most once per radius. Nothing runs while something holds the
 * queue: a pointer down (and 120 ms after the last one lifts), a drag, 'busy' (tweens, «Проявление»,
 * «Проба», export), a frame change, a hidden page. Results are cached (64) by frame, look and
 * parameters; the cache is emptied on a frame change. An old picture stays until the new one is
 * ready; a first picture fades in (css/films.css, canvas.is-in).
 *
 * PUBLIC, under FilmLab.ui.thumbs:
 *   init()
 *   want(canvas, spec)    spec: { film: id } ('none' too) or { own: n }; optional spec.rank (0: strip, 1: sheet)
 *   stale()               look again at every canvas (keys are signatures: only what changed is drawn)
 *   pause(why), resume(why)
 *   flush()               draw everything wanted now, in one call (a page loaded in the background)
 *   stats                 { last, queued, cached }: last = ms per picture of the latest renderThumbs call
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  var SIZE = 192, PER_FRAME = 2, CACHE = 64;

  var wants = [];              // { canvas, spec, ctx, key }  key: what the canvas shows now
  var cache = new Map();       // key -> ImageData, oldest first
  var holds = {};              // why -> true
  var raf = 0, liftTimer = 0, frameTimer = 0;
  var stats = { last: null, queued: 0, cached: 0 };

  function engine() {
    var e = UI.stage && UI.stage.engine;
    try { return e && e.hasSource() && !e.isLost() ? e : null; } catch (err) { return null; }
  }

  function held() { for (var k in holds) return true; return false; }

  // What a canvas should show now: the engine entry and the key of its picture.
  function lookOf(spec) {
    var r = UI.state.lookFor(spec.own !== undefined ? { own: spec.own } : { film: spec.film });
    if (!r) return null;
    var p = {};
    for (var k in r.params) if (k !== 'grain' && k !== 'grainSize') p[k] = r.params[k];
    if (spec.film === UI.NONE) {
      return { entry: { film: r.film, paper: r.paper, params: p, strength: 0 }, radius: p.halationRadius, key: UI.state.frameId + '|' + UI.NONE };
    }
    return {
      entry: { film: r.film, paper: r.paper, params: p },
      radius: p.halationRadius,
      key: UI.state.frameId + '|' + r.film.id + '|' + (r.paper ? r.paper.id : '') + '|' + JSON.stringify(p)
    };
  }

  function put(w, key, img) {
    try {
      if (!w.ctx) w.ctx = w.canvas.getContext('2d');
      w.ctx.putImageData(img, 0, 0);
      w.key = key;
      w.canvas.classList.add('is-in');
    } catch (e) { /* a canvas that went away */ }
  }

  function remember(key, img) {
    cache.delete(key);
    cache.set(key, img);
    while (cache.size > CACHE) cache.delete(cache.keys().next().value);
    stats.cached = cache.size;
  }

  function onScreen(c) {
    if (!c.offsetParent) return false;
    var r = c.getBoundingClientRect();
    return r.right > 0 && r.bottom > 0 && r.left < root.innerWidth && r.top < root.innerHeight;
  }

  // The canvases that still need a render, cached ones served on the way.
  function pending() {
    var out = [];
    for (var i = wants.length - 1; i >= 0; i--) {
      var w = wants[i];
      if (!w.canvas.isConnected) { wants.splice(i, 1); continue; }
      var look = lookOf(w.spec);
      if (!look || look.key === w.key) continue;
      var hit = cache.get(look.key);
      if (hit) { put(w, look.key, hit); continue; }
      out.push({ w: w, look: look });
    }
    return out;
  }

  function sorted(list) {
    var own = UI.toEngine(UI.state.frame).params.halationRadius;
    list.forEach(function (j) { j.seen = onScreen(j.w.canvas) ? 0 : 1; });
    list.sort(function (a, b) {
      return (a.seen - b.seen) || ((a.w.spec.rank || 0) - (b.w.spec.rank || 0)) ||
             ((a.look.radius === own ? 0 : 1) - (b.look.radius === own ? 0 : 1)) ||
             (a.look.radius - b.look.radius);
    });
    return list;
  }

  function render(jobs) {
    var e = engine();
    if (!e || !jobs.length) return;
    var t0 = root.performance.now();
    var out = e.renderThumbs(jobs.map(function (j) { return j.look.entry; }), { size: SIZE });
    stats.last = (root.performance.now() - t0) / jobs.length;
    for (var i = 0; i < jobs.length; i++) {
      if (!out[i]) continue;
      remember(jobs[i].look.key, out[i]);
      // every canvas that waits for this very picture gets it (strip and sheet show the same films)
      for (var k = 0; k < wants.length; k++) {
        var w = wants[k];
        if (w === jobs[i].w || (w.key !== jobs[i].look.key && sameSpec(w.spec, jobs[i].w.spec))) put(w, jobs[i].look.key, out[i]);
      }
    }
  }

  function sameSpec(a, b) { return a.film === b.film && a.own === b.own; }

  function tick() {
    raf = 0;
    if (held() || !engine()) return;
    try {
      var list = pending();
      stats.queued = list.length;
      if (!list.length) return;
      render(sorted(list).slice(0, PER_FRAME));
      stats.queued = Math.max(0, list.length - PER_FRAME);
      if (stats.queued) schedule();
    } catch (e) {
      console.error('[darkslide] thumbnails failed', e);
    }
  }

  function schedule() {
    if (raf || held()) return;
    raf = root.requestAnimationFrame(tick);
  }

  var T = UI.thumbs = {
    stats: stats,

    init: function () {
      UI.on('pointers', function (p) {
        root.clearTimeout(liftTimer);
        if (p.n > 0) T.pause('pointer');
        else liftTimer = root.setTimeout(function () { T.resume('pointer'); }, 120);
      });
      UI.on('drag', function (d) { if (d.on) T.pause('drag'); else T.resume('drag'); });
      UI.on('busy', function (b) { if (b.on) T.pause('busy:' + b.why); else T.resume('busy:' + b.why); });
      UI.on('frame', function () {
        // the stage changes the source an animation frame later: the old pictures stay meanwhile
        cache.clear(); stats.cached = 0;
        T.pause('frame');
        root.clearTimeout(frameTimer);
        frameTimer = root.setTimeout(function () { T.resume('frame'); }, 250);
      });
      UI.on('look', schedule);
      UI.on('own', schedule);
      UI.on('commit', schedule);
      UI.on('history', schedule);
      UI.on('engine', function (e) { if (e && e.kind !== 'lost') schedule(); });
      doc.addEventListener('visibilitychange', function () {
        if (doc.hidden) T.pause('page'); else T.resume('page');
      });
      // a pane loaded in the background: no animation frame comes, so the pictures are drawn at once
      UI.on('ready', function () { if (doc.hidden) T.flush(); else schedule(); });
    },

    want: function (canvas, spec) {
      if (!canvas || !spec) return;
      for (var i = 0; i < wants.length; i++) {
        if (wants[i].canvas === canvas) { wants[i].spec = spec; schedule(); return; }
      }
      var w = { canvas: canvas, spec: spec, ctx: null, key: null };
      wants.push(w);
      // a picture that is in the cache already shows without waiting for a frame
      try {
        var look = lookOf(spec), hit = look && cache.get(look.key);
        if (hit) put(w, look.key, hit);
      } catch (e) { /* the queue will try again */ }
      schedule();
    },

    stale: function () { schedule(); },

    pause: function (why) { holds[why || 'x'] = true; },

    resume: function (why) {
      delete holds[why || 'x'];
      schedule();
    },

    flush: function () {
      try { if (engine()) render(sorted(pending())); }
      catch (e) { console.error('[darkslide] thumbnails failed', e); }
    }
  };
})(typeof window !== 'undefined' ? window : this);
