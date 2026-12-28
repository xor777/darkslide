/*
 * Darkslide — js/filmviews.js: the views «Все плёнки» and «Этикетка».
 * Owner: films. Both register themselves in js/sheets.js; frames come from UI.lenta.frame, pictures
 * from js/thumbs.js.
 *
 * «Все плёнки»: «Оригинал» and the own recipes in one row with the cell «Сохранить как свою», the twenty films in
 * catalogue order five across with a tab on the first frame of each group, a pinned footer (the
 * applied look, «На ленту» / «На ленте», «О плёнке» or «Удалить», on the phone the close button). At
 * «Оригинал» the plus and the two words of the footer are pale: it is no recipe, no entry of the strip, no film.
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

  var cs = null;               // { root, own, plus, grid, who, btnStrip, btnAbout, close }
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
    cs.own.appendChild(UI.lenta.frame(UI.NONE, { rank: 1, tap: tapFrame }));
    list.forEach(function (o, i) {
      cs.own.appendChild(UI.lenta.frame('own:' + o.id, { rank: 1, ring: true, tap: tapFrame,
        tab: i === 0 ? UI.t('films.tab.own') : null }));
    });
    var words = UI.t('films.save').split(' ');
    var plus = cs.plus = button('cs-plus');
    plus.setAttribute('aria-label', UI.t('films.save'));
    plus.innerHTML = UI.icon('plus');
    plus.appendChild(el('span', 't-label t-fixed', words[0]));
    plus.appendChild(el('span', 't-label t-fixed', words.slice(1).join(' ')));
    UI.lenta.press(plus, { tap: UI.lenta.saveOwn });
    cs.own.appendChild(plus);
    cs.own.classList.toggle('is-many', list.length > 3);   // only then is it a scroller (a scroller clips the rings)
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
    cs.plus.classList.toggle('is-inert', applied === UI.NONE);
  }

  function foot() {
    if (!cs) return;
    var st = UI.state, applied = st.applied(), own = applied.indexOf('own:') === 0, none = applied === UI.NONE;
    cs.btnStrip.classList.toggle('is-inert', none && !undo);
    cs.btnAbout.classList.toggle('is-inert', none);
    if (undo) {
      cs.who.textContent = UI.t('own.deleted', { name: undo.name });
      cs.btnStrip.textContent = UI.t('act.undo');
      cs.btnStrip.classList.add('is-on');
      cs.btnAbout.hidden = true;
      return;
    }
    cs.who.textContent = UI.lenta.name(applied);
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

  // The data sheet of the film. Four parts, a hairline between them: what it is and how to shoot it (advice),
  // what it is made of (specs), what is set in this frame, and the small print. A heading runs in: it opens
  // the first line of its text, so that every line has the full width of the sheet.
  var LABEL_PARTS = [
    { id: 'advice', rows: ['character', 'goodFor', 'careful', 'tryIt'] },   // «Попробуй» answers «Осторожно»
    { id: 'specs', rows: ['pair', 'grainNote', 'haloNote'] },
    { id: 'here', rows: ['here'] },
    { id: 'honest', rows: ['honest'] }
  ];

  var lb = null;               // { name, facts, head, body, text, film }

  // A title stays on one line: the title role, smaller only as far as a long name needs it.
  function fitTitle(node) {
    node.style.fontSize = '';
    var room = node.clientWidth, want = node.scrollWidth;
    if (!room || want <= room) return;
    var size = parseFloat(root.getComputedStyle(node).fontSize);
    node.style.fontSize = Math.max(15, Math.floor(size * room / want * 4) / 4) + 'px';
  }

  // The last two words stay together, so that none ends the text alone on a line; a pair of more than 24 could be wider than one.
  function tied(text) {
    var end = text.lastIndexOf(' ');
    if (end <= 0 || text.length - text.lastIndexOf(' ', end - 1) - 1 > 24) return text;
    return text.slice(0, end) + '\u00A0' + text.slice(end + 1);
  }

  function fillLabel() {
    if (!lb) return;
    var st = UI.state, film = st.film();
    if (!film) return;
    if (lb.film !== film.id) lb.body.scrollTop = 0;       // another film is another card
    lb.film = film.id;
    lb.name.textContent = film.name;
    lb.facts.textContent = UI.t('label.facts', {
      iso: film.iso,
      group: UI.has('label.group.' + film.group) ? UI.t('label.group.' + film.group) : ''
    });
    fitTitle(lb.name);
    lb.text.textContent = '';
    var label = film.label || {}, here = UI.recipe.facts(st.frame).join(' ');
    LABEL_PARTS.forEach(function (part) {
      var box = el('div', 'lb-part is-' + part.id);
      part.rows.forEach(function (id) {
        var text = id === 'here' ? here : label[id];
        if (!text || text === '\u2026' || text === '...') return;      // only rows that have text
        var p = box.appendChild(el('p', 'lb-row ' + (id === 'honest' ? 't-msg' : 't-body')));
        // the first text says what the film is: it needs no heading
        if (id !== 'character') {
          p.appendChild(el('span', 'lb-k t-code', UI.t('label.' + id)));
          p.appendChild(doc.createTextNode(' '));
        }
        p.appendChild(doc.createTextNode(tied(text)));
      });
      if (box.firstChild) lb.text.appendChild(box);
    });
  }

  function buildLabel(body) {
    lb = {};
    lb.head = body.appendChild(el('div', 'lb-head'));
    var who = lb.head.appendChild(el('div', 'lb-who'));
    lb.name = who.appendChild(el('div', 'lb-name t-title'));
    lb.facts = who.appendChild(el('div', 'lb-facts t-code'));
    var close = lb.head.appendChild(closeButton());
    UI.press(close, { tap: function () { UI.sheets.close(); } });
    lb.body = body.appendChild(el('div', 'lb-body v-scroll'));
    lb.text = lb.body.appendChild(el('div', 'lb-text'));

    function refresh() {
      if (UI.sheets.shown !== 'label') return;
      if (UI.state.applied() === UI.NONE) { UI.sheets.close(); return; }     // «Оригинал» has no card
      fillLabel();
      UI.sheets.resize();
    }
    ['frame', 'look', 'commit', 'history', 'own', 'layout'].forEach(function (t) { UI.on(t, refresh); });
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
