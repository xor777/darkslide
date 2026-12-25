/*
 * Darkslide — js/filmviews.js: the views «Все плёнки» (spec 5.2, 5.3) and «Этикетка» (spec 5.4).
 * Owner: films. Both register themselves in js/sheets.js; frames come from UI.lenta.frame, pictures
 * from js/thumbs.js.
 *
 * «Все плёнки»: the row «Свои» (own recipes, then the cell «Сохранить как свою»), the twenty films in
 * catalogue order five across with a tab on the first frame of each group, a pinned footer (the
 * applied look, «На ленту» / «На ленте», «О плёнке» or «Удалить», on the phone the close button).
 * Frame side s = clamp(40, min(c, ⌊(A − 8 − Fh) ÷ 5⌋ − 20), 96), c = ⌊(Wc − 32) ÷ 5⌋.
 * «Этикетка»: its own pinned head and foot (no standard head), rows only where the film has text.
 *
 * «Вернуть» runs the inverse of what raised it (toggleStrip again, restoreOwn(token)), never undo():
 * the strip and the own recipes are not part of a frame's history.
 *
 * PUBLIC, under FilmLab.ui.filmviews:
 *   init()                registers the views 'films' and 'label'
 *   geometry()            -> { c, s, foot, h } of the contact sheet for the layout of the moment
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  var LABEL_ROWS = ['character', 'goodFor', 'careful', 'pair', 'grainNote', 'haloNote', 'tryIt', 'honest'];

  function el(tag, cls, text) {
    var e = doc.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function button(cls, text) {
    var b = el('button', cls, text);
    b.type = 'button';
    return b;
  }

  function closeButton() {
    var b = button('x-close');
    b.innerHTML = UI.icon('close') + UI.icon('back');     // the chevron on the phone, back in the column
    b.setAttribute('aria-label', UI.t('sheet.close'));
    return b;
  }

  // ---------------------------------------------------------------------------
  // What both views share: the strip mark of the applied look
  // ---------------------------------------------------------------------------

  function toggleStrip() {
    var st = UI.state, entry = st.applied(), short = UI.lenta.name(entry);
    var on = st.toggleStrip(entry);
    if (on === null) return;
    if (on) {
      UI.edge.clear();                           // «… убрана с ленты» of a moment ago is no longer true
      UI.edge.note(UI.t('strip.on', { short: short }));
    } else {
      UI.edge.message(UI.t('strip.off', { short: short }), UI.t('act.undo'), function () {
        if (!st.onStrip(entry)) st.toggleStrip(entry);
      });
    }
  }

  function stripWord() {
    return UI.t(UI.state.onStrip() ? 'films.strip.on' : 'films.strip.add');
  }

  // ---------------------------------------------------------------------------
  // «Все плёнки»
  // ---------------------------------------------------------------------------

  var cs = null;               // { root, own, grid, who, motif, btnStrip, btnAbout, close }
  var undo = null;             // { token, name, timer }: «Своя N удалена · Вернуть» in the footer
  var fromFilms = false;       // the label card was opened from the contact sheet (phone)

  function geometry(room, L) {
    L = L || UI.layout;
    if (!(room > 0)) room = UI.sheets.room();
    var foot = L.short ? 48 : 56;
    var c = Math.floor(((L.wide ? L.col : Math.min(L.W, L.cap)) - 32) / 5);
    var s = Math.max(40, Math.min(96, Math.min(c, Math.floor((room - 8 - foot) / 5) - 20)));
    return { c: c, s: s, foot: foot, h: 8 + 5 * (s + 20) + foot };
  }

  function fit() {
    if (!cs) return;
    var g = geometry();
    cs.root.style.setProperty('--c', g.c + 'px');
    cs.root.style.setProperty('--s', g.s + 'px');
    cs.root.classList.toggle('is-tight', g.c < 76);   // ten-character labels (72 px) need air in a 65 or 72 px cell
  }

  function tapFrame(entry) { UI.lenta.applied(entry); }

  function buildOwn() {
    var list = UI.state.own();
    cs.own.textContent = '';
    list.forEach(function (o, i) {
      cs.own.appendChild(UI.lenta.frame('own:' + o.id, { rank: 1, ring: true, tap: tapFrame,
        tab: i === 0 ? UI.t('films.tab.own') : null }));
    });
    var words = UI.t('films.save').split(' ');
    var plus = button('cs-plus');
    plus.setAttribute('aria-label', UI.t('films.save'));
    plus.innerHTML = UI.icon('plus');
    plus.appendChild(el('span', 't-label t-fixed', words[0]));
    plus.appendChild(el('span', 't-label t-fixed', words.slice(1).join(' ')));
    UI.lenta.press(plus, { tap: function () {
      var own = UI.state.saveOwn();
      if (own) UI.edge.note(UI.t('own.saved', { name: own.name }));
    } });
    cs.own.appendChild(plus);
    cs.own.classList.toggle('is-many', list.length > 4);   // only then is it a scroller (a scroller clips the rings)
    if (!list.length) cs.own.appendChild(el('span', 'cs-empty t-label', UI.t('films.empty')));
  }

  function buildGrid() {
    var group = null;
    cs.grid.textContent = '';
    (FilmLab.films || []).forEach(function (f) {
      var tab = null;
      if (f.group !== group) { group = f.group; if (UI.has('films.tab.' + group)) tab = UI.t('films.tab.' + group); }
      cs.grid.appendChild(UI.lenta.frame(f.id, { rank: 1, ring: true, tap: tapFrame, tab: tab }));
    });
  }

  // still: the rings stand complete at once (a view that was just built or reopened)
  function markSheet(still) {
    if (!cs) return;
    var st = UI.state, applied = st.applied(), list = cs.root.querySelectorAll('.fr');
    for (var i = 0; i < list.length; i++) {
      var e = list[i].dataset.entry;
      list[i].classList.toggle('is-on', e === applied);
      list[i].classList.toggle('is-still', !!still);
      list[i].classList.toggle('is-ringed', st.onStrip(e));
    }
  }

  function foot() {
    if (!cs) return;
    var st = UI.state, applied = st.applied(), own = applied.indexOf('own:') === 0;
    if (undo) {
      cs.who.textContent = UI.t('own.deleted', { name: undo.name });
      cs.motif.hidden = true;
      cs.btnStrip.textContent = UI.t('act.undo');
      cs.btnStrip.classList.add('is-on');
      cs.btnAbout.hidden = true;
      return;
    }
    cs.who.textContent = own ? UI.lenta.name(applied) : '~ ' + UI.lenta.name(applied);
    cs.motif.hidden = false;
    cs.btnStrip.textContent = stripWord();
    cs.btnStrip.classList.toggle('is-on', st.onStrip());
    cs.btnAbout.hidden = false;
    cs.btnAbout.textContent = UI.t(own ? 'films.delete' : 'win.about');
  }

  function endUndo() {
    if (!undo) return;
    root.clearTimeout(undo.timer);
    undo = null;
    foot();
  }

  function restore(u) {
    if (u.done) return;
    u.done = true;
    UI.state.restoreOwn(u.token);
  }

  function deleteOwn() {
    var st = UI.state, applied = st.applied();
    if (applied.indexOf('own:') !== 0) return;
    var name = UI.lenta.name(applied), u = { token: st.deleteOwn(Number(applied.slice(4))), name: name, done: false };
    // on the phone the edge line lies under this sheet: the footer says it too, for the same 5 s
    UI.edge.message(UI.t('own.deleted', { name: name }), UI.t('act.undo'), function () { restore(u); endUndo(); });
    endUndo();
    undo = u;
    u.timer = root.setTimeout(endUndo, 5000);
    foot();
  }

  function buildFilms(body, view) {
    cs = { root: view };
    var scroll = body.appendChild(el('div', 'cs-scroll v-scroll'));
    cs.own = scroll.appendChild(el('div', 'cs-own'));
    cs.grid = scroll.appendChild(el('div', 'cs-grid'));
    var f = body.appendChild(el('div', 'cs-foot'));
    var who = f.appendChild(el('div', 'cs-who'));
    cs.who = who.appendChild(el('span', 'cs-name t-name t-bound'));
    cs.motif = who.appendChild(el('span', 'cs-motif t-label t-bound', UI.t('films.motif')));
    cs.btnStrip = f.appendChild(button('cs-btn t-name t-bound'));
    cs.btnStrip.id = 'btn-strip';
    cs.btnAbout = f.appendChild(button('cs-btn t-name t-bound'));
    cs.btnAbout.id = 'btn-about2';
    cs.close = f.appendChild(closeButton());

    UI.press(cs.btnStrip, { tap: function () {
      if (undo) { var u = undo; endUndo(); restore(u); UI.edge.clear(); return; }
      toggleStrip();
    } });
    UI.press(cs.btnAbout, { tap: function () {
      if (UI.state.applied().indexOf('own:') === 0) { deleteOwn(); return; }
      fromFilms = !UI.layout.wide;
      UI.sheets.open('label');
    } });
    UI.press(cs.close, { tap: function () { UI.sheets.close(); } });
    // any other touch in the sheet ends «… удалена · Вернуть» early
    view.addEventListener('pointerdown', function (e) {
      if (undo && !cs.btnStrip.contains(e.target)) endUndo();
    }, true);

    fit();
    buildOwn();
    buildGrid();
    markSheet(true);
    foot();

    UI.on('layout', fit);
    UI.on('frame', function () { markSheet(true); foot(); });
    UI.on('look', function () { markSheet(false); foot(); });
    UI.on('strip', function () { markSheet(false); foot(); });
    UI.on('own', function () { buildOwn(); markSheet(true); foot(); });
  }

  // ---------------------------------------------------------------------------
  // «Этикетка»
  // ---------------------------------------------------------------------------

  var lb = null;               // { name, facts, body, btnStrip }

  function fillLabel() {
    if (!lb) return;
    var st = UI.state, film = st.film();
    if (!film) return;
    lb.name.textContent = film.name;
    lb.facts.textContent = UI.t('label.facts', {
      iso: film.iso,
      group: UI.has('label.group.' + film.group) ? UI.t('label.group.' + film.group) : ''
    });
    lb.body.textContent = '';
    function row(id, text) {
      if (!text || text === '\u2026' || text === '...') return;      // only rows that have text
      var r = lb.body.appendChild(el('div', 'lb-row'));
      r.appendChild(el('div', 'lb-k t-label', UI.t('label.' + id)));
      r.appendChild(el('div', 'lb-v t-body', text));
    }
    var label = film.label || {};
    LABEL_ROWS.forEach(function (id) { row(id, label[id]); });
    row('here', UI.recipe.facts(st.frame).join(' '));
    lb.btnStrip.textContent = stripWord();
    lb.btnStrip.classList.toggle('is-on', st.onStrip());
  }

  function buildLabel(body) {
    lb = {};
    var head = body.appendChild(el('div', 'lb-head'));
    lb.name = head.appendChild(el('div', 'lb-name t-title'));
    lb.facts = head.appendChild(el('div', 'lb-facts t-code'));
    head.appendChild(el('div', 'lb-motif t-label', UI.t('label.motif')));
    lb.body = body.appendChild(el('div', 'lb-body v-scroll'));
    var f = body.appendChild(el('div', 'lb-foot'));
    lb.btnStrip = f.appendChild(button('cs-btn t-name t-bound'));
    var close = f.appendChild(closeButton());
    UI.press(lb.btnStrip, { tap: toggleStrip });
    UI.press(close, { tap: function () { UI.sheets.close(); } });

    function refresh() { if (UI.sheets.shown === 'label') fillLabel(); }
    ['frame', 'look', 'commit', 'history', 'strip', 'own'].forEach(function (t) { UI.on(t, refresh); });
  }

  // ---------------------------------------------------------------------------
  // Public
  // ---------------------------------------------------------------------------

  UI.filmviews = {
    geometry: geometry,

    init: function () {
      UI.sheets.register('films', {
        head: false,
        scroll: false,
        pad: true,
        height: function (room, L) { return geometry(room, L).h; },
        build: buildFilms,
        onOpen: function () { fit(); markSheet(true); foot(); UI.thumbs.stale(); },
        onClose: endUndo
      });
      UI.sheets.register('label', {
        head: false,
        scroll: false,
        pad: true,
        height: function (room) { return room; },
        build: buildLabel,
        onOpen: function () { fillLabel(); if (lb) lb.body.scrollTop = 0; },
        onClose: function () {
          // opened from the footer of «Все плёнки» on the phone: its close, a tap outside and Escape
          // bring the contact sheet back; another view opening in its place does not
          if (!fromFilms) return;
          fromFilms = false;
          root.Promise.resolve().then(function () {
            if (!UI.sheets.name && !UI.layout.wide) UI.sheets.open('films');
          });
        }
      });
    }
  };
})(typeof window !== 'undefined' ? window : this);
