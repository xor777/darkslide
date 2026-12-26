#!/usr/bin/env node
/*
 * gen-spectral-vectors.mjs: what prototype/js/spectral.js answers, recorded for its Kotlin twin in the module :film
 * (SpectralTables.kt, SpectralLook.kt). film/src/test/.../SpectralTest.kt computes the same and compares.
 *
 *   node android/tools/gen-spectral-vectors.mjs [--out <file>] [--all]
 *
 * Run it again whenever spectral.js or the pack changes. Default output: film/src/test/resources/spectral-vectors.bin.gz.
 * Of a film's strip it always records the texels that were moved to make grey exact.
 * --all records every texel in place of a sample: some 70 MB, for a comparison by hand. The test reads that file when the
 * environment variable SPECTRAL_VECTORS names it.
 *
 * The file, gzipped: the length of the header (uint32, little endian), the header (JSON, ASCII, blanks up to a multiple
 * of 8), data (little endian). Places are counted in bytes from the start of the data. The header:
 *   pack       sha256 of the pack the answers belong to
 *   tables     { kind, film, paper, a, b, texels, at }: film a = push, b = saturation; print a = magenta, b = yellow.
 *              At 'at': 6 doubles (film strips: couplers, spread, smallest inner step, densest of three layers; else 0),
 *              the values before rounding (3 doubles a texel), the numbers of the texels (int32), the half floats (3 uint16)
 *   looks      { film, paper, push, chroma, grade, print, magenta, yellow, black, cast, at }: the uniforms in the order of
 *              UNIFORMS below (doubles), then for every colour linear light and what comes out behind the chroma knee
 *              (6 float32)
 *   colours    triples of linear sRGB, 0.18 is mid grey
 *   halation   [class, value, own value, [three numbers]]
 */
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url)), root = path.resolve(here, '../..');
const require = createRequire(import.meta.url);
require(path.join(root, 'prototype/js/spectral-data.js'));
const S = require(path.join(root, 'prototype/js/spectral.js')).spectral, P = S.pack();
const arg = (name, d) => { const i = process.argv.indexOf('--' + name); return i >= 0 ? process.argv[i + 1] : d; };
const out = path.resolve(arg('out', path.join(here, '../film/src/test/resources/spectral-vectors.bin.gz')));
const ALL = process.argv.includes('--all');

const UNIFORMS = [['filmOff', 3], ['silver', 3], ['dmax', 3], ['couplers', 9], ['off', 3], ['grey', 3], ['grade', 1], ['spread', 1],
  ['print', 1], ['lamp', 1], ['view', 9], ['finish', 2]];

// pseudo-random numbers with a seed: mulberry32 by Tommy Ettinger (public domain)
let seed = 20261226;
function random() {
  let t = seed = (seed + 0x6D2B79F5) >>> 0;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}

const chunks = [];
let length = 0;
function add(array) {
  const at = length, bytes = Buffer.from(array.buffer, array.byteOffset, array.byteLength), rest = (8 - bytes.length % 8) % 8;
  chunks.push(bytes, Buffer.alloc(rest));
  length += bytes.length + rest;
  return at;
}

// ---- tables ---------------------------------------------------------------------------------------

const tables = [];
/** Records texels of a table: the first, the last and others by chance, count in all. */
function record(kind, film, paper, a, b, table, count, numbers) {
  const n = table.width * table.height * table.depth, picked = new Set([0, n - 1]);
  // around grey a film's strip does not hold the nearest half floats of its values: all of those
  if (kind === 'film') table.values.forEach((v, i) => { if (table.half[Math.floor(i / 3) * 4 + i % 3] !== S.toHalf(v)) picked.add(Math.floor(i / 3)); });
  const enough = ALL ? n : picked.size - 2 + count;
  if (ALL) for (let i = 0; i < n; i++) picked.add(i);
  while (picked.size < enough) picked.add(Math.floor(random() * n));
  const texels = Int32Array.from(picked).sort(), values = new Float64Array(texels.length * 3), half = new Uint16Array(texels.length * 3);
  texels.forEach((t, i) => { for (let c = 0; c < 3; c++) { values[i * 3 + c] = table.values[t * 3 + c]; half[i * 3 + c] = table.half[t * 4 + c]; } });
  const at = add(Float64Array.from(numbers || [0, 0, 0, 0, 0, 0]));
  add(values); add(texels); add(half);
  tables.push({ kind, film, paper, a, b, texels: texels.length, at });
}

