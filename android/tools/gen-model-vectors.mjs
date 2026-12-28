#!/usr/bin/env node
/*
 * gen-model-vectors.mjs: the oracle of the module :core. Loads the mockup's model in Node, runs scripted and seeded
 * pseudo-random actions and records what an observer can see after every one. The Kotlin tests
 * (core/src/test/.../ModelVectorsTest.kt) replay the same actions and must give the same record.
 *
 *   node android/tools/gen-model-vectors.mjs [--js <folder>] [--seed <n>] [--runs <n>] [--long <n>] [--steps <n>] [--raw] [--out <file>]
 *
 * Default folder: prototype/js. Run it again whenever copy.js, controls.js, recipe.js, state.js or films.js change
 * (after gen-core-data.mjs). Default output: core/src/test/resources/model-vectors.json.gz
 *
 * The file: { pure: { <name>: [[args, answer]…] }, sequences: [{ name, shake, scenes, load, actions: [[op, args, answer, delta]…] }] }.
 * delta holds the fields of the observer's record that differ from the record before; log is what listeners heard,
 * with the history they found at that moment.
 */
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const arg = (name, d) => { const i = process.argv.indexOf('--' + name); return i >= 0 ? process.argv[i + 1] : d; };
const js = path.resolve(arg('js', path.join(here, '../../prototype/js')));
const out = path.resolve(arg('out', path.join(here, '../core/src/test/resources/model-vectors.json.gz')));
const SEED = Number(arg('seed', 20261225));
const RUNS = Number(arg('runs', 40));
const LONG = Number(arg('long', 10)), LONG_STEPS = Number(arg('steps', 400));     // the long runs at the end
const RAW = process.argv.includes('--raw');          // texts in place of their hashes: to see what differs (a large file)
const src = {};
for (const f of ['engine.js', 'films.js', 'copy.js', 'controls.js', 'recipe.js', 'state.js']) src[f] = fs.readFileSync(path.join(js, f), 'utf8');
const SCENES = ['night', 'golden', 'target'];
const KEY = 'proyavka.v1';

// Other, still legal, film defaults: proof that nothing hangs on the tuning of a film.
function shakeFilms(FL) {
  const r2 = x => Math.round(x * 100) / 100;
  FL.films.forEach((f, i) => {
    const d = f.defaults;
    d.grain = r2(d.grain > 0.8 ? d.grain - 0.13 : d.grain + 0.07 + 0.01 * (i % 3));
    d.halation = r2(d.halation > 0.8 ? d.halation - 0.17 : d.halation + 0.11);
    d.bloom = r2(d.bloom + 0.09);
    d.halationRadius = r2(Math.min(2, d.halationRadius * 1.15));
    d.grainSize = [1, 0.65, 1.4][i % 3];
  });
}

function world(shake, scenes) {
  const ctx = vm.createContext({ console: { warn() {}, error() {}, log() {} } });
  const run = f => vm.runInContext(src[f], ctx, { filename: f });
  run('engine.js'); run('films.js');
  if (shake) shakeFilms(ctx.FilmLab);
  if (scenes) ctx.FilmLab.scenes = scenes.map(id => ({ id }));
  ['copy.js', 'controls.js', 'recipe.js', 'state.js'].forEach(run);
  return ctx.FilmLab;
}

// ---- pseudo-random numbers with a seed: mulberry32 by Tommy Ettinger (public domain)
function rng(seed) {
  let a = seed >>> 0;
  const next = () => {
    a = (a + 0x6D2B79F5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  next.pick = list => list[Math.floor(next() * list.length)];
  next.int = n => Math.floor(next() * n);
  return next;
}
function fnv(s) {
  if (RAW) return s;
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 0x01000193) >>> 0; }
  return h.toString(16);
}
const J = v => JSON.stringify(v);
const plainOf = v => JSON.parse(J(v));

// ==== Pure functions =================================================================================

