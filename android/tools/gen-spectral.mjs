#!/usr/bin/env node
/*
 * gen-spectral.mjs: makes the pack of measured films and papers for the app and the mockup.
 *
 *   node android/tools/gen-spectral.mjs [data folder] [--colour <colour-tables.json>] [--out <folder>] [--sums]
 *
 * Reads   the data folder: spektrafilm's src/spektrafilm/data at the commit named below, with its licence in license/.
 *         Default: docs/design/spektrafilm-data. It is not part of the repository.
 *         colour-tables.json: observer and light sources as published by the CIE and others, taken from the library
 *         colour-science. Default: android/tools/colour-tables.json.
 *         prototype/js/spectral.js: the CAM16 formulas and the half floats
 * Checks  every data file it reads against android/tools/gen-spectral.sha256 and stops at the first difference
 *         (--sums prints that list for the files as they are, and writes nothing)
 * Writes  android/film/src/main/assets/film/spectral.bin              the pack; its format is described in spectral.js
 *         android/film/src/main/assets/film/SPEKTRAFILM_LICENSE.txt   upstream's licence, unchanged
 *         android/film/src/main/assets/film/CHANGELOG.txt             what was changed in his data, for the reader
 *         android/film/src/main/assets/film/SOURCES.txt               its own lines: the sums of what was read
 *         prototype/js/spectral-data.js                               the same bytes as text
 *         With --out <folder> all of them go there.
 *
 * The same inputs give the same bytes: nothing of the date or of the machine goes in. The last digits of exp and pow
 * belong to Node, so another version of it may round a number of the tables the other way.
 *
 * The way from a colour to the exposure of the film follows spektrafilm by Andrea Volpato (GPL-3.0).
 */
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '../..');
const S = createRequire(import.meta.url)(path.join(root, 'prototype/js/spectral.js')).spectral;
const { BANDS, NODES, EXPO, mul, matMul, inverse, erf, toHalf, fromHalf } = S;

const UPSTREAM = { url: 'https://github.com/andreavolpato/spektrafilm', commit: '3bb2c2d2801ff68b92019cf1dbcbb133d60832bc' };
const FILMS = ['kodak_portra_160', 'kodak_portra_400', 'kodak_portra_800', 'kodak_ektar_100', 'kodak_gold_200',
  'kodak_ultramax_400', 'fujifilm_pro_400h', 'fujifilm_xtra_400', 'kodak_vision3_250d', 'kodak_vision3_500t',
  'fujifilm_velvia_100', 'fujifilm_provia_100f', 'kodak_ektachrome_100', 'kodak_kodachrome_64'];
const PUSHED = { kodak_portra_800: ['kodak_portra_800_push1', 'kodak_portra_800_push2'] };
const PAPERS = ['kodak_portra_endura', 'kodak_ektacolor_edge', 'fujifilm_crystal_archive_typeii', 'kodak_endura_premier',
  'kodak_2383', 'kodak_2393'];

const LICENCE = 'license/SPEKTRAFILM_LICENSE.txt', NEUTRAL = 'filters/neutral_print_filters.json';
const GLASS = 'filters/heat_absorbing/schott/KG3.csv', SPECTRA = 'luts/spectral_upsampling/irradiance_xy_tc.npy';
const COLOUR = 'colour-tables.json';
const profileFile = name => 'profiles/' + name + '.json';
const INPUTS = [LICENCE, NEUTRAL, GLASS, SPECTRA, ...FILMS.flatMap(f => [f, ...PUSHED[f] || []]).concat(PAPERS).map(profileFile), COLOUR];

const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const total = a => a.reduce((s, v) => s + v, 0);
const wave = k => 380 + 5 * k;
const bands = Array.from({ length: BANDS }, (_, k) => k);

// ---- the inputs ---------------------------------------------------------------------------------------------------

