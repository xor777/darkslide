/*
 * Darkslide — js/sheets.js: the mechanics of sheets (phone) and of the column's views (wide), and the
 * registry the views enter themselves in (spec 10, 2.5). Owner: shell. No view lives here: «Все плёнки»
 * and «Этикетка» come from js/filmviews.js, «Кадр», «Рецепт», «История», «Ещё» from js/views.js.
 *
 * Phone: #mid is a bottom sheet, min(W, 520) wide, as high as its content and at most round(0,6 · H);
 * in 280 ms, out 220 ms; #catch over the rest of the page closes it on a tap; Escape closes it.
 * Wide: #mid is the middle of the column; «Все плёнки» rests there, any other view replaces it and its
 * close button returns to it.
 *
 * PUBLIC, under FilmLab.ui.sheets:
 *   register(name, def)   name: 'frames' | 'films' | 'label' | 'recipe' | 'history' | 'more'. def:
 *       title     copy id of the title in the standard head
 *       head      false: no standard head (the view draws its own top and its own close control and
 *                 calls UI.sheets.close()). Default true: a 44 px head (40 px in the column) with the
 *                 title and a 48 px close button
 *       scroll    false: the body does not scroll as a whole (class is-fixed: a flex column); the
 *                 view puts its pinned parts and one .v-scroll inside. Default true: the body scrolls
 *       pad       true: on the phone the photo is re-fitted above the sheet while this view is open
 *                 (spec 2.6: «Все плёнки», «Этикетка»)
 *       build(body, root)     called once, right before the view is first shown: fill the body
 *       onOpen(body, root)    every time the view comes on screen, before it is measured
 *       onClose()             every time it leaves
 *       height(room, layout)  optional: the height the whole view asks for on the phone, px; it is
 *                 capped at room = round(0,6 · H). Without it the sheet is as high as its content
 *   open(name) -> boolean     shows the view (one at a time). In the wide layout open('films') is close()
 *   close() -> boolean        phone: the sheet goes; wide: back to «Все плёнки»
 *   resize()                  the open view changed its size or content: measure again
 *   room() -> px              the most a view may take now: round(0,6 · H) on the phone, the height of
 *                             #mid in the column
 *   say(line)                 js/panel.js reports the edge line; on the phone the standard head of the open
 *                             view shows a note, message or failure in place of its title (finding D1)
 *   name                      the open view, or null. The resting «Все плёнки» of the column is not open
 *   shown                     the view on screen: name, or 'films' at rest in the column, or null
 *
 * Bus event 'sheet' { name, h, pad }: a view opened, closed (name null) or changed its height. h is the
 * sheet's height on the phone (0 in the column), pad is true when the photo has to fit above it.
 * UI.state.ui.view follows name, for the hot snapshot.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var doc = root.document;
  var NAMES = ['frames', 'films', 'label', 'recipe', 'history', 'more'];
  var REST = 'films';

  var defs = {};             // name -> def
  var parts = {};            // name -> { root, body } once built
  var app = null, mid = null;
  var inited = false, ready = false;
  var leaving = 0;           // timer that takes the closed view off screen after the sheet has gone
  var gone = null;           // the view that was told onClose already and is only sliding out
  var said = '';             // the last 'sheet' event, as text, so that nothing is said twice

  function reducedMotion() {
    return !!(root.matchMedia && root.matchMedia('(prefers-reduced-motion: reduce)').matches);
  }

  function room() {
    var L = UI.layout;
    return L.wide ? Math.max(0, L.H - L.top - L.panel - L.keys) : Math.round(0.6 * L.H);
  }

  function safe(def, fn, a, b) {
    if (!def || typeof def[fn] !== 'function') return undefined;
    try { return def[fn](a, b); }
    catch (e) { console.error('[darkslide] view ' + fn + ' failed', e); return undefined; }
  }

  // Builds the view's frame once: the standard head (unless def.head === false) and the body.
  function ensure(name) {
    if (parts[name]) return parts[name];
    var def = defs[name], el = doc.getElementById('v-' + name);
    var title = null, act = null, word = null;
    el.textContent = '';
    if (def.head !== false) {
      var head = doc.createElement('div');
      head.className = 'v-head';
      title = doc.createElement('div');
      title.className = 'v-title';
      title.textContent = def.title ? UI.t(def.title) : '';
      var close = doc.createElement('button');
      close.type = 'button';
      close.className = 'v-close';
      close.innerHTML = UI.icon('close') + UI.icon('back');      // the chevron on the phone, back in the column
      close.setAttribute('aria-label', UI.t(UI.has && UI.has('sheet.close') ? 'sheet.close' : 'films.close'));
      UI.press(close, { tap: function () { S.close(); } });
      // the action word of the edge line, when the head repeats that line (see say() below)
      act = doc.createElement('button');
      act.type = 'button';
      act.className = 'v-act';
      act.hidden = true;
      word = act.appendChild(doc.createElement('span'));
      UI.press(act, { tap: function () { if (UI.edge) UI.edge.act(); } });
      UI.press(title, { tap: function () { if (UI.edge) UI.edge.touch(); } });      // a message or failure is dismissed by a tap
      head.appendChild(title);
      head.appendChild(act);
      head.appendChild(close);
      el.appendChild(head);
    }
    var body = doc.createElement('div');
    body.className = def.scroll === false ? 'v-body is-fixed' : 'v-body';
    el.appendChild(body);
    parts[name] = { root: el, body: body, title: title || null, act: act || null, word: word || null, voiced: '' };
    safe(def, 'build', body, el);
    return parts[name];
  }

  // Finding D1. On the phone an open sheet lies over the edge line, yet most of what that line has to say
  // is caused inside sheets. While a view with the standard head is open, a note, message or failure of
  // the edge line stands in that head in place of the title (the action word before the close button);
  // the title returns when the line leaves. The edge line shows the same thing underneath.
  var voice = null;          // the line js/panel.js last reported: { key, grade, parts, action } or null

  function speak() {
    for (var n in parts) {
      var p = parts[n];
      if (!p.title) continue;
      var on = !!voice && voice.grade !== 'hint' && !UI.layout.wide && S.name === n;
      var key = on ? voice.key : '';
      if (p.voiced === key) continue;
      p.voiced = key;
      p.title.textContent = '';
      if (on) {
        p.title.setAttribute('data-grade', voice.grade);
        for (var i = 0; i < voice.parts.length; i++) {
          var span = doc.createElement('span'), part = voice.parts[i];
          if (part.icon) span.innerHTML = UI.icon(part.icon); else span.textContent = part.text;
          p.title.appendChild(span);
        }
      } else {
        p.title.removeAttribute('data-grade');
        p.title.textContent = defs[n] && defs[n].title ? UI.t(defs[n].title) : '';
      }
      p.act.hidden = !(on && voice.action);
      p.word.textContent = on && voice.action ? voice.action : '';
    }
  }

  // The height the sheet takes on the phone: what the view asks for, or its content.
  function sizeMid() {
    var h = '';
    if (!UI.layout.wide && S.shown) {
      var max = room(), want = safe(defs[S.shown], 'height', max, UI.layout);
      if (want > 0) h = Math.min(Math.round(want), max) + 'px';
    }
    mid.style.height = h;
  }

  function announce() {
    var phone = !UI.layout.wide, def = S.name ? defs[S.name] : null;
    var e = {
      name: S.name,
      h: phone && S.name ? mid.offsetHeight : 0,
      pad: phone && !!(def && def.pad)
    };
    var key = e.name + '|' + e.h + '|' + e.pad;
    if (key === said) return;
    said = key;
    UI.emit('sheet', e);
  }

  // Puts a view on screen in place of the one that is there.
  function show(name) {
    if (leaving) { root.clearTimeout(leaving); leaving = 0; }
    var prev = S.shown;
    var told = gone;
    gone = null;
    if (prev && prev !== name) {
      if (parts[prev]) parts[prev].root.classList.remove('is-on');
      if (prev !== told) safe(defs[prev], 'onClose');
    }
    S.shown = name;
    if (!name) return;
    var p = ensure(name);
    p.root.classList.add('is-on');
    if (prev !== name || told === name) safe(defs[name], 'onOpen', p.body, p.root);
    sizeMid();
  }

  function rest() {            // the column at rest; on the phone nothing
    if (UI.layout.wide && defs[REST]) show(REST); else show(null);
  }

  var S = UI.sheets = {
    name: null,
    shown: null,

    init: function () {
      app = doc.getElementById('app');
      mid = doc.getElementById('mid');
      inited = true;
      app.style.setProperty('--sheet-max', room() + 'px');
      // The closing tap does nothing else: the catcher takes it whole. A press of 250 ms shows the original
      // while held and closes nothing: a look at «как было» must not cost the open sheet (finding D8).
      UI.press(doc.getElementById('catch'), {
        solo: false, holdMs: 250,
        tap: function () { S.close(); },
        hold: function () { if (UI.stage && UI.stage.hold) UI.stage.hold('was'); },
        release: function () { if (UI.stage && UI.stage.release) UI.stage.release(); }
      });
      UI.onEscape(function () { return S.name ? S.close() : false; }, 10);
      UI.on('ready', function () {
        ready = true;
        var view = UI.state.ui.view;
        if (view && defs[view]) S.open(view, true); else rest();
      });
    },

    register: function (name, def) {
      if (NAMES.indexOf(name) < 0) { console.warn('[darkslide] unknown view ' + name); return; }
      defs[name] = def || {};
      delete parts[name];
      if (ready && !S.name && name === REST) rest();
    },

    // instant: without the slide (used when a snapshot reopens a view at boot)
    open: function (name, instant) {
      if (!inited || !defs[name]) return false;
      if (S.name === name) return true;
      var wide = UI.layout.wide;
      if (wide && name === REST) { S.close(); return true; }

      var wasOn = !wide && app.classList.contains('sheet-on');
      var h0 = wasOn ? mid.offsetHeight : 0;
      voice = null;            // the head repeats only what the edge line says from now on, not what stood before
      show(name);
      S.name = name;
      UI.state.ui.view = name;
      if (!wide) {
        if (!wasOn) {
          if (instant) { mid.style.transition = 'none'; }
          app.classList.add('sheet-on');
          if (instant) { void mid.offsetHeight; mid.style.transition = ''; }
        } else if (!reducedMotion()) {
          // One view replaces another: the sheet's top edge travels from where it was (transform only).
          var h1 = mid.offsetHeight;
          if (h1 !== h0) {
            mid.style.transition = 'none';
            mid.style.transform = 'translateY(' + (h1 - h0) + 'px)';
            void mid.offsetHeight;
            mid.style.transition = '';
            mid.style.transform = '';
          }
        }
      }
      speak();
      announce();
      return true;
    },

    close: function () {
      if (!inited || !S.name) return false;
      var name = S.name;
      S.name = null;
      UI.state.ui.view = null;
      if (UI.layout.wide) {
        rest();
      } else {
        app.classList.remove('sheet-on');
        safe(defs[name], 'onClose');
        gone = name;
        // the view stays drawn while the sheet slides out (220 ms)
        leaving = root.setTimeout(function () {
          leaving = 0;
          if (S.name || S.shown !== name) return;
          if (parts[name]) parts[name].root.classList.remove('is-on');
          S.shown = null;
          gone = null;
          mid.style.height = '';
        }, 240);
      }
      speak();
      announce();
      return true;
    },

    // js/panel.js reports every change of the edge line here (null: the formula is back)
    say: function (line) {
      voice = line ? { key: line.key, grade: line.grade, parts: line.parts, action: line.action } : null;
      if (inited) speak();
    },

    resize: function () {
      if (!inited || !S.shown) return;
      sizeMid();
      announce();
    },

    room: room
  };

  // Registered while the script loads, on purpose: listeners run in the order they were added, and
  // the sheet must know its new size before the stage (which starts listening in its init) fits the
  // photo above it in the same task.
  UI.on('layout', function (L) {
    if (!inited) return;
    app.style.setProperty('--sheet-max', room() + 'px');
    if (L.wide) {
      app.classList.remove('sheet-on');
      if (leaving) { root.clearTimeout(leaving); leaving = 0; }
      if (S.name) show(S.name); else rest();
    } else if (S.name) {
      show(S.name);
      app.classList.add('sheet-on');
    } else if (!leaving) {
      show(null);
      // the column's resting view has no place on the phone
      for (var n in parts) parts[n].root.classList.remove('is-on');
    }
    sizeMid();
    speak();
    announce();
  });
})(typeof window !== 'undefined' ? window : this);