function pure() {
  const FL = world(false, SCENES), UI = FL.ui, r = rng(SEED), P = {};
  const put = (name, args, answer) => { (P[name] = P[name] || []).push([args, answer === undefined ? null : plainOf(answer)]); };
  const films = FL.films.map(f => f.id), numeric = UI.ids.controls.filter(id => id !== 'film' && id !== 'paper');
  const states = [...films, UI.NONE];                  // «Оригинал» stands where a film does

  for (const f of [null, 'zzz', ...states]) { const x = UI.filmOf(f); put('filmOf', [f], x && { id: x.id, name: x.name, short: x.short, code: x.code, group: x.group, type: x.type, iso: x.iso, paper: x.paper || null, papers: x.papers, defaults: x.defaults }); }
  for (const f of states) { put('cell', ['film', f, null], UI.fmt.cell('film', f)); put('code', ['film', f, null], UI.fmt.code('film', f)); put('read', ['film', f, null, true], UI.fmt.read('film', f)); }
  for (const id of UI.copy.ids()) { put('t', [id], UI.t(id)); put('max', [id], UI.copy.max(id)); put('paras', [id], UI.paras(id)); }
  put('t', ['no.such.id'], UI.t('no.such.id'));
  const vars = { n: 80, w: 1200, h: 1600, type: 'JPEG', name: 'Своя 2', NAME: 'ЗЕРНО', CODE: 'X', v: '+3', a: 1.5, b: null, step: '', short: 'Edge', place: 'Свет', min: '0', max: '9', iso: 800, group: 'Ч/Б', r: 0.5 };
  for (const id of UI.copy.ids()) put('tv', [id, vars], UI.t(id, vars));
  put('ids', [], UI.ids);
  put('catalogue', [], { films: FL.films.map(f => ({ id: f.id, name: f.name, short: f.short, code: f.code, group: f.group, type: f.type, iso: f.iso, paper: f.paper || null, papers: f.papers, defaults: f.defaults, label: f.label })),
    papers: FL.papers.map(p => ({ id: p.id, name: p.name, short: p.short, code: p.code, hardness: p.hardness, bw: p.bw, note: p.note })) });
  for (const n of ['reset', 'undo', 'redo', 'more', 'close', 'back', 'backspace', 'plus', 'minus', 'arrow', 'proba', 'keys-left', 'keys-right', 'keys-up', 'keys-down', 'notch', 'mark', 'none']) put('icon', [n], UI.icon(n));
  for (let n = 1; n <= 7; n++) for (let k = -1; k <= n; k++) put('curveGlyph', [k, n], UI.curveGlyph(k, n));

  for (const v of [0, -0.001, 0.004, 0.005, 0.0149, 0.015, 0.045, 1.005, 1.255, 2.675, -0.5, -1.5, 0.5, 1.5, 2.5, 99.5, 100, -100, 1234.567, 1e6, 0.30000000000000004, -2.999]) {
    for (const dec of [0, 1, 2]) for (const s of [false, true]) put('number', [v, dec, s], UI.fmt.number(v, dec, s));
  }
  for (let h = 0; h <= 8; h++) put('half', [h / 2], UI.fmt.half(h / 2));
  for (let v = -100; v <= 100; v += 1) put('grade', [v], [UI.grade.gradient(v), UI.grade.harman(v), UI.grade.half(v)]);
  for (let g = -8; g <= 24; g++) put('fromHarman', [g / 5], UI.grade.fromHarman(g / 5));
  put('seats', [], UI.grade.seats);
  put('formatStops', [], UI.formatStops);

  for (const f of [null, ...states]) {
    put('places', [f], UI.places(f));
    put('papersOf', [f], UI.papersOf(f).map(p => p.id));
    for (const id of UI.ids.controls) {
      put('control', [id, f], UI.control(id, f));
      put('defaultOf', [id, f], UI.defaultOf(id, f));
      put('neutralOf', [id, f], UI.neutralOf(id, f));
      put('range', [id, f], UI.fmt.range(id, f));
      put('name', [id, f], UI.fmt.name(id, f));
      put('label', [id, f], UI.label(id, f));
    }
  }
  put('control', ['nothing', null], UI.control('nothing', null));
  for (const id of UI.ids.controls) put('placeOf', [id], UI.placeOf(id));

  // one film of every group is enough where only the type matters; the defaults were compared above for all
  for (const f of [null, 'gold200', 'cs800t', 'velvia50', 'trix400']) {
    for (const p of FL.papers) { put('cell', ['paper', p.id, f], UI.fmt.cell('paper', p.id, f)); put('code', ['paper', p.id, f], UI.fmt.code('paper', p.id, f)); }
    for (const id of numeric) {
      const s = UI.scale(id, f), c = UI.control(id, f), values = [s.min, s.max, s.def, 0, 1];
      if (s.stops) s.stops.forEach(x => values.push(x.v));
      for (let k = 0; k < 24; k++) values.push(s.min + r() * (s.max - s.min));
      for (let k = 0; k < 10; k++) values.push(s.round(s.min + r() * (s.max - s.min), 'fine'));
      values.push(s.min - 1, s.max + 1);
      put('scale', [id, f], { id: s.id, kind: s.kind, min: s.min, max: s.max, def: s.def, length: s.length, coarse: s.coarse, fine: s.fine, named: s.named, stops: s.stops });
      for (const v of values) {
        put('cell', [id, v, f], UI.fmt.cell(id, v, f));
        put('code', [id, v, f], UI.fmt.code(id, v, f));
        for (const t of [true, false]) put('read', [id, v, f, t], UI.fmt.read(id, v, f, t));
        put('proba', [id, v, f], UI.probaSteps(id, v, f));
        put('tape', [id, f, v], [s.p(v), s.v(s.p(v) + 3), s.clamp(v), s.round(v, 'coarse'), s.round(v, 'fine'), s.snap(v),
          s.step(v, 1, 'coarse'), s.step(v, -1, 'coarse'), s.step(v, 1, 'fine'), s.step(v, -1, 'fine'), s.page(v, 1), s.page(v, -1)]);
      }
      put('ticks', [id, f, 'coarse', null, null], s.ticks('coarse'));
      put('ticks', [id, f, 'fine', null, null], s.ticks('fine'));
      for (let k = 0; k < 6; k++) {
        const a = s.min + r() * (s.max - s.min), b = a + r() * (s.max - s.min) / 5 - 0.01;
        put('ticks', [id, f, k % 2 ? 'fine' : 'coarse', a, b], s.ticks(k % 2 ? 'fine' : 'coarse', a, b));
      }
      if (!c) throw new Error(id);
    }
  }

  // recipe text, whole and damaged
  const texts = [null, '', '\n\n', 'Проявка · рецепт', 'просто слова', 'плёнка: Gold 200', 'ПЛЕНКА:   ~  kodak gold 200 ', 'пленка: gold-200', 'Плёнка: GOLD200', 'плёнка: Нет такой', 'плёнка:', 'плёнка: ~',
    'бумага: 2383', 'Бумага: vision-2383', 'бумага: Edge\r\nзерно: 35\rореол: 20\n\nКадр — в рецепт не входит', 'Свет — в рецепт не входит\nзерно: 36', 'зерно: 35 %', 'зерно: 350', 'зерно: -5', 'зерно: 35,6', 'зерно: abc', 'зерно:35:40', 'зерно : 12',
    'формат: 6x7', 'формат: 6х4.5', 'формат: 6 × 4,5', 'формат: 645', 'формат: 35 мм', 'формат: 35mm', 'формат: 35', 'формат: 110', 'формат: Полукадр', 'формат: ×0,87', 'формат: 9', 'формат: ×0,8 что-то',
    'градация: ~2½', 'градация: ½', 'градация: 0', 'градация: ~ 3 ½', 'градация: 2,2', 'градация: -1', 'градация: 5', 'градация: 1,5', 'контраст: −20', 'контраст: – 20', 'контраст: — 20', 'контраст: +20',
    'экспозиция: +1,00', 'тепло: 5\nфильтр: 5\nоттенок: 5', 'плотность: +0,50\nлампа: +0,30', 'лампа: 1', 'радиус: ×1,40', 'радиус: *0.71', 'радиус: x3', 'сила: 80\u202F%', 'сила: 80\u00A0%\u2009', 'пуш: 1.337', 'пуш: + 1', 'пуш: ++1', 'пуш: 1,2,3',
    'сила: ' + '9'.repeat(400), 'сила: .5', 'сила: 5.', 'сила: 1e2', '\uFEFFсила:\u30007', 'сила\t:\t40', 'constructor: 5', 'формат: constructor', 'формат: toString', '__proto__: 1', 'виньетка: ~≈5', 'виньетка: ≈5', 'насыщенность: 12\nнасыщенность: 13', 'зерно; 5', ': 5', 'свечение: 0x10'];
  texts.push('плёнка: Оригинал', 'Darkslide · рецепт\nПЛЕНКА: ~ оригинал\nзерно: 35', 'плёнка: Оригинал 200', 'плёнка: none');
  for (const text of texts) put('parse', [text], UI.recipe.parse(text));
  const words = ['плёнка', 'Пленка', 'СИЛА', 'пуш', 'насыщенность', 'бумага', 'плотность', 'лампа', 'контраст', 'градация', 'зерно', 'формат', 'ореол', 'радиус', 'свечение', 'виньетка', 'тепло', 'чушь', ''];
  const bits = ['+', '−', '-', '~', '×', 'x', ' ', '\u202F', '1', '20', '0,5', '3.25', '½', '%', 'EV', 'Edge', 'Tri-X', '2383', '6×7', ':', 'мм', '35'];
  for (let k = 0; k < 400; k++) {
    let text = '';
    for (let l = 1 + r.int(4); l > 0; l--) {
      text += r.pick(words) + (r() < 0.9 ? ':' : '') + (r() < 0.7 ? ' ' : '');
      for (let b = 1 + r.int(4); b > 0; b--) text += r.pick(bits);
      text += r.pick(['\n', '\r\n', '\n\n', '\r']);
    }
    put('parse', [text], UI.recipe.parse(text));
  }

  // the arithmetic of a frame: every film, random values, every film as the next one
  for (const id of states) {
    for (let k = 0; k < 4; k++) {
      const f = UI.frameNew(id);
      for (let m = k * 3; m > 0; m--) {
        const c = r.pick(numeric), s = UI.scale(c, id);
        UI.frameSet(f, c, s.min + r() * (s.max - s.min) * (r() < 0.1 ? 2 : 1));
      }
      if (k > 1) UI.frameSet(f, 'paper', r.pick(FL.papers).id);
      const to = k === 3 ? UI.NONE : r.pick(films), n = UI.frameWithFilm(f, to);
      put('frame', [f, to], {
        next: n, look: lookOf(UI.toEngine(n)), formula: UI.formula(n), text: UI.recipe.text(n), light: UI.recipe.lightLines(n), facts: UI.recipe.facts(n),
        back: UI.recipe.apply(f, UI.recipe.parse(UI.recipe.text(n)).patch),
        without: UI.ids.controls.map(c => UI.frameWithout(n, 'control', c)), places: UI.ids.places.map(p => UI.frameWithout(n, 'place', p))
      });
    }
  }
  const bad = [null, 5, 'x', [], {}, { film: 'nope' }, { film: 'gold200' }, { film: 'gold200', strength: 'a', light: 5, recipe: 'xx', touched: [], sel: 7 },
    { film: 'gold200', strength: 1e9, light: { exposure: -99, temp: 0.4, tint: null }, recipe: { grain: 50.6, print: -7, grainSize: 0, halation: 33 }, touched: { grain: true, halation: 1 }, paperHand: 'multigrade', ownId: 3 },
    { film: 'velvia50', paperHand: 'edge', sel: { place: 'print', control: 'density', last: { print: 'grade', texture: 'exposure', light: 'tint' }, faces: { grain: 'grainSize', halation: 'x' } } },
    { film: 'trix400', sel: { place: 'dev', control: 'chroma', last: { dev: 'chroma' } } }, { film: 'trix400', sel: { place: 'zzz', control: 'zzz' } },
    { film: 'cs800t', sel: { place: 'texture', control: 'halationRadius', faces: { halation: 'halation' } } }, { film: 'cs800t', sel: { place: 'texture', last: { texture: 'grainSize' } } },
    { film: 'none' }, { film: 'none', strength: 40, light: { exposure: 1 }, recipe: { grain: 50, vignette: 9 }, touched: { grain: true }, paperHand: 'edge', ownId: 3, sel: { place: 'print', control: 'density', last: { light: 'tint' }, faces: { grain: 'grainSize' } } }];
  for (const b of bad) put('frameNormal', [b], UI.frameNormal(b));

  // Every value of every scale, every position of a finger: hashes of fifty answers each (exact, not to 1e-9).
  for (const f of [null, 'gold200', 'cs800t', 'velvia50', 'trix400']) for (const id of numeric) put('sweep', [id, f], sweep(UI, id, f));

  // every film into every film, with touched values, some of them the next film's own
  for (const a of states) for (const b of states) {
    const f = UI.frameNew(a);
    for (const id of numeric) {
      const s = UI.scale(id, a), k = r();
      if (k < 0.3) UI.frameSet(f, id, UI.defaultOf(id, b));
      else if (k < 0.6) UI.frameSet(f, id, s.v(r() * 640));
      else if (k < 0.7) UI.frameSet(f, id, r.pick([s.min, s.max]));
    }
    if (r() < 0.6) UI.frameSet(f, 'paper', r.pick(FL.papers).id);
    const n = UI.frameWithFilm(f, b), back = UI.frameWithFilm(n, a);
    const all = x => [x, lookOf(UI.toEngine(x)), UI.formula(x), UI.recipe.text(x), UI.recipe.facts(x), UI.ids.controls.map(c => UI.frameModified(x, c)), UI.recipe.apply(f, UI.recipe.parse(UI.recipe.text(x)).patch)];
    put('pair', [f, b], [fnv(J(all(n))), fnv(J(all(back)))]);
  }

  // real recipe texts with a few characters spoiled
  const NASTY = ['', '', ' ', '\u00A0', '\u202F', '\u2009', '\u200B', '\u0085', '\u180E', '\uFEFF', '\u2028', '\t', '\n', '\r', ':', '::', '~', '\u2248', '\u00D7', 'x', 'X', '\u0445', '\u0425', '*', '+', '-', '\u2212', '\u2013', '\u2014', ',', '.', ',,', '0', '5', '\u0665', '\uFF15', '99999',
    '\u00BD', '\u00BC', '%', 'e5', 'E', '\u0401', '\u0451', '\u0415\u0308', '\u0130', '\u212A', '\u03A3', '\uD83D', '\uD83D\uDE00', '\u0000', '/', '$1', '{n}'];
  for (let k = 0; k < 700; k++) {
    const f = UI.frameNew(r.pick(films));
    for (let m = r.int(8); m > 0; m--) { const id = r.pick(numeric), s = UI.scale(id, f.film); UI.frameSet(f, id, s.v(r() * 640)); }
    if (r() < 0.5) UI.frameSet(f, 'paper', r.pick(FL.papers).id);
    let text = UI.recipe.text(f) + (r() < 0.3 ? '\n' + UI.recipe.lightLines(f).join('\n') : '');
    if (r() < 0.3) text = r() < 0.5 ? text.toUpperCase() : text.replace(/:/g, ' : ');
    for (let m = 1 + r.int(6); m > 0; m--) { const at = r.int(text.length + 1); text = text.slice(0, at) + r.pick(NASTY) + text.slice(at + r.int(3)); }
    put('parse', [text], UI.recipe.parse(text));
  }
  return P;
}
function sweep(UI, id, f) {
  const s = UI.scale(id, f), rows = [], out = [];
  const half = s.fine / 2;
  for (let k = Math.round(s.min / half) - 3; k <= Math.round(s.max / half) + 3; k++) {
    const v = k * half;
    rows.push([v, s.round(v, 'coarse'), s.round(v, 'fine'), s.snap(v), s.step(v, 1, 'coarse'), s.step(v, -1, 'coarse'), s.step(v, 1, 'fine'), s.step(v, -1, 'fine'), s.page(v, 1), s.page(v, -1),
      UI.probaSteps(id, v, f), UI.fmt.cell(id, v, f), UI.fmt.code(id, v, f), UI.fmt.read(id, v, f, true), UI.fmt.read(id, v, f, false)]);
  }
  for (let k = -20; k <= 1300; k++) { const v = s.v(k / 2); rows.push([s.round(v, 'coarse'), s.round(v, 'fine'), s.snap(v)]); }
  for (let i = 0; i < rows.length; i += 50) out.push(fnv(J(rows.slice(i, i + 50))));
  return out;
}
const lookOf = l => l && { film: l.film && l.film.id, paper: l.paper && l.paper.id, params: l.params, strength: l.strength };