/** Reads and checks every input. The answer computes what the pack needs and, for tests, exposures of any colour. */
export function openData(dataDir, colourFile, check = true) {
  const known = new Map(fs.readFileSync(path.join(here, 'gen-spectral.sha256'), 'utf8').split('\n').filter(l => l && l[0] !== '#')
    .map(l => [l.slice(66), l.slice(0, 64)]));
  const files = new Map(), sums = [];
  for (const name of INPUTS) {
    const file = name === COLOUR ? colourFile : path.join(dataDir, name);
    if (!fs.existsSync(file)) throw new Error('no file ' + file);
    const bytes = fs.readFileSync(file), sum = sha(bytes);
    if (check && known.get(name) !== sum) throw new Error(name + ' is not the file this generator was written for (gen-spectral.sha256)');
    files.set(name, bytes); sums.push([sum, name]);
  }
  const json = name => JSON.parse(files.get(name).toString('utf8'));
  const colour = json(COLOUR), observer = colour.cmfs_cie1931_2deg;

  // ---- lights, each scaled to a mean of 1
  const scaled = a => { const m = total(a) / BANDS; return a.map(v => v / m); };
  const kinoton = colour.light_sources['Kinoton 75P'];
  const lights = {
    D50: scaled(colour.illuminants.D50), D55: scaled(colour.illuminants.D55), T: scaled(colour.light_sources.Incandescent),
    K75P: scaled(bands.map(k => {                                  // given by 2 nm; linear in between
      const p = (wave(k) - kinoton.wavelengths[0]) / 2, i = Math.floor(p);
      return p === i ? kinoton.values[i] : (kinoton.values[i] + kinoton.values[i + 1]) / 2;
    })),
    lamp: null
  };
  const glass = akima(files.get(GLASS).toString('utf8'), bands.map(wave));
  lights.lamp = scaled(bands.map(k => {                            // a halogen lamp of 3400 K behind heat-absorbing glass
    const l = wave(k) * 1e-9;
    return l ** -5 / Math.expm1(1.4388e-2 / (l * 3400)) * glass[k];
  }));
  const whiteOf = name => {
    const s = [0, 1, 2].map(c => total(bands.map(k => lights[name][k] * observer[k][c])));
    return [s[0] / total(s), s[1] / total(s)];
  };

  // ---- spectra by chromaticity: 192 x 192 cells of half floats
  const npy = files.get(SPECTRA), head = npy.readUInt16LE(8), description = npy.toString('latin1', 10, 10 + head);
  if (!/'descr': '<f2'.*'fortran_order': False.*'shape': \(192, 192, 81\)/.test(description)) throw new Error('spectra: ' + description);
  const CELLS = 192, spectra = Float64Array.from({ length: CELLS * CELLS * BANDS }, (_, i) => fromHalf(npy.readUInt16LE(10 + head + i * 2)));

  // The outline of the colours that exist: 380..700 nm, closed by a straight line
  const locus = observer.slice(0, 65).map(v => [v[0] / total(v), v[1] / total(v)]);
  locus.push(locus[0]);

  const profiles = new Map();
  const profile = name => {
    if (!profiles.has(name)) profiles.set(name, json(profileFile(name)));
    return profiles.get(name);
  };
  const sensitivity = name => profile(name).data.log_sensitivity.map(r => r.map(v => v === null ? 0 : 10 ** v));

  /** Exposure of the three layers for every cell of chromaticity, colours that do not exist pulled in first. */
  function cells(name) {
    const { data, info } = profile(name), light = lights[info.reference_illuminant], sens = sensitivity(name);
    const [uv, uvWidth, ir, irWidth] = data.hanatos2025_adaptation_window_params;
    const pass = bands.map(k => 0.25 * (1 + erf((wave(k) - uv) / (uvWidth * Math.SQRT2))) * (1 - erf((wave(k) - ir) / (irWidth * Math.SQRT2))));
    const weights = [0, 1, 2].map(c => {
      const kept = total(bands.map(k => sens[k][c] * light[k] * pass[k])) / total(bands.map(k => sens[k][c] * light[k]));
      return bands.map(k => sens[k][c] * pass[k] / kept);
    });
    const raw = new Float64Array(CELLS * CELLS * 3), out = new Float64Array(CELLS * CELLS * 3), last = CELLS - 1;
    for (let n = 0; n < CELLS * CELLS; n++) for (let c = 0; c < 3; c++) {
      let s = 0;
      for (let k = 0; k < BANDS; k++) s += spectra[n * BANDS + k] * weights[c][k];
      raw[n * 3 + c] = s;
    }
    const white = whiteOf(info.reference_illuminant);
    for (let i = 0; i < CELLS; i++) for (let j = 0; j < CELLS; j++) {
      const r = Math.sqrt(i / last), [u, v] = toSquare(pullIn([1 - r, j / last * r], white, locus));
      const a = Math.min(Math.floor(u * last), last - 1), b = Math.min(Math.floor(v * last), last - 1), f = u * last - a, g = v * last - b;
      for (let c = 0; c < 3; c++) {
        const t = (x, y) => raw[(x * CELLS + y) * 3 + c];
        out[(i * CELLS + j) * 3 + c] = (1 - f) * ((1 - g) * t(a, b) + g * t(a, b + 1)) + f * ((1 - g) * t(a + 1, b) + g * t(a + 1, b + 1));
      }
    }
    return out;
  }

  /** Linear sRGB to the exposure of the three layers of a film, in double precision. */
  const exposers = new Map();
  function exposer(name) {
    if (!exposers.has(name)) {
      const table = cells(name), [x, y] = whiteOf(profile(name).info.reference_illuminant);
      const M = matMul(adaptation(CAT16, S.D65, [x / y, 1, (1 - x - y) / y]), S.TO_XYZ);
      exposers.set(name, rgb => {
        const xyz = mul(M, rgb), b = total(xyz), at = toSquare([xyz[0] / Math.max(b, 1e-10), xyz[1] / Math.max(b, 1e-10)]);
        return mitchell(table, CELLS, at).map(v => v * b);
      });
    }
    return exposers.get(name);
  }

  return { files, sums, json, profile, sensitivity, lights, observer, whiteOf, exposer };
}

