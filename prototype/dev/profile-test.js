/*
 * Darkslide — dev/profile-test.js: checks of the shader for films from measured profiles, in a real browser.
 *
 *   node prototype/dev/profile-test.js [--baseline <prototype folder or JSON of its read-backs>] [--out <folder>] [--only <word>]
 *
 *   --baseline   another version of the mockup: every film that stays with the model 'hand' must come out of this one byte for
 *                byte as it does there. Without it this part is left out, and the run says so.
 *   --out        where the read-backs, the numbers, pictures and page logs go (default: a temporary folder)
 *   --only       runs the parts whose names contain the word
 *
 * It opens index.html with and without #model=profile through android/tools/drive.js (headless Chrome, no outside hosts).
 * What runs in the page is dev/profile-page.js and dev/readback.js.
 *
 * What the numbers are held against: the port of spektrafilm (dev/fixtures/port.json, see dev/spectral-test.js) and the chain
 * of tables in js/spectral.js, which is the same arithmetic in double precision.
 *
 * Prints PASS or FAIL for every check and a total; the exit code is 1 when a check fails.
 */
'use strict';

var childProcess = require('child_process'), fs = require('fs'), os = require('os'), path = require('path');
var ROOT = path.join(__dirname, '..', '..'), PROTOTYPE = path.join(ROOT, 'prototype'), FIXTURES = path.join(__dirname, 'fixtures');
require(path.join(PROTOTYPE, 'js/spectral-data.js'));
var S = require(path.join(PROTOTYPE, 'js/spectral.js')).spectral;
var difference = require('./colour-difference.js'), lab = difference.lab, de00 = difference.de00;
var FilmLab = globalThis.FilmLab;
require(path.join(PROTOTYPE, 'js/films.js'));

// ---------------------------------------------------------------------------
// Harness
// ---------------------------------------------------------------------------

function option(name) { var i = process.argv.indexOf('--' + name); return i < 0 ? null : process.argv[i + 1]; }
var OUT = path.resolve(option('out') || fs.mkdtempSync(path.join(os.tmpdir(), 'profile-test-'))), ONLY = option('only') || '';
fs.mkdirSync(OUT, { recursive: true });

var passed = 0, failed = 0, skipped = [];
function ok(name, cond, detail) {
  if (cond) passed++; else failed++;
  console.log((cond ? 'PASS  ' : 'FAIL  ') + name + (detail ? '  ' + detail : ''));
}
function part(name, run) {
  if (name.toLowerCase().indexOf(ONLY.toLowerCase()) < 0) { skipped.push(name); return; }
  console.log('\n' + name);
  try { run(); } catch (err) { ok(name + ': ran to its end', false, err.message); }
}
function save(name, value) { fs.writeFileSync(path.join(OUT, name), typeof value === 'string' ? value : JSON.stringify(value, null, 1)); }
function at(sorted, share) { return sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * share))]; }
function summary(list) {
  var s = list.slice().sort(function (a, b) { return a - b; });
  return { mean: s.reduce(function (a, b) { return a + b; }, 0) / s.length, p99: at(s, 0.99), max: s[s.length - 1] };
}
function show(d, digits) { return [d.mean, d.p99, d.max].map(function (v) { return v.toFixed(digits || 3); }).join(' / '); }
function apart(r) { return 'mean ' + r.mean.toFixed(4) + ', most ' + r.most + ', differing ' + (100 * r.differ).toFixed(3) + ' %'; }

/*
 * Loads index.html + hash of a prototype folder and evaluates the steps there one after another. Returns their values;
 * a step that throws in the page is an error here. The page log goes to the output folder.
 */
