/*
 * Darkslide — js/views.js: the views «Кадр», «Рецепт», «История», «Ещё».
 * Owner: views. The mechanics (sheet on the phone, column view in wide) are js/sheets.js; this file
 * only fills the four bodies and keeps them true to the state.
 *
 * PUBLIC, under FilmLab.ui.views:
 *   init()            registers the views 'frames', 'recipe', 'history', 'more'
 *   omit(row)         leaves a row of «Ещё» out for the session, for a feature its module does not have:
 *                     'click' | 'hist' | 'fs' | 'font' | 'check' | 'history' | 'paste'
 *   nohost(on)        saving is impossible here: `save.nohost.more` replaces the export rows.
 *                     Also read from UI.io.nohost === true and from the bus event 'nohost' { on }.
 *
 * Rules kept here: every string comes from js/copy.js; every button goes through UI.press with
 * scroll: true (the bodies are native scrollers); a view is redrawn only while it is on screen and
 * always when it opens; clipboard, fullscreen and audio are asked inside a tap (UI.press calls tap from
 * pointerup) and each has a catch. Answers go to the edge line; on the phone the head of the open sheet
 * repeats that line (js/sheets.js). A chosen frame and an applied recipe close the sheet, so that the
 * picture they changed is in sight.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  var omitted = {};          // rows of «Ещё» left out for the session
  var noHost = false;        // saving is impossible in this host
  var fsRefused = false;     // a fullscreen request was refused: the row is gone for the session
  var bodies = {};           // name -> body element, once built
  var card = false;          // the text «Жесты» is open inside «Ещё»
  var listTop = 0;           // where the list of «Ещё» stood when a card was opened over it
  var pasting = false;       // the paste field of «Рецепт» is open
  var speedTimer = 0;        // runs only while «Ещё» is on screen
  var dev = /(^|[#&])dev\b/.test(String(root.location && root.location.hash || ''));   // #dev: the rows for whoever builds the page

  // ---- small DOM helpers -------------------------------------------------------------------------

  function el(tag, cls, text) {
    var n = doc.createElement(tag);
    if (cls) n.className = cls;
    if (text != null) n.textContent = text;
    return n;
  }

  function button(cls, tap) {
    var b = el('button', cls);
    b.type = 'button';
    // UI.lenta.press: a touch that stops the gliding list presses nothing
    if (UI.lenta && UI.lenta.press) UI.lenta.press(b, { tap: tap });
    else UI.press(b, { scroll: true, tap: tap });
    return b;
  }

  function shown(name) { return UI.sheets && UI.sheets.shown === name; }
  function phone() { return !(UI.layout && UI.layout.wide); }

  // On the phone the sheet covers the picture: close it after an action whose result is the picture.
  function clearWay() { if (phone()) UI.sheets.close(); }

  function resized() { try { UI.sheets.resize(); } catch (e) { /* the sheet measures again on its own */ } }

  // A row: a button with a label at the left and, optionally, a state word at the right.
  function row(labelText, word, tap, cls) {
    var b = button('vw-row t-word' + (cls ? ' ' + cls : ''), tap);
    b.appendChild(el('span', 'vw-row-l', labelText));
    if (word != null) b.appendChild(el('span', 'vw-row-w', word));
    return b;
  }

  // A labelled group of 48 px tiles; items: [{ text, on, tap, mono }]
  function tiles(labelText, items, cls) {
    var g = el('div', 'vw-group' + (cls ? ' ' + cls : ''));
    g.appendChild(el('div', 'vw-group-l t-word', labelText));
    var line = el('div', 'vw-tiles');
    items.forEach(function (it) {
      var b = button('vw-tile ' + (it.mono ? 't-val' : 't-name') + (it.on ? ' is-on' : ''), it.tap);
      b.setAttribute('aria-pressed', it.on ? 'true' : 'false');
      b.textContent = it.text;
      line.appendChild(b);
    });
    g.appendChild(line);
    return g;
  }

  // A setting with two or three short choices: one row of 48, the name at the left, the choices at the right,
  // the chosen one in ink; where the words do not fit, the choices wrap under the name.
  function choice(labelText, items, cls) {
    var g = el('div', 'vw-choice' + (cls ? ' ' + cls : ''));
    g.appendChild(el('div', 'vw-choice-l t-word', labelText));
    var line = g.appendChild(el('div', 'vw-choice-r'));
    items.forEach(function (it) {
      var b = button('vw-word ' + (it.mono ? 't-val' : 't-name') + (it.on ? ' is-chosen' : ''), it.tap);
      b.setAttribute('aria-pressed', it.on ? 'true' : 'false');
      b.textContent = it.text;
      line.appendChild(b);
    });
    return g;
  }

  // A row of buttons that share the width; items: [{ text, tap, icon, label, inert }]. label is what a screen reader says
  // where the button shows a sign and a short word.
  function acts(items) {
    var g = el('div', 'vw-actions');
    items.forEach(function (it) {
      var b = button('vw-act t-word' + (it.inert ? ' is-inert' : ''), it.tap);
      if (it.inert) b.setAttribute('aria-disabled', 'true');
      if (it.label) b.setAttribute('aria-label', it.label);
      if (it.icon) { var i = el('span', 'vw-act-i'); i.innerHTML = UI.icon(it.icon); b.appendChild(i); }
      b.appendChild(el('span', 'vw-act-t', it.text));
      g.appendChild(b);
    });
    return g;
  }

  function mark() {
    var m = el('div', 'vw-mark');
    m.innerHTML = UI.icon('mark');
    m.appendChild(el('span', 't-code t-fixed', UI.t('app.name')));
    return m;
  }

  // ---- «Кадр» ------------------------------------------------------------------------------------

  // The tray thumbnail of the frame in hand, taken as the stage takes it when a frame is left, so the
  // row with the dot is never an empty box.
  function shootCurrent() {
    try {
      var st = UI.stage, en = st && st.engine;
      if (!en || !en.hasSource() || en.isLost()) return;
      st.shots[UI.state.frameId] = en.renderThumb({ size: 96, strength: UI.toEngine(UI.state.frame).strength ? 1 : 0 });
    } catch (e) { /* the row keeps its outline */ }
  }

  function thumb(id, w, h) {
    var box = el('span', 'vw-thumb');
    var shot = UI.stage && UI.stage.shots && UI.stage.shots[id];
    var k = 48 / Math.max(w, h, 1);
    var cw = Math.max(1, Math.round(w * k)), ch = Math.max(1, Math.round(h * k));
    var c;
    if (shot && shot.width) {
      c = el('canvas');
      c.width = shot.width; c.height = shot.height;
      try { c.getContext('2d').putImageData(shot, 0, 0); } catch (e) { c = null; }
    }
    if (!c && previews[id]) {                     // never opened: the scene before development
      c = el('canvas');
      c.width = previews[id].width; c.height = previews[id].height;
      c.getContext('2d').drawImage(previews[id], 0, 0);
    }
    if (!c) c = el('span', 'vw-thumb-none');      // not painted yet: a box in the frame's proportions
    c.style.width = cw + 'px';
    c.style.height = ch + 'px';
    box.appendChild(c);
    return box;
  }

  // The scenes nobody has opened yet, painted small while the page rests, one at a time. Painting takes a
  // phone some tenths of a second (js/scenes.js), so never within a second of a touch, during an export,
  // or while anything moves. A scene opened meanwhile has its real shot and is passed over.
  var previews = {};         // scene id -> 96 px canvas
  var lastTouch = 0, working = {};

  function resting() {
    return doc.visibilityState === 'visible' && !(UI.pointers && UI.pointers.n > 0) &&
           root.performance.now() - lastTouch > 1000 && !Object.keys(working).length;
  }

  function paintPreviews() {
    var next = (FilmLab.scenes || []).filter(function (s) {
      return s.id !== UI.state.frameId && !(s.id in previews) && !(UI.stage && UI.stage.shots && UI.stage.shots[s.id]);
    })[0];
    if (!next) return;
    if (!resting()) { root.setTimeout(paintPreviews, 700); return; }
    previews[next.id] = null;                     // one attempt: a scene that fails keeps its box
    try {
      var k = 96 / Math.max(next.width, next.height), c = el('canvas');
      c.width = Math.max(1, Math.round(next.width * k));
      c.height = Math.max(1, Math.round(next.height * k));
      var g = c.getContext('2d');
      g.imageSmoothingQuality = 'high';
      g.drawImage(next.render().base, 0, 0, c.width, c.height);
      previews[next.id] = c;
    } catch (e) { console.error('[darkslide] the tray picture was not painted', e); }
    next.release();
    refresh(['frames']);
    root.setTimeout(paintPreviews, 700);
  }

  function frameRow(id, name, hint, w, h) {
    var on = UI.state.frameId === id;
    var b = button('vw-frame' + (on ? ' is-on' : ''), function () {
      if (UI.state.frameId === id) { clearWay(); return; }
      clearWay();
      UI.state.openFrame(id);
    });
    b.appendChild(thumb(id, w, h));
    var t = el('span', 'vw-frame-t');
    t.appendChild(el('span', 'vw-frame-n t-word', name));
    if (hint) t.appendChild(el('span', 'vw-frame-h t-label', hint));
    b.appendChild(t);
    if (on) { b.appendChild(el('i', 'dot')); b.setAttribute('aria-current', 'true'); }
    return b;
  }

  function drawFrames() {
    var body = bodies.frames;
    if (!body) return;
    body.textContent = '';
    (FilmLab.scenes || []).forEach(function (s) {
      body.appendChild(frameRow(s.id, s.name, s.hint, s.width, s.height));
    });
    var own = UI.state.ownPhoto();
    if (own) {
      body.appendChild(frameRow('own', UI.t('frames.own'),
        UI.t('frames.size', { w: own.width, h: own.height }), own.width, own.height));
    }
    // the file input belongs to js/io.js; this label only opens its picker
    var open = el('label', 'vw-row t-word vw-open');
    open.setAttribute('for', 'file-open');
    open.tabIndex = 0;
    open.appendChild(el('span', 'vw-row-l', UI.t('frames.open')));
    open.addEventListener('keydown', function (e) {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      var inp = doc.getElementById('file-open');
      if (inp) { e.preventDefault(); inp.click(); }
    });
    body.appendChild(open);
    body.appendChild(el('p', 'vw-cap t-label', UI.t('frames.cap')));
  }

  // ---- «Рецепт» ----------------------------------------------------------------------------------

  // The answer goes to the edge line; on the phone the head of the open sheet repeats it (js/sheets.js).
  function say(text) { UI.edge.note(text); }

  function selectAll(node) {
    try {
      var sel = root.getSelection(), r = doc.createRange();
      r.selectNodeContents(node);
      sel.removeAllRanges();
      sel.addRange(r);
    } catch (e) { /* nothing to select with */ }
  }

  function copyRecipe() {
    var text = UI.recipe.text(UI.state.frame);
    var pre = bodies.recipe.querySelector('.vw-recipe');
    function fail() { selectAll(pre); say(UI.t('copy.fail')); }
    try {
      var p = root.navigator.clipboard.writeText(text);       // inside the tap
      if (p && typeof p.then === 'function') p.then(function () { say(UI.t('copy.ok')); }, fail);
      else say(UI.t('copy.ok'));
    } catch (e) { fail(); }
  }

  function applyPaste(area) {
    var res = UI.state.paste(area.value);
    if (!res || !res.understood) { say(UI.t('paste.fail')); return; }
    // «Оригинал» takes a film, not values
    if (!res.step && UI.state.applied() === UI.NONE && !UI.recipe.parse(area.value).patch.film) { say(UI.t('none.first')); return; }
    var text = UI.t('paste.ok');
    if (res.skipped > 0) text += ' · ' + UI.t('paste.skipped', { n: res.skipped });
    pasting = false;
    area.blur();
    if (phone()) { UI.sheets.close(); UI.edge.note(text); }
    else { drawRecipe(); UI.edge.note(text); }
  }

  // Lines set two in a row, the second ones at one place x. A pair that does not fit there is parted: each of
  // its lines takes a row. x is the middle, or as far to the right of it as parts the fewest pairs.
  // More than one pair parted: one column.
  function pairs(widths, room, gap) {
    if (UI.state.setting('textScale') > 1.15) return { x: 0, parted: 0, together: function () { return false; } };      // larger text reads better in one
    var middle = (room + gap) / 2, x = middle, all = [], i;
    for (i = 0; i + 1 < widths.length; i += 2) all.push(i);
    function parted(at) { return all.filter(function (j) { return widths[j] + gap > at || widths[j + 1] > room - at; }); }
    all.map(function (j) { return widths[j] + gap; }).filter(function (v) { return v > middle; })
      .sort(function (a, b) { return a - b; })
      .forEach(function (v) { if (parted(v).length < parted(x).length) x = v; });
    var broken = parted(x), n = broken.length;
    return { x: n > 1 ? 0 : x, parted: n, together: function (j, size) { return n < 2 && j % 2 === 0 && j + 1 < size && broken.indexOf(j) < 0; } };
  }

  // The lines as they are copied, the short ones two in a row; lead: lines that stand alone before them (the first line
  // of the light too, its widest). The second column stands at one place in both blocks. A film's name a little too long
  // for its row makes the page smaller.
  function setLines(boxes) {
    var gap = 12, room = boxes[0].node.clientWidth - 32, film = boxes[0].node.children[1];
    film.style.whiteSpace = 'nowrap';
    var fit = (room - 1) / film.getBoundingClientRect().width;
    film.style.whiteSpace = '';
    var size = parseFloat(root.getComputedStyle(film).fontSize), widths = [];
    if (fit < 1 && fit >= 0.9) boxes.forEach(function (b) { b.node.style.fontSize = size * fit + 'px'; });
    boxes.forEach(function (b) {
      if (widths.length % 2) widths.push(0);          // each block begins a pair of its own
      b.from = widths.length;
      b.lines = [].slice.call(b.node.children, b.lead);
      b.lines.forEach(function (n) { widths.push(Math.ceil(n.getBoundingClientRect().width)); });
    });
    var p = pairs(widths, room, gap);
    boxes.forEach(function (b) {
      if (p.x) b.node.style.gridTemplateColumns = p.x + 'px minmax(0, 1fr)';
      [].forEach.call(b.node.children, function (n, i) {
        var j = b.from + i - b.lead, end = b.from + b.lines.length;
        if (i < b.lead || !(p.together(j, end) || (j > b.from && p.together(j - 1, end)))) n.classList.add('is-full');
      });
    });
  }

  function drawRecipe() {
    var body = bodies.recipe;
    if (!body) return;
    var frame = UI.state.frame;
    body.textContent = '';
    var page = body.appendChild(el('div', 'v-scroll'));

    if (pasting) {
      // the field stands right under the head, its buttons above it, so the keyboard does not cover them
      var bar = el('div', 'vw-actions');
      var area = el('textarea', 'vw-paste t-val');
      area.id = 'recipe-paste';
      area.setAttribute('data-native', '');
      area.setAttribute('placeholder', UI.t('recipe.placeholder'));
      area.setAttribute('aria-label', UI.t('recipe.paste'));
      area.rows = 8;
      area.spellcheck = false;
      area.setAttribute('autocapitalize', 'off');
      area.setAttribute('autocomplete', 'off');
      var apply = button('vw-act t-word', function () { applyPaste(area); });
      apply.textContent = UI.t('recipe.apply');
      var cancel = button('vw-act t-word', function () { pasting = false; area.blur(); drawRecipe(); resized(); });
      cancel.textContent = UI.t('recipe.cancel');
      bar.appendChild(apply);
      bar.appendChild(cancel);
      page.appendChild(bar);
      page.appendChild(area);
      area.addEventListener('focus', function () { page.scrollTop = 0; });
      return;
    }

    var pre = el('div', 'vw-recipe vw-lines t-val');
    pre.setAttribute('data-native', '');
    UI.recipe.text(frame).split('\n').forEach(function (l) { pre.appendChild(el('div', null, l)); });
    page.appendChild(pre);

    var lines = UI.recipe.lightLines(frame), boxes = [{ node: pre, lead: 2 }];
    if (lines.length) {                           // «Оригинал» has no light of its own
      var light = el('div', 'vw-light vw-lines t-val');
      light.appendChild(el('div', null, UI.t('recipe.frame')));
      lines.forEach(function (l) { light.appendChild(el('div', null, l)); });
      page.appendChild(light);
      boxes.push({ node: light, lead: 1 + lines.length % 2 });
    }
    setLines(boxes);

    // what the page is for stays in sight: pinned under the text
    var acts = el('div', 'vw-foot');
    var copy = button('t-word', copyRecipe);
    copy.textContent = UI.t('recipe.copy');
    acts.appendChild(copy);
    if (!omitted.paste) {
      var paste = button('t-word', function () {
        pasting = true;
        drawRecipe();
        resized();
        var a = doc.getElementById('recipe-paste');
        if (a) { try { a.focus(); } catch (e) { /* the user taps the field */ } }
      });
      paste.textContent = UI.t('recipe.paste.short');
      paste.setAttribute('aria-label', UI.t('recipe.paste'));
      acts.appendChild(paste);
    }
    body.appendChild(acts);
  }

  // ---- «История» ---------------------------------------------------------------------------------

  function drawHistory() {
    var body = bodies.history;
    if (!body) return;
    var h = UI.state.history();
    body.textContent = '';
    for (var i = h.steps.length - 1; i >= 0; i--) {
      (function (idx) {
        var step = h.steps[idx];
        var b = button('vw-row vw-step t-word' + (idx === h.i ? ' is-on' : '') + (idx > h.i ? ' is-undone' : ''),
          function () { if (idx !== UI.state.history().i) UI.state.jump(idx); });
        var l = el('span', 'vw-row-l');
        UI.stepLabel(step).forEach(function (p) {
          if (p.icon) { var s = el('span', 'vw-arrow'); s.innerHTML = UI.icon(p.icon); l.appendChild(s); }
          else l.appendChild(doc.createTextNode(p.text));
        });
        b.setAttribute('aria-label', UI.stepText(step));
        b.appendChild(l);
        if (idx === h.i) { b.appendChild(el('i', 'dot')); b.setAttribute('aria-current', 'step'); }
        body.appendChild(b);
      })(i);
    }
  }

  // ---- «Ещё» -------------------------------------------------------------------------------------

  function fullSize() {
    var id = UI.state.frameId, w = 0, h = 0;
    if (id === 'own') { var o = UI.state.ownPhoto(); if (o) { w = o.width; h = o.height; } }
    else (FilmLab.scenes || []).forEach(function (s) { if (s.id === id) { w = s.width; h = s.height; } });
    return { w: w, h: h };
  }

  function sizeTiles() {
    var full = fullSize(), long = Math.max(full.w, full.h), cur = UI.state.setting('exportEdge');
    var edges = [0, 3000, 2048, 1280].filter(function (e) { return e === 0 || e < long; });
    if (edges.indexOf(cur) < 0) cur = 0;          // an edge this frame is too small for means: full size
    return edges.map(function (e) {
      var k = e ? e / long : 1;
      return {
        text: UI.t('more.size.tile', { w: Math.round(full.w * k), h: Math.round(full.h * k) }),
        on: e === cur, mono: true,
        tap: function () { UI.state.setting('exportEdge', e); drawMore(); }
      };
    });
  }

  function onOff(v) { return UI.t(v ? 'more.on' : 'more.off'); }

  function speedText() {
    var r = UI.perf.report(), raw = UI.thumbs && UI.thumbs.stats && UI.thumbs.stats.last;
    if (r.frame == null) return UI.t('more.speed.wait');       // nothing was dragged yet: no number to show
    var none = UI.t('more.speed.none');
    // a thumbnail costs well under a millisecond on a fast phone: «<1» is truer than «0»
    var b = r.thumb == null ? none : (typeof raw === 'number' && raw < 1 ? '<1' : String(r.thumb));
    return UI.t('more.speed', { a: String(r.frame), b: b });
  }

  function drawSpeed() {
    var body = bodies.more, n = body && body.querySelector('.vw-speed-t');
    if (!n) return;
    n.textContent = speedText();
  }

  function drawCheck() {
    var n = bodies.more && bodies.more.querySelector('.vw-check');
    if (!n) return;
    var c = UI.check.counts();
    n.textContent = UI.t('check.line', { a: c.cancelled, b: c.undone, c: c.savetouch });
  }

  function toggleFullscreen() {
    function refused() { fsRefused = true; drawMore(); resized(); UI.edge.note(UI.t('fs.fail')); }
    try {
      if (doc.fullscreenElement) { var q = doc.exitFullscreen(); if (q && q.catch) q.catch(function () {}); return; }
      var p = doc.documentElement.requestFullscreen();        // inside the tap
      if (p && p.catch) p.catch(refused);
    } catch (e) { refused(); }
  }

  function toggleClick() {
    var on = !UI.state.setting('click');
    if (on) {
      // the AudioContext must be born inside a tap; the ruler owns the sound
      try {
        var AC = root.AudioContext || root.webkitAudioContext, ctx = new AC();
        if (ctx.state === 'suspended' && ctx.resume) ctx.resume().catch(function () {});
        UI.ruler.audio(ctx);
      } catch (e) { on = false; }
    } else {
      try { UI.ruler.audio(null); } catch (e2) { /* nothing to hand back */ }
    }
    UI.state.setting('click', on);
    drawMore();
  }

  // The head of a text, in place of the standard head while the text is open: back to the list, the title, close.
  function buildTextHead(body, view) {
    var head = el('div', 'lb-head vw-text-head');
    var back = button('vw-back', function () { card = false; drawMore(); resized(); body.scrollTop = listTop; });
    back.innerHTML = UI.icon('back');
    back.setAttribute('aria-label', UI.t('more.back'));
    head.appendChild(back);
    head.appendChild(el('h2', 'lb-name t-title', UI.t('more.how')));
    var close = button('x-close', function () { UI.sheets.close(); });
    close.innerHTML = UI.icon('close');
    close.setAttribute('aria-label', UI.t('sheet.close'));
    head.appendChild(close);
    view.insertBefore(head, body);
  }

  function drawCard(body) {
    var box = el('div', 'vw-card');
    UI.paras('how.text').forEach(function (p) {
      box.appendChild(el('p', 't-body', p));               // an empty line stands between two groups
    });
    body.appendChild(box);
  }

  function drawMore() {
    var body = bodies.more;
    if (!body) return;
    var S = UI.state, keep = body.scrollTop;
    body.textContent = '';
    body.parentNode.classList.toggle('is-text', card);
    if (card) { drawCard(body); return; }

    // The frame: what is done with it. Two rows of two, so that all four are in sight when the sheet opens.
    var first = [{ text: UI.t('more.recipe'), tap: function () { UI.sheets.open('recipe'); } }];
    if (!omitted.history) first.push({ text: UI.t('more.history'), tap: function () { UI.sheets.open('history'); } });
    body.appendChild(acts(first));

    // «Сбросить: <место>» and «Сбросить всё», with the arrow of the panel; in «Плёнка» the one thing the place
    // resets is «Сила», and the button says so
    var place = S.place(), isFilm = place.id === 'film';
    var what = isFilm ? UI.label('strength', S.film()) : place.label;
    var dirty = isFilm ? S.isModified('strength') : S.placeModified(place.id);
    var said = isFilm ? 'reset.strength' : 'reset.' + String(place.labelId || '').replace('place.', '');
    body.appendChild(acts([
      { text: what, icon: 'reset', label: UI.t('more.resetPlace', { place: what }), inert: !dirty, tap: function () {
        if (!S.resetPlace()) return;
        UI.edge.message(UI.t(said), UI.t('act.undo'), function () { UI.state.undo(); });
        drawMore();
      } },
      { text: UI.t('more.all'), icon: 'reset', label: UI.t('more.resetAll'), inert: !S.anyModified(), tap: function () {
        if (!S.resetAll()) return;
        UI.edge.message(UI.t('reset.all'), UI.t('act.undo'), function () { UI.state.undo(); });
        drawMore();
      } }
    ]));

    // The file that «Сохранить» writes
    body.appendChild(el('div', 'vw-rule'));
    if (noHost) {
      body.appendChild(el('p', 'vw-text t-word', UI.t('save.nohost.more')));
    } else {
      body.appendChild(tiles(UI.t('more.size'), sizeTiles(), 'vw-sizes'));
      var type = S.setting('exportType');
      body.appendChild(choice(UI.t('more.type'), ['jpeg', 'png'].map(function (t) {
        return { text: UI.t('more.type.' + t), on: type === t, mono: true,
                 tap: function () { S.setting('exportType', t); drawMore(); } };
      })));
    }

    // How the instrument behaves
    body.appendChild(el('div', 'vw-rule'));
    var ruler = S.setting('ruler');
    body.appendChild(choice(UI.t('more.ruler'), ['tape', 'needle'].map(function (r) {
      return { text: UI.t('more.ruler.' + r), on: ruler === r,
               tap: function () { S.setting('ruler', r); drawMore(); } };
    })));
    if (!omitted.click) body.appendChild(row(UI.t('more.click'), onOff(S.setting('click')), toggleClick));
    if (!omitted.hist) {
      body.appendChild(row(UI.t('more.hist'), onOff(S.setting('histogram')), function () {
        S.setting('histogram', !S.setting('histogram'));
        drawMore();
      }));
    }
    if (!omitted.font) {
      var ts = S.setting('textScale');
      body.appendChild(choice(UI.t('more.font'), [[1, '100'], [1.15, '115'], [1.3, '130']].map(function (f) {
        return { text: UI.t('more.font.' + f[1]), on: ts === f[0], mono: true,
                 tap: function () { S.setting('textScale', f[0]); drawMore(); resized(); } };
      })));
    }
    if (!omitted.fs && !fsRefused && doc.fullscreenEnabled) {
      body.appendChild(row(UI.t(doc.fullscreenElement ? 'more.fs.exit' : 'more.fs'), null, toggleFullscreen));
    }

    body.appendChild(el('div', 'vw-rule'));
    body.appendChild(row(UI.t('more.how'), null, function () {
      listTop = body.scrollTop;
      card = true;
      drawMore();
      body.scrollTop = 0;
      resized();
    }));

    // For whoever builds the page: the times and the count of spoiled gestures. Shown with #dev in the address,
    // and for as long as «Проверка» is on
    var chk = !!S.setting('check');
    if (!omitted.check && (dev || chk)) {
      var speed = el('div', 'vw-row vw-speed t-word');
      speed.appendChild(el('span', 'vw-row-l vw-speed-t', ''));
      body.appendChild(speed);
      body.appendChild(row(UI.t('more.check'), onOff(chk), function () {
        S.setting('check', !S.setting('check'));
        drawMore();
        resized();
      }));
      if (chk) body.appendChild(el('p', 'vw-cap vw-check t-label'));
    }

    // the page host's own controls, comments and sharing (the mockup is also published as a Claude artifact);
    // from a local server the two elements are unknown to the browser and do nothing. Each brings its 48 px box
    // and hides itself when not offered, so the row has no height of its own and leaves no gap outside the host
    var host = el('div', 'vw-claude');
    host.appendChild(doc.createElement('claude-comment'));
    host.appendChild(doc.createElement('claude-share'));
    body.appendChild(host);

    body.appendChild(mark());

    drawSpeed();
    drawCheck();
    body.scrollTop = keep;
  }

  // ---- wiring ------------------------------------------------------------------------------------

  var draw = { frames: drawFrames, recipe: drawRecipe, history: drawHistory, more: drawMore };

  function refresh(names) {
    names.forEach(function (n) {
      if (!shown(n)) return;
      if (n === 'recipe' && pasting) return;      // never redraw under the user's typing
      draw[n]();
      resized();
    });
  }

  function setNoHost(on) {
    on = !!on;
    if (on === noHost) return;
    noHost = on;
    refresh(['more']);
  }

  function reg(name, title, extra) {
    var def = {
      title: title,
      build: function (body, view) {
        bodies[name] = body;
        body.classList.add('vw-body', 'vwb-' + name);
        if (name === 'more') buildTextHead(body, view);
      },
      onOpen: function (body) {
        if (name === 'frames') shootCurrent();
        if (name === 'more') {
          if (UI.io && UI.io.nohost === true) noHost = true;
          root.clearInterval(speedTimer);
          speedTimer = root.setInterval(drawSpeed, 1000);
        }
        draw[name]();
        body.scrollTop = 0;
      },
      onClose: function () {
        if (name === 'more') { root.clearInterval(speedTimer); speedTimer = 0; card = false; }
        if (name === 'recipe') {
          pasting = false;
          try { root.getSelection().removeAllRanges(); } catch (e) { /* no selection */ }
        }
      }
    };
    if (extra) Object.keys(extra).forEach(function (k) { def[k] = extra[k]; });
    UI.sheets.register(name, def);
  }

  UI.views = {
    init: function () {
      reg('frames', 'frames.title');
      reg('recipe', 'recipe.title', { scroll: false });       // its actions are pinned
      reg('history', 'history.title');
      reg('more', 'more.title');

      UI.on('layout', function () { refresh(['recipe']); });
      UI.on('frame', function () { refresh(['frames', 'recipe', 'history', 'more']); });
      UI.on('look', function () { refresh(['recipe', 'more']); });
      UI.on('commit', function () { refresh(['recipe', 'more']); });
      UI.on('history', function () { refresh(['history']); });
      UI.on('select', function () { refresh(['more']); });
      UI.on('setting', function () { refresh(['more']); });
      UI.on('check', function () { if (shown('more')) drawCheck(); });
      UI.on('perf', function () { if (shown('more')) drawSpeed(); });
      UI.on('drag', function (e) { if (e && !e.on && shown('more')) drawSpeed(); });
      ['pointerdown', 'pointerup', 'keydown', 'wheel'].forEach(function (type) {
        root.addEventListener(type, function () { lastTouch = root.performance.now(); }, { capture: true, passive: true });
      });
      UI.on('busy', function (e) { if (e.on) working[e.why] = true; else delete working[e.why]; });
      UI.on('ready', function () { root.setTimeout(paintPreviews, 1500); });
      UI.on('nohost', function (e) { setNoHost(!e || e.on !== false); });
      doc.addEventListener('fullscreenchange', function () { refresh(['more']); });

      // a file chosen through «Открыть фото»: the sheet steps aside so that the new frame is in sight
      var inp = doc.getElementById('file-open');
      if (inp) inp.addEventListener('change', function () { if (shown('frames')) clearWay(); });
    },
    omit: function (name) { omitted[name] = true; refresh(['more', 'recipe']); },
    nohost: setNoHost
  };
})(typeof window !== 'undefined' ? window : this);