// ---- the mathematics of the inputs --------------------------------------------------------------------------------

const CAT16 = [[0.401288, 0.650173, -0.051461], [-0.250268, 1.204414, 0.045854], [-0.002079, 0.048952, 0.953127]];
const CAT02 = [[0.7328, 0.4296, -0.1624], [-0.7036, 1.6975, 0.0061], [0.003, 0.0136, 0.9834]];

/** Von Kries: what is white under the light 'from' (XYZ) becomes white under 'to'. */
function adaptation(cat, from, to) {
  const a = mul(cat, from), b = mul(cat, to);
  return matMul(inverse(cat), cat.map((r, i) => r.map(v => v * b[i] / a[i])));
}

/** The square the spectra are stored on, from the triangle of chromaticities. */
function toSquare([x, y]) {
  return [Math.min((1 - x) ** 2, 1), Math.min(Math.max(y / Math.max(1 - x, 1e-10), 0), 1)];
}

/** Pulls a chromaticity towards white: near the outline by up to 11 %, beyond it onto it. */
function pullIn([x, y], [wx, wy], locus) {
  const far = Math.sqrt((x - wx) ** 2 + (y - wy) ** 2);
  if (far < 1e-9) return [x, y];
  const dx = (x - wx) / far, dy = (y - wy) / far;
  let edge = Infinity;
  for (let k = 0; k < locus.length - 1; k++) {
    const [ax, ay] = locus[k], ex = locus[k + 1][0] - ax, ey = locus[k + 1][1] - ay, d = dx * ey - dy * ex;
    if (Math.abs(d) <= 1e-12) continue;
    const t = ((ax - wx) * ey - (ay - wy) * ex) / d, s = ((ax - wx) * dy - (ay - wy) * dx) / d;
    if (t > 1e-9 && s >= 0 && s <= 1 && t < edge) edge = t;
  }
  const n = far / edge, to = edge * n / (1 + n ** 6) ** (1 / 6);
  return [wx + dx * to, wy + dy * to];
}

/** Mitchell's cubic (B = C = 1/3) over 4 x 4 cells, cells beyond the edge mirrored about it. */
function mitchell(table, size, square) {
  const kernel = t => {
    const x = Math.abs(t);
    return x < 1 ? (7 * x ** 3 - 12 * x ** 2 + 16 / 3) / 6 : x < 2 ? (-7 / 3 * x ** 3 + 12 * x ** 2 - 20 * x + 32 / 3) / 6 : 0;
  };
  const place = square.map(v => { const p = v * (size - 1), i = p >= size - 1 ? size - 2 : Math.floor(p); return [i, p - i]; });
  const mirror = i => i < 0 ? -i : i >= size ? 2 * (size - 1) - i : i;
  const out = [0, 0, 0];
  let sum = 0;
  for (let i = -1; i < 3; i++) for (let j = -1; j < 3; j++) {
    const w = kernel(place[0][1] - i) * kernel(place[1][1] - j), at = (mirror(place[0][0] + i) * size + mirror(place[1][0] + j)) * 3;
    sum += w;
    for (let c = 0; c < 3; c++) out[c] += w * table[at + c];
  }
  return out.map(v => v / sum);
}