function page(name, hash, steps, root) {
  var work = fs.mkdtempSync(path.join(os.tmpdir(), 'profile-page-')), plan = path.join(work, 'plan.json');
  fs.writeFileSync(plan, JSON.stringify({
    root: root || PROTOTYPE, size: '320x704', dpr: 2, reducedMotion: true, outDir: work, flags: ['--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
    jobs: [{ name: name, path: 'index.html' + (hash || ''), steps: steps }]
  }));
  var run = childProcess.spawnSync('node', [path.join(ROOT, 'android/tools/drive.js'), plan], { encoding: 'utf8', maxBuffer: 1 << 29, timeout: 900000 });
  var log = run.stdout + run.stderr;
  fs.writeFileSync(path.join(OUT, 'page-' + name + '.txt'), log.split(work).join('<work>'));
  fs.rmSync(work, { recursive: true, force: true });
  var values = [], errors = [];
  log.split('\n').forEach(function (line) {
    if (line.indexOf('  eval> ') === 0) values.push(line.slice(8));
    else if (/EXCEPTION|STEP FAILED|^  console\.error|^  LOG error/.test(line)) errors.push(line.trim());
  });
  if (run.status !== 0 && !values.length) throw new Error('the page did not run: ' + log.slice(-500));
  return { values: values, errors: errors.filter(function (e) { return !/fonts\.googleapis\.com/.test(e); }), log: log };
}
function check(name, call, options) {
  var p = page(name, '#model=profile', [{ evalFile: path.join(__dirname, 'profile-page.js') }, { eval: 'profileCheck.' + call }], options && options.root);
  if (p.errors.length || p.values.length < 2) throw new Error((p.errors.join('; ') || 'no answer') + p.log.slice(-300));
  var answer = JSON.parse(p.values[1]);
  save(name + '.json', answer);
  return answer;
}
function noGlError(answer) { ok('no WebGL error', !answer.error, String(answer.error || 0)); }

// ---------------------------------------------------------------------------
// The port
// ---------------------------------------------------------------------------

var fixture = JSON.parse(fs.readFileSync(path.join(FIXTURES, 'port.json'), 'utf8')), data = fs.readFileSync(path.join(FIXTURES, fixture.data.file));
function port(look, colour, tap) {
  var o = ((look * fixture.shape[1] + colour) * fixture.shape[2] + fixture.taps.indexOf(tap)) * 12;
  return [data.readFloatLE(o), data.readFloatLE(o + 4), data.readFloatLE(o + 8)];
}
// pairs of the catalogue only: the fixture names profiles, and the page looks films up by them
var looks = fixture.looks.map(function (l, i) { return { index: i, id: l.id, film: l.film, paper: l.print || null }; });
var GATE = { mean: 0.25, p99: 0.6, max: 1.0 };

function againstPort(name, options, title) {
  var list = looks.map(function (l) { return { film: l.film, paper: l.paper }; });
  var r = check(name, 'colours(' + JSON.stringify(fixture.colours) + ', ' + JSON.stringify(list) + ', ' + JSON.stringify(Object.assign({ reference: true }, options)) + ', {})');
  noGlError(r);
  // light below 0.002 counts as 0.002; there two steps of the picture are 2 %
  ok('the picture of the colours holds them within 2 %', r.light < 0.02, 'largest relative error of a channel ' + r.light.toExponential(1));
  function none() { return { mean: 0, p99: 0, max: 0 }; }
  function inside(s) { return s.mean <= GATE.mean && s.p99 <= GATE.p99 && s.max <= GATE.max; }
  /*
   * Eight bits are coarse for this gate: the port's own answer, rounded to them, misses its 99 % on many looks. So one pixel
   * a colour is held against the port and printed beside that rounding alone; what decides is the mean of 256 pixels
   * with the engine's own dither, still read back at 8 bits, which tells a tenth of a code.
   */
  var kinds = { one: { title: 'one pixel a colour', worst: none(), in: 0 }, rounding: { title: "the port's answer rounded to 8 bits", worst: none(), in: 0 }, mean: { title: 'the mean of 256 dithered pixels', worst: none(), in: 0 } };
  var codesOne = [], codesMean = [], outside = [], ciede = [];
  function screen(v) { return S.decode(v / 255); }
  looks.forEach(function (l, n) {
    var d = { one: [], rounding: [], mean: [] }, one = r.looks[n].one, mean = r.looks[n].mean, chain = r.looks[n].chain;
    fixture.colours.forEach(function (rgb, k) {
      var answer = port(l.index, k, 'rgb_out'), exact = lab(answer.map(S.decode));
      d.one.push(de00(lab(one.slice(k * 3, k * 3 + 3).map(screen)), exact));
      d.mean.push(de00(lab(mean.slice(k * 3, k * 3 + 3).map(screen)), exact));
      d.rounding.push(de00(lab(answer.map(function (v) { return screen(Math.round(255 * v)); })), exact));
      for (var c = 0; c < 3; c++) {
        codesOne.push(Math.abs(one[k * 3 + c] - chain[k * 3 + c]));
        codesMean.push(Math.abs(mean[k * 3 + c] - chain[k * 3 + c]));
      }
    });
    var row = { look: l.id };
    Object.keys(kinds).forEach(function (kind) {
      var s = row[kind] = summary(d[kind]), k = kinds[kind];
      ['mean', 'p99', 'max'].forEach(function (key) { k.worst[key] = Math.max(k.worst[key], s[key]); });
      if (inside(s)) k.in++; else if (kind === 'mean') outside.push(l.id + ' ' + show(s));
    });
    ciede.push(row);
  });
  save(name + '-by-look.json', ciede);
  var worst = kinds.mean.worst;
  ok(title + ', ' + kinds.mean.title + ': ' + looks.length + ' looks within ' + show(GATE, 2) + ' (dE00 mean / 99 % / largest)', !outside.length,
    'worst of each ' + show(worst) + (outside.length ? '\n        outside: ' + outside.join('\n        outside: ') : ''));
  [kinds.one, kinds.rounding].forEach(function (k) { console.log('      ' + k.title + ': ' + k.in + ' of ' + looks.length + ' looks within the same, worst of each ' + show(k.worst)); });
  var a = summary(codesOne), b = summary(codesMean);
  ok('the shader against the chain of tables in JavaScript, codes, one pixel', a.max <= 1.01, 'mean / 99 % / largest ' + show(a) + ' (half a code is rounding)');
  ok('the same with the mean of 256 dithered pixels', b.p99 <= 0.25 && b.max <= 0.6, show(b));
  return { worst: worst, one: a, mean: b, filter: r.filter };
}

// ---------------------------------------------------------------------------
// The parts
// ---------------------------------------------------------------------------

part('Page', function () {
  ['', '#model=profile'].forEach(function (hash) {
    var p = page('load' + (hash ? '-profile' : ''), hash, [
      { eval: 'JSON.stringify(performance.getEntriesByType("resource").map(function (r) { return r.name.replace(/^https?:..[^\\/]*\\//, ""); }).filter(function (n) { return /^(js|css)\\//.test(n); }))' },
      { eval: 'JSON.stringify({ spectral: !!FilmLab.spectral, tables: FilmLab.ui.stage.engine.info().tables, marked: FilmLab.films.filter(function (f) { return "model" in f || "profile" in f; }).length, profile: FilmLab.films.filter(function (f) { return f.model === "profile"; }).map(function (f) { return f.id; }) })' }]);
    ok('index.html' + hash + ' loads without errors', p.errors.length === 0 && p.values.length === 2, p.errors.join('; '));
    var files = JSON.parse(p.values[0]), state = JSON.parse(p.values[1]), extra = files.filter(function (f) { return /spectral|profiles/.test(f); });
    if (!hash) ok('without the switch: no request for the profiles, no field in the catalogue, no table', !extra.length && !state.spectral && !state.marked && !state.tables);
    else ok('with it: the three files, films ' + state.profile.length, extra.length === 3 && state.spectral && state.profile.length === 15 && state.tables, state.profile.join(', '));
  });
});

part('Bytes of films that stay with the model hand', function () {
  var baseline = option('baseline');
  if (!baseline) { skipped.push('against another version (no --baseline)'); console.log('      no --baseline: left out'); return; }
  var read = { evalFile: path.join(__dirname, 'readback.js') };
  function all(name, hash, root) {
    var p = page(name, hash, [read], root);
    if (p.errors.length || !p.values.length) throw new Error(p.errors.join('; ') || 'no answer');
    save('readback-' + name + '.json', JSON.parse(p.values[0]));
    return JSON.parse(p.values[0]);
  }
  /*
   * Chrome does not paint a scene alike to the bit every time. Seen on a busy machine: about one painting of the night
   * scene in 600 differs in a pixel or two of one small spot, by one step as a rule and once by nine; the same canvas
   * uploaded twice never differed. The pictures made from such a painting differ without the engine's doing. So every
   * page also says what it was given, and pages that were given different scenes are loaded again. A difference
   * between pages with the same scenes is the engine's at once.
   */
  function isPainted(k) { return / painted \w+$/.test(k); }
  function pictures(r) { return Object.keys(r).filter(function (k) { return k !== 'renderer' && !isPainted(k); }); }
  var before, off, on, painted, moved, loads = 0;
  do {
    before = /\.json$/.test(baseline) ? JSON.parse(fs.readFileSync(baseline, 'utf8')) : all('baseline', '', path.resolve(baseline));
    off = all('off', '');
    on = all('on', '#model=profile');
    painted = Object.keys(off).filter(isPainted);
    // a file of read-backs made before the pages said this has nothing to hold them against
    moved = painted.filter(function (k) { return on[k] !== off[k] || (k in before && before[k] !== off[k]); });
    if (moved.length) console.log('      painted differently in one of the pages: ' + moved.join(', '));
  } while (moved.length && ++loads < 3);
  ok('the pages were given the same scenes: ' + painted.length + ' paintings', painted.length > 0 && moved.length === 0,
    moved.length ? 'three loads, never alike: ' + moved.join(', ') : loads ? 'at load ' + (loads + 1) : '');
  var hand = FilmLab.films.filter(function (f) { return ['trix400', 'hp5', 'tmax100', 'acros2', 'doublex'].indexOf(f.id) >= 0; }).map(function (f) { return f.id; });
  var names = pictures(before);
  var kept = names.filter(function (k) { return hand.indexOf(k.split(' ').pop().split('/')[0]) >= 0; });
  function wrong(a, list) { return list.filter(function (k) { return a[k] !== before[k]; }); }
  var w1 = wrong(off, names), w2 = wrong(on, kept), same = names.filter(function (k) { return kept.indexOf(k) < 0 && on[k] === before[k]; });
  ok('every film without the switch: ' + names.length + ' read-backs', w1.length === 0 && pictures(off).length === names.length, w1.length + ' differ ' + w1.slice(0, 5).join(', '));
  ok(hand.length + ' films that stay hand, with the switch: ' + kept.length + ' read-backs', w2.length === 0 && kept.length > 0, w2.length + ' differ ' + w2.slice(0, 5).join(', '));
  ok('and the switch does change every other film', same.length === 0, same.length + ' of ' + (names.length - kept.length) + ' unchanged ' + same.slice(0, 5).join(', '));
});

part('Shader against the port', function () { againstPort('port', {}, 'the published model'); });

part('Texture filter', function () {
  var own = JSON.parse(check('filter-own', 'noise()') && page('filter-info', '#model=profile', [{ eval: 'JSON.stringify(FilmLab.ui.stage.engine.info())' }]).values[0]);
  console.log('      this browser: ' + own.renderer + '  ' + JSON.stringify(own.tables.filter));
  var blind = check('filter-blind', 'blind()');
  ok('a measurement that fails shifts nothing', blind.shift === 0 && blind.flat.failed && blind.cube.failed, JSON.stringify(blind));
  ok('the filter was measured, flat and cube alike', own.tables.filter.steps === 256 && own.tables.filter.flat.cuts === own.tables.filter.cube.cuts);
  againstPort('filter-cut-shifted', { tableFilter: 'cut' }, 'a filter that cuts, shifted');
  // The three ways of reading beside each other. What the shift has to do is to make a filter that cuts read what one that
  // rounds reads; how far that is from the arithmetic in double precision is another matter, and the same for both.
  function read(name, tableFilter) {
    return [].concat.apply([], check(name, 'colours(' + JSON.stringify(fixture.colours) + ', ' + JSON.stringify(looks.map(function (l) { return { film: l.film, paper: l.paper }; })) + ', '
      + JSON.stringify({ reference: true, tableFilter: tableFilter }) + ', {})').looks.map(function (l) { return l.mean; }));
  }
  var rounds = read('filter-rounds'), shifted = read('filter-shifted', 'cut'), plain = read('filter-plain', 'cut, not shifted');
  function off(a) { return summary(a.map(function (v, i) { return Math.abs(v - rounds[i]); })); }
  var shiftedOff = off(shifted), plainOff = off(plain);
  if (own.tables.filter.cuts) console.log('      this GPU cuts itself: the comparison with a filter that rounds needs another one');
  else ok('a filter that cuts reads with the shift what this one, which rounds, reads', shiftedOff.mean < 0.2 * plainOff.mean,
    'codes, mean of 256 px, mean / 99 % / largest: ' + show(shiftedOff, 4) + ' with it, ' + show(plainOff, 4) + ' without');
});

part('Controls', function () {
  // looks that between them hold both kinds of film, both sizes of cube and the steepest papers
  var chosen = ['portra400/portra_endura', 'gold200/edge', 'v3_250d/v2383', 'superia400/crystal', 'ektar100/endura_premier', 'provia100f/view', 'velvia50/view', 'kodachrome64/view'].map(function (id) {
    return looks.filter(function (l) { return l.id === id; })[0];
  }), count = 0;
  function against(title, settings, limit) {
    var worst = { mean: 0, p99: 0, max: 0 }, where = '';
    settings.forEach(function (p) {
      var r = check('controls-' + count++, 'colours(' + JSON.stringify(fixture.colours) + ', ' + JSON.stringify(chosen.map(function (l) { return { film: l.film, paper: l.paper }; })) + ', {}, ' + JSON.stringify(p) + ')'), d = [];
      r.looks.forEach(function (l) { l.mean.forEach(function (v, k) { d.push(Math.abs(v - l.chain[k])); }); });
      var s = summary(d);
      if (s.max > worst.max) where = JSON.stringify(p);
      ['mean', 'p99', 'max'].forEach(function (key) { worst[key] = Math.max(worst[key], s[key]); });
    });
    ok('the shader against the chain of tables in JavaScript, codes, ' + chosen.length + ' looks, ' + settings.length + ' settings: ' + title, worst.p99 <= limit.p99 && worst.max <= limit.max, 'worst of each ' + show(worst) + ', the largest at ' + where);
  }
  against('one control at an end, or several on the way', [{ push: -2 }, { push: 2 }, { chroma: -1 }, { chroma: 1 }, { grade: -1 }, { grade: 1 }, { print: -2 }, { print: 2 },
    { push: 1.3, chroma: 0.6, grade: -0.5, print: 0.4 }, { push: -1.6, chroma: -0.7, grade: 0.8, print: -0.6 }], { p99: 0.4, max: 1 });
  // There the couplers and the grade make several times as much of the half floats that a texture filter hands out, most of
  // all in colours close to grey. A single colour may be two codes off.
  against('several controls at their ends', [{ push: 2, chroma: 1 }, { push: 2, chroma: 1, grade: 1, print: -2 }, { push: 2, chroma: 1, grade: 1, print: 2 }, { push: -2, chroma: 1, grade: -1, print: 2 }, { push: -2, chroma: -1, grade: 1, print: -2 }], { p99: 0.6, max: 2 });
});

part('Grey', function () {
  var r = check('grey', 'grey()'), off = 0, tint = 0, oneOff = 0, oneTint = 0, where = '';
  noGlError(r);
  r.rows.forEach(function (row) {
    var m = row[1], o = row[2], t = Math.max.apply(null, m) - Math.min.apply(null, m), d = Math.max.apply(null, m.map(function (v) { return Math.abs(v - 117.6); }));
    if (d > off || t > tint) where = row[0];
    off = Math.max(off, d);
    tint = Math.max(tint, t);
    oneTint = Math.max(oneTint, Math.max.apply(null, o) - Math.min.apply(null, o));
    oneOff = Math.max(oneOff, Math.max.apply(null, o.map(function (v) { return Math.abs(v - 117.6); })));
  });
  ok(r.rows.length + ' settings: push -2 to 2, saturation -100 to 100, within 1 code of 117.6 and between channels', off <= 1 && tint <= 1 && oneTint <= 1,
    'largest ' + off.toFixed(3) + ' from 117.6, ' + tint.toFixed(3) + ' between channels (mean of 256 px); one pixel ' + oneOff.toFixed(1) + ' and ' + oneTint + '; worst at ' + where);
});

part('Export and screen', function () {
  var films = ['portra400', 'ektar100', 'v3_250d', 'provia100f', 'cs800t', 'trix400'], r = check('sizes', 'sizes(' + JSON.stringify(films) + ')');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) { ok(k, r[k].most <= 1 && r[k].mean < 0.01, apart(r[k])); });
});

