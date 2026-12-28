/*
 * «Проявка» — dev/model-test.js: checks of the model (js/copy.js, js/controls.js, js/recipe.js,
 * js/state.js) against values and texts written out here.
 *
 *   node dev/model-test.js            the checks, on the catalogue as it stands
 *   node dev/model-test.js --shake    the same checks on a catalogue whose film defaults were
 *                                     shifted: proof that no check hangs on the tuning of a film
 *
 * Loads engine.js, films.js and the four model files in Node (no DOM), prints PASS or FAIL for
 * every check and a total; the exit code is 1 when a check fails.
 *
 * The films' own numbers may be tuned at any time. So nothing below writes a film's own grain,
 * halo or glow as a number: D(id, film) is the film's default, off(id, film, d) a legal value d
 * away from it. Where a text is compared character for character, the frame it describes is built
 * value by value.
 *
 * Texts are typed and compared with ordinary spaces. plain() turns the
 * no-break spaces of the deck (U+00A0, U+202F) into ordinary ones; the typography itself is
 * checked on its own in the section «Typography».
 */
'use strict';

var path = require('path');
var JS = path.join(__dirname, '..', 'js');
var SHAKE = process.argv.indexOf('--shake') >= 0;
['engine.js', 'films.js'].forEach(function (name) { require(path.join(JS, name)); });
if (SHAKE) {
  // other, still legal, defaults for every film (in memory only)
  globalThis.FilmLab.films.forEach(function (f, i) {
    var d = f.defaults;
    d.grain = Math.round((d.grain > 0.8 ? d.grain - 0.13 : d.grain + 0.07 + 0.01 * (i % 3)) * 100) / 100;
    d.halation = Math.round((d.halation > 0.8 ? d.halation - 0.17 : d.halation + 0.11) * 100) / 100;
    d.bloom = Math.round((d.bloom + 0.09) * 100) / 100;
    d.halationRadius = Math.round(Math.min(2, d.halationRadius * 1.15) * 100) / 100;
  });
}
['copy.js', 'controls.js', 'recipe.js', 'state.js'].forEach(function (name) { require(path.join(JS, name)); });

var FilmLab = globalThis.FilmLab;
var UI = FilmLab.ui;
var S = UI.state;

var THIN = '\u202F', NBSP = '\u00A0', MINUS = '\u2212';

// ---------------------------------------------------------------------------
// Harness
// ---------------------------------------------------------------------------

var passed = 0, failed = 0, section = '';

function ok(name, cond, detail) {
  if (cond) { passed++; console.log('PASS  ' + section + name); }
  else { failed++; console.log('FAIL  ' + section + name + (detail ? '  — ' + detail : '')); }
}
function eq(name, got, want) {
  var a = JSON.stringify(got), b = JSON.stringify(want);
  ok(name, a === b, 'got ' + a + ', want ' + b);
}
function near(name, got, want, tolerance) {
  ok(name, Math.abs(got - want) <= (tolerance === undefined ? 1e-6 : tolerance), 'got ' + got + ', want ' + want);
}
function group(title) { section = title + ': '; }
function plain(s) { return String(s).replace(/[\u00A0\u202F]/g, ' '); }
function film(id) { return FilmLab.filmById(id); }
function D(id, f) { return UI.defaultOf(id, f); }
// a legal value of the control, d away from the film's default (the other way where the scale ends)
function off(id, f, d) {
  var c = UI.control(id, f), v = D(id, f) + d;
  if (v > c.max || v < c.min) v = D(id, f) - d;
  return Math.round(v * 100) / 100;
}
function rd(id, v, f, touched) {
  var r = UI.fmt.read(id, v, f, touched);
  return plain(r.num + (r.word ? ' ' + r.word : ''));
}

// A storage and a clock the tests own.
var mem = {}, clock = 100000, timers = [], storageBroken = false, writes = 0;
var fakeStorage = {
  getItem: function (k) { if (storageBroken) throw new Error('storage is closed'); return Object.prototype.hasOwnProperty.call(mem, k) ? mem[k] : null; },
  setItem: function (k, v) { if (storageBroken) throw new Error('storage is closed'); writes++; mem[k] = String(v); }
};
S.env({
  storage: fakeStorage,
  now: function () { return clock; },
  setTimeout: function (fn, ms) { var t = { fn: fn, at: clock + ms }; timers.push(t); return t; },
  clearTimeout: function (t) { var i = timers.indexOf(t); if (i >= 0) timers.splice(i, 1); }
});
function tick(ms) {
  clock += ms;
  var again = true;
  while (again) {
    again = false;
    timers.slice().sort(function (a, b) { return a.at - b.at; }).some(function (t) {
      if (t.at > clock || timers.indexOf(t) < 0) return false;
      timers.splice(timers.indexOf(t), 1);
      t.fn();
      again = true;
      return true;
    });
  }
}
function fresh(stored) {
  mem = {};
  if (stored !== undefined) mem['proyavka.v1'] = typeof stored === 'string' ? stored : JSON.stringify(stored);
  timers = [];
  storageBroken = false;
  return S.load({});
}
// The frame as the first draft of the page opened and stored it: the grain set by hand, «Зерно» selected.
// A store of that draft keeps what it holds; the checks that need a touched value begin here.
function draft() {
  return fresh({ v: 1, frame: 'night', strip: ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400'], own: [], settings: {},
    frames: { night: { film: 'cs800t', paperHand: null, ownId: null, strength: 100, light: { exposure: 0.3, temp: 0, tint: 0 },
      recipe: { grain: G }, touched: { grain: true }, sel: { place: 'texture', control: 'grain' } } } });
}
var events = [];
['frame', 'value', 'look', 'select', 'commit', 'history', 'strip', 'own', 'setting'].forEach(function (type) {
  UI.on(type, function (p) { events.push({ type: type, p: p }); });
});
function types() { return events.map(function (e) { return e.type; }).join(' '); }

var cs = film('cs800t'), portra = film('portra400'), gold = film('gold200'), velvia = film('velvia50'), trix = film('trix400');
var G0 = D('grain', cs);                 // CineStill's own grain
var G = G0 + 4;                          // a grain set by hand: that of the frame in draft() below
var H0 = D('halation', cs);              // its own halo
var H1 = off('halation', cs, -20);       // a halo the user chose
var OPEN = 'CINESTILL 800T (ЭКСП +0,30) › 2383';      // the formula of the opening state
// two values no film has as a default: where a check needs a value that stays touched on every film
var FAR_GRAIN = 97, FAR_HALO = 3;

// ---------------------------------------------------------------------------
group('Catalogue');
// ---------------------------------------------------------------------------

ok('twenty films and seven papers are loaded', FilmLab.films.length === 20 && FilmLab.papers.length === 7);
ok('the films the tests name exist', !!(cs && portra && gold && velvia && trix));
ok('every file added only FilmLab.ui', Object.keys(globalThis).indexOf('UI') < 0 && typeof FilmLab.ui === 'object');
ok('the values these checks call far are no film\'s default', FilmLab.films.every(function (f) { return D('grain', f) !== FAR_GRAIN && D('halation', f) !== FAR_HALO; }) && G <= 99 && G !== G0);

// ---------------------------------------------------------------------------
group('Readouts');
// ---------------------------------------------------------------------------

eq('«Сила» 80', rd('strength', 80, cs), '80 %');
eq('«Экспозиция» +0,30', rd('exposure', 0.3, cs), '+0,30 EV');
eq('«Экспозиция» 0', rd('exposure', 0, cs), '0 EV');
eq('«Тепло» +12', rd('temp', 12, cs), '+12 теплее');
eq('«Тепло» −8', rd('temp', -8, cs), '−8 холоднее');
eq('«Фильтр» +20 (b/w)', rd('temp', 20, trix), '+20 жёлтый');
eq('«Фильтр» −20 (b/w)', rd('temp', -20, trix), '−20 синий');
eq('«Оттенок» +5', rd('tint', 5, cs), '+5 пурпурнее');
eq('«Оттенок» −5', rd('tint', -5, cs), '−5 зеленее');
eq('«Пуш» +1,00', rd('push', 1, cs), '+1,00 пуш');
eq('«Пуш» −0,50', rd('push', -0.5, cs), '−0,50 пулл');
eq('«Пуш» 0', rd('push', 0, cs), '0 норма');
eq('«Насыщенность» +10', rd('chroma', 10, cs), '+10 гуще');
eq('«Насыщенность» −10', rd('chroma', -10, cs), '−10 бледнее');
eq('«Бумага» shows the paper\'s short name', rd('paper', 'v2383', cs), 'Vision 2383');
eq('«Плотность» +0,30', rd('density', 0.3, cs), '+0,30 плотнее');
eq('«Плотность» −0,30', rd('density', -0.3, cs), '−0,30 светлее');
eq('«Контраст» +15', rd('grade', 15, cs), '+15 жёстче');
eq('«Контраст» −15', rd('grade', -15, cs), '−15 мягче');
eq('«Градация» 2½ (b/w)', rd('grade', 29, trix), '2½ нормальная');
eq('«Градация» at its default reads 2 нормальная', rd('grade', 0, trix), '2 нормальная');
eq('«Лампа» +0,30', rd('lamp', 0.3, velvia), '+0,30 ярче');
eq('«Лампа» −0,30', rd('lamp', -0.3, velvia), '−0,30 тусклее');
eq('«Зерно» 35', rd('grain', 35, cs, true), '35');
eq('«Зерно» untouched', rd('grain', 31, cs, false), '31 как у плёнки');
eq('«Формат» on a stop', rd('grainSize', 1, cs, true), '35 мм');
eq('«Формат» between stops', rd('grainSize', 1.2, cs, true), '×1,20');
eq('«Ореол» 60', rd('halation', 60, cs, true), '60');
eq('«Ореол» untouched', rd('halation', 80, cs, false), '80 как у плёнки');
eq('«Радиус» ×1,20', rd('halationRadius', 1.2, cs, true), '×1,20');
eq('«Радиус» untouched', rd('halationRadius', 1.4, cs, false), '×1,40 как у плёнки');
eq('«Свечение» 22', rd('bloom', 22, cs, true), '22');
eq('«Свечение» untouched', rd('bloom', 18, cs, false), '18 как у плёнки');
eq('«Виньетка» 20', rd('vignette', 20, cs), '20');
eq('no word without the touched flag', UI.fmt.read('grain', 31, cs).word, '');
eq('zero of a signed scale has no sign and no word', UI.fmt.read('temp', 0, cs), { num: '0', word: '' });
eq('zero density', rd('density', 0, cs), '0');
eq('the readout keeps the unit in the number part', UI.fmt.read('exposure', 0.3, cs), { num: '+0,30' + THIN + 'EV', word: '' });
eq('the percent sign stands after U+202F', UI.fmt.read('strength', 80, cs).num, '80' + THIN + '%');

group('Cells');
eq('«+0,30»', UI.fmt.cell('exposure', 0.3, cs), '+0,30');
eq('«80 %»', plain(UI.fmt.cell('strength', 80, cs)), '80 %');
eq('«2½»', UI.fmt.cell('grade', 29, trix), '2½');
eq('«35 мм»', plain(UI.fmt.cell('grainSize', 1, cs)), '35 мм');
eq('«×1,40»', UI.fmt.cell('halationRadius', 1.4, cs), '×1,40');
eq('the cell «Бумага» shows the short name', UI.fmt.cell('paper', 'portra_endura', cs), 'Endura');
eq('the cell «Плёнка» shows the film\'s short name', UI.fmt.cell('film', 'cs800t', cs), 'CS 800T');
eq('zero reads «0»', [UI.fmt.cell('exposure', 0, cs), UI.fmt.cell('push', 0, cs), UI.fmt.cell('temp', 0, cs), UI.fmt.cell('grain', 0, cs)], ['0', '0', '0', '0']);
eq('negative zero reads «0»', UI.fmt.cell('density', -0, cs), '0');
eq('positive values of signed scales carry «+»', [UI.fmt.cell('push', 2, cs), UI.fmt.cell('chroma', 100, cs), UI.fmt.cell('lamp', 0.05, velvia)], ['+2,00', '+100', '+0,05']);
eq('one-sided scales carry no sign', [UI.fmt.cell('grain', 35, cs), UI.fmt.cell('vignette', 100, cs)], ['35', '100']);

group('Codes and names');
eq('«ЭКСП» for «Экспозиция»', UI.fmt.code('exposure', 0.3, cs), 'ЭКСП +0,30');
eq('«СИЛА 80» without the percent sign', UI.fmt.code('strength', 80, cs), 'СИЛА 80');
eq('«ФИЛЬТР +20» for b/w', UI.fmt.code('temp', 20, trix), 'ФИЛЬТР +20');
eq('«ТЕПЛО +12»', UI.fmt.code('temp', 12, cs), 'ТЕПЛО +12');
eq('«ФОРМАТ 6×7»', UI.fmt.code('grainSize', 0.5, cs), 'ФОРМАТ 6×7');
eq('«РАДИУС ×1,20»', UI.fmt.code('halationRadius', 1.2, cs), 'РАДИУС ×1,20');
eq('paper and film codes', [UI.fmt.code('paper', 'v2383', cs), UI.fmt.code('film', 'cs800t', cs)], ['2383', 'CINESTILL 800T']);
eq('names for tags', [UI.fmt.name('grain', cs), UI.fmt.name('exposure', cs), UI.fmt.name('temp', trix), UI.fmt.name('grade', trix), UI.fmt.name('grade', cs), UI.fmt.name('lamp', velvia)],
  ['ЗЕРНО', 'ЭКСП', 'ФИЛЬТР', 'ГРАДАЦИЯ', 'КОНТРАСТ', 'ЛАМПА']);
eq('tags', [UI.t('tag.without', { NAME: UI.fmt.name('grain', cs) }), UI.t('tag.proba', { CODE: gold.code }), UI.t('tag.was')], ['БЕЗ: ЗЕРНО', 'ПРОБА: GOLD 200', 'БЫЛО']);
eq('labels follow the film type', [UI.label('temp', cs), UI.label('temp', trix), UI.label('grade', cs), UI.label('grade', trix), UI.label('density', cs), UI.label('lamp', velvia)],
  ['Тепло', 'Фильтр', 'Контраст', 'Градация', 'Плотность', 'Лампа']);
eq('scale ends as text', [UI.fmt.range('exposure', cs), UI.fmt.range('temp', cs), UI.fmt.range('grain', cs), UI.fmt.range('halationRadius', cs)],
  [{ min: '−3', max: '+3' }, { min: '−100', max: '+100' }, { min: '0', max: '100' }, { min: '×0,50', max: '×2,00' }]);
eq('the limit note', UI.t('limit', { v: UI.fmt.range('exposure', cs).max }), 'Предел: +3');
eq('the keypad range', UI.t('kp.range', UI.fmt.range('exposure', cs)), 'от −3 до +3');

// ---------------------------------------------------------------------------
group('«Формат»');
// ---------------------------------------------------------------------------

eq('the five stops and their names', UI.formatStops.map(function (s) { return [s.v, plain(UI.t(s.name))]; }),
  [[0.5, '6×7'], [0.65, '6×4,5'], [1, '35 мм'], [1.4, 'полукадр'], [2, '110']]);
eq('a name within 0,005 of a stop', [UI.fmt.cell('grainSize', 0.5, cs), UI.fmt.cell('grainSize', 0.65, cs), plain(UI.fmt.cell('grainSize', 1.004, cs)), UI.fmt.cell('grainSize', 1.4, cs), UI.fmt.cell('grainSize', 2, cs)],
  ['6×7', '6×4,5', '35 мм', 'полукадр', '110']);
eq('a factor away from a stop', [UI.fmt.cell('grainSize', 0.66, cs), UI.fmt.cell('grainSize', 1.01, cs), UI.fmt.cell('grainSize', 1.99, cs)], ['×0,66', '×1,01', '×1,99']);
(function () {
  var sc = UI.scale('grainSize', cs);
  eq('stops stand at 0, 121, 320, 475, 640 px', sc.stops.map(function (s) { return Math.round(s.p); }), [0, 121, 320, 475, 640]);
  eq('the tape shows the stops and nothing else in coarse gear', sc.ticks('coarse').map(function (t) { return plain(t.label) + ':' + t.kind; }),
    ['6×7:end', '6×4,5:major', '35 мм:major', 'полукадр:major', '110:end']);
  eq('«+» and «−» go to the next stop', [sc.step(1, 1), sc.step(1, -1), sc.step(1.2, 1), sc.step(1.2, -1), sc.step(2, 1), sc.step(0.5, -1)], [1.4, 0.65, 1.4, 1, 2, 0.5]);
  eq('the release glides to the nearest stop', [sc.snap(1.2), sc.snap(0.8), sc.snap(0.55), sc.snap(1.9), sc.snap(1)], [1.4, 0.65, 0.5, 2, 1]);
  eq('fine gear steps by 0,01', [sc.step(1, 1, 'fine'), sc.step(1, -1, 'fine')], [1.01, 0.99]);
  ok('named scale, no keypad', sc.named === true && UI.control('grainSize', cs).keypad === false);
  eq('«Проба»: the five formats', UI.probaSteps('grainSize', 1.2, cs), [0.5, 0.65, 1, 1.4, 2]);
})();

// ---------------------------------------------------------------------------
group('«Градация»');
// ---------------------------------------------------------------------------

eq('the gradient at grade 0 is 1,65: Harman 2', [UI.grade.gradient(0), UI.grade.harman(0)], [1.65, 2]);
near('G = 1,65 · 2^(0,5 · g)', UI.grade.gradient(100), 1.65 * Math.SQRT2, 1e-9);
eq('seats as stored values', UI.grade.seats.map(function (s) { return s.v + '=' + s.name; }), ['-100=0', '-80=½', '-47=1', '-23=1½', '0=2', '29=2½', '56=3', '100=3½']);
eq('every seat reads as its own half grade', UI.grade.seats.map(function (s) { return UI.fmt.cell('grade', s.v, trix); }), ['0', '½', '1', '1½', '2', '2½', '3', '3½']);
eq('the ends read 0 and 3½', [UI.fmt.cell('grade', -100, trix), UI.fmt.cell('grade', 100, trix)], ['0', '3½']);
eq('words: мягкая below 1½, нормальная 1½ to 3, жёсткая above 3',
  [-100, -80, -47, -23, 0, 29, 56, 100].map(function (v) { return UI.fmt.read('grade', v, trix).word; }),
  ['мягкая', 'мягкая', 'мягкая', 'нормальная', 'нормальная', 'нормальная', 'нормальная', 'жёсткая']);
eq('a grade number finds its stored value', [0, 0.5, 1, 1.5, 2, 2.5, 3, 3.5].map(UI.grade.fromHarman), [-100, -80, -47, -23, 0, 29, 56, 100]);
(function () {
  var mono = true, last = -9;
  for (var v = -100; v <= 100; v++) { var h = UI.grade.half(v); if (h < last) mono = false; last = h; }
  ok('the half grade never falls as the grade rises', mono);
  var sc = UI.scale('grade', trix);
  eq('seats stand at 64, 170, 246, 320, 413, 499 px', sc.stops.filter(function (s) { return !s.end; }).map(function (s) { return Math.round(s.p); }), [64, 170, 246, 320, 413, 499]);
  eq('their numerals', sc.ticks('coarse').filter(function (t) { return t.kind === 'major'; }).map(function (t) { return t.label; }), ['½', '1', '1½', '2', '2½', '3']);
  eq('«+» and «−» go to the next seat', [sc.step(0, 1), sc.step(0, -1), sc.step(10, 1), sc.step(10, -1), sc.step(56, 1), sc.step(100, 1), sc.step(-80, -1), sc.step(-100, -1)], [29, -23, 29, 0, 100, 100, -100, -100]);
  eq('the release glides to the nearest seat', [sc.snap(40), sc.snap(45), sc.snap(-88), sc.snap(-95), sc.snap(80)], [29, 56, -80, -100, 100]);
  eq('fine gear steps by 1', [sc.step(29, 1, 'fine'), sc.step(29, -1, 'fine')], [30, 28]);
  var c = UI.control('grade', trix);
  ok('b/w grade: seats, no keypad, a test strip', c.kind === 'seats' && c.keypad === false && c.proba === true && c.label === 'Градация');
  var k = UI.control('grade', cs);
  ok('colour grade: a plain scale with a keypad', k.kind === 'linear' && k.keypad === true && k.label === 'Контраст' && k.coarse === 1);
  eq('«Проба»: five neighbouring seats', [UI.probaSteps('grade', 0, trix), UI.probaSteps('grade', 100, trix), UI.probaSteps('grade', -100, trix), UI.probaSteps('grade', 33, trix)],
    [[-47, -23, 0, 29, 56], [-23, 0, 29, 56, 100], [-100, -80, -47, -23, 0], [-23, 0, 29, 56, 100]]);
  eq('«Проба» of the colour contrast: step 30', UI.probaSteps('grade', 0, cs), [-60, -30, 0, 30, 60]);
})();

// ---------------------------------------------------------------------------
group('«Проба»');
// ---------------------------------------------------------------------------