/** Akima's spline through the rows "x,y" of a table, read at xs. */
function akima(text, xs) {
  const seen = new Map();
  for (const line of text.split('\n')) if (line.trim()) { const [x, y] = line.split(',').map(Number); if (!seen.has(x)) seen.set(x, y); }
  const rows = [...seen].sort((a, b) => a[0] - b[0]), x = rows.map(r => r[0]), y = rows.map(r => r[1]), n = x.length;
  const m = [];                                                    // slopes, two more at either end
  for (let i = 0; i < n - 1; i++) m[i + 2] = (y[i + 1] - y[i]) / (x[i + 1] - x[i]);
  m[1] = 2 * m[2] - m[3]; m[0] = 2 * m[1] - m[2]; m[n + 1] = 2 * m[n] - m[n - 1]; m[n + 2] = 2 * m[n + 1] - m[n];
  const a = x.map((_, i) => Math.abs(m[i + 3] - m[i + 2])), b = x.map((_, i) => Math.abs(m[i + 1] - m[i]));
  const flat = 1e-9 * Math.max(...a.map((v, i) => v + b[i]));
  const t = x.map((_, i) => a[i] + b[i] > flat ? (a[i] * m[i + 1] + b[i] * m[i + 2]) / (a[i] + b[i]) : (m[i + 3] + m[i]) / 2);
  return xs.map(v => {
    if (v < x[0] || v > x[n - 1]) throw new Error('the glass is not known at ' + v + ' nm');
    let i = 0;
    while (i < n - 2 && v >= x[i + 1]) i++;
    const h = x[i + 1] - x[i], s = v - x[i], k = m[i + 2];
    return y[i] + s * (t[i] + s * ((3 * k - 2 * t[i] - t[i + 1]) / h + s * (t[i] + t[i + 1] - 2 * k) / (h * h)));
  });
}

// ---- the pack -----------------------------------------------------------------------------------------------------

// Strength of the couplers: rows are the layers that give, columns those that are held back
const NEGATIVE = [[0.336, 0.353, 0.302], [0.154, 0.319, 0.353], [0.168, 0.226, 0.273]];
const POSITIVE = [[0.12, 0.12, 0.06], [0.08, 0.08, 0.06], [0.06, 0.06, 0.06]];
const COUPLERS = {
  fujifilm_velvia_100: [[0.108, 0.108, 0.054], [0.072, 0.072, 0.054], [0.054, 0.054, 0.054]],
  fujifilm_provia_100f: [[0.156, 0.156, 0.078], [0.104, 0.104, 0.078], [0.078, 0.078, 0.078]]
};

/**
 * Rounds a table of exposure so that grey comes out right. Half floats miss by up to 2e-4 in the logarithm; at grey such a
 * miss is there in every neutral tone, and strong couplers multiply it. Of the 81 ways to move the four nodes around grey
 * by one step or none, each layer takes the one that comes nearest.
 */
function greyExact(values, wanted) {
  const out = values.map(v => fromHalf(toHalf(v))), x = (EXPO - 1) / 3, y = (EXPO - 1) / 2, i = Math.floor(x), j = Math.floor(y), a = x - i, b = y - j;
  const nodes = [j * EXPO + i, j * EXPO + i + 1, (j + 1) * EXPO + i, (j + 1) * EXPO + i + 1], share = [(1 - a) * (1 - b), a * (1 - b), (1 - a) * b, a * b];
  for (let c = 0; c < 3; c++) {
    const bits = nodes.map(n => toHalf(out[n * 3 + c]));
    let best = null, least = Infinity;
    for (let k = 0; k < 81; k++) {
      const near = bits.map((h, n) => fromHalf(h + Math.floor(k / 3 ** n) % 3 - 1)), miss = Math.abs(near.reduce((s, v, n) => s + v * share[n], 0) - wanted[c]);
      if (miss < least) { least = miss; best = near; }
    }
    nodes.forEach((n, k) => { out[n * 3 + c] = best[k]; });
  }
  return out;
}

