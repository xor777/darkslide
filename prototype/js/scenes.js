/*
 * Darkslide / FilmLab — demo scenes.
 *
 * Three pictures painted with the Canvas 2D API so that the editor never opens
 * on an empty shell: a night street, a golden-hour lake and a test target.
 *
 * Every scene is delivered as two layers of the same size:
 *   base      what a correctly exposed photograph would hold, ordinary sRGB,
 *             with NO glow, grain, vignette or lens effects;
 *   emissive  black, except for the light sources themselves (lamp heads, neon
 *             tubes, the sun, glints), painted crisp in their own colour.
 * The film engine converts `emissive` to linear light and multiplies it by
 * `emissiveGain`, so the sources end up many times brighter than paper white
 * and the engine can grow halation and bloom out of them. Anything that looks
 * like a glow in here is light falling on a surface (a wall, wet asphalt,
 * haze in the air), never a lens effect. One soft shape does live in an
 * emissive layer: the sky around the low sun, which is brighter than paper
 * white (the reason is given where it is painted, in paintGolden).
 *
 * Rules this file keeps: one global (window.FilmLab), classic script, no
 * libraries, no images, no web fonts, no ctx.filter, no reading pixels back
 * from the big canvases. All randomness comes from a seeded generator, so a
 * scene is pixel-identical on every run on the same device.
 */
