/*
 * Darkslide — js/lenta.js: the strip «лента» (#strip), the paper tiles (#tiles) and the film-frame
 * factory shared with the contact sheet. Owner: films.
 *
 * The strip is a native snap scroller with two 24 px guards over its side edges. Its order is set
 * when it is built (on entering the place, on a frame change, when the film changed from outside the
 * strip, when the strip's set or the own recipes changed): «Оригинал» (always; it is no entry of the
 * strip), own recipes marked for the strip, the cell with a plus that saves an own one, the strip's films
 * in catalogue order, the tile «Все». The applied look leads its own kind, own recipes or films (as a
 * guest with a hairline gap after it if it is not on the strip). A tap along the strip never reorders it:
 * the mark moves.
 *
 * PUBLIC, under FilmLab.ui.lenta:
 *   init()
 *   stepFilm(dir)         applies the previous (−1) or next (+1) frame of the strip (keys [ ], ← →)
 *   stepPaper(dir)        chooses the softer (−1) or harder (+1) paper («−» «+», ← → on «Бумага»)
 *   frame(entry, opt)     -> <button class="fr">: a film frame. entry: a film id, 'none' or 'own:<n>'.
 *                         opt: { rank (0 strip, 1 sheet), ring (carries the pencil ring's svg),
 *                         tab (text of the group tab), tap(entry, wasApplied) }. Hold peeks.
 *   applied(entry)        applies a look as a user's own action (counts for the hints peek and hide)
 *   saveOwn()             «Сохранить как свою»: the plus of the strip and of the sheet «Все плёнки»
 *   name(entry)           the short name of a look: film.short or the own recipe's name
 *   press(el, options)    UI.press for a button inside a native scroller (scroll: true is set here): a
 *                         touch that lands while the scroller still glides only stops it, as in any
 *                         native list, and does not press what is under the finger
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  // The four pencil rings, in the pixels of a 76 px frame. They are drawn at 90 % of that
  // size: at full size the lower stroke runs through the frame's label and strikes the name out.
  var RINGS = [
    'M 10 -1 C 34 -5, 62 -4, 77 1 C 83 4, 83 30, 82 52 C 81 72, 78 80, 60 81 C 38 83, 14 82, 3 78 C -4 74, -4 50, -3 28 C -2 10, 0 2, 16 -2',
    'M 66 -2 C 43 -6, 15 -3, 0 2 C -7 6, -6 31, -6 50 C -5 71, -3 79, 15 81 C 37 84, 60 82, 73 79 C 81 75, 80 52, 79 29 C 79 11, 75 3, 59 -1',
    'M 11 78 C 33 82, 60 81, 76 76 C 83 72, 84 47, 82 26 C 80 5, 77 -3, 61 -5 C 39 -7, 15 -5, 4 -2 C -4 1, -5 25, -3 47 C -2 65, 1 75, 17 78',
    'M 65 78 C 41 82, 16 80, 0 74 C -7 70, -7 45, -5 25 C -4 6, -1 -4, 17 -5 C 39 -6, 61 -6, 72 -1 C 80 3, 81 27, 79 49 C 78 67, 75 75, 61 77'
  ];

  var strip = null, scroller = null, tiles = null, plus = null;
  var built = false, stale = true;   // stale: the order has to be set again when the strip next shows
  var marked = null;                 // the look that wears the applied mark
  var self = false;                  // a film change of the strip's own (no reorder)
  var appliedAt = 0, appliedCount = 0;
  var lastPlace = null;

  function el(tag, cls, text) {
    var e = doc.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  // ---- a touch that stops a gliding scroller (see press above) ----

  var GLIDE_MS = 80;                 // a scroller that moved this recently is still gliding
  var glide = { el: null, at: -1e9 };
  var autoUntil = -1e9;              // the tiles are being centred by the page itself, not by a flick

  function watchGlide() {
    doc.addEventListener('scroll', function (e) {
      if (e.target === tiles && root.performance.now() < autoUntil) return;
      glide.el = e.target;
      glide.at = root.performance.now();
    }, { capture: true, passive: true });
  }

  function press(b, o) {
    var stopped = false, opt = {};
    Object.keys(o).forEach(function (k) { opt[k] = o[k]; });
    opt.scroll = true;
    opt.down = function (e) {
      stopped = e.pointerType !== 'mouse' && root.performance.now() - glide.at < GLIDE_MS &&
                !!glide.el && glide.el.contains(b);
      if (o.down) o.down(e);
    };
    opt.tap = function (e) {
      if (stopped && !(e && e.type === 'click')) return;       // a click here is the keyboard's
      if (o.tap) o.tap(e);
    };
    return UI.press(b, opt);
  }

  function ownOf(entry) {
    return typeof entry === 'string' && entry.indexOf('own:') === 0 ? UI.state.ownById(Number(entry.slice(4))) : null;
  }

  function nameOf(entry) {
    var own = ownOf(entry);
    if (own) return own.name;
    var film = UI.filmOf(entry);
    return film ? film.short : '';
  }

  function indexOf(entry) {
    var own = ownOf(entry);
    if (own) return own.id;
    var list = FilmLab.films || [];
    for (var i = 0; i < list.length; i++) if (list[i].id === entry) return i;
    return 0;
  }

  // ---------------------------------------------------------------------------
  // The film frame (strip and contact sheet)
  // ---------------------------------------------------------------------------

  function frame(entry, opt) {
    opt = opt || {};
    var own = ownOf(entry), film = UI.filmOf(own ? own.film : entry);
    var b = el('button', 'fr');
    b.type = 'button';
    b.dataset.entry = entry;
    b.setAttribute('aria-label', own ? own.name : (film ? film.name : entry));

    var pic = b.appendChild(el('span', 'fr-pic'));
    var canvas = pic.appendChild(el('canvas'));
    canvas.width = 192; canvas.height = 192;
    if (opt.ring) {
      var i = indexOf(entry);
      pic.insertAdjacentHTML('beforeend',
        '<svg class="ring" viewBox="-8 -8 92 92" aria-hidden="true" style="transform:rotate(' + ((i % 3) - 1) * 1.5 +
        'deg) scale(.9)"><path pathLength="100" d="' + RINGS[i % 4] + '"/></svg>');
    }
    if (opt.tab) pic.appendChild(el('span', 'fr-tab t-code t-tight t-fixed', opt.tab));
    b.appendChild(el('span', 'fr-bar'));
    b.appendChild(el('span', 'fr-name t-code t-tight t-fixed', nameOf(entry)));

    var was = false, peeking = false;
    press(b, {
      down: function () { was = UI.state.applied() === entry; },
      tap: function () { if (opt.tap) opt.tap(entry, was); },
      hold: function () {
        peeking = true;
        try { UI.stage.hold('film', entry); } catch (e) { console.error('[darkslide] peek failed', e); }
      },
      release: function () {
        if (!peeking) return;
        peeking = false;
        try { UI.stage.release(); } catch (e) { console.error('[darkslide] peek failed', e); }
      }
    });

    UI.thumbs.want(canvas, own ? { own: own.id, rank: opt.rank || 0 } : { film: entry, rank: opt.rank || 0 });
    return b;
  }

  // A look applied by the user's own tap: one step, and after the first one the hint «peek».
  // own: the tap was on the strip itself, which then keeps its order (the mark moves).
  function apply(entry, own) {
    if (UI.state.applied() === entry) return false;
    self = !!own;
    var step;
    try { step = UI.state.applyFilm(entry); } finally { self = false; }
    if (!step) return false;
    appliedAt = root.performance.now();
    appliedCount++;
    if (appliedCount === 1) UI.edge.hint('peek');
    return true;
  }

  // ---------------------------------------------------------------------------
  // The strip
  // ---------------------------------------------------------------------------

  // The film frames of the strip by kind; the plus stands between the two.
  function order() {
    var st = UI.state, on = st.strip(), applied = st.applied(), own = [], films = [];
    if (ownOf(applied)) own.push(applied); else if (applied !== UI.NONE) films.push(applied);
    on.forEach(function (e) { if (e !== applied && ownOf(e)) own.push(e); });
    (FilmLab.films || []).forEach(function (f) {
      if (f.id !== applied && on.indexOf(f.id) >= 0) films.push(f.id);
    });
    return { own: [UI.NONE].concat(own), films: films };
  }

  function saveOwn() {
    var own = UI.state.saveOwn();
    if (own) UI.edge.note(UI.t('own.saved', { name: own.name }));
  }

  function tapStrip(entry, wasApplied) {
    if (UI.state.applied() === entry) {
      // only a frame that was the applied one before this press, and not the second tap of a double tap
      if (wasApplied && root.performance.now() - appliedAt >= 400) UI.state.select('film', 'strength');
      return;
    }
    apply(entry, true);
  }

  function build() {
    if (!strip) return;
    var st = UI.state, applied = st.applied(), list = order();
    var guest = applied !== UI.NONE && !st.onStrip(applied);
    function add(entry) {
      scroller.appendChild(frame(entry, { rank: 0, tap: tapStrip }));
      if (guest && entry === applied) scroller.appendChild(el('span', 'st-gap'));   // the guest's hairline
    }
    scroller.textContent = '';
    list.own.forEach(add);
    plus = scroller.appendChild(el('button', 'st-plus'));
    plus.type = 'button';
    plus.setAttribute('aria-label', UI.t('films.save'));
    plus.appendChild(el('span', 'st-plus-box')).innerHTML = UI.icon('plus');
    plus.appendChild(el('span', 'fr-bar'));
    plus.appendChild(el('span', 'fr-name t-code t-tight t-fixed', UI.t('strip.add')));
    press(plus, { tap: saveOwn });
    list.films.forEach(add);
    var all = el('button', 'st-all');
    all.type = 'button';
    all.appendChild(el('span', 'st-all-box')).appendChild(el('span', 't-word t-bound', UI.t('strip.all')));
    all.firstChild.appendChild(el('span', 't-code t-fixed', String((FilmLab.films || []).length)));
    press(all, { tap: function () { UI.sheets.open('films'); } });
    scroller.appendChild(all);
    scroller.scrollLeft = 0;
    built = true; stale = false;
    mark();
    reveal(applied);
  }

  function mark() {
    marked = UI.state.applied();
    if (!scroller) return;
    var list = scroller.querySelectorAll('.fr');
    for (var i = 0; i < list.length; i++) list[i].classList.toggle('is-on', list[i].dataset.entry === marked);
    if (plus) plus.classList.toggle('is-inert', marked === UI.NONE);
  }

  function reveal(entry) {
    if (!scroller) return;
    var list = scroller.querySelectorAll('.fr');
    for (var i = 0; i < list.length; i++) {
      if (list[i].dataset.entry !== entry) continue;
      var a = list[i].offsetLeft, w = list[i].offsetWidth, view = scroller.clientWidth, x = scroller.scrollLeft;
      if (a - 24 < x) scroller.scrollLeft = a - 24;
      else if (a + w + 24 > x + view) scroller.scrollLeft = a + w + 24 - view;
      return;
    }
  }

  function showing() { return UI.panel && UI.panel.mode && UI.panel.mode() === 'strip'; }

  // ---------------------------------------------------------------------------
  // Paper tiles
  // ---------------------------------------------------------------------------

  function buildTiles(keep) {
    if (!tiles) return;
    var st = UI.state, film = st.film(), now = st.paper(), list = UI.papersOf(film);
    tiles.textContent = '';
    list.forEach(function (p, rank) {
      var on = !!now && now.id === p.id;
      var b = el('button', 'tile' + (on ? ' is-on' : ''));
      b.type = 'button';
      b.dataset.paper = p.id;
      var top = b.appendChild(el('span', 'tile-top'));
      top.appendChild(el('span', 'tile-name t-name t-bound', p.short));
      top.insertAdjacentHTML('beforeend', UI.curveGlyph(rank, Math.max(2, list.length)));
      if (UI.has('paper.' + p.id)) b.appendChild(el('span', 'tile-words t-label', UI.t('paper.' + p.id)));
      if (film && film.paper === p.id) b.appendChild(el('span', 'tile-notch')).innerHTML = UI.icon('notch');
      press(b, { tap: function () { st.setPaper(p.id); } });
      tiles.appendChild(b);
    });
    if (!keep) centre(false);
  }

  function centre(smooth) {
    var on = tiles && tiles.querySelector('.tile.is-on');
    if (!on || !tiles.clientWidth) return;
    var x = on.offsetLeft - (tiles.clientWidth - on.offsetWidth) / 2;
    if (smooth && tiles.scrollTo) {
      autoUntil = root.performance.now() + 500;
      tiles.scrollTo({ left: x, behavior: 'smooth' });
    } else tiles.scrollLeft = x;
  }

  // After a look change: the same tiles where they stood, the chosen one brought to the middle.
  function markTiles() {
    if (!tiles) return;
    var x = tiles.scrollLeft;
    buildTiles(true);
    tiles.scrollLeft = x;
    centre(true);
  }

  // ---------------------------------------------------------------------------
  // Public
  // ---------------------------------------------------------------------------

  UI.lenta = {
    init: function () {
      strip = doc.getElementById('strip');
      tiles = doc.getElementById('tiles');
      if (strip) {
        strip.textContent = '';
        scroller = strip.appendChild(el('div', 'st-scroll'));
        strip.appendChild(el('div', 'st-guard guard is-left'));
        strip.appendChild(el('div', 'st-guard guard is-right'));
        // the wheel scrolls the strip sideways
        scroller.addEventListener('wheel', function (e) {
          if (e.ctrlKey) return;
          e.preventDefault();
          scroller.scrollLeft += Math.abs(e.deltaX) > Math.abs(e.deltaY) ? e.deltaX : e.deltaY;
        }, { passive: false });
      }
      if (tiles) {
        tiles.addEventListener('wheel', function (e) {
          if (e.ctrlKey) return;
          e.preventDefault();
          tiles.scrollLeft += Math.abs(e.deltaX) > Math.abs(e.deltaY) ? e.deltaX : e.deltaY;
        }, { passive: false });
      }
      watchGlide();
      lastPlace = UI.state.frame.sel.place;
      build();
      buildTiles(false);

      UI.on('frame', function () { lastPlace = UI.state.frame.sel.place; build(); buildTiles(false); });
      UI.on('look', function () {
        if (self || UI.state.applied() === marked) mark(); else build();
        markTiles();
      });
      UI.on('strip', build);
      UI.on('own', build);
      UI.on('select', function (s) {
        if (s.place === 'film' && lastPlace !== 'film') stale = true;     // entering the place
        lastPlace = s.place;
      });
      UI.on('mode', function (m) {
        if (m.mode === 'strip' && (stale || !built)) build();
        if (m.mode === 'strip') reveal(UI.state.applied());
        if (m.mode === 'tiles') { markTiles(); centre(false); }
      });
    },

    stepFilm: function (dir) {
      var list = [];
      if (built) {
        var nodes = scroller.querySelectorAll('.fr');
        for (var i = 0; i < nodes.length; i++) list.push(nodes[i].dataset.entry);
      } else {
        list = order();
        list = list.own.concat(list.films);
      }
      var at = list.indexOf(UI.state.applied());
      var next = list[at < 0 ? 0 : at + dir];
      if (!next || next === UI.state.applied()) return;
      self = true;
      try { UI.state.applyFilm(next); } finally { self = false; }
      appliedAt = root.performance.now();
      if (showing()) reveal(next);
    },

    stepPaper: function (dir) {
      var st = UI.state, list = UI.papersOf(st.film()), now = st.paper();
      if (!now || list.length < 2) return;
      for (var i = 0; i < list.length; i++) {
        if (list[i].id === now.id && list[i + dir]) {
          st.setPaper(list[i + dir].id);     // the 'look' listener marks and centres
          return;
        }
      }
    },

    frame: frame,
    press: press,
    applied: function (entry) { return apply(entry, false); },
    saveOwn: saveOwn,
    name: nameOf
  };
})(typeof window !== 'undefined' ? window : this);