export function makePack(data) {
  const chunks = [], arrays = {};
  let at = 0;
  const put = (name, type, shape, bytes) => { arrays[name] = { type, shape, at }; chunks.push(bytes); at += bytes.length; };
  const floats = (name, shape, values) => {
    const flat = values.flat(), n = flat.length, bytes = Buffer.alloc(n * 4), one = Buffer.alloc(4);
    if (n !== shape.reduce((a, b) => a * b) || !flat.every(Number.isFinite)) throw new Error('bad numbers in ' + name);
    flat.forEach((v, i) => { one.writeFloatLE(v); for (let b = 0; b < 4; b++) bytes[b * n + i] = one[b]; });
    put(name, 'float', shape, bytes);
  };
  // [height, width, channels]; spectral.js says how they are coded
  const halves = (name, shape, values) => {
    const [height, width, channels] = shape, n = height * width * channels, bits = Array.from(values, toHalf), bytes = Buffer.alloc(n * 2);
    let o = 0;
    for (let c = 0; c < channels; c++) for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
      const at = (y * width + x) * channels + c, one = x ? bits[at - channels] : 0, two = x > 1 ? bits[at - 2 * channels] : one;
      const miss = (bits[at] - 2 * one + two) << 16 >> 16, code = miss < 0 ? -2 * miss - 1 : 2 * miss;
      bytes[o] = code & 255; bytes[n + o++] = code >> 8;
    }
    put(name, 'half', shape, bytes);
  };

  // Dyes and base count where all four are known. Elsewhere the film passes no light, and the numbers are never read.
  const dyed = name => {
    const { channel_density: dyes, base_density: base } = data.profile(name).data;
    const known = bands.filter(k => base[k] !== null && dyes[k].every(v => v !== null)), band = [known[0], known.at(-1)];
    if (known.length !== band[1] - band[0] + 1) throw new Error(name + ': the known wavelengths are not one band');
    const inside = k => k >= band[0] && k <= band[1];
    floats(name + ' dyes', [BANDS, 3], dyes.map((r, k) => inside(k) ? r : [0, 0, 0]));
    floats(name + ' base', [BANDS], base.map((v, k) => inside(k) ? v : 0));
    return band;
  };
  const curvesOf = name => {
    const { density_curves: curves, log_exposure: axis } = data.profile(name).data;
    if (curves.length !== NODES || Math.abs(axis[0] + 3) > 1e-12 || Math.abs(axis[NODES - 1] - 4) > 1e-12) throw new Error(name + ': another axis');
    return curves;
  };

  const header = {
    format: 1,
    about: 'Film and paper for Darkslide. Derived from spektrafilm by Andrea Volpato, ' + UPSTREAM.url + ', commit ' + UPSTREAM.commit
      + ', licensed CC BY-SA 4.0. Modified by the Darkslide project, see CHANGELOG.txt.',
    views: {}, films: {}, papers: {}, arrays
  };

  floats('lamp', [BANDS], data.lights.lamp);
  // The enlarger's cyan, magenta and yellow filters: ideal ones with soft edges
  floats('dichroics', [BANDS, 3], bands.map(wave).map(l => [
    -erf((l - 607) / 8), l <= 550 ? -erf((l - 500) / 8) : erf((l - 610) / 8), erf((l - 516) / 12)
  ].map(v => v / 2 + 0.5)));
  for (const name of ['D50', 'K75P']) {
    const light = data.lights[name], sum = total(bands.map(k => light[k] * data.observer[k][1]));
    const white = [0, 1, 2].map(c => total(bands.map(k => light[k] * data.observer[k][c])) / sum), [x, y] = [white[0] / total(white), white[1] / total(white)];
    header.views[name] = { matrix: matMul(S.FROM_XYZ, adaptation(CAT02, [x / y, 1, (1 - x - y) / y], S.D65)) };
    floats('view ' + name, [BANDS, 3], bands.map(k => data.observer[k].map(v => light[k] * v / sum)));
  }

  for (const name of FILMS) {
    const { info } = data.profile(name), expose = data.exposer(name), curves = curvesOf(name);
    if (info.stage !== 'filming') throw new Error(name + ' is not a film');
    // the density of a grey of 0.184 on the curves as they are: the enlarger's light is set by it
    const mid = expose([0.184, 0.184, 0.184]).map((e, c) => {
      const p = (Math.log10(e + 1e-10) + 3) * 255 / 7, i = Math.floor(p);
      return curves[i][c] + (p - i) * (curves[i + 1][c] - curves[i][c]);
    });
    const sets = ['curves'];
    header.films[name] = {
      type: info.type, antihalation: info.antihalation, view: info.viewing_illuminant, band: dyed(name), mid,
      couplers: COUPLERS[name] || (info.type === 'positive' ? POSITIVE : NEGATIVE), sets
    };
    [name, ...PUSHED[name] || []].forEach((source, i) => {
      const c = curvesOf(source), least = [0, 1, 2].map(k => Math.min(...c.map(r => r[k])));
      if (i) sets.push('push ' + i);
      floats(name + ' ' + sets[i], [NODES, 3], c.map(r => r.map((v, k) => v - least[k])));
    });
    const table = new Float64Array(EXPO * EXPO * 3);
    for (let j = 0; j < EXPO; j++) for (let i = 0; i < EXPO; i++) {
      const u = i / (EXPO - 1), v = j / (EXPO - 1), e = expose([u, v * (1 - u), (1 - u) * (1 - v)]);
      for (let c = 0; c < 3; c++) table[(j * EXPO + i) * 3 + c] = Math.sqrt(Math.max(e[c], 0));
    }
    halves(name + ' exposure', [EXPO, EXPO, 3], greyExact(S.centred(table, EXPO, EXPO, 1), expose([1 / 3, 1 / 3, 1 / 3]).map(Math.sqrt)));
  }

  const neutral = data.json(NEUTRAL);
  for (const name of PAPERS) {
    const { info, data: d } = data.profile(name), m = d.density_curves_model;
    if (info.stage !== 'printing' || info.type !== 'negative') throw new Error(name + ' is not a paper for negatives');
    const filters = {};
    for (const film of FILMS) if (header.films[film].type === 'negative') filters[film] = neutral[name]['TH-KG3'][film];
    header.papers[name] = {
      view: info.viewing_illuminant, viewNodes: info.viewing_illuminant === 'K75P' ? 49 : 33, band: dyed(name), filters,
      model: { centers: m.centers, amplitudes: m.amplitudes, sigmas: m.sigmas }
    };
    floats(name + ' sensitivity', [BANDS, 3], data.sensitivity(name));
  }

  halves('chroma', [S.LIGHTS, S.HUES, 1], S.chromaTable());

  const text = Buffer.from(JSON.stringify(header), 'latin1'), start = Math.ceil((8 + text.length) / 4) * 4, front = Buffer.alloc(start);
  if (/[^ -~]/.test(text.toString('latin1'))) throw new Error('the header is not plain ASCII');
  front.write('DSSP', 'latin1'); front.writeUInt32LE(text.length, 4); text.copy(front, 8);
  return Buffer.concat([front, ...chunks]);
}