(function () {
  'use strict';

  var FilmLab = window.FilmLab = window.FilmLab || {};

  var TAU = Math.PI * 2;

  // ---------------------------------------------------------------------------
  // Small maths
  // ---------------------------------------------------------------------------

  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  function lerp(a, b, t) { return a + (b - a) * t; }
  function smoothstep(e0, e1, x) {
    var t = clamp((x - e0) / (e1 - e0), 0, 1);
    return t * t * (3 - 2 * t);
  }

  // mulberry32: tiny, fast, good enough for scattering windows and grass.
  function makeRng(seed) {
    var s = seed >>> 0;
    function rng() {
      s = (s + 0x6D2B79F5) >>> 0;
      var t = s;
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    }
    rng.range = function (a, b) { return a + (b - a) * rng(); };
    rng.chance = function (p) { return rng() < p; };
    rng.pick = function (list) { return list[Math.floor(rng() * list.length)]; };
    // Roughly normal, -1..1 with most values near 0 (sum of three uniforms).
    rng.bell = function () { return (rng() + rng() + rng()) * 2 / 3 - 1; };
    // The current internal state. makeRng(rng.state()) continues the same
    // sequence, which is how a part of a picture gets pinned to a seed once
    // it looks right.
    rng.state = function () { return s; };
    return rng;
  }

  // ---------------------------------------------------------------------------
  // Colour helpers. Colours are [r, g, b] in 0..255 (sRGB code values).
  // ---------------------------------------------------------------------------

  function css(c, a) {
    return 'rgba(' + Math.round(clamp(c[0], 0, 255)) + ',' + Math.round(clamp(c[1], 0, 255)) + ',' +
      Math.round(clamp(c[2], 0, 255)) + ',' + (a === undefined ? 1 : +clamp(a, 0, 1).toFixed(4)) + ')';
  }
  function mix(a, b, t) { return [lerp(a[0], b[0], t), lerp(a[1], b[1], t), lerp(a[2], b[2], t)]; }
  function mul(c, k) { return [c[0] * k, c[1] * k, c[2] * k]; }

  // Linear light 0..1 -> sRGB code value 0..255 (used by the target's grey scale).
  function linearToSrgb8(v) {
    v = clamp(v, 0, 1);
    return 255 * (v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055);
  }

  // ---------------------------------------------------------------------------
  // How the film engine reads a scene
  //
  // render() hands the two numbers below to the engine together with the
  // layers. The engine (js/engine.js, sceneLight) takes the base layer for a
  // finished picture: it first undoes the display contrast around mid grey
  // and then adds the emissive layer,
  //
  //   scene light = 0.18 * (linear(base) / 0.18) ^ (1 / UNDO_CONTRAST)
  //                 + linear(emissive) * emissiveGain
  //
  // Mid grey stays where it is, but paper white in the base comes out as
  // scene light 0.71, not 1. Anything brighter has to come from the emissive
  // layer: EXPAND = 0 tells the engine not to guess at clipped highlights,
  // as it does for an ordinary photograph. Two things in this file are built
  // on these numbers: the grey scale and the dots of the test target, and
  // the aureole of the sun.
  // ---------------------------------------------------------------------------

  var UNDO_CONTRAST = 1.25;
  var EXPAND = 0;
  var MID_GREY = 0.18;
  var SCENE_WHITE = MID_GREY * Math.pow(1 / MID_GREY, 1 / UNDO_CONTRAST);   // 0.71

  // The linear value the base layer must hold for the engine to read `light`
  // (the first term above, inverted; it reaches 1 at SCENE_WHITE).
  function baseLinearFor(light) {
    return MID_GREY * Math.pow(light / MID_GREY, UNDO_CONTRAST);
  }

  // ---------------------------------------------------------------------------
  // Canvas helpers
  // ---------------------------------------------------------------------------

  function makeCanvas(w, h) {
    var c = document.createElement('canvas');
    c.width = w;
    c.height = h;
    return c;
  }

  function blackCanvas(w, h) {
    var c = makeCanvas(w, h), g = c.getContext('2d');
    g.fillStyle = '#000';
    g.fillRect(0, 0, w, h);
    return c;
  }

  // Canvases that are needed only while a scene is being painted (stretched
  // texture tiles, the reflection layer, leaf sprites). They are freed
  // together when the painting is done (see defineScene). A canvas of size
  // zero gives its memory back at once; left to the garbage collector, tens
  // of megabytes of dead canvases can linger, which a phone may not forgive.
  var scratch = [];
  function scratchCanvas(w, h) {
    var c = makeCanvas(w, h);
    scratch.push(c);
    return c;
  }
  function freeScratch() {
    while (scratch.length) {
      var c = scratch.pop();
      c.width = c.height = 0;
    }
  }

  function poly(ctx, pts) {
    ctx.beginPath();
    ctx.moveTo(pts[0][0], pts[0][1]);
    for (var i = 1; i < pts.length; i++) ctx.lineTo(pts[i][0], pts[i][1]);
    ctx.closePath();
  }

  function fillPoly(ctx, pts, style) {
    poly(ctx, pts);
    ctx.fillStyle = style;
    ctx.fill();
  }

  function fillEllipse(ctx, cx, cy, rx, ry, style) {
    ctx.beginPath();
    ctx.ellipse(cx, cy, rx, ry, 0, 0, TAU);
    ctx.fillStyle = style;
    ctx.fill();
  }

  function roundRect(ctx, x, y, w, h, r) {
    r = Math.min(r, w / 2, h / 2);
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.lineTo(x + w - r, y);
    ctx.quadraticCurveTo(x + w, y, x + w, y + r);
    ctx.lineTo(x + w, y + h - r);
    ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
    ctx.lineTo(x + r, y + h);
    ctx.quadraticCurveTo(x, y + h, x, y + h - r);
    ctx.lineTo(x, y + r);
    ctx.quadraticCurveTo(x, y, x + r, y);
    ctx.closePath();
  }

  // A soft elliptical blob drawn as a scaled radial gradient. This is how the
  // scenes get soft edges (clouds, light pools, haze, smeared reflections)
  // without ctx.filter, which is slow on phones and missing in older Safari.
  // The stops approximate a bell curve so the blob has no visible rim.
  function softEllipse(ctx, cx, cy, rx, ry, color, alpha) {
    softEllipseWith(ctx, cx, cy, rx, ry, softGradient(ctx, color, alpha));
  }

  // The two halves of softEllipse, for callers that draw many blobs of one
  // colour: the gradient lives in a unit circle, so one gradient serves any
  // number of blobs of any size.
  function softGradient(ctx, color, alpha) {
    var g = ctx.createRadialGradient(0, 0, 0, 0, 0, 1);
    g.addColorStop(0, css(color, alpha));
    g.addColorStop(0.25, css(color, alpha * 0.80));
    g.addColorStop(0.5, css(color, alpha * 0.42));
    g.addColorStop(0.75, css(color, alpha * 0.13));
    g.addColorStop(1, css(color, 0));
    return g;
  }
  function softEllipseWith(ctx, cx, cy, rx, ry, gradient) {
    ctx.save();
    ctx.translate(cx, cy);
    ctx.scale(rx, ry);
    ctx.fillStyle = gradient;
    ctx.fillRect(-1, -1, 2, 2);
    ctx.restore();
  }

  // ---------------------------------------------------------------------------
  // Seeded texture tiles
  //
  // Flat fills are what make canvas art look like vector art, so surfaces get
  // a little tileable value noise on top. Tiles are tiny (128 px), built once
  // per page and shared by all scenes; they are seeded, so sharing them does
  // not make a scene depend on which scene was painted first.
  // ---------------------------------------------------------------------------

  var TILE = 128;

  // Sum of wrapped value-noise octaves. `octaves` is a list of [cells, weight],
  // where cells is the lattice size across the tile (TILE = one value per pixel).
  function buildNoise(seed, octaves) {
    var rng = makeRng(seed), out = new Float32Array(TILE * TILE), total = 0, i;
    for (var o = 0; o < octaves.length; o++) {
      var cells = octaves[o][0], weight = octaves[o][1];
      var lattice = new Float32Array(cells * cells);
      for (i = 0; i < lattice.length; i++) lattice[i] = rng();
      if (cells === TILE) {             // one value per pixel: nothing to interpolate
        for (i = 0; i < out.length; i++) out[i] += lattice[i] * weight;
        total += weight;
        continue;
      }
      var step = cells / TILE;
      for (var y = 0; y < TILE; y++) {
        var fy = y * step, y0 = Math.floor(fy), ty = fy - y0;
        ty = ty * ty * (3 - 2 * ty);
        var ra = (y0 % cells) * cells, rb = ((y0 + 1) % cells) * cells;
        for (var x = 0; x < TILE; x++) {
          var fx = x * step, x0 = Math.floor(fx), tx = fx - x0;
          tx = tx * tx * (3 - 2 * tx);
          var ca = x0 % cells, cb = (x0 + 1) % cells;
          var top = lattice[ra + ca] + (lattice[ra + cb] - lattice[ra + ca]) * tx;
          var bot = lattice[rb + ca] + (lattice[rb + cb] - lattice[rb + ca]) * tx;
          out[y * TILE + x] += (top + (bot - top) * ty) * weight;
        }
      }
      total += weight;
    }
    for (i = 0; i < out.length; i++) out[i] /= total;
    return out;
  }

  var tiles = {};

  // Named tiles:
  //   grain   per-pixel tooth (asphalt, plaster, paper), grey around 50 %
  //   mottle  soft blotches (stains, uneven light, low cloud), grey around 50 %
  //   ripple  alpha mask with holes, used to break reflections into shimmer
  //   fleck   alpha mask of scattered single pixels (about one in seven), for sparkle
  // The grey tiles are neutral under 'overlay' / 'soft-light' compositing.
  function tile(name) {
    if (tiles[name]) return tiles[name];
    var noise, i, v;
    var c = makeCanvas(TILE, TILE), g = c.getContext('2d');
    var img = g.createImageData(TILE, TILE), d = img.data;
    if (name === 'grain') noise = buildNoise(11, [[TILE, 0.6], [TILE / 2, 0.3], [TILE / 8, 0.1]]);
    else if (name === 'mottle') noise = buildNoise(23, [[4, 0.5], [8, 0.28], [16, 0.14], [32, 0.08]]);
    else if (name === 'fleck') noise = buildNoise(53, [[TILE, 1]]);
    else noise = buildNoise(37, [[16, 0.45], [32, 0.35], [64, 0.2]]);
    for (i = 0; i < noise.length; i++) {
      if (name === 'ripple' || name === 'fleck') {
        d[i * 4] = d[i * 4 + 1] = d[i * 4 + 2] = 0;
        d[i * 4 + 3] = 255 * (name === 'ripple' ? smoothstep(0.40, 0.62, noise[i]) : smoothstep(0.84, 0.94, noise[i]));
      } else {
        // Stretch contrast: averaged octaves cluster tightly around 0.5.
        v = 128 + (noise[i] - 0.5) * (name === 'grain' ? 330 : 420);
        d[i * 4] = d[i * 4 + 1] = d[i * 4 + 2] = clamp(v, 0, 255);
        d[i * 4 + 3] = 255;
      }
    }
    g.putImageData(img, 0, 0);
    tiles[name] = c;
    return c;
  }

  // The work behind fillTile and fillTileBands: fills horizontal strips of the
  // rectangle that starts at (x, y) and is w wide with a repeating tile.
  // strips[i] = [top, height, alpha], with top measured down from y.
  function fillTileStrips(ctx, name, x, y, w, strips, mode, scaleX, scaleY) {
    var source = tile(name), rows = 0, i;
    for (i = 0; i < strips.length; i++) rows += strips[i][1];
    // Resampling a pattern for every pixel it covers is the slowest thing the
    // scenes ask of a canvas that is rasterised in software: it costs about
    // twice as much as the blend. So where the stretched tile repeats over
    // the area, it is stretched once into a canvas of its own and that copy
    // is tiled as it is. A copy larger than half the area would cost more
    // than it saves; then the pattern is stretched directly.
    var tw = Math.max(1, Math.round(TILE * scaleX)), th = Math.max(1, Math.round(TILE * scaleY));
    if ((scaleX !== 1 || scaleY !== 1) && 2 * tw * th <= w * rows) {
      var copy = scratchCanvas(tw, th), cc = copy.getContext('2d');
      cc.scale(tw / TILE, th / TILE);
      cc.fillStyle = cc.createPattern(source, 'repeat');   // through a pattern, so that the copy wraps without a seam too
      cc.fillRect(0, 0, TILE, TILE);
      source = copy;
      scaleX = scaleY = 1;
    }
    ctx.save();
    ctx.globalCompositeOperation = mode;
    ctx.translate(x, y);
    ctx.scale(scaleX, scaleY);
    ctx.fillStyle = ctx.createPattern(source, 'repeat');
    for (i = 0; i < strips.length; i++) {
      ctx.globalAlpha = strips[i][2];
      ctx.fillRect(0, strips[i][0] / scaleY, w / scaleX, strips[i][1] / scaleY);
    }
    ctx.restore();
  }

  // Fill a rectangle with a repeating tile. scaleX / scaleY stretch the tile
  // (stretching it sideways is what turns blotches into water ripples).
  function fillTile(ctx, name, x, y, w, h, alpha, mode, scaleX, scaleY) {
    scaleX = scaleX || 1;
    fillTileStrips(ctx, name, x, y, w, [[0, h, alpha]], mode || 'overlay', scaleX, scaleY || scaleX);
  }

  // The same tile at several scales, cross-faded from the top to the bottom of
  // a full-width strip (y0 .. y0 + h). Canvas patterns cannot be drawn in
  // perspective, so this is how a road or a lake gets a texture that is fine
  // in the distance and coarse near the camera; hard bands would show as
  // seams. positions[i] (0 = top, 1 = bottom) is where scales[i] = [sx, sy]
  // is at full strength; the first position must be 0 and the last 1.
  //
  // A canvas cannot fade a pattern with a gradient in one step. So the mix is
  // built on a canvas of its own, where each scale is added in strips whose
  // opacity follows its fade (FADE_STEPS strips to fade in, as many to fade
  // out), and the finished mix is blended into the picture in one go. Two
  // scales that share a fade use the same strips, so their weights add up to
  // one in every row; a step of a few percent between neighbouring strips of
  // a faint texture cannot be seen. Adding is the cheapest thing a canvas
  // does, and blend modes like 'overlay', which make a graphics chip read
  // the picture back, are then needed once and not once per strip.
  var FADE_STEPS = 24;
  function fillTileBands(ctx, name, w, y0, h, alpha, mode, scales, positions) {
    var mix = scratchCanvas(w, h), mc = mix.getContext('2d');
    // Adds the strips between the positions pa and pb, with the opacity going from a0 to a1.
    function fade(strips, pa, pb, a0, a1) {
      for (var s = 0; s < FADE_STEPS; s++) {
        var top = Math.round(lerp(pa, pb, s / FADE_STEPS) * h), bottom = Math.round(lerp(pa, pb, (s + 1) / FADE_STEPS) * h);
        if (bottom > top) strips.push([top, bottom - top, lerp(a0, a1, (s + 0.5) / FADE_STEPS)]);
      }
    }
    for (var j = 0; j < scales.length; j++) {
      var strips = [];
      if (j > 0) fade(strips, positions[j - 1], positions[j], 0, 1);
      if (j < scales.length - 1) fade(strips, positions[j], positions[j + 1], 1, 0);
      fillTileStrips(mc, name, 0, 0, w, strips, 'lighter', scales[j][0], scales[j][1]);
    }
    ctx.save();
    ctx.globalAlpha = alpha;
    ctx.globalCompositeOperation = mode;
    ctx.drawImage(mix, 0, y0);
    ctx.restore();
  }

  // ---------------------------------------------------------------------------
  // Scene 1. Night street after rain (1200 x 1600) — the showcase for halation
  // ---------------------------------------------------------------------------

  // Single-stroke letters for neon tubes, drawn into the current path inside
  // the box (x, y, w, h). Real neon is one bent tube, so a stroke font looks
  // more like the real thing than outlined text, and it needs no web font.
  // Only the glyphs the signs use are defined.
  function neonGlyph(ctx, ch, x, y, w, h) {
    function M(u, v) { ctx.moveTo(x + u * w, y + v * h); }
    function L(u, v) { ctx.lineTo(x + u * w, y + v * h); }
    function C(a, b, c, d, u, v) {
      ctx.bezierCurveTo(x + a * w, y + b * h, x + c * w, y + d * h, x + u * w, y + v * h);
    }
    switch (ch) {
      case 'К': M(0, 0); L(0, 1); M(1, 0); L(0.1, 0.5); L(1, 1); break;
      case 'И': M(0, 0); L(0, 1); L(1, 0); L(1, 1); break;
      case 'Н': M(0, 0); L(0, 1); M(1, 0); L(1, 1); M(0, 0.5); L(1, 0.5); break;
      case 'О': M(1, 0.5); ctx.ellipse(x + 0.5 * w, y + 0.5 * h, 0.5 * w, 0.5 * h, 0, 0, TAU); break;
      case 'Ф': M(1, 0.5); ctx.ellipse(x + 0.5 * w, y + 0.5 * h, 0.5 * w, 0.3 * h, 0, 0, TAU);
        M(0.5, 0); L(0.5, 1); break;
      case 'Т': M(0, 0); L(1, 0); M(0.5, 0); L(0.5, 1); break;
      case '2': M(0.04, 0.27); C(0.04, -0.09, 0.96, -0.09, 0.96, 0.29);
        C(0.96, 0.56, 0.3, 0.7, 0.02, 1); L(1, 1); break;
      case '4': M(0.74, 1); L(0.74, 0); L(0, 0.68); L(1, 0.68); break;
    }
  }

  function paintNight(W, H) {
    var rng = makeRng(0x4E494748);
    // Each part of the picture restarts the generator from its own seed
    // (see the reseed() calls), so tuning one part does not reshuffle the rest.
    function reseed(seed) { rng = makeRng(seed); }
    var base = makeCanvas(W, H), emissive = blackCanvas(W, H);
    var b = base.getContext('2d'), e = emissive.getContext('2d');
    var k = W / 1200;                 // the scene was designed at 1200 x 1600
    var g, i;

    // --- Camera -------------------------------------------------------------
    // A pinhole camera at chest height looking down the street. Everything is
    // placed in metres (X to the right, Y up, Z away from the camera) and
    // projected, which is what keeps lamps, windows and reflections consistent.
    var F = 1400 * k;                 // focal length in pixels (about a 28 mm lens)
    var EYE = 1.25;                   // camera height: low, so the wet road fills the frame
    var VX = 0.57 * W, VY = 0.47 * H; // vanishing point, slightly right of centre
    function sx(X, Z) { return VX + F * X / Z; }
    function sy(Y, Z) { return VY - F * (Y - EYE) / Z; }
    function gy(Z) { return sy(0, Z); }

    var LEFT = -7.5, RIGHT = 6.5;     // facade planes
    var CURB_L = -5.0, CURB_R = 4.2;  // kerbs
    var NEAR = 1.6;                   // nearest ground distance we ever project
    var WHITE = [255, 255, 255];
    var HAZE = [54, 45, 72];          // what distant things fade into (damp air lit by the city)
    function fog(z) { return 1 - Math.exp(-z / 120); }

    // Every light that should leave a streak on the wet road: world position,
    // half-width in pixels, colour, streak strength a, emissive glint strength e.
    var lights = [];

    function wallQuad(ctx, X, za, zb, ya, yb, style) {
      fillPoly(ctx, [[sx(X, za), sy(yb, za)], [sx(X, zb), sy(yb, zb)],
        [sx(X, zb), sy(ya, zb)], [sx(X, za), sy(ya, za)]], style);
    }
    function groundQuad(ctx, Xa, Xb, za, zb, style) {
      fillPoly(ctx, [[sx(Xa, zb), gy(zb)], [sx(Xb, zb), gy(zb)],
        [sx(Xb, za), gy(za)], [sx(Xa, za), gy(za)]], style);
    }

    // --- Sky ----------------------------------------------------------------
    g = b.createLinearGradient(0, 0, 0, VY);
    g.addColorStop(0, '#050917');
    g.addColorStop(0.5, '#0b1530');
    g.addColorStop(0.85, '#1a2046');
    g.addColorStop(1, '#2a2648');
    b.fillStyle = g;
    b.fillRect(0, 0, W, VY + 1);
    // The city lights the damp air from below: a faint warm glow at the horizon.
    softEllipse(b, VX, VY + 10 * k, 640 * k, 310 * k, [255, 148, 92], 0.30);
    softEllipse(b, VX, VY, 300 * k, 120 * k, [255, 178, 122], 0.22);
    // Low cloud, barely there, so the sky is not a clean gradient.
    fillTile(b, 'mottle', 0, 0, W, VY, 0.55, 'overlay', 7 * k, 3.2 * k);

    // --- Far skyline (third depth layer) --------------------------------------
    for (i = 0; i < 18; i++) {
      var tz = rng.range(330, 560), tX = rng.range(-170, 150), tw = rng.range(14, 36), th = rng.range(26, 100);
      if (i === 0) { tz = 430; tX = -4; tw = 19; th = 122; }   // the tower that closes the street
      var tx0 = sx(tX, tz), tx1 = sx(tX + tw, tz), ty0 = sy(th, tz);
      g = b.createLinearGradient(0, ty0, 0, VY);
      g.addColorStop(0, '#22233f');
      g.addColorStop(1, '#5b4860');
      b.fillStyle = g;
      b.fillRect(tx0, ty0, tx1 - tx0, VY - ty0 + 1);
      b.fillStyle = 'rgba(255,208,150,0.40)';
      var tCols = Math.floor((tx1 - tx0) / (6 * k)), tRows = Math.floor((VY - ty0) / (8 * k));
      for (var tr = 0; tr < tRows; tr++) {
        for (var tc = 0; tc < tCols; tc++) {
          if (rng.chance(0.12)) b.fillRect(tx0 + (tc + 0.3) * 6 * k, ty0 + (tr + 0.4) * 8 * k, 2.2 * k, 2.6 * k);
        }
      }
      if (i === 0) {   // aircraft warning light
        fillEllipse(b, (tx0 + tx1) / 2, ty0 - 3 * k, 2.4 * k, 2.4 * k, '#ff5a40');
        fillEllipse(e, (tx0 + tx1) / 2, ty0 - 3 * k, 2 * k, 2 * k, '#ff3a26');
      }
    }

    // --- Ground base (details and reflections come after the buildings) -----
    g = b.createLinearGradient(0, VY, 0, H);
    g.addColorStop(0, '#5d4b66');      // at grazing angles the wet road mirrors the bright haze
    g.addColorStop(0.035, '#3a3454');
    g.addColorStop(0.16, '#1c1f36');
    g.addColorStop(0.5, '#10131f');
    g.addColorStop(1, '#0a0c14');
    b.fillStyle = g;
    b.fillRect(0, VY, W, H - VY);

    // --- Street rows (first and second depth layers) --------------------------
    reseed(0x6E6624CF);
    var WALLS = [[38, 38, 56], [54, 41, 44], [44, 46, 58], [60, 49, 44], [40, 44, 52]];
    var WARM = [[255, 190, 110], [255, 206, 140], [255, 176, 96], [255, 222, 170]];
    var COOL = [[170, 205, 255], [190, 255, 235], [204, 222, 255]];
    var SHOP = [[255, 214, 160], [255, 192, 122], [206, 232, 255], [255, 236, 200]];
    var FASCIA = [[255, 60, 70], [255, 80, 170], [70, 225, 255], [255, 200, 80], [120, 255, 170]];

    function makeBuilding(z0, z1, h, col, lit, shop, wash) {
      return { z0: z0, z1: z1, h: h, col: col || rng.pick(WALLS), lit: lit === undefined ? rng.range(0.07, 0.34) : lit,
        shop: shop === undefined ? rng.range(0.25, 0.75) : shop, wash: wash };
    }
    // The first three buildings of each row are placed by hand (they carry the
    // neon signs); the rest are generated. Z 51..62 is a cross street.
    function makeRow(first, hMin, hMax) {
      var row = first.slice(), z = 62;
      while (z < 240) {
        var len = rng.range(12, 22) + z * 0.06;
        row.push(makeBuilding(z, z + len, rng.range(hMin, hMax)));
        z += len;
      }
      return row;
    }
    var leftRow = makeRow([
      makeBuilding(9, 25, 17, WALLS[1], 0.20, 0.85, { z: 17.5, y: 6.6, rx: 210, ry: 330, col: [255, 40, 70], a: 0.20 }),
      makeBuilding(25, 39, 13, WALLS[0], 0.30, 0.6, { z: 37, y: 5.1, rx: 70, ry: 90, col: [70, 255, 150], a: 0.16 }),
      makeBuilding(39, 51, 15.5, WALLS[3], 0.16, 1.0)
    ], 11, 20);
    var rightRow = makeRow([
      makeBuilding(10, 29, 23, WALLS[2], 0.18, 0.7, { z: 22, y: 6.2, rx: 200, ry: 300, col: [50, 220, 255], a: 0.13 }),
      makeBuilding(29, 42, 27, WALLS[4], 0.26, 0.5),
      makeBuilding(42, 51, 16, WALLS[1], 0.22, 0.9)
    ], 14, 28);

    // The dressing of the ground floors (goods, doors, shutters, lettering)
    // has its own generator, so that adding a detail there does not reshuffle
    // which windows are lit.
    var dress = makeRng(0x53484F50);

    // One thing on display right behind the glass. It faces the camera, like
    // the walker, and needs no perspective of its own. x, y: where it stands
    // on screen; s: pixels per metre at that depth.
    function displayItem(kind, x, y, s, style) {
      function at(u, v) { return [x + u * s, y - v * s]; }
      var n;
      if (kind === 'mannequin') {
        fillPoly(b, [at(-0.09, 0), at(0.09, 0), at(0.15, 0.86), at(0.11, 1.08), at(0.21, 1.40), at(0.06, 1.47),
          at(-0.06, 1.47), at(-0.21, 1.40), at(-0.11, 1.08), at(-0.15, 0.86)], style);
        fillEllipse(b, x, y - 1.61 * s, 0.085 * s, 0.11 * s, style);
      } else if (kind === 'plant') {
        fillPoly(b, [at(-0.12, 0), at(0.12, 0), at(0.17, 0.32), at(-0.17, 0.32)], style);          // the pot
        b.fillStyle = style;
        for (n = 0; n < 9; n++) {                          // long leaves fanning out of it
          var lean = dress.range(-1.15, 1.15), reach = dress.range(0.26, 0.5);
          b.beginPath();
          b.ellipse(x + Math.sin(lean) * reach * s, y - (0.3 + Math.cos(lean) * reach) * s, 0.055 * s, reach * s, lean, 0, TAU);
          b.fill();
        }
      } else {                                           // a stack of boxes, each a little off the one below
        var top = 0;
        for (n = 0; n < 3; n++) {
          var half = dress.range(0.17, 0.33) * (1 - n * 0.18), tall = dress.range(0.22, 0.4), off = dress.range(-0.07, 0.07);
          fillPoly(b, [at(off - half, top), at(off + half, top), at(off + half, top + tall), at(off - half, top + tall)], style);
          top += tall;
        }
      }
    }

    // What is behind the glass of a lit shop that is close enough to look
    // into. Two depths, as in a real window at night: pale shelves with goods
    // at the back of the room, and dark silhouettes right behind the glass.
    // Then the frame, which has to hide the lamp row on the emissive layer too.
    function dressShop(X, sa, sb, shopCol) {
      var pale = css(mul(shopCol, 0.62)), n;
      function frame(za, zb, ya, yb, alpha) {
        wallQuad(b, X, za, zb, ya, yb, 'rgba(12,12,20,' + alpha + ')');
        wallQuad(e, X, za, zb, ya, yb, '#000');
      }
      // Some shops have a glass door at one end; its opening runs down to the pavement.
      var doorAt = dress.chance(0.6) ? (dress.chance(0.5) ? sa : sb - 1.0) : null;
      var wa = doorAt === sa ? sa + 1.0 : sa, wb = doorAt !== null && doorAt !== sa ? sb - 1.0 : sb;   // the display window
      if (doorAt !== null) wallQuad(b, X, doorAt, doorAt + 1.0, 0.06, 0.95, css(mul(shopCol, 0.7)));

      // Back of the room: shelves on three levels with rows of small goods.
      var shelfA = lerp(wa, wb, dress.range(0.04, 0.3)), shelfB = lerp(wa, wb, dress.range(0.62, 0.96));
      for (var level = 0; level < 3; level++) {
        var ys = 1.14 + level * 0.46, gz = shelfA + 0.05;
        wallQuad(b, X, shelfA, shelfB, ys - 0.035, ys, pale);
        while (gz < shelfB - 0.22) {
          var gw = dress.range(0.08, 0.26), gh = dress.range(0.12, 0.34);
          if (dress.chance(0.8)) wallQuad(b, X, gz, gz + gw, ys, ys + gh, pale);
          gz += gw + dress.range(0.03, 0.12);
        }
      }

      // Front of the window: one to three things on display, kept inside the opening.
      b.save();
      poly(b, [[sx(X, wa), sy(3.3, wa)], [sx(X, wb), sy(3.3, wb)], [sx(X, wb), sy(0.45, wb)], [sx(X, wa), sy(0.45, wa)]]);
      b.clip();
      var theme = dress.pick([['mannequin', 'mannequin', 'boxes'], ['plant', 'plant', 'boxes'], ['boxes', 'plant', 'mannequin']]);
      var count = 1 + Math.floor(dress() * 3);
      for (n = 0; n < count; n++) {
        var iz = lerp(wa, wb, (n + dress.range(0.3, 0.7)) / count);
        // Lit by the shop's own lamps, so they are dark against the room but not black.
        displayItem(theme[n], sx(X, iz), sy(0.5, iz), F / iz * dress.range(0.85, 1.1), css(mul(shopCol, dress.range(0.2, 0.36))));
      }
      b.restore();

      // Frame: transom, a mullion in a wide window, and the door with its stile, bottom rail and handle.
      frame(sa, sb, 2.42, 2.5, 0.6);
      if (wb - wa > 2.3) frame((wa + wb) / 2 - 0.05, (wa + wb) / 2 + 0.05, 0.45, 3.3, 0.8);
      if (doorAt !== null) {
        var stile = doorAt === sa ? wa : wb, handle = doorAt === sa ? wa - 0.2 : wb + 0.16;
        frame(stile - 0.05, stile + 0.05, 0.06, 3.3, 0.8);
        frame(doorAt, doorAt + 1.0, 0.06, 0.24, 0.7);
        frame(handle, handle + 0.04, 0.95, 1.4, 0.8);
      }
    }

    // A shop that is shut for the night: a roller shutter, or dark glass that
    // mirrors a little of the street.
    function closedShop(X, sa, sb, hz) {
      var n;
      if (dress.chance(0.5)) {
        wallQuad(b, X, sa, sb, 0.45, 3.3, css(mix([30, 32, 46], HAZE, hz)));
        for (n = 0; n < 24; n++) {                         // slats: fine lines running with the street
          wallQuad(b, X, sa, sb, 0.5 + n * 0.115, 0.52 + n * 0.115, 'rgba(160,168,200,0.10)');
        }
        wallQuad(b, X, sa, sb, 0.45, 0.6, 'rgba(6,7,12,0.5)');                           // bottom bar
        wallQuad(b, X, sa, sb, 3.08, 3.3, 'rgba(6,7,12,0.45)');                          // shutter box
      } else {
        var q = [[sx(X, sa), sy(3.3, sa)], [sx(X, sb), sy(3.3, sb)], [sx(X, sb), sy(0.45, sb)], [sx(X, sa), sy(0.45, sa)]];
        b.save();
        poly(b, q);
        b.clip();
        b.globalCompositeOperation = 'screen';
        for (n = 0; n < 3; n++) {                          // smears of the lights across the street
          var rz = lerp(sa, sb, dress.range(0.1, 0.9)), ry = dress.range(1.2, 2.9);
          softEllipse(b, sx(X, rz), sy(ry, rz), F / rz * dress.range(0.15, 0.4), F / rz * dress.range(0.3, 0.8),
            dress.pick([[255, 170, 110], [255, 90, 110], [120, 200, 255]]), 0.13 * (1 - hz));
        }
        b.restore();
        wallQuad(b, X, (sa + sb) / 2 - 0.05, (sa + sb) / 2 + 0.05, 0.45, 3.3, 'rgba(40,42,60,0.55)');
        wallQuad(b, X, sa, sb, 2.42, 2.5, 'rgba(40,42,60,0.45)');
      }
    }

    // A lit sign board over a shop. Lettering this small cannot be read, so
    // it is drawn as greeking: blocks with the rhythm of words (a tall first
    // letter, shorter ones after it, a gap between words).
    function fasciaSign(X, za, zb, col, hz, near) {
      var fade = 1 - hz * 0.5;
      var lit = css(mix(mix(col, WHITE, 0.25), HAZE, hz * 0.5)), glow = css(mul(col, 0.5 * fade));
      if (!near) {                                         // far away it is a bar of colour
        wallQuad(b, X, za, zb, 3.5, 3.92, lit);
        wallQuad(e, X, za, zb, 3.58, 3.84, glow);
        return;
      }
      var letters = [], z = za + dress.range(0.25, 0.6), first = true;
      while (z < zb - 0.35) {
        if (!first && dress.chance(0.16)) {                // a space; the next word starts with a capital
          z += 0.24;
          first = true;
          continue;
        }
        var lw = dress.range(0.12, 0.2);
        letters.push([z, z + lw, first || dress.chance(0.22) ? 0.25 : 0.17]);
        z += lw + 0.06;
        first = false;
      }
      // Either a light box with dark letters, or lit letters on a dark board.
      var boxed = dress.chance(0.5);
      wallQuad(b, X, za - 0.05, zb + 0.05, 3.45, 3.97, css(mix([16, 15, 24], HAZE, hz)));                 // casing
      wallQuad(b, X, za, zb, 3.5, 3.92, boxed ? lit : css(mix(mul(col, 0.17), HAZE, hz * 0.5)));
      if (boxed) wallQuad(e, X, za, zb, 3.58, 3.84, glow);
      var ink = boxed ? css(mix(mul(col, 0.2), HAZE, hz * 0.5)) : css(mix(mix(col, WHITE, 0.5), HAZE, hz * 0.4));
      for (var n = 0; n < letters.length; n++) {
        wallQuad(b, X, letters[n][0], letters[n][1], 3.585, 3.585 + letters[n][2], ink);
        wallQuad(e, X, letters[n][0], letters[n][1], 3.585, 3.585 + letters[n][2], boxed ? '#000' : css(mul(col, 0.6 * fade)));
      }
    }

    function drawBuilding(bd, X, side) {
      var z0 = bd.z0, z1 = bd.z1, h = bd.h, zm = (z0 + z1) / 2, hz = fog(zm), c, f;

      // End wall facing the camera: shows above lower neighbours and across
      // the cross street. It gets no street light, so it stays dark.
      var ex = sx(X, z0), ex2 = sx(X + side * 16, z0);
      g = b.createLinearGradient(0, sy(h, z0), 0, gy(z0));
      g.addColorStop(0, css(mix(mul(bd.col, 0.40), HAZE, fog(z0))));
      g.addColorStop(1, css(mix(mul(bd.col, 0.85), HAZE, fog(z0))));
      b.fillStyle = g;
      b.fillRect(Math.min(ex, ex2), sy(h, z0), Math.abs(ex2 - ex), gy(z0) - sy(h, z0));
      if (z0 > 20 && z0 < 100) {   // a few windows, so the end wall is not a blank slab
        var es = F / z0;
        for (f = 0; f < Math.floor((h - 5.0) / 3.1); f++) {
          for (c = 0; c < 3; c++) {
            var eu = rng(), wx = sx(X + side * (2.6 + c * 4.4), z0);
            b.fillStyle = eu < 0.14 ? css(mix(mul(WARM[c], 0.62), HAZE, fog(z0) * 0.5))
              : css(mix(mul(bd.col, 0.28), HAZE, fog(z0)));
            b.fillRect(side < 0 ? wx - 1.2 * es : wx, sy(5.3 + f * 3.1 + 1.75, z0), 1.2 * es, 1.75 * es);
          }
        }
      }

      // Street facade. Lamps and shop windows light the lower storeys; the
      // upper ones sink into the blue of the night sky.
      var face = [[sx(X, z0), sy(h, z0)], [sx(X, z1), sy(h, z1)], [sx(X, z1), gy(z1)], [sx(X, z0), gy(z0)]];
      // The gradient is tied to real heights (13 m and up is dark) at the
      // depth of the part of the facade that is actually in the frame.
      var zr = Math.max(zm, side < 0 ? 19 : 22);
      var dark = mix(mix(mul(bd.col, 0.36), [8, 14, 38], 0.4), HAZE, hz);
      var lit = mix([bd.col[0] * 1.7 + 18, bd.col[1] * 1.35 + 6, bd.col[2] * 1.05], HAZE, hz);
      g = b.createLinearGradient(0, sy(13, zr), 0, gy(zr));
      g.addColorStop(0, css(dark));
      g.addColorStop(0.5, css(mix(dark, lit, 0.3)));
      g.addColorStop(0.8, css(mix(dark, lit, 0.72)));
      g.addColorStop(1, css(lit));
      fillPoly(b, face, g);
      if (bd.wash) {   // coloured light from a neon sign falling on the wall
        b.save();
        poly(b, face);
        b.clip();
        b.globalCompositeOperation = 'screen';
        softEllipse(b, sx(X, bd.wash.z), sy(bd.wash.y, bd.wash.z), bd.wash.rx * k, bd.wash.ry * k, bd.wash.col, bd.wash.a);
        b.restore();
      }
      wallQuad(b, X, z0, z1, h - 0.45, h, css(mix(mul(bd.col, 0.62), HAZE, hz)));       // cornice
      wallQuad(b, X, z0, z1, 3.95, 4.35, css(mix(mul(bd.col, 0.75), HAZE, hz)));        // band over the shops
      wallQuad(b, X, z0, z0 + Math.min(0.35, (z1 - z0) * 0.03), 0, h, 'rgba(6,8,16,0.45)');   // party wall / drainpipe
      // Surface relief on the nearest buildings, where it is large enough to
      // read: brick courses on the left, joints between concrete panels on the
      // right. Fine converging lines are a strong cue of a real wall.
      var yy, zj;
      if (zm < 34 && side < 0) {
        for (yy = 4.55; yy < h - 0.6; yy += 0.36) wallQuad(b, X, z0, z1, yy, yy + 0.05, 'rgba(8,4,10,0.13)');
      } else if (zm < 40) {
        for (zj = z0 + (z1 - z0) / Math.round((z1 - z0) / 2.7); zj < z1 - 0.5; zj += (z1 - z0) / Math.round((z1 - z0) / 2.7)) {
          wallQuad(b, X, zj - 0.035, zj + 0.035, 4.35, h, 'rgba(6,8,16,0.22)');
        }
      }
      var detailed = zm < 95;   // near buildings get ledges and sills; far ones are too small to show them
      var near = zm < 60;       // nearer still: one can look into the shops and make out lettering

      // Upper windows
      var floors = Math.floor((h - 5.0) / 3.1), bays = Math.max(1, Math.round((z1 - z0) / 2.7));
      var bw = (z1 - z0) / bays;
      for (f = 0; f < floors; f++) {
        var y0 = 5.3 + f * 3.1, y1 = y0 + 1.75;
        if (detailed) wallQuad(b, X, z0, z1, y0 - 0.62, y0 - 0.5, 'rgba(255,226,206,0.07)');   // string course
        for (c = 0; c < bays; c++) {
          var za = z0 + (c + 0.26) * bw, zb = z0 + (c + 0.74) * bw;
          var u = rng(), tone = rng(), bright = rng.range(0.4, 1);
          var xa = sx(X, za), xb = sx(X, zb);
          if (Math.max(xa, xb) < -4 || Math.min(xa, xb) > W + 4) continue;
          var q = [[xa, sy(y1, za)], [xb, sy(y1, zb)], [xb, sy(y0, zb)], [xa, sy(y0, za)]];
          if (detailed) {    // sill: a thin ledge that catches the street light
            wallQuad(b, X, za - bw * 0.05, zb + bw * 0.05, y0 - 0.16, y0, 'rgba(255,226,206,0.10)');
          }
          if (u < bd.lit) {
            var wc = tone < 0.74 ? WARM[Math.floor(tone / 0.74 * WARM.length)]
              : COOL[Math.floor((tone - 0.74) / 0.26 * COOL.length)];
            fillPoly(b, q, css(mix(mul(wc, 0.28 + 0.52 * bright), HAZE, hz * 0.55)));
            if (zm < 70) {   // curtains and furniture: the lower part of a lit window is darker
              fillPoly(b, [[xa, sy(y0 + 0.7, za)], [xb, sy(y0 + 0.7, zb)], q[2], q[3]], 'rgba(46,18,10,0.34)');
            }
            // Only the brightest windows go to the emissive layer, gently, and
            // only their upper part (where the lamp is), so the frame stays.
            if (bright > 0.7) {
              fillPoly(e, [[xa, sy(y1 - 0.12, za)], [xb, sy(y1 - 0.12, zb)], [xb, sy(y0 + 0.75, zb)], [xa, sy(y0 + 0.75, za)]],
                css(mul(wc, 0.22 * bright * (1 - hz * 0.5))));
            }
          } else {
            // Dark glass mirrors the sky; a few panes catch more of the glow.
            fillPoly(b, q, css(mix(mix(mul(bd.col, 0.5), [14, 22, 50], 0.6 + 0.3 * (bright - 0.4)), HAZE, hz)));
          }
          if (zm < 45) {     // glazing bar
            var zc = (za + zb) / 2;
            wallQuad(b, X, zc - 0.03, zc + 0.03, y0, y1, 'rgba(10,10,18,0.55)');
          }
        }
      }

      // Ground floor: shop windows, some lit, with a lit fascia sign over a few.
      var shops = Math.max(1, Math.round((z1 - z0) / 4.4)), sw = (z1 - z0) / shops;
      for (c = 0; c < shops; c++) {
        var sa = z0 + (c + 0.08) * sw, sb = z0 + (c + 0.92) * sw;
        var su = rng(), st = rng(), sbr = rng.range(0.55, 1), sf = rng(), sfc = rng();
        var pa = sx(X, sa), pb = sx(X, sb);
        if (Math.max(pa, pb) < -4 || Math.min(pa, pb) > W + 4) continue;
        if (su < bd.shop) {
          var sc = SHOP[Math.floor(st * SHOP.length)];
          var shopCol = mix(mul(sc, sbr), HAZE, hz * 0.5);
          wallQuad(b, X, sa, sb, 0.45, 3.3, css(mul(shopCol, 0.82)));
          wallQuad(b, X, sa, sb, 2.3, 3.3, css(shopCol));                       // brightest under the ceiling lamps
          // Low wall under the display. Its top is kept away from camera height
          // (1.25 m): anything at eye level projects onto the horizon and would
          // draw one dead-straight line across every shop window.
          wallQuad(b, X, sa, sb, 0.45, 0.95, css(mul(shopCol, 0.6)));
          wallQuad(e, X, sa, sb, 2.8, 3.2, css(mul(sc, 0.24 * sbr * (1 - hz * 0.5))));   // the lamp row itself
          if (near) dressShop(X, sa, sb, shopCol);
          if (zm < 150) {
            lights.push({ X: X - side * 0.2, Y: 2.2, Z: (sa + sb) / 2, w: Math.abs(pb - pa) * 0.5 + 3 * k,
              col: sc, a: 0.30 * sbr * (1 - hz * 0.6), e: 0 });
          }
          if (sf < 0.55) fasciaSign(X, sa + sw * 0.1, sb - sw * 0.1, FASCIA[Math.floor(sfc * FASCIA.length)], hz, near);
        } else {
          wallQuad(b, X, sa, sb, 0.45, 3.3, css(mix([17, 19, 32], HAZE, hz)));
          if (near) closedShop(X, sa, sb, hz);
        }
      }
    }

    for (i = leftRow.length - 1; i >= 0; i--) drawBuilding(leftRow[i], LEFT, -1);
    for (i = rightRow.length - 1; i >= 0; i--) drawBuilding(rightRow[i], RIGHT, 1);

    // Mottle and tooth over everything painted so far: plaster is never flat.
    fillTile(b, 'mottle', 0, 0, W, H, 0.30, 'overlay', 3.1 * k, 4.3 * k);
    fillTile(b, 'grain', 0, 0, W, VY + 80 * k, 0.16, 'overlay', 1.5 * k);

    // --- Things standing in the street (data first, drawing later) ------------
    // They are declared before the road is finished because each of them
    // leaves a reflection on the wet asphalt, and the reflections must be
    // painted before the objects that stand in front of them.
    reseed(0x8642413E);
    var LAMP = [255, 200, 132];
    var lamps = [], cars, signals, signs, smallSigns = [];
    for (i = 0; i < 14; i++) {
      var lz = 19 + i * 14 + (i > 8 ? (i - 8) * 7 : 0), ls = i % 2 ? 1 : -1;
      var lp = ls < 0 ? CURB_L - 0.3 : CURB_R + 0.3;
      lamps.push({ side: ls, Z: lz, Xp: lp, Xh: lp - ls * 1.7 });
      lights.push({ X: lp - ls * 1.7, Y: 8.0, Z: lz, w: Math.max(3 * k, F * 0.5 / lz), col: [255, 178, 100],
        a: 0.8 * (1 - fog(lz) * 0.5), e: 0.26 });
    }
    // Three body styles, so that the cars are not one box repeated. Metres:
    //   w, h, len   overall width, height and length
    //   belt        height of the waistline, where the glass begins
    //   roof        width of the roof as a share of w (the sides lean in above the waist)
    //   cabin       where the glass starts, reaches the roof, leaves it and ends, as shares of len from the tail
    //   lamp        a tail-light: distance of its centre from the car's axis, height of its centre, width, height
    var CAR_KINDS = {
      sedan: { w: 1.80, h: 1.43, len: 4.6, belt: 0.93, roof: 0.74, cabin: [0.16, 0.30, 0.62, 0.80], lamp: [0.62, 0.84, 0.44, 0.13] },
      hatch: { w: 1.72, h: 1.50, len: 3.9, belt: 0.99, roof: 0.80, cabin: [0.02, 0.10, 0.62, 0.80], lamp: [0.68, 1.03, 0.20, 0.30] },
      van: { w: 1.92, h: 1.96, len: 4.9, belt: 1.14, roof: 0.90, cabin: [0.66, 0.69, 0.82, 0.92], lamp: [0.82, 1.10, 0.13, 0.50] }
    };
    var HEADLAMP = [0.62, 0.66, 0.115];     // distance from the axis, height, radius
    cars = [
      { X: 1.7, Z: 40, away: true, kind: 'sedan', paint: [13, 14, 22] },
      { X: 2.1, Z: 84, away: true, kind: 'van', paint: [30, 32, 42] },
      { X: -1.9, Z: 66, away: false, kind: 'hatch', paint: [15, 16, 25] },
      { X: 1.5, Z: 132, away: true, kind: 'hatch', paint: [13, 14, 22] },
      { X: -1.7, Z: 150, away: false, kind: 'sedan', paint: [13, 14, 22] },
      { X: 3.3, Z: 22, away: true, parked: true, kind: 'sedan', paint: [24, 26, 38] },
      { X: 3.2, Z: 30.5, away: true, parked: true, kind: 'van', paint: [58, 60, 70] }
    ];
    for (i = 0; i < cars.length; i++) {
      if (cars[i].parked) continue;
      var lamp = cars[i].away ? CAR_KINDS[cars[i].kind].lamp : HEADLAMP;   // the lamps that are on face the camera
      for (var cj = -1; cj <= 1; cj += 2) {
        lights.push({ X: cars[i].X + cj * lamp[0], Y: lamp[1], Z: cars[i].Z,
          w: Math.max(2.5 * k, F * 0.2 / cars[i].Z), col: cars[i].away ? [255, 44, 32] : [255, 240, 214],
          a: (cars[i].away ? 0.7 : 0.95) * (1 - fog(cars[i].Z) * 0.4), e: cars[i].away ? 0.3 : 0.4 });
      }
    }
    signals = [{ X: CURB_R + 0.5, Z: 50, col: [60, 255, 170], Y: 2.72 }, { X: CURB_L - 0.5, Z: 50, col: [60, 255, 170], Y: 2.72 },
      { X: CURB_R + 0.5, Z: 124, col: [255, 52, 36], Y: 3.32 }, { X: CURB_L - 0.5, Z: 124, col: [255, 52, 36], Y: 3.32 }];
    for (i = 0; i < signals.length; i++) {
      lights.push({ X: signals[i].X, Y: signals[i].Y, Z: signals[i].Z, w: Math.max(2.5 * k, F * 0.16 / signals[i].Z),
        col: signals[i].col, a: 0.5, e: 0.25 });
    }
    // Neon blade signs hang at right angles to the facades, so they face the
    // camera and need no perspective. Xa is the wall side, Xb the street side.
    signs = [
      { Z: 17.5, Xa: LEFT, Xb: LEFT + 1.2, Ya: 4.6, Yb: 9.4, text: 'КИНО', vertical: true, col: [255, 46, 60], border: [255, 84, 172] },
      { Z: 21, Xa: RIGHT, Xb: RIGHT - 1.15, Ya: 4.4, Yb: 8.6, text: 'ФОТО', vertical: true, col: [56, 226, 255], border: null },
      { Z: 27, Xa: RIGHT, Xb: RIGHT - 1.6, Ya: 2.9, Yb: 4.5, text: '24', vertical: false, col: [255, 76, 176], border: [255, 76, 176], round: true }
    ];
    for (i = 0; i < signs.length; i++) {
      lights.push({ X: (signs[i].Xa + signs[i].Xb) / 2, Y: (signs[i].Ya + signs[i].Yb) / 2, Z: signs[i].Z,
        w: F * Math.abs(signs[i].Xb - signs[i].Xa) / signs[i].Z * 0.5, col: signs[i].col, a: 0.75, e: 0.22 });
    }
    // Smaller signs further down the street: just bars of colour at this size.
    for (i = 0; i < 9; i++) {
      var ss = rng.chance(0.5) ? -1 : 1, sz = 44 + i * 14 + rng.range(0, 8), tall = rng.chance(0.6);
      if (sz > 51 && sz < 63) sz += 13;                       // not in mid-air over the cross street
      var sXa = ss < 0 ? LEFT : RIGHT, sY = rng.range(4.4, 7.5);
      var sg = { Z: sz, Xa: sXa, Xb: sXa - ss * (tall ? 0.55 : 1.5), Ya: sY, Yb: sY + (tall ? 2.2 : 0.6),
        col: rng.pick([[255, 46, 60], [255, 76, 176], [56, 226, 255], [255, 196, 84]]) };
      smallSigns.push(sg);
      lights.push({ X: (sg.Xa + sg.Xb) / 2, Y: sY, Z: sz, w: Math.max(2 * k, F * 0.5 / sz), col: sg.col, a: 0.3, e: 0 });
    }
    // Pharmacy cross on the left, a classic green accent.
    var cross = { Z: 37, X: LEFT + 0.55, Y: 5.1, r: 0.5, col: [70, 255, 150] };
    lights.push({ X: cross.X, Y: cross.Y, Z: cross.Z, w: F * 0.5 / cross.Z, col: cross.col, a: 0.4, e: 0.15 });

    // --- Road surface -----------------------------------------------------------
    groundQuad(b, LEFT, CURB_L, NEAR, 600, 'rgba(126,114,138,0.10)');     // paving, a touch lighter than asphalt
    groundQuad(b, CURB_R, RIGHT, NEAR, 600, 'rgba(126,114,138,0.10)');
    groundQuad(b, CURB_L, CURB_L + 0.17, NEAR, 600, 'rgba(196,176,178,0.22)');   // wet granite kerbs
    groundQuad(b, CURB_R - 0.17, CURB_R, NEAR, 600, 'rgba(196,176,178,0.22)');
    for (var dz = 7; dz < 230; dz += 9) {                                  // centre line
      groundQuad(b, -0.48, -0.32, dz, dz + 3.2, 'rgba(204,200,214,' + (0.36 * (1 - fog(dz))).toFixed(3) + ')');
    }
    for (var zx = CURB_L + 0.55; zx < CURB_R - 0.6; zx += 1.0) {           // zebra crossing
      groundQuad(b, zx, zx + 0.5, 13.2, 16.8, 'rgba(208,204,216,0.30)');
    }
    // Road textures get coarser towards the camera: the same tile at four
    // scales, cross-faded down the road (see fillTileBands).
    var roadTop = Math.round(VY), roadH = H - roadTop;
    function roadTile(ctx, name, alpha, mode, scales) {
      fillTileBands(ctx, name, W, roadTop, roadH, alpha, mode,
        scales.map(function (s) { return [s[0] * k, s[1] * k]; }), [0, 0.1, 0.36, 1]);
    }

    // Everything below is confined to the ground between the two facades.
    var groundClip = [[sx(LEFT, 600), gy(600)], [sx(LEFT, NEAR), gy(NEAR)], [sx(RIGHT, NEAR), gy(NEAR)], [sx(RIGHT, 600), gy(600)]];
    b.save();
    poly(b, groundClip);
    b.clip();
    groundQuad(b, -60, 60, 51, 62, 'rgba(255,190,130,0.07)');             // light spilling out of the cross street
    roadTile(b, 'mottle', 0.42, 'overlay', [[1.6, 0.6], [2.6, 1.0], [4.2, 1.7], [6.5, 2.8]]);
    fillTile(b, 'grain', 0, roadTop, W, roadH, 0.16, 'overlay', 1.4 * k);

    // Pools of lamp light on the ground.
    b.globalCompositeOperation = 'screen';
    for (i = 0; i < lamps.length; i++) {
      var pz = lamps[i].Z;
      softEllipse(b, sx(lamps[i].Xh, pz), gy(pz), F * 5.5 / pz, Math.max(2 * k, F * EYE * 6 / (pz * pz)),
        [255, 170, 96], 0.30 * (1 - fog(pz) * 0.7));
    }

    // Reflections. A wet road is a rough mirror: each light reappears below
    // itself (mirrored about the ground) and is smeared into a vertical streak
    // that runs towards the camera. Two soft ellipses per light: a bright core
    // around the mirror image and a long faint tail.
    //
    // The streaks are painted once, unbroken, and then used three times: broken
    // into shimmer by the rough asphalt, as a crisp sparkle on its grain, and
    // clean in the puddles. The scratch canvases cover only the road (from the
    // horizon down) and are addressed in picture coordinates.
    function roadLayer() {
      var ctx = scratchCanvas(W, roadH).getContext('2d');
      ctx.translate(0, -roadTop);
      return ctx;
    }
    var glow = roadLayer(), r = roadLayer();
    glow.globalCompositeOperation = 'lighter';
    for (i = 0; i < lights.length; i++) {
      var L = lights[i], lx = sx(L.X, L.Z), ym = sy(-L.Y, L.Z), span = ym - gy(L.Z);
      var tail = span * (1.1 + 2.5 / (1 + L.Y));          // low lights (cars) smear much further than their height
      softEllipse(glow, lx, ym, L.w * 1.15, span * 0.4 + 5 * k, L.col, L.a);
      softEllipse(glow, lx, ym + tail * 0.12, L.w * 2.4 + 4 * k, tail * 0.85 + 10 * k, L.col, L.a * 0.36);
    }

    // 1. Shimmer: the rough surface breaks the streaks up. Punch ripple-shaped
    // holes, finer near the horizon.
    r.drawImage(glow.canvas, 0, roadTop);
    roadTile(r, 'ripple', 0.66, 'destination-out', [[2.2, 0.5], [4.6, 1.05], [7, 1.6], [9.4, 2.15]]);
    b.globalCompositeOperation = 'screen';
    b.drawImage(r.canvas, 0, roadTop);

    // 2. Sparkle: every wet grain of asphalt that happens to face a light
    // flashes it back. The streaks are cut down to scattered hard flecks,
    // short dashes that grow towards the camera, and added on top. This is
    // the fine detail that keeps the road sharp when the picture is viewed 1:1.
    r.globalCompositeOperation = 'copy';
    r.drawImage(glow.canvas, 0, roadTop);
    r.globalCompositeOperation = 'source-over';
    roadTile(r, 'fleck', 1, 'destination-in', [[1.3, 0.5], [1.9, 0.8], [2.5, 1.1], [3.1, 1.5]]);
    b.globalCompositeOperation = 'lighter';
    b.drawImage(r.canvas, 0, roadTop);

    // Puddles: patches of standing water where the mirror is clean. Still
    // water is darker than wet asphalt (it shows the night sky instead of
    // scattered light), but the reflections in it are unbroken and stronger.
    // The patches come from a mask of soft-rimmed blobs, so they do not look
    // cut out with scissors. Each entry: X, Z, half-width, half-depth (metres).
    reseed(0xB6E6B14F);
    var puddles = [[-0.7, 3.2, 0.9, 0.34], [1.5, 4.6, 0.8, 0.6], [-2.6, 6.6, 1.0, 1.0], [0.9, 8.8, 1.5, 1.5],
      [3.1, 13.5, 0.9, 2.0], [-1.6, 19, 1.5, 4.5], [2.3, 28, 1.3, 7], [-0.5, 44, 2.0, 12]];
    var mk = roadLayer();
    var rim = mk.createRadialGradient(0, 0, 0, 0, 0, 1);   // opaque middle, soft rim; lives in a unit circle
    rim.addColorStop(0, 'rgba(0,0,0,1)');
    rim.addColorStop(0.6, 'rgba(0,0,0,1)');
    rim.addColorStop(1, 'rgba(0,0,0,0)');
    for (i = 0; i < puddles.length; i++) {
      for (var pj = 0; pj < 5; pj++) {
        var pZ = puddles[i][1] * rng.range(0.88, 1.12), pX = puddles[i][0] + rng.range(-0.8, 0.8) * puddles[i][2];
        var prx = F * puddles[i][2] * rng.range(0.3, 0.9) / pZ, pry = F * EYE * puddles[i][3] * rng.range(0.3, 0.9) / (pZ * pZ);
        mk.save();
        mk.translate(sx(pX, pZ), gy(pZ));
        mk.scale(prx, pry);
        mk.fillStyle = rim;
        mk.fillRect(-1, -1, 2, 2);
        mk.restore();
      }
    }
    // 3. The puddle layer: dark water with the unbroken streaks in it, cut to the mask.
    r.clearRect(0, roadTop, W, roadH);
    r.fillStyle = 'rgba(4,6,14,0.40)';
    r.fillRect(0, roadTop, W, roadH);
    r.globalCompositeOperation = 'lighter';
    r.drawImage(glow.canvas, 0, roadTop);
    r.globalCompositeOperation = 'destination-in';
    r.drawImage(mk.canvas, 0, roadTop);
    b.globalCompositeOperation = 'source-over';
    b.drawImage(r.canvas, 0, roadTop);
    b.restore();   // end of ground clip

    // Glints: the cores of the strongest reflections are brighter than paper
    // white, so each strong light also leaves a cluster of small flecks in the
    // emissive layer, densest around its mirror image. Two in three are
    // pin-points, the rest are longer dashes.
    reseed(0xF212EA6F);
    for (i = 0; i < lights.length; i++) {
      var GL = lights[i];
      if (!GL.e) continue;
      var gx = sx(GL.X, GL.Z), gm = sy(-GL.Y, GL.Z), gspan = gm - gy(GL.Z);
      var flecks = Math.round(clamp(gspan / (2.6 * k), 8, 60));
      for (var d = 0; d < flecks; d++) {
        var fy = gm + rng.bell() * 0.36 * gspan, fx = gx + rng.bell() * 0.7 * GL.w, pin = d % 3 > 0;
        var fw = pin ? rng.range(0.8, 2.4) * k : Math.max(1.0 * k, GL.w * rng.range(0.05, 0.28));
        var fh = pin ? 0.8 * k : Math.max(0.7 * k, Math.min(1.7 * k, fw * 0.3));
        var fe = GL.e * rng.range(0.45, 1.25);
        if (fy > H - 2 || fy < gy(GL.Z) + 1) continue;
        fillEllipse(e, fx, fy, fw, fh, css(mul(GL.col, fe)));
      }
    }

    // --- Drawing the things in the street, far to near --------------------------
    function drawLamp(L) {
      var Z = L.Z, x = sx(L.Xp, Z), hx = sx(L.Xh, Z), hy = sy(8.0, Z);
      var poleStyle = css(mix([14, 14, 22], HAZE, fog(Z) * 0.9));
      function pole(ctx, style) {       // drawn on both layers: on `e` it hides the lights behind it
        ctx.strokeStyle = style;
        ctx.lineWidth = Math.max(1, F * 0.15 / Z);
        ctx.lineCap = 'butt';
        ctx.beginPath();
        ctx.moveTo(x, gy(Z));
        ctx.lineTo(x, sy(7.4, Z));
        ctx.quadraticCurveTo(x, sy(8.35, Z), hx, sy(8.12, Z));
        ctx.stroke();
      }
      pole(b, poleStyle);
      pole(e, '#000');
      var rx = Math.max(1.7 * k, F * 0.30 / Z), ry = Math.max(1.1 * k, F * 0.085 / Z);
      fillEllipse(b, hx, hy - ry * 0.9, rx * 1.3, ry * 1.2, poleStyle);       // housing
      fillEllipse(b, hx, hy, rx, ry, '#fff2d8');                              // the lit lens
      fillEllipse(e, hx, hy, rx * 0.9, ry * 0.9, css(LAMP));
    }

    function drawSignal(T) {
      var s = F / T.Z, x = sx(T.X, T.Z), dark = css(mix([12, 13, 20], HAZE, fog(T.Z) * 0.8));
      function housing(ctx, style) {
        ctx.fillStyle = style;
        ctx.fillRect(x - Math.max(0.5, 0.05 * s), sy(2.6, T.Z), Math.max(1, 0.1 * s), gy(T.Z) - sy(2.6, T.Z));
        ctx.fillRect(x - 0.17 * s, sy(3.52, T.Z), 0.34 * s, 1.0 * s);
      }
      housing(b, dark);
      housing(e, '#000');
      var rr = Math.max(1.4 * k, 0.1 * s);
      fillEllipse(b, x, sy(T.Y, T.Z), rr, rr, css(mix(T.col, WHITE, 0.45)));
      fillEllipse(e, x, sy(T.Y, T.Z), rr * 0.9, rr * 0.9, css(T.col));
    }

    // A car seen from behind (or from the front, if it is coming towards us).
    // The street is narrow, so a car parked at the kerb also shows a sliver of
    // the side that faces the camera; that sliver is what gives it a body.
    function drawCar(c) {
      var K = CAR_KINDS[c.kind], s = F / c.Z, x = sx(c.X, c.Z), yb = gy(c.Z), hz = fog(c.Z);
      var hw = K.w / 2 * s, tall = K.h * s, j;
      var paint = mix(c.paint, HAZE, hz * 0.8), glass = css(mix([40, 44, 72], HAZE, hz));   // glass mirrors the hazy sky
      var tyre = css(mix([5, 6, 10], HAZE, hz * 0.8));
      function up(metres) { return yb - metres * s; }
      groundQuad(b, c.X - K.w / 2, c.X + K.w / 2, c.Z, c.Z + K.len, 'rgba(4,5,10,0.7)');     // the dark under the car
      fillEllipse(b, x, yb, hw * 1.2, Math.max(1.5, tall * 0.07), 'rgba(4,5,10,0.75)');     // contact shadow

      // The side: body, glass and two wheels on the plane X = flank.
      var flank = c.X - (c.X > 0 ? 1 : -1) * K.w / 2, nose = c.Z + K.len;
      function along(share) { return c.Z + K.len * share; }
      wallQuad(e, flank, c.Z, nose, 0, K.h, '#000');
      wallQuad(b, flank, c.Z, nose, 0.2, K.belt, css(mul(paint, 1.25)));
      fillPoly(b, [[sx(flank, along(K.cabin[0])), sy(K.belt, along(K.cabin[0]))], [sx(flank, along(K.cabin[1])), sy(K.h, along(K.cabin[1]))],
        [sx(flank, along(K.cabin[2])), sy(K.h, along(K.cabin[2]))], [sx(flank, along(K.cabin[3])), sy(K.belt, along(K.cabin[3]))]], glass);
      for (j = 0; j < 2; j++) {
        var zw = along(j ? 0.8 : 0.17);
        fillEllipse(b, sx(flank, zw), sy(0.32, zw), Math.max(0.6, Math.abs(sx(flank, zw - 0.32) - sx(flank, zw + 0.32)) / 2),
          0.32 * F / zw, tyre);
      }

      // The end that faces us. Tyres first, then the body: full width up to
      // the waistline, leaning in from there to the roof.
      function facingEnd(ctx, bodyStyle, tyreStyle) {
        var yBelt = up(K.belt), yRoof = up(K.h), rw = hw * K.roof, r = 0.1 * s;
        ctx.fillStyle = tyreStyle;
        ctx.fillRect(x - hw + 0.03 * s, up(0.36), 0.25 * s, 0.36 * s);
        ctx.fillRect(x + hw - 0.28 * s, up(0.36), 0.25 * s, 0.36 * s);
        ctx.fillRect(x - hw + 0.2 * s, up(0.24), 2 * hw - 0.4 * s, 0.2 * s);     // the dark between them, under the floor
        ctx.beginPath();
        ctx.moveTo(x - hw, up(0.2));
        ctx.lineTo(x - hw, yBelt + r);
        ctx.quadraticCurveTo(x - hw, yBelt, x - hw + r * 0.7, yBelt - r * 0.5);
        ctx.lineTo(x - rw - r * 0.25, yRoof + r);
        ctx.quadraticCurveTo(x - rw, yRoof, x - rw + r, yRoof);
        ctx.lineTo(x + rw - r, yRoof);
        ctx.quadraticCurveTo(x + rw, yRoof, x + rw + r * 0.25, yRoof + r);
        ctx.lineTo(x + hw - r * 0.7, yBelt - r * 0.5);
        ctx.quadraticCurveTo(x + hw, yBelt, x + hw, yBelt + r);
        ctx.lineTo(x + hw, up(0.2));
        ctx.closePath();
        ctx.fillStyle = bodyStyle;
        ctx.fill();
      }
      var shade = b.createLinearGradient(0, up(K.h), 0, up(0.2));   // lit from above by the street lamps
      shade.addColorStop(0, css(mul(paint, 1.5)));
      shade.addColorStop(0.45, css(paint));
      shade.addColorStop(1, css(mul(paint, 0.7)));
      facingEnd(b, shade, tyre);
      facingEnd(e, '#000', '#000');

      // Glass: it follows the lean of the sides. A saloon shows its two
      // headrests through the rear window; a van has two small panes in its doors.
      var g0 = hw * 0.86, g1 = hw * K.roof * 0.9, gb = up(K.belt + 0.06), gt = up(K.h - 0.11);
      if (c.kind === 'van' && c.away) {
        for (j = -1; j <= 1; j += 2) {
          fillPoly(b, [[x + j * hw * 0.08, up(K.belt + 0.1)], [x + j * hw * 0.74, up(K.belt + 0.1)],
            [x + j * hw * 0.70, up(K.h - 0.28)], [x + j * hw * 0.08, up(K.h - 0.28)]], glass);
        }
        b.fillStyle = 'rgba(4,5,10,0.6)';
        b.fillRect(x - Math.max(0.5, 0.012 * s), up(K.h - 0.12), Math.max(1, 0.024 * s), (K.h - 0.5) * s);   // the gap between the doors
      } else {
        fillPoly(b, [[x - g0, gb], [x + g0, gb], [x + g1, gt], [x - g1, gt]], glass);
        if (c.away && s > 20 * k) {
          b.fillStyle = css(mul(paint, 0.8));
          for (j = -1; j <= 1; j += 2) {
            roundRect(b, x + j * 0.36 * s - 0.13 * s, gb - 0.2 * s, 0.26 * s, 0.22 * s, 0.07 * s);
            b.fill();
          }
        }
      }
      b.fillStyle = 'rgba(2,3,8,0.34)';                                                   // bumper, in the shade of the body
      b.fillRect(x - hw, up(0.5), 2 * hw, 0.3 * s);
      b.fillStyle = css(mix([150, 150, 142], HAZE, hz), 0.75);                            // number plate
      b.fillRect(x - 0.26 * s, up(c.away ? 0.68 : 0.46), 0.52 * s, Math.max(1, 0.12 * s));
      if (c.parked) {
        // Wet paint: the roof and the waistline pick up a line of lamp light.
        b.fillStyle = 'rgba(255,196,140,0.38)';
        b.fillRect(x - hw * K.roof * 0.82, up(K.h), hw * K.roof * 1.64, Math.max(1, tall * 0.02));
        b.fillRect(x - hw * 0.9, up(K.belt) - 0.03 * s, hw * 1.8, Math.max(1, tall * 0.02));
      }

      // Lamps. Parked cars have theirs off: dull red lenses.
      for (j = -1; j <= 1; j += 2) {
        if (c.away) {
          var lw = Math.max(2 * k, K.lamp[2] * s), lh = Math.max(1.6 * k, K.lamp[3] * s);
          var lx = x + j * K.lamp[0] * s - lw / 2, ly = up(K.lamp[1]) - lh / 2;
          b.fillStyle = c.parked ? '#4a1216' : '#ff5038';
          b.fillRect(lx, ly, lw, lh);
          if (!c.parked) {
            e.fillStyle = '#ff2e1e';
            e.fillRect(lx, ly, lw, lh);
          }
        } else {
          var hr = Math.max(1.7 * k, HEADLAMP[2] * s);
          fillEllipse(b, x + j * HEADLAMP[0] * s, up(HEADLAMP[1]), hr, hr, '#fff8e6');
          fillEllipse(e, x + j * HEADLAMP[0] * s, up(HEADLAMP[1]), hr, hr, '#fff0d6');
        }
      }
    }

    function drawSign(S) {
      var xa = sx(S.Xa, S.Z), xb = sx(S.Xb, S.Z), x0 = Math.min(xa, xb), w = Math.abs(xb - xa);
      var y0 = sy(S.Yb, S.Z), h = sy(S.Ya, S.Z) - y0, pad = w * 0.2, tube = Math.max(2.4 * k, F * 0.062 / S.Z);
      var n = S.text.length, j;
      // brackets to the wall
      b.strokeStyle = '#0c0c14';
      b.lineWidth = 2.5 * k;
      b.beginPath();
      b.moveTo(xa, y0 + h * 0.12); b.lineTo(xa + (xb - xa) * 0.2, y0 + h * 0.12);
      b.moveTo(xa, y0 + h * 0.88); b.lineTo(xa + (xb - xa) * 0.2, y0 + h * 0.88);
      b.stroke();
      // the board
      roundRect(e, x0, y0, w, h, S.round ? w / 2 : 7 * k);     // the board hides lit windows behind it
      e.fillStyle = '#000';
      e.fill();
      roundRect(b, x0, y0, w, h, S.round ? w / 2 : 7 * k);
      b.fillStyle = '#100e18';
      b.fill();
      b.strokeStyle = 'rgba(132,120,150,0.30)';
      b.lineWidth = 1.5 * k;
      b.stroke();
      function tubes(ctx, width, letters, border, alpha) {
        ctx.save();
        ctx.lineCap = 'round';
        ctx.lineJoin = 'round';
        ctx.lineWidth = width;
        ctx.globalAlpha = alpha;
        if (S.border) {
          roundRect(ctx, x0 + pad * 0.42, y0 + pad * 0.42, w - pad * 0.84, h - pad * 0.84, S.round ? w / 2 : 10 * k);
          ctx.strokeStyle = border;
          ctx.stroke();
        }
        ctx.beginPath();
        if (S.vertical) {
          var gap = h * 0.045, top = pad * 1.25, ch = (h - 2 * top - (n - 1) * gap) / n;
          for (j = 0; j < n; j++) neonGlyph(ctx, S.text.charAt(j), x0 + pad * 1.15, y0 + top + j * (ch + gap), w - pad * 2.3, ch);
        } else {
          var cw = w * 0.22, gapH = w * 0.08, left = x0 + (w - n * cw - (n - 1) * gapH) / 2;
          for (j = 0; j < n; j++) neonGlyph(ctx, S.text.charAt(j), left + j * (cw + gapH), y0 + h * 0.31, cw, h * 0.38);
        }
        ctx.strokeStyle = letters;
        ctx.stroke();
        ctx.restore();
      }
      var bc = S.border || S.col;
      // The light the tubes throw on their own board fades with distance. With
      // no blur to call on, it is built from nested strokes, each a little
      // narrower than the last, and kept inside the board.
      b.save();
      roundRect(b, x0, y0, w, h, S.round ? w / 2 : 7 * k);
      b.clip();
      for (var ring = 0; ring < 6; ring++) tubes(b, tube * (7.4 - ring * 1.1), css(S.col), css(bc), 0.04);
      b.restore();
      tubes(b, tube, css(mix(S.col, WHITE, 0.45)), css(mix(bc, WHITE, 0.45)), 1);      // the tubes as exposed
      tubes(e, tube * 0.8, css(mul(S.col, 0.62)), css(mul(bc, 0.62)), 1);
    }

    // A light box standing out from the wall: a dark casing, the lit face and,
    // where the sign is large enough to carry it, greeked lettering (see fasciaSign).
    function drawSmallSign(S) {
      var xa = sx(S.Xa, S.Z), xb = sx(S.Xb, S.Z), y0 = sy(S.Yb, S.Z), h = sy(S.Ya, S.Z) - y0, hz = fog(S.Z);
      var x0 = Math.min(xa, xb), w = Math.max(1.5 * k, Math.abs(xb - xa)), rim = Math.min(1.5 * k, w * 0.12), n;
      b.fillStyle = css(mix([14, 13, 22], HAZE, hz * 0.8));
      b.fillRect(x0 - rim, y0 - rim, w + 2 * rim, h + 2 * rim);
      b.fillStyle = css(mix(mix(S.col, WHITE, 0.3), HAZE, hz * 0.5));
      b.fillRect(x0, y0, w, h);
      e.fillStyle = '#000';
      e.fillRect(x0 - rim, y0 - rim, w + 2 * rim, h + 2 * rim);
      e.fillStyle = css(mul(S.col, 0.55 * (1 - hz * 0.4)));
      e.fillRect(x0 + w * 0.15, y0 + h * 0.08, w * 0.7, h * 0.84);
      if (Math.min(w, h) < 6 * k) return;
      var marks = [];                                     // [x, y, width, height] of each dark mark
      if (h > w) {                                        // an upright sign: letters stacked like КИНО
        var rows = Math.max(2, Math.min(5, Math.round(h / (w * 1.05)))), cell = h * 0.84 / rows;
        for (n = 0; n < rows; n++) {
          var top = y0 + h * 0.08 + n * cell + cell * 0.18, gw = w * dress.range(0.42, 0.58);
          if (dress.chance(0.5)) {                        // a letter with a bar across, like Н or Е
            marks.push([x0 + (w - gw) / 2, top, gw, cell * 0.24], [x0 + (w - gw) / 2, top + cell * 0.38, gw, cell * 0.24]);
          } else {
            marks.push([x0 + (w - gw) / 2, top, gw, cell * 0.62]);
          }
        }
      } else {                                            // a wide sign: one word
        var mx = x0 + w * 0.12;
        while (mx < x0 + w * 0.8) {
          var mw = w * dress.range(0.06, 0.1), mh = h * (marks.length === 0 || dress.chance(0.25) ? 0.5 : 0.34);
          marks.push([mx, y0 + h * 0.76 - mh, mw, mh]);
          mx += mw + w * 0.035;
        }
      }
      b.fillStyle = css(mix(mul(S.col, 0.22), HAZE, hz * 0.5));
      e.fillStyle = '#000';
      for (n = 0; n < marks.length; n++) {
        b.fillRect(marks[n][0], marks[n][1], marks[n][2], marks[n][3]);
        e.fillRect(marks[n][0], marks[n][1], marks[n][2], marks[n][3]);
      }
    }

    function drawCross(C) {
      var x = sx(C.X, C.Z), y = sy(C.Y, C.Z), R = F * C.r / C.Z, t = R * 0.36;
      function shape(ctx, style, q) {
        ctx.fillStyle = style;
        ctx.fillRect(x - R * q, y - t * q, 2 * R * q, 2 * t * q);
        ctx.fillRect(x - t * q, y - R * q, 2 * t * q, 2 * R * q);
      }
      b.fillStyle = '#0c0c14';
      b.fillRect(sx(LEFT, C.Z), y - 1.5 * k, x - sx(LEFT, C.Z), 3 * k);
      shape(b, css(mix(C.col, WHITE, 0.4)), 1);
      shape(e, css(mul(C.col, 0.6)), 0.82);
    }

    // Overhead wires between the facades: thin dark lines against the glow.
    function drawWire(Z, ya, yb, sag) {
      b.strokeStyle = css(mix([8, 9, 16], HAZE, fog(Z) * 0.8), 0.9);
      b.lineWidth = Math.max(0.8 * k, F * 0.035 / Z);
      b.beginPath();
      b.moveTo(sx(LEFT, Z), sy(ya, Z));
      b.quadraticCurveTo(sx(-0.5, Z), sy((ya + yb) / 2 - sag, Z), sx(RIGHT, Z), sy(yb, Z));
      b.stroke();
    }

    // A walker with an umbrella, side view, in metres scaled by s. `up` is 1
    // for the figure and negative for its reflection in the wet road.
    function drawFigure(ctx, x, yFeet, s, up, style) {
      function PX(u) { return x + u * s; }
      function PY(v) { return yFeet - up * v * s; }
      ctx.save();
      ctx.fillStyle = style;
      ctx.strokeStyle = style;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      ctx.lineWidth = 0.125 * s;                                   // legs, mid-stride
      ctx.beginPath();
      ctx.moveTo(PX(0.03), PY(0.92)); ctx.lineTo(PX(0.2), PY(0.48)); ctx.lineTo(PX(0.3), PY(0.05)); ctx.lineTo(PX(0.41), PY(0.03));
      ctx.moveTo(PX(-0.03), PY(0.92)); ctx.lineTo(PX(-0.12), PY(0.46)); ctx.lineTo(PX(-0.31), PY(0.1)); ctx.lineTo(PX(-0.23), PY(0.03));
      ctx.stroke();
      ctx.beginPath();                                             // coat
      ctx.moveTo(PX(-0.17), PY(1.46));
      ctx.quadraticCurveTo(PX(0), PY(1.57), PX(0.17), PY(1.45));
      ctx.lineTo(PX(0.21), PY(1.0)); ctx.lineTo(PX(0.26), PY(0.62)); ctx.lineTo(PX(-0.25), PY(0.66)); ctx.lineTo(PX(-0.2), PY(1.0));
      ctx.closePath();
      ctx.fill();
      ctx.beginPath();                                             // head
      ctx.arc(PX(0.03), PY(1.63), 0.105 * s, 0, TAU);
      ctx.fill();
      ctx.lineWidth = 0.085 * s;                                   // arm
      ctx.beginPath();
      ctx.moveTo(PX(0.1), PY(1.4)); ctx.lineTo(PX(0.27), PY(1.18)); ctx.lineTo(PX(0.3), PY(1.36));
      ctx.stroke();
      ctx.lineWidth = Math.max(1, 0.026 * s);                      // umbrella shaft
      ctx.beginPath();
      ctx.moveTo(PX(0.3), PY(1.3)); ctx.lineTo(PX(0.22), PY(2.12));
      ctx.stroke();
      ctx.beginPath();                                             // canopy with a scalloped edge
      ctx.moveTo(PX(-0.42), PY(1.86));
      ctx.bezierCurveTo(PX(-0.36), PY(2.2), PX(0.76), PY(2.24), PX(0.86), PY(1.84));
      ctx.quadraticCurveTo(PX(0.7), PY(1.91), PX(0.54), PY(1.85));
      ctx.quadraticCurveTo(PX(0.38), PY(1.91), PX(0.22), PY(1.86));
      ctx.quadraticCurveTo(PX(0.06), PY(1.91), PX(-0.1), PY(1.86));
      ctx.quadraticCurveTo(PX(-0.26), PY(1.91), PX(-0.42), PY(1.86));
      ctx.closePath();
      ctx.fill();
      ctx.restore();
    }
    var walker = { X: -2.4, Z: 15 };
    function drawWalker() {
      var s = F / walker.Z, x = sx(walker.X, walker.Z), yf = gy(walker.Z);
      // reflection first: a dark smear below the feet, fading out
      g = b.createLinearGradient(0, yf, 0, yf + 2.4 * s);
      g.addColorStop(0, 'rgba(5,6,11,0.62)');
      g.addColorStop(1, 'rgba(5,6,11,0)');
      drawFigure(b, x, yf + 2 * k, s, -1.25, g);
      drawFigure(b, x, yf, s, 1, '#090a11');
      drawFigure(e, x, yf, s, 1, '#000');        // the walker hides the shop lights behind
      // the wet canopy catches the neon: red from the left, cyan from the right
      g = b.createLinearGradient(x - 0.42 * s, 0, x + 0.86 * s, 0);
      g.addColorStop(0, 'rgba(255,84,120,0.75)');
      g.addColorStop(0.45, 'rgba(255,150,130,0.12)');
      g.addColorStop(1, 'rgba(110,220,255,0.55)');
      b.strokeStyle = g;
      b.lineWidth = Math.max(1.2, 0.022 * s);
      b.beginPath();
      b.moveTo(x - 0.42 * s, yf - 1.86 * s);
      b.bezierCurveTo(x - 0.36 * s, yf - 2.2 * s, x + 0.76 * s, yf - 2.24 * s, x + 0.86 * s, yf - 1.84 * s);
      b.stroke();
      // ...and the wet coat picks up a thin warm edge from the lamp behind.
      b.strokeStyle = 'rgba(255,186,120,0.38)';
      b.beginPath();
      b.moveTo(x - 0.165 * s, yf - 1.45 * s);
      b.lineTo(x - 0.195 * s, yf - 1.0 * s);
      b.lineTo(x - 0.24 * s, yf - 0.68 * s);
      b.stroke();
    }

    // Depth-sort: far things first, so near ones overlap them. One entry is
    // not an object but a veil of haze that lifts everything behind it.
    var things = [];
    function add(Z, fn, arg) { things.push({ Z: Z, fn: fn, arg: arg }); }
    for (i = 0; i < lamps.length; i++) add(lamps[i].Z, drawLamp, lamps[i]);
    for (i = 0; i < signals.length; i++) add(signals[i].Z + 0.1, drawSignal, signals[i]);
    for (i = 0; i < cars.length; i++) add(cars[i].Z + 0.2, drawCar, cars[i]);
    for (i = 0; i < signs.length; i++) add(signs[i].Z + 0.3, drawSign, signs[i]);
    for (i = 0; i < smallSigns.length; i++) add(smallSigns[i].Z + 0.4, drawSmallSign, smallSigns[i]);
    add(cross.Z + 0.5, drawCross, cross);
    add(walker.Z, drawWalker, null);
    add(24.6, function () { drawWire(24.6, 10.5, 12.5, 1.5); }, null);
    add(38.6, function () { drawWire(38.6, 11, 13.5, 1.8); }, null);
    add(63.6, function () { drawWire(63.6, 10, 12, 1.6); }, null);
    add(72, function () {
      b.save();
      b.globalCompositeOperation = 'screen';
      softEllipse(b, VX, VY - 8 * k, 340 * k, 140 * k, [122, 94, 112], 0.40);
      b.restore();
    }, null);
    things.sort(function (p, q) { return q.Z - p.Z; });
    for (i = 0; i < things.length; i++) things[i].fn(things[i].arg);

    return { base: base, emissive: emissive };
  }

  // ---------------------------------------------------------------------------
  // Scene 2. Golden hour over a lake (1620 x 1080) — soft tonal transitions
  // and highlight roll-off
  // ---------------------------------------------------------------------------

  function paintGolden(W, H) {
    var rng = makeRng(0x474F4C44);
    // Each part of the picture restarts the generator from its own seed
    // (see the reseed() calls), so tuning one part does not reshuffle the rest.
    function reseed(seed) { rng = makeRng(seed); }
    var base = makeCanvas(W, H), emissive = blackCanvas(W, H);
    var b = base.getContext('2d'), e = emissive.getContext('2d');
    var k = W / 1620;                                   // the scene was designed at 1620 x 1080
    var g, i, j, x;

    // Composition on thirds: the sun sits on the right third just above a
    // saddle in the hills, the lone tree stands on the left third, the far
    // shore runs a little below the middle.
    var SHORE = Math.round(0.585 * H);
    var SUN = { x: 0.665 * W, y: 0.412 * H, r: 10 * k };   // the disc about as large as a 50 mm lens draws it
    var HAZE = [250, 198, 138];                         // warm, low-contrast air towards the sun

    // --- Sky ------------------------------------------------------------------
    g = b.createLinearGradient(0, 0, 0, SHORE);
    g.addColorStop(0, '#4c6c91');                       // dusty blue overhead
    g.addColorStop(0.28, '#8296a6');
    g.addColorStop(0.5, '#c2a796');
    g.addColorStop(0.7, '#e3ac7a');
    g.addColorStop(0.88, '#eba55e');
    g.addColorStop(1, '#e6964e');
    b.fillStyle = g;
    b.fillRect(0, 0, W, SHORE + 1);
    // The air around a low sun is itself bright (forward scattering). This is
    // sky, not lens glow. The base layer carries it as far as it can, climbing
    // to a warm near-white at the sun; the part of it that is brighter than
    // paper white lives in the emissive layer (see "The sun" below).
    softEllipse(b, SUN.x, SUN.y, 780 * k, 440 * k, [255, 210, 134], 0.50);
    softEllipse(b, SUN.x, SUN.y, 330 * k, 240 * k, [255, 230, 168], 0.56);
    softEllipse(b, SUN.x, SUN.y, 120 * k, 104 * k, [255, 238, 190], 0.60);
    softEllipse(b, SUN.x, SUN.y, 44 * k, 42 * k, [255, 244, 208], 0.70);

    // --- Thin clouds, lit from below --------------------------------------------
    // Each cloud is a streak of flattened soft blobs: first the grey-mauve
    // body, then a brighter warm underside shifted down, where the sun
    // reaches it. Clouds near the sun are brighter and more golden.
    function cloud(cx, cy, len, thick, tilt) {
      streak(cx, cy, len, thick, tilt);
      // Torn-off wisps above and below the main streak.
      var wisps = 2 + Math.floor(rng() * 3);
      for (var wn = 0; wn < wisps; wn++) {
        streak(cx + rng.range(-0.55, 0.55) * len, cy + rng.range(-3.2, 3.2) * thick + rng.range(-8, 8) * k,
          len * rng.range(0.16, 0.42), thick * rng.range(0.3, 0.6), tilt + rng.range(-0.02, 0.02));
      }
    }
    function streak(cx, cy, len, thick, tilt) {
      var n = Math.max(6, Math.round(len / (15 * k)));
      var near = clamp(1 - Math.sqrt(Math.pow(cx - SUN.x, 2) + Math.pow((cy - SUN.y) * 1.7, 2)) / (950 * k), 0, 1);
      var shade = mix([98, 104, 132], [158, 118, 112], near);
      var lit = mix([240, 150, 120], [255, 226, 156], near);
      var blobs = [];
      for (j = 0; j < n; j++) {
        // Thickness swells and thins along the streak instead of tapering evenly.
        var t = j / (n - 1) - 0.5, taper = (1 - 3.2 * t * t) * (0.7 + 0.5 * Math.sin(t * 9 + cx * 0.01));
        blobs.push([cx + t * len + rng.range(-10, 10) * k, cy + t * len * tilt + rng.bell() * thick * 0.5,
          len * rng.range(0.07, 0.19), thick * Math.max(0.15, taper) * rng.range(0.55, 1.1)]);
      }
      var shadeFill = softGradient(b, shade, 0.42), litFill = softGradient(b, lit, 0.30 + 0.34 * near);
      for (j = 0; j < n; j++) softEllipseWith(b, blobs[j][0], blobs[j][1] - blobs[j][3] * 0.3, blobs[j][2], blobs[j][3], shadeFill);
      for (j = 0; j < n; j++) {
        softEllipseWith(b, blobs[j][0] + 6 * k, blobs[j][1] + blobs[j][3] * 0.5, blobs[j][2] * 0.85, blobs[j][3] * 0.5, litFill);
      }
    }
    cloud(0.30 * W, 0.125 * H, 760 * k, 25 * k, -0.035);
    cloud(0.74 * W, 0.085 * H, 560 * k, 17 * k, -0.02);
    cloud(0.50 * W, 0.235 * H, 640 * k, 19 * k, -0.04);
    cloud(0.88 * W, 0.25 * H, 420 * k, 14 * k, -0.02);
    cloud(0.14 * W, 0.305 * H, 440 * k, 13 * k, -0.03);
    cloud(0.63 * W, 0.335 * H, 380 * k, 9 * k, -0.025);
    cloud(0.37 * W, 0.385 * H, 300 * k, 7 * k, -0.02);
    cloud(0.93 * W, 0.375 * H, 260 * k, 7 * k, -0.015);

    // --- The sun ----------------------------------------------------------------
    // The aureole is the one soft shape in an emissive layer, and it is there
    // on purpose. The sky within a few degrees of a low sun is brighter than
    // paper white, and the base layer cannot say so: the engine reads base
    // white as scene light 0.71 (see SCENE_WHITE), which prints as light grey.
    // With nothing between that and a disc 32 times brighter, the sun came
    // out as a paper cut-out on a pale fog, whatever the glow settings. So the
    // light the sky really has above white is given here: about two stops
    // over white at the limb of the disc, level with white 75 px out and gone
    // at 190 px (three soft ellipses approximate that fall-off). It is light
    // in the scene, not a lens effect: the film's shoulder turns it into the
    // soft roll-off this scene is meant to show, and the engine still adds
    // its own halation and bloom on top. The hills cut it off further down.
    softEllipse(e, SUN.x, SUN.y, 190 * k, 165 * k, [255, 206, 140], 0.09);
    softEllipse(e, SUN.x, SUN.y, 105 * k, 96 * k, [255, 214, 150], 0.15);
    softEllipse(e, SUN.x, SUN.y, 42 * k, 40 * k, [255, 214, 150], 0.18);
    // The disc itself: crisp, clipped to white in the photograph.
    fillEllipse(b, SUN.x, SUN.y, SUN.r, SUN.r, '#fffae9');
    fillEllipse(e, SUN.x, SUN.y, SUN.r, SUN.r, css([255, 214, 150]));

    // --- Layered hills ------------------------------------------------------------
    // Aerial perspective does the work: the furthest ridge is almost the
    // colour of the sky, each nearer one is darker and more saturated, and
    // every layer fades into mist towards its foot.
    reseed(0x24320280);
    function makeRidge(freq, amp) {
      var p = [rng() * TAU, rng() * TAU, rng() * TAU, rng() * TAU];
      return function (px) {
        var u = px / W * freq * TAU;
        return amp * (0.55 * Math.sin(u + p[0]) + 0.27 * Math.sin(u * 2.3 + p[1]) +
          0.12 * Math.sin(u * 5.1 + p[2]) + 0.06 * Math.sin(u * 11.7 + p[3]));
      };
    }
    var layers = [
      { y: SHORE - 150 * k, amp: 34 * k, freq: 1.1, col: [216, 160, 120], saddle: 50 },
      { y: SHORE - 112 * k, amp: 40 * k, freq: 1.5, col: [178, 126, 102], saddle: 34 },
      { y: SHORE - 78 * k, amp: 36 * k, freq: 2.1, col: [130, 90, 80], saddle: 18 },
      { y: SHORE - 44 * k, amp: 28 * k, freq: 2.9, col: [88, 62, 58], saddle: 8 },
      { y: SHORE - 15 * k, amp: 12 * k, freq: 4.3, col: [54, 40, 38], saddle: 0 }
    ];
    function ridgePoints(L) {
      var pts = [];
      for (x = -6; x <= W + 6; x += 6) {
        // The saddle lowers the far ridges under the sun, so the disc clears them.
        var dip = L.saddle * k * Math.exp(-Math.pow((x - SUN.x) / (240 * k), 2));
        pts.push([x, L.y + L.fn(x) + dip]);
      }
      return pts;
    }
    for (i = 0; i < layers.length; i++) {
      var L = layers[i];
      L.fn = makeRidge(L.freq, L.amp);
      L.pts = ridgePoints(L);
      g = b.createLinearGradient(0, L.y - L.amp, 0, SHORE);
      g.addColorStop(0, css(L.col));
      g.addColorStop(1, css(mix(L.col, HAZE, 0.5 - i * 0.07)));
      var ridge = L.pts.concat([[W + 6, SHORE + 2], [-6, SHORE + 2]]);
      fillPoly(b, ridge, g);
      fillPoly(e, ridge, '#000');                      // the hills stand in front of the sun's aureole
      if (i === layers.length - 1) {
        // Trees along the far shore, breaking the ridge line. They stand in
        // groups of uneven height with open shore between them, and each
        // crown is a cluster of two or three lobes: a row of single ellipses
        // reads as a rubber stamp.
        b.beginPath();
        x = -rng.range(0, 60) * k;
        while (x < W) {
          var groupEnd = x + rng.range(50, 230) * k, grown = rng.range(0.65, 1.3);
          for (; x < groupEnd; x += rng.range(6, 14) * k) {
            var ty = L.y + L.fn(x), ch = rng.range(6, 12) * k * grown, cw = ch * rng.range(0.55, 0.85);
            var side = rng.chance(0.5) ? 1 : -1;
            crownLobe(x, ty - ch * 0.15, cw, ch);                                              // the body of the crown
            crownLobe(x + side * cw * rng.range(0.6, 0.95), ty + ch * 0.1, cw * 0.62, ch * 0.62);   // a lower shoulder
            if (rng.chance(0.45)) crownLobe(x - side * cw * 0.35, ty - ch * 0.62, cw * 0.55, ch * 0.6);   // an uneven top
          }
          x += rng.range(14, 64) * k;                   // open shore
        }
        b.fillStyle = css(L.col);
        b.fill();
      }
    }
    function crownLobe(cx, cy, rx, ry) {
      b.moveTo(cx + rx, cy);
      b.ellipse(cx, cy, rx, ry, 0, 0, TAU);
    }
    // The haze between the ridges glows where it lies under the sun.
    softEllipse(b, SUN.x, SHORE - 64 * k, 640 * k, 150 * k, [255, 208, 140], 0.40);
    // A faint tooth over the sky and the hills. Their gradients are so smooth
    // that neighbouring 8-bit levels would otherwise show as bands once the
    // picture is magnified.
    fillTile(b, 'grain', 0, 0, W, SHORE, 0.02, 'overlay');

    // --- The lake -----------------------------------------------------------------
    // Water mirrors the sky upside down: the horizon colours lie along the far
    // shore, the cooler zenith comes towards the camera, all a little darker.
    var waterH = H - SHORE;
    g = b.createLinearGradient(0, SHORE, 0, H);
    g.addColorStop(0, '#e8ad6c');
    g.addColorStop(0.1, '#d8a778');
    g.addColorStop(0.36, '#b59b90');
    g.addColorStop(0.7, '#7e899b');
    g.addColorStop(1, '#55687e');
    b.fillStyle = g;
    b.fillRect(0, SHORE, W, waterH);
    b.save();
    b.beginPath();
    b.rect(0, SHORE, W, waterH);
    b.clip();
    // The path of sunlight: the water under the sun is warmer and brighter.
    softEllipse(b, SUN.x, SHORE + 10 * k, 250 * k, 440 * k, [255, 202, 122], 0.52);
    // Reflections of the nearer hills. Moving water smears a reflection
    // downwards, so each ridge is mirrored several times with a different
    // squash and little opacity: the copies add up to a soft-edged shape.
    for (i = 2; i < layers.length; i++) {
      var R = layers[i];
      for (var copy = 0; copy < 4; copy++) {
        var squash = 0.42 + copy * 0.16, mirror = [];
        for (j = 0; j < R.pts.length; j += 2) mirror.push([R.pts[j][0], SHORE + (SHORE - R.pts[j][1]) * squash]);
        fillPoly(b, mirror.concat([[W + 6, SHORE], [-6, SHORE]]), css(mul(R.col, 0.9), 0.085 + 0.04 * (i - 2)));
      }
    }
    b.restore();
    // Ripples: blotches stretched sideways, fine at the far shore and long and
    // lazy near the camera; then a second, finer set for the small waves.
    fillTileBands(b, 'mottle', W, SHORE, waterH, 0.5, 'overlay',
      [[6 * k, 0.35 * k], [10 * k, 0.8 * k], [16 * k, 1.6 * k], [26 * k, 3.2 * k]], [0, 0.12, 0.4, 1]);
    fillTileBands(b, 'ripple', W, SHORE, waterH, 0.10, 'source-over',
      [[2.5 * k, 0.16 * k], [4.5 * k, 0.4 * k], [8 * k, 0.85 * k], [13 * k, 1.7 * k]], [0, 0.12, 0.4, 1]);

    // The broken reflection of the sun: hundreds of small glints on the wave
    // faces, narrow and dense at the far shore, larger and sparser towards the
    // camera. The brighter ones are also light sources for the engine.
    // One glint is the sun mirrored in the face of a single small wave: a
    // sliver that runs out to a point at both ends and is fuller on its near
    // (lower) side. `skew` moves the fullest part off centre.
    function glint(ctx, cx, cy, half, thick, skew, style) {
      ctx.beginPath();
      ctx.moveTo(cx - half, cy);
      ctx.quadraticCurveTo(cx + skew, cy - 1.8 * thick, cx + half, cy);
      ctx.quadraticCurveTo(cx + skew, cy + 2.8 * thick, cx - half, cy);
      ctx.fillStyle = style;
      ctx.fill();
    }
    reseed(0xD986582D);
    for (i = 0; i < 760; i++) {
      var gt = Math.pow(rng(), 1.6), gy = SHORE + 3 * k + gt * waterH;
      var spread = (8 + 150 * Math.pow(gt, 0.85)) * k, off = rng.bell() * spread;
      var glen = (2 + 34 * Math.pow(gt, 1.15)) * rng.range(0.3, 1.3) * k, gth = (0.7 + 3.6 * gt) * rng.range(0.6, 1.2) * k;
      var power = clamp((1 - Math.abs(off) / spread) * rng.range(0.5, 1.25), 0, 1);   // strongest on the axis of the column
      var skew = (i % 7 / 6 - 0.5) * glen;             // which side is fuller simply cycles with the index
      // Pale at the core of the column, deeper gold towards its edges.
      glint(b, SUN.x + off, gy, glen * 1.15, gth, skew, css(mix([255, 204, 138], [255, 246, 218], power), 0.3 + 0.7 * power));
      if (power > 0.5) glint(e, SUN.x + off, gy, glen * 0.92, gth * 0.7, skew * 0.8, css(mul([255, 208, 138], 0.6 * power)));
    }
    // A band of mist lying on the water along the far shore.
    g = b.createLinearGradient(0, SHORE - 20 * k, 0, SHORE + 14 * k);
    g.addColorStop(0, css(HAZE, 0));
    g.addColorStop(0.6, css(HAZE, 0.44));
    g.addColorStop(1, css(HAZE, 0));
    b.fillStyle = g;
    b.fillRect(0, SHORE - 20 * k, W, 34 * k);

    // --- Foreground: the near bank, in silhouette ---------------------------------
    function bankY(px) {
      return H * (0.80 + 0.13 * smoothstep(0.05, 0.95, px / W)) +
        5 * k * Math.sin(px * 0.013 / k + 1.3) + 3 * k * Math.sin(px * 0.037 / k);
    }
    var bank = [];
    for (x = -8; x <= W + 8; x += 8) bank.push([x, bankY(x)]);
    bank.push([W + 8, H + 2], [-8, H + 2]);
    g = b.createLinearGradient(0, 0.8 * H, 0, H);
    g.addColorStop(0, '#221a11');
    g.addColorStop(1, '#0d0a07');
    fillPoly(b, bank, g);
    fillPoly(e, bank, '#000');                         // the bank hides the glints behind it

    // The lone tree. Limbs split recursively, bend a little and taper; the
    // outer generations carry leaf clusters. Leaves are stamped from a few
    // small pre-drawn sprites (thousands of ellipses in one path are slow),
    // loosely enough for the sky to show through the crown.
    reseed(0xCF7B1DC1);
    var limbs = [], twigs = [[], [], [], []], clusters = [];
    function grow(px, py, ang, len, wid, depth) {
      // Two half-steps with a slight turn between them: no limb is a straight stick.
      var a1 = ang + rng.range(-0.17, 0.17);
      var mx = px + Math.cos(ang) * len * 0.5, my = py + Math.sin(ang) * len * 0.5;
      var qx = mx + Math.cos(a1) * len * 0.5, qy = my + Math.sin(a1) * len * 0.5;
      var w1 = wid * 0.7;
      if (depth > 3) limbs.push([px, py, mx, my, qx, qy, wid, w1]);
      else twigs[depth].push([px, py, mx, my, qx, qy]);
      if (depth <= 3) clusters.push([qx, qy, depth]);
      if (depth === 0) return;
      var kids = rng.chance(depth > 4 ? 0.5 : 0.22) ? 3 : 2;
      for (var c = 0; c < kids; c++) {
        var dir = kids === 2 ? (c ? 1 : -1) : c - 1;
        var a2 = clamp(a1 + dir * rng.range(0.3, 0.62) + rng.range(-0.12, 0.12), -Math.PI + 0.06, -0.06);
        grow(qx, qy, a2, len * rng.range(0.64, 0.82), w1, depth - 1);
      }
    }
    var treeX = 0.265 * W, treeY = bankY(treeX) + 8 * k;
    grow(treeX, treeY, -Math.PI / 2 - 0.05, 178 * k, 30 * k, 7);

    // Thick limbs as tapered polygons, all in one path.
    var BARK = '#17110b';
    function offset(ax, ay, bx, by, cx, cy, half) {      // point c pushed sideways from the direction a -> b
      var dx = bx - ax, dy = by - ay, d = Math.sqrt(dx * dx + dy * dy) || 1;
      return [cx - dy / d * half, cy + dx / d * half];
    }
    b.beginPath();
    for (i = 0; i < limbs.length; i++) {
      var m = limbs[i], wm = (m[6] + m[7]) / 2;
      var p1 = offset(m[0], m[1], m[2], m[3], m[0], m[1], m[6] / 2), p2 = offset(m[0], m[1], m[4], m[5], m[2], m[3], wm / 2);
      var p3 = offset(m[2], m[3], m[4], m[5], m[4], m[5], m[7] / 2), p4 = offset(m[2], m[3], m[4], m[5], m[4], m[5], -m[7] / 2);
      var p5 = offset(m[0], m[1], m[4], m[5], m[2], m[3], -wm / 2), p6 = offset(m[0], m[1], m[2], m[3], m[0], m[1], -m[6] / 2);
      b.moveTo(p1[0], p1[1]); b.lineTo(p2[0], p2[1]); b.lineTo(p3[0], p3[1]);
      b.lineTo(p4[0], p4[1]); b.lineTo(p5[0], p5[1]); b.lineTo(p6[0], p6[1]);
      b.closePath();
    }
    b.fillStyle = BARK;
    b.fill();
    // Joints and the root flare are filled as separate paths: sub-paths wound
    // the other way would punch holes where they overlap the limbs.
    b.beginPath();
    for (i = 0; i < limbs.length; i++) {
      b.moveTo(limbs[i][4] + limbs[i][7] / 2, limbs[i][5]);
      b.arc(limbs[i][4], limbs[i][5], limbs[i][7] / 2, 0, TAU);
    }
    b.fill();
    b.beginPath();
    b.moveTo(treeX - 36 * k, treeY + 6 * k);
    b.quadraticCurveTo(treeX - 16 * k, treeY - 8 * k, treeX - 15 * k, treeY - 74 * k);
    b.lineTo(treeX + 12 * k, treeY - 74 * k);
    b.quadraticCurveTo(treeX + 15 * k, treeY - 10 * k, treeX + 42 * k, treeY + 6 * k);
    b.closePath();
    b.fillStyle = BARK;
    b.fill();
    // Thin twigs: one stroked path per generation.
    b.strokeStyle = BARK;
    b.lineCap = 'round';
    for (i = 0; i < 4; i++) {
      b.beginPath();
      for (j = 0; j < twigs[i].length; j++) {
        var tw = twigs[i][j];
        b.moveTo(tw[0], tw[1]);
        b.quadraticCurveTo(tw[2], tw[3], tw[4], tw[5]);
      }
      b.lineWidth = Math.max(1, 30 * k * Math.pow(0.7, 7 - i) * 0.85);
      b.stroke();
    }

    // Leaf sprites: a loose handful of small leaves on a transparent tile.
    var SPR = Math.round(72 * k);
    function leafSprite(style, seed) {
      var c = scratchCanvas(SPR, SPR), s = c.getContext('2d'), lr = makeRng(seed);
      s.fillStyle = style;
      s.beginPath();
      for (var n = 0; n < 11; n++) {
        var ax = SPR / 2 + lr.bell() * SPR * 0.36, ay = SPR / 2 + lr.bell() * SPR * 0.3;
        var ar = lr.range(3, 7.5) * k, rot = lr.range(-1, 1);
        s.moveTo(ax + ar * Math.cos(rot), ay + ar * Math.sin(rot));
        s.ellipse(ax, ay, ar, ar * lr.range(0.42, 0.7), rot, 0, TAU);
      }
      s.fill();
      return c;
    }
    var darkLeaves = [leafSprite('#19150b', 1), leafSprite('#19150b', 2), leafSprite('#1d180c', 3)];
    var goldLeaves = [leafSprite('#9c6a28', 4), leafSprite('#b07a30', 5)];
    function stamp(sprite, cx, cy, size, squash) {
      var a = rng() * TAU, co = Math.cos(a) * size, si = Math.sin(a) * size;
      b.setTransform(co, si, -si * squash, co * squash, cx, cy);
      b.drawImage(sprite, -SPR / 2, -SPR / 2);
    }
    for (i = 0; i < clusters.length; i++) {
      var cl = clusters[i];
      if (cl[2] > 1 && rng.chance(0.45)) continue;        // inner clusters are sparser
      stamp(darkLeaves[i % 3], cl[0] + rng.bell() * 12 * k, cl[1] + rng.bell() * 9 * k, rng.range(0.7, 1.25), 0.85);
    }
    // Leaves on the sunward rim are backlit: translucent dull gold, mixed
    // with dark ones so that they do not form a patch.
    b.globalAlpha = 0.42;
    for (i = 0; i < clusters.length; i++) {
      var cg = clusters[i], sunward = clamp((cg[0] - treeX - 30 * k) / (260 * k), 0, 1);
      if (cg[2] > 1 || !rng.chance(sunward * 0.36)) continue;
      stamp(goldLeaves[i % 2], cg[0] + 8 * k + rng.bell() * 10 * k, cg[1] + rng.bell() * 8 * k, rng.range(0.5, 0.85), 0.85);
    }
    b.globalAlpha = 1;
    b.setTransform(1, 0, 0, 1, 0, 0);

    // Grasses along the bank. Blades are drawn in batches (one path per
    // batch); a thin batch of backlit blades glows gold among the dark ones.
    reseed(0x061946F3);
    function blades(n, minH, maxH, depth) {
      var list = [];
      for (var m = 0; m < n; m++) {
        var bx = rng() * W;
        var clump = 0.55 + 0.45 * Math.sin(bx * 0.009 / k + 2.0) * Math.sin(bx * 0.0031 / k + 0.4);
        var by = bankY(bx) + rng.range(-2, depth) * k, hgt = rng.range(minH, maxH) * k * (0.5 + clump);
        var lean = (rng.bell() * 0.55 + 0.16) * hgt;
        list.push([bx, by, bx + lean * 0.22, by - hgt * 0.62, bx + lean, by - hgt]);
      }
      return list;
    }
    function strokeBlades(ctx, list, style, width) {
      ctx.beginPath();
      for (var m = 0; m < list.length; m++) {
        ctx.moveTo(list[m][0], list[m][1]);
        ctx.quadraticCurveTo(list[m][2], list[m][3], list[m][4], list[m][5]);
      }
      ctx.strokeStyle = style;
      ctx.lineWidth = width;
      ctx.lineCap = 'round';
      ctx.stroke();
    }
    var batches = [
      [blades(560, 22, 74, 30), '#17120b', 2.2 * k],
      [blades(420, 36, 112, 22), '#1b150d', 1.5 * k],
      [blades(170, 44, 124, 14), 'rgba(214,150,70,0.8)', 1.1 * k],
      [blades(240, 28, 96, 26), '#120e09', 1.3 * k]
    ];
    // Blades in front of the sun's reflection hide the glints behind them, so
    // they are drawn in black on the emissive layer too. Blades elsewhere have
    // nothing to hide there, and leaving them out halves the cost of the grass
    // where the canvas is rasterised in software.
    var glintReach = 360 * k;   // half the width of the reflection (200 px) plus the longest lean of a blade
    function overGlints(list) {
      return list.filter(function (blade) { return Math.abs(blade[0] - SUN.x) < glintReach; });
    }
    for (i = 0; i < batches.length; i++) {
      strokeBlades(b, batches[i][0], batches[i][1], batches[i][2]);
      strokeBlades(e, overGlints(batches[i][0]), '#000', batches[i][2]);
    }
    // Reeds with seed heads, most of them in a clump that frames the right edge.
    for (i = 0; i < 46; i++) {
      var rx0 = rng.chance(0.7) ? W * rng.range(0.87, 1.0) : W * rng.range(0.02, 0.8);
      if (Math.abs(rx0 - treeX) < 80 * k) rx0 += 170 * k;           // keep reeds off the trunk
      var ry0 = bankY(rx0) + rng.range(4, 26) * k, rh = rng.range(120, 250) * k, rl = (rng.bell() * 0.2 + 0.06) * rh;
      var gold = rng.chance(0.25), reedStyle = gold ? 'rgba(206,144,66,0.85)' : '#140f09';
      var tipX = rx0 + rl, tipY = ry0 - rh;
      for (j = 0; j < 2; j++) {
        var ctx = j ? e : b, style = j ? '#000' : reedStyle;
        ctx.strokeStyle = style;
        ctx.fillStyle = style;
        ctx.lineWidth = 1.6 * k;
        ctx.beginPath();
        ctx.moveTo(rx0, ry0);
        ctx.quadraticCurveTo(rx0 + rl * 0.2, ry0 - rh * 0.6, tipX, tipY);
        ctx.stroke();
        ctx.beginPath();
        ctx.ellipse(tipX - rl * 0.04, tipY + 16 * k, 3 * k, 13 * k, Math.atan2(rl, rh) * 0.8, 0, TAU);
        ctx.fill();
      }
    }

    return { base: base, emissive: emissive };
  }

  // ---------------------------------------------------------------------------
  // Scene 3. Test target (1200 x 1500) — colour and neutrals
  //
  // Makers of film profiles shoot charts like this one. Unlike the other two
  // scenes it is meant to be measured, so the light is even and everything on
  // the card is flat, the card included: it is the place to read the engine's
  // grain and to probe 18 % grey. Only the backdrop carries a little texture.
  // Every grey is exactly neutral (R = G = B).
  // ---------------------------------------------------------------------------

  // The classic 24 patches, as sRGB code values: natural colours, mixed
  // colours, primaries and secondaries, and a grey row. (Published tables
  // give two of the greys a blue one level low; here the row is neutral.)
  var CHART = [
    [115, 82, 68], [194, 150, 130], [98, 122, 157], [87, 108, 67], [133, 128, 177], [103, 189, 170],
    [214, 126, 44], [80, 91, 166], [193, 90, 99], [94, 60, 108], [157, 188, 64], [224, 163, 46],
    [56, 61, 150], [70, 148, 73], [175, 54, 60], [231, 199, 31], [187, 86, 149], [8, 133, 161],
    [243, 243, 243], [200, 200, 200], [160, 160, 160], [122, 122, 122], [85, 85, 85], [52, 52, 52]
  ];
  // Six skin tones, light to dark.
  var SKIN = [[244, 214, 196], [233, 190, 164], [212, 160, 126], [176, 122, 88], [128, 82, 56], [78, 50, 36]];

  var SANS = 'system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif';

  // Text with manual letter-spacing (ctx.letterSpacing is too new to rely on).
  // align: 'left' | 'center' | 'right'.
  function spacedText(ctx, text, x, y, tracking, align) {
    var widths = [], total = 0, n;
    for (n = 0; n < text.length; n++) {
      widths.push(ctx.measureText(text.charAt(n)).width);
      total += widths[n] + (n ? tracking : 0);
    }
    var cx = align === 'right' ? x - total : align === 'center' ? x - total / 2 : x;
    ctx.textAlign = 'left';
    for (n = 0; n < text.length; n++) {
      ctx.fillText(text.charAt(n), cx, y);
      cx += widths[n] + tracking;
    }
  }

  // `gain` is the scene's emissiveGain: the steps and dots that are brighter
  // than white are computed from it.
  function paintTarget(W, H, gain) {
    var base = makeCanvas(W, H), emissive = blackCanvas(W, H);
    var b = base.getContext('2d'), e = emissive.getContext('2d');
    var k = W / 1200;                                   // the scene was designed at 1200 x 1500
    var GREY18 = Math.round(linearToSrgb8(0.18));       // 18 % reflectance = sRGB 118
    var INK = 'rgba(18,18,18,0.82)', INK_SOFT = 'rgba(18,18,18,0.58)';
    var i, g;

    // --- Backdrop and card ------------------------------------------------------
    b.fillStyle = '#1b1b1b';
    b.fillRect(0, 0, W, H);
    fillTile(b, 'mottle', 0, 0, W, H, 0.35, 'overlay', 5 * k);   // grey noise under 'overlay' leaves neutral colours neutral
    var m = 26 * k;                                     // backdrop visible around the card
    for (i = 6; i >= 1; i--) {                          // soft contact shadow: stacked outlines, no blur filter
      roundRect(b, m - i * 1.5 * k, m - i * 1.2 * k + 5 * k, W - 2 * m + i * 3 * k, H - 2 * m + i * 2.4 * k, 12 * k);
      b.fillStyle = 'rgba(0,0,0,0.10)';
      b.fill();
    }
    roundRect(b, m, m, W - 2 * m, H - 2 * m, 9 * k);
    b.fillStyle = css([GREY18, GREY18, GREY18]);       // flat on purpose, see the note above the scene
    b.fill();

    var X0 = 70 * k, CW = W - 2 * X0;                   // content column

    function label(text, x, y, size, weight, style, tracking, align) {
      b.font = weight + ' ' + (size * k).toFixed(1) + 'px ' + SANS;
      b.fillStyle = style;
      b.textBaseline = 'alphabetic';
      spacedText(b, text, x, y, tracking * k, align || 'left');
    }

    // A colour chip glued to the card: flat colour, a hair of shadow below.
    function chip(x, y, w, h, col) {
      b.fillStyle = 'rgba(0,0,0,0.20)';
      b.fillRect(x - 0.5 * k, y + 1.5 * k, w + k, h + k);
      b.fillStyle = css(col);
      b.fillRect(x, y, w, h);
    }

    // --- Header -------------------------------------------------------------------
    label('МИШЕНЬ · 18% СЕРЫЙ', X0, 100 * k, 31, '600', INK, 1.2);
    label('DARKSLIDE', X0 + CW, 84 * k, 15, '700', INK, 3.2, 'right');
    label('цвета заданы в sRGB', X0 + CW, 104 * k, 12.5, '400', INK_SOFT, 0.3, 'right');
    b.fillStyle = 'rgba(18,18,18,0.45)';
    b.fillRect(X0, 120 * k, CW, 1.5 * k);

    // --- 6 x 4 colour chart ---------------------------------------------------------
    var pw = 160 * k, ph = 132 * k, gapX = 20 * k, gapY = 22 * k, top = 152 * k;
    for (i = 0; i < 24; i++) {
      var col = i % 6, row = Math.floor(i / 6);
      var px = X0 + col * (pw + gapX), py = top + row * (ph + gapY);
      chip(px, py, pw, ph, CHART[i]);
      label((i < 9 ? '0' : '') + (i + 1), px, py + ph + 14 * k, 10.5, '500', INK_SOFT, 0.8);
    }
    var y = top + 4 * (ph + gapY) + 20 * k;             // running baseline for the sections below

    // --- Skin tones -------------------------------------------------------------------
    label('ТОНА КОЖИ', X0, y, 12.5, '600', INK, 2.2);
    label('от светлого к тёмному', X0 + CW, y, 12.5, '400', INK_SOFT, 0.3, 'right');
    y += 12 * k;
    for (i = 0; i < 6; i++) chip(X0 + i * (pw + gapX), y, pw, 96 * k, SKIN[i]);
    y += 96 * k + 40 * k;

    // (Order matters: the hue ramp separates the colour patches and skin tones
    // from the grey scale and the dots, whose glow would otherwise spill on them.)

    // --- Hue ramp ---------------------------------------------------------------------
    // Hue runs left to right; top to bottom the colour thins out towards
    // white, so smoothness can be judged in both directions.
    label('ЦВЕТОВОЙ ТОН · ПЛАВНЫЙ ПЕРЕХОД', X0, y, 12.5, '600', INK, 2.2);
    y += 12 * k;
    var rh = 84 * k;
    b.fillStyle = 'rgba(0,0,0,0.20)';
    b.fillRect(X0 - 0.5 * k, y + 1.5 * k, CW + k, rh + k);
    g = b.createLinearGradient(X0, 0, X0 + CW, 0);
    for (i = 0; i <= 12; i++) g.addColorStop(i / 12, 'hsl(' + (i * 30) + ',100%,50%)');
    b.fillStyle = g;
    b.fillRect(X0, y, CW, rh);
    g = b.createLinearGradient(0, y, 0, y + rh);
    g.addColorStop(0, 'rgba(255,255,255,0)');
    g.addColorStop(0.45, 'rgba(255,255,255,0)');
    g.addColorStop(1, 'rgba(255,255,255,0.62)');
    b.fillStyle = g;
    b.fillRect(X0, y, CW, rh);
    y += rh + 40 * k;

    // --- Grey scale: 12 steps, one stop apart ---------------------------------------
    // The stops are counted in the scene light the engine works with (see
    // "How the film engine reads a scene"), because that is what a film look
    // is applied to; seen as a plain sRGB picture the steps of the base layer
    // are 1.25 stops apart. Steps 1..9 run from -8 EV up to paper white
    // inside the base layer. Steps 10..12 are one, two and three stops ABOVE
    // white: the base is white there and the emissive layer adds the rest,
    // which for a step n stops over white is (2^n - 1) times white.
    label('СЕРАЯ ШКАЛА · 12 СТУПЕНЕЙ ПО 1 EV', X0, y, 12.5, '600', INK, 2.2);
    label('три верхние ярче белого', X0 + CW, y, 12.5, '400', INK_SOFT, 0.3, 'right');
    y += 12 * k;
    var sw = CW / 12, sh = 80 * k;
    b.fillStyle = 'rgba(0,0,0,0.20)';
    b.fillRect(X0 - 0.5 * k, y + 1.5 * k, CW + k, sh + k);
    for (i = 0; i < 12; i++) {
      var ev = i - 8, light = SCENE_WHITE * Math.pow(2, ev);            // this step, in stops from white and as scene light
      var v = ev <= 0 ? Math.round(linearToSrgb8(baseLinearFor(light))) : 255;
      var x0 = Math.round(X0 + i * sw), x1 = Math.round(X0 + (i + 1) * sw);
      b.fillStyle = css([v, v, v]);
      b.fillRect(x0, y, x1 - x0, sh);
      if (ev > 0) {
        var ve = Math.round(linearToSrgb8((light - SCENE_WHITE) / gain));
        e.fillStyle = css([ve, ve, ve]);
        e.fillRect(x0, y, x1 - x0, sh);
      }
      label((ev > 0 ? '+' : ev < 0 ? '\u2212' : '') + Math.abs(ev), (x0 + x1) / 2, y + sh + 17 * k, 11.5,
        ev === 0 ? '700' : '500', ev > 0 ? INK : INK_SOFT, 0.4, 'center');
    }
    // Notches at the step boundaries, like on a printed step wedge. In the
    // base layer the four brightest steps are the same white, so without the
    // notches they would read as one long patch.
    for (i = 1; i < 12; i++) {
      var nx = Math.round(X0 + i * sw) - Math.round(k);
      b.fillStyle = i > 8 ? 'rgba(0,0,0,0.42)' : 'rgba(255,255,255,0.30)';
      b.fillRect(nx, y, 2 * k, 7 * k);
      b.fillRect(nx, y + sh - 7 * k, 2 * k, 7 * k);
    }
    // A hairline round the strip, just outside the steps: the step two stops
    // under white is 18 % grey, the same as the card, and would otherwise
    // look like a gap in the scale.
    b.strokeStyle = 'rgba(18,18,18,0.55)';
    b.lineWidth = k;
    b.strokeRect(X0 - 0.5 * k, y - 0.5 * k, CW + k, sh + k);
    // A bracket under the three steps that are brighter than white.
    b.fillStyle = INK;
    b.fillRect(Math.round(X0 + 9 * sw) + 3 * k, y + sh + 24 * k, 3 * sw - 6 * k, 1.5 * k);
    y += sh + 62 * k;

    // --- Specular dots ----------------------------------------------------------------
    // Three pinpoint highlights on black, the cleanest place to read the size
    // and colour of halation. White in the base plus the emissive layer makes
    // them 16 times brighter than paper white (four stops over) in scene light.
    var DOTS_OVER_WHITE = 16;
    var dotLight = Math.round(linearToSrgb8(SCENE_WHITE * (DOTS_OVER_WHITE - 1) / gain));
    label('БЛИКИ · ТРИ ТОЧКИ НА ЧЁРНОМ', X0, y, 12.5, '600', INK, 2.2);
    label('в ' + DOTS_OVER_WHITE + ' раз ярче белого', X0 + CW, y, 12.5, '400', INK_SOFT, 0.3, 'right');
    y += 12 * k;
    var bh = H - m - 46 * k - y;                        // the panel takes what is left above the footer
    b.fillStyle = 'rgba(0,0,0,0.20)';
    b.fillRect(X0 - 0.5 * k, y + 1.5 * k, CW + k, bh + k);
    b.fillStyle = '#0b0b0b';
    b.fillRect(X0, y, CW, bh);
    var radii = [3.5, 8, 17];
    for (i = 0; i < 3; i++) {
      var dx = X0 + CW * (0.2 + 0.3 * i), dy = y + bh * 0.46, dr = radii[i] * k;
      fillEllipse(b, dx, dy, dr, dr, '#ffffff');
      fillEllipse(e, dx, dy, dr, dr, css([dotLight, dotLight, dotLight]));
      b.font = '500 ' + (11.5 * k).toFixed(1) + 'px ' + SANS;
      b.fillStyle = 'rgba(255,255,255,0.34)';
      spacedText(b, '\u00D8 ' + (radii[i] * 2) + ' px', dx, y + bh - 12 * k, 0.4 * k, 'center');
    }

    // --- Footer and corner marks ---------------------------------------------------------
    label('КАРТА: 18% ОТРАЖЕНИЯ · sRGB ' + GREY18 + ' ' + GREY18 + ' ' + GREY18, X0, H - m - 20 * k, 11, '500', INK_SOFT, 1.4);
    label('DARKSLIDE · ТЕСТОВАЯ МИШЕНЬ', X0 + CW, H - m - 20 * k, 11, '500', INK_SOFT, 1.4, 'right');
    b.fillStyle = 'rgba(18,18,18,0.6)';
    var c0 = m + 16 * k, c1 = W - m - 16 * k, r0 = m + 16 * k, r1 = H - m - 16 * k, cl = 15 * k, ct = 1.5 * k;
    b.fillRect(c0, r0, cl, ct); b.fillRect(c0, r0, ct, cl);
    b.fillRect(c1 - cl, r0, cl, ct); b.fillRect(c1 - ct, r0, ct, cl);
    b.fillRect(c0, r1 - ct, cl, ct); b.fillRect(c0, r1 - cl, ct, cl);
    b.fillRect(c1 - cl, r1 - ct, cl, ct); b.fillRect(c1 - ct, r1 - cl, ct, cl);

    return { base: base, emissive: emissive };
  }

  // ---------------------------------------------------------------------------
  // Registry
  // ---------------------------------------------------------------------------

  // A scene is painted on the first render() and then cached: the editor asks
  // for the same scene many times. release() drops the cached canvases (about
  // 15 MB per scene) once the engine has uploaded them, or to force a repaint.
  //
  // For the app: painting is the one slow call in this file. On a fast laptop
  // a scene takes about 15 ms where the browser draws canvases on the GPU and
  // about 125 ms where it rasterises them in software, and a phone is several
  // times slower than that. So paint the opening scene while the loader is
  // still on screen and the other two when the page is idle, never inside
  // the tap that picks a scene; and call release() once the engine has taken
  // the layers, so that the canvases are not kept twice.
  function defineScene(id, name, hint, width, height, emissiveGain, painter) {
    var cached = null;
    return {
      id: id,
      name: name,
      hint: hint,
      width: width,
      height: height,
      render: function () {
        if (!cached) {
          var layers;
          try {
            layers = painter(width, height, emissiveGain);
          } finally {
            freeScratch();
          }
          cached = {
            base: layers.base,            // sRGB photograph without any glow
            emissive: layers.emissive,    // light sources only, on black
            emissiveGain: emissiveGain,   // linear multiplier the engine applies to `emissive`
            expand: EXPAND,               // see "How the film engine reads a scene"
            undoContrast: UNDO_CONTRAST,
            width: width,
            height: height
          };
        }
        return cached;
      },
      release: function () { cached = null; }
    };
  }

  FilmLab.scenes = [
    defineScene('night', 'Ночная улица',
      'Ореолы вокруг фонарей и неона, яркие света на тёмном.',
      1200, 1600, 24, paintNight),
    defineScene('golden', 'Золотой час',
      'Плавные тональные переходы и мягкий спад в светах.',
      1620, 1080, 32, paintGolden),
    defineScene('target', 'Мишень',
      'Точность цвета, нейтральные серые и оттенки кожи.',
      1200, 1500, 16, paintTarget)
  ];
})();