// ==== Sequences ======================================================================================

class Session {
  constructor(name, { shake = false, scenes = SCENES, stored = null, hot = null, load = true } = {}) {
    this.FL = world(shake, scenes); this.UI = this.FL.ui; this.S = this.UI.state;
    this.seq = { name, shake, scenes, stored, hot, load, actions: [] };
    this.mem = stored; this.broken = false; this.clock = 100000; this.timers = []; this.log = []; this.tokens = []; this.last = {}; this.dumped = null;
    const me = this, S = this.S;
    S.env({
      storage: { getItem() { if (me.broken) throw new Error('closed'); return me.mem; }, setItem(k, v) { if (me.broken) throw new Error('closed'); if (k !== KEY) throw new Error(k); me.mem = v; } },
      now: () => me.clock,
      setTimeout(fn, ms) { const t = { fn, at: me.clock + ms }; me.timers.push(t); return t; },
      clearTimeout(t) { const i = me.timers.indexOf(t); if (i >= 0) me.timers.splice(i, 1); }
    });
    for (const type of ['frame', 'value', 'look', 'select', 'commit', 'history', 'strip', 'own', 'setting']) {
      this.UI.on(type, p => {
        const q = Object.assign({}, p);
        if (q.step) q.step = { label: q.step.label, sel: q.step.sel };
        if (q.source) q.source = { width: q.source.width, height: q.source.height };
        const h = S.history();
        me.log.push(J([type, q, h.i, h.steps.length, S.formula().text]));
      });
    }
    this.act('start', []);
    if (load) this.act('load', [hot]);
  }

  record() {
    const { S, UI } = this, r = {}, h = S.history(), f = S.frame;
    r.frame = J(f); r.frameId = S.frameId; r.lastDemo = S.lastDemo; r.frames = Object.keys(S.frames).join(' ');
    const formula = S.formula();
    r.formula = formula.text; r.parts = J(formula.parts);
    r.recipe = UI.recipe.text(f); r.light = UI.recipe.lightLines(f).join('\n'); r.facts = UI.recipe.facts(f).join('\n');
    for (const id of UI.ids.controls) {
      const rd = S.read(id);
      r['c.' + id] = [J(S.get(id)), S.cell(id), rd.num, rd.word, S.label(id), S.isModified(id), S.isTouched(id), S.shown(id)].join('|');
    }
    r.places = UI.ids.places.map(p => (S.placeModified(p) ? 1 : 0)).join('') + (S.anyModified() ? 1 : 0) + S.place().id;
    const look = lookOf(UI.toEngine(f));
    r.engine = J(look);
    r.hist = [h.i, h.steps.length, S.canUndo(), S.canRedo(), UI.stepText(h.steps[h.i])].join('|');
    r.steps = fnv(J(h.steps.map(s => ({ label: s.label, sel: s.sel, state: s.state }))));
    r.strip = J([S.strip(), S.applied(), S.onStrip()]);
    r.own = J(S.own()); r.photo = J(S.ownPhoto()); r.view = J(S.view()); r.settings = J(S.settings); r.ui = J(S.ui);
    r.stored = this.mem === null ? 'null' : this.mem;
    return r;
  }

  act(op, args) {
    this.log = [];
    const res = this.perform(op, args);
    const rec = this.record(), delta = {};
    rec.log = this.log.join('\n');
    for (const k of Object.keys(rec)) if (rec[k] !== this.last[k]) delta[k] = rec[k];
    this.last = rec;
    this.seq.actions.push([op, args, res === undefined ? null : plainOf(res), delta]);
    return res;
  }