const SCRIPT_HEAD = `/*
 * «Проявка» — js/spectral-data.js: the measured films and papers for js/spectral.js. Generated by
 * android/tools/gen-spectral.mjs, not to be edited: the bytes of android/film/src/main/assets/film/spectral.bin as text.
 *
 * Derived from spektrafilm by Andrea Volpato, ${UPSTREAM.url}
 * Licensed CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/. Modified by the Darkslide project: what was
 * changed is in CHANGELOG.txt beside spectral.bin, his licence in SPEKTRAFILM_LICENSE.txt.
 */
`;

/** What was changed in upstream's data; his licence asks for this file beside every changed copy. */
const CHANGELOG = `Derived from spektrafilm by Andrea Volpato
${UPSTREAM.url}
Licensed CC BY-SA 4.0
Modified by the Darkslide project.

Что изменено в данных spektrafilm (коммит ${UPSTREAM.commit})

Файлы с изменёнными данными: spectral.bin и prototype/js/spectral-data.js, байты в них одни и те же. Их собирает
android/tools/gen-spectral.mjs. Лицензия автора лежит рядом без изменений: SPEKTRAFILM_LICENSE.txt.

Взяты профили
  плёнки   ${FILMS.join(', ')}
  кривые Portra 800 при проявке +1 и +2   ${Object.values(PUSHED).flat().join(', ')}
  бумаги   ${PAPERS.join(', ')}

Плёнки
  - Плотность красителей и основы взята как есть, в числах float32. Длины волн, где не хватает хотя бы одного из четырёх
    чисел, не используются.
  - Из кривых плотности вычтен минимум каждого слоя.
  - Чувствительности слоёв в файле нет. Из неё, окна пропускания, опорного света и таблицы спектров irradiance_xy_tc.npy
    посчитана таблица экспозиции: ${EXPO} x ${EXPO} цветов, три слоя, квадратный корень, числа half float. Узлы немного сдвинуты,
    чтобы чтение между ними ошибалось меньше, а серый был точен. Самих спектров нет.
  - Добавлены плотность серого, по которой ставится свет увеличителя, и сила связей между слоями.

Бумаги
  - Плотность красителей и основы взята как есть, в числах float32.
  - Вместо логарифма чувствительности записана чувствительность.
  - Вместо кривых плотности взяты параметры модели проявки из тех же профилей: по три нормальных распределения на слой.
  - Из neutral_print_filters.json взяты фильтры TH-KG3 для этих плёнок и бумаг.

Посчитано заново
  - Свет увеличителя: лампа 3400 K за стеклом KG3. Пропускание его фильтров.
  - Свет для просмотра (D50 и Kinoton 75P), умноженный на кривые наблюдателя МКО 1931 года. Исходные таблицы из
    colour-science, лицензия в COLOUR_SCIENCE_LICENSE.txt.
  - Наибольшая насыщенность, которую вмещает sRGB, для ${S.HUES} тонов и ${S.LIGHTS} светлот.
`;