eq('v 35, step 20 gives 15, 35, 55, 75, 95', UI.probaSteps('strength', 35, cs), [15, 35, 55, 75, 95]);
eq('the same for «Ореол» and «Виньетка»', [UI.probaSteps('halation', 35, cs), UI.probaSteps('vignette', 35, cs)], [[15, 35, 55, 75, 95], [15, 35, 55, 75, 95]]);
eq('centred when the range allows', [UI.probaSteps('strength', 50, cs), UI.probaSteps('grain', 35, cs), UI.probaSteps('temp', 0, cs), UI.probaSteps('chroma', 0, cs)],
  [[10, 30, 50, 70, 90], [5, 20, 35, 50, 65], [-40, -20, 0, 20, 40], [-50, -25, 0, 25, 50]]);
eq('at the upper end', [UI.probaSteps('strength', 100, cs), UI.probaSteps('exposure', 3, cs), UI.probaSteps('density', 2, cs), UI.probaSteps('chroma', 100, cs)],
  [[20, 40, 60, 80, 100], [1, 1.5, 2, 2.5, 3], [0, 0.5, 1, 1.5, 2], [0, 25, 50, 75, 100]]);
eq('at the lower end', [UI.probaSteps('vignette', 0, cs), UI.probaSteps('exposure', -3, cs), UI.probaSteps('lamp', -2, velvia), UI.probaSteps('bloom', 3, cs)],
  [[0, 20, 40, 60, 80], [-3, -2.5, -2, -1.5, -1], [-2, -1.5, -1, -0.5, 0], [3, 18, 33, 48, 63]]);
eq('one step from an end', [UI.probaSteps('strength', 90, cs), UI.probaSteps('exposure', -2.7, cs)], [[10, 30, 50, 70, 90], [-2.7, -2.2, -1.7, -1.2, -0.7]]);
eq('«Экспозиция»: step 0,5', UI.probaSteps('exposure', 0.3, cs), [-0.7, -0.2, 0.3, 0.8, 1.3]);
eq('«Оттенок» and «Фильтр»: step 20', [UI.probaSteps('tint', 0, cs), UI.probaSteps('temp', 10, trix)], [[-40, -20, 0, 20, 40], [-30, -10, 10, 30, 50]]);
eq('«Пуш»: the fixed set', UI.probaSteps('push', 0.4, cs), [-2, -1, 0, 1, 2]);
eq('«Радиус»: v × 0,71, 0,84, 1, 1,19, 1,41', UI.probaSteps('halationRadius', 1, cs), [0.71, 0.84, 1, 1.19, 1.41]);
eq('«Радиус» at the ends stays in range', [UI.probaSteps('halationRadius', 2, cs), UI.probaSteps('halationRadius', 0.5, cs)], [[1, 1.19, 1.41, 1.68, 2], [0.5, 0.59, 0.71, 0.84, 1]]);
eq('no test strip for film and paper', [UI.probaSteps('film', 'cs800t', cs), UI.probaSteps('paper', 'v2383', cs)], [null, null]);
ok('«Виньетка» asks for whole-frame prints', UI.control('vignette', cs).whole === true && UI.control('grain', cs).whole === false);
(function () {
  var all = true;
  UI.ids.controls.forEach(function (id) {
    [cs, velvia, trix].forEach(function (f) {
      var c = UI.control(id, f);
      if (!c.proba) return;
      [c.min, c.max, c.def, (c.min + c.max) / 2, c.min + c.fine, c.max - c.fine].forEach(function (v) {
        var list = UI.probaSteps(id, v, f);
        if (!list || list.length !== 5) { all = false; return; }
        for (var i = 0; i < 5; i++) {
          if (list[i] < c.min - 1e-9 || list[i] > c.max + 1e-9) all = false;
          if (i && !(list[i] > list[i - 1])) all = false;
        }
      });
    });
  });
  ok('always five rising values inside the range, for every control and film type', all);
})();

// ---------------------------------------------------------------------------
group('Places and controls');
// ---------------------------------------------------------------------------

function placeLine(f) { return UI.places(f).map(function (p) { return p.id + ':' + p.label + '[' + p.controls.join(' ') + ']'; }); }
eq('negative film', placeLine(cs), ['film:Плёнка[film strength]', 'light:Свет[exposure temp tint]', 'dev:Проявка[push chroma]',
  'print:Печать[paper density grade]', 'texture:Фактура[grain grainSize halation halationRadius bloom vignette]']);
eq('black-and-white film: no «Оттенок», no «Насыщенность», no paper cell', placeLine(trix), ['film:Плёнка[film strength]', 'light:Свет[exposure temp]', 'dev:Проявка[push]',
  'print:Печать[density grade]', 'texture:Фактура[grain grainSize halation halationRadius bloom vignette]']);
eq('slide film: «Проектор» with «Лампа»', placeLine(velvia), ['film:Плёнка[film strength]', 'light:Свет[exposure temp tint]', 'dev:Проявка[push chroma]',
  'print:Проектор[lamp]', 'texture:Фактура[grain grainSize halation halationRadius bloom vignette]']);
eq('the note of «Проектор»', [UI.place('print', velvia).note, UI.place('print', cs).note], ['slide.note', null]);
eq('cells of «Фактура» and their second faces', UI.place('texture', cs).cells, [{ id: 'grain', face: 'grainSize' }, { id: 'halation', face: 'halationRadius' }, { id: 'bloom', face: null }, { id: 'vignette', face: null }]);
eq('cells of «Печать»', UI.place('print', cs).cells.map(function (c) { return c.id; }), ['paper', 'density', 'grade']);
eq('defaults', [UI.defaultOf('strength', cs), UI.defaultOf('exposure', cs), UI.defaultOf('grain', cs), UI.defaultOf('grainSize', cs), UI.defaultOf('halation', cs), UI.defaultOf('halationRadius', cs), UI.defaultOf('bloom', cs), UI.defaultOf('vignette', cs), UI.defaultOf('paper', cs), UI.defaultOf('paper', velvia)],
  [100, 0, Math.round(cs.defaults.grain * 100), cs.defaults.grainSize, Math.round(cs.defaults.halation * 100), cs.defaults.halationRadius, Math.round(cs.defaults.bloom * 100), 0, cs.paper, null]);
eq('film defaults are whole numbers', FilmLab.films.map(function (f) { return ['grain', 'halation', 'bloom'].every(function (id) { var d = UI.defaultOf(id, f); return d === Math.round(d) && d >= 0 && d <= 100; }); }).indexOf(false), -1);
eq('neutral values of a hold', [UI.neutralOf('strength', cs), UI.neutralOf('grain', cs), UI.neutralOf('grainSize', cs), UI.neutralOf('halationRadius', cs), UI.neutralOf('exposure', cs), UI.neutralOf('paper', gold)], [100, 0, 1, 1, 0, 'edge']);
eq('availability by film type', ['tint', 'chroma', 'paper', 'density', 'grade', 'lamp'].map(function (id) { return [cs, velvia, trix].map(function (f) { return UI.control(id, f).available ? 1 : 0; }).join(''); }),
  ['110', '110', '100', '101', '101', '010']);
