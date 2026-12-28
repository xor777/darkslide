/*
 * Darkslide — js/panel.js: the edge line «кромка», «окно», the cells «ручки», the rail «места», and
 * which rows the panel shows. Owner: shell.
 *
 * The panel draws from the state's events and never computes a value: every text comes from
 * UI.state.read / .cell / .label / .formula. On a live 'value' it touches only the readout, the cell
 * and the formula (text nodes; no layout is read).
 *
 * WHO OWNS WHAT INSIDE #panel
 *   #edge, #window, #cells, #rail      this file (the gestures of #readout belong to js/ruler.js:
 *                                      tap -> keypad, sideways drag -> fine gear, double tap -> reset)
 *   #band (#key-minus, #tape, #key-plus), #keypad     js/ruler.js
 *   #strip, #tiles                     js/lenta.js. #tiles lies INSIDE #band, in the same grid column
 *                                      as canvas#tape, so «−» and «+» stay beside it
 *
 * WHICH ROWS SHOW: #panel[data-mode]
 *   'strip'    the place «Плёнка» with the film selected: #strip takes the place of #band and #cells
 *   'tiles'    «Бумага» is selected: #tiles shows in place of the tape, between the keys
 *   'keypad'   the ruler called UI.panel.keypad(true): #keypad takes the place of #band, #cells, #rail
 *   'tape'     everything else
 *   The bus event 'mode' { mode, prev } says when it changes.
 *
 * PUBLIC, under FilmLab.ui:
 *   UI.panel.init(), .render()         render: everything again from the state
 *   UI.panel.mode() -> string          the mode above
 *   UI.panel.open(place)               a tap on a place, also by its key: opens it; a place that waits for a
 *                                      film (js/controls.js, UI.NONE) says «Сначала плёнка» instead
 *   UI.panel.keypad(on)                the ruler opens or closes its keypad: the rows change
 *   UI.panel.entry(text, range)        the readout while a number is typed: line 2 is text with a caret
 *                                      and, while text is '', the range in --ink-3; entry(null) ends it
 *
 *   UI.edge — the one line that speaks. text is a string or a list of parts
 *   [{ text } | { icon: 'arrow' }] (UI.undoLine and UI.stepLabel give such lists).
 *   UI.edge.note(text) -> boolean      2,6 s; replaces a note or hint; dropped under a message or failure
 *   UI.edge.hint(id) -> boolean        the hint 'hint.<id>' for 4 s, at most once ever, only while the
 *                                      formula shows and no hint was shown in the last 8 s. id: hold, fine,
 *                                      reset, face.grain, face.halation, peek, cell. Call it
 *                                      only right after the user's own action
 *   UI.edge.message(text, actionWord, fn) -> boolean
 *                                      5 s; replaces a note, a hint or an older message; under a failure
 *                                      the newest message waits. actionWord and fn are optional: the word
 *                                      stands underlined at the right end and a tap on it runs fn
 *   UI.edge.fail(text, actionWord, fn) -> boolean      at once over anything; stays until it is touched
 *   UI.edge.clear(all)                 dismisses a note, hint or message; with all === true a failure too
 *   UI.edge.act(), .touch()            the tap on the action word; the tap on a message or failure (for the
 *                                      head of a phone sheet, which repeats the line: js/sheets.js say())
 *   A hint is refused while a phone sheet is open, and counts as shown only after standing 1,5 s. A message
 *   with an action word leaves when the history moves on (any 'commit' or 'history' event after it).
 *   A tap on the line opens «Рецепт»; on a message or failure it dismisses (the action word runs the action).
 *   Any pointerdown on #band, #readout, #cells or #rail dismisses a note, hint or message by itself.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var doc = root.document;
  function $(id) { return doc.getElementById(id); }
  function now() { return root.performance && performance.now ? performance.now() : Date.now(); }
  function el(tag, cls) { var e = doc.createElement(tag); if (cls) e.className = cls; return e; }

  // Calls into a module that may be a stub, missing or broken.
  function call(module, fn) {
    var m = UI[module];
    if (!m || typeof m[fn] !== 'function') return undefined;
    try { return m[fn].apply(m, Array.prototype.slice.call(arguments, 2)); }
    catch (e) { console.error('[darkslide] ' + module + '.' + fn + ' failed', e); return undefined; }
  }

  // Writes a text node only when the text changed: live updates stay cheap.
  var texts = typeof WeakMap === 'function' ? new WeakMap() : null;
  function setText(node, s) {
    s = s == null ? '' : String(s);
    if (texts) {
      if (texts.get(node) === s) return;
      texts.set(node, s);
    }
    node.textContent = s;
  }

  var inited = false;
  var D = {};                // the elements, filled in init

  // ===========================================================================
  // The edge line
  // ===========================================================================

  var NOTE_MS = 2600, HINT_MS = 4000, MESSAGE_MS = 5000, HINT_GAP = 8000;

  var line = null;           // what stands above the formula: { grade, parts, key, action, fn, ms }
  var parked = null;         // a message waiting under a failure
  var lineTimer = 0;
  var lastHint = -1e9;
  var formulaText = '';
  var shownKey = null, shownGrade = null;
  var front = 0;             // which of the two layers is the visible one
  var advance = 7.08;        // px per character of the formula, measured (Martian Mono 12 px at 75 %)
  var edgeRoom = 336;        // px the formula has

  function toParts(text) {
    if (typeof text === 'string') return [{ text: text }];
    return Array.isArray(text) ? text : [];
  }
  function keyOf(grade, parts, action) {
    var s = grade + ':';
    for (var i = 0; i < parts.length; i++) s += parts[i].icon ? '<' + parts[i].icon + '>' : parts[i].text;
    return s + (action ? '|' + action : '');
  }
  function make(grade, text, ms, action, fn) {
    var parts = toParts(text);
    var act = action && typeof fn === 'function' ? String(action) : '';
    return { grade: grade, parts: parts, key: keyOf(grade, parts, act), action: act, fn: act ? fn : null, ms: ms };
  }

  function paint(layer, want) {
    layer.textContent = '';
    layer.setAttribute('data-grade', want.grade);
    for (var i = 0; i < want.parts.length; i++) {
      var p = want.parts[i], span = el('span');
      if (p.icon) span.innerHTML = UI.icon(p.icon); else span.textContent = p.text;
      layer.appendChild(span);
    }
  }

  // fade false: the text changes in place (a live value); true: the two layers crossfade in 160 ms.
  function renderEdge(fade) {
    if (!inited) return;
    var want = line || { grade: 'formula', parts: [{ text: formulaText }], key: 'formula:' + formulaText, action: '' };
    if (want.key === shownKey) return;
    var inPlace = !fade && want.grade === 'formula' && shownGrade === 'formula';
    var layer;
    if (inPlace) {
      layer = D.layers[front];
      setText(layer.firstChild || layer.appendChild(el('span')), formulaText);
    } else {
      var back = D.layers[front];
      front = 1 - front;
      layer = D.layers[front];
      paint(layer, want);
      back.classList.remove('is-on');
      back.setAttribute('aria-hidden', 'true');
      layer.classList.add('is-on');
      layer.removeAttribute('aria-hidden');
      D.act.hidden = !want.action;
      setText(D.actWord, want.action || '');
    }
    // What does not fit fades over its last 32 px. The formula is judged by arithmetic (it changes
    // during drags, when no layout may be read); sentences are measured once, when they appear.
    var cut = want.grade === 'formula'
      ? formulaText.length * advance > edgeRoom + 0.5
      : layer.scrollWidth > layer.clientWidth;
    layer.classList.toggle('is-cut', cut);
    shownKey = want.key;
    shownGrade = want.grade;
  }

  var HINT_READ = 1500;      // a hint counts as shown once it has stood this long
  var DEAD_MS = 800;         // after a message with an action word has timed out, a tap where the word stood does nothing
  var deadUntil = -1e9, deadX = 0;
  var actDown = false;       // a press is on the action word: the line waits for it

  function setLine(next) {
    root.clearTimeout(lineTimer);
    // a hint dismissed before it could be read stays available
    if (line && line.grade === 'hint' && line.seen && now() - line.t0 >= HINT_READ) UI.state.hintDone(line.seen);
    if (!next && parked) { next = parked; parked = null; }
    line = next || null;
    if (line && line.ms) lineTimer = root.setTimeout(timeOut, line.ms);
    renderEdge(true);
    call('sheets', 'say', line);           // phone: an open sheet covers this line, its head repeats it
  }

  function timeOut() {
    if (actDown) { lineTimer = root.setTimeout(timeOut, 200); return; }   // a press that began in time still acts
    if (line && line.action && inited) {
      deadUntil = now() + DEAD_MS;
      deadX = D.act.getBoundingClientRect().left;
    }
    setLine(null);
  }

  function phoneSheet() { return !UI.layout.wide && !!(UI.sheets && UI.sheets.name); }

  // The tap on the action word, wherever the word is shown (the edge line or the head of a sheet).
  function runAction() {
    if (!line || !line.fn) return;
    var fn = line.fn;
    setLine(null);
    try { fn(); } catch (e) { console.error('[darkslide] an edge action failed', e); }
  }

  function readFormula() { formulaText = UI.state.formula().text; }

  // The formula's real advance with the fonts of this moment, and the room it has.
  function measureEdge() {
    var L = UI.layout;
    edgeRoom = (L.wide ? L.col : Math.min(L.W, L.cap)) - 24;
    var sample = formulaText || 'CINESTILL 800T (\u042D\u041A\u0421\u041F +0,30) \u203A 2383';
    D.probe.textContent = sample;
    var w = D.probe.getBoundingClientRect().width;
    if (w > 0) advance = w / sample.length;
    shownKey = null;                       // judge the cut again
    renderEdge(false);
  }

  UI.edge = {
    note: function (text) {
      if (line && (line.grade === 'message' || line.grade === 'fail')) return false;
      setLine(make('note', text, NOTE_MS));
      return true;
    },
    hint: function (id) {
      var seen = String(id).split('.')[0];           // «face» is one hint with several wordings
      if (line || !inited || UI.state.hintSeen(seen) || now() - lastHint < HINT_GAP) return false;
      if (phoneSheet()) return false;                // under a sheet it would be spent unread
      if (UI.has && !UI.has('hint.' + id)) return false;
      lastHint = now();
      var h = make('hint', UI.t('hint.' + id), HINT_MS);
      h.seen = seen;                                 // written to the settings by setLine, once it has stood 1,5 s
      h.t0 = now();
      setLine(h);
      return true;
    },
    message: function (text, action, fn) {
      var m = make('message', text, MESSAGE_MS, action, fn);
      if (line && line.grade === 'fail') { parked = m; return true; }
      setLine(m);
      return true;
    },
    fail: function (text, action, fn) {
      if (line && line.grade === 'message') parked = line;     // it returns when the failure is gone
      setLine(make('fail', text, 0, action, fn));
      return true;
    },
    clear: function (all) {
      if (all === true) { parked = null; if (line) setLine(null); return; }
      if (line && line.grade !== 'fail') setLine(null);
    },
    // For the head of a phone sheet, which repeats the line: the tap on the action word, and the
    // tap on a message or failure (it dismisses)
    act: runAction,
    touch: function () {
      if (line && (line.grade === 'message' || line.grade === 'fail')) { setLine(null); return true; }
      return false;
    }
  };

  function buildEdge() {
    D.edgeText = $('edge-text');
    D.act = $('edge-act');
    D.actWord = D.act.firstElementChild || D.act.appendChild(el('span'));
    D.layers = Array.prototype.slice.call(D.edgeText.querySelectorAll('.edge-l'));
    // an unseen twin of the formula layer, to measure its advance
    D.probe = el('span', 'edge-l edge-probe');
    D.probe.setAttribute('data-grade', 'formula');
    D.probe.setAttribute('aria-hidden', 'true');
    D.edgeText.appendChild(D.probe);

    UI.press(D.edgeText, {
      tap: function (e) {
        if (line && (line.grade === 'message' || line.grade === 'fail')) { setLine(null); return; }
        // a tap aimed at «Вернуть» just after the line has gone must not open «Рецепт» instead
        if (e && now() < deadUntil && e.clientX >= deadX) return;
        call('sheets', 'open', 'recipe');
      }
    });
    UI.press(D.act, { down: function () { actDown = true; }, tap: runAction });
    ['pointerup', 'pointercancel', 'lostpointercapture'].forEach(function (type) {
      // after UI.press's own listeners (added first), so the tap has run before the line may leave
      D.act.addEventListener(type, function () { actDown = false; });
    });
    // the formula is live during every drag
    ['band', 'readout', 'cells', 'rail'].forEach(function (id) {
      $(id).addEventListener('pointerdown', function () { UI.edge.clear(); }, true);
    });
  }

  // ===========================================================================
  // «окно»
  // ===========================================================================

  var typing = null;         // { text, range } while the keypad types into the readout

  function buildWindow() {
    D.win = $('window');
    D.was = $('btn-was');
    D.readout = $('readout');
    D.roLabel = D.readout.querySelector('.ro-label');
    D.roNum = D.readout.querySelector('.ro-num');
    D.roWord = D.readout.querySelector('.ro-word');
    D.caret = el('span', 'ro-caret');
    D.caret.hidden = true;
    D.roNum.parentNode.insertBefore(D.caret, D.roWord);
    D.about = $('btn-about');
    D.strength = $('btn-strength');
    D.reset = $('btn-reset');
    D.undo = $('btn-undo');
    D.redo = $('btn-redo');

    D.was.textContent = UI.t('win.was');
    D.about.textContent = UI.t('win.about');
    D.strength.textContent = '';
    D.strength.appendChild(doc.createTextNode(UI.t('ctl.strength')));
    D.strengthNum = D.strength.appendChild(el('b'));
    D.reset.innerHTML = UI.icon('reset');
    D.reset.setAttribute('aria-label', UI.t('aria.reset'));
    D.undo.innerHTML = UI.icon('undo');
    D.undo.setAttribute('aria-label', UI.t('aria.undo'));
    D.redo.innerHTML = UI.icon('redo');
    D.redo.setAttribute('aria-label', UI.t('aria.redo'));

    // «Было» answers at pointerdown: released within 250 ms, the original stays until
    // 700 ms after the pointerdown; held longer, until the release; a cancelled press ends it at once.
    var wasAt = 0;
    UI.press(D.was, {
      holdMs: 1,
      tap: function () { call('stage', 'was', 700); },         // a keyboard click, or a tap shorter than a timer tick
      hold: function () { wasAt = now(); call('stage', 'hold', 'was'); },
      release: function (e, cancelled) {
        var t = now() - wasAt;
        if (!cancelled && t < 250) call('stage', 'was', 700 - t); else call('stage', 'release');
      }
    });
    UI.press(D.about, { tap: function () { call('sheets', 'open', 'label'); } });
    UI.press(D.strength, { tap: function () { UI.state.select('film', 'strength'); } });
    // The arrow stands while anything is changed. A tap resets the control in hand; where that one is as the film
    // gives it, the tap says what a hold does. A hold resets every correction, and the line offers the way back.
    UI.press(D.reset, {
      tap: function () {
        var sel = UI.state.frame.sel, own = !(sel.place === 'film' && sel.control === 'film') && UI.state.isModified(sel.control);
        if (!own) { UI.edge.note(UI.t('hint.all')); return; }
        call('ruler', 'reset');
        // the first speaks of the ruler (over the paper tiles there is none), the second of the hold
        if (!(modeNow === 'tape' && UI.edge.hint('reset'))) UI.edge.hint('all');
      },
      hold: function () {
        if (!UI.state.resetAll()) return;
        UI.edge.message(UI.t('reset.all'), UI.t('act.undo'), function () { UI.state.undo(); });
      }
    });
    UI.press(D.undo, {
      tap: function () { UI.state.undo(); },
      hold: function () { call('sheets', 'open', 'history'); }
    });
    UI.press(D.redo, { tap: function () { UI.state.redo(); } });
  }

  function renderWindow() {
    var st = UI.state, sel = st.frame.sel, id = sel.control;
    var film = sel.place === 'film' && id === 'film';
    D.win.classList.toggle('is-film', film);
    // «Оригинал» has no card and nothing to mix
    D.about.classList.toggle('is-inert', st.film().id === UI.NONE);
    D.strength.classList.toggle('is-inert', st.film().id === UI.NONE);
    setText(D.strengthNum, st.cell('strength'));
    if (!film) {
      setText(D.roLabel, st.label(id));
      if (typing) {
        setText(D.roNum, typing.text);
        setText(D.roWord, typing.text === '' ? typing.range : '');
      } else {
        var r = st.read(id);
        setText(D.roNum, r.num);
        setText(D.roWord, r.word);
      }
      D.roWord.classList.toggle('is-range', !!typing);
      D.caret.hidden = !typing;
    }
    D.reset.classList.toggle('is-off', !st.anyModified());
    D.reset.classList.toggle('is-rest', film || !st.isModified(id));
    renderHistory();
  }

  function renderHistory() {
    D.undo.classList.toggle('is-inert', !UI.state.canUndo());
    D.redo.classList.toggle('is-inert', !UI.state.canRedo());
  }

  // ===========================================================================
  // «ручки»
  // ===========================================================================

  var CELLS = 4;             // the most a place has
  var byShown = {};          // control id on a cell's face -> its elements

  function buildCells() {
    var box = $('cells');
    box.textContent = '';
    D.cells = [];
    for (var i = 0; i < CELLS; i++) {
      var b = el('button', 'cell');
      b.type = 'button';
      var c = {
        el: b,
        label: b.appendChild(el('span', 'cell-l')),
        value: b.appendChild(el('span', 'cell-v')),
        faces: b.appendChild(el('span', 'cell-faces')),
        id: null, shown: null
      };
      b.appendChild(el('i', 'dot'));
      c.face0 = c.faces.appendChild(el('i'));
      c.face1 = c.faces.appendChild(el('i'));
      box.appendChild(b);
      D.cells.push(c);
      bindCell(c);
    }
    D.note = box.appendChild(el('div', 'cell-note'));
    D.proba = box.appendChild(el('button'));
    D.proba.type = 'button';
    D.proba.id = 'btn-proba';
    D.proba.innerHTML = UI.icon('proba');
    D.proba.appendChild(el('span')).textContent = UI.t('cell.proba');
    UI.press(D.proba, {
      tap: function () {
        if (!UI.proba) return;
        if (UI.proba.isOpen) call('proba', 'close'); else call('proba', 'open');
      }
    });
  }

  function bindCell(c) {
    UI.press(c.el, {
      tap: function () { if (c.id) UI.state.pick(c.id); },
      // the frame without this control; the cell «Плёнка» shows the original
      hold: function () {
        if (!c.shown) return;
        if (c.shown === 'film') call('stage', 'hold', 'was'); else call('stage', 'hold', 'control', c.shown);
      },
      release: function () { call('stage', 'release'); }
    });
  }

  function renderCells() {
    var st = UI.state, place = st.place(), sel = st.frame.sel, list = place.cells;
    byShown = {};
    for (var i = 0; i < CELLS; i++) {
      var c = D.cells[i], item = list[i];
      c.el.hidden = !item;
      if (!item) { c.id = c.shown = null; c.el.removeAttribute('id'); continue; }
      var shown = st.shown(item.id) || item.id;
      c.id = item.id;
      c.shown = shown;
      byShown[shown] = c;
      c.el.id = 'cell-' + item.id;
      setText(c.label, st.label(shown));
      setText(c.value, st.cell(shown));
      var on = sel.control === shown;
      c.el.classList.toggle('is-on', on);
      c.el.setAttribute('aria-pressed', on ? 'true' : 'false');
      c.el.classList.toggle('is-mod', st.isModified(shown));
      c.el.classList.toggle('is-solo', !!place.note);
      c.faces.hidden = !item.face;
      c.face0.classList.toggle('is-on', shown === item.id);
      c.face1.classList.toggle('is-on', shown !== item.id);
      // a face that carries a modified value says so, also while it is turned away
      c.face0.classList.toggle('is-mod', !!item.face && st.isModified(item.id));
      c.face1.classList.toggle('is-mod', !!item.face && st.isModified(item.face));
    }
    D.note.hidden = !place.note;
    if (place.note) setText(D.note, UI.t(place.note));
    var ctl = UI.control(sel.control, st.film());
    D.proba.classList.toggle('is-off', !(ctl && ctl.proba));
    D.proba.tabIndex = ctl && ctl.proba ? 0 : -1;
  }

  // ===========================================================================
  // «места»
  // ===========================================================================

  function buildRail() {
    var box = $('rail');
    box.textContent = '';
    D.places = {};
    UI.state.places().forEach(function (p) {
      var b = el('button');
      b.type = 'button';
      b.id = 'place-' + p.id;
      var text = b.appendChild(el('span'));
      b.appendChild(el('i', 'dot'));
      box.appendChild(b);
      D.places[p.id] = { el: b, text: text };
      UI.press(b, {
        tap: function () { openPlace(p.id); },
        // the frame without this place's corrections; «Плёнка» shows the original
        hold: function () {
          if (waits(p.id)) return;
          if (p.id === 'film') call('stage', 'hold', 'was'); else call('stage', 'hold', 'place', p.id);
        },
        release: function () { call('stage', 'release'); }
      });
    });
  }

  // Does this place wait for a film?
  function waits(id) { var p = UI.place(id, UI.state.film()); return !!p && !p.controls.length; }

  function openPlace(id) {
    if (waits(id)) UI.edge.note(UI.t('none.first')); else UI.state.select(id);
  }

  function renderRail() {
    var st = UI.state, open = st.frame.sel.place;
    st.places().forEach(function (p) {
      var r = D.places[p.id];
      if (!r) return;
      setText(r.text, p.label);                    // the fourth place is «Печать» or «Проектор»
      var on = p.id === open;
      r.el.classList.toggle('is-on', on);
      if (on) r.el.setAttribute('aria-current', 'true'); else r.el.removeAttribute('aria-current');
      r.el.classList.toggle('is-mod', st.placeModified(p.id));
      r.el.classList.toggle('is-pale', !p.controls.length);
    });
  }

  // ===========================================================================
  // Rows
  // ===========================================================================

  var keypadOn = false;
  var modeNow = null;

  function modeOf() {
    if (keypadOn) return 'keypad';
    var sel = UI.state.frame.sel;
    if (sel.place === 'film' && sel.control === 'film') return 'strip';
    if (sel.control === 'paper') return 'tiles';
    return 'tape';
  }
  function renderMode() {
    var m = modeOf();
    if (m === modeNow) return;
    var prev = modeNow;
    modeNow = m;
    D.panel.setAttribute('data-mode', m);
    UI.emit('mode', { mode: m, prev: prev });
  }

  function renderAll() {
    if (!inited) return;
    readFormula();
    renderMode();
    renderWindow();
    renderCells();
    renderRail();
    renderEdge(true);
  }

  // ===========================================================================
  // Events
  // ===========================================================================

  var dragOn = false, dragEnd = -1e9, drags = 0;

  function onValue(v) {
    if (!v) return;
    var st = UI.state, sel = st.frame.sel;
    readFormula();
    renderEdge(false);
    var c = byShown[v.id];
    if (c) setText(c.value, st.cell(v.id));
    if (v.id === 'strength') setText(D.strengthNum, st.cell('strength'));
    if (v.id === sel.control && !typing) {
      var r = st.read(v.id);
      setText(D.roNum, r.num);
      setText(D.roWord, r.word);
    }
    if (v.live) return;
    // the gesture is over: the marks of "modified"
    if (c) {
      c.el.classList.toggle('is-mod', st.isModified(v.id));
      var ctl = UI.control(v.id, st.film());
      if (ctl && (ctl.face || ctl.faceOf)) (ctl.faceOf ? c.face1 : c.face0).classList.toggle('is-mod', st.isModified(v.id));
    }
    D.reset.classList.toggle('is-off', !st.anyModified());
    D.reset.classList.toggle('is-rest', (sel.place === 'film' && sel.control === 'film') || !st.isModified(sel.control));
    renderRail();
  }

  function onSelect(s) {
    renderMode();
    renderWindow();
    renderCells();
    renderRail();
    // «Зерно» or «Ореол» selected: their second face is worth a word.
    if (s && (s.control === 'grain' || s.control === 'halation')) UI.edge.hint('face.' + s.control);
  }

  // «Вернуть» names one step: once the history has moved on, the word would take back something else.
  function dropAction() { if (line && line.grade === 'message' && line.action) setLine(null); }

  function onHistory(h) {
    dropAction();
    renderHistory();
    if (h && (h.kind === 'undo' || h.kind === 'redo') && h.step && UI.undoLine) {
      UI.edge.message(UI.undoLine(h.kind, h.step));
    }
  }

  // Hints that follow a finished gesture: each waits for its turn, one at a time.
  function onCommit() {
    dropAction();
    var wasDrag = dragOn || now() - dragEnd < 60;
    if (wasDrag) drags++;
    if (wasDrag && UI.edge.hint('hold')) return;
    if (wasDrag && drags >= 3) UI.edge.hint('fine');
  }

  // ===========================================================================
  // Public
  // ===========================================================================

  UI.panel = {
    init: function () {
      D.panel = $('panel');
      buildEdge();
      buildWindow();
      buildCells();
      buildRail();
      inited = true;
      readFormula();
      renderAll();
      measureEdge();

      UI.on('frame', renderAll);
      UI.on('look', renderAll);
      UI.on('value', onValue);
      UI.on('select', onSelect);
      UI.on('history', onHistory);
      UI.on('commit', onCommit);
      UI.on('drag', function (d) { dragOn = !!(d && d.on); if (!dragOn) dragEnd = now(); });
      UI.on('layout', measureEdge);
      UI.on('fonts', measureEdge);

      // the way back inside the panel: from a second face to the first one, from «Сила» to the films
      UI.onEscape(function () {
        var c = UI.control(UI.state.frame.sel.control);
        return !!(c && c.faceOf) && UI.state.select(c.place, c.faceOf);
      }, 3);
      UI.onEscape(function () { return UI.state.frame.sel.control === 'strength' && UI.state.select('film', 'film'); }, 2);
    },

    render: renderAll,

    mode: function () { return modeNow; },

    open: openPlace,

    keypad: function (on) {
      keypadOn = !!on;
      if (!keypadOn) typing = null;
      if (!inited) return;
      renderMode();
      renderWindow();
    },

    entry: function (text, range) {
      typing = text == null ? null : { text: String(text), range: range == null ? '' : String(range) };
      if (inited) renderWindow();
    }
  };
})(typeof window !== 'undefined' ? window : this);
