/*
 * Darkslide — js/controls.js: the table of places and controls, the geometry
 * of the tape and the arithmetic of a frame.
 *
 * Pure data and pure functions. Loads after engine.js, films.js and copy.js as a classic
 * script, and in Node; nothing here touches the DOM, the engine or the state.
 *
 * WORDS
 *   place     one of five stations on the rail. Ids: 'film', 'light', 'dev', 'print', 'texture'.
 *             The fourth keeps the id 'print' for every film; for slide film its label is
 *             «Проектор» and it holds the one control 'lamp'.
 *   control   one number (or the film, or the paper) the user sets. Ids: film, strength ·
 *             exposure, temp, tint · push, chroma · paper, density, grade, lamp · grain,
 *             grainSize, halation, halationRadius, bloom, vignette.
 *             density and lamp are two faces of one stored number, recipe.print (engine sign:
 *             plus is lighter): density = −print (negative and b/w film), lamp = +print (slide).
 *             temp is «Тепло» or, for b/w film, «Фильтр»; grade is «Контраст» or «Градация».
 *             grainSize («Формат») is the second face of the cell grain, halationRadius
 *             («Радиус») the second face of the cell halation.
 *   shown value   what the user sees, in these units: strength 0…100,
 *             exposure −3…3 EV, temp, tint, chroma, grade −100…100, push, density, lamp −2…2,
 *             grain, halation, bloom, vignette 0…100, grainSize, halationRadius 0.5…2,
 *             paper: a paper id, film: a film id. Always rounded to the control's fine step.
 *   frame     a plain object (js/state.js): { film, paperHand, ownId, strength, light, recipe,
 *             touched, sel }. 'film' arguments accept a film record or a film id.
 *   no film   frame.film === 'none' (UI.NONE): «Оригинал», the photo as shot. It is not a film of the
 *             catalogue (FilmLab.films, FilmLab.filmById do not know it), but every 'film' argument
 *             here takes it. Such a frame has one form only: every value neutral, the light too,
 *             nothing touched, no hand-picked paper, no own id, strength 100. Its one place with
 *             anything in it is «Плёнка», its one control the film: the other places have no
 *             controls (controls and cells empty, first null), and frameSet writes nothing into it.
 *
 * PUBLIC, under FilmLab.ui (UI):
 *
 *   UI.NONE                               'none', the film id of a frame without a film
 *   UI.filmOf(film) -> film record | null the record of a film id, or the record given. For 'none' a
 *                                         record of the same shape: id and type 'none', name and short
 *                                         «Оригинал», code «ОРИГИНАЛ», no papers, neutral defaults
 *   UI.places(film) -> [place]            the five places for this film, in rail order. A place:
 *       { id, label, labelId, controls, cells, first, note }
 *       controls  ids in walking order, second faces included
 *       cells     [{ id, face }]: the cells of «ручки»; face is the id behind the cell or null
 *       first     the control selected when nothing is remembered
 *       note      copy id of a passive note in the row ('slide.note') or null
 *   UI.place(placeId, film) -> place | null
 *   UI.placeOf(id) -> placeId             the place a control lives in
 *   UI.control(id, film) -> control | null     the record of a control as this film shows it:
 *       { id, place, kind, label, labelId, available, min, max, coarse, fine, decimals, signed,
 *         def, neutral, given, face, faceOf, keypad, proba, whole, store, key, sign, engine, gain }
 *       kind       'film' | 'paper' | 'linear' | 'log' | 'stops' («Формат») | 'seats' («Градация»)
 *       available  false when this film has no such control (tint for b/w, paper for a film
 *                  with one paper, lamp for a negative…)
 *       coarse     the coarse step; 0 for stops and seats (the next stop or seat)
 *       def, neutral   see defaultOf and neutralOf        given   carries a touched flag
 *       keypad     may be typed                            proba   has a test strip
 *       whole      the test strip is five whole-frame prints («Виньетка»)
 *       store, key, sign   where the number lives in a frame: frame[store][key] × sign
 *       engine, gain       engine parameter = stored value × gain
 *   UI.defaultOf(id, film) -> value       the default as shown: 100 for strength, 0 for offsets,
 *                                         the film's own value for the five film-given controls,
 *                                         film.paper (an id, null for slide) for paper
 *   UI.neutralOf(id, film) -> value       what a hold shows instead: 0 for amounts and offsets,
 *                                         1 for grainSize and halationRadius, 100 for strength,
 *                                         the usual paper for paper
 *   UI.papersOf(film) -> [paper record]   the film's papers, soft to hard
 *   UI.paperOf(frame, film) -> paper record | null    the paper in force: frame.paperHand when
 *                                         the film's papers include it, else film.paper; null for
 *                                         slide film. film defaults to the frame's own
 *   UI.toEngine(frame) -> { film, paper, params, strength }
 *       film, paper   catalogue records (paper null for slide film)
 *       params        the thirteen engine parameters; tint and chroma are 0 for b/w film
 *       strength      0…1, for engine.setStrength
 *       At 'none': the catalogue's first film with its paper, neutral parameters, strength 0, which
 *       the engine draws as the untouched original.
 *   UI.probaSteps(id, v, film) -> [5 values] | null   the values of «Проба» around v; null for
 *                                         a control without a test strip
 *   UI.scale(id, film) -> scale | null    the tape of a control (null for film and paper):
 *       { id, kind, min, max, def, length (640), coarse, fine, named, stops,
 *         p(v), v(p), clamp(v), round(v, gear), step(v, dir, gear), page(v, dir), snap(v),
 *         ticks(gear, from, to) }
 *       p(v)       position of a value on the 640 px range, px (not clamped)
 *       v(p)       its inverse, clamped to the range, not rounded
 *       round(v, gear)   clamped and rounded to the step of 'coarse' or 'fine'. Stops and seats
 *                  have no coarse step: there both gears round to the fine step and snap()
 *                  gives the place to rest on
 *       step(v, dir, gear)   the next value for «−» (dir −1) and «+» (dir +1): the next
 *                  multiple of the step, or the next stop or seat; at an end the value itself
 *       page(v, dir)     the next major graduation (PageUp, PageDown)
 *       snap(v)    the nearest stop or seat by position; the rounded value on other scales
 *       named      true for «Формат» and «Градация»
 *       stops      [{ v, p, name, end }] for named scales (the two ends included), else null
 *       ticks(gear, from, to)   graduations whose values lie in from…to (default: the whole
 *                  range): [{ v, p, kind: 'minor' | 'major' | 'end', label: string | null }].
 *                  'fine' gives the graduations of the ten times magnified tape; p stays in the
 *                  640 px range (multiply by ten yourself)
 *   UI.formatStops                        [{ v, name }] of «Формат»; name is a copy id
 *   UI.grade                              «Градация»: { gradient(v), harman(v), half(v),
 *                                         fromHarman(g), seats }. v is the stored grade
 *                                         −100…100; harman(v) the Harman grade (2 at v = 0);
 *                                         half(v) the nearest half grade, 0…3.5
 *
 *   Frames (plain objects in, plain objects out; nothing is emitted):
 *   UI.frameNew(filmId) -> frame          a frame with this film and every value at its default
 *   UI.frameCopy(frame) -> frame          a deep copy
 *   UI.frameGet(frame, id) -> value       the shown value of a control
 *   UI.frameSet(frame, id, v) -> value    writes a shown value INTO this frame: clamped, rounded
 *                                         to the fine step; sets the touched flag (true when the
 *                                         value is away from the film's default) and clears ownId
 *                                         when a recipe value changed. paper: v is a paper id
 *                                         (the usual one, or null, lets go of the hand-picked one)
 *   UI.frameWith(frame, id, v) -> frame   a copy with that value
 *   UI.frameWithFilm(frame, filmId) -> frame   a copy after a film change; 'none' leaves nothing of the
 *                                         development and the light, and from 'none' a film comes with
 *                                         its defaults
 *   UI.frameWithOwn(frame, own) -> frame  a copy carrying an own recipe; the light stays
 *   UI.frameWithout(frame, kind, arg) -> frame   a copy for a hold: kind 'control' (arg: control
 *                                         id) or 'place' (arg: place id) at neutral values
 *   UI.frameModified(frame, id) -> boolean       differs from its default (paper: a hand-picked
 *                                         paper is in force); false for a control the film lacks
 *   UI.placeModified(frame, placeId) -> boolean
 *   UI.frameNormal(data) -> frame | null  a stored frame made safe: values clamped and rounded,
 *                                         missing parts filled in; null when the film is unknown;
 *                                         film 'none' gives UI.frameNew('none'), whatever else is there
 *   UI.selResolve(frame, place, control) -> control id   the control to select in a place for
 *                                         the frame's film (the wanted one if the film has it)
 *   UI.ids                                { places, controls, light, recipe, given }: the ids of
 *                                         the table, for modules that walk it. light and recipe
 *                                         are the keys of frame.light and frame.recipe; given
 *                                         the five controls with touched flags
 *
 * The catalogue is read as it stands when a record is first asked for: records and scales are
 * kept, so a film's defaults must not change after the page has loaded.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var LENGTH = 640;                  // every range is 640 px long
  var TYPES = ['negative', 'slide', 'bw'];
  var PLACE_IDS = ['film', 'light', 'dev', 'print', 'texture'];
  var LIGHT = ['exposure', 'temp', 'tint'];
  var RECIPE = ['push', 'chroma', 'print', 'grade', 'grain', 'grainSize', 'halation', 'halationRadius', 'bloom', 'vignette'];
  var GIVEN = ['grain', 'grainSize', 'halation', 'halationRadius', 'bloom'];

  // ===========================================================================
  // Small maths
  // ===========================================================================

  // Shown values have at most two decimals; this also turns −0 into 0.
  function fix(v) { return Math.round(v * 100) / 100 + 0; }
  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  function isNum(v) { return typeof v === 'number' && isFinite(v); }
  function log2(v) { return Math.log(v) / Math.LN2; }
  function hundredths(v) { return Math.round(v * 100); }

  // «Оригинал»: what stands in place of a film record while the frame has no film
  var NONE = 'none';
  var NO_FILM = Object.freeze({
    id: NONE, name: UI.t('film.none'), short: UI.t('film.none'), code: UI.t('film.none').toUpperCase(),
    group: NONE, type: NONE, iso: 0, paper: null, papers: Object.freeze([]),
    defaults: Object.freeze({ grain: 0, grainSize: 1, halation: 0, halationRadius: 1, bloom: 0 }), label: Object.freeze({})
  });

  function filmRec(film) {
    if (film === NONE) return NO_FILM;
    if (typeof film === 'string') return FilmLab.filmById ? FilmLab.filmById(film) : null;
    return film || null;
  }
  function paperRec(id) { return id && FilmLab.paperById ? FilmLab.paperById(id) : null; }

  // ===========================================================================
  // «Градация»: the stored grade and the Harman grades of a black-and-white paper
  // ===========================================================================
  //
  // With g = grade ÷ 100 the paper's gradient is G = 1,65 · 2^(0,5 · g). G is looked up in the
  // Harman gradients (grade 0: 1,1 · 1: 1,4 · 2: 1,65 · 3: 2,0 · 4: 3,0; linear between; 1,0 is
  // grade 00). The engine covers about grade 0 to 3½.

  var HARMAN = [1.1, 1.4, 1.65, 2.0, 3.0];

  function gradient(v) { return 1.65 * Math.pow(2, 0.5 * v / 100); }

  function harman(v) {
    var G = gradient(v);
    if (G <= HARMAN[0]) return Math.max(-1, (G - HARMAN[0]) / (HARMAN[0] - 1.0));
    for (var i = 0; i < HARMAN.length - 1; i++) {
      if (G <= HARMAN[i + 1]) return i + (G - HARMAN[i]) / (HARMAN[i + 1] - HARMAN[i]);
    }
    return HARMAN.length - 1;
  }

  // The stored grade whose paper has this Harman grade, clamped to the scale.
  function fromHarman(g) {
    var G;
    if (g <= 0) G = HARMAN[0] + clamp(g, -1, 0) * (HARMAN[0] - 1.0);
    else if (g >= HARMAN.length - 1) G = HARMAN[HARMAN.length - 1];
    else {
      var i = Math.floor(g);
      G = HARMAN[i] + (g - i) * (HARMAN[i + 1] - HARMAN[i]);
    }
    return clamp(Math.round(200 * log2(G / 1.65)), -100, 100);
  }

  // Seats of the tape as stored values; the two ends read «0» and «3½».
  var SEATS = [
    { v: -100, half: 0, end: true }, { v: -80, half: 0.5 }, { v: -47, half: 1 }, { v: -23, half: 1.5 },
    { v: 0, half: 2 }, { v: 29, half: 2.5 }, { v: 56, half: 3 }, { v: 100, half: 3.5, end: true }
  ];

  function halfGrade(v) { return clamp(Math.round(harman(v) * 2) / 2, 0, 3.5); }

  UI.grade = {
    gradient: gradient,
    harman: harman,
    half: halfGrade,
    fromHarman: fromHarman,
    seats: SEATS.map(function (s) { return { v: s.v, half: s.half, name: UI.fmt.half(s.half), end: !!s.end }; })
  };

  // «Формат»: the stops of grainSize
  var FORMAT_STOPS = [
    { v: 0.5, name: 'fmt.67' }, { v: 0.65, name: 'fmt.645' }, { v: 1, name: 'fmt.35' },
    { v: 1.4, name: 'fmt.half' }, { v: 2, name: 'fmt.110' }
  ];
  UI.formatStops = FORMAT_STOPS;

  // ===========================================================================
  // The table of controls
  // ===========================================================================
  //
  // store, key, sign: where the shown value lives in a frame (frame[store][key] × sign).
  // engine, gain: the engine parameter and its factor (shown hundredths become 0…1).
  // minor, major, numeral: graduations of the tape in coarse gear.
  // proba: step (v + k · step), set (fixed values), stops, seats or mul (v × 2^(k ÷ 4)).

  var CONTROLS = {
    film: { place: 'film', kind: 'film', store: 'film', types: TYPES },
    strength: { place: 'film', kind: 'linear', store: 'strength', min: 0, max: 100, coarse: 1, fine: 1,
                def: 100, neutral: 100, minor: 2, major: 10, numeral: 20, proba: { step: 20 }, keypad: true, types: TYPES },

    exposure: { place: 'light', kind: 'linear', store: 'light', key: 'exposure', min: -3, max: 3, coarse: 0.05, fine: 0.01,
                def: 0, neutral: 0, engine: 'exposure', gain: 1, minor: 0.1, major: 0.5, numeral: 1,
                proba: { step: 0.5 }, keypad: true, types: TYPES },
    temp: { place: 'light', kind: 'linear', store: 'light', key: 'temp', min: -100, max: 100, coarse: 1, fine: 1,
            def: 0, neutral: 0, engine: 'temp', gain: 0.01, minor: 5, major: 25, numeral: 50,
            proba: { step: 20 }, keypad: true, types: TYPES },
    tint: { place: 'light', kind: 'linear', store: 'light', key: 'tint', min: -100, max: 100, coarse: 1, fine: 1,
            def: 0, neutral: 0, engine: 'tint', gain: 0.01, minor: 5, major: 25, numeral: 50,
            proba: { step: 20 }, keypad: true, types: ['negative', 'slide'] },

    push: { place: 'dev', kind: 'linear', store: 'recipe', key: 'push', min: -2, max: 2, coarse: 0.05, fine: 0.01,
            def: 0, neutral: 0, engine: 'push', gain: 1, minor: 0.1, major: 0.5, numeral: 1,
            proba: { set: [-2, -1, 0, 1, 2] }, keypad: true, types: TYPES },
    chroma: { place: 'dev', kind: 'linear', store: 'recipe', key: 'chroma', min: -100, max: 100, coarse: 1, fine: 1,
              def: 0, neutral: 0, engine: 'chroma', gain: 0.01, minor: 5, major: 25, numeral: 50,
              proba: { step: 25 }, keypad: true, types: ['negative', 'slide'] },

    paper: { place: 'print', kind: 'paper', store: 'paper', types: ['negative', 'bw'] },
    density: { place: 'print', kind: 'linear', store: 'recipe', key: 'print', sign: -1, min: -2, max: 2, coarse: 0.05, fine: 0.01,
               def: 0, neutral: 0, engine: 'print', gain: 1, minor: 0.1, major: 0.5, numeral: 1,
               proba: { step: 0.5 }, keypad: true, types: ['negative', 'bw'] },
    grade: { place: 'print', kind: 'linear', store: 'recipe', key: 'grade', min: -100, max: 100, coarse: 1, fine: 1,
             def: 0, neutral: 0, engine: 'grade', gain: 0.01, minor: 5, major: 25, numeral: 50,
             proba: { step: 30 }, keypad: true, types: ['negative', 'bw'] },
    lamp: { place: 'print', kind: 'linear', store: 'recipe', key: 'print', sign: 1, min: -2, max: 2, coarse: 0.05, fine: 0.01,
            def: 0, neutral: 0, engine: 'print', gain: 1, minor: 0.1, major: 0.5, numeral: 1,
            proba: { step: 0.5 }, keypad: true, types: ['slide'] },

    grain: { place: 'texture', kind: 'linear', store: 'recipe', key: 'grain', min: 0, max: 100, coarse: 1, fine: 1,
             def: 'film', neutral: 0, engine: 'grain', gain: 0.01, minor: 2, major: 10, numeral: 20,
             proba: { step: 15 }, keypad: true, face: 'grainSize', types: TYPES },
    grainSize: { place: 'texture', kind: 'stops', store: 'recipe', key: 'grainSize', min: 0.5, max: 2, coarse: 0, fine: 0.01,
                 def: 'film', neutral: 1, engine: 'grainSize', gain: 1,
                 proba: { stops: true }, keypad: false, faceOf: 'grain', types: TYPES },
    halation: { place: 'texture', kind: 'linear', store: 'recipe', key: 'halation', min: 0, max: 100, coarse: 1, fine: 1,
                def: 'film', neutral: 0, engine: 'halation', gain: 0.01, minor: 2, major: 10, numeral: 20,
                proba: { step: 20 }, keypad: true, face: 'halationRadius', types: TYPES },
    halationRadius: { place: 'texture', kind: 'log', store: 'recipe', key: 'halationRadius', min: 0.5, max: 2, coarse: 0.05, fine: 0.01,
                      def: 'film', neutral: 1, engine: 'halationRadius', gain: 1,
                      proba: { mul: true }, keypad: true, faceOf: 'halation', types: TYPES },
    bloom: { place: 'texture', kind: 'linear', store: 'recipe', key: 'bloom', min: 0, max: 100, coarse: 1, fine: 1,
             def: 'film', neutral: 0, engine: 'bloom', gain: 0.01, minor: 2, major: 10, numeral: 20,
             proba: { step: 15 }, keypad: true, types: TYPES },
    vignette: { place: 'texture', kind: 'linear', store: 'recipe', key: 'vignette', min: 0, max: 100, coarse: 1, fine: 1,
                def: 0, neutral: 0, engine: 'vignette', gain: 0.01, minor: 2, major: 10, numeral: 20,
                proba: { step: 20, whole: true }, keypad: true, types: TYPES }
  };

  // Which control a place opens on when nothing is remembered.
  var FIRST = { film: 'film', light: 'exposure', dev: 'push', print: 'density', texture: 'grain' };

  function has(id) { return Object.prototype.hasOwnProperty.call(CONTROLS, id); }

  // Does this film show this control?
  function available(id, film) {
    var c = CONTROLS[id];
    film = filmRec(film);
    if (!c || !film) return false;
    if (id === 'film') return true;
    if (c.types.indexOf(film.type) < 0) return false;
    if (id === 'paper') return !!(film.papers && film.papers.length > 1);
    return true;
  }

  // The film's own value for a film-given control, as shown.
  function givenDefault(id, film) {
    var d = film && film.defaults ? film.defaults[id] : undefined;
    if (!isNum(d)) d = FilmLab.DEFAULT_PARAMS ? FilmLab.DEFAULT_PARAMS[id] : 0;
    var c = CONTROLS[id];
    return clamp(fix(c.gain === 0.01 ? Math.round(d * 100) : d), c.min, c.max);
  }

  function defaultOf(id, film) {
    var c = CONTROLS[id];
    if (!c) return undefined;
    film = filmRec(film);
    if (id === 'film') return film ? film.id : null;
    if (id === 'paper') return film && film.paper ? film.paper : null;
    if (c.def === 'film') return givenDefault(id, film);
    return c.def;
  }

  function neutralOf(id, film) {
    var c = CONTROLS[id];
    if (!c) return undefined;
    if (id === 'film' || id === 'paper') return defaultOf(id, film);
    return c.neutral;
  }

  // Resolved records, one per control and film (the default depends on the film itself).
  var controlCache = {};

  function control(id, film) {
    var c = CONTROLS[id];
    if (!c) return null;
    film = filmRec(film);
    var key = id + '|' + (film ? film.id : '');
    if (controlCache[key]) return controlCache[key];
    var bw = !!film && film.type === 'bw';
    var seats = id === 'grade' && bw;
    var out = {
      id: id,
      place: c.place,
      kind: seats ? 'seats' : c.kind,
      label: UI.label(id, film),
      labelId: bw && id === 'temp' ? 'ctl.filter' : (seats ? 'ctl.gradation' : 'ctl.' + id),
      available: film ? available(id, film) : true,
      min: c.min, max: c.max,
      coarse: seats ? 0 : c.coarse,
      fine: c.fine,
      decimals: c.fine !== undefined && c.fine < 1 ? 2 : 0,
      signed: c.min < 0,
      def: defaultOf(id, film),
      neutral: neutralOf(id, film),
      given: GIVEN.indexOf(id) >= 0,
      face: c.face || null,
      faceOf: c.faceOf || null,
      keypad: seats ? false : !!c.keypad,
      proba: !!c.proba,
      whole: !!(c.proba && c.proba.whole),
      store: c.store, key: c.key || null, sign: c.sign || 1,
      engine: c.engine || null, gain: c.gain || 1
    };
    controlCache[key] = Object.freeze(out);
    return controlCache[key];
  }

  // ===========================================================================
  // Places
  // ===========================================================================

  var placesCache = {};

  function places(film) {
    film = filmRec(film);
    var type = film ? film.type : 'negative';
    var many = !!(film && film.papers && film.papers.length > 1);
    var key = type + (many ? '+' : '');
    if (placesCache[key]) return placesCache[key];

    function cell(id) { return { id: id, face: CONTROLS[id].face || null }; }
    function place(id, labelId, ids, first, note) {
      var cells = [];
      ids.forEach(function (c) { if (!CONTROLS[c].faceOf) cells.push(Object.freeze(cell(c))); });
      return Object.freeze({
        id: id, label: UI.t(labelId), labelId: labelId,
        controls: Object.freeze(ids), cells: Object.freeze(cells),
        first: first || null, note: note || null
      });
    }

    var bw = type === 'bw', slide = type === 'slide';
    var print = slide ? ['lamp'] : (many ? ['paper', 'density', 'grade'] : ['density', 'grade']);
    var list = [
      place('film', 'place.film', ['film', 'strength'], 'film'),
      place('light', 'place.light', bw ? ['exposure', 'temp'] : ['exposure', 'temp', 'tint'], 'exposure'),
      place('dev', 'place.dev', bw ? ['push'] : ['push', 'chroma'], 'push'),
      place('print', slide ? 'place.projector' : 'place.print', print, slide ? 'lamp' : 'density', slide ? 'slide.note' : null),
      place('texture', 'place.texture', ['grain', 'grainSize', 'halation', 'halationRadius', 'bloom', 'vignette'], 'grain')
    ];
    if (type === NONE) {
      // the five stations stay on the rail; without a film only the first one has anything
      list = [place('film', 'place.film', ['film'], 'film')].concat(list.slice(1).map(function (p) {
        return place(p.id, p.labelId, [], null);
      }));
    }
    placesCache[key] = Object.freeze(list);
    return placesCache[key];
  }

  function place(placeId, film) {
    var list = places(film);
    for (var i = 0; i < list.length; i++) if (list[i].id === placeId) return list[i];
    return null;
  }

  function placeOf(id) { return has(id) ? CONTROLS[id].place : null; }

  // The control to select in a place: the wanted one when the film has it; density and lamp
  // stand in for each other (one stored number); otherwise the place's first control (null in a
  // place that has none: every place but «Плёнка» without a film).
  function selResolve(frame, placeId, wanted) {
    var pl = place(placeId, frame.film);
    if (!pl) return null;
    if (wanted && pl.controls.indexOf(wanted) >= 0) return wanted;
    if (wanted === 'density' && pl.controls.indexOf('lamp') >= 0) return 'lamp';
    if (wanted === 'lamp' && pl.controls.indexOf('density') >= 0) return 'density';
    return pl.first;
  }

  // ===========================================================================
  // Papers
  // ===========================================================================

  function papersOf(film) {
    film = filmRec(film);
    if (!film || !film.papers) return [];
    var list = [];
    film.papers.forEach(function (id) { var p = paperRec(id); if (p) list.push(p); });
    // soft to hard; papers of equal hardness keep the catalogue's order
    return list.map(function (p, i) { return { p: p, i: i }; })
      .sort(function (a, b) { return (a.p.hardness - b.p.hardness) || (a.i - b.i); })
      .map(function (x) { return x.p; });
  }

  function paperOf(frame, film) {
    film = filmRec(film === undefined ? frame.film : film);
    if (!film || film.type === 'slide') return null;
    if (frame.paperHand && film.papers && film.papers.indexOf(frame.paperHand) >= 0) {
      var hand = paperRec(frame.paperHand);
      if (hand) return hand;
    }
    return paperRec(film.paper);
  }

  // ===========================================================================
  // Frames
  // ===========================================================================

  function frameCopy(f) {
    var out = {
      film: f.film, paperHand: f.paperHand || null, ownId: f.ownId === undefined ? null : f.ownId,
      strength: f.strength, light: {}, recipe: {}, touched: {}
    };
    LIGHT.forEach(function (k) { out.light[k] = f.light[k]; });
    RECIPE.forEach(function (k) { out.recipe[k] = f.recipe[k]; });
    GIVEN.forEach(function (k) { out.touched[k] = !!f.touched[k]; });
    if (f.sel) {
      out.sel = { place: f.sel.place, control: f.sel.control, last: {}, faces: {} };
      PLACE_IDS.forEach(function (p) { out.sel.last[p] = (f.sel.last && f.sel.last[p]) || FIRST[p]; });
      out.sel.faces.grain = (f.sel.faces && f.sel.faces.grain) || 'grain';
      out.sel.faces.halation = (f.sel.faces && f.sel.faces.halation) || 'halation';
    }
    return out;
  }

  function selNew(placeId, controlId) {
    var last = {};
    PLACE_IDS.forEach(function (p) { last[p] = FIRST[p]; });
    if (placeId) last[placeId] = controlId;
    return { place: placeId || 'film', control: controlId || 'film', last: last, faces: { grain: 'grain', halation: 'halation' } };
  }

  // Every value at its default for this film; nothing touched; «Плёнка» selected.
  function frameNew(filmId) {
    var film = filmRec(filmId);
    if (!film) return null;
    var f = {
      film: film.id, paperHand: null, ownId: null, strength: 100,
      light: { exposure: 0, temp: 0, tint: 0 },
      recipe: { push: 0, chroma: 0, print: 0, grade: 0, vignette: 0 },
      touched: {},
      sel: selNew('film', 'film')
    };
    GIVEN.forEach(function (k) { f.recipe[k] = givenDefault(k, film); f.touched[k] = false; });
    return frameCopy(f);
  }

  function frameGet(frame, id) {
    var c = CONTROLS[id];
    if (!c) return undefined;
    switch (c.store) {
      case 'film': return frame.film;
      case 'paper': var p = paperOf(frame); return p ? p.id : null;
      case 'strength': return frame.strength;
      case 'light': return frame.light[c.key];
      default: return fix((c.sign || 1) * frame.recipe[c.key]);
    }
  }

  function roundShown(c, v) {
    return clamp(fix(Math.round(v / c.fine) * c.fine), c.min, c.max);
  }

  function frameSet(frame, id, v) {
    var c = CONTROLS[id];
    if (!c) return undefined;
    var film = filmRec(frame.film);
    if (c.store === 'film') return frame.film;
    if (film === NO_FILM) return frameGet(frame, id);        // the photo as shot takes no values
    if (c.store === 'paper') {
      var hand = (v && film && v !== film.paper && paperRec(v)) ? v : null;
      if (hand !== (frame.paperHand || null)) { frame.paperHand = hand; frame.ownId = null; }
      return frameGet(frame, 'paper');
    }
    if (!isNum(v)) return frameGet(frame, id);
    var shown = roundShown(c, v);
    if (c.store === 'strength') {
      if (frame.strength !== shown) { frame.strength = shown; frame.ownId = null; }
      return shown;
    }
    if (c.store === 'light') {
      frame.light[c.key] = shown;                 // the light is not part of a recipe: ownId stays
      return shown;
    }
    var stored = fix((c.sign || 1) * shown);
    if (frame.recipe[c.key] !== stored) { frame.recipe[c.key] = stored; frame.ownId = null; }
    // touched exactly when the value was left away from the film's default
    if (GIVEN.indexOf(id) >= 0) {
      var touched = shown !== givenDefault(id, film);
      if (!!frame.touched[id] !== touched) { frame.touched[id] = touched; frame.ownId = null; }
    }
    return shown;
  }

  function frameWith(frame, id, v) {
    var f = frameCopy(frame);
    frameSet(f, id, v);
    return f;
  }

  // Film change: every untouched film-given value takes the new film's default; touched
  // values, development, print, vignette, strength and the light stay; ownId clears.
  // «Оригинал» takes everything away; what is selected is not part of that.
  function frameWithFilm(frame, filmId) {
    var film = filmRec(filmId);
    var f = frameCopy(frame);
    if (!film) return f;
    if (film === NO_FILM) {
      var n = frameNew(NONE);
      if (f.sel) n.sel = f.sel; else delete n.sel;
      return n;
    }
    f.film = film.id;
    f.ownId = null;
    GIVEN.forEach(function (k) {
      if (!f.touched[k]) f.recipe[k] = givenDefault(k, film);
    });
    return f;
  }

  // An own recipe replaces exactly the recipe: film, paper, strength, values, touched flags.
  function frameWithOwn(frame, own) {
    var f = frameCopy(frame);
    if (!own || own.film === NONE || !filmRec(own.film)) return f;
    var src = frameNormal({ film: own.film, paperHand: own.paperHand, strength: own.strength, recipe: own.recipe, touched: own.touched });
    f.film = src.film;
    f.paperHand = src.paperHand;
    f.strength = src.strength;
    f.recipe = src.recipe;
    f.touched = src.touched;
    f.ownId = own.id === undefined ? null : own.id;
    return f;
  }

  function neutralize(f, id) {
    var c = CONTROLS[id];
    if (!c || c.store === 'film') return;
    if (c.store === 'paper') { f.paperHand = null; return; }
    var n = neutralOf(id, f.film);
    if (c.store === 'strength') f.strength = n;
    else if (c.store === 'light') f.light[c.key] = n;
    else f.recipe[c.key] = fix((c.sign || 1) * n);
  }

  // The frame a hold shows: without one control, or without the corrections of one place.
  // (For the control or the place «Плёнка» the stage shows the original instead: a frame
  // cannot be drawn without a film.)
  function frameWithout(frame, kind, arg) {
    var f = frameCopy(frame);
    if (kind === 'control') neutralize(f, arg);
    else if (kind === 'place') {
      var pl = place(arg, f.film);
      if (pl) pl.controls.forEach(function (id) { neutralize(f, id); });
    }
    return f;
  }

  function frameModified(frame, id) {
    var film = filmRec(frame.film);
    if (!available(id, film) || id === 'film') return false;
    if (id === 'paper') {
      // modified: the paper in force is not the film's usual one. A hand-picked paper that happens to be the
      // usual paper of this film waits, as it waits on a film that does not list it.
      var inForce = paperOf(frame, film);
      return !!(inForce && inForce.id !== film.paper);
    }
    return frameGet(frame, id) !== defaultOf(id, film);
  }

  function placeModified(frame, placeId) {
    var pl = place(placeId, frame.film);
    if (!pl) return false;
    for (var i = 0; i < pl.controls.length; i++) if (frameModified(frame, pl.controls[i])) return true;
    return false;
  }

  // A frame read from storage or from a snapshot: every number made valid, every part present.
  function frameNormal(data) {
    if (!data || typeof data !== 'object') return null;
    var film = filmRec(data.film);
    if (!film) return null;
    var f = frameNew(film.id);
    if (film === NO_FILM) return f;               // it has one form, whatever else was stored
    var light = data.light || {}, recipe = data.recipe || {}, touched = data.touched || {};
    f.paperHand = paperRec(data.paperHand) ? data.paperHand : null;
    f.ownId = (typeof data.ownId === 'number' && isFinite(data.ownId)) ? data.ownId : null;
    if (isNum(data.strength)) f.strength = roundShown(CONTROLS.strength, data.strength);
    LIGHT.forEach(function (k) { if (isNum(light[k])) f.light[k] = roundShown(CONTROLS[k], light[k]); });
    RECIPE.forEach(function (k) {
      if (!isNum(recipe[k])) return;
      var c = CONTROLS[k === 'print' ? 'lamp' : k];
      f.recipe[k] = roundShown(c, recipe[k]);
    });
    // an untouched value follows the film: that is what the flag means
    GIVEN.forEach(function (k) {
      f.touched[k] = touched[k] === true;
      if (!f.touched[k]) f.recipe[k] = givenDefault(k, film);
    });
    var sel = data.sel;
    if (sel && typeof sel === 'object') {
      var s = selNew(null, null);
      PLACE_IDS.forEach(function (p) {
        var want = sel.last && sel.last[p];
        if (has(want) && CONTROLS[want].place === p) s.last[p] = want;
      });
      if (sel.faces) {
        if (sel.faces.grain === 'grainSize') s.faces.grain = 'grainSize';
        if (sel.faces.halation === 'halationRadius') s.faces.halation = 'halationRadius';
      }
      s.place = PLACE_IDS.indexOf(sel.place) >= 0 ? sel.place : 'film';
      f.sel = s;
      s.control = selResolve(f, s.place, has(sel.control) ? sel.control : s.last[s.place]);
      s.last[s.place] = s.control;
      if (s.control === 'grain' || s.control === 'grainSize') s.faces.grain = s.control;
      if (s.control === 'halation' || s.control === 'halationRadius') s.faces.halation = s.control;
    }
    return f;
  }

  // ===========================================================================
  // The engine's view of a frame
  // ===========================================================================

  function toEngine(frame) {
    var film = filmRec(frame.film), none = film === NO_FILM;
    // without a film the engine still wants one: any will do at strength 0
    if (none) film = FilmLab.films[0];
    var bw = !!film && film.type === 'bw';
    var l = frame.light, r = frame.recipe;
    return {
      film: film,
      paper: paperOf(frame, film),
      params: {
        exposure: l.exposure,
        temp: l.temp / 100,
        tint: bw ? 0 : l.tint / 100,          // hidden for black-and-white film: sent as 0
        push: r.push,
        chroma: bw ? 0 : r.chroma / 100,      // the same
        print: r.print,
        grade: r.grade / 100,
        grain: r.grain / 100,
        grainSize: r.grainSize,
        halation: r.halation / 100,
        halationRadius: r.halationRadius,
        bloom: r.bloom / 100,
        vignette: r.vignette / 100
      },
      strength: none ? 0 : frame.strength / 100
    };
  }

  // ===========================================================================
  // «Проба»
  // ===========================================================================

  // Five consecutive members of a list around the index 'at', centred where the list allows.
  function fiveAround(list, at) {
    var from = clamp(at - 2, 0, Math.max(0, list.length - 5));
    return list.slice(from, from + 5);
  }

  function nearestIndex(values, v) {
    var best = 0;
    for (var i = 1; i < values.length; i++) if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
    return best;
  }

  function probaSteps(id, v, film) {
    var c = CONTROLS[id];
    if (!c || !c.proba) return null;
    film = filmRec(film);
    if (!isNum(v)) v = defaultOf(id, film);
    var p = c.proba, list;
    if (p.set) return p.set.slice();
    if (p.stops) return FORMAT_STOPS.map(function (s) { return s.v; });
    if (id === 'grade' && film && film.type === 'bw') {
      list = SEATS.map(function (s) { return s.v; });
      return fiveAround(list, nearestIndex(list, v));
    }
    v = roundShown(c, v);
    // five consecutive k that include 0 and keep every value in range, centred when possible
    var lo, hi, k, out = [];
    if (p.mul) {
      lo = Math.ceil(4 * log2(c.min / v) - 1e-9);
      hi = Math.floor(4 * log2(c.max / v) + 1e-9);
      k = clamp(-2, Math.max(lo, -4), Math.min(hi - 4, 0));
      for (var i = 0; i < 5; i++) out.push(clamp(fix(v * Math.pow(2, (k + i) / 4)), c.min, c.max));
      return out;
    }
    lo = Math.ceil((c.min - v) / p.step - 1e-9);
    hi = Math.floor((c.max - v) / p.step + 1e-9);
    k = clamp(-2, Math.max(lo, -4), Math.min(hi - 4, 0));
    for (var j = 0; j < 5; j++) out.push(clamp(fix(v + (k + j) * p.step), c.min, c.max));
    return out;
  }

  // ===========================================================================
  // The tape
  // ===========================================================================

  var scaleCache = {};

  function scale(id, film) {
    var c = control(id, film);
    if (!c || c.kind === 'film' || c.kind === 'paper') return null;
    film = filmRec(film);
    var cacheKey = id + '|' + (film ? film.id : '');
    if (scaleCache[cacheKey]) return scaleCache[cacheKey];

    var raw = CONTROLS[id];
    var log = c.kind === 'log' || c.kind === 'stops';
    var named = c.kind === 'stops' || c.kind === 'seats';
    var min = c.min, max = c.max;

    function p(v) { return log ? LENGTH / 2 * (1 + log2(v)) : (v - min) * LENGTH / (max - min); }
    function inverse(px) {
      var v = log ? Math.pow(2, px / (LENGTH / 2) - 1) : min + px * (max - min) / LENGTH;
      return clamp(v, min, max);
    }
    function limit(v) { return clamp(v, min, max); }

    var stops = null;
    if (c.kind === 'stops') {
      stops = FORMAT_STOPS.map(function (s) { return { v: s.v, p: p(s.v), name: UI.t(s.name), end: s.v === min || s.v === max }; });
    } else if (c.kind === 'seats') {
      stops = UI.grade.seats.map(function (s) { return { v: s.v, p: p(s.v), name: s.name, end: s.end }; });
    }
    // the major graduations of «Радиус»: ×0,71, ×1, ×1,41 between the two ends
    var pages = c.kind === 'log' ? [0.5, 0.71, 1, 1.41, 2] : null;

    function round(v, gear) {
      var s = (gear === 'fine' || !c.coarse) ? c.fine : c.coarse;
      return clamp(fix(Math.round(v / s) * s), min, max);
    }

    function nextOf(values, v, dir) {
      var i;
      if (dir > 0) { for (i = 0; i < values.length; i++) if (values[i] > v + 1e-9) return values[i]; }
      else { for (i = values.length - 1; i >= 0; i--) if (values[i] < v - 1e-9) return values[i]; }
      return limit(v);
    }

    function nextMultiple(v, s, dir) {
      var k = v / s;
      var n = dir > 0 ? Math.floor(k + 1e-6) + 1 : Math.ceil(k - 1e-6) - 1;
      return clamp(fix(n * s), min, max);
    }

    function step(v, dir, gear) {
      dir = dir < 0 ? -1 : 1;
      if (gear !== 'fine' && named) return nextOf(stops.map(function (s) { return s.v; }), v, dir);
      return nextMultiple(v, gear === 'fine' ? c.fine : c.coarse, dir);
    }

    function page(v, dir) {
      dir = dir < 0 ? -1 : 1;
      if (named) return nextOf(stops.map(function (s) { return s.v; }), v, dir);
      if (pages) return nextOf(pages, v, dir);
      return nextMultiple(v, raw.major, dir);
    }

    function snap(v) {
      if (!named) return round(v, 'fine');
      var best = stops[0], at = p(limit(v));
      stops.forEach(function (s) { if (Math.abs(s.p - at) < Math.abs(best.p - at)) best = s; });
      return best.v;
    }

    // Numerals of the tape: whole numbers where the step is whole, «+» on signed scales.
    function numeral(v, decimals) {
      var text = UI.fmt.number(v, decimals, c.signed);
      if (decimals && text === '0') return text;
      return (log ? '\u00D7' : '') + text;
    }

    // Fine gear: the ten times magnified tape shows 26 to 32 px of the scale per window, so a
    // fixed «every 5» often leaves it without a single number. A numeral stands on every multiple of the
    // smallest of 1, 2, 5 × 10ⁿ that keeps neighbours at least 56 px apart at that place of the tape.
    function fineEvery(v) {              // in hundredths
      var cands = c.fine >= 1 ? [100, 200, 500, 1000] : [1, 2, 5, 10, 20, 50, 100];
      for (var i = 0; i < cands.length; i++) {
        var s = cands[i] / 100, b = v + s <= max ? v + s : v - s;
        if (Math.abs(p(b) - p(v)) * 10 >= 56) return cands[i];
      }
      return cands[cands.length - 1];
    }

    function gridTicks(minor, major, every, decimals, lo, hi, labelled, auto) {
      var out = [];
      var m = hundredths(minor), mj = hundredths(major), ev = hundredths(every);
      var from = Math.ceil(hundredths(lo) / m - 1e-9), to = Math.floor(hundredths(hi) / m + 1e-9);
      for (var k = from; k <= to; k++) {
        var h = k * m, v = h / 100;
        var end = h === hundredths(min) || h === hundredths(max);
        var e = auto ? fineEvery(v) : ev;
        out.push({
          v: v, p: p(v),
          kind: end ? 'end' : (h % mj === 0 ? 'major' : 'minor'),
          label: labelled && h % e === 0 ? numeral(v, auto && e < 10 ? 2 : decimals) : null
        });
      }
      return out;
    }

    // Stops and seats lie over a grid: where one falls on a graduation it replaces it.
    function withStops(list, lo, hi) {
      stops.forEach(function (s) {
        if (s.v < lo - 1e-9 || s.v > hi + 1e-9) return;
        var tick = { v: s.v, p: s.p, kind: s.end ? 'end' : 'major', label: s.name };
        for (var i = 0; i < list.length; i++) {
          if (Math.abs(list[i].v - s.v) < 1e-9) { list[i] = tick; return; }
        }
        list.push(tick);
      });
      return list.sort(function (a, b) { return a.v - b.v; });
    }

    function ticks(gear, from, to) {
      var lo = from === undefined ? min : Math.max(min, from);
      var hi = to === undefined ? max : Math.min(max, to);
      if (!(lo <= hi)) return [];
      if (gear === 'fine') {
        // the magnified tape: whole-unit scales 1 / 5, the others 0,01 / 0,05; numerals as fineEvery says
        var list = c.fine >= 1
          ? gridTicks(1, 5, 5, 0, lo, hi, c.kind !== 'seats', true)
          : gridTicks(0.01, 0.05, 0.1, 1, lo, hi, true, true);
        return named ? withStops(list, lo, hi) : list;
      }
      if (named) return withStops([], lo, hi);
      if (c.kind === 'log') {
        // a graduation every tenth of a doubling; major at ×0,71, ×1, ×1,41
        var out = [];
        for (var k = 0; k <= 20; k++) {
          var v = Math.pow(2, k / 10 - 1);
          if (v < lo - 1e-9 || v > hi + 1e-9) continue;
          out.push({
            v: v, p: p(v),
            kind: (k === 0 || k === 20) ? 'end' : (k % 5 === 0 ? 'major' : 'minor'),
            label: k % 10 === 0 ? '\u00D7' + UI.fmt.number(v, v < 1 ? 1 : 0, false) : null
          });
        }
        return out;
      }
      return gridTicks(raw.minor, raw.major, raw.numeral, raw.numeral < 1 ? 1 : 0, lo, hi, true);
    }

    scaleCache[cacheKey] = Object.freeze({
      id: id, kind: c.kind, min: min, max: max, def: c.def, length: LENGTH,
      coarse: c.coarse, fine: c.fine, named: named, stops: stops,
      p: p, v: inverse, clamp: limit, round: round, step: step, page: page, snap: snap, ticks: ticks
    });
    return scaleCache[cacheKey];
  }

  // ===========================================================================
  // Export
  // ===========================================================================

  UI.NONE = NONE;
  UI.filmOf = filmRec;
  UI.places = places;
  UI.place = place;
  UI.placeOf = placeOf;
  UI.control = control;
  UI.defaultOf = defaultOf;
  UI.neutralOf = neutralOf;
  UI.papersOf = papersOf;
  UI.paperOf = paperOf;
  UI.toEngine = toEngine;
  UI.probaSteps = probaSteps;
  UI.scale = scale;

  UI.frameNew = frameNew;
  UI.frameCopy = frameCopy;
  UI.frameGet = frameGet;
  UI.frameSet = frameSet;
  UI.frameWith = frameWith;
  UI.frameWithFilm = frameWithFilm;
  UI.frameWithOwn = frameWithOwn;
  UI.frameWithout = frameWithout;
  UI.frameModified = frameModified;
  UI.placeModified = placeModified;
  UI.frameNormal = frameNormal;
  UI.selResolve = selResolve;

  // ids, for the modules that walk the table
  UI.ids = Object.freeze({
    places: Object.freeze(PLACE_IDS.slice()),
    controls: Object.freeze(Object.keys(CONTROLS)),
    light: Object.freeze(LIGHT.slice()),
    recipe: Object.freeze(RECIPE.slice()),
    given: Object.freeze(GIVEN.slice())
  });

  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
