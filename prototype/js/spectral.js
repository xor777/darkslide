/*
 * «Проявка» — js/spectral.js: film and paper from measured profiles.
 *
 * What a pixel goes through: scene light, exposure of the three layers, density of the film's dyes, exposure of the
 * paper, density of the paper's dyes, light that reaches the eye, sRGB. The model is spektrafilm's (Andrea Volpato,
 * https://github.com/andreavolpato/spektrafilm, GPL-3.0); its data arrive in the pack js/spectral-data.js, an adaptation
 * of his profiles under CC BY-SA 4.0 written by android/tools/gen-spectral.mjs. The app reads the same bytes
 * (android/film/src/main/assets/film/spectral.bin).
 *
 * Two chains lead from light to colour, and both live here:
 *   exact    sums over wavelengths in double precision. With { reference: true } it is spektrafilm as published, without
 *            the lightness knee, and is compared with a separate port of it.
 *   tables   what the shader does: half-float tables read with bilinear and trilinear filters of 8-bit fractions; only
 *            the exposure of the film is mixed from its four texels in full, because the shader does that itself.
 * They differ in the tables only; the wanted departures from spektrafilm (white and black of the medium, neutral grey,
 * the pivot of the grade) are in both and go away with { reference: true }.
 *
 *   FilmLab.spectral
 *     pack()                       the pack, read once; read(bytes) reads one given as Uint8Array
 *     look(options) -> look        { film, paper, filter, black, cast, reference, expose, printNodes, fractions, keep }, see look()
 *       look.exact(params) -> chain     look.tables(params) -> chain
 *       chain(E) -> [r, g, b]      linear sRGB of a colour E of linear sRGB (0.18 is mid grey), not clipped
 *       chain.trace(x) -> stages   the same from the layers' log exposure x, with what lies between
 *       look.see(density)          linear sRGB of the medium at a dye density, before white and black are set
 *       chain.uniforms             the numbers a shader needs beside the tables; chain.tables: the tables themselves
 *     controls(film, params)       what push, saturation, grade and print density mean for a film
 *     halation(cls, h, own)        light scattered back per layer for the control's value h and the film's own value
 *     filmStrip, printCube, paperStrip, viewCube, chromaTable    the builders of the tables
 *     exposureTexture, chromaTexture    the two tables of the pack, as a texture takes them
 *     EXPO, STRIP, STRIP_LO, ... CAM    sizes, axes and the knee's viewing conditions: js/engine.js hands them to its shader
 *     centred                      moves the nodes of a table so that what is read between them errs less
 *     exposure, solve, knee, encode, decode, toHalf, fromHalf    the pieces, for tests and for the generator
 *
 * Conventions: log is base 10. Triples are R, G, B, which for dyes means cyan, magenta, yellow: index c is the same layer
 * everywhere. A table lies in memory as a texture is uploaded: x first, then y, then z, and x is the red one.
 * Every parameter goes through Math.fround, because the app holds them as Float: both sides then compute from one number.
 *
 * Classic script, needs no DOM; in Node it is loaded with require().
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};

  var BANDS = 81;                                  // 380..780 nm by 5
  var NODES = 256, FIRST = -3, STEP = 7 / 255;     // log exposure of the profiles' curves
  // The film's strip has four texels to a step of the curves, so that every node of theirs is a texel: -3.501..3.520
  var STRIP = 1024, STRIP_AT = 73, STRIP_LO = FIRST - STRIP_AT * STEP / 4, STRIP_HI = FIRST + (STRIP - 1 - STRIP_AT) * STEP / 4;
  var PAPER_LO = -2.5, PAPER_HI = 1.5;
  var EXPO = 48;                                   // the exposure table is EXPO x EXPO
  var HUES = 720, LIGHTS = 64, J_LO = 1, J_HI = 110;
  var PRINT_NODES = 25, PRINT_LO = -0.1, PRINT_OVER = 1.05;
  var GREY = 0.18, STOP = 0.30103, TINY = 1e-10;
  var CLEAR = 0.4;                                 // from this mean density on a slide takes the whole spread of saturation
  var LUMA = [0.2126, 0.7152, 0.0722];
  var WHITE_CODE = 250;                            // clear paper on the screen, of 255

  // ===========================================================================
  // 1. Numbers
  // ===========================================================================

  function clamp(v, lo, hi) { return v < lo ? lo : v > hi ? hi : v; }
  function log10(v) { return Math.log10(v); }
  function pow10(v) { return Math.pow(10, v); }
  function sum3(v) { return v[0] + v[1] + v[2]; }
  function mul(m, v) {
    return [m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
            m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
            m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]];
  }
  function matMul(a, b) {
    return a.map(function (r) { return [0, 1, 2].map(function (j) { return r[0] * b[0][j] + r[1] * b[1][j] + r[2] * b[2][j]; }); });
  }
  function inverse(m) {
    var a = m[0][0], b = m[0][1], c = m[0][2], d = m[1][0], e = m[1][1], f = m[1][2], g = m[2][0], h = m[2][1], i = m[2][2];
    var A = e * i - f * h, B = f * g - d * i, C = d * h - e * g, det = a * A + b * B + c * C;
    return [[A / det, (c * h - b * i) / det, (b * f - c * e) / det],
            [B / det, (a * i - c * g) / det, (c * d - a * f) / det],
            [C / det, (b * g - a * h) / det, (a * e - b * d) / det]];
  }

  /** The error function: a series of positive terms, and a continued fraction for the tail. */
  function erf(x) {
    var a = Math.abs(x), v, n, k;
    if (a < 2.5) {
      var term = a, total = a;
      for (n = 1; n < 200 && term > total * 1e-18; n++) { term *= 2 * a * a / (2 * n + 1); total += term; }
      v = 2 / Math.sqrt(Math.PI) * Math.exp(-a * a) * total;
    } else {
      var f = a;
      for (k = 60; k >= 1; k--) f = a + k / 2 / f;
      v = 1 - Math.exp(-a * a) / (Math.sqrt(Math.PI) * f);
    }
    return x < 0 ? -v : v;
  }
  function normal(z) { return 0.5 + 0.5 * erf(z / Math.SQRT2); }

  var asDouble = new Float64Array(1), asWords = new Uint32Array(asDouble.buffer);
  var HIGH = new Uint32Array(new Float64Array([1]).buffer)[1] ? 1 : 0;       // the word that holds a double's exponent
  var SCALE = [];                                                            // 2^(10 - e) for the exponents of half floats
  for (var power = -14; power <= 16; power++) SCALE.push(Math.pow(2, 10 - power));

  /** The nearest half float, as its 16 bits; a value half way goes up. NaN and what does not fit are errors. */
  function toHalf(v) {
    var s = v < 0 ? 0x8000 : 0, a = Math.abs(v);
    if (!(a < 65520)) throw new Error('spectral: ' + v + ' does not fit a half float');
    asDouble[0] = a;
    var e = Math.max((asWords[HIGH] >>> 20) - 1023, -14), m = Math.floor(a * SCALE[e + 14] + 0.5);
    if (m === 2048) { m = 1024; e++; }
    return m < 1024 ? s | m : s | (e + 15) << 10 | m - 1024;
  }
  function fromHalf(h) {
    var s = h & 0x8000 ? -1 : 1, e = h >> 10 & 31, m = h & 1023;
    return s * (e ? (1 + m / 1024) * Math.pow(2, e - 15) : m * Math.pow(2, -24));
  }

  // sRGB, with the published rounded matrices: spektrafilm uses the pair as it is, and it is not quite each other's inverse
  var TO_XYZ = [[0.4124, 0.3576, 0.1805], [0.2126, 0.7152, 0.0722], [0.0193, 0.1192, 0.9505]];
  var FROM_XYZ = [[3.2406, -1.5372, -0.4986], [-0.9689, 1.8758, 0.0415], [0.0557, -0.204, 1.057]];
  var D65 = [0.3127 / 0.329, 1, 0.3583 / 0.329];
  function encode(v) { return v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055; }
  function decode(v) { return v <= 0.0031308 * 12.92 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }

  // ===========================================================================
  // 2. The pack
  // ===========================================================================

  /*
   * "DSSP", the length of the header (uint32, little endian), the header (JSON, ASCII), zeros up to a multiple of 4, data.
   * header.arrays names every array: { type, shape, at }, 'at' counted from the start of the data.
   *   float   float32, little endian, with the first bytes of all values first, then the second bytes, and so on
   *   half    half floats [height, width, channels], a channel after the other. The bits of a value are guessed from the two
   *           before it in the row, 2 a - b; the miss m (16 bits, signed) is stored as 2 m or, below 0, as -2 m - 1. The low
   *           bytes of all values come first, then the high bytes. Deflate takes the tables to a sixth of their size then.
   */
  function read(bytes) {
    var i, text = '', view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    for (i = 0; i < 4; i++) text += String.fromCharCode(bytes[i]);
    if (text !== 'DSSP') throw new Error('spectral: not a pack');
    var length = view.getUint32(4, true), start = Math.ceil((8 + length) / 4) * 4;
    for (i = 0, text = ''; i < length; i++) text += String.fromCharCode(bytes[8 + i]);
    var header = JSON.parse(text);
    if (header.format !== 1) throw new Error('spectral: the pack has format ' + header.format);

    function array(name) {
      var a = header.arrays[name], n = a.shape.reduce(function (p, q) { return p * q; }, 1), at = start + a.at, j;
      if (a.type === 'half') {
        var bits = new Uint16Array(n), width = a.shape[1], channels = a.shape[2], o = 0;
        for (var c = 0; c < channels; c++) for (var y = 0; y < a.shape[0]; y++) for (var x = 0; x < width; x++, o++) {
          var code = bytes[at + o] | bytes[at + n + o] << 8, place = (y * width + x) * channels + c;
          var one = x ? bits[place - channels] : 0, two = x > 1 ? bits[place - 2 * channels] : one;
          bits[place] = 2 * one - two + (code & 1 ? -(code + 1) / 2 : code / 2);
        }
        return bits;
      }
      var four = new DataView(new ArrayBuffer(4)), out = new Float64Array(n);
      for (j = 0; j < n; j++) {
        for (var b = 0; b < 4; b++) four.setUint8(b, bytes[at + b * n + j]);
        out[j] = four.getFloat32(0, true);
      }
      return out;
    }
    // columns of a table whose rows are triples
    function columns(flat) {
      return [0, 1, 2].map(function (c) {
        var out = new Float64Array(flat.length / 3);
        for (var j = 0; j < out.length; j++) out[j] = flat[j * 3 + c];
        return out;
      });
    }
    function top(curve) { return curve.reduce(function (m, v) { return Math.max(m, v); }, 0); }

    var pack = { header: header, films: {}, papers: {}, views: {}, lamp: array('lamp'), dichroics: columns(array('dichroics')) };
    Object.keys(header.views).forEach(function (name) {
      pack.views[name] = { matrix: header.views[name].matrix, weights: columns(array('view ' + name)) };
    });
    Object.keys(header.films).forEach(function (name) {
      var h = header.films[name], sets = h.sets.map(function (s) { return columns(array(name + ' ' + s)); });
      pack.films[name] = {
        name: name, positive: h.type === 'positive', antihalation: h.antihalation, band: h.band, mid: h.mid, couplers: h.couplers,
        view: pack.views[h.view], dyes: columns(array(name + ' dyes')), base: array(name + ' base'),
        curves: sets[0], pushed: sets.slice(1),    // pushed: curves measured at push +1, +2, when there are any
        dmax: sets[0].map(top),
        // the densest each layer gets in any of the sets: the print cube must hold them all
        reach: [0, 1, 2].map(function (c) { return Math.max.apply(null, sets.map(function (s) { return top(s[c]); })); }),
        exposure: array(name + ' exposure')
      };
    });
    Object.keys(header.papers).forEach(function (name) {
      var h = header.papers[name];
      pack.papers[name] = {
        name: name, band: h.band, model: h.model, filters: h.filters, view: pack.views[h.view], viewNodes: h.viewNodes,
        dyes: columns(array(name + ' dyes')), base: array(name + ' base'), sensitivity: columns(array(name + ' sensitivity')),
        dmax: h.model.amplitudes.map(sum3)         // all its dye: where the curves end
      };
    });
    pack.chroma = array('chroma');
    return pack;
  }

  var own = null;
  function pack() {
    if (!own) {
      if (!FilmLab.spectralData) throw new Error('spectral: js/spectral-data.js is not loaded');
      var text = root.atob(FilmLab.spectralData), bytes = new Uint8Array(text.length);
      for (var i = 0; i < bytes.length; i++) bytes[i] = text.charCodeAt(i);
      own = read(bytes);
    }
    return own;
  }

  // ===========================================================================
  // 3. The stages, exact
  // ===========================================================================

  /** Linear between the nodes of a profile's curve; p is a place counted in nodes, the ends are held. */
  function at(curve, p) {
    if (!(p > 0)) return curve[0];
    if (p >= curve.length - 1) return curve[curve.length - 1];
    var i = Math.floor(p);
    return curve[i] + (p - i) * (curve[i + 1] - curve[i]);
  }

  /**
   * The film's curves at a push, on the axis of the profile. Development by p stops makes them steeper around log
   * exposure 0, curve((1 + 0.2 p) x). A film with curves measured at +1 and +2 uses those above 0, blended in between.
   */
  function developed(film, push) {
    if (push === 0) return film.curves;
    if (push > 0 && film.pushed.length) {
      var sets = [film.curves].concat(film.pushed), k = Math.min(Math.floor(push), sets.length - 2), f = Math.min(push - k, 1);
      return [0, 1, 2].map(function (c) { return sets[k][c].map(function (v, i) { return v + f * (sets[k + 1][c][i] - v); }); });
    }
    return film.curves.map(function (curve) {
      return curve.map(function (v, i) { return at(curve, ((1 + 0.2 * push) * (FIRST + i * STEP) - FIRST) / STEP); });
    });
  }

  function tops(curves) {
    return curves.map(function (c) { return c.reduce(function (m, v) { return Math.max(m, v); }, 0); });
  }

  /**
   * How much stronger the couplers could get before the curve without them turns back on itself: at that amount one step
   * of log exposure is taken back whole by what the step develops.
   */
  function foldOf(film, C) {
    var steepest = 0, sign = film.positive ? -1 : 1, M = film.couplers;
    for (var m = 0; m < 3; m++) for (var i = 1; i < NODES; i++) {
      var held = 0;
      for (var k = 0; k < 3; k++) held += sign * (C[k][i] - C[k][i - 1]) * M[k][m];
      steepest = Math.max(steepest, held);
    }
    return STEP / steepest;
  }

  /** What holds a layer back: developed silver, which on slide film is what the positive lacks. */
  function silverOf(film, dmax, density, c) { return film.positive ? dmax[c] - density : density; }

  /**
   * The curves the film would have without couplers: they answer the measured density at the exposure that is left when
   * the couplers have taken their part, so that a grey comes back to the measured curves. Computed at the nodes of the
   * profile, like spektrafilm; close to the fold these curves are steep, and other nodes would give another film.
   * rises is the smallest step of the inner axis, as a share of a step of the outer one: it must stay above 0.
   */
  function innerCurves(film, C, amount) {
    var M = film.couplers, dmax = tops(C), axis = new Float64Array(NODES), rises = Infinity;
    var curves = [0, 1, 2].map(function (m) {
      var out = new Float64Array(NODES), i, j = 0, k;
      for (i = 0; i < NODES; i++) {
        axis[i] = FIRST + i * STEP;
        for (k = 0; k < 3; k++) axis[i] -= silverOf(film, dmax, C[k][i], k) * M[k][m] * amount;
        if (i) rises = Math.min(rises, (axis[i] - axis[i - 1]) / STEP);
      }
      for (i = 0; i < NODES; i++) {
        var x = FIRST + i * STEP;
        if (x <= axis[0]) { out[i] = C[m][0]; continue; }
        if (x >= axis[NODES - 1]) { out[i] = C[m][NODES - 1]; continue; }
        while (j < NODES - 2 && axis[j + 1] <= x) j++;
        out[i] = C[m][j] + (C[m][j + 1] - C[m][j]) * (x - axis[j]) / (axis[j + 1] - axis[j]);
      }
      return out;
    });
    return { curves: curves, rises: rises };
  }

  /** Exact development: log exposure to dye density, with couplers. A function of a triple. */
  function developer(film, C, amount) {
    var M = film.couplers, dmax = tops(C), inner = innerCurves(film, C, amount).curves;
    function place(x) { return (x - FIRST) / STEP; }
    return function (x) {
      var s = [0, 1, 2].map(function (c) { return silverOf(film, dmax, at(C[c], place(x[c])), c) * amount; });
      return [0, 1, 2].map(function (c) { return at(inner[c], place(x[c] - s[0] * M[0][c] - s[1] * M[1][c] - s[2] * M[2][c])); });
    };
  }

  /** Light behind a dyed layer against three receivers: weights[c][k] is light x base x receiver. Sums over the band. */
  function through(dyes, band, weights) {
    var y = dyes[2], m = dyes[1], c = dyes[0], A = weights[0], B = weights[1], C = weights[2];
    return function (d) {
      var a = 0, b = 0, e = 0;
      for (var k = band[0]; k <= band[1]; k++) {
        var t = pow10(-(d[0] * c[k] + d[1] * m[k] + d[2] * y[k]));
        a += A[k] * t; b += B[k] * t; e += C[k] * t;
      }
      return [a, b, e];
    };
  }

  /**
   * The enlarger for a film on a paper: weights of the sum over wavelengths. filter: wanted [magenta, yellow] in CC on top
   * of the neutral filters. The light is set so that the paper's three exposures behind mid grey have the mean 1.
   */
  function enlarger(P, film, paper, filter) {
    var cc = paper.filters[film.name], shift = [0, filter[0], filter[1]], weights = [], c, k;
    var pass = cc.map(function (v, i) { return pow10(-(v + shift[i]) / 100); });
    for (c = 0; c < 3; c++) weights.push(new Float64Array(BANDS));
    for (k = film.band[0]; k <= film.band[1]; k++) {
      var light = P.lamp[k] * pow10(-film.base[k]);
      for (c = 0; c < 3; c++) light *= 1 - (1 - P.dichroics[c][k]) * (1 - pass[c]);
      for (c = 0; c < 3; c++) weights[c][k] = light * paper.sensitivity[c][k];
    }
    var g = through(film.dyes, film.band, weights)(film.mid);
    var factor = Math.exp(-(Math.log(g[0]) + Math.log(g[1]) + Math.log(g[2])) / 3);
    weights.forEach(function (w) { for (k = 0; k < BANDS; k++) w[k] *= factor; });
    return weights;
  }

  /** The paper's density at a log exposure, one layer: three stages of development, each a normal distribution. */
  function paperDensity(paper, c, x) {
    var m = paper.model, d = 0;
    for (var n = 0; n < 3; n++) d += m.amplitudes[c][n] * normal((x - m.centers[c][n]) / m.sigmas[c][n]);
    return d;
  }

  /** The same as spektrafilm reads it: computed at the 256 nodes of its axis and linear in between. */
  function paperCurve(paper) {
    var curves = [0, 1, 2].map(function (c) {
      var out = new Float64Array(NODES);
      for (var i = 0; i < NODES; i++) out[i] = paperDensity(paper, c, FIRST + i * STEP);
      return out;
    });
    return function (y) { return [0, 1, 2].map(function (c) { return at(curves[c], (y[c] - FIRST) / STEP); }); };
  }

  /** Weights of the medium's view: viewing light x base x observer. */
  function viewWeights(medium) {
    return medium.view.weights.map(function (w) {
      var out = new Float64Array(BANDS);
      for (var k = medium.band[0]; k <= medium.band[1]; k++) out[k] = w[k] * pow10(-medium.base[k]);
      return out;
    });
  }

  // ===========================================================================
  // 4. The largest chroma sRGB holds, and the knee against it (CAM16-UCS)
  // ===========================================================================

  // Viewing conditions: adapting luminance 64, background 20, average surround. The names are those of the CAM16 papers.
  var CAM = (function () {
    var C16 = [[0.401288, 0.650173, -0.051461], [-0.250268, 1.204414, 0.045854], [-0.002079, 0.048952, 0.953127]];
    var k4 = Math.pow(1 / 321, 4), FL = 0.2 * k4 * 320 + 0.1 * Math.pow(1 - k4, 2) * Math.cbrt(320);
    var n = 0.2, z = 1.48 + Math.sqrt(n), Nbb = 0.725 * Math.pow(1 / n, 0.2), D = 1 - Math.exp(-106 / 92) / 3.6;
    var white = mul(C16, D65), gain = white.map(function (v) { return D / v + 1 - D; });
    var w = white.map(function (v, i) { var q = Math.pow(FL * v * gain[i], 0.42); return 400 * q / (q + 27.13); });
    var cone = C16.map(function (r, i) { return r.map(function (v) { return v * gain[i]; }); });      // XYZ to adapted cones
    var to = matMul(cone, TO_XYZ), back = matMul(FROM_XYZ, inverse(cone));
    return {
      FL: FL, Aw: 2 * w[0] + w[1] + w[2] / 20, K: Math.pow(1.64 - Math.pow(0.29, n), 0.73) * Math.pow(FL, 0.25),
      cz: 0.69 * z, P: 50000 / 13 * Nbb,
      to: to, from: inverse(to),
      back: back,                                  // spektrafilm's way back, and the same with its last, not quite idle matrix
      published: matMul(matMul(FROM_XYZ, TO_XYZ), back)
    };
  })();

  /** Cone responses of a lightness signal A and a hue direction (c, s) with strength t. */
  function cones(A, t, e, c, s, M) {
    var g = 23 * (A + 0.305) * t / (23 * e + t * (11 * c + 108 * s)), a = g * c, b = g * s;
    return mul(M, [460 * A + 451 * a + 288 * b, 460 * A - 891 * a - 261 * b, 460 * A - 220 * a - 6300 * b].map(function (v) {
      var r = v / 1403, m = Math.abs(r);
      return Math.sign(r) / CAM.FL * Math.pow(27.13 * m / (400 - m), 1 / 0.42);
    }));
  }
  function eccentricity(h) { return 0.25 * (Math.cos(h + 2) + 3.8) * CAM.P; }

  /** The largest chroma M' for a lightness J' and a hue h at which linear sRGB stays within 0..1: 18 halvings. */
  function largestChroma(Jp, h) {
    var J = Jp / (170 - 0.7 * Jp), A = CAM.Aw * Math.pow(J, 1 / CAM.cz), w = Math.sqrt(J) * CAM.K, e = eccentricity(h);
    var c = Math.cos(h), s = Math.sin(h), lo = 0, hi = 150;
    for (var i = 0; i < 18; i++) {
      var mid = (lo + hi) / 2, t = Math.pow(Math.expm1(0.0228 * mid) / (0.0228 * w), 1 / 0.9), rgb = cones(A, t, e, c, s, CAM.back);
      if (rgb.every(function (v) { return v >= -1e-6 && v <= 1 + 1e-6; })) lo = mid; else hi = mid;
    }
    return lo;
  }

  var exactChroma = null;
  /** The table of largestChroma, 720 hues from -pi by 64 lightnesses from 1 to 110, in double precision. Built once. */
  function chromaTable() {
    if (!exactChroma) {
      exactChroma = new Float64Array(HUES * LIGHTS);
      for (var j = 0; j < LIGHTS; j++) for (var i = 0; i < HUES; i++) {
        exactChroma[j * HUES + i] = largestChroma(J_LO + (J_HI - J_LO) * j / (LIGHTS - 1), -Math.PI + 2 * Math.PI * i / HUES);
      }
    }
    return exactChroma;
  }

  /** Reads the table: hue goes round, lightness is held at the ends. */
  function chromaAt(table, Jp, h, fraction) {
    var y = clamp((Jp - J_LO) / (J_HI - J_LO), 0, 1) * (LIGHTS - 1), j = Math.min(Math.floor(y), LIGHTS - 2), b = fraction(y - j);
    var x = (h + Math.PI) / (2 * Math.PI) * HUES, i = Math.floor(x), a = fraction(x - i);
    var i0 = (i % HUES + HUES) % HUES, i1 = (i0 + 1) % HUES, r = j * HUES;
    return (1 - b) * ((1 - a) * table[r + i0] + a * table[r + i1]) + b * ((1 - a) * table[r + HUES + i0] + a * table[r + HUES + i1]);
  }

  /**
   * The chroma knee: a colour keeps its hue and lightness, its chroma C becomes C / (1 + (C / Cmax)^6)^(1/6). from is the
   * matrix from adapted cones to linear sRGB.
   */
  function knee(rgb, table, fraction, from) {
    var r = mul(CAM.to, rgb).map(function (v) {
      var q = Math.pow(CAM.FL * Math.abs(v), 0.42);
      return Math.sign(v) * 400 * q / (q + 27.13);
    });
    var a = r[0] - r[1] * 12 / 11 + r[2] / 11, b = (r[0] + r[1] - 2 * r[2]) / 9;
    var rho = Math.sqrt(a * a + b * b), A = 2 * r[0] + r[1] + r[2] / 20;
    if (rho < 1e-4 || A <= 0) return rgb.map(function (v) { return Math.max(v, 0); });
    var h = Math.atan2(b, a), J = Math.pow(A / CAM.Aw, CAM.cz), e = eccentricity(h), w = Math.sqrt(J) * CAM.K;
    var t = Math.pow(e * rho / (r[0] + r[1] + 1.05 * r[2] + 0.305), 0.9), M = Math.log1p(0.0228 * t * w);
    var top = 0.0228 * Math.max(chromaAt(table, 170 * J / (1 + 0.7 * J), h, fraction), 1e-6);
    var x = Math.min(M / top, 1e3);                // above white nothing is left of the chroma, and x^6 leaves float32
    M *= Math.pow(1 + Math.pow(x, 6), -1 / 6);
    return cones(A, Math.pow(Math.expm1(M) / (0.0228 * w), 1 / 0.9), e, a / rho, b / rho, from);
  }

  // ===========================================================================
  // 5. The controls
  // ===========================================================================

  /**
   * What the controls mean for this film: { push, chroma, curves, fold, amount, spread, grade, print }. params: push in
   * stops, chroma (saturation) and grade from -1 to 1, print in stops (plus is lighter), each 0 when it is missing.
   *
   * Saturation is the amount of couplers. Above 0 it goes up to 1.45 or to 0.9 of where the inner curve folds; what the
   * couplers cannot give, the paper stage gives by spreading the layers around their mean.
   */
  function controls(film, params) {
    function read(k) { return Math.fround(params && params[k] || 0); }
    var c = read('chroma'), push = read('push'), curves = developed(film, push), fold = foldOf(film, curves);
    var room = clamp(0.9 * fold - 1, 0, 0.45);
    return {
      push: push, chroma: c, curves: curves, fold: fold, amount: c < 0 ? 1 + c : 1 + c * room,
      spread: film.positive ? Math.pow(2, 0.25 * c) : c > 0 ? Math.pow(2, 0.25 * c * (1 + 2 * (1 - room / 0.45))) : 1,
      grade: Math.pow(2, 0.5 * read('grade')), print: read('print')
    };
  }

  // Light that comes back through the film's base, per layer, by the film's antihalation; and without any
  var HALATION = { strong: [0.015, 0.005, 0], weak: [0.08, 0.02, 0], none: [0.3, 0.1, 0.015] };
  var HALATION_TOP = { strong: [0.3, 0.1, 0.015], weak: [0.3, 0.1, 0.015], none: [0.42, 0.14, 0.021] };

  /**
   * The control's value h (0..1) at a film whose own value is own: nothing at 0, the class's strength at own,
   * HALATION_TOP at 1. A film whose own value is 0 has no place for the class's strength: it goes from nothing to the top.
   */
  function halation(cls, h, own) {
    h = Math.fround(h); own = Math.fround(own);
    return HALATION[cls].map(function (a, c) {
      return own <= 0 ? HALATION_TOP[cls][c] * Math.pow(h, 1.5)
        : h <= own ? a * Math.pow(h / own, 1.5)
        : a + (HALATION_TOP[cls][c] - a) * Math.pow((h - own) / (1 - own), 1.5);
    });
  }

  // ===========================================================================
  // 6. The tables
  // ===========================================================================

  /** { width, height, depth, values (three to a texel, before rounding), half (four to a texel, the fourth is 1) }. */
  function table(width, height, depth, values) {
    var n = width * height * depth, half = new Uint16Array(n * 4);
    for (var i = 0; i < n; i++) {
      for (var c = 0; c < 3; c++) half[i * 4 + c] = toHalf(values[i * 3 + c]);
      half[i * 4 + 3] = 0x3C00;
    }
    return { width: width, height: height, depth: depth, values: values, half: half };
  }

  /**
   * Between its nodes a texture is read along straight lines, and on a hollow curve these all lie on one side of it: the
   * error has a mean. Here every node moves by a twelfth of the second difference along each axis, which for a parabola is
   * the best fit in least squares. A third of the mean error is left, at no cost to the shader. A node at the end of an
   * axis does not move along it, so the corners, clear paper among them, stay what they were. Three values to a texel.
   */
  function centred(values, width, height, depth) {
    var out = new Float64Array(values.length), row = width * 3, slice = row * height, i = 0;
    for (var z = 0; z < depth; z++) for (var y = 0; y < height; y++) for (var x = 0; x < width; x++) for (var c = 0; c < 3; c++, i++) {
      var v = values[i], bend = 0;
      if (x > 0 && x < width - 1) bend += values[i - 3] - 2 * v + values[i + 3];
      if (y > 0 && y < height - 1) bend += values[i - row] - 2 * v + values[i + row];
      if (z > 0 && z < depth - 1) bend += values[i - slice] - 2 * v + values[i + slice];
      out[i] = v - bend / 12;
    }
    return out;
  }

  /** Film: row 0 the measured curves, row 1 those without couplers, over log exposure STRIP_LO..STRIP_HI. */
  function filmStrip(film, curves, amount) {
    var inner = innerCurves(film, curves, amount), out = new Float64Array(STRIP * 2 * 3);
    for (var i = 0; i < STRIP; i++) {
      var p = (i - STRIP_AT) / 4;
      for (var c = 0; c < 3; c++) {
        out[i * 3 + c] = at(curves[c], p);
        out[(STRIP + i) * 3 + c] = at(inner.curves[c], p);
      }
    }
    var t = table(STRIP, 2, 1, out);
    if (!film.positive) steady(t, film, curves, inner.curves, amount);
    t.rises = inner.rises;
    return t;
  }

  /**
   * Makes a negative's strip right at mid grey. Rounding to half floats moves a density by up to 5e-4, and strong couplers
   * make that ten times as much in the inner curve. The print's offset is solved at grey: a miss there would go into every
   * tone. So the two texels around grey in each layer move by a step or two of half floats, row 0 first, then row 1 at the
   * place that row 0 leads to. On a slide the place of grey is known only after the solve, and the couplers are weak.
   */
  function steady(t, film, curves, inner, amount) {
    var M = film.couplers, x = exposure(film)([GREY, GREY, GREY]).map(function (v) { return log10(v + TINY); });
    function held(s) { return [0, 1, 2].map(function (c) { return x[c] - (s[0] * M[0][c] + s[1] * M[1][c] + s[2] * M[2][c]) * amount; }); }
    function wanted(set, y) { return y.map(function (v, c) { return at(set[c], (v - FIRST) / STEP); }); }
    /** Moves the texels of a row around the places y so that they read as v; answers what they then read. */
    function settle(row, y, v, reach) {
      return y.map(function (place, c) {
        var p = clamp((place - STRIP_LO) / (STRIP_HI - STRIP_LO), 0, 1) * (STRIP - 1), i = Math.min(Math.floor(p), STRIP - 2), f = stepped(p - i);
        var o = (row * STRIP + i) * 4 + c, one = t.half[o], two = t.half[o + 4], least = Infinity, found = 0;
        for (var a = -reach; a <= reach; a++) for (var b = -reach; b <= reach; b++) {
          var h = Math.max(one + a, 0), k = Math.max(two + b, 0), reads = fromHalf(h) * (1 - f) + fromHalf(k) * f, miss = Math.abs(reads - v[c]);
          if (miss < least) { least = miss; found = reads; t.half[o] = h; t.half[o + 4] = k; }
        }
        return found;
      });
    }
    var silver = wanted(curves, x);
    settle(1, held(settle(0, x, silver, 1)), wanted(inner, held(silver)), 2);
  }

  /** log10(light + 1e-10) of three receivers behind three dyes, on a cube of N nodes from lo to hi, centred. */
  function cube(N, lo, hi, dyes, band, weights) {
    var out = new Float64Array(N * N * N * 3), from = band[0], count = band[1] - from + 1, pass = [], c, i, k;
    for (c = 0; c < 3; c++) {
      pass.push(new Float64Array(N * count));
      for (i = 0; i < N; i++) for (k = 0; k < count; k++) {
        pass[c][i * count + k] = pow10(-(lo[c] + (hi[c] - lo[c]) * i / (N - 1)) * dyes[c][from + k]);
      }
    }
    var A = new Float64Array(count), B = new Float64Array(count), C = new Float64Array(count), o = 0;
    for (var z = 0; z < N; z++) for (var y = 0; y < N; y++) {
      for (k = 0; k < count; k++) {
        var t = pass[2][z * count + k] * pass[1][y * count + k];
        A[k] = t * weights[0][from + k]; B[k] = t * weights[1][from + k]; C[k] = t * weights[2][from + k];
      }
      for (var x = 0; x < N; x++) {
        var a = 0, b = 0, e = 0, p = pass[0], q = x * count;
        for (k = 0; k < count; k++) { a += A[k] * p[q + k]; b += B[k] * p[q + k]; e += C[k] * p[q + k]; }
        out[o++] = log10(a + TINY); out[o++] = log10(b + TINY); out[o++] = log10(e + TINY);
      }
    }
    var t3 = table(N, N, N, centred(out, N, N, N));
    t3.lo = lo; t3.hi = hi;
    return t3;
  }

  /** Film density to the paper's log exposure. */
  function printCube(P, film, paper, filter, nodes) {
    return cube(nodes || PRINT_NODES, [PRINT_LO, PRINT_LO, PRINT_LO], film.reach.map(function (v) { return v * PRINT_OVER; }),
      film.dyes, film.band, enlarger(P, film, paper, filter || [0, 0]));
  }

  /** The paper's curves over log exposure -2.5..1.5. */
  function paperStrip(paper) {
    var out = new Float64Array(STRIP * 3);
    for (var i = 0; i < STRIP; i++) for (var c = 0; c < 3; c++) {
      out[i * 3 + c] = paperDensity(paper, c, PAPER_LO + (PAPER_HI - PAPER_LO) * i / (STRIP - 1));
    }
    return table(STRIP, 1, 1, out);
  }

  /** Density of the medium, a paper or a slide, to log10 XYZ. */
  function viewCube(medium, nodes) {
    return cube(nodes || medium.viewNodes || 33, [0, 0, 0], medium.dmax, medium.dyes, medium.band, viewWeights(medium));
  }

  /** The film's exposure table out of the pack, in the shape of the other tables: square roots over (u, v), see exposure(). */
  function exposureTexture(film) {
    var from = film.exposure, half = new Uint16Array(EXPO * EXPO * 4);
    for (var i = 0; i < EXPO * EXPO; i++) {
      for (var c = 0; c < 3; c++) half[i * 4 + c] = from[i * 3 + c];
      half[i * 4 + 3] = 0x3C00;
    }
    return { width: EXPO, height: EXPO, depth: 1, half: half };
  }

  /** The largest chroma out of the pack: one value to a texel. Hue lies along x and goes round. */
  function chromaTexture(P) { return { width: HUES, height: LIGHTS, depth: 1, channels: 1, half: P.chroma }; }

  // ---- how a texture is read --------------------------------------------------------------------

  /** A texture's filter knows 256 steps between two texels. */
  function stepped(f) { return Math.round(f * 256) / 256; }

  /** What a half-float table gives back, as numbers: colours only. */
  function texels(t) {
    if (!t.texels) {
      t.texels = new Float64Array(t.half.length / 4 * 3);
      for (var i = 0, o = 0; i < t.half.length; i++) if (i % 4 < 3) t.texels[o++] = fromHalf(t.half[i]);
    }
    return t.texels;
  }

  function stripReader(t, row, lo, hi, fraction) {
    var v = texels(t), last = t.width - 1, from = row * t.width;
    return function (x) {
      return [0, 1, 2].map(function (c) {
        var p = clamp((x[c] - lo) / (hi - lo), 0, 1) * last, i = Math.min(Math.floor(p), last - 1), f = fraction(p - i);
        return v[(from + i) * 3 + c] * (1 - f) + v[(from + i + 1) * 3 + c] * f;
      });
    };
  }

  function cubeReader(t, fraction) {
    var v = texels(t), N = t.width, lo = t.lo, hi = t.hi;
    return function (d) {
      var i = [0, 0, 0], f = [0, 0, 0], out = [0, 0, 0], c;
      for (c = 0; c < 3; c++) {
        var p = clamp((d[c] - lo[c]) / (hi[c] - lo[c]), 0, 1) * (N - 1);
        i[c] = Math.min(Math.floor(p), N - 2); f[c] = fraction(p - i[c]);
      }
      for (var n = 0; n < 8; n++) {
        var x = n & 1, y = n >> 1 & 1, z = n >> 2;
        var w = (x ? f[0] : 1 - f[0]) * (y ? f[1] : 1 - f[1]) * (z ? f[2] : 1 - f[2]);
        var o = (((i[2] + z) * N + i[1] + y) * N + i[0] + x) * 3;
        for (c = 0; c < 3; c++) out[c] += w * v[o + c];
      }
      return out;
    };
  }

  /**
   * Exposure of the layers from the film's table. Its node (u, v) is the colour (u, v (1 - u), (1 - u)(1 - v)); it holds
   * square roots, and the light's amount is a factor. The four texels around a place are mixed in full: the shader reads
   * them one by one and mixes them itself, so the steps of a texture's filter do not come in here.
   */
  function exposure(film) {
    var v = film.roots, last = EXPO - 1;
    if (!v) { v = film.roots = new Float64Array(film.exposure.length); for (var i = 0; i < v.length; i++) v[i] = fromHalf(film.exposure[i]); }
    return function (E) {
      var s = E[0] + E[1] + E[2] + 1e-9, x = clamp(E[0] / s, 0, 1) * last, y = clamp(E[1] / Math.max(E[1] + E[2], 1e-9), 0, 1) * last;
      var i = Math.min(Math.floor(x), last - 1), j = Math.min(Math.floor(y), last - 1), a = x - i, b = y - j;
      return [0, 1, 2].map(function (c) {
        var o = (j * EXPO + i) * 3 + c, n = o + EXPO * 3;
        var t = (v[o] * (1 - a) + v[o + 3] * a) * (1 - b) + (v[n] * (1 - a) + v[n + 3] * a) * b;
        return t * t * s;
      });
    };
  }

  // ===========================================================================
  // 7. White, black and grey
  // ===========================================================================

  // The paper's darkest on the screen, of 255
  var BLACK_CODE = {
    kodak_portra_endura: 7.9, kodak_ektacolor_edge: 13, fujifilm_crystal_archive_typeii: 5.2,
    kodak_endura_premier: 3.7, kodak_2383: 0.8, kodak_2393: 0.16
  };

  function luminance(rgb) { return LUMA[0] * rgb[0] + LUMA[1] * rgb[1] + LUMA[2] * rgb[2]; }

  /**
   * The line Y' = m Y + q that puts the medium's white and black at their codes: [m, q]. see(density) is linear sRGB, dark
   * the density that counts as black. A slide keeps its own black and only its clear film is moved to white.
   */
  function finishOf(medium, see, dark) {
    var white = luminance(see([0, 0, 0])), black = luminance(see(dark)), wanted = decode(WHITE_CODE / 255);
    var code = BLACK_CODE[medium.name];
    if (code === undefined) return [wanted / white, 0];
    var m = (wanted - decode(code / 255)) / (white - black);
    return [m, wanted - m * white];
  }

  /** Newton's steps for three unknowns: x with fn(x) = wanted. */
  function solve(fn, x, wanted) {
    for (var n = 0; n < 8; n++) {
      var miss = fn(x).map(function (v, i) { return v - wanted[i]; });
      if (Math.max(Math.abs(miss[0]), Math.abs(miss[1]), Math.abs(miss[2])) < 1e-7) break;
      var slope = [0, 1, 2].map(function () { return [0, 0, 0]; });
      for (var j = 0; j < 3; j++) {
        var y = x.slice(); y[j] += 0.01;
        var moved = fn(y);
        for (var i = 0; i < 3; i++) slope[i][j] = (moved[i] - wanted[i] - miss[i]) / 0.01;
      }
      var step = mul(inverse(slope), miss);
      x = x.map(function (v, k) { return v - clamp(step[k], -0.3, 0.3); });
    }
    return x;
  }

  // ===========================================================================
  // 8. A film on a medium
  // ===========================================================================

  /**
   * options:
   *   film, paper    names of profiles; paper null: a slide, seen directly
   *   filter         [magenta, yellow] in CC on top of the neutral filters, default none
   *   black          'paper' (default): the paper's full dye density prints at its black; 'frame': an unexposed frame does
   *   cast           true: a slide keeps its own tint in grey, and only the lightness of grey is set
   *   reference      true: no finish, no grey solve, the grade turns around log exposure 0
   *   expose         exposure of the layers for the exact chain, E -> triple. Default: the pack's table, the one part of
   *                  the exact chain that is not a sum over wavelengths
   *   printNodes, viewNodes, fractions    sizes of the cubes; steps of a texture's filter, default 256, 0 for none
   *   pack           a pack to use in place of the page's own
   *   keep           (name, make) -> table: where the tables are kept. name says what a table is made from: the same name,
   *                  the same table. Default: every look makes its own
   */
  function look(options) {
    var P = options.pack || pack(), film = P.films[options.film], paper = options.paper ? P.papers[options.paper] : null;
    if (!film) throw new Error('spectral: no film ' + options.film);
    if (options.paper && !paper) throw new Error('spectral: no paper ' + options.paper);
    if (!paper !== film.positive) throw new Error('spectral: a slide is seen directly, a negative needs a paper');
    var medium = paper || film, filter = (options.filter || [0, 0]).map(Math.fround), reference = !!options.reference;
    var steps = options.fractions === undefined ? 256 : options.fractions;
    var keep = options.keep || function (name, make) { return make(); };
    function exactly(f) { return f; }
    function filtered(f) { return steps ? Math.round(f * steps) / steps : f; }

    var toXYZ = through(medium.dyes, medium.band, viewWeights(medium)), matrix = medium.view.matrix;
    function see(d) { return mul(matrix, toXYZ(d).map(function (v) { return v + TINY; })); }
    function printer(cc) {
      var toPaper = through(film.dyes, film.band, enlarger(P, film, paper, cc));
      return function (D) { return toPaper(D).map(function (v) { return log10(v + TINY); }); };
    }
    var print = paper && printer(filter), curve = paper && paperCurve(paper);
    var neutral = paper && (filter[0] || filter[1] ? printer([0, 0]) : print);
    var fin = reference ? [1, 0] : finishOf(medium, see, paper && options.black === 'frame' ? curve(neutral([0, 0, 0])) : medium.dmax);

    /** One chain. s: its stages { expose, develop, print, paper, see, chroma }; k: the controls. */
    function chain(s, k) {
      function finish(rgb) {
        var Y = luminance(rgb), f = reference ? 1 : Math.max(fin[0] * Y + fin[1], 0) / Math.max(Y, 1e-6);
        return [rgb[0] * f, rgb[1] * f, rgb[2] * f];
      }
      function shown(d) { return finish(s.see(d)).map(function (v) { return log10(Math.max(v, 1e-6)); }); }
      /** One shift for all layers at which grey has its lightness and keeps the film's own tint. */
      function common(fn) {
        var lo = -1, hi = 1;                       // more light makes a slide lighter
        for (var n = 0; n < 40; n++) {
          var mid = (lo + hi) / 2;
          if (luminance(finish(fn(mid))) < GREY) lo = mid; else hi = mid;
        }
        return (lo + hi) / 2;
      }
      function logs(E) { return s.expose(E).map(function (v) { return log10(Math.max(v, 0) + TINY); }); }
      var wanted = [log10(GREY), log10(GREY), log10(GREY)], none = [0, 0, 0];
      var yg = none, off = none, filmOff = none;
      if (!reference) {
        // the medium's grey is one for all films: solved with the medium, not with the chain
        yg = s.grey = s.grey || solve(paper ? function (y) { return shown(s.paper(y)); } : shown, paper ? none : [0.6, 0.6, 0.6], wanted);
        var x18 = logs([GREY, GREY, GREY]);
        if (paper) {
          var D18 = k.develop(x18), wish = print(D18), without = neutral(D18);         // a wanted filter shows in the grey
          off = s.print(D18).map(function (v, c) { return yg[c] - v + wish[c] - without[c]; });
        } else if (options.cast) {
          var o = common(function (v) { return s.see(k.develop([x18[0] + v, x18[1] + v, x18[2] + v])); });
          filmOff = [o, o, o];
        } else filmOff = solve(function (v) { return k.develop([x18[0] + v[0], x18[1] + v[1], x18[2] + v[2]]); }, none, yg);
      }
      var lamp = paper ? 1 : Math.pow(2, k.print);

      function trace(x) {
        var D = k.develop([x[0] + filmOff[0], x[1] + filmOff[1], x[2] + filmOff[2]]), y = null, d, u, m;
        if (paper) {
          y = s.print(D);
          u = [y[0] + off[0] - yg[0], y[1] + off[1] - yg[1], y[2] + off[2] - yg[2]]; m = sum3(u) / 3;
          d = s.paper(u.map(function (v, c) { return yg[c] + k.grade * (m + k.spread * (v - m) - STOP * k.print); }));
        } else {
          // the spread fades out towards clear film: the highlights would take a tint
          var t = clamp(sum3(D) / 3 / CLEAR, 0, 1), w = 1 + (k.spread - 1) * t * t * (3 - 2 * t);
          u = [D[0] - yg[0], D[1] - yg[1], D[2] - yg[2]]; m = sum3(u) / 3;
          d = u.map(function (v, c) { return clamp(yg[c] + m + w * (v - m), 0, film.dmax[c]); });
        }
        var linear = finish(s.see(d).map(function (v) { return v * lamp; }));
        return { film: D, paperExposure: y, medium: d, linear: linear, out: knee(linear, s.chroma, s.fraction, s.from) };
      }
      function run(E) { return trace(logs(E)).out; }
      run.trace = trace;
      run.logs = logs;
      run.controls = k;
      run.tables = k.tables || null;
      run.uniforms = {
        slide: !paper, filmOff: filmOff, silver: tops(k.curves), dmax: medium.dmax, couplers: film.couplers.map(function (r) { return r.map(function (v) { return v * k.amount; }); }),
        off: off, grey: yg, grade: k.grade, spread: k.spread, print: k.print, lamp: lamp, view: matrix, finish: fin
      };
      return run;
    }

    var exactStages = null, tableStages = null;
    return {
      film: film, medium: medium, finish: fin, see: see,

      exact: function (params) {
        exactStages = exactStages || {
          expose: options.expose || exposure(film), print: print, paper: curve, see: see,
          chroma: chromaTable(), fraction: exactly, from: CAM.published
        };
        var k = controls(film, params);
        k.develop = developer(film, k.curves, k.amount);
        return chain(exactStages, k);
      },

      tables: function (params) {
        // a store is asked anew for every chain: it may have let go of a table since
        var kept = tableStages && !options.keep ? tableStages.tables : {
          view: keep(['view', medium.name, options.viewNodes].join(' '), function () { return viewCube(medium, options.viewNodes); }),
          print: paper && keep(['print', film.name, paper.name, filter, options.printNodes].join(' '), function () {
            return printCube(P, film, paper, filter, options.printNodes);
          }),
          paper: paper && keep('paper ' + paper.name, function () { return paperStrip(paper); })
        };
        if (!tableStages || tableStages.tables.view !== kept.view || tableStages.tables.print !== kept.print || tableStages.tables.paper !== kept.paper) {
          var light = cubeReader(kept.view, filtered);
          P.largest = P.largest || Float64Array.from(P.chroma, fromHalf);
          tableStages = {
            tables: kept,
            expose: exposure(film), print: paper && cubeReader(kept.print, filtered),
            paper: paper && stripReader(kept.paper, 0, PAPER_LO, PAPER_HI, filtered),
            see: function (d) { return mul(matrix, light(d).map(pow10)); },
            chroma: P.largest, fraction: filtered, from: CAM.from
          };
        }
        var k = controls(film, params), M = film.couplers;
        var tS = keep(['film', film.name, k.push, k.chroma].join(' '), function () { return filmStrip(film, k.curves, k.amount); });
        var outer = stripReader(tS, 0, STRIP_LO, STRIP_HI, filtered), inner = stripReader(tS, 1, STRIP_LO, STRIP_HI, filtered);
        var dmax = tops(k.curves);
        k.tables = { film: tS, print: kept.print, paper: kept.paper, view: kept.view };
        k.develop = function (x) {
          var s = outer(x).map(function (v, c) { return silverOf(film, dmax, v, c) * k.amount; });
          return inner([0, 1, 2].map(function (c) { return x[c] - s[0] * M[0][c] - s[1] * M[1][c] - s[2] * M[2][c]; }));
        };
        return chain(tableStages, k);
      }
    };
  }

  FilmLab.spectral = {
    BANDS: BANDS, NODES: NODES, EXPO: EXPO, HUES: HUES, LIGHTS: LIGHTS, GREY: GREY, TO_XYZ: TO_XYZ, FROM_XYZ: FROM_XYZ, D65: D65,
    HALATION: HALATION, HALATION_TOP: HALATION_TOP, BLACK_CODE: BLACK_CODE, WHITE_CODE: WHITE_CODE,
    pack: pack, read: read, look: look, controls: controls, halation: halation,
    filmStrip: filmStrip, printCube: printCube, paperStrip: paperStrip, viewCube: viewCube, chromaTable: chromaTable,
    exposureTexture: exposureTexture, chromaTexture: chromaTexture, centred: centred,
    STRIP: STRIP, STRIP_LO: STRIP_LO, STRIP_HI: STRIP_HI, PAPER_LO: PAPER_LO, PAPER_HI: PAPER_HI, PRINT_LO: PRINT_LO, J_LO: J_LO, J_HI: J_HI,
    STOP: STOP, TINY: TINY, CLEAR: CLEAR, LUMA: LUMA, CAM: CAM,
    exposure: exposure, solve: solve, knee: knee, encode: encode, decode: decode, toHalf: toHalf, fromHalf: fromHalf,
    erf: erf, mul: mul, matMul: matMul, inverse: inverse
  };

  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
