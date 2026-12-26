/*
 * FilmLab engine ("Darkslide" prototype): turns a photo into a film print in real time.
 *
 * The picture goes through the same stations as on real film:
 *
 *   source     an sRGB picture, read back into scene light (undo the display contrast,
 *              re-expand clipped highlights, add the optional layer of light sources)
 *   camera     exposure, white balance, lens vignette
 *   glow       halation (light bounced back from the film base, a tight red halo) and
 *              bloom (a wide veil), both taken from a small blur pyramid
 *   film       three layers with their own sensitivities and characteristic curves,
 *              grain in the developed density, inter-layer coupling
 *   print      negative and black-and-white film are exposed onto paper through an
 *              enlarger; slide film is projected as it is
 *   display    sRGB encoding, dither, cross-fade with the untouched original (look
 *              strength, and the compare view)
 *
 * Film and print come in two models. 'hand', the one of every film unless its record says otherwise, is the
 * curves and matrices below. A record with model: 'profile' (js/profiles.js) is developed from the measured
 * profile it names: its curves, dyes, paper and light are the tables of js/spectral.js, and a shader of its
 * own reads them (FS_DEVELOP_TABLES). Source, camera, the shape of the glow and the display are shared.
 *
 * Structure of this file:
 *   1. the model    plain JavaScript maths, the reference for the shader (FilmLab.model)
 *   2. test looks   three reference films and two papers (FilmLab.TEST_LOOKS)
 *   3. shaders      GLSL ES 3.00; those named TABLES belong to films from measured profiles
 *   4. the engine   FilmLab.createEngine(canvas, options)
 *
 * Classic script, no dependencies. It also loads in Node (nothing touches window,
 * document or WebGL until createEngine is called), so the model can be unit-tested.
 *
 *
 * THE PUBLIC API
 *
 *   FilmLab.createEngine(canvas, options) -> engine     options: see createEngine, section 4
 *   FilmLab.DEFAULT_PARAMS                               the parameters and their defaults
 *   FilmLab.TEST_LOOKS                                   { films: [neg, slide, bw], papers: [colour, bwPaper] }
 *   FilmLab.model                                        the per-pixel maths in JavaScript (see section 1)
 *   FilmLab.REV                                          rises when the same settings give another picture or another
 *                                                        table; what is stored from a rendering carries it (engine.rev)
 *
 * The engine's calls, with what one call costs. The times were measured on a laptop (Apple
 * M4 Pro, Chrome, a canvas of 1200 x 900 CSS px at pixel ratio 2, pictures of 4096 x 2731
 * and 4000 x 3000 px with a layer of light sources). Phones have not been measured; expect
 * several times more. "Reads back" means the call fetches pixels from the GPU and the page
 * stands still until the GPU has finished everything it was given: fine after a slider is
 * released or a film is chosen, not in every frame of a drag.
 *
 * Settings. They never draw: call render() or requestRender() afterwards. All but
 * setSource cost nothing to speak of.
 *
 *   setSource(source)            a new picture: { base, emissive, emissiveGain, expand,
 *                                undoContrast, width, height }. Uploads it and builds its
 *                                reduced copies, the one slow setter: 15 to 20 ms from
 *                                ImageBitmaps, 8 ms from canvases. Throws when base is
 *                                missing or empty (the picture that was there stays) and
 *                                when the upload fails (the engine then has none)
 *   hasSource() -> boolean       is there a picture? false before the first setSource,
 *                                after a failed upload, after 'sourcelost' and after dispose
 *   setLook({ film, paper })     a missing member keeps the current one
 *   setParams(partial)           merges into the current parameters
 *   getParams() -> params        a copy
 *   setStrength(s)               how much of the look the picture carries, 0..1 (default 1,
 *                                clamped, what is not a number is ignored):
 *                                mix(original, developed, s) of display values. Stays until
 *                                set again; applies to the canvas, exports and the
 *                                histogram, not to thumbnails
 *   getStrength() -> number
 *   setCompare(t)                a look at the original, on the canvas only: 0 the result,
 *                                1 the original. Shown = mix(mix(original, developed,
 *                                strength), original, compare)
 *   setView({ zoom, cx, cy })    zoom 1 fits the image; cx, cy (0..1) is the image point at
 *                                the centre. Clamped: the image cannot leave the canvas
 *   getView() -> { zoom, cx, cy, minZoom, maxZoom }
 *   imageRect() -> { x, y, width, height }   where the image sits, CSS px in the canvas
 *   setPadding(p)                CSS px kept free around the image at zoom 1: a number, or
 *                                { top, right, bottom, left }
 *   resize()                     call when the CSS size of the canvas has changed
 *   setPixelRatio(r)             cap of the backing store in device pixels per CSS px,
 *                                0.5..2: draw at 1 to 1.5 while a slider or a gesture moves
 *                                and at 2 when it rests. View, look and parameters stay.
 *                                Requests a frame itself when the backing store changes;
 *                                the new store costs 1 to 4 ms, so do not switch per frame
 *   onChange = function (kind)   a property to set. kind is 'lost' (the WebGL context is
 *                                gone), then either 'restored' (everything is rebuilt, a
 *                                frame is requested) or 'sourcelost' (rebuilt, but the
 *                                picture could not be uploaded again: hasSource() is false,
 *                                the background is drawn, call setSource again)
 *   isLost() -> boolean          true while the context is lost
 *   info() -> { glowTargets, glowSize, mipmaps, maxTextureSize, renderer, backingStore,
 *               pixelRatio, pixelRatioCap, tables }
 *   rev                          FilmLab.REV
 *   dispose()                    frees everything; the engine is unusable afterwards
 *
 * Drawing. Nothing is read back, the call returns before the GPU has finished.
 *
 *   render()                     one frame now: 1.5 to 2 ms for 2400 x 1800 px (1.1 ms at
 *                                pixel ratio 1.5, 0.6 ms at 1), 2 to 3 ms when the glow
 *                                has to be built again first (exposure, white balance,
 *                                vignette, halation radius or the picture changed)
 *   requestRender()              one frame at the next animation frame, however often it
 *                                is called before that
 *
 * Reading back. Each call blocks until the GPU is done.
 *
 *   renderThumb({ film, paper, size, params }) -> ImageData
 *                                one thumbnail of the centre crop (film or paper left out:
 *                                the current one; size 96 by default): 0.3 to 0.5 ms
 *   renderThumbs(list, { size }) -> ImageData[]
 *                                a thumbnail for each { film, paper, params } of the list,
 *                                each the same as renderThumb gives, drawn on one sheet
 *                                and read back together: 1 ms for 12 or for 20 of 96 px,
 *                                2 ms when their glow settings differ (one by one: 4 ms
 *                                for 12, 7 ms for 20). One read for any list whose sheet
 *                                stays within 2048 px: 441 of 96 px, 49 of 288 px
 *   readHistogram() -> { l, r, g, b }   four Uint32Array(64) of the picture as exported,
 *                                from a render of 256 px: 0.6 ms
 *   exportCanvas(maxEdge) -> canvas     the picture as a 2D canvas, rendered in tiles of
 *                                1024 px: 40 to 50 ms for 12 megapixels (12 tiles), in one go
 *   exportAsync({ maxEdge, onProgress, signal }) -> Promise of the same canvas
 *                                one tile in each task (4 ms, 12 at most) and the page's
 *                                turn between them (timers: 4 to 5 ms each), so the page
 *                                stays alive: 105 ms in all. onProgress(0..1) after each
 *                                tile; rejects with an 'AbortError' when signal aborts
 *                                and with an Error when the context is lost on the way.
 *                                A plain number in place of the object is taken as maxEdge
 *
 * Things to know:
 *
 *   The canvas keeps no copy of a frame (preserveDrawingBuffer is false). Whatever copies
 *   the canvas (drawImage, toBlob, toDataURL, createImageBitmap, readPixels) must do so in
 *   the same task as render(), right after it. Later the canvas reads as empty. For a file
 *   use exportCanvas or exportAsync: they do not go through the canvas.
 *
 *   A backing store of another size is an empty one. After resize() draw in the same task:
 *   in a ResizeObserver callback call render(), not requestRender() (the animation
 *   callbacks of that frame have run already). setPixelRatio() asks for the frame itself;
 *   inside an animation-frame callback follow it with render(), or the canvas is empty
 *   for one frame.
 *
 *   The object given to setSource is not copied. It is read again when a lost context comes
 *   back, so base and emissive must stay alive and unchanged while they are the source: an
 *   ImageBitmap that was closed or a canvas set to 0 x 0 ends in 'sourcelost'.
 *
 *   Thumbnails take halation, bloom and vignette from their film's defaults, exposure and
 *   white balance from the current parameters; no grain, full strength. When their glow
 *   differs from the canvas they use a pyramid of their own, so neither rebuilds the other's.
 *
 *   exportCanvas, exportAsync and readHistogram take the look strength and leave the
 *   compare fade out. An asynchronous export keeps the look, parameters and strength it
 *   started with; replacing the source or losing the context ends it with an Error.
 *   Its tiles are paced by timers, which browsers slow down to about one a second in a
 *   tab that is not visible.
 *
 *   Without a picture or without a context the calls that return pixels say so: renderThumb,
 *   renderThumbs and exportCanvas throw an Error with a readable message (also when the
 *   context goes while they run: no black thumbnails, no export with a hole), exportAsync
 *   rejects, readHistogram returns zeros. Everything else is harmless then.
 *
 * As implemented:
 *
 *   highlights    scene light is stretched by 1 + expand * 3 * (0.35 u^3 + 0.65 u^12), u from
 *                 0 at mid grey to 1 at display white, measured on luminance (a saturated
 *                 colour is not an overexposure)
 *   glow source   clipped pixels are boosted by 1 + expand * 10 * g^2 * lone only where a
 *                 neighbourhood of 1/12 of the long edge is darker: lamps glow, a sky does not
 *   halation      E = (mix(E, bloom, 0.35 * bloom) + gain * tint * H) / (1 + gain * tint),
 *                 gain = 0.15 * halation^1.5: a neutral field keeps its exposure, a
 *                 saturated one still shifts a little
 *   grain         added to the density, scaled by sqrt(dye): D for negatives, range - D for
 *                 slide film. Its lattice has 2200 / size cells along the long edge but
 *                 never more than there are output pixels: below that the grain is tied to
 *                 the pixel grid, so it changes with zoom, pixel ratio and export size
 *   print         the enlarger light is solved so that mid grey prints as mid grey;
 *                 film.cast shifts it by cast / (paper gamma after grade)
 *   slide film    has no print step: print is a plain gain, film.cast does nothing and
 *                 push is not balanced out (mid grey 0.043 at push -2, 0.44 at +2 on the
 *                 test slide film, held at 0.18 on negatives)
 *   view          zoom from 1 (fits) to max(8, eight screen pixels per image pixel). They
 *                 are counted on the backing store the canvas has at the screen's own ratio
 *                 (at most 2), whatever the cap is, so setPixelRatio never moves the limit.
 *                 An axis along which the image fits is centred, the other stops at the
 *                 padding line
 *   glow border   the glow targets read as mirrored beyond the frame: a lamp cut by the
 *                 border glows like the whole lamp inside the picture. A clipped line or
 *                 band that runs along the border counts double (itself and its mirror
 *                 image): a thin line glows 2 to 6 times as much as the same line inside,
 *                 a band of 3 to 5 % of the frame glows less (it passes for a larger area)
 *   8-bit glow    GPUs without float render targets store the glow as sqrt(v / range) in 8
 *                 bits, before exposure and white balance, filtered as light by hand
 *   profile films the glow targets hold the exposure of the film's three layers, not light: a sum of light is
 *                 exposed as the sum of its exposures, a blurred colour is not. Thumbnails, where one glow
 *                 serves many films, and 8-bit targets hold light, and the develop pass exposes what it reads.
 *                 A film's tables are made when it is first drawn, in the same call, and the page waits for them:
 *                 about 10 ms for a slide or on another paper, 30 ms on cinema print film, 5 ms on a paper that was
 *                 in use, 25 ms for the first of these films, whose shaders are compiled then; later 1.5 ms for each
 *                 new value of push or saturation and nothing for the other controls
 *   mipmaps       if a GPU's generateMipmap averages sRGB code values instead of light
 *                 (tested at start-up), the reduced copies are rendered level by level.
 *                 Both give the same copy where a level is exactly half the one above
 *                 (within 2/255). Where its size was odd they differ on edges and fine
 *                 lines: Chrome's generateMipmap takes one bilinear sample for each texel
 *                 there, the rendered copies average the whole area
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};

  // ===========================================================================
  // 1. The model
  // ===========================================================================

  // Rises when the same settings give another picture or another table. It is part of the keys of the tables, and belongs
  // to whatever is stored from a rendering for a later visit; what lives no longer than the page does without it.
  var REV = 1;

  var STOP = 0.30103;                              // one stop in log10 units
  var MID_GREY = 0.18;
  var MID_GREY_DENSITY = -Math.log10(MID_GREY);    // 0.7447: the print density that reads as mid grey
  var DEFAULT_UNDO_CONTRAST = 1.25;
  var DEFAULT_EMISSIVE_GAIN = 24;

  var DEFAULT_PARAMS = Object.freeze({
    exposure: 0,        // stops, -3..3
    temp: 0,            // -1 cool .. 1 warm
    tint: 0,            // -1 green .. 1 magenta
    push: 0,            // development, -2..2 (plus: more contrast, more grain)
    print: 0,           // stops, plus is lighter, -2..2
    grade: 0,           // paper grade, -1 soft .. 1 hard
    chroma: 0,          // -1..1
    grain: 0.3,         // 0..1
    grainSize: 1,       // 0.5..2
    halation: 0.25,     // 0..1
    halationRadius: 1,  // 0.5..2
    bloom: 0.1,         // 0..1
    vignette: 0         // 0..1
  });

  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }

  function num(v, fallback) { return (typeof v === 'number' && isFinite(v)) ? v : fallback; }

  // Reads a per-channel value: an array of three, or one number for all channels.
  function vec3(v, fallback) {
    if (typeof v === 'number' && isFinite(v)) return [v, v, v];
    if (v && v.length >= 3) return [num(v[0], fallback[0]), num(v[1], fallback[1]), num(v[2], fallback[2])];
    return [fallback[0], fallback[1], fallback[2]];
  }

  // Reads a 3 x 3 matrix given as three rows.
  function mat3(m, fallback) {
    if (!m || m.length < 3) return fallback;
    return [vec3(m[0], [1, 0, 0]), vec3(m[1], [0, 1, 0]), vec3(m[2], [0, 0, 1])];
  }

  var IDENTITY = [[1, 0, 0], [0, 1, 0], [0, 0, 1]];

  // A complete parameter set: the defaults, then 'base', then 'partial'. Unknown keys and
  // values that are not finite numbers are ignored.
  function mergeParams(base, partial) {
    var out = {}, k;
    for (k in DEFAULT_PARAMS) {
      out[k] = DEFAULT_PARAMS[k];
      if (base) out[k] = num(base[k], out[k]);
      if (partial) out[k] = num(partial[k], out[k]);
    }
    return out;
  }

  function smoothstep(a, b, x) {
    var t = clamp((x - a) / (b - a), 0, 1);
    return t * t * (3 - 2 * t);
  }

  function srgbToLinear(v) { return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }

  function linearToSrgb(v) { return v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055; }

  // softplus(v, k) = log(1 + exp(k v)) / k: a hinge with a rounded corner. k sets how tight
  // the corner is; far above it the function is v itself.
  function softplus(v, k) {
    var kv = k * v;
    return kv > 20 ? v : Math.log(1 + Math.exp(kv)) / k;
  }

  // Characteristic curve: density as a function of log exposure x. A straight line of slope g
  // that leaves density 0 at x = t, with a soft toe (kt) and a soft shoulder (ks) at density R.
  function curve(x, g, t, kt, ks, R) {
    var d = g * (x - t);
    d = softplus(d, kt);
    d = R - softplus(R - d, ks);
    return d;
  }

  // --- source and camera -----------------------------------------------------

  // Numbers derived from a source description ({ emissive, emissiveGain, expand, undoContrast }).
  function deriveSource(source) {
    var hasEmissive = !!(source && source.emissive);
    var undo = num(source && source.undoContrast, DEFAULT_UNDO_CONTRAST);
    if (!(undo > 0)) undo = DEFAULT_UNDO_CONTRAST;
    var expand = num(source && source.expand, hasEmissive ? 0 : 1);
    return {
      invContrast: 1 / undo,
      expand: Math.max(0, expand),
      emissiveGain: hasEmissive ? num(source.emissiveGain, DEFAULT_EMISSIVE_GAIN) : 0,
      // where display white lands once the contrast is undone: 0.71 with the default setting
      white: MID_GREY * Math.pow(1 / MID_GREY, 1 / undo)
    };
  }

  /*
   * How much of the light of a highlight the display rendering has hidden, as a weight
   * 0..1; u runs from 0 at mid grey to 1 at display white. A camera (or a raw converter)
   * squeezes the last stops below clipping into a shoulder, and this is the way back: a
   * gentle start in the light greys, then steeply more towards white. The two terms were
   * chosen so that a neutral film look hands highlights back about as it found them, with
   * a slope that only ever falls towards white (a soft roll-off, no flat spot followed by
   * a jump): code value 212 comes out 1.8 stops above mid grey, 235 at 2.6, 245 at 3.1,
   * 251 at 3.6 and white at 4.
   */
  function highlightWeight(u) {
    u = clamp(u, 0, 1);
    var u3 = u * u * u, u6 = u3 * u3;
    return 0.35 * u3 + 0.65 * u6 * u6;
  }

  // Scene light for one pixel: linear base colour (and, optionally, the linear emissive colour).
  function sceneLightDerived(s, rgb, emissive) {
    var L = [0, 0, 0], i;
    for (i = 0; i < 3; i++) {
      // undo the display rendering of a finished picture, pivoting on mid grey
      L[i] = MID_GREY * Math.pow(Math.max(rgb[i], 1e-6) / MID_GREY, s.invContrast);
    }
    // Clipped highlights held more light than the file kept: stretch them back out, up to
    // 4x at white. Luminance decides, not the largest channel: a saturated colour with one
    // channel at the limit is a colour, not an overexposure, and keeps its place.
    var y = 0.2126 * L[0] + 0.7152 * L[1] + 0.0722 * L[2];
    var k = 1 + s.expand * 3 * highlightWeight((y - MID_GREY) / (s.white - MID_GREY));
    for (i = 0; i < 3; i++) L[i] = L[i] * k + (emissive ? emissive[i] * s.emissiveGain : 0);
    return L;
  }

  // White balance gains, scaled so that the Rec.709 luminance of a neutral holds.
  function whiteBalance(params) {
    var r = Math.pow(2, 0.5 * params.temp);
    var g = Math.pow(2, -0.35 * params.tint);
    var b = Math.pow(2, -0.5 * params.temp);
    var y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
    return [r / y, g / y, b / y];
  }

  // Per-channel gain of the camera step: exposure times white balance.
  function cameraGain(params) {
    var wb = whiteBalance(params), k = Math.pow(2, params.exposure);
    return [wb[0] * k, wb[1] * k, wb[2] * k];
  }

  // Lens fall-off at squared distance r2 from the centre (a corner is 1).
  function vignetteFactor(amount, r2) {
    var f = 1 + 0.81 * r2;
    return 1 + amount * (1 / (f * f) - 1);
  }

  // --- film and paper --------------------------------------------------------

  /*
   * Everything the per-pixel maths needs, derived once from a look and a parameter set.
   * The JavaScript model and the shader uniforms both read this object, so the two cannot
   * drift apart. Missing optional fields fall back to neutral values; nothing is mutated.
   */
  function deriveLook(look, params) {
    var film = (look && look.film) || TEST_LOOKS.films[0];
    var slide = film.type === 'slide';
    var paper = slide ? null : ((look && look.paper) || TEST_LOOKS.papers[0]);
    var c = film.curve || {};
    var couple = film.couple || {};
    var speed = vec3(c.speed, [0, 0, 0]);
    var gamma = vec3(c.gamma, [0.62, 0.62, 0.62]);
    var push = params.push;
    var d = {
      slide: slide,
      sens: mat3(film.sens, IDENTITY),
      leOffset: [0, 0, 0],      // log exposure = log10(e) + leOffset
      gamma: [0, 0, 0],
      toe: vec3(c.toe, [-1.3, -1.3, -1.3]),
      range: vec3(c.range, [2.4, 2.4, 2.4]),
      toeK: num(c.toeK, 4),
      shoulderK: num(c.shoulderK, 3),
      sat: num(couple.sat, 1) * Math.pow(2, 0.5 * params.chroma),
      matrix: mat3(couple.matrix, null)
    };
    for (var i = 0; i < 3; i++) {
      // le = log10(e / 0.18) + speed - 0.2 stop per push step; pushing also steepens the curve
      d.leOffset[i] = MID_GREY_DENSITY + speed[i] - 0.2 * STOP * push;
      d.gamma[i] = gamma[i] * (1 + 0.16 * push);
    }
    if (slide) {
      d.slideGain = Math.pow(2, params.print);
    } else {
      d.paperGamma = num(paper.gamma, 2.4) * Math.pow(2, 0.5 * params.grade);
      d.paperRange = num(paper.range, 2.15);
      d.paperToeK = num(paper.toeK, 3.5);
      d.paperShoulderK = num(paper.shoulderK, 4);
      // black compensation: part of the paper's residual reflectance at maximum density is
      // subtracted, and the scale restored so that paper white stays 1
      d.blackOffset = num(paper.blackComp, 0) * Math.pow(10, -d.paperRange);
      d.blackScale = 1 / (1 - d.blackOffset);
      d.paperTone = vec3(paper.tone, [1, 1, 1]);
      d.paperBase = vec3(paper.base, [1, 1, 1]);
      d.printLight = solvePrintLight(d, vec3(film.cast, [0, 0, 0]), params.print);
    }
    return d;
  }

  // Film layers: exposure E (three channels) -> developed, coupled densities. No grain.
  function filmDensity(d, E) {
    var D = [0, 0, 0], i;
    for (i = 0; i < 3; i++) {
      var e = d.sens[i][0] * E[0] + d.sens[i][1] * E[1] + d.sens[i][2] * E[2];
      var le = Math.log10(Math.max(e, 1e-5)) + d.leOffset[i];
      D[i] = curve(le, d.gamma[i], d.toe[i], d.toeK, d.shoulderK, d.range[i]);
    }
    return coupleLayers(d, D);
  }

  // Inter-layer coupling: the layers push each other apart (more colour) or together.
  function coupleLayers(d, D) {
    var m = (D[0] + D[1] + D[2]) / 3;
    var c = [m + d.sat * (D[0] - m), m + d.sat * (D[1] - m), m + d.sat * (D[2] - m)];
    if (!d.matrix) return c;
    var M = d.matrix;
    return [
      M[0][0] * c[0] + M[0][1] * c[1] + M[0][2] * c[2],
      M[1][0] * c[0] + M[1][1] * c[1] + M[1][2] * c[2],
      M[2][0] * c[0] + M[2][1] * c[1] + M[2][2] * c[2]
    ];
  }

  function paperDensity(d, pe) {
    return curve(pe, d.paperGamma, 0, d.paperToeK, d.paperShoulderK, d.paperRange);
  }

  /*
   * Enlarger light per channel, as log exposure, chosen so that a mid-grey scene patch
   * prints as mid grey: the paper then receives exactly the exposure that gives a print
   * density of 0.7447. 'print' moves it in stops (plus is lighter); 'cast' is a wanted
   * mid-tone density shift per channel (plus means more of that colour in the print).
   */
  function solvePrintLight(d, cast, print) {
    var Dg = filmDensity(d, [MID_GREY, MID_GREY, MID_GREY]);
    // bisection: the paper curve rises monotonically with exposure
    var lo = -8, hi = 8, mid;
    for (var i = 0; i < 60; i++) {
      mid = 0.5 * (lo + hi);
      if (paperDensity(d, mid) < MID_GREY_DENSITY) lo = mid; else hi = mid;
    }
    var peTarget = 0.5 * (lo + hi);
    return [
      peTarget + Dg[0] - STOP * print - cast[0] / d.paperGamma,
      peTarget + Dg[1] - STOP * print - cast[1] / d.paperGamma,
      peTarget + Dg[2] - STOP * print - cast[2] / d.paperGamma
    ];
  }

  // The whole chain for one pixel: exposure after the camera step -> display-linear colour.
  function developDerived(d, E) {
    var D = filmDensity(d, E), out = [0, 0, 0], i, v;
    for (i = 0; i < 3; i++) {
      if (d.slide) {
        // reversal: what was not developed in the first pass becomes the positive image
        v = Math.pow(10, -(d.range[i] - D[i])) * d.slideGain;
      } else {
        var Dp = paperDensity(d, d.printLight[i] - D[i]);
        v = (Math.pow(10, -Dp) - d.blackOffset) * d.blackScale;
        // the denser the print, the more of the image tone shows; the base tints everything
        v *= (1 + (d.paperTone[i] - 1) * clamp(Dp / 1.5, 0, 1)) * d.paperBase[i];
      }
      out[i] = clamp(v, 0, 1);
    }
    return out;
  }

  /*
   * The noise behind the grain of films from measured profiles: 512 x 512 texels of four bytes, a texture that repeats.
   * Red, green and blue of texel (x, y) are the top bytes of the three words of pcg3d(x, y, 11), the hash of GLSL_HASH;
   * the fourth byte is 255. Rows come one after the other, x runs first. Only 32-bit integers that wrap around are
   * used, so the bytes are the same in any language.
   */
  var NOISE_SIZE = 512, NOISE_SEED = 11;

  function noiseBytes() {
    var out = new Uint8Array(NOISE_SIZE * NOISE_SIZE * 4), o = 0;
    for (var j = 0; j < NOISE_SIZE; j++) for (var i = 0; i < NOISE_SIZE; i++) {
      var x = Math.imul(i, 1664525) + 1013904223 | 0, y = Math.imul(j, 1664525) + 1013904223 | 0;
      var z = Math.imul(NOISE_SEED, 1664525) + 1013904223 | 0;
      x = x + Math.imul(y, z) | 0; y = y + Math.imul(z, x) | 0; z = z + Math.imul(x, y) | 0;
      x ^= x >>> 16; y ^= y >>> 16; z ^= z >>> 16;
      x = x + Math.imul(y, z) | 0; y = y + Math.imul(z, x) | 0; z = z + Math.imul(x, y) | 0;
      out[o++] = x >>> 24; out[o++] = y >>> 24; out[o++] = z >>> 24; out[o++] = 255;
    }
    return out;
  }

  FilmLab.DEFAULT_PARAMS = DEFAULT_PARAMS;
  FilmLab.REV = REV;

  /*
   * The per-pixel maths in plain JavaScript: no grain, no glow.
   *   develop(E, look, params)   E is the exposure after the camera step (scene-linear
   *                              rgb); returns display-linear rgb, clamped to 0..1
   *   printLight(look, params)   the enlarger light ([0, 0, 0] for slide film)
   *   curve(x, g, t, kt, ks, R)  the characteristic curve
   * Helpers beyond the contract, used by the test harness and handy for drawing curves:
   *   developer(look, params)    returns a function E -> rgb for many pixels of one look
   *   sceneLight(rgb, source, emissive)   linear base colour -> scene light
   *   camera(L, params, r2)      scene light -> exposure (r2: squared distance from the
   *                              centre for the vignette, a corner is 1; default 0)
   *   whiteBalance(params), softplus(v, k), srgbToLinear(v), linearToSrgb(v)
   *   noiseBytes()               the noise texture behind the grain of films from measured profiles
   */
  FilmLab.model = {
    develop: function (rgbSceneLinear, look, params) {
      return developDerived(deriveLook(look, mergeParams(null, params)), rgbSceneLinear);
    },
    printLight: function (look, params) {
      var d = deriveLook(look, mergeParams(null, params));
      return d.slide ? [0, 0, 0] : d.printLight.slice();
    },
    curve: curve,
    developer: function (look, params) {
      var d = deriveLook(look, mergeParams(null, params));
      return function (rgbSceneLinear) { return developDerived(d, rgbSceneLinear); };
    },
    sceneLight: function (rgbLinear, source, emissiveLinear) {
      return sceneLightDerived(deriveSource(source), rgbLinear, emissiveLinear);
    },
    camera: function (L, params, r2) {
      var p = mergeParams(null, params), g = cameraGain(p), v = vignetteFactor(p.vignette, r2 || 0);
      return [L[0] * g[0] * v, L[1] * g[1] * v, L[2] * g[2] * v];
    },
    whiteBalance: function (params) { return whiteBalance(mergeParams(null, params)); },
    softplus: softplus,
    srgbToLinear: srgbToLinear,
    linearToSrgb: linearToSrgb,
    noiseBytes: noiseBytes
  };

  // ===========================================================================
  // 2. Reference looks for the test harness
  // ===========================================================================

  var TEST_LOOKS = {
    films: [
      {
        id: 'neg', name: 'Test colour negative 400', type: 'negative', iso: 400,
        curve: { gamma: [0.62, 0.62, 0.62], toe: [-1.3, -1.3, -1.3], toeK: 4, shoulderK: 3, range: [2.4, 2.4, 2.4], speed: [0, 0, 0] },
        sens: [[0.86, 0.12, 0.02], [0.08, 0.84, 0.08], [0.02, 0.12, 0.86]],
        couple: { sat: 1.15 },
        cast: [0, 0, 0],
        grain: { size: 1, chroma: 0.6 },
        halation: { tint: [1, 0.32, 0.08] },
        defaults: { grain: 0.3, grainSize: 1, halation: 0.25, halationRadius: 1, bloom: 0.1 }
      },
      {
        // Reversal film: steep, deep blacks, little latitude. The speed is set so that a
        // mid-grey patch lands at 0.178 display-linear, level with the negative's print.
        id: 'slide', name: 'Test colour slide 100', type: 'slide', iso: 100,
        curve: { gamma: [1.7, 1.7, 1.7], toe: [-1.45, -1.45, -1.45], toeK: 3, shoulderK: 2.5, range: [3.2, 3.2, 3.2], speed: [0.03, 0.03, 0.03] },
        sens: [[0.90, 0.09, 0.01], [0.06, 0.88, 0.06], [0.01, 0.09, 0.90]],
        couple: { sat: 1.06 },
        cast: [0, 0, 0],
        // Fine grain. A slide is looked at directly, without the paper's contrast on top,
        // so the same grain setting shows less than on a print: hence the higher default.
        grain: { size: 0.75, chroma: 0.5 },
        halation: { tint: [1, 0.3, 0.08] },
        defaults: { grain: 0.45, grainSize: 1, halation: 0.12, halationRadius: 1, bloom: 0.08 }
      },
      {
        // Panchromatic black-and-white negative: all three "layers" see the same mix of
        // red, green and blue, and the grain has no colour.
        id: 'bw', name: 'Test black-and-white 400', type: 'bw', iso: 400,
        curve: { gamma: [0.65, 0.65, 0.65], toe: [-1.3, -1.3, -1.3], toeK: 4, shoulderK: 3, range: [2.3, 2.3, 2.3], speed: [0, 0, 0] },
        sens: [[0.30, 0.50, 0.20], [0.30, 0.50, 0.20], [0.30, 0.50, 0.20]],
        couple: { sat: 1 },
        cast: [0, 0, 0],
        grain: { size: 1.2, chroma: 0 },
        halation: { tint: [1, 1, 1] },
        defaults: { grain: 0.35, grainSize: 1, halation: 0.2, halationRadius: 1, bloom: 0.1 }
      }
    ],
    papers: [
      {
        id: 'colour', name: 'Test colour paper',
        gamma: 2.4, range: 2.15, toeK: 3.5, shoulderK: 4, blackComp: 0.6, tone: [1, 1, 1], base: [1, 1, 1]
      },
      {
        // Slightly warm image tone on a faintly cream base.
        id: 'bwPaper', name: 'Test warm-tone black-and-white paper',
        gamma: 2.3, range: 2.1, toeK: 3.5, shoulderK: 4, blackComp: 0.6, tone: [1, 0.972, 0.928], base: [1, 0.996, 0.982]
      }
    ]
  };

  FilmLab.TEST_LOOKS = TEST_LOOKS;

  // ===========================================================================
  // 3. Shaders (GLSL ES 3.00)
  // ===========================================================================
  //
  // Every pass draws one triangle that covers the viewport and derives its coordinates
  // from gl_FragCoord. Image coordinates (uv) run from 0,0 at the top left to 1,1 at the
  // bottom right of the picture, in the base texture and in every off-screen target.

  var VERTEX_SHADER = `#version 300 es
layout(location = 0) in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
`;

  // Integers must be highp too: the default in a fragment shader is mediump, which may be
  // 16 bit on phones and would break the hash. Same for samplers that return float data.
  var GLSL_HEAD = `#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
`;

  var GLSL_HASH = `
// pcg3d by Mark Jarzynski and Marc Olano ("Hash Functions for GPU Rendering", JCGT 2020), unchanged.
// Integer arithmetic only: the same bits on every GPU, unlike the usual fract(sin(x)).
uvec3 pcg3d(uvec3 v) {
  v = v * 1664525u + 1013904223u;
  v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
  v ^= v >> 16u;
  v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
  return v;
}

// Three independent values, uniform in -0.5 .. 0.5 (the top 24 bits are the good ones).
vec3 hash3(uvec3 v) {
  return vec3(pcg3d(v) >> 8u) * (1.0 / 16777216.0) - 0.5;
}
`;

  // How the glow targets store light. Half-float targets store it as it is. Without
  // float render targets the light goes into 8 bits as sqrt(v / range), which keeps most
  // code values near black, plus a little noise to hide the steps. The range is the most
  // light the current picture can hold (uGlowRange, see setGlowRange): 24.7 for the test
  // chart, 31 for an ordinary photo. To keep it a matter of the picture alone, these
  // targets hold the light before exposure and white balance (see FS_GLOW_SOURCE).
  //
  // glowTap is one filtered read of a glow target in the pyramid passes. Float targets
  // leave the interpolation to the sampler. For 8-bit targets the sampler would
  // interpolate the stored square roots, and between a bright texel and a dark one that
  // loses light (half-way between 1 and 0 it returns 0.25): up to a fifth of the glow of
  // small lamps went missing that way. So there the four texels are fetched and decoded
  // one by one and interpolated as light. That is four fetches for each tap, in passes
  // that only run when the picture, the vignette or the halation radius changes.
  var GLSL_GLOW_CODEC = `
#ifdef GLOW_RGBA8
uniform float uGlowRange;
vec3 glowDecode(vec3 s) { return s * s * uGlowRange; }
vec4 glowEncode(vec3 v) {
  // Light above the range is dimmed as a whole. Clipping the channels one by one would
  // change its colour: the glow of a warm lamp would turn green.
  v *= min(1.0, uGlowRange / max(max(v.r, max(v.g, v.b)), 1e-6));
  vec3 s = sqrt(clamp(v / uGlowRange, 0.0, 1.0));
  return vec4(s + hash3(uvec3(gl_FragCoord.xy, 3u)).x / 255.0, 1.0);
}
vec3 glowTexel(sampler2D tex, ivec2 p, ivec2 size) {
  // beyond the border: the mirror image, as the sampler of the float targets returns it
  p = max(p, -1 - p);
  p = min(p, 2 * size - 1 - p);
  return glowDecode(texelFetch(tex, p, 0).rgb);
}
vec3 glowTap(sampler2D tex, vec2 uv) {
  ivec2 size = textureSize(tex, 0);
  vec2 p = uv * vec2(size) - 0.5;
  vec2 i = floor(p);
  vec2 f = p - i;
  ivec2 q = ivec2(i);
  return mix(mix(glowTexel(tex, q, size), glowTexel(tex, q + ivec2(1, 0), size), f.x),
             mix(glowTexel(tex, q + ivec2(0, 1), size), glowTexel(tex, q + ivec2(1, 1), size), f.x), f.y);
}
#else
vec3 glowDecode(vec3 s) { return s; }
vec4 glowEncode(vec3 v) { return vec4(min(v, 4096.0), 1.0); }   // far below the half-float maximum
vec3 glowTap(sampler2D tex, vec2 uv) { return glowDecode(texture(tex, uv).rgb); }
#endif
`;

  // Source and camera, shared by the glow source pass and the develop pass.
  var GLSL_SCENE = `
uniform sampler2D uBase;   // SRGB8_ALPHA8: sampling returns linear values
uniform sampler2D uEmis;   // light sources; a 1 x 1 black texture when the source has none
uniform vec4 uSrc;         // x: 1 / undoContrast, y: expand, z: emissive gain, w: display white (0.71)
uniform vec3 uCam;         // exp2(exposure) * white balance
uniform vec3 uVig;         // xy: turns (uv - 0.5) into a distance where a corner is 1, z: amount

// Undo the display rendering of a finished picture, pivoting on mid grey.
vec3 undoDisplay(vec3 base) {
  return 0.18 * pow(max(base, 1e-6) / 0.18, vec3(uSrc.x));
}

// Scene light of one image point.
vec3 sceneLight(vec3 base, vec2 uv) {
  vec3 L = undoDisplay(base);
  // Clipped highlights held more light than the file kept: stretch them back out, up to
  // 4x at white. u runs from 0 at mid grey to 1 at display white; the weight starts
  // gently and rises steeply towards white (the inverse of a camera's shoulder).
  // Luminance decides, not the largest channel: a saturated colour is not an overexposure.
  float u = clamp((dot(L, vec3(0.2126, 0.7152, 0.0722)) - 0.18) / (uSrc.w - 0.18), 0.0, 1.0);
  float u3 = u * u * u;
  float u6 = u3 * u3;
  L *= 1.0 + uSrc.y * 3.0 * (0.35 * u3 + 0.65 * u6 * u6);
  return L + texture(uEmis, uv).rgb * uSrc.z;
}

// The natural light fall-off of a lens towards the corners.
float lensFalloff(vec2 uv) {
  vec2 d = (uv - 0.5) * uVig.xy;
  float f = 1.0 + 0.81 * dot(d, d);
  return mix(1.0, 1.0 / (f * f), uVig.z);
}

// Camera: exposure, white balance and the lens.
vec3 cameraExposure(vec3 L, vec2 uv) {
  return L * uCam * lensFalloff(uv);
}
`;

  // Glow, pass 1: what the film sees, at about 512 px. Clipped areas of an ordinary photo
  // are treated as light sources and boosted, so that they glow like the real thing.
  var FS_GLOW_SOURCE = `
uniform vec2 uInvSize;
uniform float uAreaLod;    // mip level of the base picture where one texel spans 1/12 of the long edge
out vec4 fragColor;
void main() {
  vec2 uv = gl_FragCoord.xy * uInvSize;
  vec3 base = texture(uBase, uv).rgb;
#ifdef GLOW_RGBA8
  // 8-bit targets: exposure and white balance are left out here and applied to what the
  // develop pass reads from the pyramid (both are plain gains, so the order does not
  // matter to the light). The 8 bits then always cover the picture's own range: at +3
  // stops the lamps are not cut off, at -3 the code values are not wasted.
  vec3 E = sceneLight(base, uv) * lensFalloff(uv);
#else
  vec3 E = cameraExposure(sceneLight(base, uv), uv);
#endif

  // A pixel with a channel at the limit may have been far brighter than the file says.
  vec3 L = undoDisplay(base);
  float g = smoothstep(0.845 * uSrc.w, uSrc.w, max(L.r, max(L.g, L.b)));     // 0.60 .. 0.71
  // How much brighter is a guess, and the size of the clipped area is the best hint: a
  // small one in darker surroundings is a lamp, the sun or a glint; a large one is sky, a
  // wall, snow - a little over white, not ten times. So look at the average of the
  // neighbourhood (a coarse mip level of the picture) and boost only what stands out.
  vec3 around = undoDisplay(textureLod(uBase, uv, uAreaLod).rgb);
  float lone = 1.0 - smoothstep(0.25 * uSrc.w, 0.60 * uSrc.w, max(around.r, max(around.g, around.b)));
#ifdef GLOW_LAYERS
  // For one film from a measured profile the targets hold the exposure of its layers. Exposures of lights add up like
  // the lights, so blurring them is exact; the exposure of a blurred colour is not the blur of the exposures.
  E = expose(E);
#endif
  fragColor = glowEncode(E * (1.0 + uSrc.y * 10.0 * g * g * lone));
}
`;

  // Glow, pass 2: halve the size with a wide 13-tap filter (Jimenez, "Next Generation Post
  // Processing in Call of Duty: Advanced Warfare", 2014). Each tap is a bilinear fetch
  // between four texels, so the filter covers 6 x 6 source texels and does not flicker.
  var FS_GLOW_DOWN = `
uniform sampler2D uTex;
uniform vec2 uTexel;     // 1 / size of the source level
uniform vec2 uInvSize;   // 1 / size of the destination level
out vec4 fragColor;
vec3 tap(vec2 uv, float dx, float dy) { return glowTap(uTex, uv + uTexel * vec2(dx, dy)); }
void main() {
  vec2 uv = gl_FragCoord.xy * uInvSize;
  vec3 inner = tap(uv, -1.0, -1.0) + tap(uv, 1.0, -1.0) + tap(uv, -1.0, 1.0) + tap(uv, 1.0, 1.0);
  vec3 corners = tap(uv, -2.0, -2.0) + tap(uv, 2.0, -2.0) + tap(uv, -2.0, 2.0) + tap(uv, 2.0, 2.0);
  vec3 edges = tap(uv, 0.0, -2.0) + tap(uv, -2.0, 0.0) + tap(uv, 2.0, 0.0) + tap(uv, 0.0, 2.0);
  vec3 centre = tap(uv, 0.0, 0.0);
  fragColor = glowEncode(0.125 * inner + 0.03125 * corners + 0.0625 * edges + 0.125 * centre);
}
`;

  // Glow, pass 3: walk back up. Each step adds this level's share to the tent-filtered
  // result of the coarser levels, so wide and narrow blurs add up to one smooth kernel.
  var FS_GLOW_UP = `
uniform sampler2D uCur;      // this level of the down pyramid
uniform sampler2D uCoarse;   // what has been accumulated one level coarser
uniform vec2 uInvSize;       // 1 / size of the destination (= this level)
uniform vec2 uCurSpread;     // offset of the four taps into uCur: 0 = one plain tap, half a texel = 3 x 3 tent
uniform vec2 uCoarseTexel;   // 1 / size of the coarser level
uniform vec2 uWeights;       // x: weight of this level, y: weight of the coarser result
out vec4 fragColor;
vec3 cur(vec2 uv, float dx, float dy) { return glowTap(uCur, uv + uCurSpread * vec2(dx, dy)); }
vec3 coarse(vec2 uv, float dx, float dy) { return glowTap(uCoarse, uv + uCoarseTexel * vec2(dx, dy)); }
void main() {
  vec2 uv = gl_FragCoord.xy * uInvSize;
#ifdef GLOW_RGBA8
  // without a spread the four taps are one, in the middle of a texel: nothing to interpolate
  vec3 own = uCurSpread.x > 0.0
    ? 0.25 * (cur(uv, -1.0, -1.0) + cur(uv, 1.0, -1.0) + cur(uv, -1.0, 1.0) + cur(uv, 1.0, 1.0))
    : glowDecode(texture(uCur, uv).rgb);
#else
  vec3 own = 0.25 * (cur(uv, -1.0, -1.0) + cur(uv, 1.0, -1.0) + cur(uv, -1.0, 1.0) + cur(uv, 1.0, 1.0));
#endif
  vec3 up = 0.0625 * (coarse(uv, -1.0, -1.0) + coarse(uv, 1.0, -1.0) + coarse(uv, -1.0, 1.0) + coarse(uv, 1.0, 1.0))
          + 0.125 * (coarse(uv, 0.0, -1.0) + coarse(uv, -1.0, 0.0) + coarse(uv, 1.0, 0.0) + coarse(uv, 0.0, 1.0))
          + 0.25 * coarse(uv, 0.0, 0.0);
  fragColor = glowEncode(uWeights.x * own + uWeights.y * up);
}
`;

  // The main pass: one picture point from scene light to display.
  var FS_DEVELOP = `
uniform sampler2D uGlowH;    // halation: tight blur of the glow source
uniform sampler2D uGlowB;    // bloom: wide veil
uniform vec4 uUv;            // uv = position in the picture * uUv.xy + uUv.zw
uniform vec2 uCell;          // where the picture starts in the target: 0, 0 unless several small
                             // pictures share one target (a sheet of thumbnails)
uniform vec2 uGlow;          // x: bloom mix (0.35 * bloom), y: halation gain (0.15 * halation^1.5)
uniform vec2 uGlowSize;      // size of uGlowH in texels
uniform vec3 uHalTint;       // colour of the halation light
uniform vec3 uHalNorm;       // 1 / (1 + gain * tint): keeps a uniform field unchanged

uniform mat3 uSens;          // layer sensitivities
uniform vec3 uLeOffset;      // log exposure = log10(e) + uLeOffset
uniform vec3 uGamma;
uniform vec3 uToe;
uniform vec3 uRange;
uniform vec2 uFilmK;         // x: toe sharpness, y: shoulder sharpness

uniform vec4 uGrain;         // x: grain cells along the long edge, y: rms in density (0 = off),
                             // z: chroma, w: scale that restores unit variance in r and b
uniform vec2 uGrainAxis;     // image size / long edge

uniform float uSat;          // inter-layer coupling
uniform mat3 uCouple;

uniform int uType;           // 0: negative or black-and-white (printed on paper), 1: slide
uniform vec3 uPrintLight;    // enlarger light, log exposure per channel
uniform vec4 uPaper;         // x: gamma (with grade), y: range, z: toe sharpness, w: shoulder sharpness
uniform vec2 uBlack;         // x: black compensation offset, y: 1 / (1 - offset)
uniform vec3 uPaperTone;
uniform vec3 uPaperBase;
uniform float uSlideGain;    // exp2(print)

uniform float uOriginal;     // share of the untouched original: 1 - strength * (1 - compare)
uniform float uDither;       // one output code value (1 / 255), or 0
uniform vec2 uPixelOffset;   // position of this tile in a tiled export, for the dither

out vec4 fragColor;

// softplus(v, k) = log(1 + exp(k v)) / k: a hinge with a rounded corner.
vec3 softplus(vec3 v, float k) {
  vec3 kv = k * v;
  return mix(log(1.0 + exp(min(kv, 20.0))) / k, v, step(20.0, kv));
}

// Characteristic curve: slope g from density 0 at x = t, soft toe, soft shoulder at R.
vec3 curve(vec3 x, vec3 g, vec3 t, float kt, float ks, vec3 R) {
  vec3 d = softplus(g * (x - t), kt);
  return R - softplus(R - d, ks);
}

vec3 encodeSrgb(vec3 c) {
  c = clamp(c, 0.0, 1.0);
  return mix(1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, 12.92 * c, step(c, vec3(0.0031308)));
}

// Smooth magnification: a bicubic B-spline from four bilinear taps (Sigg and Hadwiger, "Fast
// Third-Order Texture Filtering", GPU Gems 2, 2005). The halation target is
// only about 512 px wide; plain bilinear filtering would show its texels when zoomed in.
vec3 glowSmooth(sampler2D tex, vec2 uv, vec2 size) {
  vec2 p = uv * size - 0.5;
  vec2 i = floor(p);
  vec2 f = p - i;
  vec2 f2 = f * f;
  vec2 f3 = f2 * f;
  vec2 w0 = (1.0 - 3.0 * f + 3.0 * f2 - f3) / 6.0;
  vec2 w1 = (4.0 - 6.0 * f2 + 3.0 * f3) / 6.0;
  vec2 w3 = f3 / 6.0;
  vec2 w2 = 1.0 - w0 - w1 - w3;
  vec2 s0 = w0 + w1;
  vec2 s1 = w2 + w3;
  vec2 t0 = (i - 0.5 + w1 / s0) / size;
  vec2 t1 = (i + 1.5 + w3 / s1) / size;
  return (glowDecode(texture(tex, t0).rgb) * s0.x + glowDecode(texture(tex, vec2(t1.x, t0.y)).rgb) * s1.x) * s0.y
       + (glowDecode(texture(tex, vec2(t0.x, t1.y)).rgb) * s0.x + glowDecode(texture(tex, t1).rgb) * s1.x) * s1.y;
}

// One octave of grain: hashed lattice values under a quadratic B-spline (3 x 3 taps),
// divided by the exact standard deviation of that weighted sum. Plain bilinear value noise
// is weaker in the middle of each cell and shows its lattice; this has the same strength
// everywhere and nearly round blobs. Result: zero mean, unit variance, per channel.
vec3 grainOctave(vec2 p, uint seed) {
  vec2 c = floor(p + 0.5);                 // nearest lattice point
  vec2 d = p - c;                          // -0.5 .. 0.5
  vec2 wa = 0.5 * (0.5 - d) * (0.5 - d);
  vec2 wb = 0.75 - d * d;
  vec2 wc = 0.5 * (0.5 + d) * (0.5 + d);
  uvec2 q = uvec2(c);                      // p is kept above 1, so q - 1 cannot wrap
  vec3 n = wa.y * (wa.x * hash3(uvec3(q.x - 1u, q.y - 1u, seed)) + wb.x * hash3(uvec3(q.x, q.y - 1u, seed)) + wc.x * hash3(uvec3(q.x + 1u, q.y - 1u, seed)))
         + wb.y * (wa.x * hash3(uvec3(q.x - 1u, q.y, seed)) + wb.x * hash3(uvec3(q.x, q.y, seed)) + wc.x * hash3(uvec3(q.x + 1u, q.y, seed)))
         + wc.y * (wa.x * hash3(uvec3(q.x - 1u, q.y + 1u, seed)) + wb.x * hash3(uvec3(q.x, q.y + 1u, seed)) + wc.x * hash3(uvec3(q.x + 1u, q.y + 1u, seed)));
  vec2 v = wa * wa + wb * wb + wc * wc;    // variance of the weights, per axis
  return n * (3.4641016 * inversesqrt(v.x * v.y));   // sqrt(12): a uniform value has variance 1/12
}

// Grain: fixed to the image, the same on every frame. Two octaves (the second with cells
// of half the size), then the channels are pulled together by the film's grain chroma.
vec3 grain(vec2 uv) {
  vec2 q = uv * uGrainAxis * uGrain.x;     // position in grain cells
  // The offsets keep the coordinates above 1 and put lattice points on pixel centres
  // when one cell is exactly one pixel, where the noise is crispest.
  vec3 n = (grainOctave(q + 1.5, 11u) + 0.6 * grainOctave(2.0 * q + 2.0, 23u)) * 0.8574929;   // 1 / sqrt(1 + 0.6^2)
  n = mix(vec3(n.g), n, uGrain.z);
  n.rb *= uGrain.w;
  return n;
}

void main() {
  // Position in the picture being drawn, in output pixels. The subtraction is exact
  // (pixel centres and cell corners are small multiples of one half), so a picture drawn
  // in a cell is the same, bit for bit, as one drawn at 0, 0.
  vec2 pos = gl_FragCoord.xy - uCell;
  vec2 uv = pos * uUv.xy + uUv.zw;
  vec3 base = texture(uBase, uv).rgb;

  // Scene light, then the camera.
  vec3 E = cameraExposure(sceneLight(base, uv), uv);

  // Glow reaches the film together with the image: bloom replaces part of the light by a
  // wide veil; halation adds light that went through the emulsion, bounced off the film
  // base and came back, mostly into the red-sensitive layer. The film's speed is balanced
  // with its own halation (uHalNorm), so a uniform grey stays the grey it was.
  vec3 B = glowDecode(texture(uGlowB, uv).rgb);
  vec3 H = glowSmooth(uGlowH, uv, uGlowSize);
#ifdef GLOW_RGBA8
  // 8-bit targets hold the light before exposure and white balance (see FS_GLOW_SOURCE)
  B *= uCam;
  H *= uCam;
#endif
  float Hs = dot(H, vec3(0.45, 0.45, 0.10));
  vec3 E2 = (mix(E, B, uGlow.x) + uGlow.y * uHalTint * Hs) * uHalNorm;

  // Three layers, each with its own sensitivity and characteristic curve.
  vec3 e = uSens * E2;
  vec3 le = log(max(e, 1e-5)) * 0.4342944819 + uLeOffset;
  vec3 D = curve(le, uGamma, uToe, uFilmK.x, uFilmK.y, uRange);

  // Grain lives in the developed density and follows the amount of dye: the density of a
  // negative, and what is left for the positive image in reversal film.
  if (uGrain.y > 0.0) {
    vec3 dye = uType == 1 ? uRange - D : D;
    D += uGrain.y * sqrt(max(dye, 0.02)) * grain(uv);
  }

  // Inter-layer coupling.
  float Dm = (D.r + D.g + D.b) / 3.0;
  D = uCouple * (Dm + uSat * (D - Dm));

  vec3 col;
  if (uType == 1) {
    // Slide: what the first development left becomes the positive, and is projected.
    col = exp(-2.302585093 * (uRange - D)) * uSlideGain;
  } else {
    // Negative: the enlarger shines through it onto paper, which has a curve of its own.
    vec3 pe = uPrintLight - D;
    vec3 Dp = curve(pe, vec3(uPaper.x), vec3(0.0), uPaper.z, uPaper.w, vec3(uPaper.y));
    col = (exp(-2.302585093 * Dp) - uBlack.x) * uBlack.y;
    col *= mix(vec3(1.0), uPaperTone, clamp(Dp / 1.5, 0.0, 1.0)) * uPaperBase;
  }

  // Display: sRGB, half a code value of noise against banding, then the cross-fade with
  // the untouched original (look strength and compare in one, see originalShare).
  vec3 srgb = encodeSrgb(col) + hash3(uvec3(pos + uPixelOffset, 5u)).x * uDither;
  fragColor = vec4(mix(srgb, encodeSrgb(base), uOriginal), 1.0);
}
`;

  // ---- films from measured profiles ---------------------------------------------------------------
  //
  // The same picture point through the tables of js/spectral.js, which says what each of them holds and how it is
  // made. Their sizes and axes are constants in capitals that tableConstants() writes in front of these texts.
  //
  // A place in a table is counted in its texels, 0 being the middle of the first one. A texture's filter knows only
  // so many steps between two texels (FILTER_STEPS, 256 on every GPU met so far), and GPUs differ in what they do
  // with the rest: some round it, some cut it off. The tables are made for a filter that rounds. FILTER_SHIFT is half
  // a step for a GPU that cuts, and then it reads what the other reads; else 0. See measureFilter().

  var GLSL_TABLES = `
uniform sampler2D tE;        // light to the exposure of the film's three layers

#ifdef FILTER_CUT_HERE
// For testing on a GPU that rounds: the fraction is cut off before the GPU sees it.
#define CUT(p) (floor(p) + floor(fract(p) * FILTER_STEPS) / FILTER_STEPS)
#else
#define CUT(p) (p)
#endif
vec2 seat(vec2 p) { p += FILTER_SHIFT; return CUT(p) + 0.5; }
vec3 seat(vec3 p) { p += FILTER_SHIFT; return CUT(p) + 0.5; }

// Exposure of the red-, green- and blue-sensitive layer by a light. Its colour finds the place in the table, which
// holds square roots; its amount is a factor.
//
// The four texels are mixed here and not by the texture filter. A GPU may hand out filtered half floats as half floats
// again, a thousandth coarse at these values, and squaring doubles that. Everything behind this table magnifies it: at
// push +2 and full saturation a grey would lean by more than a code. The other tables stand it.
vec3 expose(vec3 E) {
  float s = E.r + E.g + E.b + 1e-9;
  vec2 p = clamp(vec2(E.r / s, E.g / max(E.g + E.b, 1e-9)), 0.0, 1.0) * (EXPO - 1.0);
  vec2 i = min(floor(p), EXPO - 2.0);
  vec2 f = p - i;
  ivec2 n = ivec2(i);
  vec3 t = mix(mix(texelFetch(tE, n, 0).rgb, texelFetch(tE, n + ivec2(1, 0), 0).rgb, f.x),
               mix(texelFetch(tE, n + ivec2(0, 1), 0).rgb, texelFetch(tE, n + ivec2(1, 1), 0).rgb, f.x), f.y);
  return t * t * s;
}
`;

  // The knee that brings colours into sRGB: hue and lightness stay, the chroma C becomes C / (1 + (C / Cmax)^6)^(1/6),
  // Cmax being the most that sRGB holds there. All in CAM16-UCS, as knee() in js/spectral.js, where the numbers of the
  // viewing conditions (CAM_...) come from.
  var GLSL_KNEE = `
uniform sampler2D tC;        // the largest chroma: hue goes round along x, lightness J' runs along y

vec3 chromaKnee(vec3 rgb) {
  vec3 r = CAM_TO * rgb;
  vec3 q = pow(CAM_FL * abs(r), vec3(0.42));
  r = sign(r) * 400.0 * q / (q + 27.13);
  float a = r.x - r.y * 12.0 / 11.0 + r.z / 11.0;
  float b = (r.x + r.y - 2.0 * r.z) / 9.0;
  float rho = length(vec2(a, b));
  float A = 2.0 * r.x + r.y + r.z / 20.0;
  if (rho < 1e-4 || A <= 0.0) return max(rgb, 0.0);       // a grey has no chroma to lose
  float h = atan(b, a), c = a / rho, s = b / rho;
  float J = pow(A / CAM_AW, CAM_CZ);
  float e = 0.25 * (cos(h + 2.0) + 3.8) * CAM_P;
  float w = sqrt(J) * CAM_K;
  float t = pow(e * rho / (r.x + r.y + 1.05 * r.z + 0.305), 0.9);
  float M = log(1.0 + 0.0228 * t * w);
  vec2 at = vec2((h / 6.283185307 + 0.5) * HUES, clamp((170.0 * J / (1.0 + 0.7 * J) - J_LO) / (J_HI - J_LO), 0.0, 1.0) * (LIGHTS - 1.0));
  float top = 0.0228 * max(texture(tC, seat(at) / vec2(HUES, LIGHTS)).r, 1e-6);
  // Above white nothing is left of the chroma, and x^6 would leave the range of a float.
  float x = min(M / top, 1e3);
  float x2 = x * x;
  M *= pow(1.0 + x2 * x2 * x2, -1.0 / 6.0);
  t = pow((exp(M) - 1.0) / (0.0228 * w), 1.0 / 0.9);
  float g = 23.0 * (A + 0.305) * t / (23.0 * e + t * (11.0 * c + 108.0 * s));
  a = g * c;
  b = g * s;
  r = vec3(460.0 * A + 451.0 * a + 288.0 * b, 460.0 * A - 891.0 * a - 261.0 * b, 460.0 * A - 220.0 * a - 6300.0 * b) / 1403.0;
  r = sign(r) / CAM_FL * pow(27.13 * abs(r) / (400.0 - abs(r)), vec3(1.0 / 0.42));
  return CAM_FROM * r;
}
`;

  // The main pass of these films. encodeSrgb and glowSmooth are those of FS_DEVELOP.
  var FS_DEVELOP_TABLES = `
uniform sampler2D uGlowH;    // halation: tight blur of the glow source
uniform sampler2D uGlowB;    // bloom: wide veil
uniform vec4 uUv;            // uv = position in the picture * uUv.xy + uUv.zw
uniform vec2 uCell;          // where the picture starts in the target: 0, 0 unless several small
                             // pictures share one target (a sheet of thumbnails)
uniform float uBloom;        // share of the veil: 0.35 * bloom
uniform vec3 uHal;           // halation: light that comes back into each layer
uniform vec2 uGlowSize;      // size of uGlowH in texels
uniform bool uGlowRgb;       // the glow targets hold light, not the exposure of this film's layers

uniform sampler2D tS;        // film: density over log exposure. Row 0 as measured, row 1 without couplers
uniform highp sampler3D tN;  // the enlarger: the film's dyes to log exposure of the paper
uniform sampler2D tP;        // paper: density over log exposure
uniform highp sampler3D tV;  // dyes of the paper or the slide to log10 X, Y, Z
uniform sampler2D tG;        // noise, repeats

uniform bool uSlide;
uniform vec3 uFilmOff;       // log exposure that brings a slide's mid grey to its place; 0 for negatives
uniform vec3 uSilver;        // the densest each layer gets at this push
uniform mat3 uCouplers;      // how much density of a layer (column) holds back each layer (row)
uniform vec3 uReach;         // film density at the far end of tN; the near end is PRINT_LO
uniform vec3 uGrey;          // where the medium shows mid grey: log exposure of the paper, density of a slide
uniform vec3 uOff;           // enlarger light: brings the film's mid grey to log exposure 0
uniform vec3 uDmax;          // the medium's full dye density
uniform vec4 uPrint;         // x: grade, y: spread of the layers (saturation), z: print density in log exposure,
                             // w: a slide's lamp
uniform mat3 uView;          // X, Y, Z in the medium's viewing light to linear sRGB
uniform vec2 uFinish;        // the line that puts the medium's white and black at their codes

uniform vec4 uGrain;         // x: grain cells along the long edge, y: rms in density (0 = off),
                             // z: chroma, w: scale that restores unit variance in r and b
uniform vec2 uGrainAxis;     // image size / long edge

uniform float uOriginal;     // share of the untouched original: 1 - strength * (1 - compare)
uniform float uDither;       // one output code value (1 / 255), or 0
uniform vec2 uPixelOffset;   // position of this tile in a tiled export, for the dither

out vec4 fragColor;

vec3 encodeSrgb(vec3 c) {
  c = clamp(c, 0.0, 1.0);
  return mix(1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, 12.92 * c, step(c, vec3(0.0031308)));
}

// Smooth magnification: a bicubic B-spline from four bilinear taps (Sigg and Hadwiger, "Fast
// Third-Order Texture Filtering", GPU Gems 2, 2005).
vec3 glowSmooth(sampler2D tex, vec2 uv, vec2 size) {
  vec2 p = uv * size - 0.5;
  vec2 i = floor(p);
  vec2 f = p - i;
  vec2 f2 = f * f;
  vec2 f3 = f2 * f;
  vec2 w0 = (1.0 - 3.0 * f + 3.0 * f2 - f3) / 6.0;
  vec2 w1 = (4.0 - 6.0 * f2 + 3.0 * f3) / 6.0;
  vec2 w3 = f3 / 6.0;
  vec2 w2 = 1.0 - w0 - w1 - w3;
  vec2 s0 = w0 + w1;
  vec2 s1 = w2 + w3;
  vec2 t0 = (i - 0.5 + w1 / s0) / size;
  vec2 t1 = (i + 1.5 + w3 / s1) / size;
  return (glowDecode(texture(tex, t0).rgb) * s0.x + glowDecode(texture(tex, vec2(t1.x, t0.y)).rgb) * s1.x) * s0.y
       + (glowDecode(texture(tex, vec2(t0.x, t1.y)).rgb) * s0.x + glowDecode(texture(tex, t1).rgb) * s1.x) * s1.y;
}

// One octave of grain: the kernel of grainOctave in FS_DEVELOP, a quadratic B-spline of white noise divided by its
// exact standard deviation, with the noise from a texture. Along an axis the first two of the three lattice points
// share one bilinear read, the third has its own: four reads in place of nine hashes.
vec3 grainOctave(vec2 p) {
  vec2 c = floor(p + 0.5);                 // nearest lattice point
  vec2 d = p - c;                          // -0.5 .. 0.5
  vec2 wa = 0.5 * (0.5 - d) * (0.5 - d);
  vec2 wb = 0.75 - d * d;
  vec2 wc = 0.5 * (0.5 + d) * (0.5 + d);
  vec2 s = wa + wb;
  vec2 a = (c - 0.5 + wb / s) / NOISE;     // between the middles of texels c - 1 and c
  vec2 b = (c + 1.5) / NOISE;
  vec3 n = s.y * (s.x * texture(tG, a).rgb + wc.x * texture(tG, vec2(b.x, a.y)).rgb)
         + wc.y * (s.x * texture(tG, vec2(a.x, b.y)).rgb + wc.x * texture(tG, b).rgb);
  vec2 v = wa * wa + wb * wb + wc * wc;    // variance of the weights, per axis
  return (n - 0.5) * (3.4505963 * inversesqrt(v.x * v.y));   // 255 / sqrt((256^2 - 1) / 12): the deviation of a byte
}

// Two octaves, as in FS_DEVELOP. The second reads another part of the noise with its channels changed round.
vec3 grain(vec2 uv) {
  vec2 q = uv * uGrainAxis * uGrain.x;     // position in grain cells
  vec3 n = (grainOctave(q + 1.5) + 0.6 * grainOctave(2.0 * q + 77.0).gbr) * 0.8574929;   // 1 / sqrt(1 + 0.6^2)
  n = mix(vec3(n.g), n, uGrain.z);
  n.rb *= uGrain.w;
  return n;
}

float mean(vec3 v) { return (v.r + v.g + v.b) / 3.0; }

// The curves of three layers, each read at its own place: x runs from 0 to 1 along the strip.
vec3 strip(sampler2D t, vec3 x, float row) {
  x = seat(clamp(x, 0.0, 1.0) * (STRIP - 1.0)) / STRIP;
  return vec3(texture(t, vec2(x.r, row)).r, texture(t, vec2(x.g, row)).g, texture(t, vec2(x.b, row)).b);
}
vec3 film(vec3 x, float row) { return strip(tS, (x - STRIP_LO) / (STRIP_HI - STRIP_LO), row); }

// A cube over density; x runs from 0 to 1 along each edge.
vec3 cube(highp sampler3D t, vec3 x) {
  float n = float(textureSize(t, 0).x);
  return texture(t, seat(clamp(x, 0.0, 1.0) * (n - 1.0)) / n).rgb;
}

void main() {
  vec2 pos = gl_FragCoord.xy - uCell;      // see FS_DEVELOP: exact, so a cell of a sheet is drawn like a picture alone
  vec2 uv = pos * uUv.xy + uUv.zw;
  vec3 base = texture(uBase, uv).rgb;

  // Scene light, the camera, and what the three layers get of it.
  vec3 e = expose(cameraExposure(sceneLight(base, uv), uv));

  // Glow reaches the film together with the image: a wide veil in place of part of the light, and light that comes
  // back through the base, mostly into the red-sensitive layer. A uniform field keeps its exposure.
  vec3 B = glowDecode(texture(uGlowB, uv).rgb);
  vec3 H = glowSmooth(uGlowH, uv, uGlowSize);
#ifdef GLOW_RGBA8
  // 8-bit targets hold the light before exposure and white balance (see FS_GLOW_SOURCE)
  B *= uCam;
  H *= uCam;
#endif
  if (uGlowRgb) {
    B = expose(B);
    H = expose(H);
  }
  vec3 raw = (mix(e, B, uBloom) + uHal * H) / (1.0 + uHal);
  vec3 x = log(raw + TINY) * 0.4342944819 + uFilmOff;

  // Development. A layer is held back by what is developed in all three: silver, which on a slide is what the
  // positive lacks. The curves without couplers answer the density at the exposure that is left.
  vec3 S = film(x, 0.25);
  if (uSlide) S = uSilver - S;
  vec3 D = film(x - uCouplers * S, 0.75);

  // Grain lives in the density of the dye.
  if (uGrain.y > 0.0) D += uGrain.y * sqrt(max(D, 0.02)) * grain(uv);

  vec3 P;                                  // dye density of what is looked at
  if (uSlide) {
    // Saturation spreads the layers around their mean, less towards clear film: the highlights would take a tint.
    vec3 u = D - uGrey;
    float m = mean(u);
    P = clamp(uGrey + m + mix(1.0, uPrint.y, smoothstep(0.0, CLEAR, mean(D))) * (u - m), vec3(0.0), uDmax);
  } else {
    // The enlarger, then paper of the wanted grade: the contrast turns around grey, which is 0 here.
    vec3 u = cube(tN, (D - PRINT_LO) / (uReach - PRINT_LO)) + uOff;
    float m = mean(u);
    vec3 y = uGrey + uPrint.x * (m + uPrint.y * (u - m) - uPrint.z);
    P = strip(tP, (y - PAPER_LO) / (PAPER_HI - PAPER_LO), 0.5);
  }

  // Light through the dyes to the eye, white and black of the medium, and into sRGB.
  vec3 light = uView * exp(cube(tV, P / uDmax) * 2.302585093) * uPrint.w;
  float Y = dot(light, LUMA);
  light *= max(uFinish.x * Y + uFinish.y, 0.0) / max(Y, 1e-6);
  vec3 col = chromaKnee(light);

  // Display, as in FS_DEVELOP.
  vec3 srgb = encodeSrgb(col) + hash3(uvec3(pos + uPixelOffset, 5u)).x * uDither;
  fragColor = vec4(mix(srgb, encodeSrgb(base), uOriginal), 1.0);
}
`;

  // How a GPU's texture filter treats the fraction between two texels: 4096 places between the middles of a texel that
  // holds 0 and one that holds 1, from left to right and from top to bottom. The target takes the bits of the floats,
  // which every WebGL2 can write and read back. CUBE: along z of a 2 x 2 x 2 texture.
  var FS_FILTER = `
#ifdef CUBE
uniform highp sampler3D uTex;
#else
uniform sampler2D uTex;
#endif
out uvec4 bits;
void main() {
  float i = floor(gl_FragCoord.x) + 64.0 * floor(gl_FragCoord.y);
  float u = 0.25 + 0.5 * (i + 0.5) / 4096.0;
#ifdef CUBE
  bits = uvec4(floatBitsToUint(texture(uTex, vec3(0.5, 0.5, u)).r));
#else
  bits = uvec4(floatBitsToUint(texture(uTex, vec2(u, 0.5)).r));
#endif
}
`;

  // One level of a mip chain from the level above (see renderMipmaps). Four taps a quarter
  // of an output pixel from its centre: where the level above is twice as large each tap
  // lands in the middle of one of its texels and the result is the exact 2 x 2 average;
  // where its size was odd the bilinear taps share the texels out smoothly.
  var FS_MIPMAP = `
uniform sampler2D uTex;      // the level above, and only that level
uniform vec2 uInvSize;       // 1 / size of the level being written
out vec4 fragColor;
void main() {
  vec2 uv = gl_FragCoord.xy * uInvSize;
  vec2 q = 0.25 * uInvSize;
  fragColor = 0.25 * (texture(uTex, uv + vec2(-q.x, -q.y)) + texture(uTex, uv + vec2(q.x, -q.y))
                    + texture(uTex, uv + vec2(-q.x, q.y)) + texture(uTex, uv + q));
}
`;

  // ===========================================================================
  // 4. The engine
  // ===========================================================================

  var MAX_SOURCE_EDGE = 4096;      // larger sources are scaled down before the upload
  var MAX_PIXEL_RATIO = 2;         // highest cap of the canvas backing store
  var MIN_PIXEL_RATIO = 0.5;       // lowest cap setPixelRatio() accepts
  var GLOW_LONG_EDGE = 512;        // long edge of the glow source, whatever the output size
  var GLOW_LEVELS = 5;             // 512, 256, 128, 64 and 32 px
  var GLOW_RANGE_LIMIT = 64;       // 8-bit glow targets: the most light their code is ever scaled to
  var SCRATCH_SIZE = 1024;         // tile size for exports and other read-backs
  var SHEET_LIMIT = 2048;          // longest edge of a sheet of thumbnails
  var THUMB_SIZE = 96;             // edge of a thumbnail when none is asked for
  var HISTOGRAM_EDGE = 256;        // long edge of the render behind the histogram
  var AREA_TEXELS = 12;            // the neighbourhood that tells a lamp from a sky: 1/12 of the long edge
  // Tables that are kept, the ones used last, by the first word of their names; of the other kinds all stay
  var KEPT_TABLES = { film: 16, print: 32 };
  var KEPT_LOOKS = 8;              // pairs of film and medium whose solved white, black and grey are kept

  /*
   * Blur stages available to the glow, each about twice as wide as the one before
   * (standard deviation as a share of the frame's long edge, measured on the filters):
   *   stage 0   0.18 %   the glow source under a 3 x 3 tent
   *   stage 1   0.43 %   pyramid level 1 (256 px)
   *   stage 2   0.93 %   level 2
   *   stage 3   1.9 %    level 3
   *   stage 4   3.8 %    level 4 (32 px)
   * Because the pyramid always starts at 512 px along the frame's long edge, the glow
   * looks the same on a phone preview and in a full-size export.
   */

  // Bloom: a wide veil. Next to a bright edge it falls to 10 % of the source at 4 % of the
  // frame and to 1 % at 8 %.
  var BLOOM_WEIGHTS = [0, 0, 0.10, 0.30, 0.60];

  // Halation: a core at a fractional stage plus a fainter skirt on the next two stages,
  // like the real halo, which is bright at the source and fades out slowly. At
  // halationRadius 1 it falls to 10 % of the source at 0.7 % of the frame and to 3 % at
  // 1.5 %; the radius setting slides the whole set up or down the stages.
  var HALATION_STAGE = 0.75;
  var HALATION_SKIRT = 0.4;

  function halationWeights(radius) {
    var top = GLOW_LEVELS - 1, w = [], sum = 0, amp = 1, j;
    for (j = 0; j <= top; j++) w.push(0);
    var pos = HALATION_STAGE + Math.log(radius) / Math.LN2;
    for (j = 0; j < 3; j++) {
      var p = clamp(pos + j, 0, top), i0 = Math.floor(p), f = p - i0;
      w[i0] += amp * (1 - f);
      if (i0 < top) w[i0 + 1] += amp * f;
      sum += amp;
      amp *= HALATION_SKIRT;
    }
    for (j = 0; j <= top; j++) w[j] /= sum;
    return w;
  }

  // options.padding: one number for all sides, or { top, right, bottom, left }.
  function readPadding(p) {
    if (p && typeof p === 'object') {
      return { top: Math.max(0, num(p.top, 0)), right: Math.max(0, num(p.right, 0)), bottom: Math.max(0, num(p.bottom, 0)), left: Math.max(0, num(p.left, 0)) };
    }
    var v = Math.max(0, num(p, 0));
    return { top: v, right: v, bottom: v, left: v };
  }

  // Intrinsic pixel size of a canvas, image or bitmap.
  function elementSize(el) {
    return { w: el.naturalWidth || el.videoWidth || el.width || 0, h: el.naturalHeight || el.videoHeight || el.height || 0 };
  }

  // Row-major 3 x 3 (three rows) -> the column-major list GLSL expects.
  function columns(m) {
    return [m[0][0], m[1][0], m[2][0], m[0][1], m[1][1], m[2][1], m[0][2], m[1][2], m[2][2]];
  }

  /*
   * What a look is developed from: null for a film of the model 'hand', else { film, paper, antihalation }: the names of
   * its profiles, paper null for a slide, and the class of the film's halation (see FilmLab.spectral.halation). A film
   * with a profile on a paper that has none is a film of the model 'hand' there. The fields read here come from
   * js/profiles.js and may change while the page lives, so a job asks once and keeps the answer.
   */
  function profileOf(look) {
    var film = look.film, slide = film && film.type === 'slide';
    if (!film || film.model !== 'profile' || !slide && !(look.paper && look.paper.model === 'profile')) return null;
    return { film: film.profile, paper: slide ? null : look.paper.profile, antihalation: film.antihalation };
  }

  /*
   * The numbers of js/spectral.js as constants of the shaders that read its tables, so that none is typed twice; steps
   * and shift are what measureFilter() found.
   */
  function tableConstants(S, filter) {
    function real(v) { var t = String(Number(v.toPrecision(9))); return /[.e]/.test(t) ? t : t + '.0'; }     // 9 digits give back any float32
    function matrix(m) { return 'mat3(' + columns(m).map(real).join(', ') + ')'; }
    var out = '';
    function put(type, name, text) { out += 'const ' + type + ' ' + name + ' = ' + text + ';\n'; }
    ['EXPO', 'STRIP', 'STRIP_LO', 'STRIP_HI', 'PAPER_LO', 'PAPER_HI', 'PRINT_LO', 'HUES', 'LIGHTS', 'J_LO', 'J_HI', 'CLEAR', 'TINY'].forEach(function (name) {
      put('float', name, real(S[name]));
    });
    put('float', 'CAM_FL', real(S.CAM.FL));
    put('float', 'CAM_AW', real(S.CAM.Aw));
    put('float', 'CAM_K', real(S.CAM.K));
    put('float', 'CAM_CZ', real(S.CAM.cz));
    put('float', 'CAM_P', real(S.CAM.P));
    put('vec3', 'LUMA', 'vec3(' + S.LUMA.map(real).join(', ') + ')');
    put('mat3', 'CAM_TO', matrix(S.CAM.to));
    put('mat3', 'CAM_FROM', matrix(S.CAM.from));
    put('float', 'NOISE', real(NOISE_SIZE));
    put('float', 'FILTER_STEPS', real(filter.steps));
    put('float', 'FILTER_SHIFT', real(filter.shift));
    return out;
  }

  // What a cancelled job rejects with: a DOMException named 'AbortError', like fetch().
  function abortError(message) {
    if (typeof DOMException === 'function') return new DOMException(message, 'AbortError');
    var err = new Error(message);
    err.name = 'AbortError';
    return err;
  }

  /**
   * FilmLab.createEngine(canvas, options) -> engine
   *
   * options.background   [r, g, b], sRGB 0..1, shown around the image (default 0.055 grey)
   * options.padding      CSS px kept free around the image at zoom 1 (default 0); a number,
   *                      or { top, right, bottom, left } when overlays cover part of the canvas
   * options.maxPixelRatio  cap of the backing store in device pixels per CSS px; 2 by
   *                      default and never more. A lower value (1 or 1.5) trades sharpness
   *                      for speed on a slow GPU: the develop pass costs per pixel.
   *                      engine.setPixelRatio() changes it later.
   * options.glowFormat   'rgba8' forces the 8-bit fallback for the glow targets (for testing)
   * options.mipmaps      'render' forces the fallback that builds the mip chains of the
   *                      source by rendering them (for testing)
   * options.tableFilter  'cut' reads the tables of films from measured profiles as on a GPU whose
   *                      filter cuts fractions off, 'cut, not shifted' the same without the
   *                      shift that makes up for it (for testing)
   * options.reference    true: films from measured profiles as the published model has them,
   *                      without white, black and grey put in their places (for testing)
   * options.dither       false: no noise against banding (for testing)
   *
   * The whole API is listed at the top of this file. Setters never draw: call render() or
   * requestRender() afterwards. Throws an Error with a readable message when WebGL2 is
   * not available.
   */
  function createEngine(canvas, options) {
    options = options || {};
    if (!canvas || typeof canvas.getContext !== 'function') {
      throw new Error('FilmLab.createEngine: a canvas element is required.');
    }
    var gl = null;
    try {
      gl = canvas.getContext('webgl2', {
        alpha: false, depth: false, stencil: false, antialias: false,
        preserveDrawingBuffer: false, powerPreference: 'high-performance'
      });
    } catch (err) {
      gl = null;
    }
    if (!gl) {
      throw new Error('FilmLab: WebGL2 is not available here (an old browser, graphics acceleration ' +
        'switched off, or a canvas that already has another kind of context), so the film engine cannot start.');
    }

    var engine = {};
    var background = vec3(options.background, [0.055, 0.055, 0.055]);
    var padding = readPadding(options.padding);
    var pixelRatioCap = clamp(num(options.maxPixelRatio, MAX_PIXEL_RATIO), 0.25, MAX_PIXEL_RATIO);
    var params = mergeParams(null, null);
    var look = { film: TEST_LOOKS.films[0], paper: TEST_LOOKS.papers[0] };
    var view = { zoom: 1, cx: 0.5, cy: 0.5 };
    var compare = 0;           // 0: the result, 1: the untouched original (a momentary cross-fade)
    var strength = 1;          // how much of the look the result carries: 1 all of it, 0 none
    var source = null;         // { def: the object given to setSource, width, height, s: derived numbers }
    var sourceSerial = 0;      // changes with every setSource; part of the glow cache key
    var contextSerial = 0;     // changes with every context loss
    var cssW = 1, cssH = 1;    // CSS size of the canvas
    var disposed = false;
    var rafId = 0;
    var res = null;            // all GL objects; null while the context is lost
    var tables = new Map();    // the tables of films from measured profiles by name, the one used longest ago first
    var looks = new Map();     // and what FilmLab.spectral knows of a film on a medium
    var shown = null;          // the table set of the picture on the canvas
    var noise = null;          // the noise behind their grain, as a table

    // --- GL plumbing ---------------------------------------------------------

    function isLost() { return !res || gl.isContextLost(); }

    // Tells the page that the context or the source has changed state (see engine.onChange).
    function notify(kind) {
      var listener = engine.onChange;
      if (typeof listener !== 'function') return;
      try {
        listener.call(engine, kind);
      } catch (err) {
        // a listener that fails must not take the engine with it
        if (typeof console !== 'undefined') console.error(err);
      }
    }

    function compileShader(type, text) {
      var shader = gl.createShader(type);
      gl.shaderSource(shader, text);
      gl.compileShader(shader);
      if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS) && !gl.isContextLost()) {
        var log = gl.getShaderInfoLog(shader);
        gl.deleteShader(shader);
        throw new Error('FilmLab: a shader did not compile.\n' + log);
      }
      return shader;
    }

    // Links a program and looks up its uniforms; 'samplers' maps sampler names to texture units.
    function makeProgram(vertexShader, fragmentText, samplers) {
      var fragmentShader = compileShader(gl.FRAGMENT_SHADER, fragmentText);
      var id = gl.createProgram();
      gl.attachShader(id, vertexShader);
      gl.attachShader(id, fragmentShader);
      gl.linkProgram(id);
      gl.deleteShader(fragmentShader);
      if (!gl.getProgramParameter(id, gl.LINK_STATUS) && !gl.isContextLost()) {
        throw new Error('FilmLab: a shader program did not link.\n' + gl.getProgramInfoLog(id));
      }
      var u = {}, count = gl.getProgramParameter(id, gl.ACTIVE_UNIFORMS), i, name;
      for (i = 0; i < count; i++) {
        name = gl.getActiveUniform(id, i).name;
        u[name] = gl.getUniformLocation(id, name);
      }
      gl.useProgram(id);
      for (name in samplers) gl.uniform1i(u[name], samplers[name]);
      return { id: id, u: u };
    }

    // 'wrap' says what a read beyond the border returns; the edge texel unless told otherwise.
    function setFilter(min, mag, wrap) {
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, min);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, mag);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap || gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap || gl.CLAMP_TO_EDGE);
    }

    // A texture one can render into.
    function makeTarget(w, h, internalFormat, wrap) {
      var tex = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texStorage2D(gl.TEXTURE_2D, 1, internalFormat, w, h);
      setFilter(gl.LINEAR, gl.LINEAR, wrap);
      var fbo = gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
      return { tex: tex, fbo: fbo, w: w, h: h };
    }

    function freeTarget(t) {
      if (t) { gl.deleteFramebuffer(t.fbo); gl.deleteTexture(t.tex); }
    }

    // Can this GPU render into half-float textures? The extension alone is not proof on
    // every driver, so an attachment is tried as well.
    function halfFloatTargets() {
      if (!gl.getExtension('EXT_color_buffer_float') && !gl.getExtension('EXT_color_buffer_half_float')) return false;
      var t = makeTarget(4, 4, gl.RGBA16F);
      var ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE;
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      freeTarget(t);
      return ok;
    }

    /*
     * Does generateMipmap reduce an sRGB texture in linear light? The engine counts on it
     * (the glow source, thumbnails and every zoomed-out view read the reduced levels), but
     * OpenGL ES only recommends it. The test: a 2 x 2 checkerboard of black and white
     * reduces to one texel that holds half the light, which is stored as code value 188. A
     * driver that averages the stored code values instead writes 128, and would take more
     * than half of the light out of every small lamp.
     */
    function linearMipmaps() {
      var tex = gl.createTexture(), px = new Uint8Array(4);
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, 2, 2, 0, gl.RGBA, gl.UNSIGNED_BYTE,
        new Uint8Array([255, 255, 255, 255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255, 255]));
      gl.generateMipmap(gl.TEXTURE_2D);
      var fbo = gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 1);
      if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE) {
        gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
      }
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.deleteFramebuffer(fbo);
      gl.deleteTexture(tex);
      // No answer (the level could not be read) is no reason to distrust the driver.
      return !(px[3] === 255 && px[0] < 158);
    }

    // Forgets GL errors raised earlier, so that the next getError() speaks about what follows.
    function clearErrors() {
      for (var i = 0; i < 8 && gl.getError() !== gl.NO_ERROR; i++) { /* dropped */ }
    }

    function errorName(code) {
      var names = ['INVALID_ENUM', 'INVALID_VALUE', 'INVALID_OPERATION', 'INVALID_FRAMEBUFFER_OPERATION', 'OUT_OF_MEMORY'];
      for (var i = 0; i < names.length; i++) if (gl[names[i]] === code) return names[i];
      return 'error 0x' + code.toString(16);
    }

    function bindTexture(unit, tex) {
      gl.activeTexture(gl.TEXTURE0 + unit);
      gl.bindTexture(gl.TEXTURE_2D, tex);
    }

    function drawInto(target) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, target.fbo);
      gl.viewport(0, 0, target.w, target.h);
    }

    // --- tables --------------------------------------------------------------

    /*
     * Uploads a table: { width, height, depth, channels (4 unless said), half | bytes }. The only function that does. It
     * sets the state of the upload itself, because imageTexture() leaves premultiplying on, and with that the browser
     * refuses a cube and spoils a flat table; it restores nothing, because imageTexture() sets its own state too.
     */
    function tableTexture(t, wrapX, wrapY) {
      var cube = t.depth > 1, kind = cube ? gl.TEXTURE_3D : gl.TEXTURE_2D, tex = gl.createTexture();
      var one = t.channels === 1, format = one ? gl.RED : gl.RGBA;
      var store = t.bytes ? gl.RGBA8 : (one ? gl.R16F : gl.RGBA16F), type = t.bytes ? gl.UNSIGNED_BYTE : gl.HALF_FLOAT;
      gl.bindTexture(kind, tex);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      if (cube) {
        gl.texStorage3D(kind, 1, store, t.width, t.height, t.depth);
        gl.texSubImage3D(kind, 0, 0, 0, 0, t.width, t.height, t.depth, format, type, t.half);
        gl.texParameteri(kind, gl.TEXTURE_WRAP_R, gl.CLAMP_TO_EDGE);
      } else {
        gl.texStorage2D(kind, 1, store, t.width, t.height);
        gl.texSubImage2D(kind, 0, 0, 0, t.width, t.height, format, type, t.bytes || t.half);
      }
      gl.texParameteri(kind, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(kind, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(kind, gl.TEXTURE_WRAP_S, wrapX || gl.CLAMP_TO_EDGE);
      gl.texParameteri(kind, gl.TEXTURE_WRAP_T, wrapY || gl.CLAMP_TO_EDGE);
      return tex;
    }

    /*
     * How the texture filter of this GPU treats the fraction between two texels of a table (see FS_FILTER):
     * { steps, cuts }, steps being 0 when it knows more of them than a half float tells apart. A GPU that rounds errs to
     * both sides, one that cuts off reads half a step too little on average.
     *
     * failed: true when what came back is no ramp from 0 to 1, or one of fewer than 16 steps, the least a GPU may have.
     * Then the reading is at fault and says nothing about the filter. Taken at its word, a target that stays black would
     * be a filter of one step that cuts, and every table would be read half a texel off.
     */
    function filterOf(vertexShader, cube) {
      var half = new Uint16Array(cube ? 32 : 8), i;
      half.fill(0x3C00, half.length / 2);              // 1 in the second half of the texels: along x of a flat table, along z of a cube
      var P = makeProgram(vertexShader, GLSL_HEAD + (cube ? '#define CUBE\n' : '') + FS_FILTER, { uTex: 0 });
      gl.activeTexture(gl.TEXTURE0);
      var tex = tableTexture({ width: 2, height: cube ? 2 : 1, depth: cube ? 2 : 1, half: half });
      var target = gl.createTexture(), fbo = gl.createFramebuffer(), bits = new Uint32Array(4096 * 4);
      gl.activeTexture(gl.TEXTURE1);
      gl.bindTexture(gl.TEXTURE_2D, target);
      gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA32UI, 64, 64);
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, target, 0);
      gl.viewport(0, 0, 64, 64);
      gl.disable(gl.SCISSOR_TEST);
      gl.bindVertexArray(res.vao);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
      gl.readPixels(0, 0, 64, 64, gl.RGBA_INTEGER, gl.UNSIGNED_INT, bits);
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.deleteFramebuffer(fbo);
      gl.deleteTexture(target);
      gl.deleteTexture(tex);
      gl.deleteProgram(P.id);
      gl.activeTexture(gl.TEXTURE0);

      var read = new Float32Array(bits.buffer), least = 1, miss = 0;
      for (i = 0; i < 4096; i++) {
        var v = read[i * 4], step = i ? v - read[i * 4 - 4] : 0;
        if (step > 0) least = Math.min(least, step);
        miss += (v - (i + 0.5) / 4096) / 4096;
      }
      var steps = Math.round(1 / least);
      if (!(read[0] < 1 / 16 && read[4095 * 4] > 15 / 16) || steps < 16) return { steps: 0, cuts: false, failed: true };
      return steps > 1024 ? { steps: 0, cuts: false } : { steps: steps, cuts: miss * steps < -0.25 };
    }

    // The same for flat tables and cubes, with the shift that the shaders need. The two have never been seen to differ;
    // should they, the shift is right for the cubes, whose steps are the coarse ones. Where nothing could be measured
    // there is no shift: at worst the tables are then read half a step off.
    function measureFilter(vertexShader) {
      if (/^cut/.test(options.tableFilter || '')) return { steps: 256, cuts: true, forced: true, shift: options.tableFilter === 'cut' ? 0.5 / 256 : 0 };
      var flat = filterOf(vertexShader, false), cube = filterOf(vertexShader, true);
      var known = cube.failed ? flat : cube;
      return { steps: known.steps || 256, cuts: known.cuts, forced: false, shift: known.cuts ? 0.5 / known.steps : 0, flat: flat, cube: cube };
    }

    /*
     * What only films from measured profiles need of a context: two programs, the texture of each table that was drawn
     * with here, and the noise. Made when the first of these films is drawn; a mockup without them pays nothing. The
     * textures go with the context, the tables themselves stay: after a loss they are uploaded again at their next use.
     */
    function tableParts() {
      var r = res;
      if (r.parts) return r.parts;
      var vertexShader = compileShader(gl.VERTEX_SHADER, VERTEX_SHADER), filter = measureFilter(vertexShader);
      var head = GLSL_HEAD + (r.rgba8 ? '#define GLOW_RGBA8\n' : '') + (filter.forced ? '#define FILTER_CUT_HERE\n' : '') +
        tableConstants(FilmLab.spectral, filter) + GLSL_HASH + GLSL_GLOW_CODEC + GLSL_SCENE + GLSL_TABLES;
      var parts = { filter: filter, textures: new Map(), pSource: null, pDevelop: null };
      parts.pDevelop = makeProgram(vertexShader, head + GLSL_KNEE + FS_DEVELOP_TABLES,
        { uBase: 0, uEmis: 1, uGlowH: 2, uGlowB: 3, tE: 4, tS: 5, tN: 6, tP: 7, tV: 8, tC: 9, tG: 10 });
      // 8-bit targets hold light, whatever the film
      if (!r.rgba8) parts.pSource = makeProgram(vertexShader, head + '#define GLOW_LAYERS\n' + FS_GLOW_SOURCE, { uBase: 0, uEmis: 1, tE: 4 });
      gl.deleteShader(vertexShader);
      r.parts = parts;
      if (r.rgba8 && source) setGlowRange();
      return parts;
    }

    // Binds a table; its texture is made at its first use in this context.
    function bindTable(unit, table, wrapX, wrapY) {
      var textures = res.parts.textures;
      gl.activeTexture(gl.TEXTURE0 + unit);
      if (textures.has(table)) gl.bindTexture(table.depth > 1 ? gl.TEXTURE_3D : gl.TEXTURE_2D, textures.get(table));
      else textures.set(table, tableTexture(table, wrapX, wrapY));
    }

    /*
     * A table by its name, made when it is not there. A name says all that the table is made from, so equal names are
     * equal tables, and none is ever changed. The table belongs to 'set' until that is closed.
     */
    function takeTable(set, name, make) {
      var key = REV + ' ' + name, kept = tables.get(key);
      if (kept) tables.delete(key);                    // a Map keeps the order of its entries: this one is now the last
      else {
        kept = { table: make(), users: 0 };
        kept.table.name = key;
      }
      tables.set(key, kept);
      kept.users++;
      set.held.push(kept);
      return kept.table;
    }

    // Lets go of the film strips and print cubes beyond KEPT_TABLES that no open set uses, with their textures.
    function trimTables() {
      Object.keys(KEPT_TABLES).forEach(function (kind) {
        var names = Array.from(tables.keys()).filter(function (key) { return key.split(' ')[1] === kind; });
        var over = names.length - KEPT_TABLES[kind];
        names.forEach(function (key) {
          var kept = tables.get(key);
          if (over <= 0 || kept.users) return;
          var textures = !isLost() && res.parts && res.parts.textures;
          if (textures && textures.has(kept.table)) {
            gl.deleteTexture(textures.get(kept.table));
            textures.delete(kept.table);
          }
          tables.delete(key);
          over--;
        });
      });
    }

    /*
     * Everything the profiles 'own' (see profileOf) are developed with: { key, tables, uniforms, close() }. What is
     * missing is made here and now. Whoever takes a set closes it: its tables stay for as long as it is open, and may
     * go afterwards.
     */
    function takeSet(own, p) {
      var S = FilmLab.spectral;
      var pair = own.film + ' ' + own.paper, set = { key: setKey(own, p), held: [], tables: null, uniforms: null };
      set.close = function () {
        set.held.forEach(function (kept) { kept.users--; });
        set.held = [];
        trimTables();
      };
      try {
        var keep = function (name, make) { return takeTable(set, name, make); };
        var known = looks.get(pair) || { look: null, keep: null };
        known.keep = keep;                             // the look asks the store in the name of the set that is being made
        known.look = known.look || S.look({
          film: own.film, paper: own.paper, reference: !!options.reference,
          keep: function (name, make) { return known.keep(name, make); }
        });
        looks.delete(pair);
        looks.set(pair, known);
        if (looks.size > KEPT_LOOKS) looks.delete(looks.keys().next().value);
        var chain = known.look.tables(p), film = known.look.film;
        set.uniforms = chain.uniforms;
        set.tables = {
          exposure: keep('exposure ' + own.film, function () { return S.exposureTexture(film); }),
          chroma: keep('chroma', function () { return S.chromaTexture(S.pack()); }),
          film: chain.tables.film, print: chain.tables.print, paper: chain.tables.paper, view: chain.tables.view
        };
      } catch (err) {
        set.close();
        throw err;
      }
      trimTables();
      return set;
    }

    // What a table set and its uniforms depend on.
    function setKey(own, p) { return [own.film, own.paper, p.push, p.chroma, p.grade, p.print].join(' '); }

    // Creates every GL object. Runs at start-up and again after a context loss. Returns
    // false when a source was current and could not be uploaded again: it has been dropped.
    function build() {
      var r = { pyramid: null, thumbPyramid: null, scratch: null, sheet: null, texBase: null, texEmis: null, pMip: null, parts: null };
      r.rgba8 = options.glowFormat === 'rgba8' || !halfFloatTargets();
      r.renderMips = options.mipmaps === 'render' || !linearMipmaps();
      var head = GLSL_HEAD + (r.rgba8 ? '#define GLOW_RGBA8\n' : '') + GLSL_HASH + GLSL_GLOW_CODEC;
      var vertexShader = compileShader(gl.VERTEX_SHADER, VERTEX_SHADER);
      r.pSource = makeProgram(vertexShader, head + GLSL_SCENE + FS_GLOW_SOURCE, { uBase: 0, uEmis: 1 });
      r.pDown = makeProgram(vertexShader, head + FS_GLOW_DOWN, { uTex: 0 });
      r.pUp = makeProgram(vertexShader, head + FS_GLOW_UP, { uCur: 0, uCoarse: 1 });
      r.pDevelop = makeProgram(vertexShader, head + GLSL_SCENE + FS_DEVELOP, { uBase: 0, uEmis: 1, uGlowH: 2, uGlowB: 3 });
      if (r.renderMips) r.pMip = makeProgram(vertexShader, GLSL_HEAD + FS_MIPMAP, { uTex: 0 });
      gl.deleteShader(vertexShader);

      // one triangle that covers the viewport
      r.vao = gl.createVertexArray();
      gl.bindVertexArray(r.vao);
      r.vbo = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, r.vbo);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
      gl.enableVertexAttribArray(0);
      gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);

      // stands in for the emissive layer of sources that have none
      r.texBlack = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, r.texBlack);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 255]));
      setFilter(gl.NEAREST, gl.NEAREST);

      gl.disable(gl.DEPTH_TEST);
      gl.disable(gl.BLEND);
      gl.disable(gl.DITHER);
      r.maxTexture = gl.getParameter(gl.MAX_TEXTURE_SIZE);
      res = r;
      if (!source) return true;
      var problem = uploadSource();
      if (!problem) return true;
      dropSource();
      // Reported through engine.onChange ('sourcelost'); a page without a listener gets a line in the console.
      if (typeof engine.onChange !== 'function' && typeof console !== 'undefined') {
        console.warn('FilmLab: the picture could not be uploaded again after the WebGL context came back (' + problem +
          '). Give the engine a source again with setSource().');
      }
      return false;
    }

    // --- source --------------------------------------------------------------

    // Returns the element itself, or a smaller copy when it exceeds the texture limit.
    function fitForUpload(el, maxEdge) {
      var size = elementSize(el), long = Math.max(size.w, size.h);
      if (long <= maxEdge) return el;
      var k = maxEdge / long;
      var w = Math.max(1, Math.round(size.w * k)), h = Math.max(1, Math.round(size.h * k));
      var cur = el, cw = size.w, ch = size.h, step, ctx;
      // Halve step by step first: one big reduction with drawImage skips pixels and aliases.
      while (cw >= 2 * w && ch >= 2 * h) {
        step = document.createElement('canvas');
        step.width = cw = Math.max(1, Math.round(cw / 2));
        step.height = ch = Math.max(1, Math.round(ch / 2));
        ctx = step.getContext('2d');
        ctx.imageSmoothingQuality = 'high';
        ctx.drawImage(cur, 0, 0, cw, ch);
        cur = step;
      }
      step = document.createElement('canvas');
      step.width = w;
      step.height = h;
      ctx = step.getContext('2d');
      ctx.imageSmoothingQuality = 'high';
      ctx.drawImage(cur, 0, 0, w, h);
      return step;
    }

    // Uploads a picture as an sRGB texture with mipmaps: sampling returns linear light,
    // and reductions (thumbnails, the glow source, a zoomed-out view) average correctly.
    function imageTexture(el) {
      var tex = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      // premultiplied: transparent areas (for instance of an emissive layer) read as black
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
      gl.pixelStorei(gl.UNPACK_COLORSPACE_CONVERSION_WEBGL, gl.BROWSER_DEFAULT_WEBGL);
      try {
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, gl.RGBA, gl.UNSIGNED_BYTE, el);
      } catch (err) {
        // what is not a picture, or comes from another origin, is refused with an exception:
        // the texture made for it must not stay behind
        gl.deleteTexture(tex);
        throw err;
      }
      gl.generateMipmap(gl.TEXTURE_2D);
      setFilter(gl.LINEAR_MIPMAP_LINEAR, gl.LINEAR);
      return tex;
    }

    /*
     * The mip chain of an sRGB texture, rendered level by level from the level above: the
     * replacement for generateMipmap on a GPU that reduces code values instead of light (see
     * linearMipmaps). Sampling an sRGB texture returns linear light and writing into one
     * encodes it again, so the plain average in FS_MIPMAP is an average of light. Where the
     * driver will not render into a level, its own version of that level stays.
     */
    function renderMipmaps(tex, w, h) {
      var r = res, P = r.pMip, fbo = gl.createFramebuffer(), k;
      gl.useProgram(P.id);
      gl.bindVertexArray(r.vao);
      gl.disable(gl.SCISSOR_TEST);
      bindTexture(0, tex);
      setFilter(gl.LINEAR, gl.LINEAR);
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      for (k = 1; w > 1 || h > 1; k++) {
        w = Math.max(1, w >> 1);
        h = Math.max(1, h >> 1);
        // Read level k - 1 and nothing else, write level k. Both must lie inside the
        // texture's level range, or the framebuffer is not complete.
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_BASE_LEVEL, k - 1);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAX_LEVEL, k);
        gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, k);
        if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) break;
        gl.viewport(0, 0, w, h);
        gl.uniform2f(P.u.uInvSize, 1 / w, 1 / h);
        gl.drawArrays(gl.TRIANGLES, 0, 3);
      }
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.deleteFramebuffer(fbo);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_BASE_LEVEL, 0);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAX_LEVEL, 1000);
      setFilter(gl.LINEAR_MIPMAP_LINEAR, gl.LINEAR);
    }

    function freePyramid(py) {
      if (!py) return;
      py.down.forEach(freeTarget);
      py.hal.forEach(freeTarget);
      py.bloom.forEach(freeTarget);
    }

    /*
     * The targets of one glow pyramid. Beyond their border they read as the mirror image of
     * what lies inside it: the best guess at a scene that goes on past the frame. With the
     * edge texel repeated instead, a lamp or a bright strip on the border would count as
     * light that continues outwards for ever, and glow far more than the same thing inside
     * the picture.
     */
    function allocPyramid(w0, h0) {
      var format = res.rgba8 ? gl.RGBA8 : gl.RGBA16F, k;
      var py = { w: w0, h: h0, down: [], hal: [], bloom: [], downKey: '', halKey: '' };
      for (k = 0; k < GLOW_LEVELS; k++) {
        var w = w0 >> k, h = h0 >> k;
        py.down[k] = makeTarget(w, h, format, gl.MIRRORED_REPEAT);                              // the blurred, halved picture
        if (k < GLOW_LEVELS - 1) py.hal[k] = makeTarget(w, h, format, gl.MIRRORED_REPEAT);      // halation, accumulated up to level 0
        if (k >= 1 && k < GLOW_LEVELS - 1) py.bloom[k] = makeTarget(w, h, format, gl.MIRRORED_REPEAT);   // bloom, up to level 1
      }
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      return py;
    }

    // Makes sure the glow pyramid fits the current source. Both edges of its first level
    // are multiples of 16, so that four halvings stay exact.
    function makePyramid() {
      var r = res;
      var long = Math.max(source.width, source.height), short = Math.min(source.width, source.height);
      var shortEdge = Math.max(16, Math.round(GLOW_LONG_EDGE * short / long / 16) * 16);
      var w0 = source.width >= source.height ? GLOW_LONG_EDGE : shortEdge;
      var h0 = source.width >= source.height ? shortEdge : GLOW_LONG_EDGE;
      if (!r.pyramid || r.pyramid.w !== w0 || r.pyramid.h !== h0) {
        freePyramid(r.pyramid);
        freePyramid(r.thumbPyramid);
        r.thumbPyramid = null;             // made again when a thumbnail needs it
        r.pyramid = allocPyramid(w0, h0);
      }
      // whatever the targets hold belongs to another picture
      r.pyramid.downKey = r.pyramid.halKey = '';
      if (r.thumbPyramid) r.thumbPyramid.downKey = r.thumbPyramid.halKey = '';
    }

    /*
     * Uploads the current source. Returns '' when that worked and the reason when it did
     * not: the object given to setSource may have been released since (a closed ImageBitmap,
     * a canvas set to size 0), the browser may refuse its pixels, or the GPU may be out of
     * memory. Nothing of a failed upload is kept; the caller drops the source.
     */
    function uploadSource() {
      var r = res, def = source.def, problem = '';
      var limit = Math.min(MAX_SOURCE_EDGE, r.maxTexture);
      gl.deleteTexture(r.texBase);
      gl.deleteTexture(r.texEmis);
      r.texBase = r.texEmis = null;
      clearErrors();
      try {
        var size = elementSize(def.base), emisSize = def.emissive ? elementSize(def.emissive) : null;
        if (!(size.w > 0 && size.h > 0)) {
          problem = 'source.base holds no pixels any more';
        } else if (emisSize && !(emisSize.w > 0 && emisSize.h > 0)) {
          problem = 'source.emissive holds no pixels any more';
        } else {
          var base = fitForUpload(def.base, limit), baseSize = elementSize(base);
          var emis = def.emissive ? fitForUpload(def.emissive, limit) : null;
          r.texBase = imageTexture(base);
          r.baseEdge = Math.max(baseSize.w, baseSize.h);       // long edge of the base texture in texels
          r.texEmis = emis ? imageTexture(emis) : null;
          // A context lost on the way is not the picture's fault: it is uploaded again on restore.
          var code = gl.getError();
          if (code !== gl.NO_ERROR && code !== gl.CONTEXT_LOST_WEBGL) {
            problem = 'WebGL did not take the pixels (' + errorName(code) + ')';
          } else if (r.renderMips) {
            renderMipmaps(r.texBase, baseSize.w, baseSize.h);
            if (emis) renderMipmaps(r.texEmis, elementSize(emis).w, elementSize(emis).h);
          }
        }
      } catch (err) {
        problem = (err && err.message) || String(err);
      }
      if (problem) {
        gl.deleteTexture(r.texBase);
        gl.deleteTexture(r.texEmis);
        r.texBase = r.texEmis = null;
        return problem;
      }
      makePyramid();
      if (r.rgba8) setGlowRange();
      return '';
    }

    // Forgets the source: only the background is drawn until setSource() is called again.
    function dropSource() {
      source = null;
      view = clampView(view);
    }

    // --- glow ----------------------------------------------------------------

    /*
     * 8-bit glow targets only: the most light one point of the current source can hold,
     * which their square-root code is scaled to (GLSL_GLOW_CODEC). That is paper white
     * after the highlight expansion, plus the emissive layer, times the boost that clipped
     * areas get in the glow source. Light beyond GLOW_RANGE_LIMIT is dimmed.
     */
    function setGlowRange() {
      var r = res, s = source.s;
      var most = (s.white * (1 + 3 * s.expand) + s.emissiveGain) * (1 + 10 * s.expand);
      var range = clamp(most, 0.25, GLOW_RANGE_LIMIT);
      [r.pSource, r.pDown, r.pUp, r.pDevelop].concat(r.parts ? r.parts.pDevelop : []).forEach(function (P) {
        gl.useProgram(P.id);
        gl.uniform1f(P.u.uGlowRange, range);
      });
    }

    function setSceneUniforms(u, cam, vignette) {
      var s = source.s;
      var diag = Math.sqrt(source.width * source.width + source.height * source.height);
      gl.uniform4f(u.uSrc, s.invContrast, s.expand, s.emissiveGain, s.white);
      if (u.uCam) gl.uniform3f(u.uCam, cam[0], cam[1], cam[2]);      // the 8-bit glow source does without it
      gl.uniform3f(u.uVig, 2 * source.width / diag, 2 * source.height / diag, clamp(vignette, 0, 1));
    }

    // Walks up a pyramid: out[k] = weights[k] * down[k] + tent(out[k + 1]), for k down to 'last'.
    function accumulate(py, out, weights, last) {
      var P = res.pUp, u = P.u, k;
      var top = GLOW_LEVELS - 1;
      while (top > last + 1 && weights[top] === 0) top--;      // nothing to fetch from empty coarse levels
      gl.useProgram(P.id);
      for (k = top - 1; k >= last; k--) {
        var first = k === top - 1;
        var coarse = first ? py.down[top] : out[k + 1];
        drawInto(out[k]);
        bindTexture(0, py.down[k].tex);
        bindTexture(1, coarse.tex);
        gl.uniform2f(u.uInvSize, 1 / out[k].w, 1 / out[k].h);
        // Level 0 is the unblurred glow source: give it a 3 x 3 tent of its own, so that
        // even the tightest halo is soft.
        var spread = k === 0 ? 0.5 : 0;
        gl.uniform2f(u.uCurSpread, spread / py.down[k].w, spread / py.down[k].h);
        gl.uniform2f(u.uCoarseTexel, 1 / coarse.w, 1 / coarse.h);
        gl.uniform2f(u.uWeights, weights[k], first ? weights[top] : 1);
        gl.drawArrays(gl.TRIANGLES, 0, 3);
      }
    }

    /*
     * What the glow targets depend on, as cache keys: the source, the camera step (exposure,
     * white balance, vignette) and, for halation, its radius. Every other slider, panning
     * and zooming leave them alone. 8-bit targets hold the light before exposure and white
     * balance (see FS_GLOW_SOURCE), so there these two do not count either. With 'exposure', the
     * exposure table of a film, the targets hold what that film's layers get, and depend on it.
     */
    function glowState(p, exposure) {
      var cam = cameraGain(p);
      var radius = clamp(p.halationRadius, 0.25, 4);
      var downKey = (res.rgba8 ? [sourceSerial, p.vignette] : [sourceSerial, cam[0], cam[1], cam[2], p.vignette]).join(',');
      if (exposure) downKey += ',' + exposure.name;
      return { cam: cam, radius: radius, downKey: downKey, halKey: downKey + ',' + radius, exposure: exposure || null };
    }

    // Renders what is out of date in one pyramid. The passes are small, but they only run
    // when something they depend on has changed.
    function fillPyramid(py, p, state) {
      if (state.downKey === py.downKey && state.halKey === py.halKey) return;
      var r = res, P, u, k;

      gl.disable(gl.SCISSOR_TEST);
      gl.bindVertexArray(r.vao);
      if (state.downKey !== py.downKey) {
        // what the film sees, small
        P = state.exposure ? r.parts.pSource : r.pSource; u = P.u;
        gl.useProgram(P.id);
        if (state.exposure) bindTable(4, state.exposure);
        drawInto(py.down[0]);
        bindTexture(0, r.texBase);
        bindTexture(1, r.texEmis || r.texBlack);
        setSceneUniforms(u, state.cam, p.vignette);
        gl.uniform2f(u.uInvSize, 1 / py.down[0].w, 1 / py.down[0].h);
        gl.uniform1f(u.uAreaLod, Math.max(0, Math.log(r.baseEdge / AREA_TEXELS) / Math.LN2));
        gl.drawArrays(gl.TRIANGLES, 0, 3);

        // repeated halving
        P = r.pDown; u = P.u;
        gl.useProgram(P.id);
        for (k = 1; k < GLOW_LEVELS; k++) {
          drawInto(py.down[k]);
          bindTexture(0, py.down[k - 1].tex);
          gl.uniform2f(u.uTexel, 1 / py.down[k - 1].w, 1 / py.down[k - 1].h);
          gl.uniform2f(u.uInvSize, 1 / py.down[k].w, 1 / py.down[k].h);
          gl.drawArrays(gl.TRIANGLES, 0, 3);
        }

        accumulate(py, py.bloom, BLOOM_WEIGHTS, 1);
        py.downKey = state.downKey;
      }
      accumulate(py, py.hal, halationWeights(state.radius), 0);
      py.halKey = state.halKey;
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    }

    /*
     * Brings halation and bloom up to date for a parameter set and returns the pyramid
     * that holds them. The canvas, exports and the histogram share one pyramid. Thumbnails
     * take their glow settings from each film's defaults; when those differ from the
     * picture on the canvas (a vignette, another halation radius) they get a pyramid of
     * their own, so that refreshing the thumbnails does not make the canvas rebuild its
     * glow, and the other way round. 'exposure': see glowState.
     */
    function updateGlow(p, forThumb, exposure) {
      var r = res, main = r.pyramid;
      if (!(p.bloom > 0) && !(p.halation > 0)) return main;      // nothing will be read from it
      var state = glowState(p, exposure);
      // A main pyramid that holds nothing yet may as well be filled for the thumbnail.
      if (forThumb && main.downKey !== '' && (main.downKey !== state.downKey || main.halKey !== state.halKey)) {
        if (!r.thumbPyramid) r.thumbPyramid = allocPyramid(main.w, main.h);
        fillPyramid(r.thumbPyramid, p, state);
        return r.thumbPyramid;
      }
      fillPyramid(main, p, state);
      return main;
    }

    // --- develop -------------------------------------------------------------

    function grainSettings(film, p, pxPerWidth) {
      var g = film.grain || {};
      var chroma = clamp(num(g.chroma, 0.5), 0, 1);
      var size = Math.max(0.05, num(g.size, 1) * p.grainSize);
      var grainsPerWidth = 2200 / size;       // grain cells along the long edge of a 35 mm frame
      var cells = 1, rms = 0;
      if (pxPerWidth > 0 && p.grain > 0) {
        cells = Math.min(grainsPerWidth, pxPerWidth);       // never finer than a pixel
        // grain smaller than a pixel averages out, so what is left gets weaker
        rms = 0.06 * p.grain * Math.max(0, 1 + 0.35 * p.push) * Math.min(1, pxPerWidth / grainsPerWidth);
      }
      // mixing the channels towards green lowers the variance of red and blue: 'norm' restores it
      return { cells: cells, rms: rms, chroma: chroma, norm: 1 / Math.sqrt((1 - chroma) * (1 - chroma) + chroma * chroma) };
    }

    /*
     * Gets ready what a job needs before its target is bound: its model, unless the job knows it already, the tables of a
     * film from a measured profile, unless the job holds some already, and the glow. One picture has its glow in the
     * exposures of its film's layers; thumbnails share theirs between films, and 8-bit targets hold light, so there the
     * develop pass exposes what it reads.
     */
    function prepare(job, forThumb) {
      if (job.own === undefined) job.own = profileOf(job.look);
      if (job.own && !job.set) job.set = takeSet(job.own, job.p);
      if (job.set) tableParts();
      var exposure = job.set && !forThumb && !res.rgba8 ? job.set.tables.exposure : null;
      job.glowRgb = !exposure;
      job.pyramid = updateGlow(job.p, forThumb, exposure);
    }

    /** Ends a job: its tables may go now. */
    function finish(job) {
      if (job.set) job.set.close();
      job.set = null;
    }

    /*
     * Draws the developed picture into the framebuffer and viewport that are bound now, after prepare(job).
     *   job.look         { film, paper }
     *   job.p            a complete parameter set
     *   job.uv           [sx, sy, ox, oy]: image uv = position in the picture * s + o
     *   job.cell         [x, y]: where the picture starts in the target (default 0, 0: the
     *                    position in the picture is the fragment coordinate itself)
     *   job.pxPerWidth   output pixels along the image's long edge (0: no grain)
     *   job.original     0..1, the share of the untouched original (see originalShare)
     *   job.dither       default true; job.pixelOffset [x, y]: where this tile of a larger
     *                    picture starts, for the dither
     *   job.pyramid      the glow pyramid to read; job.own, job.set, job.glowRgb: see prepare()
     */
    function develop(job) {
      var P = job.set ? res.parts.pDevelop : res.pDevelop;
      gl.useProgram(P.id);
      gl.bindVertexArray(res.vao);
      setPicture(P.u, job);
      if (job.set) setProfile(P.u, job); else setLookByHand(P.u, job);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
    }

    // The part of a job that both models share: the picture, the camera, the glow targets, grain, display.
    function setPicture(u, job) {
      var r = res, p = job.p, py = job.pyramid;
      bindTexture(0, r.texBase);
      bindTexture(1, r.texEmis || r.texBlack);
      bindTexture(2, py.hal[0].tex);
      bindTexture(3, py.bloom[1].tex);

      setSceneUniforms(u, cameraGain(p), p.vignette);
      gl.uniform4f(u.uUv, job.uv[0], job.uv[1], job.uv[2], job.uv[3]);
      gl.uniform2f(u.uCell, job.cell ? job.cell[0] : 0, job.cell ? job.cell[1] : 0);
      gl.uniform2f(u.uGlowSize, py.hal[0].w, py.hal[0].h);

      var g = grainSettings(job.look.film || TEST_LOOKS.films[0], p, job.pxPerWidth);
      var long = Math.max(source.width, source.height);
      gl.uniform4f(u.uGrain, g.cells, g.rms, g.chroma, g.norm);
      gl.uniform2f(u.uGrainAxis, source.width / long, source.height / long);

      gl.uniform1f(u.uOriginal, clamp(job.original || 0, 0, 1));
      gl.uniform1f(u.uDither, job.dither === false || options.dither === false ? 0 : 1 / 255);
      gl.uniform2f(u.uPixelOffset, job.pixelOffset ? job.pixelOffset[0] : 0, job.pixelOffset ? job.pixelOffset[1] : 0);
    }

    // The film and print of the model 'hand'.
    function setLookByHand(u, job) {
      var p = job.p, film = job.look.film || TEST_LOOKS.films[0], d = deriveLook(job.look, p);

      var bloomMix = clamp(0.35 * p.bloom, 0, 1);
      var halGain = 0.15 * Math.pow(Math.max(0, p.halation), 1.5);
      var tint = vec3(film.halation && film.halation.tint, [1, 0.32, 0.08]);
      gl.uniform2f(u.uGlow, bloomMix, halGain);
      gl.uniform3f(u.uHalTint, tint[0], tint[1], tint[2]);
      gl.uniform3f(u.uHalNorm, 1 / (1 + halGain * tint[0]), 1 / (1 + halGain * tint[1]), 1 / (1 + halGain * tint[2]));

      gl.uniformMatrix3fv(u.uSens, false, columns(d.sens));
      gl.uniform3f(u.uLeOffset, d.leOffset[0], d.leOffset[1], d.leOffset[2]);
      gl.uniform3f(u.uGamma, d.gamma[0], d.gamma[1], d.gamma[2]);
      gl.uniform3f(u.uToe, d.toe[0], d.toe[1], d.toe[2]);
      gl.uniform3f(u.uRange, d.range[0], d.range[1], d.range[2]);
      gl.uniform2f(u.uFilmK, d.toeK, d.shoulderK);

      gl.uniform1f(u.uSat, d.sat);
      gl.uniformMatrix3fv(u.uCouple, false, columns(d.matrix || IDENTITY));

      gl.uniform1i(u.uType, d.slide ? 1 : 0);
      if (d.slide) {
        gl.uniform1f(u.uSlideGain, d.slideGain);
      } else {
        gl.uniform3f(u.uPrintLight, d.printLight[0], d.printLight[1], d.printLight[2]);
        gl.uniform4f(u.uPaper, d.paperGamma, d.paperRange, d.paperToeK, d.paperShoulderK);
        gl.uniform2f(u.uBlack, d.blackOffset, d.blackScale);
        gl.uniform3f(u.uPaperTone, d.paperTone[0], d.paperTone[1], d.paperTone[2]);
        gl.uniform3f(u.uPaperBase, d.paperBase[0], d.paperBase[1], d.paperBase[2]);
      }
    }

    // Film and print from a measured profile: the tables of job.set and the numbers beside them.
    function setProfile(u, job) {
      var p = job.p, S = FilmLab.spectral, t = job.set.tables, k = job.set.uniforms, defaults = job.look.film.defaults || {};
      function three(place, v) { gl.uniform3f(place, v[0], v[1], v[2]); }

      bindTable(4, t.exposure);
      bindTable(5, t.film);
      // a slide has no paper, but no sampler may point at nothing
      bindTable(6, t.print || t.view);
      bindTable(7, t.paper || t.film);
      bindTable(8, t.view);
      bindTable(9, t.chroma, gl.REPEAT);
      if (p.grain > 0 && job.pxPerWidth > 0) {
        noise = noise || { width: NOISE_SIZE, height: NOISE_SIZE, depth: 1, bytes: noiseBytes() };
        bindTable(10, noise, gl.REPEAT, gl.REPEAT);
      } else {
        bindTexture(10, res.texBlack);
      }

      gl.uniform1f(u.uBloom, clamp(0.35 * p.bloom, 0, 1));
      three(u.uHal, S.halation(job.own.antihalation, clamp(p.halation, 0, 1), num(defaults.halation, 0)));
      gl.uniform1i(u.uGlowRgb, job.glowRgb ? 1 : 0);

      gl.uniform1i(u.uSlide, k.slide ? 1 : 0);
      three(u.uFilmOff, k.filmOff);
      three(u.uSilver, k.silver);
      gl.uniformMatrix3fv(u.uCouplers, false, k.couplers[0].concat(k.couplers[1], k.couplers[2]));     // rows are the layers that hold back
      three(u.uReach, t.print ? t.print.hi : [1, 1, 1]);
      three(u.uGrey, k.grey);
      three(u.uOff, [k.off[0] - k.grey[0], k.off[1] - k.grey[1], k.off[2] - k.grey[2]]);
      three(u.uDmax, k.dmax);
      gl.uniform4f(u.uPrint, k.grade, k.spread, S.STOP * k.print, k.lamp);
      gl.uniformMatrix3fv(u.uView, false, columns(k.view));
      gl.uniform2f(u.uFinish, k.finish[0], k.finish[1]);
    }

    /*
     * The share of the untouched original in a picture, for job.original. The look is
     * applied with 'strength' and the canvas can cross-fade to the original on top of that:
     *
     *   shown = mix(mix(original, developed, strength), original, compare)
     *         = mix(developed, original, 1 - strength * (1 - compare))
     *
     * The second form is what the shader computes: one cross-fade of display values, as
     * it always did for compare. Exports and the histogram take the strength and leave
     * the compare fade out; thumbnails take neither.
     */
    function originalShare(withCompare) {
      var c = withCompare ? compare : 0;
      return strength === 1 ? c : 1 - strength * (1 - c);
    }

    function scratchEdge() { return Math.min(SCRATCH_SIZE, res.maxTexture); }

    // The target behind every read-back; made when the first one is asked for.
    function scratchTarget() {
      var r = res;
      if (!r.scratch) {
        var edge = scratchEdge();
        r.scratch = makeTarget(edge, edge, gl.RGBA8);
      }
      return r.scratch;
    }

    /*
     * The target a sheet of thumbnails of w x h px is drawn into: the scratch target when
     * the sheet fits in it, otherwise a larger target of its own, which is kept for the
     * next sheet and replaced when that one does not fit. Returns null when the GPU has
     * no room for it.
     */
    function sheetTarget(w, h) {
      var r = res, scratch = scratchTarget();
      if (w <= scratch.w && h <= scratch.h) return scratch;
      if (!r.sheet || r.sheet.w < w || r.sheet.h < h) {
        var sw = Math.max(w, r.sheet ? r.sheet.w : 0), sh = Math.max(h, r.sheet ? r.sheet.h : 0);
        freeTarget(r.sheet);
        r.sheet = null;
        clearErrors();
        var made = makeTarget(sw, sh, gl.RGBA8);
        var ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE && gl.getError() === gl.NO_ERROR;
        gl.bindFramebuffer(gl.FRAMEBUFFER, null);
        if (!ok) { freeTarget(made); return null; }
        r.sheet = made;
      }
      return r.sheet;
    }

    // Develops into the scratch target and reads the pixels back, top row first.
    // 'into' (optional) receives them; it must hold w * h * 4 bytes. The caller ends the job with finish().
    function readBack(w, h, job, into) {
      prepare(job, false);
      var scratch = scratchTarget();
      gl.bindFramebuffer(gl.FRAMEBUFFER, scratch.fbo);
      gl.viewport(0, 0, w, h);
      gl.disable(gl.SCISSOR_TEST);
      develop(job);
      var out = into || new Uint8Array(w * h * 4);
      gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, out);
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      return out;
    }

    // --- thumbnails ----------------------------------------------------------

    // What one thumbnail shows: the given look with its film's default glow, the current
    // exposure and white balance, then the given parameters on top. No grain, full strength.
    function thumbJob(opt) {
      opt = opt || {};
      var thumbLook = { film: opt.film || look.film, paper: opt.paper || look.paper };
      var p = mergeParams(thumbLook.film.defaults, { exposure: params.exposure, temp: params.temp, tint: params.tint });
      p = mergeParams(p, opt.params);
      p.grain = 0;
      return { look: thumbLook, p: p, pxPerWidth: 0 };
    }

    // Copies one square out of a sheet of pixels (both top row first).
    function cutSquare(pixels, sheetWidth, x, y, size) {
      var image = new ImageData(size, size), row = size * 4;
      for (var j = 0; j < size; j++) {
        var from = ((y + j) * sheetWidth + x) * 4;
        image.data.set(pixels.subarray(from, from + row), j * row);
      }
      return image;
    }

    /*
     * Thumbnails of the centre crop for a list of { film, paper, params }, each size x size.
     * They are drawn side by side on one sheet and come back in one read: the read is what
     * makes the browser wait for the GPU, so twelve thumbnails cost one wait instead of
     * twelve. The sheet is the scratch target, or a larger one when the list needs it, up
     * to 2048 px along an edge: 441 thumbnails of 96 px, 49 of 288 px. (Only a list beyond
     * that, or a GPU without room for the larger sheet, takes one read per sheet.)
     *
     * Each thumbnail is the same, bit for bit, as when it is drawn alone. Two things make
     * that so. The shader takes its position from the corner of its own cell (uCell), which
     * is exact arithmetic. And the cells start on even pixels: a GPU picks the mip level
     * from blocks of 2 x 2 pixels, and this keeps the blocks where they are for a
     * thumbnail drawn alone at 0, 0.
     */
    function drawThumbs(list, sizeWanted, name) {
      if (!source) throw new Error('FilmLab engine.' + name + ': no source has been set.');
      if (isLost()) throw new Error('FilmLab engine.' + name + ': the WebGL context is lost.');
      var edge = scratchEdge();
      var size = clamp(Math.round(num(sizeWanted, THUMB_SIZE)), 1, edge);
      var step = Math.min(edge, size + (size & 1));
      var side = Math.min(source.width, source.height);
      var su = side / source.width, sv = side / source.height;
      var uv = [su / size, sv / size, 0.5 - su / 2, 0.5 - sv / 2];
      var jobs = [], out = [], i;
      for (i = 0; i < list.length; i++) {
        var job = thumbJob(list[i]);
        job.uv = uv;
        // thumbnails with the same glow are drawn one after the other: the pyramid is then
        // rebuilt once for each kind of glow, not every time the kind changes
        job.glowKey = (job.p.bloom > 0 || job.p.halation > 0) ? glowState(job.p).halKey : '';
        jobs.push(job);
      }
      if (!jobs.length) return out;
      // The sheet: as square as the list allows, so that it stays small.
      var most = Math.max(1, Math.floor(Math.min(SHEET_LIMIT, res.maxTexture) / step));    // cells along an edge at most
      var cols = Math.min(most, Math.ceil(Math.sqrt(jobs.length))), rows = Math.min(most, Math.ceil(jobs.length / cols));
      var sheet = sheetTarget((cols - 1) * step + size, (rows - 1) * step + size);
      if (!sheet) {
        // no room for a sheet of that size: several sheets in the scratch target
        sheet = scratchTarget();
        cols = rows = Math.max(1, Math.floor(sheet.w / step));
      }
      var perSheet = cols * rows;
      for (var first = 0; first < jobs.length; first += perSheet) {
        var count = Math.min(perSheet, jobs.length - first), order = [];
        var w = (Math.min(count, cols) - 1) * step + size, h = (Math.ceil(count / cols) - 1) * step + size;
        for (i = 0; i < count; i++) order.push(i);
        order.sort(function (a, b) {
          var ka = jobs[first + a].glowKey, kb = jobs[first + b].glowKey;
          return ka < kb ? -1 : (ka > kb ? 1 : a - b);
        });
        for (i = 0; i < count; i++) {
          var n = order[i], cell = jobs[first + n];
          var x = (n % cols) * step, y = Math.floor(n / cols) * step;
          prepare(cell, true);                           // may draw into the pyramid: bind the sheet after it
          cell.cell = [x, y];
          gl.bindFramebuffer(gl.FRAMEBUFFER, sheet.fbo);
          gl.viewport(x, y, size, size);
          gl.enable(gl.SCISSOR_TEST);
          gl.scissor(x, y, size, size);
          develop(cell);
          finish(cell);
        }
        gl.disable(gl.SCISSOR_TEST);
        var pixels = new Uint8Array(w * h * 4);
        gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
        gl.bindFramebuffer(gl.FRAMEBUFFER, null);
        // a context lost on the way leaves the sheet unread: no thumbnails rather than black ones
        if (gl.isContextLost()) throw new Error('FilmLab engine.' + name + ': the WebGL context was lost on the way.');
        for (i = 0; i < count; i++) out.push(cutSquare(pixels, w, (i % cols) * step, Math.floor(i / cols) * step, size));
      }
      return out;
    }

    // --- export --------------------------------------------------------------

    /*
     * Everything an export needs, fixed at the moment it starts: the size, the tiles and
     * the settings. Later calls to setLook, setParams or setStrength do not reach an export
     * that is already running.
     */
    function exportPlan(maxEdge, name) {
      var long = Math.max(source.width, source.height), held = heldEdge();
      var wanted = num(maxEdge, held);                     // no size given: the full picture
      var edge = Math.min(wanted >= 1 ? wanted : held, held);
      var W = Math.max(1, Math.round(source.width * edge / long));
      var H = Math.max(1, Math.round(source.height * edge / long));
      var out = document.createElement('canvas');
      out.width = W;
      out.height = H;
      // The pixels arrive from readPixels and leave through toBlob or getImageData, so the
      // canvas is kept in main memory: no upload to the GPU and no second read-back.
      var ctx = out.getContext('2d', { willReadFrequently: true });
      if (!ctx) throw new Error('FilmLab engine.' + name + ': the browser could not make a canvas of ' + W + ' x ' + H + ' px.');
      var tw = Math.min(scratchEdge(), W), th = Math.min(scratchEdge(), H);
      var image = ctx.createImageData(tw, th), tiles = [], tx, ty;
      for (ty = 0; ty < H; ty += th) {
        for (tx = 0; tx < W; tx += tw) tiles.push([tx, ty]);
      }
      return {
        name: name, canvas: out, ctx: ctx, W: W, H: H, tw: tw, th: th, tiles: tiles,
        image: image, bytes: new Uint8Array(image.data.buffer), serial: sourceSerial, context: contextSerial,
        job: { look: look, own: profileOf(look), p: params, original: originalShare(false), pxPerWidth: Math.max(W, H) }
      };
    }

    // Renders one tile of an export and puts it into the export's canvas.
    function exportTile(plan, index) {
      var tx = plan.tiles[index][0], ty = plan.tiles[index][1], job = plan.job;
      job.uv = [1 / plan.W, 1 / plan.H, tx / plan.W, ty / plan.H];
      job.pixelOffset = [tx, ty];
      readBack(plan.tw, plan.th, job, plan.bytes);
      // A context lost on the way leaves the tile unread. Better no picture than one with a hole in it.
      if (gl.isContextLost()) throw new Error('FilmLab engine.' + plan.name + ': the WebGL context was lost during the export.');
      plan.ctx.putImageData(plan.image, tx, ty, 0, 0, Math.min(plan.tw, plan.W - tx), Math.min(plan.th, plan.H - ty));
    }

    // --- view ----------------------------------------------------------------

    // The part of the canvas the image may use at zoom 1, in CSS px.
    function freeArea() {
      var w = Math.max(1, cssW - padding.left - padding.right);
      var h = Math.max(1, cssH - padding.top - padding.bottom);
      return { x: padding.left, y: padding.top, w: w, h: h };
    }

    // Size of the displayed image in CSS px for a zoom.
    function displaySize(zoom) {
      var a = freeArea();
      var fit = Math.min(a.w / source.width, a.h / source.height);
      return { w: source.width * fit * zoom, h: source.height * fit * zoom, fit: fit };
    }

    // Long edge of the picture as the engine holds it, in pixels: the size of the source,
    // or less when the upload had to be scaled down to the texture limit.
    function heldEdge() {
      var long = Math.max(source.width, source.height);
      return res && res.baseEdge ? Math.min(long, res.baseEdge) : long;
    }

    // The pixel ratio the screen asks for, as far as the engine ever follows it.
    function screenRatio() {
      return Math.min((typeof window !== 'undefined' && window.devicePixelRatio) || 1, MAX_PIXEL_RATIO);
    }

    // The pixel ratio of the backing store: the screen's own, up to the cap.
    function pixelRatio() { return Math.min(screenRatio(), pixelRatioCap); }

    /*
     * Size of the buffer WebGL really draws into. That is the size of the canvas, unless
     * the browser could not allocate so much: then the buffer is smaller and is stretched
     * over the canvas, and viewport, scissor and image coordinates must follow the buffer.
     * While the context is lost the buffer reports 0 x 0; the canvas size stands in.
     */
    function bufferSize() {
      var w = gl.drawingBufferWidth, h = gl.drawingBufferHeight;
      return { w: w > 0 ? w : canvas.width, h: h > 0 ? h : canvas.height };
    }

    /*
     * The largest zoom: up to 8 screen pixels per image pixel, and never less than 8x.
     * Screen pixels are counted on the backing store the canvas has at the screen's own
     * ratio (at most 2), whatever the cap is at the moment, so that lowering the pixel
     * ratio while a slider moves does not move the limit and with it the view. The store
     * has whole pixels (see fitBackingStore), hence the rounding: with the cap at its
     * default the limit is the one the store itself gives.
     */
    function maxZoom() {
      if (!source) return 8;
      var long = Math.max(source.width, source.height);
      var storeRatio = Math.max(1, Math.round(cssW * screenRatio())) / cssW;
      var perPixel = displaySize(1).fit * storeRatio * long / heldEdge();
      return Math.max(8, 8 / perPixel);
    }

    // Zoom stays between "fits" and maxZoom. An axis along which the image fits is centred;
    // along the other the image may be dragged until its edge reaches the padding line.
    function clampView(v) {
      var zoom = clamp(num(v.zoom, 1), 1, maxZoom());
      var cx = clamp(num(v.cx, 0.5), 0, 1), cy = clamp(num(v.cy, 0.5), 0, 1);
      if (source) {
        var a = freeArea(), s = displaySize(zoom);
        var hx = a.w / (2 * s.w), hy = a.h / (2 * s.h);     // half the free area, as a share of the image
        cx = hx >= 0.5 ? 0.5 : clamp(cx, hx, 1 - hx);
        cy = hy >= 0.5 ? 0.5 : clamp(cy, hy, 1 - hy);
      }
      return { zoom: zoom, cx: cx, cy: cy };
    }

    // Where the image sits, in pixels of the drawing buffer, y down. The origin is snapped to
    // whole pixels: that keeps 1:1 pixels crisp and the grain lattice in step with the pixel grid.
    function deviceRect() {
      var a = freeArea(), s = displaySize(view.zoom), buf = bufferSize();
      var sx = buf.w / cssW, sy = buf.h / cssH;
      return {
        x: Math.round((a.x + a.w / 2 - view.cx * s.w) * sx),
        y: Math.round((a.y + a.h / 2 - view.cy * s.h) * sy),
        w: s.w * sx,
        h: s.h * sy,
        sx: sx,
        sy: sy
      };
    }

    /*
     * Brings the backing store to the CSS size of the canvas times the pixel ratio and
     * clamps the view again. Returns true when the buffer had to be allocated anew, which
     * leaves the canvas empty until the next draw.
     */
    function fitBackingStore() {
      var ratio = pixelRatio(), changed = false;
      var w = canvas.clientWidth, h = canvas.clientHeight;
      if (w > 0 && h > 0) {
        var bw = Math.max(1, Math.round(w * ratio)), bh = Math.max(1, Math.round(h * ratio));
        if (canvas.width !== bw) { canvas.width = bw; changed = true; }
        if (canvas.height !== bh) { canvas.height = bh; changed = true; }
        cssW = w;
        cssH = h;
      } else {
        // not laid out (detached or hidden): keep the backing store as it is
        var buf = bufferSize();
        cssW = Math.max(1, buf.w / ratio);
        cssH = Math.max(1, buf.h / ratio);
      }
      view = clampView(view);
      return changed;
    }

    // --- public API ----------------------------------------------------------
    // The summary at the top of this file lists every call with what it costs.

    /**
     * source = { base, emissive (optional), emissiveGain, expand, undoContrast, width, height }
     * base and emissive: HTMLCanvasElement, HTMLImageElement or ImageBitmap, sRGB-encoded.
     *
     * The object is kept, not copied and never changed, because the picture is uploaded
     * from it again after a context loss: keep base and emissive alive and unchanged for
     * as long as they are the engine's source (see engine.onChange, 'sourcelost').
     *
     * Throws a readable Error when base is missing or holds no pixels (the picture that was
     * there stays), and when the picture cannot be uploaded, for instance a cross-origin
     * image, something that is no picture, or a GPU out of memory (the engine then has no
     * source and draws its background). The upload blocks until the GPU has taken the pixels.
     */
    engine.setSource = function (src) {
      if (!src || !src.base) throw new Error('FilmLab engine.setSource: source.base is missing.');
      var size = elementSize(src.base);
      if (!(size.w > 0 && size.h > 0)) {
        throw new Error('FilmLab engine.setSource: source.base has no pixels (an image that has not finished loading?).');
      }
      source = {
        def: src,
        width: num(src.width, 0) > 0 ? src.width : size.w,
        height: num(src.height, 0) > 0 ? src.height : size.h,
        s: deriveSource(src)
      };
      sourceSerial++;
      if (!isLost()) {
        var problem = uploadSource();
        if (problem) {
          dropSource();
          throw new Error('FilmLab engine.setSource: the picture could not be uploaded to the GPU (' + problem + ').');
        }
      }
      view = clampView(view);
    };

    /** True while the engine holds a picture. False before the first setSource, after an upload that failed, after 'sourcelost' and after dispose. */
    engine.hasSource = function () { return !!source; };

    /** look = { film, paper }. A missing member keeps the current one; paper is ignored for slide film. */
    engine.setLook = function (next) {
      if (!next) return;
      look = { film: next.film || look.film, paper: next.paper || look.paper };
    };

    /** Merges into the current parameters (see FilmLab.DEFAULT_PARAMS). */
    engine.setParams = function (partial) { params = mergeParams(params, partial); };

    engine.getParams = function () { return mergeParams(params, null); };

    /**
     * How much of the look the picture carries, 0..1 (default 1): the result is a cross-fade
     * of display values between the untouched original (0) and the developed picture (1).
     * It stays until it is set again and applies to the canvas, to exports and to the
     * histogram, not to thumbnails. Anything that is not a finite number is ignored.
     */
    engine.setStrength = function (s) { strength = clamp(num(s, strength), 0, 1); };

    engine.getStrength = function () { return strength; };

    /**
     * 0: the result, 1: the untouched original, between: cross-fade. For a quick look at
     * the original on the canvas: on top of the strength, and only there (exports, the
     * histogram and thumbnails ignore it).
     */
    engine.setCompare = function (t) { compare = clamp(num(t, 0), 0, 1); };

    /** view = { zoom, cx, cy }: zoom 1 fits the image; cx, cy (0..1) is the image point at the centre. */
    engine.setView = function (v) {
      v = v || {};
      view = clampView({ zoom: num(v.zoom, view.zoom), cx: num(v.cx, view.cx), cy: num(v.cy, view.cy) });
    };

    /** The view after clamping, plus the zoom limits. */
    engine.getView = function () {
      return { zoom: view.zoom, cx: view.cx, cy: view.cy, minZoom: 1, maxZoom: maxZoom() };
    };

    /** Where the image sits now: { x, y, width, height } in CSS px relative to the canvas. */
    engine.imageRect = function () {
      if (!source) return { x: cssW / 2, y: cssH / 2, width: 0, height: 0 };
      var r = deviceRect();
      return { x: r.x / r.sx, y: r.y / r.sy, width: r.w / r.sx, height: r.h / r.sy };
    };

    /** Changes the free space kept around the image at zoom 1 (see options.padding). */
    engine.setPadding = function (p) {
      padding = readPadding(p);
      view = clampView(view);
    };

    /**
     * Call after the CSS size of the canvas has changed. A backing store of another size is
     * an empty one: draw in the same task (render()), or the canvas is blank for a frame.
     */
    engine.resize = function () { fitBackingStore(); };

    /**
     * Changes the cap of the backing store, in device pixels per CSS px (0.5..2; the
     * screen's own ratio is never exceeded). Meant for drawing at 1 to 1.5 while a slider
     * or a gesture is moving and at 2 once it rests: the develop pass costs per pixel.
     * The view (zoom and centre) and every setting stay as they are. When the backing store
     * changes size it is empty, so a frame is requested here; nothing else needs doing.
     * Anything that is not a finite number is ignored.
     */
    engine.setPixelRatio = function (r) {
      if (!(typeof r === 'number' && isFinite(r))) return;
      pixelRatioCap = clamp(r, MIN_PIXEL_RATIO, MAX_PIXEL_RATIO);
      if (fitBackingStore()) engine.requestRender();
    };

    /**
     * Draws one frame now. The canvas keeps no copy of it (preserveDrawingBuffer is false):
     * to copy the canvas (drawImage, toBlob, toDataURL, createImageBitmap, readPixels) do it
     * right after this call, in the same task. For a file use exportCanvas or exportAsync.
     */
    engine.render = function () {
      if (disposed || isLost()) return;
      var buf = bufferSize(), bw = buf.w, bh = buf.h, job = null;
      if (source) {
        // the tables of the last frame, while they are those of this one; let go of when the look has changed
        var own = profileOf(look), last = shown;
        job = { look: look, own: own, p: params, set: own && last && last.key === setKey(own, params) ? last : null };
        prepare(job, false);
        shown = job.set;
        if (last && last !== shown) last.close();
      }

      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, bw, bh);
      gl.disable(gl.SCISSOR_TEST);
      gl.clearColor(background[0], background[1], background[2], 1);
      gl.clear(gl.COLOR_BUFFER_BIT);
      if (!source) return;

      // only the pixels the image covers are shaded
      var rect = deviceRect();
      var x0 = clamp(rect.x, 0, bw), x1 = clamp(Math.round(rect.x + rect.w), 0, bw);
      var y0 = clamp(rect.y, 0, bh), y1 = clamp(Math.round(rect.y + rect.h), 0, bh);
      if (x1 <= x0 || y1 <= y0) return;
      gl.enable(gl.SCISSOR_TEST);
      gl.scissor(x0, bh - y1, x1 - x0, y1 - y0);
      // gl_FragCoord counts from the bottom of the canvas, image rows from the top
      job.uv = [1 / rect.w, -1 / rect.h, -rect.x / rect.w, (bh - rect.y) / rect.h];
      job.pxPerWidth = Math.max(rect.w, rect.h);
      job.original = originalShare(true);
      develop(job);
      gl.disable(gl.SCISSOR_TEST);
    };

    /** Coalesces any number of calls into one draw on the next animation frame. */
    engine.requestRender = function () {
      if (rafId || disposed) return;
      rafId = requestAnimationFrame(function () {
        rafId = 0;
        engine.render();
      });
    };

    /**
     * { film, paper, size, params } -> ImageData, size x size (96 by default): the centre
     * crop of the image developed with the given look (a film or paper that is left out is
     * the current one). It uses the film's default glow settings, the current exposure and
     * white balance, then 'params' on top; grain is always off and the look is at full
     * strength. Neither the canvas nor the engine's own look and parameters are touched.
     * One read-back; for several thumbnails use renderThumbs, which needs one for all of them.
     */
    engine.renderThumb = function (opt) {
      opt = opt || {};
      return drawThumbs([opt], opt.size, 'renderThumb')[0];
    };

    /**
     * list of { film, paper, params }, { size } -> ImageData[] in the order of the list,
     * each exactly what renderThumb returns for that entry and size (96 px by default, 1024
     * at most). All thumbnails are drawn into one target and read back together. What is
     * not an array counts as an empty list. Like renderThumb it throws a readable Error
     * without a source or a context, and when the context goes on the way.
     */
    engine.renderThumbs = function (list, opt) {
      return drawThumbs(Array.isArray(list) ? list : [], opt && opt.size, 'renderThumbs');
    };

    /**
     * The picture as a 2D canvas, at most maxEdge px on the long side and never larger than
     * the picture the engine holds (the source, or its 4096 px copy when it was bigger).
     * Current look, parameters and strength; grain is computed for that size; the compare
     * fade is left out. Rendered in tiles of 1024 px, each read back: the call returns when
     * all are done. Throws a readable Error without a source or a context, also when the
     * context is lost on the way.
     */
    engine.exportCanvas = function (maxEdge) {
      if (!source) throw new Error('FilmLab engine.exportCanvas: no source has been set.');
      if (isLost()) throw new Error('FilmLab engine.exportCanvas: the WebGL context is lost.');
      var plan = exportPlan(maxEdge, 'exportCanvas');
      try {
        for (var i = 0; i < plan.tiles.length; i++) exportTile(plan, i);
      } finally {
        finish(plan.job);
      }
      return plan.canvas;
    };

    /**
     * { maxEdge, onProgress, signal } -> Promise of the same canvas exportCanvas(maxEdge)
     * returns, pixel for pixel (a plain number in place of the object is taken as maxEdge).
     * Every tile is rendered in a task of its own, so the page stays alive in between;
     * onProgress(fraction) is called after each tile and ends with 1.
     * The export keeps the look, parameters and strength it started with, and the tables of a
     * film from a measured profile.
     *
     * The promise rejects with a DOMException named 'AbortError' when signal (an AbortSignal)
     * aborts, and with an Error that says why when there is no source, when the WebGL
     * context is or gets lost, when the source is replaced, or when the engine is disposed
     * before the last tile; an exception thrown by onProgress rejects it too. Nothing is
     * thrown from the call itself. The canvas on the page is not drawn on; one frame is
     * requested when the export ends, whichever way it ends.
     */
    engine.exportAsync = function (opt) {
      opt = typeof opt === 'number' ? { maxEdge: opt } : (opt || {});
      var signal = opt.signal, onProgress = opt.onProgress;
      var aborted = function () { return !!(signal && signal.aborted); };
      var fail = function (text) { return new Error('FilmLab engine.exportAsync: ' + text); };
      var job = new Promise(function (resolve, reject) {
        if (aborted()) { reject(abortError('FilmLab engine.exportAsync: the export was aborted.')); return; }
        if (!source) { reject(fail('no source has been set.')); return; }
        if (isLost()) { reject(fail('the WebGL context is lost.')); return; }
        var plan = exportPlan(opt.maxEdge, 'exportAsync'), next = 0;
        function step() {
          try {
            if (aborted()) throw abortError('FilmLab engine.exportAsync: the export was aborted.');
            if (disposed) throw fail('the engine was disposed during the export.');
            // a context that went and came back in between is another context: its picture may be gone
            if (isLost() || plan.context !== contextSerial) throw fail('the WebGL context was lost during the export.');
            if (plan.serial !== sourceSerial) throw fail('the source was replaced during the export.');
            exportTile(plan, next);
            next++;
            if (typeof onProgress === 'function') onProgress(next / plan.tiles.length);
            if (next < plan.tiles.length) { setTimeout(step, 0); return; }
            if (aborted()) throw abortError('FilmLab engine.exportAsync: the export was aborted.');
            finish(plan.job);
            resolve(plan.canvas);
          } catch (err) {
            finish(plan.job);
            reject(err);
          }
        }
        setTimeout(step, 0);
      });
      // The promise handed out is the one that follows the redraw: a page that forgets to
      // handle a failed export still hears about it as an unhandled rejection.
      var redraw = function () { if (!disposed) engine.requestRender(); };
      return job.then(function (canvasOut) {
        redraw();
        return canvasOut;
      }, function (err) {
        redraw();
        throw err;
      });
    };

    /**
     * { l, r, g, b }: four Uint32Array(64) counting the picture as exported (current look,
     * parameters and strength; no grain, no compare fade) from a small render. l is
     * Rec.709 luma of the display values. One read-back. All zero without a source or a context.
     */
    engine.readHistogram = function () {
      var hist = { l: new Uint32Array(64), r: new Uint32Array(64), g: new Uint32Array(64), b: new Uint32Array(64) };
      if (!source || isLost()) return hist;
      var long = Math.max(source.width, source.height);
      var w = Math.max(1, Math.round(HISTOGRAM_EDGE * source.width / long));
      var h = Math.max(1, Math.round(HISTOGRAM_EDGE * source.height / long));
      var job = { look: look, p: params, uv: [1 / w, 1 / h, 0, 0], pxPerWidth: 0, dither: false, original: originalShare(false) };
      var px = readBack(w, h, job);
      finish(job);
      if (gl.isContextLost()) return hist;       // lost on the way: nothing was read
      for (var i = 0; i < px.length; i += 4) {
        hist.r[px[i] >> 2]++;
        hist.g[px[i + 1] >> 2]++;
        hist.b[px[i + 2] >> 2]++;
        hist.l[Math.min(255, Math.round(0.2126 * px[i] + 0.7152 * px[i + 1] + 0.0722 * px[i + 2])) >> 2]++;
      }
      return hist;
    };

    /** True while the WebGL context is lost (rendering resumes by itself when it returns). */
    engine.isLost = function () { return isLost(); };

    /**
     * Set this to a function (kind) to hear about the WebGL context:
     *   'lost'        the context is gone (a phone does that to a tab in the background, or
     *                 when memory runs short). Nothing can be drawn; setters still work.
     *   'restored'    the context is back and everything is rebuilt, the picture included.
     *                 A frame has been requested; thumbnails and the histogram can be
     *                 made again.
     *   'sourcelost'  the context is back, but the picture could not be uploaded again from
     *                 the object given to setSource (it was closed or emptied meanwhile).
     *                 The engine draws the background, hasSource() is false: call
     *                 setSource() again. This comes in place of 'restored', not after it.
     * Should the rebuild itself fail, neither of the two comes: the error goes to the
     * console and isLost() stays true.
     * Kinds may be added later: ignore what you do not know.
     */
    engine.onChange = null;

    /** Rises when the same settings give another picture: part of the key of whatever is stored from a rendering. */
    engine.rev = REV;

    /**
     * What the engine runs on, for diagnostics. tables: null until a film from a measured profile was drawn in this
     * context, then { kept, used, textures, filter }: tables in memory, those that open table sets hold, textures made of
     * them (the noise is one more), and what measureFilter() found.
     */
    engine.info = function () {
      var lost = isLost(), renderer = null, buf = bufferSize(), parts = lost ? null : res.parts, used = 0;
      tables.forEach(function (kept) { if (kept.users) used++; });
      if (!lost) {
        // browsers hide the GPU's name behind a generic one unless asked through this extension
        var names = gl.getExtension('WEBGL_debug_renderer_info');
        renderer = gl.getParameter(names ? names.UNMASKED_RENDERER_WEBGL : gl.RENDERER);
      }
      return {
        glowTargets: lost ? null : (res.rgba8 ? 'rgba8' : 'rgba16f'),
        glowSize: lost || !res.pyramid ? null : [res.pyramid.down[0].w, res.pyramid.down[0].h],
        mipmaps: lost ? null : (res.renderMips ? 'rendered' : 'generateMipmap'),
        maxTextureSize: lost ? null : res.maxTexture,
        renderer: renderer,
        backingStore: [buf.w, buf.h],          // the buffer WebGL draws into
        pixelRatio: pixelRatio(),              // device pixels per CSS px in use
        pixelRatioCap: pixelRatioCap,          // as set by options.maxPixelRatio or setPixelRatio
        tables: parts ? { kept: tables.size, used: used, textures: parts.textures.size, filter: parts.filter } : null
      };
    };

    /** Frees every GL object and detaches from the canvas. The engine is unusable afterwards. */
    engine.dispose = function () {
      if (disposed) return;
      disposed = true;
      if (rafId) cancelAnimationFrame(rafId);
      rafId = 0;
      canvas.removeEventListener('webglcontextlost', onContextLost, false);
      canvas.removeEventListener('webglcontextrestored', onContextRestored, false);
      if (res && !gl.isContextLost()) {
        var r = res;
        freePyramid(r.pyramid);
        freePyramid(r.thumbPyramid);
        freeTarget(r.scratch);
        freeTarget(r.sheet);
        [r.texBase, r.texEmis, r.texBlack].forEach(function (t) { gl.deleteTexture(t); });
        [r.pSource, r.pDown, r.pUp, r.pDevelop, r.pMip].concat(r.parts ? [r.parts.pSource, r.parts.pDevelop] : []).forEach(function (p) { if (p) gl.deleteProgram(p.id); });
        if (r.parts) r.parts.textures.forEach(function (tex) { gl.deleteTexture(tex); });
        gl.deleteBuffer(r.vbo);
        gl.deleteVertexArray(r.vao);
      }
      res = null;
      source = null;
      shown = noise = null;
      tables.clear();
      looks.clear();
    };

    // --- context loss --------------------------------------------------------
    // Phones drop the context when the tab goes to the background or memory runs short.
    // All GL objects die with it; the source object and the tables are kept and uploaded again.

    function onContextLost(event) {
      event.preventDefault();          // without this the context is never restored
      res = null;
      contextSerial++;
      if (rafId) cancelAnimationFrame(rafId);
      rafId = 0;
      notify('lost');
    }

    function onContextRestored() {
      if (disposed) return;
      var complete;
      try {
        complete = build();
      } catch (err) {
        res = null;
        if (typeof console !== 'undefined') console.error(err);
        return;
      }
      // The zoom limit depends on the size the picture is held at, which is only known with
      // a context: a view set while it was away may lie beyond the limit.
      view = clampView(view);
      engine.requestRender();
      notify(complete ? 'restored' : 'sourcelost');
    }

    canvas.addEventListener('webglcontextlost', onContextLost, false);
    canvas.addEventListener('webglcontextrestored', onContextRestored, false);

    build();
    fitBackingStore();
    return engine;
  }

  FilmLab.createEngine = createEngine;

  // For Node: require('./engine.js') returns the same object as the global.
  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