part('Export while other films are drawn', function () {
  var r = check('meanwhile', 'meanwhile(' + JSON.stringify(['portra400', 'provia100f', 'trix400']) + ')');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) { ok(k, r[k].differ === 0 && r[k].used <= 6, apart(r[k]) + '; ' + r[k].turns + ' other frames meanwhile, tables in use afterwards ' + r[k].used); });
});

part('The switch at run time', function () {
  var r = check('switched', 'switched(' + JSON.stringify(['portra400', 'cs800t', 'provia100f']) + ')');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) {
    ok('an export of ' + k + ' on the way, ends in the model it began with', r[k].differ === 0 && r[k].tiles > 1 && r[k].other > 1, apart(r[k]) + ' in ' + r[k].tiles + ' tiles; the other model is ' + r[k].other.toFixed(2) + ' codes away');
  });
  var k = check('kept', 'kept("portra400")');
  ok('the thumbnails of the page follow the switch, and back', k.off.mean > 1 && k.again.differ === 0, 'off: ' + apart(k.off) + '; on again: ' + apart(k.again));
});

part('Order of loading', function () {
  var r = check('order', 'order()');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) { ok('a film changed after a photo is loaded, ' + k, r[k].differ === 0, apart(r[k])); });
});

part('8-bit glow', function () {
  var films = ['portra400', 'ektar100', 'cs800t', 'provia100f', 'trix400'], r = check('glow', 'glow(' + JSON.stringify(films) + ')');
  noGlError(r);
  ok('the glow targets are 8-bit', r.format === 'rgba8', r.format);
  delete r.error;
  delete r.format;
  Object.keys(r).forEach(function (k) { ok(k + ' against half floats', r[k].mean < 0.5 && r[k].most <= 12, apart(r[k])); });
});