const films = Object.values(P.films), papers = Object.values(P.papers);
for (const film of films) {
  for (const push of [-2, -0.7, 0, 0.3, 1, 1.6, 2]) for (const chroma of [-1, -0.35, 0, 0.6, 1]) {
    const k = S.controls(film, { push, chroma }), t = S.filmStrip(film, k.curves, k.amount);
    record('film', film.name, null, push, chroma, t, 6, [k.amount, k.spread, t.rises, ...k.curves.map(c => c.reduce((m, v) => Math.max(m, v), 0))]);
  }
  if (film.positive) record('view', null, film.name, 0, 0, S.viewCube(film), 60);
  else for (const paper of papers) {
    record('print', film.name, paper.name, 0, 0, S.printCube(P, film, paper), 20);
    if (ALL && paper !== papers[0]) continue;
    record('print', film.name, paper.name, 7.3, -12.6, S.printCube(P, film, paper, [7.3, -12.6].map(Math.fround)), 6);
  }
}
for (const paper of papers) {
  record('paper', null, paper.name, 0, 0, S.paperStrip(paper), 80);
  record('view', null, paper.name, 0, 0, S.viewCube(paper), 60);
}

// ---- the whole chain ------------------------------------------------------------------------------

const colours = [-5, -2, 0, 1.5, 3].map(e => [1, 1, 1].map(v => S.GREY * v * Math.pow(2, e)));
for (const level of [0.03, 0.9]) for (const p of [[1, 0, 0], [0, 1, 0], [0, 0, 1], [1, 1, 0], [0, 1, 1]]) colours.push(p.map(v => v * level));
while (colours.length < 24) { const e = Math.pow(2, random() * 7 - 5); colours.push([random(), random(), random()].map(v => v * v * e)); }

const corners = [];
for (const push of [0, -2, 2]) for (const chroma of [0, -1, 1]) for (const grade of [0, -1, 1]) for (const print of [0, -2, 2]) corners.push({ push, chroma, grade, print });
const between = [{ push: 0.7, chroma: 0.35, grade: -0.4, print: 0.3 }, { push: -1.3, chroma: -0.6, grade: 0.55, print: -0.9 }];

const looks = [];
function follow(film, paper, params, options = {}) {
  const { magenta = 0, yellow = 0, black = 'paper', cast = false } = options;
  const chain = S.look({ film, paper, filter: [magenta, yellow], black, cast }).tables(params), u = chain.uniforms;
  const flat = UNIFORMS.flatMap(([name, n]) => {
    const v = u[name] === null ? new Array(n).fill(0) : [u[name]].flat(2);
    if (v.length !== n) throw new Error(name + ' has ' + v.length + ' numbers');
    return v;
  });
  const at = add(Float64Array.from(flat));
  add(Float32Array.from(colours.flatMap(E => { const t = chain.trace(chain.logs(E)); return [...t.linear, ...t.out]; })));
  looks.push({ film, paper, ...params, magenta, yellow, black, cast, at });
}
let turn = 0;
for (const film of films) for (const paper of film.positive ? [null] : papers.map(p => p.name)) {
  follow(film.name, paper, corners[0]);
  follow(film.name, paper, corners[1 + turn * 37 % 80]);
  follow(film.name, paper, corners[1 + (turn * 37 + 11) % 80]);
  follow(film.name, paper, between[turn % 2]);
  // choices of the look itself: a slide with its own tint; a wanted filter, black at an unexposed frame
  if (film.positive) follow(film.name, null, between[turn % 2], { cast: true });
  else if (turn % 5 === 0) follow(film.name, paper, between[1], { magenta: 10, yellow: -5.5, black: 'frame' });
  turn++;
}

const halation = [];
for (const cls of Object.keys(S.HALATION)) for (const own of [0, 0.3, 0.8]) for (const h of [0, 0.1, 0.3, 0.55, 0.8, 1]) halation.push([cls, h, own, S.halation(cls, h, own)]);

// ---- the file ---------------------------------------------------------------------------------------

const pack = crypto.createHash('sha256').update(Buffer.from(globalThis.FilmLab.spectralData, 'base64')).digest('hex');
let text = JSON.stringify({ pack, tables, looks, colours, halation });
text = text.padEnd(text.length + (8 - (4 + text.length) % 8) % 8);
const front = Buffer.alloc(4 + text.length);
front.writeUInt32LE(text.length, 0);
front.write(text, 4, 'latin1');
const file = zlib.gzipSync(Buffer.concat([front, ...chunks]), { level: ALL ? 1 : 9 });
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, file);
console.log(path.basename(out) + ':', file.length, 'bytes,', tables.length, 'tables,', tables.reduce((s, t) => s + t.texels, 0), 'texels,', looks.length, 'looks');
