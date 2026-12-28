/*
 * Darkslide — js/recipe.js: the text work. The formula of the edge line, the recipe
 * as plain text and its parser, the sentences of «В этом кадре»
 * and the labels of history steps.
 *
 * Pure functions over a frame (the plain object of js/state.js). Loads after engine.js, films.js,
 * copy.js and controls.js as a classic script, and in Node; nothing here touches the DOM.
 *
 * PUBLIC, under FilmLab.ui (UI):
 *
 *   UI.formula(frame) -> { text, parts }
 *       The edge formula in path order, modified controls only, e.g.
 *       «CINESTILL 800T (ЭКСП +0,30) › 2383 · ЗЕРНО 35». parts is the same line cut into
 *       items: [{ id, lead, text, tail }] with id a control id ('film', 'paper', 'exposure', …),
 *       lead what stands before the item (« (», « · », « › », « »), tail what closes it
 *       («)» or ''). text === parts.map(p => p.lead + p.text + p.tail).join(''). Spaces are
 *       ordinary spaces: the line never wraps. Without a film: «ОРИГИНАЛ» and nothing after it.
 *
 *   UI.recipe.text(frame) -> string
 *       The recipe as plain text, lines separated by '\n', the first line «Darkslide · рецепт»,
 *       then one «key: value» per control the film has, values as in the cells. Without a film
 *       two lines: the first one and «плёнка: Оригинал» (understood by the parser as any film).
 *   UI.recipe.lightLines(frame) -> string[]
 *       The lines of the light («экспозиция: +0,30», …), shown under the recipe: the light
 *       stays with the frame and is not part of a recipe.
 *   UI.recipe.parse(text) -> { patch, understood, skipped }
 *       patch       { controlId: shown value } for every line understood: film and paper as
 *                   ids, numbers clamped to their ranges and rounded. Keys: film, paper,
 *                   strength, push, chroma, density, lamp, grade, grain, grainSize, halation,
 *                   halationRadius, bloom, vignette
 *       understood  number of lines that gave a value
 *       skipped     number of lines that did not (empty lines, the header and the caption
 *                   «Кадр — в рецепт не входит» are not counted; lines of the light are skipped)
 *       Keys in any letter case, «ё» or «е»; a film or paper by name, short name, code or id;
 *       numbers with a comma or a point, «−» or «-», and optional %, ×, EV, «~», «½».
 *   UI.recipe.apply(frame, patch) -> frame
 *       A copy of the frame with the patch applied the way the state applies it: the film
 *       first, then the values; touched flags follow the values.
 *       UI.recipe.apply(frame, UI.recipe.parse(UI.recipe.text(frame)).patch) has the recipe of
 *       frame. Two things the text cannot carry: a black-and-white grade between seats comes
 *       back on the seat the text names («2½»), and a touched value equal to the film's
 *       default comes back untouched.
 *   UI.recipe.facts(frame) -> string[]
 *       The sentences of «В этом кадре» on the label card, in order; none without a film.
 *
 *   UI.stepLabel(step) -> [part]
 *       The label of a history step as parts: { text } or { icon: 'arrow' } (draw it with
 *       UI.icon('arrow')). «Зерно 31» → «35», or one text part («Плёнка Gold 200»; also
 *       «Зерно 35» when both numbers read the same).
 *   UI.stepText(step) -> string                the same as one string with « → », for aria-label
 *   UI.undoLine(kind, step) -> [part]          the message after an undo ('undo': «Отменено:
 *                                              Зерно 31 → 35») or a redo ('redo': «Возвращено:
 *                                              Зерно 31 → 35»), as parts: the step is named
 *                                              exactly as «История» names it
 *   UI.partsText(parts) -> string              parts as one string with « → », for aria-label
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var TEXTURE = ['grain', 'grainSize', 'halation', 'halationRadius', 'bloom', 'vignette'];
  var GIVEN = ['grain', 'grainSize', 'halation', 'halationRadius', 'bloom'];

  function filmOf(frame) { return UI.filmOf(frame.film); }

  // ===========================================================================
  // The formula
  // ===========================================================================

  function formula(frame) {
    var film = filmOf(frame);
    var parts = [];
    if (!film) return { text: '', parts: parts };

    function mod(id) { return UI.frameModified(frame, id); }
    function add(id, lead, text, tail) { parts.push({ id: id, lead: lead, text: text, tail: tail || '' }); }
    // ordinary spaces only: the line is one row of a monospaced face and is never wrapped
    function code(id) { return UI.fmt.code(id, UI.frameGet(frame, id), film).replace(/[\u00A0\u202F]/g, ' '); }
    function item(id) { add(id, ' \u00B7 ', code(id)); }

    // 1. the film
    add('film', '', film.code);
    if (film.id === UI.NONE) return { text: film.code, parts: parts };

    // 2. the frame's own values, in parentheses
    var light = ['exposure', 'temp', 'tint'].filter(mod);
    light.forEach(function (id, i) {
      add(id, i === 0 ? ' (' : ' \u00B7 ', code(id), i === light.length - 1 ? ')' : '');
    });

    // 3. strength and development
    ['strength', 'push', 'chroma'].forEach(function (id) { if (mod(id)) item(id); });

    // 4. «›» says "printed on"; a slide is not printed
    if (film.type === 'slide') {
      if (mod('lamp')) item('lamp');
    } else {
      var paper = UI.paperOf(frame, film);
      add('paper', ' \u203A ', paper ? paper.code : '');
      if (film.type === 'bw') {
        if (mod('grade')) add('grade', ' ', UI.fmt.cell('grade', UI.frameGet(frame, 'grade'), film));
        if (mod('density')) item('density');
      } else {
        if (mod('density')) item('density');
        if (mod('grade')) item('grade');
      }
    }

    // 5. texture
    TEXTURE.forEach(function (id) { if (mod(id)) item(id); });

    return { text: parts.map(function (p) { return p.lead + p.text + p.tail; }).join(''), parts: parts };
  }

  // ===========================================================================
  // The recipe as text
  // ===========================================================================

  function keyOf(id, film) { return UI.label(id, film).toLowerCase(); }

  // The lines of a recipe: the controls this film has, in path order.
  function recipeIds(film) {
    return ['strength', 'push', 'chroma', 'paper', 'density', 'grade', 'lamp'].concat(TEXTURE).filter(function (id) {
      return UI.control(id, film).available;
    });
  }

  function text(frame) {
    var film = filmOf(frame);
    if (!film) return '';
    var lines = [UI.t('recipe.head'), keyOf('film', film) + ': ' + film.name];
    recipeIds(film).forEach(function (id) {
      lines.push(keyOf(id, film) + ': ' + UI.fmt.cell(id, UI.frameGet(frame, id), film));
    });
    return lines.join('\n');
  }

  function lightLines(frame) {
    var film = filmOf(frame);
    if (!film) return [];
    return UI.place('light', film).controls.map(function (id) {
      return keyOf(id, film) + ': ' + UI.fmt.cell(id, UI.frameGet(frame, id), film);
    });
  }

  // ===========================================================================
  // Parsing
  // ===========================================================================

  // Lower case, «ё» as «е», every kind of space as one ordinary space.
  function norm(s) {
    return String(s).toLowerCase().replace(/\u0451/g, '\u0435').replace(/[\s\u00A0\u202F\u2009]+/g, ' ').trim();
  }
  function bare(s) { return norm(s).replace(/[^0-9a-z\u0430-\u044F]/g, ''); }

  // key of a line -> control id. Both faces of a control are understood whatever the film:
  // «плотность» and «лампа» write the one print value, «контраст» and «градация» the one grade.
  var keys = null;
  function keyMap() {
    if (keys) return keys;
    keys = {};
    function put(labelId, id) { keys[norm(UI.t(labelId))] = id; }
    put('ctl.film', 'film'); put('ctl.strength', 'strength'); put('ctl.push', 'push'); put('ctl.chroma', 'chroma');
    put('ctl.paper', 'paper'); put('ctl.density', 'density'); put('ctl.lamp', 'lamp');
    put('ctl.grade', 'grade'); put('ctl.gradation', 'gradation');
    put('ctl.grain', 'grain'); put('ctl.grainSize', 'grainSize'); put('ctl.halation', 'halation');
    put('ctl.halationRadius', 'halationRadius'); put('ctl.bloom', 'bloom'); put('ctl.vignette', 'vignette');
    // the light is known and deliberately not taken: it stays with the frame
    put('ctl.exposure', null); put('ctl.temp', null); put('ctl.filter', null); put('ctl.tint', null);
    return keys;
  }

  // «+0,30 EV», «−8», «80 %», «×1,40», «~2½», «½» -> a number, or null
  function parseNumber(s) {
    s = norm(s).replace(/^[~\u2248]\s*/, '').replace(/^[\u00D7x\u0445*]\s*/, '');
    var m = /^([+\-\u2212\u2013\u2014]?)\s*(\d+(?:[.,]\d+)?)?\s*(\u00BD)?/.exec(s);
    if (!m || (m[2] === undefined && !m[3])) return null;
    var n = m[2] === undefined ? 0 : parseFloat(m[2].replace(',', '.'));
    if (m[3]) n += 0.5;
    if (!isFinite(n)) return null;
    return (m[1] && m[1] !== '+') ? -n : n;
  }

  function findRecord(list, value) {
    var want = norm(value).replace(/^~\s*/, ''), loose = bare(want), i, r;
    if (!want) return null;
    for (i = 0; i < list.length; i++) {
      r = list[i];
      if (norm(r.name) === want || norm(r.short) === want || norm(r.code) === want || norm(r.id) === want) return r;
    }
    for (i = 0; i < list.length; i++) {
      r = list[i];
      if (bare(r.name) === loose || bare(r.short) === loose || bare(r.code) === loose || bare(r.id) === loose) return r;
    }
    return null;
  }

  function parseFormat(value) {
    var v = norm(value).replace(/ /g, '').replace(/[x\u0445*]/g, '\u00D7').replace(/\./g, ',');
    var names = { '6\u00D77': 0.5, '6\u00D74,5': 0.65, '645': 0.65, '35\u043C\u043C': 1, '35mm': 1, '35': 1, '110': 2 };
    names[norm(UI.t('fmt.half'))] = 1.4;
    if (names[v] !== undefined) return names[v];
    return parseNumber(value);
  }

  function parseGradation(value) {
    var h = parseNumber(value);
    if (h === null) return null;
    var seats = UI.grade.seats;
    for (var i = 0; i < seats.length; i++) if (Math.abs(seats[i].half - h) < 0.01) return seats[i].v;
    return UI.grade.fromHarman(h);
  }

  function parse(source) {
    var patch = {}, understood = 0, skipped = 0;
    var map = keyMap();
    // by letters alone: «Свет — в рецепт не входит» of an older recipe is the caption of today without its dash
    var ignore = ['recipe.head', 'recipe.head.old', 'recipe.frame', 'recipe.frame.old'].map(function (id) { return bare(UI.t(id)); });
    String(source === undefined || source === null ? '' : source).split(/\r\n|\r|\n/).forEach(function (line) {
      var plain = norm(line);
      if (!plain || ignore.indexOf(bare(line)) >= 0) return;
      var at = line.indexOf(':');
      var key = at < 0 ? null : norm(line.slice(0, at));
      var id = key !== null && Object.prototype.hasOwnProperty.call(map, key) ? map[key] : null;
      if (!id) { skipped++; return; }
      var value = line.slice(at + 1), v = null, rec;
      if (id === 'film') {
        rec = findRecord((FilmLab.films || []).concat(UI.filmOf(UI.NONE)), value);
        v = rec ? rec.id : null;
      } else if (id === 'paper') {
        rec = findRecord(FilmLab.papers || [], value);
        v = rec ? rec.id : null;
      } else if (id === 'grainSize') {
        v = parseFormat(value);
      } else if (id === 'gradation') {
        id = 'grade';
        v = parseGradation(value);
      } else {
        v = parseNumber(value);
      }
      if (v === null) { skipped++; return; }
      if (typeof v === 'number') {
        var scale = UI.scale(id, null);
        v = scale.round(v, 'fine');           // clamped to the range, rounded to the fine step
      }
      patch[id] = v;
      understood++;
    });
    return { patch: patch, understood: understood, skipped: skipped };
  }

  // The order matters: the film first, so that untouched values follow it and the touched
  // flags of the values that come after are judged against the new film.
  function apply(frame, patch) {
    var f = UI.frameCopy(frame);
    if (!patch) return f;
    // the same film again is no film change: an own recipe stays applied until a value differs
    // «Оригинал» takes no values: the lines after it, or on it, change nothing.
    if (patch.film && patch.film !== f.film && UI.filmOf(patch.film)) f = UI.frameWithFilm(f, patch.film);
    ['strength', 'push', 'chroma', 'density', 'lamp', 'grade'].concat(TEXTURE).forEach(function (id) {
      if (typeof patch[id] === 'number') UI.frameSet(f, id, patch[id]);
    });
    if (patch.paper !== undefined) UI.frameSet(f, 'paper', patch.paper);
    return f;
  }

  // ===========================================================================
  // «В этом кадре»
  // ===========================================================================

  function facts(frame) {
    var film = filmOf(frame), out = [];
    if (!film || film.id === UI.NONE) return out;
    if (film.type === 'slide') {
      out.push(UI.t('label.fact.slide'));
    } else {
      var paper = UI.paperOf(frame, film);
      if (paper) {
        out.push(UI.t(UI.frameModified(frame, 'paper') ? 'label.fact.hand' : 'label.fact.usual', { short: paper.short }));
        if (paper.note && paper.note !== '\u2026') out.push(paper.note);
      }
    }
    if (frame.strength !== 100) out.push(UI.t('label.fact.strength', { n: frame.strength }));
    GIVEN.forEach(function (id) {
      if (!UI.frameModified(frame, id)) return;
      out.push(UI.t('label.fact.changed', {
        name: UI.label(id, film),
        v: UI.fmt.cell(id, UI.frameGet(frame, id), film),
        d: UI.fmt.cell(id, UI.defaultOf(id, film), film)
      }));
    });
    // «Остальное — как у плёнки» would be untrue while another control of the recipe is changed
    var more = ['push', 'chroma', 'density', 'lamp', 'grade', 'vignette'].some(function (id) { return UI.frameModified(frame, id); });
    out.push(UI.t(more ? 'label.fact.rest.more' : 'label.fact.rest'));
    return out;
  }

  // ===========================================================================
  // History labels
  // ===========================================================================

  function stepLabel(step) {
    var l = step && step.label;
    if (!l) return [];
    if (l.text !== undefined) return [{ text: String(l.text) }];
    var film = step.state ? step.state.film : null;
    var was = UI.fmt.cell(l.id, l.from, film), now = UI.fmt.cell(l.id, l.to, film);
    // the same reading twice (a reset that only gave the value back to the film, or a move
    // inside one half grade): the value alone, no arrow from a number to itself
    if (was === now) return [{ text: UI.label(l.id, film) + ' ' + now }];
    return [
      { text: UI.label(l.id, film) + ' ' + was },
      { icon: 'arrow' },
      { text: now }
    ];
  }

  function partsText(parts) {
    return parts.map(function (p) { return p.icon ? '\u2192' : p.text; }).join(' ');
  }

  function stepText(step) { return partsText(stepLabel(step)); }

  function undoLine(kind, step) {
    var parts = stepLabel(step);
    var lead = UI.t(kind === 'redo' ? 'undo.redo' : 'undo.undo', { step: '' });
    if (parts.length && parts[0].text !== undefined) parts[0] = { text: lead + parts[0].text };
    else parts.unshift({ text: lead });
    return parts;
  }

  UI.formula = formula;
  UI.recipe = { text: text, lightLines: lightLines, parse: parse, apply: apply, facts: facts };
  UI.stepLabel = stepLabel;
  UI.stepText = stepText;
  UI.undoLine = undoLine;
  UI.partsText = partsText;

  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