part('Five looks in one strip', function () {
  var films = ['portra400', 'trix400', 'provia100f', 'cs800t', 'hp5'], r = check('five', 'five(' + JSON.stringify(films) + ')');
  noGlError(r);
  fs.writeFileSync(path.join(OUT, 'five.png'), Buffer.from(r.png.split(',')[1], 'base64'));
  delete r.png;
  delete r.error;
  save('five.json', r);
  Object.keys(r).forEach(function (k) { ok(k + ' against the same drawn alone', r[k].differ === 0, apart(r[k])); });
});

part('Histogram, compare, strength, thumbnail', function () {
  var r = check('paths', 'paths(' + JSON.stringify(['portra400', 'provia100f', 'trix400']) + ')');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) { ok(k, / strength$/.test(k) ? r[k].most <= 1 : r[k].differ === 0 || r[k].most <= 1, apart(r[k])); });
});

part('Context loss', function () {
  var r = check('loss', 'loss()');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) {
    ok('lost and restored, ' + k, r[k].differ === 0 && /restored/.test(r[k].kinds.join()), apart(r[k]) + '; notices ' + r[k].kinds.join(', ') + '; export meanwhile: ' + r[k].exported);
    if (r[k].before) ok('its tables are uploaded again from memory', r[k].after && r[k].after.textures > 0, r[k].before.textures + ' textures before, ' + r[k].after.textures + ' after');
  });
});