  perform(op, args) {
    const { S, UI } = this;
    const step = s => s && { label: s.label, sel: s.sel };
    let a = args, res;
    switch (op) {
      case 'start': case 'note': res = null; break;
      case 'set': res = S.set(a[0], a[1], a[2]); break;
      case 'commit': case 'resetAll': res = step(S[op]()); break;
      case 'reset': case 'applyFilm': case 'setPaper': case 'applyOwn': case 'jump': res = step(S[op](a[0])); break;
      case 'resetPlace': res = step(S.resetPlace(a[0] === null ? undefined : a[0])); break;
      case 'undo': case 'redo': { const s = S[op](); res = s && [step(s), UI.partsText(UI.undoLine(op, s)), UI.undoLine(op, s)]; break; }
      case 'paste': { const p = S.paste(a[0]); res = { understood: p.understood, skipped: p.skipped, step: step(p.step) }; break; }
      case 'pasteOwnText': { const p = S.paste(UI.recipe.text(S.frame)); res = { understood: p.understood, skipped: p.skipped, step: step(p.step) }; break; }
      case 'cancel': case 'closeOwn': case 'flush': res = S[op](); break;
      case 'select': res = a[1] === null ? S.select(a[0]) : S.select(a[0], a[1]); break;
      case 'pick': case 'walk': case 'hintDone': case 'hintSeen': res = S[op](a[0]); break;
      // numbers JSON cannot carry come as text
      case 'setView': res = S.setView(a[0] && Object.fromEntries(Object.entries(a[0]).map(([k, v]) => [k, typeof v === 'string' ? Number(v) : v]))); break;
      // a listener that acts itself, once, on the next event of this type
      case 'hook': { const off = UI.on(a[0], () => { off(); const x = this.perform(a[1], a[2]); this.log.push(J(['hook', a[1], x === undefined ? null : x])); }); res = null; break; }
      case 'openFrame': res = S.openFrame(a[0], a[1] ? { base: {}, width: a[1][0], height: a[1][1] } : undefined); break;
      case 'toggleStrip': res = S.toggleStrip(a[0]); break;
      case 'saveOwn': res = S.saveOwn(); break;
      case 'deleteOwn': { const t = S.deleteOwn(a[0]); if (t) this.tokens.push(t); res = t; break; }
      case 'restoreOwn': res = S.restoreOwn(this.tokens[a[0]] || null); break;
      case 'setting': res = S.setting(a[0], a[1]); break;
      case 'lookFor': res = lookOf(S.lookFor(a[0])); break;
      case 'ui': S.ui.hidden = a[0]; S.ui.view = a[1]; res = null; break;
      case 'tick': res = this.tick(a[0]); break;
      case 'break': this.broken = a[0]; res = null; break;
      case 'store': this.mem = a[0]; res = null; break;
      case 'dump': this.dumped = J(S.dump()); res = fnv(this.dumped); break;
      case 'load': { const i = S.load(a[0]); res = { from: i.from, lostOwn: i.lostOwn, hidden: i.ui.hidden, view: i.ui.view }; break; }
      case 'loadDump': { const i = S.load(JSON.parse(this.dumped)); res = { from: i.from, lostOwn: i.lostOwn, hidden: i.ui.hidden, view: i.ui.view }; break; }
      default: throw new Error(op);
    }
    return res;
  }

  tick(ms) {
    this.clock += ms;
    for (;;) {
      const due = this.timers.filter(t => t.at <= this.clock).sort((x, y) => x.at - y.at)[0];
      if (!due) return null;
      this.timers.splice(this.timers.indexOf(due), 1);
      due.fn();
    }
  }
}

const sequences = [];
function session(name, options, body) { const s = new Session(name, options); body(s); sequences.push(s.seq); }
const run = (s, list) => list.forEach(([op, ...args]) => s.act(op, args));

// ---- scripted

session('before load nothing is written', { load: false, stored: '{"v":1}' }, s => run(s, [['set', 'grain', 50, false], ['tick', 1000], ['flush'], ['load', null], ['set', 'grain', 50, false], ['tick', 1000]]));

session('film change across all groups, touched values, papers', {}, s => {
  const films = ['gold200', 'velvia50', 'trix400', 'cs800t'];
  for (const a of films) for (const b of films) {
    if (a === b) continue;
    run(s, [['applyFilm', a], ['resetAll'], ['set', 'halation', 41, false], ['set', 'grainSize', 0.65, false], ['set', 'tint', 12, false], ['set', 'chroma', -9, false], ['set', 'density', 0.35, false],
      ['setPaper', a === 'trix400' ? 'multigrade' : 'crystal'], ['select', 'print', null], ['applyFilm', b], ['applyFilm', a], ['undo'], ['undo'], ['redo'], ['reset', 'halation'], ['reset', 'paper']]);
  }
});

session('gestures, runs and their ends', {}, s => run(s, [
  ['set', 'grain', 40, true], ['set', 'grain', 40.2, true], ['set', 'grain', 44, true], ['commit'], ['commit'], ['set', 'grain', 60, true], ['cancel'], ['cancel'],
  ['set', 'exposure', 1, true], ['set', 'temp', 5, true], ['commit'], ['set', 'exposure', 1.234, false], ['tick', 799], ['set', 'exposure', 1.5, false], ['tick', 800], ['set', 'exposure', 1.6, false],
  ['set', 'exposure', 1.5, false], ['set', 'exposure', 1.7, false], ['undo'], ['set', 'exposure', 1.7, false], ['set', 'exposure', 1.5, false], ['undo'], ['undo'], ['redo'],
  ['set', 'grain', 10, true], ['reset', 'grain'], ['reset', 'grain'], ['set', 'grain', 20, true], ['undo'], ['redo'], ['set', 'grain', 21, true], ['select', 'light', null], ['set', 'temp', 7, true], ['applyFilm', 'gold200'],
  ['setPaper', 'edge'], ['setPaper', 'crystal'], ['setPaper', 'v2383'], ['setPaper', 'edge'], ['setPaper', 'multigrade'], ['setPaper', null], ['set', 'paper', 'crystal', false], ['set', 'film', 'cs800t', false], ['set', 'film', 'zzz', false],
  ['set', 'nothing', 5, false], ['set', 'grain', null, false], ['set', 'grain', 'a', true], ['commit'], ['set', 'strength', 40, true], ['set', 'strength', 30, true], ['tick', 1000], ['commit'], ['tick', 1000],
  ['reset', 'nothing'], ['reset', 'film'], ['reset', 'strength'], ['resetPlace', 'zzz'], ['resetPlace', null], ['resetPlace', 'film'], ['resetPlace', 'print'], ['resetPlace', 'light'], ['resetPlace', 'texture'], ['resetPlace', 'dev'], ['resetAll'], ['resetAll']]));

session('a run ends with a journey through the history or another frame', {}, s => run(s, [
  ['set', 'exposure', 1, false], ['undo'], ['redo'], ['set', 'exposure', 1.5, false], ['set', 'exposure', 1.6, false], ['jump', 0], ['jump', 2], ['set', 'exposure', 1.7, false],
  ['openFrame', 'golden', null], ['openFrame', 'night', null], ['set', 'exposure', 1.8, false], ['openFrame', 'own', [10, 10]], ['closeOwn'], ['set', 'exposure', 1.9, false],
  ['setPaper', 'edge'], ['undo'], ['redo'], ['setPaper', 'crystal'], ['reset', 'exposure'], ['set', 'exposure', 1, false], ['set', 'grain', 50, true], ['commit'], ['set', 'grain', 51, false], ['set', 'grain', 52, false],
  ['set', 'exposure', 2, false], ['openFrame', 'own', [10, 10]], ['set', 'temp', 5, false], ['closeOwn'], ['set', 'exposure', 2.1, false],
  ['saveOwn'], ['deleteOwn', 1], ['set', 'bloom', 90, false], ['restoreOwn', 0], ['undo'], ['redo'], ['tick', 1000], ['set', 'tint', 5, false], ['set', 'tint', 9, true], ['flush'], ['cancel'], ['tick', 1000], ['flush']]));

session('selection', {}, s => {
  run(s, [['select', 'texture', null], ['select', 'film', null], ['select', 'texture', null], ['pick', 'grain'], ['pick', 'grain'], ['pick', 'halation'], ['pick', 'halation'], ['pick', 'halationRadius'], ['pick', 'grainSize'], ['pick', 'zzz'],
    ['select', 'zzz', null], ['select', 'dev', 'zzz'], ['select', 'print', null], ['select', 'print', 'grade'], ['applyFilm', 'velvia50'], ['select', 'dev', 'chroma'], ['applyFilm', 'trix400'], ['undo'], ['undo'], ['jump', 0], ['jump', 2], ['jump', 2], ['jump', 99], ['jump', -1]]);
  for (const f of ['cs800t', 'velvia50', 'trix400']) {
    s.act('applyFilm', [f]);
    for (const p of ['film', 'light', 'dev', 'print', 'texture']) { s.act('select', [p, null]); for (let i = 0; i < 6; i++) s.act('walk', [1]); for (let i = 0; i < 7; i++) s.act('walk', [-1]); }
  }
});

session('a hundred steps', {}, s => {
  for (let i = 0; i < 125; i++) { run(s, [['set', 'vignette', (i * 7) % 100 + 1, true], ['commit']]); }
  run(s, [['jump', 0], ['jump', 99], ['jump', 50], ['set', 'bloom', 77, false], ['undo'], ['redo'], ['redo']]);
  for (let i = 0; i < 52; i++) s.act('undo', []);
  run(s, [['tick', 500], ['dump'], ['loadDump'], ['redo'], ['undo']]);
});