eq('papers soft to hard', UI.papersOf(cs).map(function (p) { return p.id; }), ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393']);
eq('coarse and fine steps of every scale', ['strength', 'exposure', 'temp', 'tint', 'push', 'chroma', 'density', 'grade', 'grain', 'grainSize', 'halation', 'halationRadius', 'bloom', 'vignette'].map(function (id) { var c = UI.control(id, cs); return c.coarse + '/' + c.fine; }),
  ['1/1', '0.05/0.01', '1/1', '1/1', '0.05/0.01', '1/1', '0.05/0.01', '1/1', '1/1', '0/0.01', '1/1', '0.05/0.01', '1/1', '1/1']);
eq('steps of the faces of other film types', [UI.control('lamp', velvia), UI.control('grade', trix), UI.control('temp', trix)].map(function (c) { return c.coarse + '/' + c.fine; }), ['0.05/0.01', '0/1', '1/1']);
eq('ranges', UI.ids.controls.filter(function (id) { return UI.control(id, cs).min !== undefined; }).map(function (id) { var c = UI.control(id, cs); return id + ' ' + c.min + '…' + c.max; }),
  ['strength 0…100', 'exposure -3…3', 'temp -100…100', 'tint -100…100', 'push -2…2', 'chroma -100…100', 'density -2…2', 'grade -100…100', 'lamp -2…2',
    'grain 0…100', 'grainSize 0.5…2', 'halation 0…100', 'halationRadius 0.5…2', 'bloom 0…100', 'vignette 0…100']);
eq('which controls may be typed', UI.ids.controls.filter(function (id) { return UI.control(id, cs).keypad; }), ['strength', 'exposure', 'temp', 'tint', 'push', 'chroma', 'density', 'grade', 'lamp', 'grain', 'halation', 'halationRadius', 'bloom', 'vignette']);
eq('which have a test strip', UI.ids.controls.filter(function (id) { return !UI.control(id, cs).proba; }), ['film', 'paper']);
eq('the five film-given controls', UI.ids.given, ['grain', 'grainSize', 'halation', 'halationRadius', 'bloom']);
eq('an unknown control', [UI.control('nothing', cs), UI.scale('nothing', cs), UI.defaultOf('nothing', cs)], [null, null, undefined]);

// ---------------------------------------------------------------------------
group('Engine values');
// ---------------------------------------------------------------------------

(function () {
  var f = UI.frameNew('cs800t');
  UI.frameSet(f, 'exposure', 0.3); UI.frameSet(f, 'temp', 12); UI.frameSet(f, 'tint', -5); UI.frameSet(f, 'push', 0.5); UI.frameSet(f, 'chroma', 10);
  UI.frameSet(f, 'density', 0.3); UI.frameSet(f, 'grade', 15); UI.frameSet(f, 'grain', 35); UI.frameSet(f, 'grainSize', 1.4); UI.frameSet(f, 'halation', 60);
  UI.frameSet(f, 'halationRadius', 1.2); UI.frameSet(f, 'bloom', 22); UI.frameSet(f, 'vignette', 20); UI.frameSet(f, 'strength', 80);
  var e = UI.toEngine(f);
  eq('the thirteen parameters, in engine units', e.params, { exposure: 0.3, temp: 0.12, tint: -0.05, push: 0.5, chroma: 0.1, print: -0.3, grade: 0.15,
    grain: 0.35, grainSize: 1.4, halation: 0.6, halationRadius: 1.2, bloom: 0.22, vignette: 0.2 });
  eq('exactly the engine\'s parameter names', Object.keys(e.params).sort(), Object.keys(FilmLab.DEFAULT_PARAMS).sort());
  ok('look records and strength', e.film === cs && e.paper === FilmLab.paperById('v2383') && e.strength === 0.8);
  eq('density is −print, lamp is +print', [UI.frameGet(f, 'density'), UI.frameGet(f, 'lamp'), f.recipe.print], [0.3, -0.3, -0.3]);
  var b = UI.frameWithFilm(f, 'trix400'), eb = UI.toEngine(b);
  eq('b/w: tint and chroma are sent as 0, the stored values stay', [eb.params.tint, eb.params.chroma, b.light.tint, b.recipe.chroma], [0, 0, -5, 10]);
  ok('b/w paper', eb.paper === FilmLab.paperById('multigrade'));
  var s = UI.toEngine(UI.frameWithFilm(f, 'velvia50'));
  ok('slide: no paper, print passed as stored', s.paper === null && s.params.print === -0.3);
})();

// ---------------------------------------------------------------------------
group('Tape');
// ---------------------------------------------------------------------------

(function () {
  var all640 = true, inverse = true;
  UI.ids.controls.forEach(function (id) {
    [cs, trix, velvia].forEach(function (f) {
      var sc = UI.scale(id, f);
      if (!sc) return;
      if (Math.abs(sc.p(sc.max) - sc.p(sc.min) - 640) > 1e-9 || Math.abs(sc.p(sc.min)) > 1e-9) all640 = false;
      [sc.min, sc.max, sc.def, (sc.min + sc.max) / 2].forEach(function (v) { if (Math.abs(sc.v(sc.p(v)) - v) > 1e-9) inverse = false; });
    });
  });
  ok('every range is 640 px long and starts at 0', all640);
  ok('v(p(x)) = x', inverse);
  eq('no tape for film and paper', [UI.scale('film', cs), UI.scale('paper', cs)], [null, null]);
  var ex = UI.scale('exposure', cs);
  near('«Экспозиция»: 106,67 px per EV', ex.p(1) - ex.p(0), 106.6667, 1e-3);
  ['push', 'density'].forEach(function (id) { near('«' + UI.label(id, cs) + '»: 160 px per unit', UI.scale(id, cs).p(1) - UI.scale(id, cs).p(0), 160); });
  near('«Лампа»: 160 px per unit', UI.scale('lamp', velvia).p(1) - UI.scale('lamp', velvia).p(0), 160);
  ['temp', 'tint', 'chroma', 'grade'].forEach(function (id) { near('«' + UI.label(id, cs) + '»: 3,2 px per unit', UI.scale(id, cs).p(1) - UI.scale(id, cs).p(0), 3.2); });
  near('«Фильтр»: 3,2 px per unit', UI.scale('temp', trix).p(1) - UI.scale('temp', trix).p(0), 3.2);
  near('«Градация»: 3,2 px per unit', UI.scale('grade', trix).p(1) - UI.scale('grade', trix).p(0), 3.2);
  ['strength', 'grain', 'halation', 'bloom', 'vignette'].forEach(function (id) { near('«' + UI.label(id, cs) + '»: 6,4 px per unit', UI.scale(id, cs).p(1) - UI.scale(id, cs).p(0), 6.4); });
  var ra = UI.scale('halationRadius', cs);
  eq('«Радиус»: 320 · (1 + log₂ v)', [ra.p(0.5), ra.p(1), ra.p(2), Math.round(ra.p(1.4))], [0, 320, 640, 475]);

  function count(sc, gear, kind) { return sc.ticks(gear).filter(function (t) { return t.kind === kind; }).length; }
  function kinds(list) { return list.map(function (t) { return t.kind === 'major' ? 'M' : (t.kind === 'end' ? 'E' : 'm'); }).join(''); }
  function labels(sc, gear, a, b) { return sc.ticks(gear, a, b).filter(function (t) { return t.label !== null; }).map(function (t) { return t.label; }); }
  eq('«Экспозиция» coarse: 0,1 / 0,5 / every 1', [ex.ticks('coarse').length, count(ex, 'coarse', 'major'), count(ex, 'coarse', 'end'), labels(ex, 'coarse')], [61, 11, 2, ['−3', '−2', '−1', '0', '+1', '+2', '+3']]);
  var te = UI.scale('temp', cs);
  eq('«Тепло» coarse: 5 / 25 / every 50', [te.ticks('coarse').length, count(te, 'coarse', 'major'), labels(te, 'coarse')], [41, 7, ['−100', '−50', '0', '+50', '+100']]);
  var gr = UI.scale('grain', cs);
  eq('«Зерно» coarse: 2 / 10 / every 20', [gr.ticks('coarse').length, count(gr, 'coarse', 'major'), labels(gr, 'coarse')], [51, 9, ['0', '20', '40', '60', '80', '100']]);
  var pu = UI.scale('push', cs);
  eq('«Пуш» coarse: 0,1 / 0,5 / every 1', [pu.ticks('coarse').length, count(pu, 'coarse', 'major'), labels(pu, 'coarse')], [41, 7, ['−2', '−1', '0', '+1', '+2']]);
  eq('«Радиус» coarse: a tenth of a doubling, major at ×0,71 ×1 ×1,41', [ra.ticks('coarse').length, ra.ticks('coarse').filter(function (t) { return t.kind === 'major'; }).map(function (t) { return Math.round(t.v * 100) / 100; }), labels(ra, 'coarse')],
    [21, [0.71, 1, 1.41], ['×0,5', '×1', '×2']]);
  eq('graduations of «Радиус» are 32 px apart', ra.ticks('coarse').map(function (t) { return Math.round(t.p); }).slice(0, 4), [0, 32, 64, 96]);
  eq('fine gear, whole-unit scale: 1 / 5, a numeral on every 1 (64 px apart, D23)', [kinds(gr.ticks('fine', 30, 40)), labels(gr, 'fine', 30, 40)], ['MmmmmMmmmmM', ['30', '31', '32', '33', '34', '35', '36', '37', '38', '39', '40']]);
  eq('fine gear, ±100 scales: a numeral on every 2', labels(te, 'fine', 10, 16), ['+10', '+12', '+14', '+16']);
  eq('fine gear, «Пуш»: a numeral on every 0,05', labels(pu, 'fine', 0.2, 0.3).map(plain), ['+0,20', '+0,25', '+0,30']);
  eq('fine gear, other scales: 0,01 / 0,05 / every 0,1', [kinds(ex.ticks('fine', 0.2, 0.4)), labels(ex, 'fine', 0.2, 0.4)], ['MmmmmMmmmmMmmmmMmmmmM', ['+0,2', '+0,3', '+0,4']]);
  eq('fine gear of «Радиус»: every 0,01 below ×0,8, every 0,02 up to ×1,6, every 0,05 above', [labels(ra, 'fine', 0.6, 0.62), labels(ra, 'fine', 1.3, 1.36), labels(ra, 'fine', 1.8, 1.9)], [['×0,60', '×0,61', '×0,62'], ['×1,30', '×1,32', '×1,34', '×1,36'], ['×1,80', '×1,85', '×1,90']]);
  eq('the window of ticks is honoured', [ex.ticks('fine', 0.2, 0.4).length, ex.ticks('fine').length, ex.ticks('coarse', 5, 6).length], [21, 601, 0]);
  eq('ends are marked in fine gear too', [gr.ticks('fine', 0, 2)[0].kind, gr.ticks('fine', 98, 100)[2].kind], ['end', 'end']);
  ok('tick positions agree with p(v)', ex.ticks('coarse').every(function (t) { return Math.abs(t.p - ex.p(t.v)) < 1e-9; }));

  eq('round to the coarse and to the fine step', [ex.round(0.333, 'coarse'), ex.round(0.333, 'fine'), te.round(12.4, 'coarse'), ra.round(1.234, 'coarse'), ra.round(1.234, 'fine')], [0.35, 0.33, 12, 1.25, 1.23]);
  eq('clamp', [ex.round(9, 'fine'), ex.round(-9, 'coarse'), ex.clamp(4), gr.round(-3, 'fine'), ra.round(0.1, 'fine')], [3, -3, 3, 0, 0.5]);
  eq('«+» «−»: one coarse step to the next multiple', [ex.step(0.3, 1), ex.step(0.3, -1), ex.step(0.33, 1), ex.step(0.33, -1), ex.step(0, -1), te.step(12, 1), gr.step(35, -1), ra.step(1.4, 1)], [0.35, 0.25, 0.35, 0.3, -0.05, 13, 34, 1.45]);
  eq('hard stop at the ends', [ex.step(3, 1), ex.step(-3, -1), gr.step(100, 1), gr.step(0, -1), ra.step(2, 1)], [3, -3, 100, 0, 2]);
  eq('fine steps', [ex.step(0.3, 1, 'fine'), ex.step(0.3, -1, 'fine'), ra.step(1.4, -1, 'fine')], [0.31, 0.29, 1.39]);
  eq('PageUp, PageDown: one major graduation', [ex.page(0.3, 1), ex.page(0.3, -1), ex.page(0.5, 1), te.page(12, 1), te.page(12, -1), gr.page(35, 1), ra.page(1.4, 1), ra.page(1.4, -1), ra.page(1, -1)], [0.5, 0, 1, 25, 0, 40, 1.41, 1, 0.71]);
  eq('the default notch', [gr.def, UI.scale('strength', cs).def, ex.def, ra.def, UI.scale('grain', portra).def], [G0, 100, 0, D('halationRadius', cs), D('grain', portra)]);
  var clean = true;
  for (var i = 0; i < 400; i++) { var v = ex.step(-3 + i * 0.015, 1); if (String(v).length > 5) clean = false; }
  ok('steps leave no floating-point dust', clean);
})();

// ---------------------------------------------------------------------------
group('Formula');
// ---------------------------------------------------------------------------

ok('the catalogue lets the examples be shown: their numbers are not those films\' own (else the five checks below cannot hold)',
  D('grain', cs) !== 35 && D('bloom', cs) !== 22 && D('halation', cs) !== 60 && D('halationRadius', cs) !== 1.2 && D('grainSize', cs) !== 0.5 && D('grain', trix) !== 70);
(function () {
  var f = UI.frameNew('cs800t');
  UI.frameSet(f, 'exposure', 0.3); UI.frameSet(f, 'grain', 35);
  var first = UI.formula(f);
  eq('exposure and grain', first.text, 'CINESTILL 800T (ЭКСП +0,30) › 2383 · ЗЕРНО 35');
  eq('it has 45 characters', first.text.length, 45);
  UI.frameSet(f, 'bloom', 22);
  eq('with «Свечение»', UI.formula(f).text, 'CINESTILL 800T (ЭКСП +0,30) › 2383 · ЗЕРНО 35 · СВЕЧЕНИЕ 22');
  var t = UI.frameNew('trix400');
  UI.frameSet(t, 'temp', 20); UI.frameSet(t, 'push', 1); UI.frameSet(t, 'grade', 56); UI.frameSet(t, 'grain', 70);
  eq('black-and-white', UI.formula(t).text, 'TRI-X 400 (ФИЛЬТР +20) · ПУШ +1,00 › MULTIGRADE 3 · ЗЕРНО 70');
  var v = UI.frameNew('velvia50');
  UI.frameSet(v, 'strength', 80); UI.frameSet(v, 'lamp', -0.3); UI.frameSet(v, 'vignette', 20);
  eq('slide', UI.formula(v).text, 'VELVIA 50 · СИЛА 80 · ЛАМПА −0,30 · ВИНЬЕТКА 20');
  eq('nothing modified', UI.formula(UI.frameNew('portra400')).text, 'PORTRA 400 › ENDURA');
  var all = UI.frameNew('cs800t');
  ['exposure', 'temp', 'tint'].forEach(function (id, i) { UI.frameSet(all, id, [0.3, 12, -5][i]); });
  UI.frameSet(all, 'strength', 80); UI.frameSet(all, 'push', 1); UI.frameSet(all, 'chroma', 10); UI.frameSet(all, 'paper', 'edge');
  UI.frameSet(all, 'density', 0.3); UI.frameSet(all, 'grade', 15); UI.frameSet(all, 'grain', 35); UI.frameSet(all, 'grainSize', 0.5);
  UI.frameSet(all, 'halation', 60); UI.frameSet(all, 'halationRadius', 1.2); UI.frameSet(all, 'bloom', 22); UI.frameSet(all, 'vignette', 20);
  eq('everything modified, in path order', UI.formula(all).text,
    'CINESTILL 800T (ЭКСП +0,30 · ТЕПЛО +12 · ОТТЕНОК −5) · СИЛА 80 · ПУШ +1,00 · НАСЫЩЕННОСТЬ +10 › EDGE · ПЛОТНОСТЬ +0,30 · КОНТРАСТ +15 · ЗЕРНО 35 · ФОРМАТ 6×7 · ОРЕОЛ 60 · РАДИУС ×1,20 · СВЕЧЕНИЕ 22 · ВИНЬЕТКА 20');
  var bw = UI.frameWithFilm(all, 'hp5');
  eq('b/w leaves out «Оттенок» and «Насыщенность», the grade follows the paper', UI.formula(bw).text.indexOf('ОТТЕНОК') < 0 && UI.formula(bw).text.indexOf('НАСЫЩЕННОСТЬ') < 0 && UI.formula(bw).text.indexOf('› MULTIGRADE 2½ · ПЛОТНОСТЬ +0,30') > 0, true);
  eq('the parts join into the text', first.parts.map(function (p) { return p.lead + p.text + p.tail; }).join(''), first.text);
  eq('ids of the parts', first.parts.map(function (p) { return p.id; }), ['film', 'exposure', 'paper', 'grain']);
  ok('the line never holds a no-break space', !/[\u00A0\u202F]/.test(UI.formula(all).text) && !/[\u00A0\u202F]/.test(UI.formula(UI.frameWith(all, 'grainSize', D('grainSize', cs) === 1 ? 1.4 : 1)).text));
})();

// ---------------------------------------------------------------------------
group('Recipe text');
// ---------------------------------------------------------------------------

(function () {
  var f = UI.frameNew('cs800t');
  UI.frameSet(f, 'exposure', 0.3); UI.frameSet(f, 'grain', 35); UI.frameSet(f, 'halation', 80); UI.frameSet(f, 'halationRadius', 1.4); UI.frameSet(f, 'bloom', 18);
  eq('the worked example', plain(UI.recipe.text(f)), [
    'Darkslide · рецепт', 'плёнка: CineStill 800T', 'сила: 100 %', 'пуш: 0', 'насыщенность: 0', 'бумага: Vision 2383',
    'плотность: 0', 'контраст: 0', 'зерно: 35', 'формат: 35 мм', 'ореол: 80', 'радиус: ×1,40', 'свечение: 18', 'виньетка: 0'].join('\n'));
  var t = UI.frameNew('trix400');
  UI.frameSet(t, 'grade', 29);
  var bw = plain(UI.recipe.text(t)).split('\n');
  ok('b/w has «градация: 2½» for «контраст»', bw.indexOf('градация: 2½') >= 0 && bw.join(' ').indexOf('контраст') < 0);
  ok('b/w leaves out «насыщенность»', bw.join(' ').indexOf('насыщенность') < 0);
  eq('the lines of a b/w film with one paper: no «бумага» either, the film has no such control', bw.map(function (l) { return l.split(':')[0]; }),
    ['Darkslide · рецепт', 'плёнка', 'сила', 'пуш', 'плотность', 'градация', 'зерно', 'формат', 'ореол', 'радиус', 'свечение', 'виньетка']);
  eq('the lines of a slide', plain(UI.recipe.text(UI.frameNew('velvia50'))).split('\n').map(function (l) { return l.split(':')[0]; }),
    ['Darkslide · рецепт', 'плёнка', 'сила', 'пуш', 'насыщенность', 'лампа', 'зерно', 'формат', 'ореол', 'радиус', 'свечение', 'виньетка']);
  var v = plain(UI.recipe.text(UI.frameNew('velvia50'))).split('\n');
  ok('a slide has «лампа: 0» for the three print lines', v.indexOf('лампа: 0') >= 0 && ['бумага', 'плотность', 'контраст'].every(function (k) { return v.join(' ').indexOf(k) < 0; }));
  eq('the light is listed apart', [UI.recipe.lightLines(f), UI.recipe.lightLines(UI.frameWith(t, 'temp', 20))], [['экспозиция: +0,30', 'тепло: 0', 'оттенок: 0'], ['экспозиция: 0', 'фильтр: +20']]);
  ok('the text does not name the light', UI.recipe.text(f).indexOf('экспозиция') < 0);
})();

group('Recipe parsing');
(function () {
  function recipeOf(fr) { return { film: fr.film, paperHand: fr.paperHand, strength: fr.strength, recipe: fr.recipe, touched: fr.touched }; }
  var frames = [];
  var a = UI.frameNew('cs800t'); UI.frameSet(a, 'exposure', 0.3); UI.frameSet(a, 'grain', 35); frames.push(a);
  var b = UI.frameNew('gold200'); UI.frameSet(b, 'paper', 'portra_endura'); UI.frameSet(b, 'strength', 80); UI.frameSet(b, 'push', -0.55); UI.frameSet(b, 'chroma', -10);
  UI.frameSet(b, 'density', 0.35); UI.frameSet(b, 'grade', -15); UI.frameSet(b, 'grainSize', 0.65); UI.frameSet(b, 'halation', 0); UI.frameSet(b, 'halationRadius', 1.23); UI.frameSet(b, 'vignette', 100); frames.push(b);
  var c = UI.frameNew('trix400'); UI.frameSet(c, 'grade', 56); UI.frameSet(c, 'push', 1); UI.frameSet(c, 'density', -0.3); UI.frameSet(c, 'grain', 70); frames.push(c);
  var d = UI.frameNew('velvia50'); UI.frameSet(d, 'lamp', -0.3); UI.frameSet(d, 'strength', 0); UI.frameSet(d, 'grainSize', 1.37); UI.frameSet(d, 'bloom', 100); frames.push(d);
  frames.forEach(function (fr) {
    var r = UI.recipe.parse(UI.recipe.text(fr));
    eq('round trip onto itself: ' + fr.film, recipeOf(UI.recipe.apply(fr, r.patch)), recipeOf(fr));
    eq('round trip onto another frame: ' + fr.film, recipeOf(UI.recipe.apply(UI.frameNew('portra160'), r.patch)), recipeOf(fr));
    eq('nothing skipped: ' + fr.film, r.skipped, 0);
  });
  eq('lines understood', [UI.recipe.parse(UI.recipe.text(a)).understood, UI.recipe.parse(UI.recipe.text(c)).understood, UI.recipe.parse(UI.recipe.text(d)).understood], [13, 11, 11]);
  var kept = UI.frameNew('cs800t'); UI.frameSet(kept, 'exposure', 1.5); UI.frameSet(kept, 'temp', 30);
  eq('the light of the receiving frame stays', UI.recipe.apply(kept, UI.recipe.parse(UI.recipe.text(b)).patch).light, { exposure: 1.5, temp: 30, tint: 0 });

  var sloppy = UI.recipe.parse(['  ПЛЕНКА :  ~portra 400 ', 'Сила: 80%', 'пуш: +1.5', 'ПЛОТНОСТЬ: -0,3', 'Радиус: x1.4', 'формат: 6x4.5', 'градация: 2,5', 'зерно: 250',
    'бумага: endura', 'виньетка: −7', 'что-то: 5', 'мусор без двоеточия', 'экспозиция: +1 EV', 'ореол: abc', '', '   '].join('\r\n'));
  eq('sloppy input: what was understood', sloppy.patch, { film: 'portra400', strength: 80, push: 1.5, density: -0.3, halationRadius: 1.4, grainSize: 0.65, grade: 29, grain: 100, paper: 'portra_endura', vignette: 0 });
  eq('sloppy input: counts', [sloppy.understood, sloppy.skipped], [10, 4]);
  eq('films by name, short name, code and id', ['Kodak Portra 400', 'Portra 400', 'PORTRA 400', 'portra400', '~ CineStill 800T', 'cs 800t', 'CINESTILL800T', 'Tri-X 400', 'tri x 400'].map(function (n) { return UI.recipe.parse('плёнка: ' + n).patch.film; }),
    ['portra400', 'portra400', 'portra400', 'portra400', 'cs800t', 'cs800t', 'cs800t', 'trix400', 'trix400']);
  eq('papers by name, short name, code and id', ['Kodak Vision 2383', 'Vision 2383', '2383', 'v2383', 'Endura', 'PREMIER'].map(function (n) { return UI.recipe.parse('Бумага: ' + n).patch.paper; }),
    ['v2383', 'v2383', 'v2383', 'v2383', 'portra_endura', 'endura_premier']);
  eq('an unknown film or paper is skipped', [UI.recipe.parse('плёнка: Agfa Vista'), UI.recipe.parse('бумага: картон')], [{ patch: {}, understood: 0, skipped: 1 }, { patch: {}, understood: 0, skipped: 1 }]);
  eq('numbers: comma or point, either minus, optional units', ['сила: 80 %', 'сила: 80%', 'сила: 80', 'пуш: −0,5', 'пуш: -0.5', 'пуш: +0,50', 'радиус: ×1,40', 'радиус: 1.4', 'радиус: х1,4', 'лампа: -1'].map(function (l) { var p = UI.recipe.parse(l).patch; return p[Object.keys(p)[0]]; }),
    [80, 80, 80, -0.5, -0.5, 0.5, 1.4, 1.4, 1.4, -1]);
  eq('«~» and «½»', ['градация: ~2½', 'градация: 2½', 'градация: ~½', 'градация: ~0', 'градация: 3,5', 'градация: ~3'].map(function (l) { return UI.recipe.parse(l).patch.grade; }), [29, 29, -80, -100, 100, 56]);
  eq('«контраст» and «градация» write the one grade', [UI.recipe.parse('контраст: +15').patch, UI.recipe.parse('Градация: ~1').patch], [{ grade: 15 }, { grade: -47 }]);
  eq('formats by name', ['6×7', '6x7', '6×4,5', '35 мм', '35мм', 'полукадр', 'ПОЛУКАДР', '110', '×1,20', '1.2'].map(function (n) { return UI.recipe.parse('формат: ' + n).patch.grainSize; }), [0.5, 0.5, 0.65, 1, 1, 1.4, 1.4, 2, 1.2, 1.2]);
  eq('values are clamped', [UI.recipe.parse('сила: 250').patch.strength, UI.recipe.parse('пуш: -9').patch.push, UI.recipe.parse('радиус: ×9').patch.halationRadius, UI.recipe.parse('формат: ×0,1').patch.grainSize, UI.recipe.parse('насыщенность: +500').patch.chroma], [100, -2, 2, 0.5, 100]);
  eq('values are rounded to the fine step', [UI.recipe.parse('пуш: 0,333').patch.push, UI.recipe.parse('зерно: 35,6').patch.grain], [0.33, 36]);
  eq('nothing understood', UI.recipe.parse('привет\nкак дела'), { patch: {}, understood: 0, skipped: 2 });
  eq('an empty text', [UI.recipe.parse(''), UI.recipe.parse(null), UI.recipe.parse(undefined)], [{ patch: {}, understood: 0, skipped: 0 }, { patch: {}, understood: 0, skipped: 0 }, { patch: {}, understood: 0, skipped: 0 }]);
  eq('the header and the caption are not counted', UI.recipe.parse('Проявка · рецепт\nКадр — в рецепт не входит\nзерно: 40'), { patch: { grain: 40 }, understood: 1, skipped: 0 });
  eq('nor is the caption as it reads now', UI.recipe.parse('Проявка · рецепт\nСвет — в рецепт не входит\nзерно: 40'), { patch: { grain: 40 }, understood: 1, skipped: 0 });
  eq('nor is the caption without its dash', UI.recipe.parse('Darkslide · рецепт\nСвет в рецепт не входит\nзерно: 40'), { patch: { grain: 40 }, understood: 1, skipped: 0 });
  eq('nor is the header the app writes now', UI.recipe.parse('Darkslide · рецепт\nСвет — в рецепт не входит\nзерно: 40'), { patch: { grain: 40 }, understood: 1, skipped: 0 });
  eq('the density of a negative is the lamp of a slide, turned over', UI.frameGet(UI.recipe.apply(UI.frameNew('velvia50'), UI.recipe.parse('плотность: +0,30').patch), 'lamp'), -0.3);
  var touchedBy = UI.recipe.apply(UI.frameNew('portra400'), UI.recipe.parse('зерно: ' + D('grain', portra) + '\nореол: ' + off('halation', portra, 28)).patch);
  eq('touched flags follow the values', [touchedBy.touched.grain, touchedBy.touched.halation], [false, true]);
})();

// ---------------------------------------------------------------------------
group('«В этом кадре»');
// ---------------------------------------------------------------------------

(function () {
  var f = UI.frameNew('cs800t'); UI.frameSet(f, 'grain', G);
  eq('usual paper, one touched value', UI.recipe.facts(f).map(plain), ['Бумага — Vision 2383, как обычно.', plain(FilmLab.paperById('v2383').note), 'Зерно ' + G + ' вместо ' + G0 + '.', 'Остальное — как у плёнки.']);
  eq('the sentence, with the numbers of the worked example', plain(UI.t('label.fact.changed', { name: UI.label('grain', cs), v: UI.fmt.cell('grain', 35, cs), d: UI.fmt.cell('grain', 31, cs) })), 'Зерно 35 вместо 31.');
  var g = UI.frameNew('gold200'); UI.frameSet(g, 'paper', 'edge');
  eq('the usual paper chosen by hand is still the usual one', plain(UI.recipe.facts(g)[0]), 'Бумага — Edge, как обычно.');
  var gh = off('halation', gold, 20), gb = off('bloom', gold, 10);
  UI.frameSet(g, 'paper', 'portra_endura'); UI.frameSet(g, 'strength', 80); UI.frameSet(g, 'halation', gh); UI.frameSet(g, 'bloom', gb);
  eq('hand-picked paper, strength, touched values', UI.recipe.facts(g).map(plain), ['Бумага — Endura, выбрана тобой.', plain(FilmLab.paperById('portra_endura').note), 'Сила 80 %.',
    'Ореол ' + gh + ' вместо ' + D('halation', gold) + '.', 'Свечение ' + gb + ' вместо ' + D('bloom', gold) + '.', 'Остальное — как у плёнки.']);
  eq('slide', UI.recipe.facts(UI.frameNew('velvia50')).map(plain), ['Без бумаги: слайд смотрят на просвет.', 'Остальное — как у плёнки.']);
  eq('black-and-white', plain(UI.recipe.facts(UI.frameNew('trix400'))[0]), 'Бумага — Multigrade, как обычно.');
  UI.frameSet(g, 'push', 1);
  eq('another control changed: the last sentence says so', UI.recipe.facts(g).map(plain).pop(), 'Остальные поправки — в рецепте.');
  eq('the facts line of the card', UI.t('label.facts', { iso: cs.iso, group: UI.t('label.group.' + cs.group) }), 'ISO 800 · КИНОНЕГАТИВ');
})();

// ---------------------------------------------------------------------------
group('Opening state');
// ---------------------------------------------------------------------------

eq('nothing stored: a fresh start', fresh(), { from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } });
eq('the frame is the night scene', S.frameId, 'night');
eq('CineStill 800T on its usual paper', [S.film().id, S.paper().id, S.frame.paperHand], ['cs800t', 'v2383', null]);
eq('exposure +0,30; the grain is the film\'s own, untouched', [S.get('exposure'), S.get('grain'), S.isTouched('grain'), S.isModified('grain')], [0.3, G0, false, false]);
eq('everything else at its default', ['strength', 'temp', 'tint', 'push', 'chroma', 'density', 'grade', 'grain', 'grainSize', 'halation', 'halationRadius', 'bloom', 'vignette'].map(function (id) { return S.isModified(id); }).indexOf(true), -1);
eq('the other flags are clear', [S.isTouched('grainSize'), S.isTouched('halation'), S.isTouched('halationRadius'), S.isTouched('bloom')], [false, false, false, false]);
eq('«Свет» / «Экспозиция» selected', [S.frame.sel.place, S.frame.sel.control], ['light', 'exposure']);
eq('the formula', S.formula().text, OPEN);
eq('it has 34 characters', S.formula().text.length, 34);
eq('the shape of the frame', S.frame, {
  film: 'cs800t', paperHand: null, ownId: null, strength: 100,
  light: { exposure: 0.3, temp: 0, tint: 0 },
  recipe: { push: 0, chroma: 0, print: 0, grade: 0, grain: G0, grainSize: D('grainSize', cs), halation: H0, halationRadius: D('halationRadius', cs), bloom: D('bloom', cs), vignette: 0 },
  touched: { grain: false, grainSize: false, halation: false, halationRadius: false, bloom: false },
  sel: { place: 'light', control: 'exposure', last: { film: 'film', light: 'exposure', dev: 'push', print: 'density', texture: 'grain' }, faces: { grain: 'grain', halation: 'halation' } }
});
eq('history: one step, «Кадр открыт»', [S.history().i, S.history().steps.length, UI.stepText(S.history().steps[0]), S.canUndo(), S.canRedo()], [0, 1, 'Кадр открыт', false, false]);
eq('the first strip', S.strip(), ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400']);
eq('settings', S.settings, { ruler: 'tape', click: false, histogram: false, exportEdge: 0, exportType: 'jpeg', exportSeq: 0, textScale: 1, check: false, hints: {} });
eq('modified marks', [S.isModified('exposure'), S.isModified('grain'), S.placeModified('light'), S.placeModified('texture'), S.placeModified('dev'), S.placeModified('print'), S.placeModified('film'), S.anyModified()], [true, false, true, false, false, false, false, true]);
eq('readout and cell of the current value', [plain(S.read('grain').num + '|' + S.read('grain').word), S.cell('grain'), plain(S.read('halation').num + ' ' + S.read('halation').word), S.label('grade')], [G0 + '|как у плёнки', String(G0), H0 + ' как у плёнки', 'Контраст']);
eq('the view starts fitted', S.view(), { zoom: 1, cx: 0.5, cy: 0.5 });
eq('films tried on it show their own grain', ['ektar100', 'trix400'].map(function (id) { S.applyFilm(id); return S.get('grain') === D('grain', film(id)) && !S.isTouched('grain'); }), [true, true]);
eq('a store of the first draft keeps what it holds', [draft().from, S.get('grain'), S.isTouched('grain'), S.frame.sel.place, S.frame.sel.control, S.formula().text], ['storage', G, true, 'texture', 'grain', OPEN + ' · ЗЕРНО ' + G]);

// ---------------------------------------------------------------------------
group('Bus');
// ---------------------------------------------------------------------------

(function () {
  var seen = [], errors = [];
  var off1 = UI.on('test', function (p) { seen.push('a' + p); });
  var off2 = UI.on('test', function () { throw new Error('a listener that breaks'); });
  var off3 = UI.on('test', function (p) { seen.push('c' + p); });
  var realError = console.error;
  console.error = function () { errors.push(arguments[0]); };
  UI.emit('test', 1);
  console.error = realError;
  eq('a listener that throws does not stop the others', seen, ['a1', 'c1']);
  ok('and is logged', errors.length === 1 && String(errors[0]).indexOf('[darkslide]') === 0);
  ok('on() returns a remover', typeof off1 === 'function');
  off1(); off2();
  UI.emit('test', 2);
  eq('removed listeners are gone', seen, ['a1', 'c1', 'c2']);
  off3(); off3();
  UI.emit('test', 3);
  eq('removing twice is harmless', seen.length, 3);
  UI.emit('nobody listens', 1);
  ok('emitting without listeners is harmless', true);
})();

// ---------------------------------------------------------------------------
group('Gestures');
// ---------------------------------------------------------------------------

draft(); events = [];
eq('live values come back as shown values', [S.set('grain', G + 1, true), S.set('grain', G + 5.4, true), S.get('grain')], [G + 1, G + 5, G + 5]);
eq('a live value writes no step', [S.history().steps.length, types()], [1, 'value value']);
ok('live events say so', events.every(function (e) { return e.p.live === true && e.p.id === 'grain'; }));
(function () {
  var step = S.commit();
  eq('commit: one step with a readable label', [UI.stepText(step), step.sel, S.history().i], ['Зерно ' + G + ' → ' + (G + 5), { place: 'texture', control: 'grain' }, 1]);
  eq('events of a commit: the last value, the step, the history', types(), 'value value value commit history');
  eq('the last value event is not live', events[2].p, { id: 'grain', v: G + 5, live: false });
  eq('the history event', [events[4].p.i, events[4].p.n, events[4].p.kind], [1, 2, 'commit']);
  ok('the step holds the frame after it, without the selection', step.state.recipe.grain === G + 5 && step.state.sel === undefined && step.state.light.exposure === 0.3);
})();
eq('a second commit does nothing', S.commit(), null);
events = [];
S.set('grain', G + 6, true); S.set('grain', G + 6.2, true); S.set('grain', G + 6, true); S.set('grain', G + 7, true); S.cancel();
eq('a live value that did not move says nothing', events.map(function (e) { return e.type + ' ' + (e.p.v - G) + (e.p.live ? ' live' : ''); }), ['value 6 live', 'value 7 live', 'value 5']);
events = [];
S.set('grain', G + 15, true); S.set('grain', G + 25, true);
eq('cancel puts the start value back', [S.cancel(), S.get('grain'), S.history().steps.length], [true, G + 5, 2]);
eq('and says so', events[events.length - 1].p, { id: 'grain', v: G + 5, live: false, cancelled: true });
eq('cancel without a gesture', S.cancel(), false);
events = [];
S.set('grain', G + 10, true); S.set('grain', G + 5, true);
eq('a gesture that ends where it began writes no step', [S.commit(), S.history().steps.length, types()], [null, 2, 'value value value']);
eq('values are clamped and rounded', [S.set('exposure', 9), S.set('exposure', 0.123), S.set('temp', -500), S.set('halationRadius', 1.234)], [3, 0.12, -100, 1.23]);
eq('density and lamp are one stored number', [S.set('density', 0.3), S.frame.recipe.print, S.get('lamp')], [0.3, -0.3, -0.3]);
eq('an unknown control is ignored', [S.set('nothing', 1), S.reset('nothing'), S.select('nowhere'), S.applyFilm('agfa'), S.setPaper('carton'), S.applyOwn(9)], [undefined, null, false, null, null, null]);

group('Touched flags');
draft();
var B0 = D('bloom', cs), B1 = off('bloom', cs, 12);
eq('left away from the default: touched', [S.set('halation', H1), S.isTouched('halation'), plain(S.read('halation').word)], [H1, true, '']);
eq('arriving on the default clears the flag', [S.set('halation', H0), S.isTouched('halation'), plain(S.read('halation').word)], [H0, false, 'как у плёнки']);
eq('a run that left and came back wrote no step', S.history().steps.length, 1);
S.set('bloom', B1, true);
eq('the flag follows a live value', S.isTouched('bloom'), true);
S.set('bloom', B0, true); S.commit();
eq('released in the flat spot: untouched again, and no step', [S.isTouched('bloom'), S.get('bloom'), S.history().steps.length], [false, B0, 1]);
S.set('bloom', B1, true); S.cancel();
eq('cancel restores the flag', [S.isTouched('bloom'), S.get('bloom')], [false, B0]);
eq('reset clears the flag', [UI.stepText(S.reset('grain')), S.isTouched('grain'), S.get('grain'), S.isModified('grain')], ['Зерно ' + G + ' → ' + G0, false, G0, false]);
eq('reset of an unmodified control does nothing', S.reset('grain'), null);
S.set('grainSize', D('grainSize', cs) === 0.5 ? 2 : 0.5); S.set('halationRadius', off('halationRadius', cs, 0.3));
eq('the two second faces carry flags too', [S.isTouched('grainSize'), S.isTouched('halationRadius')], [true, true]);
eq('other controls carry none', [S.isTouched('vignette'), S.isTouched('exposure')], [false, false]);

// ---------------------------------------------------------------------------
group('Film change');
// ---------------------------------------------------------------------------

fresh(); events = [];
S.set('grain', FAR_GRAIN); S.set('halation', FAR_HALO); S.set('push', 0.5); S.set('chroma', 10); S.set('density', 0.3); S.set('grade', 29); S.set('vignette', 20); S.set('strength', 80); S.set('tint', -5);
tick(2000);
(function () {
  events = [];
  var step = S.applyFilm('gold200');
  eq('one step «Плёнка Gold 200»', [UI.stepText(step), step.sel], ['Плёнка Gold 200', { place: 'film', control: 'film' }]);
  eq('events of a film change', [types(), events[0].p], ['look commit history', { film: 'gold200', paper: 'edge' }]);
  eq('touched grain and halation stay', [S.get('grain'), S.get('halation'), S.isTouched('grain'), S.isTouched('halation')], [FAR_GRAIN, FAR_HALO, true, true]);
  eq('untouched values take the new film\'s defaults', [S.get('bloom'), S.get('halationRadius'), S.get('grainSize'), S.isTouched('bloom')], [D('bloom', gold), D('halationRadius', gold), D('grainSize', gold), false]);
  eq('development, print, vignette, strength and the light stay', [S.get('push'), S.get('chroma'), S.get('density'), S.get('grade'), S.get('vignette'), S.get('strength'), S.get('exposure'), S.get('tint')], [0.5, 10, 0.3, 29, 20, 80, 0.3, -5]);
  eq('the film\'s usual paper', S.paper().id, 'edge');
  eq('the same film again does nothing', S.applyFilm('gold200'), null);
})();
eq('a hand-picked paper', [UI.stepText(S.setPaper('portra_endura')), S.frame.paperHand, S.paper().id, S.isModified('paper'), S.placeModified('print')], ['Бумага Endura', 'portra_endura', 'portra_endura', true, true]);
tick(2000);
S.applyFilm('velvia50');
eq('slide: no paper, the hand-picked one waits', [S.paper(), S.frame.paperHand, S.get('paper'), S.isModified('paper')], [null, 'portra_endura', null, false]);
eq('slide: the print value shows as «Лампа», turned over', [S.get('lamp'), plain(S.read('lamp').num + ' ' + S.read('lamp').word), S.isModified('lamp'), S.isModified('density'), S.isModified('grade')], [-0.3, '−0,30 тусклее', true, false, false]);
eq('slide: the formula has no «›»', S.formula().text, 'VELVIA 50 (ЭКСП +0,30 · ОТТЕНОК −5) · СИЛА 80 · ПУШ +0,50 · НАСЫЩЕННОСТЬ +10 · ЛАМПА −0,30 · ЗЕРНО 97 · ОРЕОЛ 3 · ВИНЬЕТКА 20');
eq('slide: the fourth place', [S.places()[3].label, S.places()[3].controls], ['Проектор', ['lamp']]);
S.applyFilm('trix400');
eq('b/w: Multigrade, the hand-picked paper still waits', [S.paper().id, S.frame.paperHand, S.isModified('paper')], ['multigrade', 'portra_endura', false]);
eq('b/w: the grade shows as «Градация», the density is back', [plain(S.read('grade').num + ' ' + S.read('grade').word), S.label('grade'), S.get('density'), S.label('temp')], ['2½ нормальная', 'Градация', 0.3, 'Фильтр']);
eq('b/w: tint and chroma are not in force', [S.isModified('tint'), S.isModified('chroma'), UI.toEngine(S.frame).params.tint, UI.toEngine(S.frame).params.chroma, S.frame.light.tint, S.frame.recipe.chroma], [false, false, 0, 0, -5, 10]);
eq('b/w: the formula', S.formula().text, 'TRI-X 400 (ЭКСП +0,30) · СИЛА 80 · ПУШ +0,50 › MULTIGRADE 2½ · ПЛОТНОСТЬ +0,30 · ЗЕРНО 97 · ОРЕОЛ 3 · ВИНЬЕТКА 20');
S.applyFilm('portra400');
eq('back on a negative: the hand-picked paper applies again; being this film\'s usual one it is not a modification', [S.paper().id, S.frame.paperHand, S.isModified('paper')], ['portra_endura', 'portra_endura', false]);
eq('and tint and chroma are back', [S.get('tint'), S.get('chroma'), S.isModified('tint'), S.isModified('chroma')], [-5, 10, true, true]);
S.applyFilm('cs800t');
eq('on a film with another usual paper it still holds', [S.paper().id, S.formula().text.indexOf('› ENDURA') > 0], ['portra_endura', true]);
eq('↺ returns the usual paper', [UI.stepText(S.reset('paper')), S.paper().id, S.frame.paperHand, S.isModified('paper')], ['Бумага Vision 2383', 'v2383', null, false]);
tick(2000);
eq('choosing the usual paper by hand lets go of the hand-picked one', [S.setPaper('edge') !== null, tick(2000), S.setPaper('v2383') !== null, S.frame.paperHand], [true, undefined, true, null]);
eq('a paper the film is not printed on is refused', [S.setPaper('multigrade'), S.paper().id], [null, 'v2383']);

group('Film change and the selection');
fresh();
S.select('light', 'tint'); events = [];
S.applyFilm('trix400');
eq('a control the new film lacks gives way to the place\'s first', [S.frame.sel.place, S.frame.sel.control, types()], ['light', 'exposure', 'look select commit history']);
S.applyFilm('cs800t'); S.select('print', 'density'); S.applyFilm('velvia50');
eq('«Плотность» becomes «Лампа»', S.frame.sel.control, 'lamp');
S.applyFilm('cs800t');
eq('and «Лампа» becomes «Плотность»', S.frame.sel.control, 'density');
S.select('print', 'paper'); S.applyFilm('hp5');
eq('«Бумага» gives way on a film with one paper', S.frame.sel.control, 'density');

// ---------------------------------------------------------------------------
group('Selection');
// ---------------------------------------------------------------------------

draft(); events = [];
eq('a tap on the open place does nothing', [S.select('texture'), types()], [false, '']);
S.select('film', 'strength'); events = [];
eq('but a tap on «Плёнка» while «Сила» is open leads back to the films', [S.select('film'), S.frame.sel.control, types(), events[0].p, S.select('film')], [true, 'film', 'select', { place: 'film', control: 'film' }, false]);
S.select('texture', 'grainSize'); events = [];
eq('a tap on another open place never does, whatever is selected in it', [S.select('texture'), S.frame.sel.control, types()], [false, 'grainSize', '']);
S.select('texture', 'grain'); events = [];
eq('another place opens on its remembered control', [S.select('light'), S.frame.sel.place, S.frame.sel.control, events[0].p], [true, 'light', 'exposure', { place: 'light', control: 'exposure' }]);
S.select('light', 'tint'); S.select('dev');
eq('the place remembers its control', [S.select('light'), S.frame.sel.control, S.frame.sel.last.light], [true, 'tint', 'tint']);
S.select('film', 'strength');
S.select('print');
eq('entering «Плёнка» selects the film, not «Сила»', [S.select('film'), S.frame.sel.control], [true, 'film']);
eq('walking the cells of «Плёнка»', [S.walk(1), S.frame.sel.control, S.walk(1), S.walk(-1), S.frame.sel.control, S.walk(-1)], [true, 'strength', false, true, 'film', false]);
S.select('texture', 'bloom');
eq('a tap on a two-faced cell selects its shown face', [S.pick('grain'), S.frame.sel.control, S.shown('grain')], [true, 'grain', 'grain']);
eq('a tap on the selected cell turns it over', [S.pick('grain'), S.frame.sel.control, S.shown('grain'), S.frame.sel.faces.grain], [true, 'grainSize', 'grainSize', 'grainSize']);
S.pick('bloom');
eq('the cell stays turned over while another is selected', [S.shown('grain'), S.frame.sel.control], ['grainSize', 'bloom']);
eq('coming back selects the face it shows', [S.pick('grain'), S.frame.sel.control], [true, 'grainSize']);
eq('another tap turns it back', [S.pick('grain'), S.frame.sel.control, S.shown('grain')], [true, 'grain', 'grain']);
eq('«Ореол» turns over to «Радиус»', [S.pick('halation'), S.pick('halation'), S.frame.sel.control, S.shown('halation')], [true, true, 'halationRadius', 'halationRadius']);
eq('a tap on a plain selected cell does nothing', [S.pick('bloom'), S.pick('bloom')], [true, false]);
S.select('texture', 'grain');
eq('↑ ↓ walk every control, second faces included', [1, 1, 1, 1, 1, 1].map(function () { S.walk(1); return S.frame.sel.control; }), ['grainSize', 'halation', 'halationRadius', 'bloom', 'vignette', 'vignette']);
eq('a control of another place is not selected there', [S.select('light', 'grain'), S.frame.sel.control], [true, 'exposure']);
eq('an unknown place', S.select('sky'), false);

// ---------------------------------------------------------------------------
group('Undo and redo');
// ---------------------------------------------------------------------------

draft();
S.reset('grain'); tick(2000);
S.select('light');
S.set('grain', G); tick(2000);
events = [];
var UP = 'Зерно ' + G0 + ' → ' + G, DOWN = 'Зерно ' + G + ' → ' + G0;
(function () {
  var undone = S.undo();
  eq('undo returns the step undone', UI.stepText(undone), UP);
  eq('the message names the step as «История» does', UI.partsText(UI.undoLine('undo', undone)), 'Отменено: ' + UP);
  eq('its arrow is a part of its own', UI.undoLine('undo', undone), [{ text: 'Отменено: Зерно ' + G0 }, { icon: 'arrow' }, { text: String(G) }]);
  eq('the messages, with the numbers of the worked example', [UI.partsText(UI.undoLine('undo', { label: { id: 'grain', from: 31, to: 35 }, state: { film: 'cs800t' } })), UI.partsText(UI.undoLine('redo', { label: { id: 'grain', from: 31, to: 35 }, state: { film: 'cs800t' } }))],
    ['Отменено: Зерно 31 → 35', 'Возвращено: Зерно 31 → 35']);
  eq('the value is back', [S.get('grain'), S.isTouched('grain')], [G0, false]);
  eq('the place and the cell that changed are selected', [S.frame.sel.place, S.frame.sel.control], ['texture', 'grain']);
  eq('events of an undo', [types(), events[2].p.kind, events[2].p.i, events[2].p.n, UI.stepText(events[2].p.step)], ['look select history', 'undo', 1, 3, UP]);
  eq('↶ and ↷', [S.canUndo(), S.canRedo()], [true, true]);
  S.select('dev'); events = [];
  var redone = S.redo();
  eq('redo', [UI.stepText(redone), UI.partsText(UI.undoLine('redo', redone)), S.get('grain'), S.frame.sel.control, S.frame.sel.place], [UP, 'Возвращено: ' + UP, G, 'grain', 'texture']);
  eq('events of a redo', [types(), events[2].p.kind], ['look select history', 'redo']);
  eq('redo at the end does nothing', [S.redo(), S.canRedo()], [null, false]);
})();
S.undo(); S.undo();
eq('undo at the start does nothing', [S.undo(), S.canUndo(), S.history().i, S.get('grain')], [null, false, 0, G]);
S.redo(); S.set('vignette', 20);
eq('a new step ends the redo branch', [S.history().steps.length, S.canRedo(), S.history().steps.map(function (s) { return UI.stepText(s); })], [3, false, ['Кадр открыт', DOWN, 'Виньетка 0 → 20']]);
tick(2000);
S.select('texture', 'grain'); S.pick('grain'); S.set('grainSize', 0.5); tick(2000); S.select('light');
(function () {
  var undone = S.undo();
  eq('undo restores the face of a two-faced cell', [UI.stepText(undone).replace(/\u00A0/g, ' '), S.frame.sel.control, S.shown('grain'), S.get('grainSize')], ['Формат 35 мм → 6×7', 'grainSize', 'grainSize', 1]);
})();
S.applyFilm('velvia50'); tick(2000); S.select('print'); S.set('lamp', 0.5); tick(2000); S.select('texture');
eq('undo across a film change', [UI.stepText(S.undo()), S.frame.sel.control, UI.stepText(S.undo()), S.film().id, S.frame.sel.place, S.frame.sel.control], ['Лампа 0 → +0,50', 'lamp', 'Плёнка Velvia 50', 'cs800t', 'film', 'film']);
eq('labels of other steps', [UI.stepText({ label: { id: 'exposure', from: 0, to: 0.3 }, state: S.frame }), plain(UI.stepText({ label: { id: 'strength', from: 100, to: 80 }, state: S.frame })),
  UI.stepText({ label: { id: 'grade', from: 0, to: 29 }, state: UI.frameNew('trix400') }), UI.stepText({ label: { id: 'temp', from: 0, to: 20 }, state: UI.frameNew('trix400') })],
  ['Экспозиция 0 → +0,30', 'Сила 100 % → 80 %', 'Градация 2 → 2½', 'Фильтр 0 → +20']);

group('Jump');
draft();
S.set('grain', G + 5); tick(2000); S.set('push', 1); tick(2000); S.set('vignette', 20); tick(2000); S.select('light'); events = [];
eq('back to step 1: the frame of that step', [UI.stepText(S.jump(1)), S.history().i, S.history().steps.length, S.get('grain'), S.get('push'), S.get('vignette')], ['Зерно ' + G + ' → ' + (G + 5), 1, 4, G + 5, 0, 0]);
eq('it selects what the last undone step changed', [S.frame.sel.place, S.frame.sel.control], ['dev', 'push']);
eq('events of a jump', [types(), events[2].p.kind], ['look select history', 'jump']);
eq('forward to step 3', [UI.stepText(S.jump(3)), S.get('vignette'), S.frame.sel.control], ['Виньетка 0 → 20', 20, 'vignette']);
eq('a jump writes no step and refuses nonsense', [S.history().steps.length, S.jump(3), S.jump(9), S.jump(-1)], [4, null, null, null]);

// ---------------------------------------------------------------------------
group('Steps on one control');
// ---------------------------------------------------------------------------

fresh();
S.set('push', 0.05); tick(500); S.set('push', 0.1); tick(700); S.set('push', 0.15);
eq('less than 800 ms apart: one step', [S.history().steps.length, UI.stepText(S.history().steps[1])], [2, 'Пуш 0 → +0,15']);
events = [];
tick(799); S.set('push', 0.2);
eq('799 ms: still the same step', [S.history().steps.length, UI.stepText(S.history().steps[1]), events[1].p.merged], [2, 'Пуш 0 → +0,20', true]);
tick(800); S.set('push', 0.25);
eq('800 ms: a new step', [S.history().steps.length, UI.stepText(S.history().steps[2])], [3, 'Пуш +0,20 → +0,25']);
tick(100); S.set('chroma', 5); tick(100); S.set('push', 0.3);
eq('another control in between: separate steps', S.history().steps.map(function (s) { return UI.stepText(s); }).slice(3), ['Насыщенность 0 → +5', 'Пуш +0,25 → +0,30']);
eq('one undo takes back the whole run', [UI.stepText(S.undo()), UI.stepText(S.undo()), UI.stepText(S.undo()), UI.stepText(S.undo()), S.get('push')], ['Пуш +0,25 → +0,30', 'Насыщенность 0 → +5', 'Пуш +0,20 → +0,25', 'Пуш 0 → +0,20', 0]);
fresh();
S.set('push', 0.05); tick(100); events = [];
eq('a run that comes back to its start leaves no step', [S.set('push', 0), S.history().steps.length, S.history().i, S.canUndo()], [0, 1, 0, false]);
eq('and its commit says so', [types(), events[1].p.merged, events[1].p.removed, UI.stepText(events[1].p.step), events[2].p.i, events[2].p.n], ['value commit history', true, true, 'Кадр открыт', 0, 1]);
fresh();
S.set('push', 0.5, true); S.commit(); tick(100); S.set('push', 1, true); S.commit();
eq('drags never melt together', S.history().steps.length, 3);
tick(100); S.set('push', 1.05);
eq('a step right after a drag is its own step', S.history().steps.length, 4);
tick(100); S.reset('push'); tick(100); S.set('push', 0.05);
eq('a reset is its own step, and so is the step after it', S.history().steps.map(function (s) { return UI.stepText(s); }).slice(4), ['Пуш +1,05 → 0', 'Пуш 0 → +0,05']);
fresh();
S.set('push', 0.05); tick(100); S.undo(); tick(100); S.set('push', 0.1); tick(100); S.set('push', 0.15);
eq('after an undo a new run begins', [S.history().steps.length, UI.stepText(S.history().steps[1])], [2, 'Пуш 0 → +0,15']);
fresh();
S.setPaper('edge'); tick(300); S.setPaper('crystal'); tick(300); S.setPaper('endura_premier');
eq('«−» «+» on «Бумага» is a run too', [S.history().steps.length, UI.stepText(S.history().steps[1])], [2, 'Бумага Premier']);
tick(100); S.setPaper('v2383');
eq('a run of papers back on the usual one leaves no step', [S.history().steps.length, S.frame.paperHand], [1, null]);
draft();
S.set('push', 0.5, true); events = [];
S.set('grain', G + 5);
eq('a step on another control ends the open gesture first', [S.history().steps.map(function (s) { return UI.stepText(s); }), types()], [['Кадр открыт', 'Пуш 0 → +0,50', 'Зерно ' + G + ' → ' + (G + 5)], 'value commit history value commit history']);
draft();
S.set('grain', G + 5, true); S.set('grain', G - 1, true);
eq('a reset joins the open gesture: one step from where the gesture began', [UI.stepText(S.reset('grain')), S.history().steps.length], ['Зерно ' + G + ' → ' + G0, 2]);

// ---------------------------------------------------------------------------
group('History cap');
// ---------------------------------------------------------------------------

fresh();
(function () {
  for (var i = 1; i <= 150; i++) { S.set('vignette', i % 2 ? 10 + (i % 50) : 70 - (i % 50)); tick(1000); }
  var h = S.history();
  eq('at most 100 steps per frame', [h.steps.length, h.i], [100, 99]);
  eq('step 0 is still «Кадр открыт»', UI.stepText(h.steps[0]), 'Кадр открыт');
  ok('the oldest change melted into it', h.steps[0].state.recipe.vignette !== 0);
  var n = 0;
  while (S.undo()) n++;
  eq('ninety-nine undos reach it', [n, S.history().i, S.canUndo()], [99, 0, false]);
  ok('the frame is the state of step 0', S.get('vignette') === h.steps[0].state.recipe.vignette);
})();

// ---------------------------------------------------------------------------
group('Resets');
// ---------------------------------------------------------------------------

draft();
S.set('halation', H1); S.set('vignette', 20); S.set('grainSize', 0.5); S.set('push', 1); tick(2000); events = [];
(function () {
  var step = S.resetPlace('texture');
  eq('«Сбросить: Фактура»', [UI.stepText(step), S.get('grain'), S.get('halation'), S.get('vignette'), S.get('grainSize'), S.placeModified('texture'), S.get('push')], ['Фактура сброшена', G0, H0, 0, D('grainSize', cs), false, 1]);
  eq('touched flags are clear', S.frame.touched, { grain: false, grainSize: false, halation: false, halationRadius: false, bloom: false });
  eq('its events', types(), 'look commit history');
  eq('«Вернуть» is an undo', [UI.stepText(S.undo()), S.get('halation'), S.get('grain'), S.isTouched('grain')], ['Фактура сброшена', H1, G, true]);
  eq('nothing to reset: no step', [S.resetPlace('print'), S.history().steps.length, S.history().i], [null, 6, 4]);
  eq('the open place by default', [S.select('dev'), UI.stepText(S.resetPlace()), S.get('push')], [true, 'Проявка сброшена', 0]);
  eq('the name of the row in «Ещё»', UI.t('more.resetPlace', { place: S.place().label }), 'Сбросить: Проявка');
})();
S.set('strength', 80); S.select('film');
eq('in «Плёнка» it resets «Сила»', [UI.stepText(S.resetPlace()), S.get('strength'), S.film().id], ['Сила сброшена', 100, 'cs800t']);
S.setPaper('edge'); S.set('density', 0.3); S.set('grade', 15);
eq('«Печать»: the usual paper returns too', [UI.stepText(S.resetPlace('print')), S.paper().id, S.get('density'), S.get('grade')], ['Печать сброшена', 'v2383', 0, 0]);
S.set('exposure', 1); S.set('temp', 12);
eq('«Свет»', [UI.stepText(S.resetPlace('light')), S.get('exposure'), S.get('temp')], ['Свет сброшен', 0, 0]);
S.applyFilm('velvia50'); S.set('lamp', 0.5);
eq('«Проектор»', [UI.stepText(S.resetPlace('print')), S.get('lamp')], ['Проектор сброшен', 0]);
fresh();
S.set('tint', -5); S.set('chroma', 10); S.set('strength', 80); S.set('density', 0.3); S.setPaper('edge'); S.set('halation', FAR_HALO); S.applyFilm('trix400'); tick(2000);
eq('«Сбросить поправки»: everything but the film', [UI.stepText(S.resetAll()), S.film().id, S.frame.paperHand, S.get('strength'), S.get('exposure'), S.get('density'), S.get('grain'), S.get('halation'), S.anyModified()], ['Поправки сброшены', 'trix400', null, 100, 0, 0, D('grain', trix), D('halation', trix), false]);
eq('also what the film hides for now', [S.frame.light.tint, S.frame.recipe.chroma], [0, 0]);
eq('nothing left to reset', [S.resetAll(), S.anyModified()], [null, false]);
eq('one undo brings all of it back', [UI.stepText(S.undo()), S.get('strength'), S.frame.paperHand, S.frame.light.tint, S.get('halation'), S.isTouched('halation')], ['Поправки сброшены', 80, 'edge', -5, FAR_HALO, true]);
fresh();
S.set('push', 1); S.saveOwn(); S.set('exposure', 1); S.set('temp', 12); tick(2000);
eq('a full reset under an applied own recipe: the light goes', [UI.stepText(S.resetAll()), S.get('exposure'), S.get('temp')], ['Поправки сброшены', 0, 0]);
eq('and so do its corrections: the frame is no longer the own recipe', [S.frame.ownId, S.get('push'), S.applied()], [null, 0, 'cs800t']);
fresh();
S.reset('grain'); S.reset('exposure'); S.saveOwn(); S.set('exposure', 1); tick(2000);
eq('an own recipe without corrections stays applied through a full reset', [UI.stepText(S.resetAll()), S.frame.ownId, S.get('exposure')], ['Поправки сброшены', 1, 0]);

// A touched value that a film change leaves on the new film's default: not modified, still
// the user's own. A reset gives it back to the film: a real step, read without an arrow.
(function () {
  var other = FilmLab.films.filter(function (f) { return D('grain', f) !== D('grain', cs); })[0];
  fresh(); S.select('texture', 'grain');
  S.set('grain', D('grain', other)); tick(2000); S.applyFilm(other.id); tick(2000);
  eq('a touched value on the new film\'s default', [S.get('grain') === D('grain', other), S.isTouched('grain'), S.isModified('grain'), plain(S.read('grain').word)], [true, true, false, 'как у плёнки']);      // the word follows the value
  var n = S.history().steps.length, step = S.reset('grain');
  eq('reset gives it back to the film: one step', [S.history().steps.length - n, S.isTouched('grain'), plain(S.read('grain').word), S.get('grain') === D('grain', other)], [1, false, 'как у плёнки', true]);
  eq('its label has no arrow from a number to itself', [UI.stepLabel(step), UI.partsText(UI.undoLine('undo', step))], [[{ text: 'Зерно ' + D('grain', other) }], 'Отменено: Зерно ' + D('grain', other)]);
  eq('undo makes the value the user\'s own again', [UI.stepText(S.undo()), S.isTouched('grain'), S.get('grain') === D('grain', other)], ['Зерно ' + D('grain', other), true, true]);
  eq('a second reset of an untouched default does nothing', [S.redo() === step, S.reset('grain'), S.history().steps.length - n], [true, null, 1]);
})();
eq('a step label whose two values differ keeps its arrow', UI.stepLabel({ label: { id: 'grain', from: 31, to: 35 }, state: { film: 'cs800t' } }), [{ text: 'Зерно 31' }, { icon: 'arrow' }, { text: '35' }]);
eq('two grades that read the same half grade: one reading', UI.stepText({ label: { id: 'grade', from: 50, to: 56 }, state: { film: 'trix400' } }), 'Градация 3');

// ---------------------------------------------------------------------------
group('Pasted recipe');
// ---------------------------------------------------------------------------

fresh();
(function () {
  var source = UI.frameNew('gold200');
  UI.frameSet(source, 'push', 1); UI.frameSet(source, 'paper', 'crystal'); UI.frameSet(source, 'halation', FAR_HALO); UI.frameSet(source, 'strength', 70);
  var text = UI.recipe.text(source);
  events = [];
  var r = S.paste(text + '\nчто-то: 1');
  eq('one step «Рецепт из текста», unknown lines counted', [r.understood, r.skipped, UI.stepText(r.step), S.history().steps.length], [13, 1, 'Рецепт из текста', 2]);
  eq('the recipe is the pasted one', [S.film().id, S.paper().id, S.get('push'), S.get('halation'), S.get('strength'), S.get('grain'), S.isTouched('grain'), S.isTouched('halation')], ['gold200', 'crystal', 1, FAR_HALO, 70, D('grain', gold), false, true]);
  eq('the light stays with the frame', S.get('exposure'), 0.3);
  eq('its events', types(), 'look commit history');
  eq('the notes', [UI.t('paste.ok'), UI.t('paste.skipped', { n: r.skipped })], ['Рецепт применён', 'Не разобрано строк: 1']);
  eq('the same text again changes nothing', [S.paste(text).step, S.history().steps.length], [null, 2]);
  eq('nothing understood: nothing changes', [S.paste('привет'), S.history().steps.length], [{ understood: 0, skipped: 1, step: null }, 2]);
  var mine = S.saveOwn();
  eq('the text of the applied own recipe changes nothing and keeps it applied', [S.paste(UI.recipe.text(S.frame)).step, S.frame.ownId, S.history().steps.length], [null, mine.id, 2]);
  eq('a pasted value that differs lets go of the own recipe', [UI.stepText(S.paste('виньетка: 7').step), S.frame.ownId, S.get('vignette')], ['Рецепт из текста', null, 7]);
  S.undo(); S.deleteOwn(mine.id); tick(2000);
  eq('one undo takes the whole recipe back', [UI.stepText(S.undo()), S.film().id, S.formula().text], ['Рецепт из текста', 'cs800t', OPEN]);
})();

// ---------------------------------------------------------------------------
group('Holds and other looks');
// ---------------------------------------------------------------------------

draft();
S.set('strength', 80); S.set('density', 0.3); S.setPaper('edge'); S.set('halation', FAR_HALO); S.set('grainSize', 0.5);
(function () {
  var before = JSON.stringify(S.frame), steps = S.history().steps.length;
  eq('without «Зерно»', UI.toEngine(UI.frameWithout(S.frame, 'control', 'grain')).params.grain, 0);
  eq('without «Формат»: ×1', UI.toEngine(UI.frameWithout(S.frame, 'control', 'grainSize')).params.grainSize, 1);
  eq('without «Сила»: 100 %', UI.toEngine(UI.frameWithout(S.frame, 'control', 'strength')).strength, 1);
  eq('without «Бумага»: the usual paper', UI.toEngine(UI.frameWithout(S.frame, 'control', 'paper')).paper.id, 'v2383');
  var t = UI.toEngine(UI.frameWithout(S.frame, 'place', 'texture')).params;
  eq('without «Фактура»', [t.grain, t.grainSize, t.halation, t.halationRadius, t.bloom, t.vignette], [0, 1, 0, 1, 0, 0]);
  var p = UI.toEngine(UI.frameWithout(S.frame, 'place', 'print'));
  eq('without «Печать»', [p.paper.id, p.params.print, p.params.grade, p.params.grain], ['v2383', 0, 0, G / 100]);
  eq('without «Свет»', UI.toEngine(UI.frameWithout(S.frame, 'place', 'light')).params.exposure, 0);
  ok('a hold changes nothing', JSON.stringify(S.frame) === before && S.history().steps.length === steps);

  var peek = S.lookFor('gold200');
  eq('a film peek: that film, its paper, the values applying it would give', [peek.film.id, peek.paper.id, peek.params.grain, peek.params.halation, peek.params.bloom, peek.params.halationRadius, peek.params.print, peek.strength],
    ['gold200', 'edge', G / 100, FAR_HALO / 100, D('bloom', gold) / 100, D('halationRadius', gold), -0.3, 0.8]);
  eq('the other spellings of a look', [S.lookFor({ film: 'gold200' }).film.id, S.lookFor('agfa'), S.lookFor({ own: 4 }), S.lookFor('own:4'), S.lookFor(null)], ['gold200', null, null, null, null]);
  var bw = S.lookFor('trix400');
  eq('a b/w thumbnail gets tint and chroma 0', [bw.params.tint, bw.params.chroma, bw.paper.id], [0, 0, 'multigrade']);
  eq('a slide thumbnail has no paper', S.lookFor('velvia50').paper, null);
  ok('a peek changes nothing either', JSON.stringify(S.frame) === before);
})();

// ---------------------------------------------------------------------------
group('Strip and own recipes');
// ---------------------------------------------------------------------------

draft(); events = [];
eq('the applied look', [S.applied(), S.onStrip(), S.onStrip('ektar100')], ['cs800t', true, false]);
eq('«На ленту»', [S.toggleStrip('ektar100'), S.onStrip('ektar100'), events[0].type, events[0].p], [true, true, 'strip', { entry: 'ektar100', on: true }]);
eq('«На ленте»: off again', [S.toggleStrip('ektar100'), S.onStrip('ektar100')], [false, false]);
eq('the applied film by default', [S.toggleStrip(), S.onStrip('cs800t'), S.toggleStrip(), S.onStrip('cs800t')], [false, false, true, true]);
eq('an unknown film is refused', [S.toggleStrip('agfa'), S.toggleStrip('own:7')], [null, null]);
eq('the notes of the strip', [plain(UI.t('strip.on', { short: gold.short })), plain(UI.t('strip.off', { short: gold.short }))], ['Gold 200 — на ленте', 'Gold 200 убрана с ленты']);
(function () {
  S.set('push', 1); S.setPaper('edge'); tick(2000); events = [];
  var own = S.saveOwn();
  eq('«Сохранить как свою»: the smallest free number', [own.id, own.name, own.film, own.paperHand, own.recipe.push, own.touched.grain], [1, 'Своя 1', 'cs800t', 'edge', 1, true]);
  eq('the frame carries it', [S.frame.ownId, S.applied(), events[0].type, events[0].p], [1, 'own:1', 'own', { id: 1, kind: 'saved' }]);
  eq('the note', UI.t('own.saved', { name: own.name }), 'Сохранена: Своя 1');
  eq('saving writes no step', S.history().steps.length, 3);
  S.set('push', 0.5);
  eq('the next change of a recipe value lets go of it', [S.frame.ownId, S.applied()], [null, 'cs800t']);
  var second = S.saveOwn(), third = S.saveOwn();
  eq('numbers go up', [second.id, third.id, S.own().map(function (o) { return o.name; })], [2, 3, ['Своя 1', 'Своя 2', 'Своя 3']]);
  S.toggleStrip('own:2');
  S.applyFilm('velvia50'); S.set('exposure', -1); tick(2000); events = [];
  var step = S.applyOwn(1);
  eq('applying an own recipe: one step with its name', [UI.stepText(step), step.sel, types()], ['Своя 1', { place: 'film', control: 'film' }, 'look commit history']);
  eq('exactly the recipe is replaced', [S.film().id, S.paper().id, S.get('push'), S.frame.ownId, S.applied()], ['cs800t', 'edge', 1, 1, 'own:1']);
  eq('the light stays', S.get('exposure'), -1);
  eq('applying it again does nothing', S.applyOwn(1), null);
  eq('applyFilm takes an own entry too', [S.applyFilm('own:2') !== null, S.frame.ownId, S.get('push')], [true, 2, 0.5]);
  S.set('exposure', 0);
  eq('a change of the light keeps the link', S.frame.ownId, 2);
  var look = S.lookFor({ own: 1 });
  eq('the look of an own recipe uses its own values', [look.film.id, look.paper.id, look.params.push, look.params.exposure], ['cs800t', 'edge', 1, 0]);
  events = [];
  var token = S.deleteOwn(2);
  eq('«Удалить»', [S.own().map(function (o) { return o.id; }), S.onStrip('own:2'), S.frame.ownId, types()], [[1, 3], false, null, 'own strip']);
  eq('the message', UI.t('own.deleted', { name: token.own.name }), 'Своя 2 удалена');
  eq('the smallest free number is taken again', S.saveOwn().id, 2);
  S.deleteOwn(2);
  eq('«Вернуть» restores it, on the strip too', [S.restoreOwn(token), S.own().map(function (o) { return o.id; }), S.onStrip('own:2'), S.frame.ownId], [true, [1, 2, 3], true, 2]);
  eq('restoring twice is refused', S.restoreOwn(token), false);
  eq('deleting an unknown one', S.deleteOwn(9), null);
  S.applyOwn(3); tick(2000); S.set('push', 0); tick(2000); S.deleteOwn(3);
  S.undo();
  eq('undo into a state whose own recipe is gone drops the link', [S.frame.ownId, S.get('push')], [null, 0.5]);
  // a number is reused after a delete: an old step must not pass for the new recipe of that number
  fresh();
  S.set('push', 1); var first = S.saveOwn(); tick(2000);
  S.set('push', 0.5); tick(2000); S.deleteOwn(first.id);
  S.set('vignette', 30); var second = S.saveOwn();
  eq('the smallest free number is the deleted one', [second.id, second.recipe.vignette, second.recipe.push], [first.id, 30, 0.5]);
  S.undo(); S.undo();
  eq('a step that carried the deleted recipe does not pass for its namesake', [S.get('push'), S.get('vignette'), S.frame.ownId, S.applied()], [1, 0, null, 'cs800t']);
  S.redo(); S.redo();
  eq('and the step of the new one carries it', [S.get('vignette'), S.frame.ownId, S.applied()], [30, second.id, 'own:' + second.id]);
})();

// ---------------------------------------------------------------------------
group('New photo');
// ---------------------------------------------------------------------------

draft();
S.set('push', 1); S.set('temp', 12); S.setPaper('edge'); S.select('print', 'density'); S.setView({ zoom: 2, cx: 0.3, cy: 0.6 }); tick(2000); events = [];
eq('a demo frame never opened', [S.openFrame('golden'), S.frameId, events.length, events[0].type, events[0].p], [true, 'golden', 1, 'frame', { id: 'golden', prev: 'night', source: null, fresh: true }]);
eq('opens as shot: nothing comes from the frame just left', [S.frame, S.formula().text], [UI.frameNew('none'), 'ОРИГИНАЛ']);
eq('neutral light, fitted view, fresh history', [S.frame.light, S.view(), S.history().steps.length, UI.stepText(S.history().steps[0]), S.canUndo()], [{ exposure: 0, temp: 0, tint: 0 }, { zoom: 1, cx: 0.5, cy: 0.5 }, 1, 'Кадр открыт', false]);
eq('the tape is open', [S.frame.sel.place, S.frame.sel.control], ['film', 'film']);
S.applyFilm('velvia50'); S.set('push', -1);
eq('a demo frame seen before reopens in its own state', [S.openFrame('night'), S.film().id, S.get('push'), S.get('temp'), S.view(), S.history().steps.length, events[events.length - 1].p.fresh], [true, 'cs800t', 1, 12, { zoom: 2, cx: 0.3, cy: 0.6 }, 4, false]);
eq('and so does the other', [S.openFrame('golden'), S.film().id, S.get('push'), S.history().steps.length], [true, 'velvia50', -1, 3]);
eq('opening the frame that is open does nothing', S.openFrame('golden'), false);
eq('no own photo yet', [S.openFrame('own'), S.ownPhoto()], [false, null]);
(function () {
  var source = { base: { fake: 'bitmap' }, width: 4096, height: 2731 };
  events = [];
  eq('an own photo', [S.openFrame('own', source), S.frameId, S.ownPhoto()], [true, 'own', { width: 4096, height: 2731 }]);
  ok('the source reaches the listeners untouched', events[0].p.source === source && events[0].p.fresh === true && events[0].p.prev === 'golden');
  eq('opens as shot too', [S.frame, S.history().steps.length], [UI.frameNew('none'), 1]);
  S.applyFilm('trix400'); S.set('exposure', 1);
  eq('the last demo frame is remembered', S.lastDemo, 'golden');
  S.openFrame('night');
  eq('the own photo held in memory reopens as it was left', [S.openFrame('own'), S.film().id, S.get('exposure'), S.history().steps.length], [true, 'trix400', 1, 3]);
  eq('another own photo opens as shot, whatever the one before has', [S.openFrame('own', { base: {}, width: 800, height: 600 }), S.film().id, S.get('exposure'), S.history().steps.length, S.ownPhoto()], [true, 'none', 0, 1, { width: 800, height: 600 }]);
  tick(1000);
  var stored = JSON.parse(mem['proyavka.v1']);
  eq('own photos are not stored: the store names the last demo frame', [stored.frame, Object.keys(stored.frames).sort()], ['night', ['golden', 'night']]);
  events = [];
  eq('a lost own photo: back to the last demo frame', [S.closeOwn(), S.frameId, S.ownPhoto(), S.frames.own, events[0].p], [true, 'night', null, undefined, { id: 'night', prev: 'own', source: null, fresh: false }]);
  eq('nothing more to close', S.closeOwn(), false);
})();

// ---------------------------------------------------------------------------
group('«Оригинал»');
// ---------------------------------------------------------------------------

(function () {
  var BARE = { film: 'none', paperHand: null, ownId: null, strength: 100, light: { exposure: 0, temp: 0, tint: 0 },
    recipe: { push: 0, chroma: 0, print: 0, grade: 0, grain: 0, grainSize: 1, halation: 0, halationRadius: 1, bloom: 0, vignette: 0 },
    touched: { grain: false, grainSize: false, halation: false, halationRadius: false, bloom: false } };
  function kept(f) { f = UI.frameCopy(f); delete f.sel; return f; }

  ok('it is not a film of the catalogue', FilmLab.films.length === 20 && FilmLab.filmById('none') === null && UI.NONE === 'none');
  var rec = UI.filmOf('none');
  eq('yet it has a record where a film stands', [rec.id, rec.name, rec.short, rec.code, rec.type, rec.paper, rec.papers], ['none', 'Оригинал', 'Оригинал', 'ОРИГИНАЛ', 'none', null, []]);
  eq('UI.filmOf knows the films and nothing else', [UI.filmOf('gold200') === gold, UI.filmOf(gold) === gold, UI.filmOf('agfa'), UI.filmOf(null)], [true, true, null, null]);

  // the table
  eq('the five places stay, the other four have nothing', UI.places('none').map(function (p) { return [p.id, p.label, p.controls.slice(), p.cells.map(function (c) { return c.id; }), p.first, p.note]; }),
    [['film', 'Плёнка', ['film'], ['film'], 'film', null], ['light', 'Свет', [], [], null, null], ['dev', 'Проявка', [], [], null, null], ['print', 'Печать', [], [], null, null], ['texture', 'Фактура', [], [], null, null]]);
  eq('no control but the film is there', UI.ids.controls.filter(function (id) { return UI.control(id, 'none').available; }), ['film']);

  // the frame
  eq('the frame is the photo as shot', kept(UI.frameNew('none')), BARE);
  var f = UI.frameNew('none');
  UI.ids.controls.forEach(function (id) { UI.frameSet(f, id, id === 'paper' ? 'edge' : 1); });
  eq('no value can be written into it', f, UI.frameNew('none'));
  eq('nothing is modified in it', UI.ids.controls.filter(function (id) { return UI.frameModified(f, id); }).concat(UI.ids.places.filter(function (id) { return UI.placeModified(f, id); })), []);
  eq('a hold without a control or a place shows the same', [UI.frameWithout(f, 'control', 'grain'), UI.frameWithout(f, 'place', 'light'), UI.frameWithout(f, 'place', 'film')], [f, f, f]);
  eq('stored data with it is read as that frame, whatever else it holds', UI.frameNormal({ film: 'none', paperHand: 'edge', ownId: 3, strength: 40, light: { exposure: 1 }, recipe: { grain: 50, vignette: 30 }, touched: { grain: true }, sel: { place: 'light', control: 'exposure' } }), UI.frameNew('none'));
  var e = UI.toEngine(f);
  eq('the engine gets a valid film at strength 0 and neutral parameters', [e.film === FilmLab.films[0], e.paper === FilmLab.paperById(e.film.paper), e.strength, e.params],
    [true, true, 0, { exposure: 0, temp: 0, tint: 0, push: 0, chroma: 0, print: 0, grade: 0, grain: 0, grainSize: 1, halation: 0, halationRadius: 1, bloom: 0, vignette: 0 }]);
  eq('the formula', UI.formula(f), { text: 'ОРИГИНАЛ', parts: [{ id: 'film', lead: '', text: 'ОРИГИНАЛ', tail: '' }] });
  eq('the cell of the film', [UI.fmt.cell('film', 'none'), UI.fmt.code('film', 'none'), UI.fmt.read('film', 'none')], ['Оригинал', 'ОРИГИНАЛ', { num: 'Оригинал', word: '' }]);

  // choosing it
  draft(); S.setPaper('edge'); S.set('temp', 12); S.set('strength', 60); tick(2000);
  S.select('texture', 'grainSize');
  var was = kept(S.frame), n = S.history().steps.length;
  events = [];
  eq('choosing it is one step named «Оригинал»', [UI.stepText(S.applyFilm('none')), S.history().steps.length], ['Оригинал', n + 1]);
  eq('nothing of the development and of the light is left', kept(S.frame), BARE);
  eq('the tape is open, whatever was', [S.frame.sel.place, S.frame.sel.control, types()], ['film', 'film', 'look select commit history']);
  eq('its events', [events[0].p, events[2].p.step.sel, S.applied(), S.film() === rec, S.paper()], [{ film: 'none', paper: null }, { place: 'film', control: 'film' }, 'none', true, null]);
  eq('again: nothing', [S.applyFilm('none'), S.set('film', 'none'), S.history().steps.length], [null, 'none', n + 1]);
  S.undo();
  eq('undo brings the development back', [kept(S.frame), S.frame.sel.control], [was, 'film']);
  eq('redo takes it away again', [UI.stepText(S.redo()), kept(S.frame)], ['Оригинал', BARE]);

  // a frame without a film
  tick(2000); events = [];
  eq('the other places do not open', ['light', 'dev', 'print', 'texture'].map(function (p) { return S.select(p); }).concat(S.select('light', 'exposure'), S.select('film', 'strength'), S.pick('grain'), S.walk(1), S.walk(-1)), [false, false, false, false, false, false, false, false, false]);
  eq('nothing can be set, reset or picked', [S.set('exposure', 1), S.set('grain', 40, true), S.commit(), S.set('strength', 50), S.setPaper('edge'), S.reset('grain'), S.reset('paper'), S.resetPlace(), S.resetPlace('light'), S.resetAll()], [0, 0, null, 100, null, null, null, null, null, null]);
  eq('it is no own recipe and no entry of the strip', [S.saveOwn(), S.toggleStrip(), S.toggleStrip('none'), S.onStrip(), S.strip().indexOf('none')], [null, null, null, false, -1]);
  eq('and nobody hears of any of it', [types(), kept(S.frame), S.anyModified()], ['', BARE, false]);

  // to a film and to an own recipe
  eq('a film comes with its defaults', [UI.stepText(S.applyFilm('gold200')), kept(S.frame)], ['Плёнка Gold 200', kept(UI.frameNew('gold200'))]);
  S.setPaper('crystal'); S.set('push', 1); S.set('exposure', 0.5); var mine = S.saveOwn(); tick(2000);
  S.applyFilm('none'); S.applyOwn(mine.id);
  eq('an own recipe comes as ever, the light stays neutral', [S.applied(), S.paper().id, S.get('push'), S.get('exposure')], ['own:' + mine.id, 'crystal', 1, 0]);
  eq('the look of the original for the small pictures', [S.lookFor('none').strength, S.lookFor({ film: 'none' }).params.exposure, S.lookFor('gold200').strength], [0, 0, 1]);

  // as text
  eq('the recipe as text', UI.recipe.text(UI.frameNew('none')), 'Darkslide · рецепт\nплёнка: Оригинал');
  eq('no light under it, no facts on a card', [UI.recipe.lightLines(UI.frameNew('none')), UI.recipe.facts(UI.frameNew('none'))], [[], []]);
  S.applyFilm('trix400'); S.set('exposure', 1); tick(2000);
  eq('pasted, it takes the film away; lines after it change nothing', [S.paste('плёнка: Оригинал\nзерно: 35').understood, kept(S.frame)], [2, BARE]);
  eq('a recipe without a film has nothing to land on', [S.paste('зерно: 35').step, kept(S.frame)], [null, BARE]);
  S.paste('плёнка: Tri-X 400\nзерно: 97');
  eq('one with a film does', [S.film().id, S.get('grain')], ['trix400', 97]);

  // stored
  S.applyFilm('none'); tick(1000);
  var stored = JSON.parse(mem['proyavka.v1']);
  eq('it is stored as a film is', stored.frames.night.film, 'none');
  stored.own.push({ id: 7, name: 'Своя 7', film: 'none' });
  stored.strip.push('none', 'own:7');
  stored.frames.night.recipe.grain = 50;
  fresh(stored);
  eq('and read back in its one form; as an own recipe or an entry of the strip it is dropped', [kept(S.frame), S.own().map(function (o) { return o.id; }), S.strip().indexOf('none'), S.strip().indexOf('own:7')], [BARE, [mine.id], -1, -1]);
  S.applyFilm('gold200'); S.applyFilm('none');
  var snap = JSON.parse(JSON.stringify(S.dump()));
  eq('a history through it survives a hot reload', [S.load(snap).from, S.history().steps.length, UI.stepText(S.undo()), S.film().id, S.undo() && S.film().id], ['hot', 3, 'Оригинал', 'gold200', 'none']);
})();

// ---------------------------------------------------------------------------
group('Events find the state complete');
// ---------------------------------------------------------------------------

// Whatever a listener reads at the first event of a call is what the call leaves behind:
// frame, selection, history, strip, own recipes, settings.
(function () {
  function digest() {
    var h = S.history();
    return JSON.stringify({
      id: S.frameId, frame: S.frame, frames: Object.keys(S.frames), i: h.i, n: h.steps.length,
      labels: h.steps.map(function (st) { return UI.stepText(st); }), undo: S.canUndo(), redo: S.canRedo(),
      formula: S.formula().text, strip: S.strip(), own: S.own(), applied: S.applied(), settings: S.settings, photo: S.ownPhoto()
    });
  }
  var seen = [];
  var removers = ['frame', 'value', 'look', 'select', 'commit', 'history', 'strip', 'own', 'setting'].map(function (type) {
    return UI.on(type, function () { seen.push({ type: type, digest: digest() }); });
  });
  var early = [], silent = [], n = 0;
  function call(name, fn, quiet) {
    seen = [];
    fn();
    var after = digest();
    n++;
    if (!seen.length && !quiet) silent.push(name);
    seen.forEach(function (e) { if (e.digest !== after) early.push(name + ' at ' + e.type); });
  }
  fresh();
  var papers = UI.papersOf(cs).map(function (x) { return x.id; }), otherPaper = papers.filter(function (id) { return id !== cs.paper; })[0];
  var token = null, text = UI.recipe.text(UI.frameWith(UI.frameNew('portra400'), 'vignette', 40));
  call('a live value', function () { S.set('grain', FAR_GRAIN, true); });
  call('commit', function () { S.commit(); });
  call('a live value again', function () { S.set('grain', 50, true); });
  call('cancel', function () { S.cancel(); });
  call('a discrete step', function () { tick(2000); S.set('halation', off('halation', cs, -10)); });
  call('a step that joins the run', function () { tick(100); S.set('halation', off('halation', cs, -20)); });
  call('a run that comes back', function () { tick(100); S.set('halation', D('halation', cs)); });
  call('a live value on another control', function () { tick(2000); S.set('bloom', off('bloom', cs, 20), true); });
  call('a discrete step inside that gesture', function () { S.set('bloom', off('bloom', cs, 30)); });
  call('reset of a value', function () { tick(2000); S.reset('grain'); });
  call('a paper by hand', function () { tick(2000); S.setPaper(otherPaper); });
  call('reset of the paper', function () { tick(2000); S.reset('paper'); });
  call('select a control', function () { S.select('print', 'paper'); });
  call('film change that moves the selection', function () { S.applyFilm('velvia50'); });
  call('undo', function () { S.undo(); });
  call('redo', function () { S.redo(); });
  call('jump', function () { S.jump(1); });
  call('film change', function () { S.applyFilm('gold200'); });
  call('pick a cell', function () { S.pick('grain'); });
  call('turn the cell over', function () { S.pick('grain'); });
  call('walk', function () { S.walk(1); });
  call('select a place', function () { S.select('light'); });
  call('a step to reset', function () { S.set('vignette', 20); });
  call('a place reset', function () { tick(2000); S.resetPlace('texture'); });
  call('pasted recipe', function () { S.paste(text); });
  call('save an own recipe', function () { S.saveOwn(); });
  call('onto the strip', function () { S.toggleStrip(); });
  call('delete it', function () { token = S.deleteOwn(1); });
  call('restore it', function () { S.restoreOwn(token); });
  call('full reset', function () { S.resetAll(); });
  call('apply the own recipe', function () { S.applyOwn(1); });
  call('off the strip', function () { S.toggleStrip('own:1'); });
  call('another frame', function () { S.openFrame('golden'); });
  call('an own photo', function () { S.openFrame('own', { base: {}, width: 30, height: 20 }); });
  call('back to a demo frame', function () { S.openFrame('night'); });
  call('the own photo lost while another frame is shown', function () { S.closeOwn(); }, true);
  call('an own photo again', function () { S.openFrame('own', { base: {}, width: 30, height: 20 }); });
  call('the own photo lost while it is shown', function () { S.closeOwn(); });
  call('a setting', function () { S.setting('histogram', true); });
  call('a hint', function () { S.hintDone('fine'); });
  eq('no listener sees a half-made state (' + n + ' calls)', early, []);
  eq('and each of these calls says something', silent, []);

  // A call that finds a gesture open ends it first, exactly as commit() would, and says so;
  // then it does its own work. Listeners see those two complete states and nothing between.
  var wrong = [], cases = 0;
  function interrupted(name, action) {
    function prepare() { fresh(); S.select('texture'); S.set('vignette', 15); tick(2000); S.saveOwn(); tick(2000); S.set('grain', 60, true); }
    prepare(); S.commit();
    var committed = digest();
    action();
    var done = digest();
    prepare();
    seen = [];
    action();
    cases++;
    var line = seen.map(function (e) { return e.type; }).join(' ');
    if (line.indexOf('value commit history') !== 0) wrong.push(name + ': begins with "' + line + '"');
    seen.forEach(function (e, k) { if (e.digest !== (k < 3 ? committed : done)) wrong.push(name + ' at ' + e.type + ' (' + k + ')'); });
    if (digest() !== done) wrong.push(name + ': ends elsewhere than after an explicit commit');
  }
  interrupted('select', function () { S.select('light'); });
  interrupted('another control, live', function () { S.set('bloom', 70, true); });
  interrupted('another control, a discrete step', function () { S.set('bloom', 70); });
  interrupted('reset of another control', function () { S.reset('vignette'); });
  interrupted('film change', function () { S.applyFilm('gold200'); });
  interrupted('paper', function () { S.setPaper(otherPaper); });
  interrupted('own recipe', function () { S.applyOwn(1); });
  interrupted('place reset', function () { S.resetPlace('texture'); });
  interrupted('full reset', function () { S.resetAll(); });
  interrupted('pasted recipe', function () { S.paste(text); });
  interrupted('undo', function () { S.undo(); });
  interrupted('jump', function () { S.jump(0); });
  interrupted('save an own recipe', function () { S.saveOwn(); });
  interrupted('another frame', function () { S.openFrame('golden'); });
  interrupted('an own photo', function () { S.openFrame('own', { base: {}, width: 30, height: 20 }); });
  eq('a call that finds a gesture open commits it first, then works (' + cases + ' cases)', wrong, []);
  removers.forEach(function (f) { f(); });
})();

// ---------------------------------------------------------------------------
group('Settings');
// ---------------------------------------------------------------------------

fresh(); events = [];
eq('set and read', [S.setting('ruler', 'needle'), S.setting('ruler'), S.settings.ruler, events[0].type, events[0].p], [true, 'needle', 'needle', 'setting', { key: 'ruler', v: 'needle' }]);
eq('the same value again: no event', [S.setting('ruler', 'needle'), events.length], [false, 1]);
eq('values that make no sense are refused', [S.setting('ruler', 'wheel'), S.setting('textScale', 2), S.setting('exportEdge', 999), S.setting('exportType', 'gif'), S.setting('click', 'yes'), S.setting('exportSeq', -1), S.setting('unknown', 1), S.settings.ruler], [false, false, false, false, false, false, false, 'needle']);
eq('every setting', [S.setting('click', true), S.setting('histogram', true), S.setting('exportEdge', 2048), S.setting('exportType', 'png'), S.setting('exportSeq', 7), S.setting('textScale', 1.3), S.setting('check', true)], [true, true, true, true, true, true, true]);
eq('hints are marked once', [S.hintSeen('hold'), S.hintDone('hold'), S.hintSeen('hold'), S.hintSeen('fine'), S.settings.hints], [false, undefined, true, false, { hold: true }]);
(function () { var n = events.length; S.hintDone('hold'); eq('marking twice says nothing', events.length, n); })();

// ---------------------------------------------------------------------------
group('Persistence');
// ---------------------------------------------------------------------------

fresh(); writes = 0;
S.set('grain', FAR_GRAIN);
tick(399);
eq('nothing is written before 400 ms', [writes, mem['proyavka.v1']], [0, undefined]);
tick(1);
eq('written 400 ms after the commit', writes, 1);
(function () {
  var stored = JSON.parse(mem['proyavka.v1']);
  eq('the shape of the store', [stored.v, stored.frame, Object.keys(stored).sort(), Object.keys(stored.frames), stored.frames.night.recipe.grain, stored.strip, stored.own, Object.keys(stored.settings).sort()],
    [1, 'night', ['frame', 'frames', 'own', 'settings', 'strip', 'v'], ['night'], FAR_GRAIN, ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400'], [],
      ['check', 'click', 'exportEdge', 'exportSeq', 'exportType', 'hints', 'histogram', 'ruler', 'textScale']]);
  ok('no history and no view in storage', mem['proyavka.v1'].indexOf('steps') < 0 && mem['proyavka.v1'].indexOf('zoom') < 0);
})();
writes = 0;
S.set('grain', FAR_GRAIN - 1); tick(300); S.set('grain', FAR_GRAIN - 2); tick(300); S.set('grain', FAR_GRAIN - 3); tick(399);
eq('the timer restarts with every change', writes, 0);
tick(1);
eq('one write for the lot', writes, 1);
writes = 0;
S.setting('histogram', true); tick(400);
eq('a setting is written too', [writes, JSON.parse(mem['proyavka.v1']).settings.histogram], [1, true]);
writes = 0;
S.select('dev'); tick(400);
eq('and the selection', [writes, JSON.parse(mem['proyavka.v1']).frames.night.sel.place], [1, 'dev']);
writes = 0;
S.set('exposure', 1); tick(300); S.set('exposure', 1.2, true); tick(5000);
eq('nothing is written while a gesture is open', writes, 0);
S.commit(); tick(400);
eq('it is written after the gesture', [writes, JSON.parse(mem['proyavka.v1']).frames.night.light.exposure], [1, 1.2]);
writes = 0; tick(5000);
eq('nothing changes: nothing is written', writes, 0);
S.set('temp', 5); S.flush();
eq('flush writes at once', [writes, JSON.parse(mem['proyavka.v1']).frames.night.light.temp], [1, 5]);

(function () {
  fresh();
  S.set('halation', FAR_HALO); S.setPaper('edge'); S.applyFilm('gold200'); S.select('print', 'grade'); S.pick('grain'); S.pick('grain'); S.select('dev');
  S.openFrame('golden'); S.applyFilm('trix400'); S.set('grade', 56); S.set('temp', 20);
  S.toggleStrip('ektar100'); S.saveOwn(); S.toggleStrip('own:1');
  S.setting('ruler', 'needle'); S.setting('textScale', 1.15); S.setting('exportSeq', 12); S.hintDone('peek');
  tick(400);
  var before = { frameId: S.frameId, frames: JSON.parse(JSON.stringify(S.frames)), strip: S.strip(), own: S.own(), settings: JSON.parse(JSON.stringify(S.settings)) };
  var raw = mem['proyavka.v1'];
  timers = [];
  var info = S.load({});
  eq('a reload reads storage', info, { from: 'storage', lostOwn: false, ui: { hidden: false, view: null } });
  eq('round trip: frame states, strip, own recipes, settings', { frameId: S.frameId, frames: JSON.parse(JSON.stringify(S.frames)), strip: S.strip(), own: S.own(), settings: JSON.parse(JSON.stringify(S.settings)) }, before);
  eq('histories start afresh', [S.history().steps.length, S.canUndo(), UI.stepText(S.history().steps[0])], [1, false, 'Кадр открыт']);
  eq('the other frame is there too', [S.openFrame('night'), S.film().id, S.paper().id, S.frame.paperHand, S.get('halation'), S.frame.sel.place, S.shown('grain')], [true, 'gold200', 'edge', 'edge', FAR_HALO, 'dev', 'grainSize']);
  tick(400);
  ok('writing again gives the same frames', JSON.stringify(JSON.parse(mem['proyavka.v1']).frames) === JSON.stringify(JSON.parse(raw).frames));
})();

group('Persistence, damaged data');
(function () {
  var good = { v: 1, frame: 'golden',
    frames: {
      night: { film: 'agfa_vista', paperHand: null, ownId: null, strength: 50, light: { exposure: 1, temp: 0, tint: 0 }, recipe: {}, touched: {}, sel: { place: 'dev', control: 'push' } },
      golden: { film: 'gold200', paperHand: 'carton', ownId: 5, strength: 250, light: { exposure: -9, temp: 'warm', tint: 3.4 },
                recipe: { push: 0.333, chroma: 10, print: 5, grade: -300, grain: FAR_GRAIN, grainSize: 9, halation: 77, halationRadius: 1.2, bloom: 50, vignette: null },
                touched: { grain: true, halationRadius: true }, sel: { place: 'print', control: 'tint', last: { light: 'grain' } } },
      target: 'rubbish'
    },
    strip: ['portra400', 'agfa_vista', 'own:1', 'own:9', 'portra400', 7],
    own: [{ id: 1, name: 'Своя 1', film: 'cs800t', paperHand: 'edge', strength: 100, recipe: { grain: 50 }, touched: { grain: true } },
          { id: 2, name: 'Своя 2', film: 'agfa_vista', paperHand: null, strength: 100, recipe: {}, touched: {} },
          { id: 1, name: 'дубль', film: 'cs800t' }, { id: 'x' }, null],
    settings: { ruler: 'wheel', click: 'yes', histogram: true, exportEdge: 1280, exportType: 'gif', exportSeq: 4, textScale: 1.15, check: 1, hints: { hold: true, fine: 'maybe' }, extra: 1 } };
  eq('damaged data are read', fresh(good), { from: 'storage', lostOwn: false, ui: { hidden: false, view: null } });
  eq('a frame with an unknown film falls back to the opening rule', [S.frames.night.film, S.frames.night.light.exposure, S.frames.night.recipe.grain, S.frames.night.touched.grain, S.frames.night.sel.place], ['cs800t', 0.3, G0, false, 'light']);
  var g = S.frame;
  eq('the current frame', [S.frameId, g.film], ['golden', 'gold200']);
  eq('an unknown paper falls back to the usual one', [g.paperHand, S.paper().id], [null, 'edge']);
  eq('an unknown own recipe is let go', g.ownId, null);
  eq('numbers are clamped and rounded', [g.strength, g.light.exposure, g.light.temp, g.light.tint, g.recipe.push, g.recipe.print, g.recipe.grade, g.recipe.grainSize, g.recipe.vignette], [100, -3, 0, 3, 0.33, 2, -100, 1, 0]);
  eq('an untouched value follows the film whatever was stored', [g.recipe.halation, g.touched.halation, g.recipe.bloom, g.recipe.grainSize], [D('halation', gold), false, D('bloom', gold), D('grainSize', gold)]);
  eq('a touched value stays', [g.recipe.grain, g.touched.grain, g.recipe.halationRadius, g.touched.halationRadius], [FAR_GRAIN, true, 1.2, true]);
  eq('the selection is made valid', [g.sel.place, g.sel.control, g.sel.last.light, g.sel.faces], ['print', 'density', 'exposure', { grain: 'grain', halation: 'halation' }]);
  eq('rubbish in place of a frame falls back too', [S.frames.target.film, S.frames.target.sel.place, S.frames.target.sel.control, S.frames.target.recipe.grain], ['cs800t', 'light', 'exposure', G0]);
  eq('unknown strip entries are dropped', S.strip(), ['portra400', 'own:1']);
  eq('own recipes with an unknown film are dropped', S.own().map(function (o) { return o.id + ':' + o.film + ':' + o.recipe.grain + ':' + o.recipe.halation; }), ['1:cs800t:50:' + H0]);
  eq('settings fall back one by one', S.settings, { ruler: 'tape', click: false, histogram: true, exportEdge: 1280, exportType: 'jpeg', exportSeq: 4, textScale: 1.15, check: false, hints: { hold: true } });

  var foreign = JSON.stringify({ v: 2, frame: 'night', frames: { night: { film: 'portra400' } }, something: 'from the future' });
  eq('another `v` is ignored', [fresh(foreign), S.film().id, S.formula().text], [{ from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, 'cs800t', OPEN]);
  S.set('grain', FAR_GRAIN); S.setting('click', true); tick(5000); S.flush();
  eq('and never overwritten or deleted', mem['proyavka.v1'], foreign);
  eq('the page still works', [S.get('grain'), UI.stepText(S.undo()), S.get('grain')], [FAR_GRAIN, 'Зерно ' + G0 + ' → ' + FAR_GRAIN, G0]);

  eq('text that is not JSON: a fresh start', [fresh('{not json'), S.film().id], [{ from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, 'cs800t']);
  S.set('grain', FAR_GRAIN); tick(400);
  eq('and it is replaced by good data', JSON.parse(mem['proyavka.v1']).frames.night.recipe.grain, FAR_GRAIN);
  eq('a stored value that is not an object', [fresh('7'), fresh('null'), fresh('[]'), S.film().id], [{ from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, { from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, { from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, 'cs800t']);
  eq('an object without `v` is not another version: it is replaced', [fresh('{"frames":{}}').from, S.set('grain', FAR_GRAIN), tick(400), JSON.parse(mem['proyavka.v1']).v, JSON.parse(mem['proyavka.v1']).frames.night.recipe.grain], ['fresh', FAR_GRAIN, undefined, 1, FAR_GRAIN]);
  var other = JSON.stringify({ v: '1', frames: {} });
  eq('a `v` of another type is another version: left alone', [fresh(other).from, S.set('grain', FAR_GRAIN), tick(400), mem['proyavka.v1']], ['fresh', FAR_GRAIN, undefined, other]);
  eq('a store without frames', [fresh({ v: 1 }), S.frameId, S.film().id, S.strip()], [{ from: 'storage', lostOwn: false, ui: { hidden: false, view: null } }, 'night', 'cs800t', ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400']]);

  mem = {}; timers = []; storageBroken = true;
  eq('storage that throws: a fresh start', S.load({}), { from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } });
  S.set('grain', FAR_GRAIN); S.applyFilm('gold200'); S.setting('click', true);
  var threw = false;
  try { tick(1000); S.flush(); } catch (e) { threw = true; }
  ok('and everything still works', !threw && S.film().id === 'gold200' && UI.stepText(S.undo()) === 'Плёнка Gold 200');
  storageBroken = false;
  S.env({ storage: null });
  eq('no storage at all', [S.load({}), S.set('grain', FAR_GRAIN)], [{ from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, FAR_GRAIN]);
  tick(1000);
  S.env({ storage: fakeStorage });
})();

// ---------------------------------------------------------------------------
group('Hot snapshot');
// ---------------------------------------------------------------------------

(function () {
  fresh();
  S.set('grain', FAR_GRAIN); tick(2000); S.applyFilm('gold200'); tick(2000); S.set('push', 1); tick(2000); S.undo();
  S.openFrame('golden'); S.applyFilm('cs800t'); S.set('vignette', 20); S.saveOwn(); S.toggleStrip('ektar100'); S.setting('ruler', 'needle');
  S.ui.hidden = true; S.ui.view = 'films';
  var snapshot = S.dump();
  var json = JSON.stringify(snapshot);
  eq('the snapshot is plain JSON', JSON.parse(json), snapshot);
  eq('its shape', [snapshot.v, Object.keys(snapshot).sort(), Object.keys(snapshot.histories).sort(), snapshot.ui, snapshot.histories.night.i, snapshot.histories.night.steps.length, Object.keys(snapshot.histories.night.steps[1]).sort()],
    [1, ['histories', 'lostOwn', 'store', 'ui', 'v'], ['golden', 'night'], { hidden: true, view: 'films' }, 2, 4, ['label', 'sel', 'state']]);
  var before = { frames: JSON.parse(JSON.stringify(S.frames)), strip: S.strip(), own: S.own(), settings: JSON.parse(JSON.stringify(S.settings)), id: S.frameId };
  mem = {}; timers = [];
  eq('load takes the snapshot', S.load(JSON.parse(json)), { from: 'hot', lostOwn: false, ui: { hidden: true, view: 'films' } });
  eq('the store is back', { frames: JSON.parse(JSON.stringify(S.frames)), strip: S.strip(), own: S.own(), settings: JSON.parse(JSON.stringify(S.settings)), id: S.frameId }, before);
  eq('the two flags of the interface are back', S.ui, { hidden: true, view: 'films' });
  UI.emit('sheet', { name: null, h: 0, pad: false }); UI.emit('hidden', { on: false });
  eq('nothing but their owners changes them: an event on the bus before the page is ready does not lose them', S.ui, { hidden: true, view: 'films' });
  S.ui.hidden = false; S.ui.view = null;
  eq('what the stage and the sheets write goes into the next snapshot', S.dump().ui, { hidden: false, view: null });
  eq('histories are back: undo and redo work across the reload', [S.history().steps.length, UI.stepText(S.undo()), S.get('vignette'), S.openFrame('night'), S.history().i, UI.stepText(S.redo()), S.get('push'), UI.stepText(S.undo()), UI.stepText(S.undo()), S.film().id], [3, 'Виньетка 0 → 20', 0, true, 2, 'Пуш 0 → +1,00', 1, 'Пуш 0 → +1,00', 'Плёнка Gold 200', 'cs800t']);

  fresh();
  S.openFrame('golden'); S.openFrame('own', { base: {}, width: 10, height: 10 }); S.applyFilm('gold200'); S.set('push', 1); S.set('exposure', 1);
  var withOwn = JSON.parse(JSON.stringify(S.dump()));
  eq('an own photo is not in the snapshot', [withOwn.lostOwn, withOwn.store.frame, Object.keys(withOwn.store.frames).sort(), Object.keys(withOwn.histories).sort()], [true, 'golden', ['golden', 'night'], ['golden', 'night']]);
  eq('the page returns to the last demo frame and says so', [S.load(withOwn), S.frameId, S.ownPhoto(), plain(UI.t('hot.own'))], [{ from: 'hot', lostOwn: true, ui: { hidden: false, view: null } }, 'golden', null, 'Страница обновилась. Открой фото заново']);

  // The state of the lost own photo waits for the file to be opened again, until a step is written
  eq('the lost photo\'s state is kept through the reload', [S.dump().store.ownOpen, S.dump().store.ownLast.recipe.push, S.film().id], [true, 1, 'none']);
  eq('the photo opened again takes its state up, with neutral light', [S.openFrame('own', { base: {}, width: 10, height: 10 }), S.film().id, S.get('push'), S.get('exposure'), S.history().steps.length], [true, 'gold200', 1, 0, 1]);
  S.load(withOwn); S.applyFilm('trix400'); tick(2000);
  eq('after a step on the demo frame a photo opens as shot, as any new photo', [S.openFrame('own', { base: {}, width: 10, height: 10 }), S.film().id, S.dump().store.ownLast], [true, 'none', UI.frameNew('none')]);
  S.openFrame('golden');
  eq('with a demo frame in hand the store has the plain shape', [S.dump().store.ownOpen, S.dump().store.ownLast], [undefined, undefined]);

  eq('an empty object is not a snapshot', [fresh(), S.load({}).from, S.load(undefined).from, S.load({ v: 1 }).from, S.load({ v: 2, store: withOwn.store }).from], [{ from: 'fresh', lostOwn: false, ui: { hidden: false, view: null } }, 'fresh', 'fresh', 'fresh', 'fresh']);
  var bent = JSON.parse(json);
  bent.histories.night.steps[2].state.film = 'agfa_vista';
  bent.histories.golden.i = 99;
  eq('a history that does not fit its frame starts afresh', [S.load(bent).from, S.history().steps.length, S.openFrame('night'), S.history().steps.length], ['hot', 1, true, 1]);
  var foreign = JSON.stringify({ v: 3 });
  mem = { 'proyavka.v1': foreign }; timers = [];
  S.load(JSON.parse(json)); S.set('grain', FAR_GRAIN - 7); tick(1000);
  eq('a foreign version in storage stays untouched after a hot reload too', mem['proyavka.v1'], foreign);
})();

// ---------------------------------------------------------------------------
group('Copy deck');
// ---------------------------------------------------------------------------

// The texts of the deck, typed with ordinary spaces.
var SPEC = {
  'app.name': 'Darkslide',
  'top.frame': 'Кадр', 'top.save': 'Сохранить', 'top.more': 'Ещё',
  'plate.print': 'Печать…', 'plate.pack': 'Сжатие…', 'plate.confirm': 'Подтверди…', 'plate.done': 'Готово',
  'win.was': 'Было', 'win.about': 'О плёнке', 'win.strength': 'Сила {n} %',
  'place.film': 'Плёнка', 'place.light': 'Свет', 'place.dev': 'Проявка', 'place.print': 'Печать', 'place.projector': 'Проектор', 'place.texture': 'Фактура',
  'ctl.film': 'Плёнка', 'ctl.strength': 'Сила', 'ctl.exposure': 'Экспозиция', 'ctl.temp': 'Тепло', 'ctl.filter': 'Фильтр', 'ctl.tint': 'Оттенок',
  'ctl.push': 'Пуш', 'ctl.chroma': 'Насыщенность', 'ctl.paper': 'Бумага', 'ctl.density': 'Плотность', 'ctl.grade': 'Контраст', 'ctl.gradation': 'Градация',
  'ctl.lamp': 'Лампа', 'ctl.grain': 'Зерно', 'ctl.grainSize': 'Формат', 'ctl.halation': 'Ореол', 'ctl.halationRadius': 'Радиус', 'ctl.bloom': 'Свечение', 'ctl.vignette': 'Виньетка',
  'ctl.exposure.code': 'ЭКСП',
  'word.temp.plus': 'теплее', 'word.temp.minus': 'холоднее', 'word.filter.plus': 'жёлтый', 'word.filter.minus': 'синий',
  'word.tint.plus': 'пурпурнее', 'word.tint.minus': 'зеленее', 'word.push.plus': 'пуш', 'word.push.minus': 'пулл', 'word.push.zero': 'норма',
  'word.chroma.plus': 'гуще', 'word.chroma.minus': 'бледнее', 'word.density.plus': 'плотнее', 'word.density.minus': 'светлее',
  'word.grade.plus': 'жёстче', 'word.grade.minus': 'мягче', 'word.lamp.plus': 'ярче', 'word.lamp.minus': 'тусклее',
  'word.film': 'как у плёнки', 'word.soft': 'мягкая', 'word.normal': 'нормальная', 'word.hard': 'жёсткая',
  'fmt.67': '6×7', 'fmt.645': '6×4,5', 'fmt.35': '35 мм', 'fmt.half': 'полукадр', 'fmt.110': '110',
  'slide.note': 'Слайд смотрят на просвет',
  'cell.proba': 'Проба', 'strip.all': 'Все',
  'kp.reset': 'Сброс', 'kp.cancel': 'Отмена', 'kp.done': 'Готово', 'kp.range': 'от {min} до {max}',
  'fine.tag': 'ТОНКО',
  'tag.was': 'БЫЛО', 'tag.without': 'БЕЗ: {NAME}', 'tag.proba': 'ПРОБА: {CODE}', 'tag.zoom': '{n} %',
  'stage.restoring': 'Восстановление…', 'stage.opening': 'Открытие…', 'stage.drop': 'Отпусти файл',
  'stage.nogl': 'Нужен WebGL 2. Открой в свежем Chrome',
  'hint.hold': 'Держать кадр — было',
  'hint.fine': 'Тянуть за число — тоньше',
  'hint.reset': 'Дважды по линейке — сброс',
  'hint.all': 'Держать сброс — сбросить всё',
  'hint.face.grain': 'Ещё касание — формат',
  'hint.face.halation': 'Ещё касание — радиус',
  'hint.peek': 'Держать плёнку — примерка',
  'hint.cell': 'Держать ручку — кадр без неё',
  'undo.undo': 'Отменено: {step}', 'undo.redo': 'Возвращено: {step}',
  'step.value': '{label} {from} → {to}', 'step.film': 'Плёнка {short}', 'step.paper': 'Бумага {short}', 'step.own': 'Своя {n}',
  'step.paste': 'Рецепт из текста', 'step.open': 'Кадр открыт',
  'reset.light': 'Свет сброшен', 'reset.dev': 'Проявка сброшена', 'reset.print': 'Печать сброшена', 'reset.projector': 'Проектор сброшен',
  'reset.texture': 'Фактура сброшена', 'reset.strength': 'Сила сброшена', 'reset.all': 'Поправки сброшены',
  'act.undo': 'Вернуть', 'act.retry': 'Ещё раз', 'act.save': 'Сохранить',
  'strip.on': '{short} — на ленте', 'strip.off': '{short} убрана с ленты',
  'own.name': 'Своя {n}', 'own.saved': 'Сохранена: {name}', 'own.deleted': '{name} удалена',
  'limit': 'Предел: {v}',
  'copy.ok': 'Скопировано', 'copy.fail': 'Не скопировалось. Текст выделен',
  'paste.ok': 'Рецепт применён', 'paste.skipped': 'Не разобрано строк: {n}', 'paste.fail': 'Рецепт не разобран',
  'save.ok': 'Сохранено: {w} × {h}, {type}', 'save.stopped': 'Остановлено',
  'save.declined': 'Не сохранено. Файл готов',
  'save.rate': 'Подожди немного',
  'save.large': 'Файл слишком большой. Уменьши в «Ещё»',
  'save.nohost': 'Здесь не сохранить. Открой в браузере',
  'save.nohost.more': 'Здесь не сохранить. Открой в браузере',
  'save.fail': 'Не сохранилось',
  'open.type': 'Не открылось. Нужен JPEG или PNG',
  'open.heavy': 'Не открылось. Файл больше 40 МБ',
  'open.big': 'Не открылось. Кадр больше 64 Мп',
  'hot.own': 'Страница обновилась. Открой фото заново',
  'src.lost': 'Фото не найдено. Открой заново', 'ctx.fail': 'Сбой графики. Обнови страницу',
  'fs.fail': 'На весь экран здесь нельзя',
  'frames.title': 'Кадр', 'frames.own': 'Своё фото', 'frames.open': 'Открыть фото',
  'frames.cap': 'JPEG · PNG',
  'films.title': 'Все плёнки', 'films.tab.neg': 'НЕГ', 'films.tab.cine': 'КИНО', 'films.tab.slide': 'СЛАЙД', 'films.tab.bw': 'Ч/Б',
  'films.save': 'Сохранить как свою', 'films.strip.add': 'На ленту', 'films.strip.on': 'На ленте',
  'films.delete': 'Удалить', 'films.close': 'Закрыть',
  'films.empty': 'Своих пока нет',
  'label.character': 'Характер', 'label.goodFor': 'Хороша для', 'label.careful': 'Осторожно', 'label.pair': 'Пара', 'label.grainNote': 'Зерно',
  'label.haloNote': 'Ореол', 'label.tryIt': 'Попробуй', 'label.honest': 'Честно', 'label.here': 'В этом кадре',
  'label.group.neg': 'НЕГАТИВ', 'label.group.cine': 'КИНОНЕГАТИВ', 'label.group.slide': 'СЛАЙД', 'label.group.bw': 'Ч/Б НЕГАТИВ',
  'label.fact.usual': 'Бумага — {short}, как обычно.', 'label.fact.hand': 'Бумага — {short}, выбрана тобой.',
  'label.fact.slide': 'Без бумаги: слайд смотрят на просвет.', 'label.fact.strength': 'Сила {n} %.',
  'label.fact.changed': '{name} {v} вместо {d}.', 'label.fact.rest': 'Остальное — как у плёнки.',
  'paper.portra_endura': 'мягкая, портретная', 'paper.edge': 'альбомная, лёгкая', 'paper.crystal': 'чистая, прохладная',
  'paper.endura_premier': 'плотная, звонкая', 'paper.v2383': 'кино, глубокая', 'paper.v2393': 'кино, жёсткая',
  'recipe.title': 'Рецепт', 'recipe.head': 'Darkslide · рецепт', 'recipe.frame': 'Свет в рецепт не входит', 'recipe.copy': 'Скопировать',
  'recipe.paste': 'Вставить рецепт', 'recipe.apply': 'Применить', 'recipe.cancel': 'Отмена', 'recipe.placeholder': 'Текст рецепта',
  'more.recipe': 'Рецепт', 'more.history': 'История', 'more.resetPlace': 'Сбросить: {place}', 'more.size': 'Размер файла', 'more.type': 'Формат файла',
  'more.type.jpeg': 'JPEG', 'more.type.png': 'PNG', 'more.mock': 'Только в макете', 'more.ruler': 'Линейка', 'more.ruler.tape': 'едет лента',
  'more.ruler.needle': 'едет стрелка', 'more.click': 'Щелчок', 'more.on': 'вкл', 'more.off': 'выкл', 'more.hist': 'Гистограмма',
  'more.fs': 'На весь экран', 'more.fs.exit': 'Выйти из полного экрана', 'more.speed': 'Кадр {a} мс · миниатюра {b} мс',
  'more.resetAll': 'Сбросить всё', 'more.all': 'Всё', 'more.font': 'Шрифт', 'more.font.100': '100 %', 'more.font.115': '115 %', 'more.font.130': '130 %',
  'more.check': 'Проверка', 'more.how': 'Жесты',
  'check.line': 'Сорвано жестов: {a} · Отменено за 3 с: {b} · Сохранений вслед за касанием: {c}',
  'keys.line': 'значение · ручка · пробел — было',
  'how.text': 'Кадр: касание — полный вид, держать — было, дважды — 100 %.\n' +
    'Линейка: тянуть за число — тоньше, дважды — сброс.\n' +
    'Стрелка сброса: держать — сбросить всё.\n' +
    'Плёнка: второе касание — сила, держать — примерка.\n' +
    'Ручка, раздел: держать — кадр без их правок.\n' +
    '\n' +
    'Работает без сети. Исходник не меняется.\n' +
    'Плёнки и бумаги — по мотивам.\n' +
    'Макет: без кадрирования, масок, RAW и EXIF.'
};

(function () {
  var ids = UI.copy.ids();
  var wrong = Object.keys(SPEC).filter(function (id) { return !UI.has(id) || plain(UI.t(id)) !== SPEC[id]; });
  eq('every string of the reference list is in the deck, word for word (' + Object.keys(SPEC).length + ' strings)', wrong, []);
  ok('the deck holds ' + ids.length + ' strings', ids.length >= Object.keys(SPEC).length);
  eq('substitution', [UI.t('own.saved', { name: 'Своя 3' }), UI.t('strip.off', { short: 'Gold 200' }).replace(/\u00A0/g, ' '), plain(UI.t('win.strength', { n: 100 })), plain(UI.t('save.ok', { w: 1200, h: 1600, type: 'JPEG' })), UI.t('step.own', { n: 3 })],
    ['Сохранена: Своя 3', 'Gold 200 убрана с ленты', 'Сила 100 %', 'Сохранено: 1200 × 1600, JPEG', 'Своя 3']);
  eq('a missing variable stays visible', UI.t('own.saved', {}), 'Сохранена: {name}');
  eq('zero is a value', UI.t('paste.skipped', { n: 0 }), 'Не разобрано строк: 0');
  var warnings = [], realWarn = console.warn;
  console.warn = function () { warnings.push(arguments[0]); };
  var a = UI.t('no.such.id'), b = UI.t('no.such.id'), c = UI.icon('no-such-icon') + UI.icon('no-such-icon');
  console.warn = realWarn;
  eq('an unknown id returns the id and warns once', [a, b, c, warnings.length], ['no.such.id', 'no.such.id', '', 2]);
  eq('has()', [UI.has('app.name'), UI.has('no.such.id'), UI.has('paper.multigrade')], [true, false, false]);
  eq('long texts split into paragraphs', [UI.paras('how.text').length, UI.paras('how.text')[5], plain(UI.paras('how.text')[8])], [9, '', 'Макет: без кадрирования, масок, RAW и EXIF.']);
  eq('the pieces of the keys line make the line', plain(UI.t('keys.value') + ' · ' + UI.t('keys.control') + ' · ' + UI.t('keys.was')), plain(UI.t('keys.line')));
  eq('the recipe header is the name of the app', UI.t('recipe.head').indexOf(UI.t('app.name')), 0);
})();

group('Copy deck, Max');
(function () {
  // the longest values a template can meet
  var longestFilm = FilmLab.films.reduce(function (a, f) { return f.short.length > a.length ? f.short : a; }, '');
  var longestCode = FilmLab.films.reduce(function (a, f) { return f.code.length > a.length ? f.code : a; }, '');
  var longestPaper = FilmLab.papers.reduce(function (a, p) { return p.short.length > a.length ? p.short : a; }, '');
  var longestLabel = '';
  UI.ids.controls.forEach(function (id) {
    [cs, velvia, trix].forEach(function (f) {
      var c = UI.control(id, f);
      if (c.min === undefined) return;
      [[c.min, c.max], [c.max, c.min]].forEach(function (pair) {
        var text = UI.stepText({ label: { id: id, from: pair[0], to: pair[1] }, state: { film: f.id } });
        if (text.length > longestLabel.length) longestLabel = text;
      });
    });
  });
  ok('film short names hold at most 10 characters, paper short names 12', longestFilm.length <= 10 && longestPaper.length <= 12, longestFilm + ' / ' + longestPaper);
  var VARS = {
    'win.strength': { n: 100 }, 'kp.range': { min: '×0,50', max: '×2,00' }, 'tag.without': { NAME: 'НАСЫЩЕННОСТЬ' }, 'tag.proba': { CODE: longestCode },
    'tag.zoom': { n: 1600 }, 'tag.shown': { NAME: 'БУМАГА', VALUE: 'ENDURA PREMIER' }, 'open.reduced': { w: 4096, h: 4096 }, 'undo.undo': { step: longestLabel }, 'undo.redo': { step: longestLabel },
    'step.value': { label: 'Насыщенность', from: '−100', to: '+100' }, 'step.film': { short: longestFilm }, 'step.paper': { short: longestPaper }, 'step.own': { n: 99 },
    'strip.on': { short: longestFilm }, 'strip.off': { short: longestFilm }, 'own.name': { n: 99 }, 'own.saved': { name: 'Своя 99' }, 'own.deleted': { name: 'Своя 99' },
    'limit': { v: '×2,00' }, 'paste.skipped': { n: 99 }, 'save.ok': { w: 4096, h: 4096, type: 'JPEG' }, 'frames.size': { w: 4096, h: 4096 },
    'more.resetPlace': { place: 'Проектор' }, 'more.size.tile': { w: 4096, h: 4096 }, 'more.speed': { a: 99, b: 99 },
    'check.line': { a: 99, b: 99, c: 99 }
  };
  var over = [], open = [];
  UI.copy.ids().forEach(function (id) {
    var max = UI.copy.max(id), text = UI.t(id, VARS[id]);
    if (/\{\w+\}/.test(text)) open.push(id);
    if (max && text.length > max) over.push(id + ' ' + text.length + '>' + max);
  });
  eq('no string is longer than its slot, templates filled with their longest values', over, []);
  eq('every template of the deck was filled for that check', open.filter(function (id) { return UI.copy.max(id) > 0; }), []);
  eq('the longest history label fits both messages', [longestLabel.length <= 34, plain(UI.t('undo.redo', { step: longestLabel })).length <= 44], [true, true]);
  eq('the slots', [UI.copy.max('app.name'), UI.copy.max('top.save'), UI.copy.max('plate.confirm'), UI.copy.max('place.projector'), UI.copy.max('ctl.chroma'), UI.copy.max('word.film'),
    UI.copy.max('slide.note'), UI.copy.max('hint.reset'), UI.copy.max('reset.all'), UI.copy.max('act.save'), UI.copy.max('save.rate'), UI.copy.max('save.fail'), UI.copy.max('fs.fail'),
    UI.copy.max('films.save'), UI.copy.max('paper.crystal'), UI.copy.max('recipe.frame'), UI.copy.max('more.speed'), UI.copy.max('check.line'), UI.copy.max('keys.line'), UI.copy.max('how.text')],
    [9, 10, 10, 8, 12, 12, 44, 44, 18, 9, 30, 18, 32, 18, 18, 26, 40, 80, 40, 0]);
  var tight = ['plate.confirm', 'place.projector', 'ctl.chroma', 'word.film', 'act.save', 'films.save', 'paper.crystal', 'frames.open'];
  eq('the strings that fill their slots exactly', tight.filter(function (id) { return UI.t(id).length !== UI.copy.max(id); }), []);
})();

group('Typography');
(function () {
  var ids = UI.copy.ids();
  function bad(test) { return ids.filter(function (id) { return test(UI.t(id)); }); }
  eq('no forbidden word: «тап», «свайп», «вкладк», «шейдер»', bad(function (s) { return /тап|свайп|вкладк|шейдер/i.test(s); }), []);
  eq('no «мы »', bad(function (s) { return /(^|[^а-яё])мы[^а-яё]/i.test(s) || s.toLowerCase().indexOf('мы ') === 0; }), []);
  eq('the letters «мы » occur nowhere at all', bad(function (s) { return plain(s).toLowerCase().indexOf('мы ') >= 0; }), []);
  eq('no gendered past tense about the user', bad(function (s) { return /ты (отменил|сохранил|выбрал|открыл|сделал)/i.test(s); }), []);
  eq('no hyphen-minus next to a digit', bad(function (s) { return /-\d|\d-/.test(s); }), []);
  eq('no straight quotes, no three dots', bad(function (s) { return /["']|\.\.\./.test(s); }), []);
  eq('no «е» where «ё» belongs', bad(function (s) { return /пленк|еще(?![а-яё])|желт|жестк|легк|своe|вернется/i.test(s); }), []);
  eq('a no-break space stands before every «—»', bad(function (s) { return /[^\u00A0]\u2014/.test(s); }), []);
  eq('U+202F stands before every «%» that follows a number or a slot', bad(function (s) { return /[\d}]%|[\d}][ \u00A0]%/.test(s); }), []);
  eq('no ordinary space after a one-letter word', bad(function (s) { return /(^|[ \u00A0\n«(])[вксоуиаВКСОУИА] /.test(s); }), []);
  eq('no double spaces, no space at an end', bad(function (s) { return / {2}|^ | $/.test(s); }), []);
  eq('«×» is U+00D7, never a letter', bad(function (s) { return /\d\s?[xх]\s?\d/i.test(s); }), []);
  eq('the thin space is one constant', [UI.copy.thin, UI.t('more.font.100')], [THIN, '100' + THIN + '%']);
  UI.copy.thin = NBSP;
  eq('it can be swapped for U+00A0 in one place', [UI.t('more.font.100'), UI.fmt.read('exposure', 0.3, cs).num, UI.fmt.cell('strength', 80, cs), UI.t('how.text').indexOf(THIN), UI.recipe.text(UI.frameNew('cs800t')).indexOf(THIN)],
    ['100' + NBSP + '%', '+0,30' + NBSP + 'EV', '80' + NBSP + '%', -1, -1]);
  UI.copy.thin = THIN;
  eq('and back', UI.fmt.cell('strength', 80, cs), '80' + THIN + '%');

  // every number the model can write
  var outputs = [];
  UI.ids.controls.forEach(function (id) {
    [cs, velvia, trix].forEach(function (f) {
      var c = UI.control(id, f);
      if (c.min === undefined) return;
      var sc = UI.scale(id, f);
      for (var i = 0; i <= 40; i++) {
        var v = sc.round(c.min + (c.max - c.min) * i / 40, 'fine');
        var r = UI.fmt.read(id, v, f, false);
        outputs.push(r.num, r.word, UI.fmt.cell(id, v, f), UI.fmt.code(id, v, f));
      }
      outputs.push(UI.fmt.range(id, f).min, UI.fmt.range(id, f).max);
      ['coarse', 'fine'].forEach(function (g) { sc.ticks(g).forEach(function (t) { if (t.label) outputs.push(t.label); }); });
      (UI.probaSteps(id, c.min, f) || []).forEach(function (v) { outputs.push(UI.fmt.cell(id, v, f)); });
    });
  });
  eq('no hyphen-minus in any formatted number (' + outputs.length + ' strings)', outputs.filter(function (s) { return s.indexOf('-') >= 0; }), []);
  eq('no decimal point in any formatted number', outputs.filter(function (s) { return /\d\.\d/.test(s); }), []);
  eq('no signed zero', outputs.filter(function (s) { return /[+\u2212]0(,0+)?($|[^,\d])/.test(s); }), []);
  ok('negative numbers carry U+2212', UI.fmt.cell('exposure', -1, cs) === MINUS + '1,00' && UI.fmt.cell('temp', -8, cs) === MINUS + '8');
  eq('no hyphen-minus before a digit in formula and recipe', [/-\d/.test(UI.formula(UI.frameWith(UI.frameNew('trix400'), 'density', -1)).text), /-\d/.test(UI.recipe.text(UI.frameWith(UI.frameNew('velvia50'), 'lamp', -1)))], [false, false]);
  eq('number()', [UI.fmt.number(0.3, 2, true), UI.fmt.number(-0.5, 2, true), UI.fmt.number(0, 2, true), UI.fmt.number(-0.001, 2, true), UI.fmt.number(12, 0, true), UI.fmt.number(12, 0, false), UI.fmt.number(1.005, 1, false)],
    ['+0,30', '−0,50', '0', '0', '+12', '12', '1,0']);
  eq('half()', [0, 0.5, 1, 1.5, 2, 2.5, 3, 3.5].map(UI.fmt.half), ['0', '½', '1', '1½', '2', '2½', '3', '3½']);
})();

// ---------------------------------------------------------------------------
group('Icons');
// ---------------------------------------------------------------------------

(function () {
  var names = ['reset', 'undo', 'redo', 'more', 'close', 'back', 'backspace', 'plus', 'minus', 'arrow', 'proba', 'keys-left', 'keys-right', 'keys-up', 'keys-down', 'notch', 'mark'];
  var broken = names.filter(function (n) {
    var s = UI.icon(n);
    return !/^<svg class="ic ic-[a-z-]+" viewBox="0 0 \d+ \d+" width="\d+" height="\d+" fill="none" stroke="currentColor" stroke-width="1\.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">.+<\/svg>$/.test(s) ||
      (s.match(/</g) || []).length !== (s.match(/>/g) || []).length || /<img|<script|href|url\(/.test(s);
  });
  eq('every icon is inline SVG with a viewBox, no fill, stroke currentColor 1,5 px, round caps', broken, []);
  function box(n) { var m = /viewBox="0 0 (\d+) (\d+)"/.exec(UI.icon(n)); return m[1] + 'x' + m[2]; }
  eq('their boxes', [box('reset'), box('undo'), box('redo'), box('more'), box('plus'), box('minus'), box('arrow'), box('proba'), box('mark')], ['20x20', '20x20', '20x20', '20x20', '14x14', '14x14', '12x8', '20x14', '24x12']);
  eq('the test-strip glyph has five bars', (UI.icon('proba').match(/<rect/g) || []).length, 5);
  eq('the maker\'s mark: five ticks at x 2, 6, 10, 14, 18 and the hairline at x 12', [(UI.icon('mark').match(/<rect x="(\d+)" y="6" width="1" height="6" fill="var\(--tick\)"\/>/g) || []).length, /<rect x="12" y="0" width="1\.5" height="12" fill="var\(--safe\)"\/>/.test(UI.icon('mark'))], [5, true]);
  eq('the three dots', (UI.icon('more').match(/<circle/g) || []).length, 3);
  (function () {
    // every x of ↷ is 20 − x of ↶: compare the absolute x of the arrow heads and of the shaft's start
    var u = /d="M([\d.]+) ([\d.]+)l(-?[\d.]+) /.exec(UI.icon('undo')), r = /d="M([\d.]+) ([\d.]+)l(-?[\d.]+) /.exec(UI.icon('redo'));
    ok('undo and redo mirror each other', !!u && !!r && Number(u[1]) + Number(r[1]) === 20 && u[2] === r[2] && Number(u[3]) === -Number(r[3]) && UI.icon('undo') !== UI.icon('redo'));
  })();
  eq('the paper curve: a = 3 + 6 · rank ÷ (n − 1)', [0, 1, 2, 3, 4, 5].map(function (r) { return /d="([^"]+)"/.exec(UI.curveGlyph(r, 6))[1]; }),
    ['M2 14C3 14 15 2 18 2', 'M2 14C4.2 14 13.8 2 18 2', 'M2 14C5.4 14 12.6 2 18 2', 'M2 14C6.6 14 11.4 2 18 2', 'M2 14C7.8 14 10.2 2 18 2', 'M2 14C9 14 9 2 18 2']);
  eq('a single paper', /d="([^"]+)"/.exec(UI.curveGlyph(0, 1))[1], 'M2 14C3 14 15 2 18 2');
  ok('the curve is 20 x 16', /viewBox="0 0 20 16"/.test(UI.curveGlyph(2, 6)));
})();

// ---------------------------------------------------------------------------
group('In a browser-like global');
// ---------------------------------------------------------------------------

(function () {
  var vm = require('vm'), fs = require('fs');
  function page(stored) {
    var box = {}, pending = [];
    if (stored !== undefined) box['proyavka.v1'] = stored;
    var win = {
      console: console,
      localStorage: { getItem: function (k) { return Object.prototype.hasOwnProperty.call(box, k) ? box[k] : null; }, setItem: function (k, v) { box[k] = String(v); } },
      setTimeout: function (fn) { pending.push(fn); return pending.length; },
      clearTimeout: function (id) { pending[id - 1] = null; }
    };
    win.window = win;
    var ctx = vm.createContext(win);
    ['engine.js', 'films.js'].forEach(function (name) { vm.runInContext(fs.readFileSync(path.join(JS, name), 'utf8'), ctx, { filename: name }); });
    // scenes.js paints on a canvas: the list alone is what the state looks at
    vm.runInContext('FilmLab.scenes = [{ id: "night" }, { id: "golden" }, { id: "target" }];', ctx);
    ['copy.js', 'controls.js', 'recipe.js', 'state.js'].forEach(function (name) { vm.runInContext(fs.readFileSync(path.join(JS, name), 'utf8'), ctx, { filename: name }); });
    return { win: win, box: box, S: win.FilmLab.ui.state, UI: win.FilmLab.ui,
             later: function () { var list = pending.slice(); pending.length = 0; list.forEach(function (fn) { if (fn) fn(); }); } };
  }
  var a = page();
  eq('the six scripts load as classic scripts and add one global', Object.keys(a.win).sort(), ['FilmLab', 'clearTimeout', 'console', 'localStorage', 'setTimeout', 'window']);
  var own = function (pg, id, filmId) { return pg.UI.defaultOf(id, pg.win.FilmLab.filmById(filmId)); };
  eq('the state is usable before load(): the opening state in memory', [a.S.frameId, a.S.formula().text], ['night', OPEN]);
  var stored = JSON.stringify({ v: 1, frame: 'golden', frames: { golden: { film: 'gold200' }, moon: { film: 'portra400' } }, strip: ['gold200'], own: [], settings: {} });
  var b = page(stored);
  b.S.set('grain', FAR_GRAIN); b.S.setting('click', true); b.later(); b.later();
  eq('nothing is written before load() has read what is stored', b.box['proyavka.v1'], stored);
  eq('load() then reads it', [b.S.load({}).from, b.S.frameId, b.S.film().id, b.S.strip(), b.S.get('grain')], ['storage', 'golden', 'gold200', ['gold200'], own(b, 'grain', 'gold200')]);
  eq('a frame of a scene the page does not have is dropped', Object.keys(b.S.frames), ['golden']);
  eq('an unknown scene is not opened', [b.S.openFrame('moon'), b.S.openFrame('target'), b.S.frameId], [false, true, 'target']);
  b.S.applyFilm('gold200'); b.S.set('grain', FAR_GRAIN); b.later();
  eq('and changes are written to localStorage', [JSON.parse(b.box['proyavka.v1']).frames.target.recipe.grain, JSON.parse(b.box['proyavka.v1']).frame], [FAR_GRAIN, 'target']);
  var c = page(JSON.stringify({ v: 1, frame: 'moon', frames: { moon: { film: 'portra400' } } }));
  eq('a store whose frame is unknown opens the night scene by the opening rule', [c.S.load({}).from, c.S.frameId, c.S.film().id, c.S.get('exposure')], ['storage', 'night', 'cs800t', 0.3]);
  var d = page();
  d.win.localStorage = undefined;
  eq('a page without localStorage', [d.S.load({}).from, d.S.set('grain', 50), d.later()], ['fresh', 50, undefined]);
  var e = page();
  Object.defineProperty(e.win, 'localStorage', { get: function () { throw new Error('SecurityError'); } });
  eq('a page where reading localStorage throws', [e.S.load({}).from, e.S.set('grain', 50), e.later()], ['fresh', 50, undefined]);
})();

// ---------------------------------------------------------------------------
group('Files');
// ---------------------------------------------------------------------------

(function () {
  var fs = require('fs');
  ['copy.js', 'controls.js', 'recipe.js', 'state.js'].forEach(function (name) {
    var src = fs.readFileSync(path.join(JS, name), 'utf8');
    var body = src.slice(src.indexOf('*/') + 2);
    ok(name + ': an IIFE in strict mode that starts from FilmLab.ui', /^\s*\(function \(root\) \{\s*'use strict';\s*var FilmLab = root\.FilmLab = root\.FilmLab \|\| \{\};\s*var UI = FilmLab\.ui = FilmLab\.ui \|\| \{\};/.test(body));
    ok(name + ': no DOM, no network, no dialog', !/\bdocument\b|\bfetch\(|\balert\(|\bconfirm\(|\bprompt\(|XMLHttpRequest|window\.open|pushState|innerHTML/.test(body));
    ok(name + ': no console noise at rest', !/console\.(log|info|debug)/.test(body));
    ok(name + ': a classic script, no ES module syntax', !/^\s*(import|export)\s/m.test(body));
  });
  var state = fs.readFileSync(path.join(JS, 'state.js'), 'utf8');
  ok('state.js reaches localStorage in one guarded place', (state.match(/\.localStorage\b/g) || []).length === 1 && /try \{ return root\.localStorage \|\| null; \} catch/.test(state));
  ok('and only on a page: Node\'s own experimental localStorage is left alone', /if \(typeof window === 'undefined'\) return null;\s*try \{ return root\.localStorage/.test(state));
  ok('state.js never names the engine\'s calls', !/setParams|setLook|setStrength|requestRender|createEngine/.test(state.slice(state.indexOf('*/') + 2)));
})();

// ---------------------------------------------------------------------------

console.log('');
console.log((failed ? 'FAILED' : 'PASSED') + ': ' + passed + ' of ' + (passed + failed) + ' checks passed' + (failed ? ', ' + failed + ' failed' : '') + (SHAKE ? ' (shaken catalogue)' : ''));
process.exit(failed ? 1 : 0);