part('Textures after many looks', function () {
  var r = check('textures', 'textures(200)');
  noGlError(r);
  var counts = r.counts.map(function (c) { return c.alive; }), last = r.counts[r.counts.length - 1];
  ok('200 changes of look: they stay few and level', Math.max.apply(null, counts) - Math.min.apply(null, counts.slice(1)) <= 24, 'alive at 50, 100, 150, 200: ' + counts.join(', ') + '; tables kept ' + last.tables.kept + ', in use ' + last.tables.used);
  ok('a film of the model hand lets go of the shown tables', r.hand.used === 0, 'in use ' + r.hand.used);
  ok('nothing is left after dispose', r.disposed === 0, r.disposed + ' textures');
});

part('Grain', function () {
  // The kernel of the shader once more, on the bytes of the noise: a quadratic B-spline over its exact deviation. Both octaves
  // must have the strength 1 at any place, or grain would grow and shrink with the zoom.
  var N = 512, bytes = require(path.join(PROTOTYPE, 'js/engine.js')) && globalThis.FilmLab.model.noiseBytes(), sums = [0, 0, 0], squares = [0, 0, 0], cross = 0, count = 200000, seed = 3;
  function random() { seed = Math.imul(seed, 1664525) + 1013904223 | 0; return (seed >>> 0) / 4294967296; }
  function weights(d) { return [0.5 * (0.5 - d) * (0.5 - d), 0.75 - d * d, 0.5 * (0.5 + d) * (0.5 + d)]; }
  for (var k = 0; k < count; k++) {
    var x = random() * N, y = random() * N, cx = Math.floor(x + 0.5), cy = Math.floor(y + 0.5), a = weights(x - cx), b = weights(y - cy), v = [0, 0, 0], va = 0, vb = 0;
    for (var i = 0; i < 3; i++) { va += a[i] * a[i]; vb += b[i] * b[i]; }
    for (var j = 0; j < 9; j++) {
      var o = (((cy + (j / 3 | 0) - 1 + N) % N) * N + (cx + j % 3 - 1 + N) % N) * 4, u = a[j % 3] * b[j / 3 | 0];
      for (var c = 0; c < 3; c++) v[c] += u * (bytes[o + c] / 255 - 0.5);
    }
    for (c = 0; c < 3; c++) { v[c] *= 3.4505963 / Math.sqrt(va * vb); sums[c] += v[c]; squares[c] += v[c] * v[c]; }
    cross += v[0] * v[1];
  }
  var rmsOf = squares.map(function (q, c) { return Math.sqrt(q / count - sums[c] / count * sums[c] / count); });
  ok('the noise has strength 1, mean 0 and three independent channels', rmsOf.every(function (v) { return Math.abs(v - 1) < 0.02; }) && sums.every(function (v) { return Math.abs(v / count) < 0.02; }) && Math.abs(cross / count) < 0.02,
    'rms ' + rmsOf.map(function (v) { return v.toFixed(4); }).join(', ') + ', mean ' + sums.map(function (v) { return (v / count).toFixed(4); }).join(', ') + ', red with green ' + (cross / count).toFixed(4));
  var films = ['portra400', 'ektar100', 'provia100f'], r = check('grain', 'grain(' + JSON.stringify(films) + ')');
  noGlError(r);
  films.forEach(function (id) {
    var rms = r[id].map(function (row) { return row[1]; }), most = Math.max.apply(null, rms), least = Math.min.apply(null, rms);
    ok('its strength does not depend on the size of the cells, ' + id, most / least < 1.05, 'codes on mid grey at 1, 0.7, 0.5, 0.37 cells a pixel: ' + rms.map(function (v) { return v.toFixed(3); }).join(', '));
  });
  var n = check('noise', 'noise()');
  console.log('      noise: first bytes ' + n.first.join(' ') + ', sha256 ' + n.sha256);
});