session('own recipes and the strip', {}, s => run(s, [
  ['saveOwn'], ['toggleStrip', null], ['set', 'exposure', 1, false], ['set', 'grain', 50, false], ['toggleStrip', null], ['toggleStrip', null], ['undo'], ['saveOwn'], ['applyFilm', 'own:1'], ['applyFilm', 'trix400'], ['saveOwn'], ['applyOwn', 1], ['applyOwn', 9],
  ['toggleStrip', 'own:1'], ['toggleStrip', 'own:3'], ['toggleStrip', 'own:9'], ['toggleStrip', 'zzz'], ['toggleStrip', 'gold200'], ['openFrame', 'golden', null], ['deleteOwn', 1], ['deleteOwn', 1], ['undo'], ['redo'], ['applyFilm', 'gold200'], ['saveOwn'],
  ['undo'], ['undo'], ['restoreOwn', 0], ['deleteOwn', 1], ['restoreOwn', 0], ['restoreOwn', 0], ['openFrame', 'night', null], ['undo'], ['undo'], ['undo'], ['redo'], ['lookFor', 'own:1'], ['lookFor', 'own:7'], ['lookFor', 'trix400'], ['lookFor', 'own: 1'], ['lookFor', null], ['resetAll'], ['saveOwn'], ['set', 'temp', 20, false], ['resetAll'], ['tick', 400]]));

session('frames and the own photo', {}, s => run(s, [
  ['openFrame', 'own', null], ['openFrame', 'zzz', null], ['openFrame', 'golden', null], ['applyFilm', 'velvia50'], ['set', 'exposure', -1, false], ['setView', { zoom: 2, cx: 0.2, cy: 0.7 }], ['openFrame', 'own', [4000, 3000]], ['applyFilm', 'trix400'], ['set', 'grain', 5, true], ['openFrame', 'own', [100, 50]], ['set', 'temp', 9, false],
  ['openFrame', 'night', null], ['openFrame', 'own', null], ['tick', 500], ['dump'], ['set', 'temp', 11, true], ['closeOwn'], ['closeOwn'], ['openFrame', 'golden', null], ['openFrame', 'target', null], ['setView', null], ['loadDump'], ['openFrame', 'own', [10, 10]], ['openFrame', 'golden', null], ['closeOwn'], ['tick', 500]]));

// the own photo's state after a restart: taken up by the next photo opened, dropped by the first step written
session('an own photo and a restart', {}, s => {
  const own = [['openFrame', 'golden', null], ['applyFilm', 'cs800t'], ['saveOwn'], ['openFrame', 'own', [4000, 3000]], ['applyFilm', 'gold200'], ['set', 'exposure', 0.7, false], ['set', 'grain', 66, false], ['select', 'dev', null]];
  const ends = [
    [['flush'], ['load', null], ['openFrame', 'own', [40, 30]], ['undo']],
    [['tick', 500], ['load', null], ['set', 'temp', 5, false], ['openFrame', 'own', [40, 30]]],
    [['tick', 500], ['load', null], ['set', 'temp', 5, true], ['cancel'], ['openFrame', 'night', null], ['openFrame', 'own', null], ['tick', 500], ['load', null], ['select', 'print', null], ['toggleStrip', 'velvia50'], ['tick', 500], ['openFrame', 'own', [40, 30]], ['openFrame', 'own', [41, 31]]],
    [['dump'], ['loadDump'], ['dump'], ['loadDump'], ['openFrame', 'own', [40, 30]], ['closeOwn'], ['openFrame', 'own', [40, 30]]],
    [['applyFilm', 'own:1'], ['tick', 500], ['load', null], ['deleteOwn', 1], ['flush'], ['openFrame', 'own', [40, 30]], ['resetAll']],
    [['openFrame', 'golden', null], ['tick', 500], ['load', null], ['openFrame', 'own', [40, 30]]],
    [['closeOwn'], ['tick', 500], ['load', null], ['openFrame', 'own', [40, 30]]]];
  for (const e of ends) run(s, [...own, ...e]);
});

session('settings and hints', {}, s => run(s, [
  ['setting', 'ruler', 'needle'], ['setting', 'ruler', 'needle'], ['setting', 'ruler', 'x'], ['setting', 'click', true], ['setting', 'click', 1], ['setting', 'exportEdge', 2048], ['setting', 'exportEdge', 2000], ['setting', 'exportType', 'png'], ['setting', 'exportSeq', 4],
  ['setting', 'exportSeq', 4.5], ['setting', 'exportSeq', -1], ['setting', 'textScale', 1.15], ['setting', 'textScale', 1.2], ['setting', 'zzz', 1], ['setting', 'hints', { a: true, b: 1 }], ['setting', 'hints', { a: true }], ['setting', 'hints', null], ['hintDone', 'hold'], ['hintDone', 'hold'], ['hintSeen', 'hold'], ['hintSeen', 'zzz'],
  ['ui', true, 'films'], ['break', true], ['tick', 500], ['break', false], ['tick', 500], ['setting', 'check', true], ['flush'], ['dump'], ['ui', false, null], ['loadDump'], ['load', null]]));

const good = { film: 'gold200', paperHand: 'crystal', ownId: 2, strength: 80, light: { exposure: 1, temp: 0, tint: 0 }, recipe: { grain: 50, halation: 9, print: 0.5 }, touched: { grain: true }, sel: { place: 'print', control: 'grade' } };
const own2 = { id: 2, name: 'Своя 2', film: 'gold200', paperHand: 'crystal', strength: 80, recipe: { grain: 50, print: 0.5 }, touched: { grain: true } };
const damaged = ['', 'x', 'null', '5', '[]', '{}', '"v"', '{"v":2}', '{"v":"1"}', '{"v":null}', '{"v":1}', '{"v":1,}', '{"v":01}', '[1,2', '{"v":1e0,"frames":[]}',
  { v: 1, frame: 'night', frames: { night: good }, own: [own2], strip: ['own:2', 'own:02', 'own:x', 'own:', 'gold200', 'gold200', 5, 'zzz'], settings: { ruler: 'needle', textScale: 1.3, exportEdge: 5, hints: { a: true, b: 0 } } },
  { v: 1, frame: 'night', frames: { night: good }, own: [Object.assign({}, own2, { strength: 81 })] }, { v: 1, frame: 'golden', frames: { golden: { film: 'zzz' }, own: good, zzz: good } }, { v: 1, frame: 'zzz', frames: { target: good } }, { v: 1, frame: 'golden', frames: { target: good, night: good } },
  { v: 1, own: [null, 5, { id: 0, film: 'gold200' }, { id: 1.5, film: 'gold200' }, { id: 3, film: 'gold200', name: '' }, { id: 3, film: 'trix400' }, { id: 1, film: 'velvia50', name: 7 }, { id: 4 }], strip: {} , settings: 5 }, { v: 1, own: {}, strip: [], frames: 'night' },
  // an own photo was open when this was written
  { v: 1, frame: 'night', frames: { night: good }, own: [own2], ownOpen: true, ownLast: Object.assign({}, good, { strength: 80, recipe: own2.recipe }) }, { v: 1, frame: 'night', frames: { night: good }, ownOpen: true, ownLast: good }, { v: 1, frame: 'night', frames: { night: good }, ownOpen: true, ownLast: { film: 'zzz' } },
  { v: 1, frame: 'night', frames: { night: good }, ownOpen: true }, { v: 1, frame: 'night', frames: { night: good }, ownOpen: 1, ownLast: good }, { v: 1, ownLast: good }];
damaged.forEach((d, i) => session('stored data ' + i, { stored: typeof d === 'string' ? d : J(d) }, s => run(s, [['undo'], ['applyOwn', 2], ['set', 'grain', 61, false], ['tick', 500], ['load', null], ['resetAll'], ['flush']])));
damaged.filter(d => typeof d === 'object').forEach((d, i) => session('snapshot ' + i, { hot: { v: 1, store: d, lostOwn: i % 2 === 0, ui: { hidden: true, view: i % 3 ? 'more' : 5 } }, stored: i % 2 ? '{"v":3,"a":1}' : null }, s => run(s, [['undo'], ['set', 'grain', 61, false], ['tick', 500]])));