/** SOURCES.txt with the lines of this generator put in anew; those of the others stay. */
function sources(old, sums) {
  const mark = '# spectral.bin';
  const others = (old || '').split(mark)[0].trimEnd();
  return (others ? others + '\n\n' : '') + mark + ' и prototype/js/spectral-data.js: собраны android/tools/gen-spectral.mjs. '
    + 'spektrafilm, автор Andrea Volpato, ' + UPSTREAM.url + ', коммит ' + UPSTREAM.commit
    + ', CC BY-SA 4.0. colour-tables.json: таблицы из colour-science 0.4.7, BSD-3-Clause.\n'
    + sums.map(([sum, name]) => sum + '  ' + (name === COLOUR ? name : 'spektrafilm-data/' + name)).join('\n') + '\n';
}

function main(args) {
  const option = name => { const i = args.indexOf(name); return i < 0 ? null : args.splice(i, 2)[1]; };
  const colour = path.resolve(option('--colour') || path.join(here, 'colour-tables.json'));
  const out = option('--out'), listing = args.includes('--sums'), folder = path.resolve(args.find(a => a[0] !== '-') || path.join(root, 'docs/design/spektrafilm-data'));
  const data = openData(folder, colour, !listing);
  if (listing) { console.log(data.sums.map(s => s.join('  ')).join('\n')); return; }
  const assets = path.resolve(out || path.join(root, 'android/film/src/main/assets/film')), script = path.resolve(out || path.join(root, 'prototype/js'));
  fs.mkdirSync(assets, { recursive: true });
  const pack = makePack(data), list = path.join(assets, 'SOURCES.txt');
  fs.writeFileSync(path.join(assets, 'spectral.bin'), pack);
  fs.writeFileSync(path.join(assets, 'SPEKTRAFILM_LICENSE.txt'), data.files.get(LICENCE));
  fs.writeFileSync(path.join(assets, 'CHANGELOG.txt'), CHANGELOG);
  fs.writeFileSync(list, sources(fs.existsSync(list) ? fs.readFileSync(list, 'utf8') : '', data.sums));
  fs.writeFileSync(path.join(script, 'spectral-data.js'), SCRIPT_HEAD
    + '(function (root) {\n  (root.FilmLab = root.FilmLab || {}).spectralData =\n\'' + pack.toString('base64')
    + '\';\n})(typeof window !== \'undefined\' ? window : globalThis);\n');
  console.log('spectral.bin:', pack.length, 'bytes,', FILMS.length, 'films,', PAPERS.length, 'papers, sha256', sha(pack));
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) main(process.argv.slice(2));