part('Strength of glow and grain', function () {
  var films = ['portra400', 'gold200', 'cs800t', 'provia100f'], r = check('stages', 'stages(' + JSON.stringify(films) + ')');
  noGlError(r);
  // Rounding to a code makes 0.25 in the mean and 0.5 at most; the glow is a mean over plain fields, which round all the same
  // way. The tables as the GPU reads them add up to 0.4. Strong grain adds a little more: it reaches the steep places of the
  // curves, and its noise is read by the texture filter with fractions in 256 steps, in the model without steps.
  [['glow', 'bloom and halation, half floats and 8 bits', 1], ['grain', 'grain, pixel by pixel, the camera too', 1.25]].forEach(function (kind) {
    var off = [], where = '', worst = 0, rows = r[kind[0]];
    rows.forEach(function (row) { row[1].forEach(function (v, c) { var d = Math.abs(v - row[2][c]); off.push(d); if (!(d <= worst)) { worst = d; where = row[0]; } }); });
    ok(kind[1] + ', against the same arithmetic in JavaScript, ' + rows.length + ' colours', rows.length > 0 && worst <= kind[2] && summary(off).mean <= 0.35,
      'codes, mean / 99 % / largest ' + show(summary(off)) + ', the largest at ' + where);
  });
  var b = check('blurs', 'blurs(' + JSON.stringify(['portra400', 'provia100f']) + ')');
  noGlError(b);
  delete b.error;
  Object.keys(b).forEach(function (k) {
    ok('halation reads the tight blur and bloom the wide one, ' + k, b[k].halation.mean > 0.05 && b[k].bloom.differ === 0 && b[k].veil > 0.05,
      'three times the radius moves the halation by ' + b[k].halation.mean.toFixed(3) + ' codes, the bloom by ' + b[k].bloom.mean.toFixed(3) + '; the bloom itself is ' + b[k].veil.toFixed(3));
  });
  var t = check('twins', 'twins("cs800t", "v3_500t")');
  noGlError(t);
  ok('CineStill 800T is Vision3 500T without the antihalation layer: the same without halation, redder with it', t.plain.differ === 0 && t.again === 0 && t.redder > 0.05,
    'without: ' + apart(t.plain) + '; with: ' + apart(t.halation) + ', red higher by ' + t.redder.toFixed(3) + ' codes in the mean');
});