// histories of a snapshot, whole and damaged
session('snapshot histories', {}, s => {
  run(s, [['set', 'grain', 70, false], ['applyFilm', 'trix400'], ['set', 'grade', 29, false], ['saveOwn'], ['openFrame', 'golden', null], ['applyFilm', 'gold200'], ['setPaper', 'crystal'], ['undo'], ['ui', true, 'history'], ['dump']]);
  const base = s.dumped;
  const change = [h => h, h => { h.histories.night.i = 1; }, h => { h.histories.night.i = '3'; }, h => { h.histories.night.steps[1].label = {}; }, h => { h.histories.night.steps[1].label = { text: 7 }; }, h => { h.histories.night.steps[1].sel = null; }, h => { h.histories.night.steps[1].sel = {}; },
    h => { h.histories.night.steps[1].state.film = 'zzz'; }, h => { h.histories.night.steps[3].state.ownId = 8; }, h => { h.histories.night.steps[3].state.strength = 8; }, h => { h.histories.night.steps = []; }, h => { h.histories = 5; }, h => { h.v = 2; }, h => { delete h.store; }, h => { h.lostOwn = true; h.ui = null; },
    h => { const st = h.histories.night.steps; while (st.length < 140) st.unshift(st[0]); h.histories.night.i = 139; }];
  for (const c of change) {
    const h = JSON.parse(base); c(h);
    run(s, [['load', h], ['openFrame', 'night', null], ['undo'], ['undo'], ['undo'], ['redo'], ['jump', 0], ['redo'], ['redo'], ['redo']]);
  }
});
session('without a list of scenes', { scenes: null }, s => run(s, [['openFrame', 'any photo', null], ['set', 'grain', 3, false], ['tick', 500], ['load', null], ['openFrame', 'night', null], ['openFrame', '', null]]));

// «Оригинал»: no film. What changes it, what does not, and how it is stored.
session('the original', {}, s => {
  run(s, [['applyFilm', 'gold200'], ['setPaper', 'crystal'], ['set', 'grain', 61, false], ['set', 'temp', 12, false], ['set', 'strength', 70, false], ['saveOwn'], ['select', 'texture', 'grainSize'], ['set', 'exposure', 1, true],
    ['applyFilm', 'none'], ['applyFilm', 'none'], ['undo'], ['redo'], ['lookFor', 'none'], ['lookFor', { film: 'none' }], ['lookFor', 'own:1'], ['lookFor', 'gold200']]);
  const nothing = [];
  for (const id of s.UI.ids.controls) nothing.push(['set', id, id === 'film' ? 'none' : id === 'paper' ? 'edge' : 1, false], ['reset', id], ['pick', id]);
  for (const id of ['exposure', 'grain', 'strength']) nothing.push(['set', id, 1, true], ['commit'], ['cancel']);
  for (const p of s.UI.ids.places) nothing.push(['select', p, null], ['resetPlace', p]);
  run(s, [...nothing, ['select', 'film', 'strength'], ['select', 'film', 'film'], ['select', 'light', 'exposure'], ['walk', 1], ['walk', -1], ['setPaper', 'edge'], ['setPaper', null], ['resetPlace', null], ['resetAll'],
    ['saveOwn'], ['toggleStrip', null], ['toggleStrip', 'none'], ['toggleStrip', 'velvia50'], ['pasteOwnText'], ['paste', 'зерно: 35'], ['paste', 'плёнка: Оригинал\nзерно: 35'], ['tick', 1000],
    ['applyOwn', 1], ['applyFilm', 'none'], ['applyFilm', 'trix400'], ['paste', 'плёнка: Оригинал\nзерно: 35'], ['paste', 'плёнка: Gold 200\nзерно: 35'], ['undo'], ['undo'], ['undo'], ['undo'], ['redo'], ['set', 'film', 'none', false],
    ['tick', 1000], ['load', null], ['select', 'print', null], ['applyFilm', 'velvia50'], ['applyFilm', 'none'], ['dump'], ['loadDump'], ['undo'], ['redo'], ['jump', 0],
    ['openFrame', 'golden', null], ['undo'], ['applyFilm', 'cs800t'], ['set', 'push', 1, false], ['openFrame', 'own', [400, 300]], ['applyFilm', 'gold200'], ['set', 'exposure', 0.5, false], ['openFrame', 'own', [40, 30]], ['tick', 500],
    ['load', null], ['openFrame', 'own', [40, 30]], ['applyFilm', 'own:1'], ['applyFilm', 'none'], ['tick', 500], ['load', null], ['openFrame', 'own', [40, 30]], ['openFrame', 'golden', null], ['deleteOwn', 1], ['applyFilm', 'none'], ['restoreOwn', 0]]);
});
session('the original in stored data', { stored: J({ v: 1, frame: 'night', frames: { night: Object.assign({}, good, { film: 'none' }), golden: good }, own: [own2, { id: 5, name: 'Своя 5', film: 'none' }], strip: ['none', 'own:5', 'own:2', 'gold200'] }) }, s =>
  run(s, [['undo'], ['applyOwn', 5], ['applyOwn', 2], ['undo'], ['tick', 500], ['openFrame', 'golden', null], ['applyFilm', 'none'], ['tick', 500], ['load', null], ['dump'], ['loadDump'], ['undo']]));
session('«Сила» and a tap on the open place', {}, s => run(s, [
  ['select', 'film', null], ['select', 'film', null], ['select', 'film', 'strength'], ['select', 'film', null], ['select', 'film', null], ['pick', 'strength'], ['set', 'strength', 50, true], ['select', 'film', null], ['select', 'film', 'strength'],
  ['select', 'light', null], ['select', 'film', null], ['select', 'texture', 'grainSize'], ['select', 'texture', null], ['select', 'print', 'grade'], ['select', 'print', null]]));
// a frame opened for the first time has no film: the same work as above goes on after one is chosen
session('new frames, developed', {}, s => {
  for (const id of ['golden', 'target']) run(s, [['openFrame', id, null], ['applyFilm', 'velvia50'], ['setPaper', 'crystal'], ['set', 'exposure', -1, false], ['saveOwn'], ['openFrame', 'own', [40, 30]], ['applyFilm', 'own:1'], ['set', 'grain', 66, false],
    ['select', 'dev', null], ['openFrame', 'night', null], ['openFrame', 'own', null], ['undo'], ['tick', 500], ['dump'], ['load', null], ['openFrame', 'own', [40, 30]], ['undo'], ['loadDump'], ['undo'], ['redo'], ['closeOwn']]);
});

// ---- pseudo-random

for (let n = 0; n < RUNS; n++) {
  const r = rng(SEED + 1000 * n + 7);
  session('random ' + n, { shake: n % 4 === 3 }, s => {
    const { UI, S, FL } = s, films = FL.films.map(f => f.id), papers = FL.papers.map(p => p.id), controls = UI.ids.controls, numeric = controls.filter(c => c !== 'film' && c !== 'paper');
    // two films of each group come more often than the rest: undo and touched values meet the same defaults again
    const often = ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400', ...['neg', 'cine', 'slide', 'bw'].map(g => FL.films.filter(f => f.group === g).pop().id)];
    const value = id => {
      const sc = UI.scale(id, S.film()), k = r();
      if (k < 0.1) return sc.def;
      if (k < 0.2) return r.pick([sc.min, sc.max, sc.min - 1, sc.max + 1]);
      if (k < 0.35) return r.pick(UI.probaSteps(id, S.get(id), S.film()));
      if (k < 0.5) return sc.step(S.get(id), r.pick([-1, 1]), r.pick(['coarse', 'fine']));
      if (k < 0.6) return sc.snap(sc.v(r() * 640));
      if (k < 0.8) return sc.round(sc.v(r() * 640), 'coarse');
      return sc.v(r() * 640);
    };
    const here = () => { const c = S.place().controls.filter(x => x !== 'film' && x !== 'paper'); return r() < 0.6 && c.length ? r.pick(c) : r.pick(numeric); };
    const ACTIONS = [
      [14, () => { const id = here(); s.act('set', [id, value(id), false]); }],
      [6, () => { const id = here(); for (let k = 1 + r.int(4); k > 0; k--) { s.act('set', [id, value(id), false]); s.act('tick', [r.pick([10, 100, 300, 799, 800, 900])]); } }],
      [10, () => { const id = here(); for (let k = 1 + r.int(5); k > 0; k--) s.act('set', [id, value(id), true]); const e = r(); if (e < 0.6) s.act('commit', []); else if (e < 0.75) s.act('cancel', []); else if (e < 0.85) s.act('reset', [id]); }],
      [10, () => s.act('applyFilm', [r() < 0.08 ? UI.NONE : r() < 0.7 ? r.pick(often) : r.pick(films)])],
      [5, () => s.act('setPaper', [r.pick(papers)])],
      [6, () => s.act('reset', [r.pick(controls)])],
      [4, () => s.act('resetPlace', [r.pick([null, 'film', 'light', 'dev', 'print', 'texture'])])],
      [2, () => s.act('resetAll', [])],
      [14, () => { for (let k = 1 + r.int(4); k > 0; k--) s.act('undo', []); }],
      [9, () => { for (let k = 1 + r.int(3); k > 0; k--) s.act('redo', []); }],
      [3, () => s.act('jump', [r.int(S.history().steps.length + 1)])],
      [6, () => s.act('select', [r.pick(UI.ids.places), r() < 0.5 ? null : r.pick(controls)])],
      [6, () => s.act('pick', [r.pick(['grain', 'halation', 'bloom', 'exposure', 'density', 'paper', 'film'])])],
      [4, () => s.act('walk', [r.pick([-1, 1])])],
      [4, () => s.act('saveOwn', [])],
      [3, () => s.act('applyFilm', ['own:' + (1 + r.int(4))])],
      [2, () => s.act('deleteOwn', [1 + r.int(4)])],
      [2, () => s.act('restoreOwn', [r.int(3)])],
      [3, () => s.act('toggleStrip', [r.pick([null, 'own:1', 'own:2', UI.NONE, ...often])])],
      [3, () => s.act('lookFor', [r.pick(['own:1', 'own:2', UI.NONE, ...films])])],
      [3, () => { const o = UI.recipe.text(UI.frameWithFilm(S.frame, r.pick(films))).split('\n'); s.act('paste', [o.filter(() => r() < 0.6).join('\n')]); }],
      [1, () => s.act('pasteOwnText', [])],
      [3, () => s.act('openFrame', [r.pick([...SCENES, 'own']), null])],
      [1, () => s.act('openFrame', ['own', [100 + r.int(5000), 100 + r.int(5000)]])],
      [1, () => s.act('closeOwn', [])],
      [5, () => s.act('tick', [r.pick([50, 399, 400, 1000])])],
      [1, () => s.act('flush', [])],
      [1, () => s.act('load', [null])],
      [2, () => { s.act('dump', []); if (r() < 0.6) s.act('loadDump', []); }],
      [1, () => s.act('setting', r.pick([['ruler', 'needle'], ['click', true], ['exportEdge', 1280], ['textScale', 1.3]]))]
    ];
    const total = ACTIONS.reduce((n2, a) => n2 + a[0], 0);
    while (s.seq.actions.length < 200) { let k = r() * total; for (const [w, f] of ACTIONS) { k -= w; if (k < 0) { f(); break; } } }
  });
}

