/*
 * Darkslide — js/state.js: the event bus, the data model, history, persistence and the hot
 * snapshot.
 *
 * The state never talks to the engine or the DOM: it changes plain data and emits events.
 * Loads after engine.js, films.js, copy.js, controls.js and recipe.js as a classic script, and
 * in Node. window, localStorage and timers are touched only inside functions and guarded.
 *
 * THE BUS
 *   UI.on(type, fn) -> function      adds a listener; the returned function removes it
 *   UI.emit(type, payload)           calls the listeners in the order they were added. A listener
 *                                    that throws is logged (console.error) and the others still run
 *
 * EVENTS THE STATE EMITS (other modules emit layout, pointers, hidden, view, engine, sheet,
 * busy and drag)
 *   'frame'   { id, prev, source, fresh }   another frame is current. EVERYTHING that hangs on
 *             the frame changed: look, values, selection, history. No other event follows:
 *             re-read the state. source is what openFrame was given (an own photo) or null;
 *             fresh is true for a frame that starts its life now
 *   'value'   { id, v, live }        one control changed. v is the shown value. live is true
 *             while a gesture moves it (only when the value really moved); every gesture ends
 *             with one event where live is false (commit and cancel included; cancel adds
 *             cancelled: true)
 *   'look'    { film, paper }        the film or the paper changed, or several values changed
 *             at once (film, paper, own recipe, undo, redo, jump, place reset, full reset, pasted
 *             recipe): re-read every value. film and paper are ids (paper null for slide film)
 *   'select'  { place, control }     the selection changed
 *   'commit'  { step, merged }       a history step was written. merged: the step continues a
 *             run of steps on one control and was updated instead of added. A run
 *             that came back to the value it began with leaves no step: then removed is true
 *             and step is the step that is current again
 *   'history' { i, n, kind, step }   the history pointer or length changed. kind: 'commit' |
 *             'undo' | 'redo' | 'jump'; step: the step written, undone, redone or jumped to
 *   'strip'   { entry, on }          the strip changed
 *   'own'     { id, kind }           the own recipes changed; kind: 'saved' | 'deleted' | 'restored'
 *   'setting' { key, v }             a setting changed
 *   Order: a call changes everything it changes (frame, selection, history, strip, own recipes)
 *   before its first event, so a listener may read any of it at any event. A call that finds
 *   a gesture open (select, a film change, undo, openFrame, a value of another control, …)
 *   first ends it as commit() would and says so ('value', 'commit', 'history'), then does its
 *   own work. A discrete step: 'value', 'commit', 'history'. Film, paper, own recipe, resets,
 *   paste: 'look', perhaps 'select', 'commit', 'history'. Undo, redo, jump: 'look', perhaps
 *   'select', 'history'. «Оригинал» is a film change: 'look' (film 'none', paper null),
 *   'select' when anything but the film was selected, 'commit' (the step «Оригинал»), 'history'.
 *
 * SHAPES (plain JSON)
 *   frame     { film, paperHand, ownId, strength,
 *               light:   { exposure, temp, tint },
 *               recipe:  { push, chroma, print, grade, grain, grainSize, halation, halationRadius,
 *                          bloom, vignette },
 *               touched: { grain, grainSize, halation, halationRadius, bloom },
 *               sel:     { place, control, last: { film, light, dev, print, texture },
 *                          faces: { grain: 'grain' | 'grainSize', halation: 'halation' | 'halationRadius' } } }
 *             Numbers are stored in the units shown, except recipe.print (engine sign: plus is
 *             lighter; density = −print, lamp = +print). sel.faces remembers which face each
 *             two-faced cell shows. ownId is the number of the own
 *             recipe whose values the frame holds, or null: the link goes as soon as a recipe
 *             value differs, and a link found in an old step or in storage is believed only
 *             while the values agree (numbers are reused after a delete).
 *   step      { label, sel, state }  label: { id, from, to } (shown values) or { text };
 *             sel: { place, control } of what changed; state: the frame after the step, without
 *             sel. Step 0 of every history is «Кадр открыт». Draw labels with UI.stepLabel.
 *             film 'none' (UI.NONE) is «Оригинал», the photo as shot: such a frame has the one form of
 *             UI.frameNew('none') (js/controls.js), and stored data with it is read as that form.
 *             A photo opened for the first time starts so. While a frame has no film, only the
 *             film, an own recipe or a pasted recipe with a film changes it: set, reset, setPaper,
 *             select of another place and saveOwn do nothing.
 *   own       { id, name, film, paperHand, strength, recipe, touched }
 *   store     { v: 1, frame, frames: { id: frame }, strip: [filmId | 'own:<n>'], own: [own],
 *               settings: { ruler: 'tape' | 'needle', click, histogram, exportEdge (0 | 3000 |
 *               2048 | 1280), exportType: 'jpeg' | 'png', exportSeq, textScale (1 | 1.15 | 1.3),
 *               check, hints: { id: true } } }
 *             under the localStorage key 'proyavka.v1'
 *
 * UI.state — READING (never write into what these return)
 *   .frame                 the current frame (a getter: always the live object)
 *   .frameId               its id: a scene id or 'own'
 *   .frames                { id: frame } of every frame opened so far ('own' included)
 *   .settings              the settings object
 *   .lastDemo              id of the demo frame shown last (where to go when an own photo is lost)
 *   .ui                    { hidden, view }: the two interface flags of the hot snapshot. The
 *                          stage writes hidden, the sheets write view (the open view's name or
 *                          null); after load() they hold what the snapshot had, until those
 *                          two modules write again
 *   .film() -> film record (at 'none' that of UI.filmOf('none'))      .paper() -> paper record | null
 *   .get(id) -> shown value             density = −print, lamp = +print, paper and film: ids
 *   .read(id) -> { num, word }          the readout of the current value (UI.fmt.read)
 *   .cell(id) -> string                 the cell text of the current value (UI.fmt.cell)
 *   .label(id) -> string                the control's label for the current film
 *   .formula() -> { text, parts }       UI.formula of the current frame
 *   .isModified(id) -> boolean          differs from its default; paper: hand-picked and in force
 *   .placeModified(placeId) -> boolean  any control of the place is modified
 *   .anyModified() -> boolean           anything «Сбросить поправки» would change
 *   .isTouched(id) -> boolean           the touched flag of a film-given control
 *   .places() -> [place]                UI.places of the current film
 *   .place() -> place                   the open place
 *   .shown(cellId) -> control id        the face a cell shows ('grain' or 'grainSize', …)
 *   .history() -> { i, steps }          the current frame's history; steps[i] is the present
 *   .canUndo() -> boolean               .canRedo() -> boolean
 *   .strip() -> [entry]                 a copy; entries are film ids and 'own:<n>'
 *   .onStrip(entry) -> boolean          .applied() -> entry of the look in force; 'none' without a
 *                          film: it is never an entry of the strip
 *   .own() -> [own]                     a copy, by id      .ownById(n) -> own | null
 *   .ownPhoto() -> { width, height } | null    the own photo held in memory
 *   .view() -> { zoom, cx, cy }         the current frame's view (memory only)
 *   .setView(view)                      remembers it; no event
 *   .lookFor(spec) -> { film, paper, params, strength } | null
 *                          what the engine needs to show another look on the current frame:
 *                          spec is a film id, 'none' (the original: strength 0), 'own:<n>', { film: id } or { own: n }. For thumbnails
 *                          and for the film peek
 *   .hintSeen(id) -> boolean
 *
 * UI.state — WRITING (each returns what it did; nothing throws on bad arguments)
 *   .set(id, v, live) -> shown value    live true: part of a gesture, no step yet. live false or
 *                          omitted: the value is set and committed at once; such steps on one
 *                          control less than 800 ms apart form one history step (for a step
 *                          that must stand alone: set(id, v, true), then commit())
 *   .commit() -> step | null            ends the gesture: one step if the value changed
 *   .cancel() -> boolean                ends the gesture and puts the start value back; no step
 *   .applyFilm(id) -> step | null       film change; also takes 'own:<n>' and 'none'
 *   .setPaper(id) -> step | null        a paper of the current film; its usual paper lets go of
 *                          the hand-picked one
 *   .applyOwn(n) -> step | null
 *   .reset(id) -> step | null           the default returns, the touched flag clears; joins an
 *                          open gesture on the same control (the glide of js/ruler.js), one step
 *   .resetPlace(placeId) -> step | null       default: the open place; in «Плёнка» resets «Сила»
 *   .resetAll() -> step | null          light, development, print, texture, strength, paper
 *   .paste(text) -> { understood, skipped, step }   applies a recipe text as one step
 *   .undo() -> step | null              the step undone        .redo() -> step | null
 *   .jump(i) -> step | null             to step i of the history; writes no step
 *   .select(place, control) -> boolean  control omitted: the place's remembered control (for
 *                          «Плёнка»: the film), and nothing when the place is already open, but
 *                          for «Плёнка» with «Сила» selected: the film. False for a place with
 *                          no controls (every one but «Плёнка» without a film)
 *   .pick(cellId) -> boolean            a tap on a cell: selects it; the selected two-faced cell
 *                          turns over
 *   .walk(dir) -> boolean               the next (+1) or previous (−1) control of the open
 *                          place, second faces included; stops at the ends
 *   .openFrame(id, source) -> boolean   id: a scene id or 'own'. source { base, width, height }
 *                          starts a NEW own photo; 'own' without a source reopens the one held.
 *                          A frame that starts its life has no film and takes nothing from the
 *                          one before; only an own photo lost in a reload gets its recipe back
 *   .closeOwn() -> boolean              forgets the own photo (its source is gone)
 *   .toggleStrip(entry) -> boolean | null     entry defaults to .applied(); returns whether it
 *                          is on the strip now
 *   .saveOwn() -> own | null            stores the current recipe as «Своя N», smallest free N; null
 *                          without a film
 *   .deleteOwn(n) -> token | null       the token restores it: .restoreOwn(token)
 *   .restoreOwn(token) -> boolean
 *   .setting(key, v) -> boolean         .setting(key) -> value
 *   .hintDone(id)                       marks a hint as shown, once and for ever
 *   .dump() -> snapshot                 plain JSON for window.claude.hot.snapshot, the hot reload of
 *                          the page host (a Claude artifact); not called from a local server
 *   .load(hot) -> { from, lostOwn, ui } reads the snapshot if it is one, else localStorage, else
 *                          starts fresh. from: 'hot' | 'storage' | 'fresh'; lostOwn: an own photo
 *                          was open when the snapshot was taken (show the note hot.own); ui:
 *                          { hidden, view } as the snapshot had them. Emits nothing: call it
 *                          once, before the modules start. Until it is called the state is
 *                          the opening state in memory and nothing is written to storage
 *   .flush()                            writes storage now if something is waiting
 *   .env(options)                       for tests: { storage, now, setTimeout, clearTimeout };
 *                          storage null switches persistence off
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var KEY = 'proyavka.v1';
  var VERSION = 1;
  var SAVE_DELAY = 400;     // ms after the last change before storage is written
  var MERGE_MS = 800;       // steps on one control closer than this are one step
  var MAX_STEPS = 100;      // per frame, «Кадр открыт» included
  var FIRST_STRIP = ['portra400', 'gold200', 'cs800t', 'velvia50', 'trix400'];
  var EXPORT_EDGES = [0, 3000, 2048, 1280];
  var TEXT_SCALES = [1, 1.15, 1.3];

  // ===========================================================================
  // The bus
  // ===========================================================================

  var listeners = {};

  UI.on = function (type, fn) {
    if (typeof fn !== 'function') return function () {};
    (listeners[type] = listeners[type] || []).push(fn);
    return function () {
      var list = listeners[type], i = list ? list.indexOf(fn) : -1;
      if (i >= 0) list.splice(i, 1);
    };
  };

  UI.emit = function (type, payload) {
    var list = listeners[type];
    if (!list || !list.length) return;
    list = list.slice();                    // a listener may add or remove listeners
    for (var i = 0; i < list.length; i++) {
      try {
        list[i](payload);
      } catch (e) {
        if (typeof console !== 'undefined' && console.error) console.error('[darkslide] a listener of "' + type + '" failed', e);
      }
    }
  };

  var emit = UI.emit;

  // ===========================================================================
  // Environment: storage and timers, guarded
  // ===========================================================================

  var env = { storage: undefined, now: null, setTimeout: null, clearTimeout: null };

  function now() { return env.now ? env.now() : Date.now(); }

  function storage() {
    if (env.storage !== undefined) return env.storage;
    // only a page has a store of its own (Node warns when its experimental localStorage is touched)
    if (typeof window === 'undefined') return null;
    try { return root.localStorage || null; } catch (e) { return null; }
  }

  function later(fn, ms) {
    if (env.setTimeout) return env.setTimeout(fn, ms);
    if (typeof setTimeout !== 'function') return null;
    var id = setTimeout(fn, ms);
    if (id && typeof id.unref === 'function') id.unref();   // Node: do not keep the process alive
    return id;
  }

  function never(id) {
    if (id === null || id === undefined) return;
    if (env.clearTimeout) env.clearTimeout(id);
    else if (typeof clearTimeout === 'function') clearTimeout(id);
  }

  // ===========================================================================
  // Data
  // ===========================================================================

  var store = null;          // the store of the header
  var histories = {};        // frame id -> { i, steps }
  var views = {};            // frame id -> { zoom, cx, cy }
  var ownPhoto = null;       // { width, height } of the own photo in memory
  var lastDemo = null;
  var pendingOwn = null;     // the state of an own photo that a reload took away; the next file opened takes it up,
                             // unless a step was written first (then it opens as shot, as any new photo)
  var gesture = null;        // the open gesture: { id, before, live }
  var noMerge = true;        // the next step starts a new run
  var canPersist = true;     // false once a foreign `v` was found under our key
  var loaded = false;        // nothing is written before load() has read what is stored
  var dirty = false;
  var saveTimer = null;
  var ui = { hidden: false, view: null };

  function sceneIds() {
    return FilmLab.scenes && FilmLab.scenes.length ? FilmLab.scenes.map(function (s) { return s.id; }) : null;
  }

  function firstFrameId() {
    var ids = sceneIds();
    return (!ids || ids.indexOf('night') >= 0) ? 'night' : ids[0];
  }

  function isScene(id) {
    var ids = sceneIds();
    return typeof id === 'string' && id !== 'own' && id !== '' && (!ids || ids.indexOf(id) >= 0);
  }

  // The opening state: CineStill 800T on its usual paper, exposure +0,30
  // the only value set by hand, so every film tried on it shows its own grain; «Свет» / «Экспозиция»
  // selected: the first drag is visible at once.
  function openingFrame() {
    var films = FilmLab.films || [];
    var film = (FilmLab.filmById && FilmLab.filmById('cs800t')) || films[0];
    if (!film) return null;
    var f = UI.frameNew(film.id);
    UI.frameSet(f, 'exposure', 0.3);
    f.sel.place = 'light';
    f.sel.control = 'exposure';
    f.sel.last.light = 'exposure';
    return f;
  }

  // First run: five films, those the catalogue has; with fewer than three, the first of each group.
  function firstStrip() {
    var films = FilmLab.films || [];
    var out = FIRST_STRIP.filter(function (id) { return !!FilmLab.filmById(id); });
    if (out.length >= 3) return out;
    var seen = {};
    out = [];
    films.forEach(function (f) { if (!seen[f.group]) { seen[f.group] = true; out.push(f.id); } });
    return out;
  }

  function defaultSettings() {
    return { ruler: 'tape', click: false, histogram: false, exportEdge: 0, exportType: 'jpeg', exportSeq: 0,
             textScale: 1, check: false, hints: {} };
  }

  function freshStore() {
    var id = firstFrameId(), frames = {};
    frames[id] = openingFrame();
    return { v: VERSION, frame: id, frames: frames, strip: firstStrip(), own: [], settings: defaultSettings() };
  }

  // --- snapshots of the part of a frame that history keeps ---------------------

  function snap(f) {
    var c = UI.frameCopy(f);
    return { film: c.film, paperHand: c.paperHand, ownId: c.ownId, strength: c.strength,
             light: c.light, recipe: c.recipe, touched: c.touched };
  }

  function put(f, s) {
    var c = UI.frameCopy(s);
    f.film = c.film; f.paperHand = c.paperHand; f.ownId = c.ownId; f.strength = c.strength;
    f.light = c.light; f.recipe = c.recipe; f.touched = c.touched;
  }

  function same(a, b) { return JSON.stringify(a) === JSON.stringify(b); }

  function cur() { return store.frames[store.frame]; }
  function curFilm() { return UI.filmOf(cur().film); }
  function bare() { return cur().film === UI.NONE; }         // «Оригинал»: no film
  function paperId(f) { var p = UI.paperOf(f); return p ? p.id : null; }

  // --- history -----------------------------------------------------------------

  function newHistory(f) {
    return { i: 0, steps: [{ label: { text: UI.t('step.open') }, sel: { place: f.sel.place, control: f.sel.control },
                            state: snap(f), t: 0, run: null }] };
  }

  function hist() {
    var id = store.frame;
    if (!histories[id]) histories[id] = newHistory(cur());
    return histories[id];
  }

  // At most 100 steps: the oldest change melts into «Кадр открыт».
  function trim(h) {
    while (h.steps.length > MAX_STEPS) {
      h.steps[0] = { label: h.steps[0].label, sel: h.steps[0].sel, state: h.steps[1].state, t: 0, run: null };
      h.steps.splice(1, 1);
      h.i--;
    }
  }

  function tellHistory(kind, step) {
    var h = hist();
    emit('history', { i: h.i, n: h.steps.length, kind: kind, step: step });
  }

  // Writes a step, or continues a run of steps on one control (runId). It tells nobody: the
  // caller first emits what changed and then calls tellStep, so that every listener, from the
  // first event on, finds the frame and its history complete.
  function writeStep(label, sel, after, runId) {
    pendingOwn = null;        // work has gone on: a photo opened now is a new one
    var h = hist(), t = now(), top = h.steps[h.i];
    if (runId && !noMerge && h.i > 0 && h.i === h.steps.length - 1 && top.run === runId && t - top.t < MERGE_MS) {
      if (label.text !== undefined) top.label = label; else top.label.to = label.to;
      top.state = after;
      top.t = t;
      var removed = same(h.steps[h.i - 1].state, after);
      if (removed) {
        // the run came back to where it began: no step is left of it
        h.steps.pop();
        h.i--;
        top = h.steps[h.i];
      }
      scheduleSave();
      return { step: top, merged: true, removed: removed };
    }
    h.steps.length = h.i + 1;               // a new step ends the redo branch
    var step = { label: label, sel: sel, state: after, t: t, run: runId || null };
    h.steps.push(step);
    h.i++;
    trim(h);
    noMerge = false;
    scheduleSave();
    return { step: step, merged: false, removed: false };
  }

  // 'commit' and 'history' for a step just written; returns the step (null when a run vanished).
  function tellStep(w) {
    emit('commit', w.removed ? { step: w.step, merged: true, removed: true } : { step: w.step, merged: w.merged });
    tellHistory('commit', w.step);
    return w.removed ? null : w.step;
  }

  // --- selection ---------------------------------------------------------------

  function setSel(f, place, control) {
    var s = f.sel;
    if (s.place === place && s.control === control) return false;
    s.place = place;
    s.control = control;
    s.last[place] = control;
    if (control === 'grain' || control === 'grainSize') s.faces.grain = control;
    if (control === 'halation' || control === 'halationRadius') s.faces.halation = control;
    return true;
  }

  // After a film change the selected control may not exist any more; without a film there is one.
  function reselect(f) {
    if (f.film === UI.NONE) return setSel(f, 'film', 'film');
    return setSel(f, f.sel.place, UI.selResolve(f, f.sel.place, f.sel.control));
  }

  function tellSelect() {
    var s = cur().sel;
    emit('select', { place: s.place, control: s.control });
  }

  // ===========================================================================
  // Gestures: set, commit, cancel
  // ===========================================================================

  function begin(id) {
    if (!gesture) gesture = { id: id, before: snap(cur()), live: false };
  }

  // Ends the open gesture: one step if the frame changed. A gesture that moved live ends with
  // one 'value' that is not live; 'tell' asks for that event after a discrete step too.
  function finish(tell) {
    if (!gesture) return null;
    var g = gesture, f = cur();
    gesture = null;
    var after = snap(f), w = null;
    if (!same(g.before, after)) {
      w = writeStep({ id: g.id, from: UI.frameGet(g.before, g.id), to: UI.frameGet(f, g.id) },
                    { place: UI.placeOf(g.id), control: g.id }, after, g.live ? null : g.id);
    }
    if (g.live || tell) emit('value', { id: g.id, v: UI.frameGet(f, g.id), live: false });
    return w ? tellStep(w) : null;
  }

  function set(id, v, live) {
    if (!store) return undefined;
    var c = UI.control(id);
    if (!c) return undefined;
    if (c.kind === 'film') { applyFilm(v); return cur().film; }
    if (c.kind === 'paper') { setPaper(v); return paperId(cur()); }
    if (bare()) return UI.frameGet(cur(), id);        // no film, nothing to set
    if (gesture && gesture.id !== id) finish();       // another control: the open gesture ends first
    begin(id);
    if (live) gesture.live = true;
    var was = UI.frameGet(cur(), id);
    var shown = UI.frameSet(cur(), id, v);
    if (live) {
      // a pointer that moved less than one step: nothing to tell
      if (shown !== was) emit('value', { id: id, v: shown, live: true });
    } else {
      // a discrete step: «−» «+», wheel, keys, the keypad, a test-strip pick
      finish(true);
    }
    return shown;
  }

  function cancel() {
    if (!gesture) return false;
    var g = gesture, f = cur();
    gesture = null;
    put(f, g.before);
    emit('value', { id: g.id, v: UI.frameGet(f, g.id), live: false, cancelled: true });
    return true;
  }

  // ===========================================================================
  // Changes of several values at once
  // ===========================================================================

  // Runs 'change' on the current frame; if the frame differs afterwards: 'look', perhaps
  // 'select', and one step. label may be a function of the frame after the change.
  function bulk(change, label, sel, runId) {
    if (!store) return null;
    finish();
    var f = cur(), before = snap(f);
    change(f);
    var after = snap(f);
    if (same(before, after)) return null;
    var moved = reselect(f);
    if (typeof label === 'function') label = label(f);
    var w = writeStep(label, sel || { place: f.sel.place, control: f.sel.control }, after, runId || null);
    emit('look', { film: f.film, paper: paperId(f) });
    if (moved) tellSelect();
    return tellStep(w);
  }

  function applyFilm(id) {
    if (typeof id === 'string' && id.indexOf('own:') === 0) return applyOwn(Number(id.slice(4)));
    var film = UI.filmOf(id);
    if (!film || !store) return null;
    return bulk(function (f) { put(f, UI.frameWithFilm(f, film.id)); },
      { text: film.id === UI.NONE ? film.short : UI.t('step.film', { short: film.short }) }, { place: 'film', control: 'film' });
  }

  function setPaper(id) {
    if (!store) return null;
    var film = curFilm();
    if (!film.papers || film.papers.indexOf(id) < 0 || !FilmLab.paperById(id)) return null;
    return bulk(function (f) { UI.frameSet(f, 'paper', id); },
      function (f) { return { text: UI.t('step.paper', { short: UI.paperOf(f).short }) }; },
      { place: 'print', control: 'paper' }, 'paper');
  }

  function applyOwn(n) {
    var own = ownById(n);
    if (!own) return null;
    return bulk(function (f) { put(f, UI.frameWithOwn(f, own)); },
      { text: own.name }, { place: 'film', control: 'film' });
  }

  function reset(id) {
    if (!store) return null;
    var c = UI.control(id, curFilm());
    if (!c || c.kind === 'film' || bare()) return null;
    if (c.kind === 'paper') {
      return bulk(function (f) { UI.frameSet(f, 'paper', null); },
        function (f) { var p = UI.paperOf(f); return { text: UI.t('step.paper', { short: p ? p.short : '' }) }; },
        { place: 'print', control: 'paper' });
    }
    if (gesture && gesture.id !== id) finish();
    begin(id);
    gesture.live = true;                    // a step of its own, never part of a run
    UI.frameSet(cur(), id, c.def);          // arriving on the default clears the touched flag
    return finish();
  }

  function resetPlace(placeId) {
    if (!store) return null;
    var film = curFilm();
    var pl = UI.place(placeId || cur().sel.place, film);
    if (!pl) return null;
    var labelId = pl.id === 'film' ? 'reset.strength' : (pl.id === 'print' && film.type === 'slide' ? 'reset.projector' : 'reset.' + pl.id);
    return bulk(function (f) {
      pl.controls.forEach(function (id) {
        if (id === 'film') return;
        UI.frameSet(f, id, id === 'paper' ? null : UI.defaultOf(id, film));
      });
    }, { text: UI.t(labelId) });
  }

  // Everything but the film: also the values the film hides for now (they would come back).
  function resetAll() {
    if (!store) return null;
    return bulk(function (f) {
      var n = snap(UI.frameNew(f.film)), was = snap(f);
      // the light is not part of a recipe: an own recipe that is itself untouched stays applied
      n.light = was.light;
      n.ownId = was.ownId;
      if (!same(n, was)) n.ownId = null;
      n.light = { exposure: 0, temp: 0, tint: 0 };
      put(f, n);
    }, { text: UI.t('reset.all') });
  }

  function paste(text) {
    var r = UI.recipe.parse(text);
    if (!store || !r.understood) return { understood: 0, skipped: r.skipped, step: null };
    var step = bulk(function (f) { put(f, UI.recipe.apply(f, r.patch)); }, { text: UI.t('step.paste') });
    return { understood: r.understood, skipped: r.skipped, step: step };
  }

  // ===========================================================================
  // Undo, redo, jump
  // ===========================================================================

  // Puts a history state into the frame and selects what the step changed.
  function travel(stateOfStep, sel) {
    var f = cur();
    put(f, stateOfStep);
    if (f.ownId !== null && !carries(f, ownById(f.ownId))) f.ownId = null;     // the own recipe was deleted since
    var moved = false;
    if (sel && f.film !== UI.NONE && UI.place(sel.place, f.film)) moved = setSel(f, sel.place, UI.selResolve(f, sel.place, sel.control));
    else moved = reselect(f);
    noMerge = true;
    scheduleSave();
    emit('look', { film: f.film, paper: paperId(f) });
    if (moved) tellSelect();
  }

  function undo() {
    if (!store) return null;
    finish();
    var h = hist();
    if (h.i <= 0) return null;
    var undone = h.steps[h.i];
    h.i--;
    travel(h.steps[h.i].state, undone.sel);
    tellHistory('undo', undone);
    return undone;
  }

  function redo() {
    if (!store) return null;
    finish();
    var h = hist();
    if (h.i >= h.steps.length - 1) return null;
    h.i++;
    var step = h.steps[h.i];
    travel(step.state, step.sel);
    tellHistory('redo', step);
    return step;
  }

  function jump(i) {
    if (!store) return null;
    finish();
    var h = hist();
    i = Math.round(Number(i));
    if (!(i >= 0 && i < h.steps.length) || i === h.i) return null;
    // as a run of undos or redos would leave it: the last step that moved is selected
    var sel = i < h.i ? h.steps[i + 1].sel : h.steps[i].sel;
    h.i = i;
    travel(h.steps[i].state, sel);
    tellHistory('jump', h.steps[i]);
    return h.steps[i];
  }

  // ===========================================================================
  // Selection
  // ===========================================================================

  function select(place, control) {
    if (!store) return false;
    var f = cur(), pl = UI.place(place, f.film);
    if (!pl || !pl.controls.length) return false;             // no such place, or it waits for a film
    var given = control !== undefined && control !== null;
    // a tap on the open place does nothing, but from «Сила» it leads back to the films
    if (!given && f.sel.place === place && !(place === 'film' && f.sel.control !== 'film')) return false;
    finish();
    // entering «Плёнка» selects the film: the strip shows
    var want = given ? control : (place === 'film' ? 'film' : f.sel.last[place]);
    if (!setSel(f, place, UI.selResolve(f, place, want))) return false;
    tellSelect();
    scheduleSave();
    return true;
  }

  function shown(cellId) {
    var f = cur();
    if (cellId === 'grain' || cellId === 'halation') {
      var face = f.sel.faces[cellId];
      return UI.control(face) ? face : cellId;
    }
    return cellId;
  }

  function pick(cellId) {
    if (!store) return false;
    var f = cur(), c = UI.control(cellId);
    if (!c) return false;
    if (c.faceOf) cellId = c.faceOf, c = UI.control(cellId);
    var face = shown(cellId);
    if (c.face && f.sel.place === c.place && f.sel.control === face) {
      return select(c.place, face === cellId ? c.face : cellId);      // the selected cell turns over
    }
    return select(c.place, face);
  }

  function walk(dir) {
    if (!store) return false;
    var f = cur(), pl = UI.place(f.sel.place, f.film);
    var i = pl.controls.indexOf(f.sel.control) + (dir < 0 ? -1 : 1);
    if (i < 0 || i >= pl.controls.length) return false;
    return select(pl.id, pl.controls[i]);
  }

  // ===========================================================================
  // Frames
  // ===========================================================================

  // A frame that starts its life is the photo as shot: nothing comes from the frame just left. Only an own
  // photo that a reload took away has a state of its own to go on from: its recipe, with neutral light.
  function freshFrame(kept) {
    if (!kept) return UI.frameNew(UI.NONE);
    var f = UI.frameCopy(kept);
    f.light = { exposure: 0, temp: 0, tint: 0 };
    return f;
  }

  function openFrame(id, source) {
    if (!store) return false;
    var isOwn = id === 'own';
    if (!isOwn && !isScene(id)) return false;
    if (isOwn && !source && !store.frames.own) return false;
    if (id === store.frame && !(isOwn && source)) return false;
    finish();
    var prev = store.frame, fresh = false;
    if (isOwn && source) {
      store.frames.own = freshFrame(pendingOwn);
      pendingOwn = null;
      histories.own = null;
      views.own = null;
      ownPhoto = { width: Number(source.width) || 0, height: Number(source.height) || 0 };
      fresh = true;
    } else if (!store.frames[id]) {
      store.frames[id] = freshFrame(null);
      histories[id] = null;
      views[id] = null;
      fresh = true;
    }
    store.frame = id;
    if (!isOwn) lastDemo = id;
    hist();
    noMerge = true;
    scheduleSave();
    emit('frame', { id: id, prev: prev, source: source || null, fresh: fresh });
    return true;
  }

  function closeOwn() {
    if (!store || !store.frames.own) return false;
    var wasCurrent = store.frame === 'own';
    if (wasCurrent) {
      gesture = null;                       // a gesture on a frame that is gone has nothing to commit
      store.frame = lastDemo;
      noMerge = true;
    }
    delete store.frames.own;
    histories.own = null;
    views.own = null;
    ownPhoto = null;
    scheduleSave();
    if (wasCurrent) emit('frame', { id: lastDemo, prev: 'own', source: null, fresh: false });
    return true;
  }

  // ===========================================================================
  // Strip and own recipes
  // ===========================================================================

  function ownById(n) {
    if (!store) return null;
    for (var i = 0; i < store.own.length; i++) if (store.own[i].id === n) return store.own[i];
    return null;
  }

  // Does this frame hold exactly this own recipe? (Numbers are reused after a delete, so a link
  // found in an old history step or in storage is believed only when the values agree.)
  function carries(f, own) {
    if (!f || !own) return false;
    var s = snap(f);
    return same({ film: s.film, paperHand: s.paperHand, strength: s.strength, recipe: s.recipe, touched: s.touched },
                { film: own.film, paperHand: own.paperHand, strength: own.strength, recipe: own.recipe, touched: own.touched });
  }

  function validEntry(entry) {
    if (typeof entry !== 'string') return false;
    if (entry.indexOf('own:') === 0) return !!ownById(Number(entry.slice(4)));
    return !!FilmLab.filmById(entry);
  }

  function applied() {
    var f = cur();
    return f.ownId !== null && ownById(f.ownId) ? 'own:' + f.ownId : f.film;
  }

  function toggleStrip(entry) {
    if (!store) return null;
    if (entry === undefined || entry === null) entry = applied();
    var i = store.strip.indexOf(entry);
    if (i >= 0) store.strip.splice(i, 1);
    else if (validEntry(entry)) store.strip.push(entry);
    else return null;
    scheduleSave();
    emit('strip', { entry: entry, on: i < 0 });
    return i < 0;
  }

  function copyOwn(o) {
    var c = UI.frameCopy({ film: o.film, paperHand: o.paperHand, ownId: null, strength: o.strength,
                           light: { exposure: 0, temp: 0, tint: 0 }, recipe: o.recipe, touched: o.touched });
    return { id: o.id, name: o.name, film: c.film, paperHand: c.paperHand, strength: c.strength, recipe: c.recipe, touched: c.touched };
  }

  function saveOwn() {
    if (!store || bare()) return null;       // «Оригинал» is no recipe
    finish();
    var n = 1;
    while (ownById(n)) n++;
    var f = cur(), s = snap(f);
    var rec = copyOwn({ id: n, name: UI.t('own.name', { n: n }), film: s.film, paperHand: s.paperHand,
                        strength: s.strength, recipe: s.recipe, touched: s.touched });
    store.own.push(rec);
    store.own.sort(function (a, b) { return a.id - b.id; });
    // the frame now carries this recipe; the present step of its history says so too
    f.ownId = n;
    var h = hist();
    h.steps[h.i].state.ownId = n;
    scheduleSave();
    emit('own', { id: n, kind: 'saved' });
    return copyOwn(rec);
  }

  function deleteOwn(n) {
    var rec = ownById(n);
    if (!rec) return null;
    var index = store.own.indexOf(rec);
    store.own.splice(index, 1);
    var entry = 'own:' + n, at = store.strip.indexOf(entry);
    if (at >= 0) store.strip.splice(at, 1);
    // frames that carried it keep their values and lose the link
    var linked = [];
    Object.keys(store.frames).forEach(function (id) {
      if (store.frames[id].ownId === n) { store.frames[id].ownId = null; linked.push(id); }
    });
    scheduleSave();
    emit('own', { id: n, kind: 'deleted' });
    if (at >= 0) emit('strip', { entry: entry, on: false });
    return { own: copyOwn(rec), index: index, strip: at, frames: linked };
  }

  function restoreOwn(token) {
    if (!store || !token || !token.own || ownById(token.own.id) || !FilmLab.filmById(token.own.film)) return false;
    var rec = copyOwn(token.own);
    store.own.push(rec);
    store.own.sort(function (a, b) { return a.id - b.id; });
    var entry = 'own:' + rec.id;
    if (token.strip >= 0 && store.strip.indexOf(entry) < 0) store.strip.splice(Math.min(token.strip, store.strip.length), 0, entry);
    // frames that still hold exactly this recipe carry it again
    (token.frames || []).forEach(function (id) {
      var f = store.frames[id];
      if (f && f.ownId === null && carries(f, rec)) f.ownId = rec.id;
    });
    scheduleSave();
    emit('own', { id: rec.id, kind: 'restored' });
    if (token.strip >= 0) emit('strip', { entry: entry, on: true });
    return true;
  }

  // ===========================================================================
  // Settings
  // ===========================================================================

  function validSetting(key, v) {
    switch (key) {
      case 'ruler': return v === 'tape' || v === 'needle';
      case 'click': case 'histogram': case 'check': return typeof v === 'boolean';
      case 'exportEdge': return EXPORT_EDGES.indexOf(v) >= 0;
      case 'exportType': return v === 'jpeg' || v === 'png';
      case 'exportSeq': return typeof v === 'number' && isFinite(v) && v >= 0 && Math.floor(v) === v;
      case 'textScale': return TEXT_SCALES.indexOf(v) >= 0;
      case 'hints': return !!v && typeof v === 'object';
    }
    return false;
  }

  function normalSettings(data) {
    var out = defaultSettings();
    if (!data || typeof data !== 'object') return out;
    Object.keys(out).forEach(function (key) {
      if (key === 'hints') {
        if (data.hints && typeof data.hints === 'object') {
          Object.keys(data.hints).forEach(function (id) { if (data.hints[id] === true) out.hints[id] = true; });
        }
      } else if (validSetting(key, data[key])) {
        out[key] = data[key];
      }
    });
    return out;
  }

  function setting(key, v) {
    if (!store) return arguments.length < 2 ? undefined : false;
    if (arguments.length < 2) return store.settings[key];
    if (!validSetting(key, v)) return false;
    if (key === 'hints') {
      v = normalSettings({ hints: v }).hints;
      if (same(v, store.settings.hints)) return false;
    } else if (store.settings[key] === v) {
      return false;
    }
    store.settings[key] = v;
    scheduleSave();
    emit('setting', { key: key, v: v });
    return true;
  }

  function hintDone(id) {
    if (!store || store.settings.hints[id] === true) return;
    store.settings.hints[id] = true;
    scheduleSave();
    emit('setting', { key: 'hints', v: store.settings.hints });
  }

  // ===========================================================================
  // Persistence
  // ===========================================================================

  // What is written: demo frames, strip, own recipes, settings. Own photos and histories are not.
  function persistable() {
    var frames = {};
    Object.keys(store.frames).forEach(function (id) {
      if (id !== 'own') frames[id] = UI.frameCopy(store.frames[id]);
    });
    var out = {
      v: VERSION,
      frame: store.frame === 'own' ? lastDemo : store.frame,
      frames: frames,
      strip: store.strip.slice(),
      own: store.own.map(copyOwn),
      settings: normalSettings(store.settings)
    };
    // The own photo's pixels cannot be kept; its state can, for the photo opened again after a reload.
    // Two more fields, written only while an own photo is (or was, before a reload) the frame in hand.
    var ownNow = store.frame === 'own' ? store.frames.own : pendingOwn;
    if (ownNow) { out.ownOpen = true; out.ownLast = UI.frameCopy(ownNow); }
    return out;
  }

  function saveNow() {
    saveTimer = null;
    if (!store || !dirty) return;
    if (gesture) {                          // never during a drag: look again later
      saveTimer = later(saveNow, SAVE_DELAY);
      return;
    }
    dirty = false;
    if (!canPersist || !loaded) return;
    try {
      var s = storage();
      if (s) s.setItem(KEY, JSON.stringify(persistable()));
    } catch (e) { /* the page is complete without storage */ }
  }

  function scheduleSave() {
    dirty = true;
    if (saveTimer !== null) never(saveTimer);
    saveTimer = later(saveNow, SAVE_DELAY);
  }

  function flush() {
    if (saveTimer !== null) { never(saveTimer); saveTimer = null; }
    if (gesture) return;
    saveNow();
  }

  // A stored object made safe. Unknown ids fall back: a frame to the opening rule, strip
  // entries and own recipes are dropped.
  function normalStore(data) {
    if (!data || typeof data !== 'object' || data.v !== VERSION) return null;
    var out = { v: VERSION, frame: null, frames: {}, strip: [], own: [], settings: normalSettings(data.settings) };

    var seen = {};
    (Array.isArray(data.own) ? data.own : []).forEach(function (o) {
      if (!o || typeof o.id !== 'number' || !(o.id >= 1) || Math.floor(o.id) !== o.id || seen[o.id]) return;
      var f = UI.frameNormal({ film: o.film, paperHand: o.paperHand, strength: o.strength, recipe: o.recipe, touched: o.touched });
      if (!f || f.film === UI.NONE) return;         // an own recipe is a film's
      seen[o.id] = { id: o.id, name: typeof o.name === 'string' && o.name ? o.name : UI.t('own.name', { n: o.id }),
                     film: f.film, paperHand: f.paperHand, strength: f.strength, recipe: f.recipe, touched: f.touched };
      out.own.push(seen[o.id]);
    });
    out.own.sort(function (a, b) { return a.id - b.id; });

    var frames = data.frames && typeof data.frames === 'object' ? data.frames : {};
    Object.keys(frames).forEach(function (id) {
      if (!isScene(id)) return;
      var f = UI.frameNormal(frames[id]) || openingFrame();
      if (!f) return;
      if (f.ownId !== null && !carries(f, seen[f.ownId])) f.ownId = null;
      out.frames[id] = f;
    });
    out.frame = isScene(data.frame) && out.frames[data.frame] ? data.frame : null;
    if (!out.frame) {
      out.frame = out.frames[firstFrameId()] ? firstFrameId() : (Object.keys(out.frames)[0] || firstFrameId());
      if (!out.frames[out.frame]) out.frames[out.frame] = openingFrame();
    }
    if (!out.frames[out.frame]) return null;

    if (data.ownOpen === true) {
      var last = UI.frameNormal(data.ownLast);
      if (last && last.ownId !== null && !carries(last, seen[last.ownId])) last.ownId = null;
      out.ownLast = last || null;
      out.ownOpen = true;
    }

    if (Array.isArray(data.strip)) {
      data.strip.forEach(function (entry) {
        if (typeof entry !== 'string' || out.strip.indexOf(entry) >= 0) return;
        if (entry.indexOf('own:') === 0 ? seen[Number(entry.slice(4))] : FilmLab.filmById(entry)) out.strip.push(entry);
      });
    } else {
      out.strip = firstStrip();
    }
    return out;
  }

  function readStorage() {
    var raw = null;
    try {
      var s = storage();
      raw = s ? s.getItem(KEY) : null;
    } catch (e) { raw = null; }
    if (typeof raw !== 'string' || !raw) return null;
    var data = null;
    try { data = JSON.parse(raw); } catch (e) { return null; }
    if (data && typeof data === 'object' && !Array.isArray(data) && data.v !== undefined && data.v !== null && data.v !== VERSION) {
      // another version's data: ignored and never overwritten
      canPersist = false;
      return null;
    }
    return normalStore(data);       // null for anything that is not a store: the next save replaces it
  }

  // ===========================================================================
  // Hot snapshot
  // ===========================================================================

  function dump() {
    if (!store) return { v: VERSION };
    var out = { v: VERSION, store: persistable(), histories: {},
                ui: { hidden: !!ui.hidden, view: typeof ui.view === 'string' ? ui.view : null },
                lostOwn: store.frame === 'own' };
    Object.keys(store.frames).forEach(function (id) {
      if (id === 'own' || !histories[id]) return;
      out.histories[id] = {
        i: histories[id].i,
        steps: histories[id].steps.map(function (s) {
          return JSON.parse(JSON.stringify({ label: s.label, sel: s.sel, state: s.state }));
        })
      };
    });
    return out;
  }

  // A history from a snapshot, or null when it does not fit the frame it belongs to.
  function normalHistory(data, f) {
    if (!data || !Array.isArray(data.steps) || !data.steps.length) return null;
    var steps = [];
    for (var k = 0; k < data.steps.length; k++) {
      var s = data.steps[k];
      var st = s && UI.frameNormal(s.state);
      if (!st || !s.label || typeof s.label !== 'object') return null;
      var sel = s.sel && typeof s.sel === 'object' ? { place: String(s.sel.place), control: String(s.sel.control) } : null;
      var label = s.label.text !== undefined ? { text: String(s.label.text) } : { id: s.label.id, from: s.label.from, to: s.label.to };
      if (label.text === undefined && !UI.control(label.id)) return null;
      steps.push({ label: label, sel: sel, state: snap(st), t: 0, run: null });
    }
    steps = steps.slice(-MAX_STEPS);
    var i = Math.round(Number(data.i)) - (data.steps.length - steps.length);
    if (!(i >= 0 && i < steps.length)) return null;
    var present = steps[i].state, here = snap(f);
    // deleted own recipes may differ; everything else must be the frame as it stands
    present.ownId = here.ownId;
    if (!same(present, here)) return null;
    return { i: i, steps: steps };
  }

  function load(hot) {
    gesture = null;
    histories = {};
    views = {};
    ownPhoto = null;
    noMerge = true;
    dirty = false;
    canPersist = true;
    if (saveTimer !== null) { never(saveTimer); saveTimer = null; }
    ui.hidden = false;
    ui.view = null;

    var data = null, from = 'fresh', lostOwn = false;
    if (hot && typeof hot === 'object' && hot.v === VERSION && hot.store) {
      data = normalStore(hot.store);
      if (data) {
        from = 'hot';
        lostOwn = hot.lostOwn === true;
        if (hot.ui && typeof hot.ui === 'object') {
          ui.hidden = hot.ui.hidden === true;
          ui.view = typeof hot.ui.view === 'string' ? hot.ui.view : null;
        }
        // look at storage as well: a foreign version under our key must stay untouched
        readStorage();
      }
    }
    if (!data) {
      data = readStorage();
      if (data) from = 'storage';
    }
    if (!data) data = freshStore();
    store = data;
    // a reload while the own photo was open: say so (also after a plain reload), keep its state for the file
    pendingOwn = store.ownLast || null;
    if (store.ownOpen === true) lostOwn = true;
    delete store.ownLast;
    delete store.ownOpen;
    lastDemo = store.frame;
    loaded = true;
    Object.keys(store.frames).forEach(function (id) {
      var h = from === 'hot' && hot.histories ? normalHistory(hot.histories[id], store.frames[id]) : null;
      histories[id] = h || newHistory(store.frames[id]);
    });
    return { from: from, lostOwn: lostOwn, ui: { hidden: ui.hidden, view: ui.view } };
  }

  // ===========================================================================
  // Reading
  // ===========================================================================

  function lookFor(spec) {
    if (!store || spec === undefined || spec === null) return null;
    var f = cur();
    if (typeof spec === 'string') spec = spec.indexOf('own:') === 0 ? { own: Number(spec.slice(4)) } : { film: spec };
    if (spec.own !== undefined) {
      var own = ownById(Number(spec.own));
      return own ? UI.toEngine(UI.frameWithOwn(f, own)) : null;
    }
    return UI.filmOf(spec.film) ? UI.toEngine(UI.frameWithFilm(f, spec.film)) : null;
  }

  function anyModified() {
    var f = cur(), n = UI.frameNew(f.film);
    n.ownId = f.ownId;
    if (!UI.frameModified(f, 'paper')) n.paperHand = f.paperHand;      // a waiting paper changes nothing
    return !same(snap(n), snap(f));
  }

  var state = {
    ui: ui,

    film: curFilm,
    paper: function () { return UI.paperOf(cur()); },
    get: function (id) { return UI.frameGet(cur(), id); },
    read: function (id) {
      var c = UI.control(id);
      // «как у плёнки» follows the value, not the touched flag
      return UI.fmt.read(id, UI.frameGet(cur(), id), curFilm(), c && c.given ? UI.frameModified(cur(), id) : undefined);
    },
    cell: function (id) { return UI.fmt.cell(id, UI.frameGet(cur(), id), curFilm()); },
    label: function (id) { return UI.label(id, curFilm()); },
    formula: function () { return UI.formula(cur()); },
    isModified: function (id) { return UI.frameModified(cur(), id); },
    placeModified: function (placeId) { return UI.placeModified(cur(), placeId); },
    anyModified: anyModified,
    isTouched: function (id) { return cur().touched[id] === true; },
    places: function () { return UI.places(curFilm()); },
    place: function () { return UI.place(cur().sel.place, curFilm()); },
    shown: shown,
    history: function () { return hist(); },
    canUndo: function () { return !!store && hist().i > 0; },
    canRedo: function () { var h = store ? hist() : null; return !!h && h.i < h.steps.length - 1; },
    strip: function () { return store.strip.slice(); },
    onStrip: function (entry) { return store.strip.indexOf(entry === undefined ? applied() : entry) >= 0; },
    applied: applied,
    own: function () { return store.own.map(copyOwn); },
    ownById: function (n) { var o = ownById(n); return o ? copyOwn(o) : null; },
    ownPhoto: function () { return ownPhoto ? { width: ownPhoto.width, height: ownPhoto.height } : null; },
    view: function () {
      var v = views[store.frame];
      return v ? { zoom: v.zoom, cx: v.cx, cy: v.cy } : { zoom: 1, cx: 0.5, cy: 0.5 };
    },
    setView: function (v) {
      if (!v) { views[store.frame] = null; return; }
      views[store.frame] = { zoom: Number(v.zoom) || 1, cx: isFinite(v.cx) ? Number(v.cx) : 0.5, cy: isFinite(v.cy) ? Number(v.cy) : 0.5 };
    },
    lookFor: lookFor,
    hintSeen: function (id) { return !!store && store.settings.hints[id] === true; },

    set: set,
    commit: finish,
    cancel: cancel,
    applyFilm: applyFilm,
    setPaper: setPaper,
    applyOwn: applyOwn,
    reset: reset,
    resetPlace: resetPlace,
    resetAll: resetAll,
    paste: paste,
    undo: undo,
    redo: redo,
    jump: jump,
    select: select,
    pick: pick,
    walk: walk,
    openFrame: openFrame,
    closeOwn: closeOwn,
    toggleStrip: toggleStrip,
    saveOwn: saveOwn,
    deleteOwn: deleteOwn,
    restoreOwn: restoreOwn,
    setting: setting,
    hintDone: hintDone,
    dump: dump,
    load: load,
    flush: flush,
    env: function (options) {
      options = options || {};
      ['storage', 'now', 'setTimeout', 'clearTimeout'].forEach(function (k) {
        if (Object.prototype.hasOwnProperty.call(options, k)) env[k] = options[k];
      });
    }
  };

  Object.defineProperty(state, 'frame', { enumerable: true, get: function () { return store ? cur() : null; } });
  Object.defineProperty(state, 'frameId', { enumerable: true, get: function () { return store ? store.frame : null; } });
  Object.defineProperty(state, 'frames', { enumerable: true, get: function () { return store ? store.frames : {}; } });
  Object.defineProperty(state, 'settings', { enumerable: true, get: function () { return store ? store.settings : defaultSettings(); } });
  Object.defineProperty(state, 'lastDemo', { enumerable: true, get: function () { return lastDemo; } });

  UI.state = state;

  // A usable state from the first line of every other script: the opening state in memory.
  // UI.start calls load() to read the snapshot or storage before the modules start.
  try {
    store = freshStore();
    lastDemo = store.frame;
    if (!store.frames[store.frame]) store = null;
  } catch (e) {
    store = null;
    if (typeof console !== 'undefined' && console.error) console.error('[darkslide] state: the catalogue is missing', e);
  }

  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