part('Dither', function () {
  var r = check('dither', 'dither(' + JSON.stringify(['portra400', 'provia100f']) + ')');
  noGlError(r);
  delete r.error;
  Object.keys(r).forEach(function (k) {
    ok('one noise over the seams of an export in tiles, ' + k, r[k].every(function (v) { return v > -0.001; }), 'room left for the value under it, codes: ' + r[k].map(function (v) { return v.toExponential(1); }).join(', '));
  });
});

part('Boards', function () {
  var films = ['portra400', 'ektar100', 'gold200', 'v3_250d', 'provia100f', 'velvia50'], folder = path.join(OUT, 'boards');
  fs.mkdirSync(folder, { recursive: true });
  [['night', 2], ['golden', 1], ['target', 2]].forEach(function (s) {
    var r = check('board-' + s[0], 'board(' + JSON.stringify(s[0]) + ', ' + JSON.stringify(films) + ', ' + s[1] + ')');
    fs.writeFileSync(path.join(folder, s[0] + '.png'), Buffer.from(r.png.split(',')[1], 'base64'));
    fs.rmSync(path.join(OUT, 'board-' + s[0] + '.json'));
    ok(s[0] + '.png', !r.error, films.length + ' films, pictures of ' + r.cell.join(' x ') + ' px');
  });
});

part('Cost', function () {
  var r = check('times', 'times()');
  Object.keys(r).forEach(function (k) { console.log('      ' + k + ': ' + r[k] + ' ms'); });
});

console.log('\n' + (failed ? 'FAILED' : 'PASSED') + ': ' + passed + ' of ' + (passed + failed) + ' checks passed' + (skipped.length ? '; left out: ' + skipped.join(', ') : '') + '; output in ' + OUT);
process.exit(failed ? 1 : 0);