// ---- the second reading: what the sequences above were least likely to meet

session('views as a stage may send them', {}, s => {
  for (const v of [{ zoom: 0, cx: 0, cy: 1 }, { zoom: 'NaN', cx: 'NaN', cy: 0.2 }, { zoom: 3, cx: 'Infinity', cy: '-Infinity' }, { zoom: 'Infinity', cx: 0.5, cy: 0.5 }, { zoom: -1, cx: -4, cy: 9 }]) s.act('setView', [v]);
});

session('a run of steps: back to its start, across a save, at the limit of the history', {}, s => {
  run(s, [['set', 'exposure', 1, false], ['tick', 100], ['set', 'temp', 5, false], ['tick', 100], ['set', 'temp', 0, false], ['tick', 100], ['set', 'exposure', 1.5, false], ['undo'], ['redo'], ['set', 'exposure', 1.6, false], ['set', 'exposure', 1.5, false], ['set', 'exposure', 1.7, false], ['undo'],
    ['set', 'grain', 50, false], ['saveOwn'], ['set', 'grain', 51, false], ['set', 'grain', 50, false], ['undo'], ['redo'], ['deleteOwn', 1], ['undo'], ['redo'], ['saveOwn'], ['undo'], ['redo'], ['set', 'exposure', 0, false], ['applyFilm', 'own:1'], ['tick', -5000], ['set', 'exposure', 2, false], ['set', 'exposure', 2.5, false]]);
  for (let i = 0; i < 110; i++) run(s, [['set', i % 2 ? 'push' : 'vignette', i % 2 ? (i % 37) / 20 : i % 90 + 1, false], ['tick', i % 7 ? 100 : 900]]);
  run(s, [['set', 'bloom', 90, false], ['set', 'bloom', 91, false], ['undo'], ['set', 'bloom', 92, false], ['set', 'halation', 3, false], ['undo'], ['undo'], ['jump', 0], ['redo'], ['resetAll'], ['undo'], ['dump'], ['loadDump'], ['undo'], ['undo'], ['redo'], ['redo'], ['redo']]);
});

session('a hand-picked paper waits and comes back', {}, s => {
  const { FL } = s;
  for (const p of FL.papers.map(x => x.id)) for (const a of ['gold200', 'cs800t', 'velvia50', 'trix400']) {
    run(s, [['applyFilm', a], ['setPaper', p], ['applyFilm', 'trix400'], ['reset', 'paper'], ['undo'], ['resetPlace', 'print'], ['saveOwn'], ['applyFilm', 'gold200'], ['applyFilm', 'own:1'], ['pasteOwnText'], ['deleteOwn', 1], ['paste', 'бумага: ' + FL.paperById(p).name + '\nплёнка: Gold 200'], ['resetAll']]);
  }
});

session('recipes and the light', {}, s => run(s, [
  ['set', 'exposure', -1.25, false], ['set', 'temp', 30, false], ['set', 'tint', -7, false], ['set', 'grain', 12, false], ['saveOwn'], ['set', 'temp', 31, false], ['set', 'grain', 13, true], ['applyOwn', 1], ['undo'], ['cancel'], ['paste', 'экспозиция: +2,00\nтепло: +5'], ['paste', 'плёнка: Tri-X 400\nфильтр: +9\nградация: ~3'],
  ['applyOwn', 1], ['resetPlace', 'light'], ['resetAll'], ['undo'], ['undo'], ['openFrame', 'golden', null], ['applyOwn', 1], ['set', 'exposure', 0.5, true], ['saveOwn'], ['set', 'exposure', 0.6, true], ['deleteOwn', 1], ['commit'], ['undo'], ['undo'], ['restoreOwn', 0], ['redo'], ['openFrame', 'night', null], ['undo'], ['undo'], ['undo'], ['redo']]));

session('listeners that act', {}, s => {
  const inner = [['select', ['print', null]], ['set', ['halation', 12, false]], ['set', ['grain', 77, true]], ['commit', []], ['undo', []], ['redo', []], ['applyFilm', ['velvia50']], ['saveOwn', []], ['deleteOwn', [1]], ['openFrame', ['golden', null]], ['resetAll', []], ['flush', []], ['cancel', []]];
  const outer = [['set', 'exposure', 1.1, false], ['set', 'grain', 40, true], ['commit'], ['applyFilm', 'trix400'], ['undo'], ['redo'], ['set', 'bloom', 5, false], ['saveOwn'], ['openFrame', 'night', null], ['reset', 'grain'], ['paste', 'зерно: 9'], ['jump', 0]];
  for (const type of ['value', 'look', 'select', 'commit', 'history', 'frame', 'own']) for (const [op, args] of inner) {
    s.act('hook', [type, op, args]);
    run(s, outer.slice(s.seq.actions.length % 5));
  }
});

// labels, selections and pointers of a snapshot whose histories were damaged
session('steps with holes', {}, s => {
  run(s, [['set', 'grain', 70, false], ['set', 'temp', 12, false], ['applyFilm', 'trix400'], ['set', 'grade', 29, false], ['dump']]);
  const base = s.dumped, st = h => h.histories.night.steps;
  const change = [h => { delete st(h)[1].label.from; }, h => { delete st(h)[4].label.to; }, h => { st(h)[4].label.to = null; st(h)[4].label.from = '5'; }, h => { st(h)[1].label.from = true; st(h)[1].label.to = [3]; }, h => { st(h)[1].label.from = 'x'; st(h)[1].label.to = {}; }, h => { st(h)[2].label = []; },
    h => { st(h)[2].label = { text: null }; }, h => { st(h)[2].label = { text: '', id: 'zzz' }; }, h => { st(h)[2].label = { text: [1, null, [2, 'a']] }; }, h => { st(h)[2].label = { id: 'zzz' }; }, h => { st(h)[2].label = 'x'; }, h => { st(h)[3].sel = []; }, h => { st(h)[3].sel = { place: 'texture', control: 5 }; }, h => { st(h)[3].sel = { place: 'dev', control: 'chroma' }; }, h => { st(h)[2] = null; },
    h => { h.histories.night.i = 1.5; }, h => { h.histories.night.i = 3.5; }, h => { h.histories.night.i = 3.49; }, h => { h.histories.night.i = [4]; }, h => { h.histories.night.i = '0x4'; }, h => { h.histories.night.i = null; }, h => { h.histories.night.i = true; }, h => { h.histories.night.i = -0.2; }, h => { delete h.histories.night.i; },
    h => { h.histories.night.steps = { 0: st(h)[0], length: 1 }; }, h => { h.histories = [h.histories.night]; }, h => { h.histories.night.steps.push(5); }, h => { st(h)[4].state.recipe.grain = 70.4; }, h => { st(h)[4].state.touched = null; }, h => { st(h)[4].state.light.temp = '12'; }, h => { h.ui = { hidden: 1, view: '' }; }, h => { h.lostOwn = 1; }, h => { h.v = '1'; }, h => { h.v = true; }];
  for (const c of change) { const h = JSON.parse(base); c(h); run(s, [['load', h], ['undo'], ['undo'], ['undo'], ['redo'], ['jump', 0], ['redo'], ['redo'], ['redo'], ['redo'], ['dump']]); }
});

// Stored text spoiled character by character, and stored objects spoiled member by member. Three things are left out, where
// the JavaScript only stumbles over its own types: an object or a list in place of a film id, a list in place of a control id
// (['grain'] passes for 'grain'), and an own recipe's number of a history step that is not a whole number from 1 on.
const JUNK = [null, true, false, 0, 1, -1, 0.5, 1e9, -0.004, 33.335, 100, '', '5', 'grain', 'grainSize', 'trix400', 'none', 'crystal', 'own:1', 'own:0x2', 'own: 1 ', 'own:1e0', 'night', 'print', [], [7], [true, 5]];
function spoil(r, root) {
  const spots = [];
  const walk = (o, name) => { for (const k of Object.keys(o)) { spots.push([o, k, name + '.' + k]); if (o[k] && typeof o[k] === 'object') walk(o[k], name + '.' + k); } };
  walk(root, '');
  const [o, k] = r.pick(spots), e = r();
  if (e < 0.25) { if (Array.isArray(o)) o.splice(Number(k), 1); else delete o[k]; }
  else if (e < 0.85) o[k] = JSON.parse(J(r.pick(JUNK)));
  else { const [p, l] = r.pick(spots); const c = p[l]; o[k] = c === undefined ? null : JSON.parse(J(c)); }
  if (k === 'film' && o[k] && typeof o[k] === 'object') o[k] = null;
  if (k === 'ownId' && typeof o[k] === 'number') o[k] = Math.max(1, Math.round(o[k]));
}
function fuzzed(n, seed) {
  const r = rng(seed);
  session('spoiled data ' + n, {}, s => {
    const { S, UI, FL } = s, probe = new Session('probe').S;
    const films = FL.films.map(f => f.id);
    for (let i = 0; i < 5; i++) run(s, [['applyFilm', r.pick(films)], ['set', 'grain', r.int(100), false], ['set', 'density', r() * 2, false], ['setPaper', r.pick(FL.papers).id], ['saveOwn'], ['toggleStrip', null], ['openFrame', r.pick(SCENES), null]]);
    run(s, [['hintDone', 'hold'], ['setting', 'exportSeq', 12], ['tick', 500], ['dump']]);
    const text = s.mem, snap = s.dumped;
    const fair = d => { try { probe.load(d); return true; } catch (e) { return false; } };       // the JavaScript throws on an object in place of a film id
    for (let k = 0; k < 14; k++) {
      let t = text;
      for (let m = 1 + r.int(2); m > 0; m--) { const at = r.int(t.length); t = t.slice(0, at) + r.pick(['', '"', '{', '}', '[', ']', ',', ':', '0', '-', '.', 'e', '\\', '\\u0041', '\\uD800', ' ', '\n', '\t', '\u00A0', 'null', 'true', '9', '1e999']) + t.slice(at + r.int(2)); }
      run(s, [['store', t], ['load', null], ['set', 'vignette', 5 + k, false], ['tick', 500]]);
      const d = JSON.parse(text), h = JSON.parse(snap);
      for (let m = 1 + r.int(4); m > 0; m--) { spoil(r, d); spoil(r, h); }
      if (d && fair({ v: 1, store: d })) run(s, [['store', J(d)], ['load', null], ['undo'], ['applyOwn', 1 + r.int(3)], ['undo'], ['tick', 500]]);
      if (h && fair(h)) run(s, [['store', null], ['load', h], ['undo'], ['undo'], ['redo'], ['jump', r.int(12)], ['resetAll'], ['dump'], ['tick', 500]]);
    }
  });
}
for (let n = 0; n < Math.ceil(LONG / 2); n++) fuzzed(n, SEED + 500000 + 977 * n);

// Long runs: every film alike, values at the ends, on stops and seats and on the defaults of OTHER films, papers the film
// does not list, runs of steps cut off everywhere, listeners that act, snapshots taken and put back at any moment.
for (let n = 0; n < LONG; n++) {
  const r = rng(SEED + 700000 + 13 * n);
  session('long ' + n, { shake: n % 3 === 2 }, s => {
    const { UI, S, FL } = s, films = FL.films.map(f => f.id), papers = FL.papers.map(p => p.id), controls = UI.ids.controls, numeric = controls.filter(c => c !== 'film' && c !== 'paper');
    let few = films;                                   // three films for a while, so that undo meets them again
    const value = id => {
      const sc = UI.scale(id, S.film()), k = r();
      if (k < 0.3) return UI.defaultOf(id, r.pick(few));
      if (k < 0.45) return r.pick([sc.min, sc.max, sc.min - 1e6, sc.max + 0.004]);
      if (k < 0.6 && sc.stops) return r.pick(sc.stops).v + r.pick([0, 0, 0.004, -0.006]);
      if (k < 0.75) return S.get(id) + r.pick([-1, 1, 0.4, 0.5, -0.5]) * sc.fine;
      return sc.round(sc.v(r() * 640), r.pick(['coarse', 'fine']));
    };
    const one = () => {
      const id = r() < 0.5 ? r.pick(UI.ids.given) : r.pick(numeric);
      return r.pick([['set', [id, value(id), false]], ['set', [id, value(id), true]], ['applyFilm', [r() < 0.05 ? UI.NONE : r.pick(few)]], ['applyFilm', ['own:' + (1 + r.int(3))]], ['setPaper', [r.pick(papers)]], ['reset', [r.pick(controls)]], ['resetPlace', [r.pick(UI.ids.places)]],
        ['undo', []], ['undo', []], ['redo', []], ['redo', []], ['jump', [r.int(S.history().steps.length)]], ['select', [r.pick(UI.ids.places), r.pick([null, ...controls])]], ['pick', [r.pick(controls)]], ['walk', [r.pick([-1, 1])]],
        ['saveOwn', []], ['deleteOwn', [1 + r.int(3)]], ['restoreOwn', [r.int(4)]], ['toggleStrip', [r.pick([null, 'own:1', r.pick(films)])]], ['openFrame', [r.pick(SCENES), null]], ['commit', []], ['cancel', []]]);
    };
    while (s.seq.actions.length < LONG_STEPS) {
      const k = r();
      if (k < 0.02) few = [r.pick(films), r.pick(films), r.pick(films)];
      else if (k < 0.62) { const [op, args] = one(); s.act(op, args); }
      else if (k < 0.72) { const id = r.pick(numeric); for (let m = 2 + r.int(6); m > 0; m--) run(s, [['set', id, value(id), false], ['tick', r.pick([0, 200, 799, 801])]]); }
      else if (k < 0.78) { const [op, args] = one(); s.act('hook', [r.pick(['value', 'look', 'select', 'commit', 'history']), op, args]); }
      else if (k < 0.84) s.act('tick', [r.pick([0, 1, 399, 400, 5000])]);
      else if (k < 0.88) { const t = UI.recipe.text(UI.frameWithFilm(S.frame, r.pick(few))).split('\n'); s.act('paste', [t.filter(() => r() < 0.4).sort(() => r() - 0.5).join('\r\n')]); }
      else if (k < 0.91) { s.act('dump', []); if (r() < 0.7) s.act('loadDump', []); }
      else if (k < 0.92) run(s, [['flush'], ['load', null]]);
      else if (k < 0.94) s.act('openFrame', ['own', r() < 0.5 ? null : [r.int(9000), r.int(9000)]]);
      else if (k < 0.95) s.act('closeOwn', []);
      else if (k < 0.96) s.act('resetAll', []);
      else for (let m = 1 + r.int(12), op = r.pick(['undo', 'redo']); m > 0; m--) s.act(op, []);
    }
  });
}


const vectors = { seed: SEED, raw: RAW, pure: pure(), sequences };
const text = J(vectors);
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, zlib.gzipSync(text, { level: 9 }));
const actions = sequences.reduce((n, s) => n + s.actions.length, 0), pures = Object.values(vectors.pure).reduce((n, l) => n + l.length, 0);
console.log(`${path.basename(out)}: ${sequences.length} sequences, ${actions} actions; ${pures} calls of pure functions; ${(text.length / 1e6).toFixed(1)} MB of text, ${(fs.statSync(out).size / 1e6).toFixed(2)} MB packed`);
