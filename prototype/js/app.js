/*
 * Darkslide — js/app.js: boot, layout mode, page-wide pointer hygiene, the keyboard, the performance
 * watch and the counters of «Проверка». Owner: shell. Loads last; everything here runs from UI.start.
 *
 * PUBLIC, under FilmLab.ui (UI).
 *
 *   UI.start(hotData)        boots the page once: state, layout, then every module's init in script order,
 *                            each inside try/catch (one broken module never stops the others)
 *   UI.layout                { W, H, wide, short, ts, top, panel, gap, col, cap, keys }: the page as it is
 *                            laid out now, px. Emitted as the bus event 'layout' whenever it changes,
 *                            inside the ResizeObserver callback (so a listener may resize and draw at once)
 *   UI.pointers.n            how many pointers are down on the page; bus event 'pointers' { n }
 *   UI.press(el, options)    one tap and hold detector for every button of the page (see below)
 *   UI.keys.grab(fn)         a modal owner of the keyboard (the keypad): fn(event) sees every keydown first
 *                            and returns true for the keys it took. Returns a function that lets go
 *   UI.onEscape(fn, order)   one link of the Escape chain; the highest order is asked first and the first
 *                            fn that returns true ends it. Orders: 40 drag, 30 keypad, 20 «Проба», 10 view,
 *                            5 the hidden interface, 4 the enlarged photo, 3 a second face, 2 «Сила»
 *   UI.perf.frame(ms)        the stage reports a drawn frame of a drag; .tier is the pixel ratio
 *   UI.perf.report()         of the next drag (2, 1.5 or 1); .report() -> { frame, thumb, tier }
 *   UI.check.count(kind)     «Проверка»: 'cancelled' | 'undone' | 'savetouch'; .counts() -> the three numbers
 *
 *   UI.fonts.ok              null until known, then true (the web fonts are in) or false (fallback fonts)
 *
 * Bus events emitted here: 'layout', 'pointers', 'fonts' { ok } (once, when the stylesheet of the web
 * fonts has answered: redraw canvas text), 'perf' { tier }, 'check' { cancelled, undone, savetouch },
 * 'ready' { from, lostOwn } (once, after every init).
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var doc = root.document;
  function $(id) { return doc.getElementById(id); }
  function now() { return root.performance && performance.now ? performance.now() : Date.now(); }
  function fail(what, e) { console.error('[darkslide] ' + what, e); }

  // Calls UI.<module>.<fn>(…) if it is there; a module that throws is logged and the caller goes on.
  function call(module, fn) {
    var m = UI[module];
    if (!m || typeof m[fn] !== 'function') return undefined;
    try { return m[fn].apply(m, Array.prototype.slice.call(arguments, 2)); }
    catch (e) { fail(module + '.' + fn + ' failed', e); return undefined; }
  }

  var app = null;            // #app, set in start()
  var started = false;

  // ===========================================================================
  // Layout mode
  // ===========================================================================
  // short: H < 700. wide: W >= 720 and W > H. The classes go on #app before anything reads the
  // tokens, because the tokens (row heights) follow is-short.

  UI.layout = { W: 0, H: 0, wide: false, short: false, ts: 1, top: 52, panel: 264, gap: 20, col: 392, cap: 520, keys: 20 };

  function readLayout(w, h) {
    var W = Math.round(w), H = Math.round(h);
    var wide = W >= 720 && W > H, short = H < 700;
    app.classList.toggle('is-wide', wide);
    app.classList.toggle('is-short', short);
    var cs = root.getComputedStyle(app);
    function px(name) { return parseFloat(cs.getPropertyValue(name)) || 0; }
    return {
      W: W, H: H, wide: wide, short: short, ts: textScale(),
      top: px('--h-top'),
      panel: px('--h-edge') + px('--h-win') + px('--h-band') + px('--h-cells') + px('--h-rail'),
      gap: px('--gap-edge'), col: px('--col'), cap: px('--cap'), keys: px('--h-keys')
    };
  }

  // Returns true when something changed. emit false: only UI.layout and the classes (before the modules exist).
  function applyLayout(w, h, emit, force) {
    var L = readLayout(w, h), old = UI.layout;
    var same = L.W === old.W && L.H === old.H && L.wide === old.wide && L.short === old.short && L.ts === old.ts;
    UI.layout = L;
    syncInert();
    if (emit && (force || !same)) UI.emit('layout', L);
    return !same;
  }

  function watchLayout() {
    if (!root.ResizeObserver) {            // very old browsers: the window's resize is close enough
      root.addEventListener('resize', function () { applyLayout(app.clientWidth, app.clientHeight, true); });
      return;
    }
    new ResizeObserver(function (entries) {
      var r = entries[entries.length - 1].contentRect;
      applyLayout(r.width, r.height, true);
    }).observe(app);
  }

  // ===========================================================================
  // Text scale, check mode, hidden interface
  // ===========================================================================

  function textScale() {
    var ts = Number(UI.state && UI.state.setting ? UI.state.setting('textScale') : 1);
    return ts === 1.15 || ts === 1.3 ? ts : 1;
  }
  function applyScale() { doc.documentElement.style.setProperty('--ts', String(textScale())); }
  function applyCheck() {
    var on = !!(UI.state && UI.state.setting && UI.state.setting('check'));
    if (on) app.setAttribute('data-check', ''); else app.removeAttribute('data-check');
  }

  var hidden = false;
  // Rows that have faded out must not take focus or taps.
  function syncInert() {
    var wide = UI.layout.wide;
    [['top', hidden], ['panel', hidden], ['keys', hidden], ['mid', hidden && wide]].forEach(function (p) {
      var el = $(p[0]);
      if (el) el.inert = p[1];
    });
  }
  function onHidden(h) {
    hidden = !!(h && h.on);
    app.classList.toggle('is-hidden', hidden);
    syncInert();
  }

  // ===========================================================================
  // Pointers: the counter, hygiene, the tap and hold detector
  // ===========================================================================

  UI.pointers = { n: 0 };
  var downIds = {};                  // pointerId -> true
  var lastOtherDown = -1e9;          // the last pointerdown that was not on the save plate
  var armed = false;                 // keys act only after the first click inside the page

  function setCount() {
    var n = Object.keys(downIds).length;
    if (n === UI.pointers.n) return;
    UI.pointers.n = n;
    // a second pointer ends every press in progress, before anyone else hears of it
    if (n > 1) pressing.slice().forEach(function (second) { second(); });
    UI.emit('pointers', { n: n });
  }
  function isField(t) {
    return !!(t && t.closest && t.closest('textarea, input:not([type="file"]):not([type="button"]), [contenteditable], [data-native]'));
  }

  function watchPointers() {
    root.addEventListener('pointerdown', function (e) {
      armed = true;
      // A primary touch starts a new sequence: whatever is still counted from an earlier one was lost.
      if (e.pointerType === 'touch' && e.isPrimary) downIds = {};
      downIds[e.pointerId] = true;
      if (!(e.target && e.target.closest && e.target.closest('#btn-save'))) lastOtherDown = now();
      setCount();
    }, true);
    // A button that took focus from a tap would swallow Space and Enter; focus stays only when it
    // came from the keyboard.
    function dropFocus() {
      var a = doc.activeElement;
      if (a && a !== doc.body && app.contains(a) && !isField(a)) {
        var kb = false;
        try { kb = a.matches(':focus-visible'); } catch (err) { kb = false; }
        if (!kb && typeof a.blur === 'function') a.blur();
      }
    }
    function up(e) {
      delete downIds[e.pointerId];
      setCount();
      dropFocus();
    }
    root.addEventListener('pointerup', up, true);
    root.addEventListener('pointercancel', up, true);
    // After a touch the focus arrives later than pointerup (with the compatibility mouse events), so the
    // click that ends the tap is looked at as well. detail 0 is a click from the keyboard: left alone.
    root.addEventListener('click', function (e) { if (e.detail !== 0) dropFocus(); }, true);
    function lost() { downIds = {}; setCount(); releaseSpace(); }
    root.addEventListener('blur', lost);
    doc.addEventListener('visibilitychange', function () { if (doc.visibilityState !== 'visible') lost(); });

    // No system menu, no drag of page parts, no Safari page gestures; fields keep their own.
    ['contextmenu', 'dragstart', 'gesturestart', 'gesturechange'].forEach(function (type) {
      app.addEventListener(type, function (e) { if (!isField(e.target)) e.preventDefault(); });
    });
  }

  /*
   * UI.press(el, options) -> el
   *   One detector for every button: a tap is a press that went down on the element, moved less than
   *   8 px and came up, with no other pointer down at any moment. Options:
   *     tap(e)                the tap. Also called for a click from the keyboard (Enter, Space on a
   *                           focused button) and from assistive technology
   *     hold(e), holdMs       the press lasted holdMs (default 350) without moving: hold(e) is called
   *                           and the tap is off; release(e, cancelled) follows when it ends
   *     release(e, cancelled) the end of a hold: pointerup (cancelled false), or pointercancel, a
   *                           second pointer (cancelled true). Travel ends a press only before its
   *                           hold has engaged (inside a native scroller, scroll: true, also after)
   *     down(e)               every pointerdown on the element, before anything else
   *     solo                  default true; false lets the press live beside other pointers
   *     scroll                true for buttons inside a native scroller: no pointer capture, and the
   *                           scroll taking the pointer over is not counted as a cancelled gesture
   *     slop                  travel that ends the press, px (default 8)
   *   While pressed the element has the class is-down. An element with the class is-inert, or
   *   disabled, takes no tap and no hold. Cancelled presses are counted for «Проверка».
   */
  var pressing = [];                 // ends of the presses in progress, for the second-pointer rule

  UI.press = function (el, o) {
    o = o || {};
    var id = null, x0 = 0, y0 = 0, timer = 0, held = false;
    var slop = o.slop || 8, holdMs = o.holdMs || 350, solo = o.solo !== false;

    function inert() { return el.disabled || el.classList.contains('is-inert'); }

    function end(e, how) {           // how: 'up' | 'cancel' | 'moved' | 'second' | 'scroll'
      if (id === null) return;
      var wasHeld = held, pid = id;
      id = null; held = false;
      root.clearTimeout(timer);
      el.classList.remove('is-down');
      var i = pressing.indexOf(second);
      if (i >= 0) pressing.splice(i, 1);
      if (!o.scroll) { try { el.releasePointerCapture(pid); } catch (err) { /* already released */ } }
      if (wasHeld) {
        if (o.release) o.release(e, how !== 'up');
      } else if (how === 'up') {
        if (o.tap) o.tap(e);
      } else if (how !== 'scroll') {
        UI.check.count('cancelled');
      }
    }
    function second() { if (solo) end(null, 'second'); }

    el.addEventListener('pointerdown', function (e) {
      if (o.down) o.down(e);
      if (id !== null || (e.pointerType === 'mouse' && e.button !== 0) || inert()) return;
      if (solo && UI.pointers.n > 1) { UI.check.count('cancelled'); return; }
      id = e.pointerId; x0 = e.clientX; y0 = e.clientY; held = false;
      el.classList.add('is-down');
      pressing.push(second);
      if (!o.scroll) { try { el.setPointerCapture(id); } catch (err) { /* a synthetic pointer */ } }
      if (o.hold) {
        timer = root.setTimeout(function () {
          if (id === null) return;
          held = true;
          o.hold(e);
        }, holdMs);
      }
    });
    el.addEventListener('pointermove', function (e) {
      if (e.pointerId !== id) return;
      // Travel ends a press only before its hold has engaged: a thumb rolls further than 8 px during a
      // two-second look, and the hold must not drop out under a finger that never left the glass.
      if (held && !o.scroll) return;
      var dx = e.clientX - x0, dy = e.clientY - y0;
      if (dx * dx + dy * dy >= slop * slop) end(e, 'moved');
    });
    el.addEventListener('pointerup', function (e) { if (e.pointerId === id) end(e, 'up'); });
    el.addEventListener('pointercancel', function (e) { if (e.pointerId === id) end(e, o.scroll ? 'scroll' : 'cancel'); });
    el.addEventListener('lostpointercapture', function (e) { if (e.pointerId === id) end(e, 'cancel'); });
    // without capture a mouse may leave the button with its key still down
    el.addEventListener('pointerleave', function (e) { if (o.scroll && e.pointerId === id) end(e, 'moved'); });
    el.addEventListener('click', function (e) {
      // detail 0: the keyboard or assistive technology. Clicks made of pointer events are the taps above.
      if (e.detail === 0 && o.tap && !inert()) o.tap(e);
    });
    return el;
  };

  // ===========================================================================
  // Keyboard
  // ===========================================================================
  //
  //   H                     UI.stage.hide()               toggles the interface
  //   Z                     UI.stage.zoomToggle()         fit <-> 1:1 about the centre
  //   Space, held           UI.stage.hold('was') … UI.stage.release()
  //   ← →                   UI.ruler.step(−1 | +1, false);  with «Плёнка» selected: UI.lenta.stepFilm(∓1)
  //   Shift + ← →           UI.ruler.step(−1 | +1, true)
  //   PageDown, PageUp      UI.ruler.step(−1 | +1, 'major')
  //   Backspace, Delete     UI.ruler.reset()
  //   Enter                 UI.ruler.keypad(true)
  //   ↑ ↓                   UI.state.walk(−1 | +1)
  //   1 … 5                 UI.panel.open(place)
  //   Ctrl/⌘+Z              UI.state.undo();   Shift+Ctrl/⌘+Z, Ctrl+Y: UI.state.redo()
  //   [ ]                   UI.lenta.stepFilm(−1 | +1)
  //   A, R                  UI.sheets.open('films' | 'recipe'), or close when it is the open one
  //   T                     UI.proba.open() / .close()
  //   G                     the setting 'histogram'
  //   Ctrl/⌘+S              UI.io.save(), default prevented
  //   Escape                the chain of UI.onEscape
  //
  // Letters and brackets are matched by physical key (event.code), so they work in a Russian layout.

  var grab = null;
  var escapes = [];
  var spaceHeld = false;

  UI.keys = {
    grab: function (fn) {
      grab = fn;
      return function () { if (grab === fn) grab = null; };
    },
    armed: function () { return armed; }
  };

  UI.onEscape = function (fn, order) {
    var rec = { fn: fn, order: order || 0 };
    escapes.push(rec);
    escapes.sort(function (a, b) { return b.order - a.order; });
    return function () {
      var i = escapes.indexOf(rec);
      if (i >= 0) escapes.splice(i, 1);
    };
  };

  function runEscape() {
    for (var i = 0; i < escapes.length; i++) {
      try { if (escapes[i].fn() === true) return true; }
      catch (e) { fail('an Escape handler failed', e); }
    }
    return false;
  }

  function releaseSpace() {
    if (!spaceHeld) return;
    spaceHeld = false;
    call('stage', 'release');
  }

  // A control focused from the keyboard keeps Space and Enter for itself.
  function focusedControl() {
    var a = doc.activeElement;
    if (!a || a === doc.body || !a.matches) return false;
    try { return a.matches('button, label, a, select, summary, [role="button"], [tabindex]') && a.matches(':focus-visible'); }
    catch (e) { return false; }
  }

  function toggleSheet(name) {
    if (!UI.sheets) return;
    if (UI.sheets.name === name) call('sheets', 'close'); else call('sheets', 'open', name);
  }

  function onKeyDown(e) {
    if (!armed || e.defaultPrevented || e.isComposing) return;
    var field = isField(e.target);
    if (grab && !field) {
      var took = false;
      try { took = grab(e) === true; } catch (err) { fail('a key grabber failed', err); }
      if (took) { e.preventDefault(); return; }
    }
    var k = e.key, c = e.code, mod = e.ctrlKey || e.metaKey, st = UI.state;

    if (k === 'Escape') { if (runEscape()) e.preventDefault(); return; }
    if (mod && !e.altKey && c === 'KeyS') {        // the browser's own «save page» must never open
      e.preventDefault();
      if (!e.repeat) call('io', 'save');
      return;
    }
    if (field) return;                             // typing belongs to the field
    if (mod && !e.altKey && c === 'KeyZ') {
      e.preventDefault();
      if (e.shiftKey) st.redo(); else st.undo();
      return;
    }
    if (e.ctrlKey && !e.altKey && !e.metaKey && c === 'KeyY') { e.preventDefault(); st.redo(); return; }
    if (mod || e.altKey) return;                   // every other chord is the browser's
    if ((k === ' ' || k === 'Enter') && focusedControl()) return;

    var dir, handled = true;
    switch (c) {
      case 'KeyH': if (!e.repeat) call('stage', 'hide'); break;
      case 'KeyZ': if (!e.repeat) call('stage', 'zoomToggle'); break;
      case 'Space':
        if (!e.repeat && !spaceHeld) { spaceHeld = true; call('stage', 'hold', 'was'); }
        break;
      case 'ArrowLeft': case 'ArrowRight':
        dir = c === 'ArrowLeft' ? -1 : 1;
        if (st.frame.sel.control === 'film') call('lenta', 'stepFilm', dir);
        else call('ruler', 'step', dir, !!e.shiftKey);
        break;
      case 'PageUp': call('ruler', 'step', 1, 'major'); break;
      case 'PageDown': call('ruler', 'step', -1, 'major'); break;
      case 'Backspace': case 'Delete': if (!e.repeat) call('ruler', 'reset'); break;
      case 'Enter': case 'NumpadEnter': if (!e.repeat) call('ruler', 'keypad', true); break;
      case 'ArrowUp': st.walk(-1); break;
      case 'ArrowDown': st.walk(1); break;
      case 'BracketLeft': call('lenta', 'stepFilm', -1); break;
      case 'BracketRight': call('lenta', 'stepFilm', 1); break;
      case 'KeyA': if (!e.repeat) toggleSheet('films'); break;
      case 'KeyR': if (!e.repeat) toggleSheet('recipe'); break;
      case 'KeyT':
        if (!e.repeat && UI.proba) { if (UI.proba.isOpen) call('proba', 'close'); else call('proba', 'open'); }
        break;
      case 'KeyG': if (!e.repeat) st.setting('histogram', !st.setting('histogram')); break;
      default:
        var m = /^(?:Digit|Numpad)([1-5])$/.exec(c);
        if (m && !e.repeat && !e.shiftKey) {
          var place = st.places()[Number(m[1]) - 1];
          if (place) call('panel', 'open', place.id);
        } else handled = false;
    }
    if (handled) e.preventDefault();               // no page scroll, no button click from Space
  }

  function watchKeys() {
    root.addEventListener('keydown', function (e) {
      try { onKeyDown(e); } catch (err) { fail('a key failed', err); }
    });
    root.addEventListener('keyup', function (e) { if (e.code === 'Space') releaseSpace(); });
  }

  // ===========================================================================
  // Performance watch
  // ===========================================================================
  //
  // The stage calls UI.perf.frame() in every animation frame in which it drew the photo. Between the
  // two edges of the bus event 'drag' each call is one sample: the time from that animation frame to
  // the next one, which is the interval the display really kept (a finger that rests makes no call and
  // so no sample). The stage may pass the interval itself: UI.perf.frame(ms). Ten consecutive samples
  // averaging more than 24 ms lower the pixel ratio of the next drags one step, for the session.

  var samples = [];                  // the last 30, ms
  var run = [];                      // the last 10 of the current tier
  var dragging = false, probe = 0;

  function frameTime() {
    var t = doc.timeline && doc.timeline.currentTime;
    return typeof t === 'number' ? t : now();
  }
  function addSample(ms) {
    if (!(ms > 0) || ms > 250) return;             // a stall of the whole page is not a slow frame
    samples.push(ms);
    if (samples.length > 30) samples.shift();
    run.push(ms);
    if (run.length > 10) run.shift();
    if (run.length < 10 || UI.perf.tier <= 1) return;
    var sum = 0;
    for (var i = 0; i < run.length; i++) sum += run[i];
    if (sum / run.length > 24) {
      UI.perf.tier = UI.perf.tier === 2 ? 1.5 : 1;
      run.length = 0;
      UI.emit('perf', { tier: UI.perf.tier });
    }
  }

  UI.perf = {
    tier: 2,
    frame: function (ms) {
      if (!dragging) return;
      if (typeof ms === 'number') { addSample(ms); return; }
      if (probe) return;
      var t0 = frameTime();
      probe = root.requestAnimationFrame(function (t) {
        probe = 0;
        if (dragging) addSample(t - t0);
      });
    },
    // frame: median of the last 30 intervals, whole ms, or null; thumb: ms per thumbnail of the last
    // renderThumbs call (UI.thumbs.stats.last), or null
    report: function () {
      var frame = null, thumb = null;
      if (samples.length) {
        var s = samples.slice().sort(function (a, b) { return a - b; }), h = s.length >> 1;
        frame = Math.round(s.length % 2 ? s[h] : (s[h - 1] + s[h]) / 2);
      }
      var stats = UI.thumbs && UI.thumbs.stats;
      if (stats && typeof stats.last === 'number') thumb = Math.round(stats.last);
      return { frame: frame, thumb: thumb, tier: UI.perf.tier };
    }
  };

  // ===========================================================================
  // «Проверка»: the three counters
  // ===========================================================================

  var counts = { cancelled: 0, undone: 0, savetouch: 0 };
  var lastCommit = -1e9;

  UI.check = {
    count: function (kind) {
      if (!Object.prototype.hasOwnProperty.call(counts, kind)) return;
      counts[kind]++;
      UI.emit('check', UI.check.counts());
    },
    counts: function () { return { cancelled: counts.cancelled, undone: counts.undone, savetouch: counts.savetouch }; }
  };

  // ===========================================================================
  // Fonts and the first paint
  // ===========================================================================
  //
  // The stylesheet link in index.html is media="print", so neither the first frame nor these scripts
  // wait for another host. When it has arrived it is switched on here and the faces the chrome uses
  // are asked for; then the text (class ink) fades in at once. Without it the CSS animation of
  // index.html shows the text after 400 ms in the fallback fonts.

  function inkNow() {
    if (app.classList.contains('inked')) return;
    try {
      doc.getAnimations().forEach(function (a) {
        if (a.animationName === 'ink-in' && typeof a.currentTime === 'number' && a.currentTime < 400) a.currentTime = 400;
      });
    } catch (e) { /* the 400 ms delay shows the text */ }
  }

  UI.fonts = { ok: null };            // null: not known yet; true: the web fonts are in; false: fallback fonts

  function watchFonts() {
    // the fade is over: drop the animation, so that rows shown later (strip, keypad) do not wait again
    app.addEventListener('animationend', function (e) {
      if (e.animationName === 'ink-in') app.classList.add('inked');
    });
    root.setTimeout(function () { app.classList.add('inked'); }, 1200);

    var link = $('fonts'), done = false;
    if (!link || !doc.fonts || !doc.fonts.load) return;
    function arrived() {
      if (done) return;
      done = true;
      link.media = 'all';
      var text = 'Aa0 \u042F\u044F\u0451 \u2212\u00D7';        // Latin, Cyrillic and the signs: one subset file each
      var faces = ['400 15px "Golos Text"', '500 15px "Golos Text"', '600 15px "Golos Text"', '500 16px "Martian Mono"'];
      var jobs = faces.map(function (f) { return doc.fonts.load(f, text).catch(function () { return null; }); });
      Promise.all(jobs).then(function (got) {
        // load() answers with the faces it loaded: none when the stylesheet came back empty or failed
        // (fonts.check() would say true then, there being no face to wait for)
        UI.fonts.ok = got.every(function (faces) { return !!(faces && faces.length); });
        inkNow();
        UI.emit('fonts', { ok: UI.fonts.ok });
        call('ruler', 'redraw');                               // tape numerals are canvas text
      });
    }
    if (link.sheet) arrived();
    else link.addEventListener('load', arrived);               // on error: the page stays in its fallback fonts
  }

  // ===========================================================================
  // #top and #keys
  // ===========================================================================

  function buildTop() {
    var frame = $('btn-frame'), more = $('btn-more'), plate = doc.querySelector('#btn-save .plate-t');
    frame.textContent = UI.t('top.frame');
    more.innerHTML = UI.icon('more');
    more.setAttribute('aria-label', UI.t('top.more'));
    if (plate && !plate.textContent) plate.textContent = UI.t('top.save');     // js/io.js owns the plate from here on
    UI.press(frame, { tap: function () { toggleSheet('frames'); } });
    UI.press(more, { tap: function () { toggleSheet('more'); } });
  }

  // «← → значение · ↑ ↓ ручка · пробел — было», the arrows as SVG
  function buildKeys() {
    var el = $('keys');
    var dot = '<span class="keys-dot">\u00B7</span>';
    el.innerHTML =
      '<span>' + UI.icon('keys-left') + UI.icon('keys-right') + '</span><span></span>' + dot +
      '<span>' + UI.icon('keys-up') + UI.icon('keys-down') + '</span><span></span>' + dot + '<span></span>';
    var s = el.children;
    s[1].textContent = UI.t('keys.value');
    s[4].textContent = UI.t('keys.control');
    s[6].textContent = UI.t('keys.was');
  }

  // ===========================================================================
  // Boot
  // ===========================================================================

  var MODULES = ['stage', 'ruler', 'panel', 'lenta', 'thumbs', 'sheets', 'filmviews', 'views', 'proba', 'io'];

  function noEngine() {
    // the engine could not start: the page says so and offers nothing that would need it
    app.classList.add('no-gl', 'inked');
    var plate = $('plate');
    plate.textContent = '';
    var span = doc.createElement('span');
    span.textContent = UI.t('stage.nogl');
    plate.appendChild(span);
    plate.classList.add('is-on');
  }

  UI.start = function (hot) {
    if (started) return;
    started = true;
    app = $('app');

    var loaded = { from: 'fresh', lostOwn: false };
    try { loaded = UI.state.load(hot) || loaded; } catch (e) { fail('state load failed', e); }

    applyScale();
    applyCheck();
    applyLayout(app.clientWidth, app.clientHeight, false);
    watchPointers();
    watchKeys();

    UI.on('hidden', onHidden);
    UI.on('setting', function (s) {
      if (!s) return;
      if (s.key === 'textScale') { applyScale(); applyLayout(UI.layout.W, UI.layout.H, true); }
      else if (s.key === 'check') applyCheck();
    });
    UI.on('drag', function (d) { dragging = !!(d && d.on); run.length = 0; });
    UI.on('commit', function () { lastCommit = now(); });
    UI.on('history', function (h) { if (h && h.kind === 'undo' && now() - lastCommit < 3000) UI.check.count('undone'); });
    UI.on('busy', function (b) { if (b && b.on && b.why === 'export' && now() - lastOtherDown < 1000) UI.check.count('savetouch'); });

    try { buildTop(); buildKeys(); } catch (e) { fail('top strip failed', e); }

    // The first frame of the page is drawn inside this task by the stage's init.
    for (var i = 0; i < MODULES.length; i++) {
      var name = MODULES[i], m = UI[name];
      try {
        if (!m || typeof m.init !== 'function') throw new Error('UI.' + name + '.init is missing');
        m.init();
      } catch (e) {
        fail(name + ' init failed', e);
      }
      if (name === 'stage' && !(UI.stage && UI.stage.engine)) { noEngine(); break; }
    }

    watchLayout();
    watchFonts();

    // Hot reload by the page host (a Claude artifact): it carries this snapshot, plain JSON without pixels, over to
    // the new version of the page. From a local server there is no root.claude and this does nothing.
    try {
      var h = root.claude && root.claude.hot;
      if (h && typeof h.snapshot === 'function') h.snapshot(function () { return UI.state.dump(); });
    } catch (e) { fail('hot snapshot failed', e); }
    function flush() { try { UI.state.flush(); } catch (e) { /* storage is optional */ } }
    root.addEventListener('pagehide', flush);
    doc.addEventListener('visibilitychange', function () { if (doc.visibilityState !== 'visible') flush(); });

    try { performance.mark('darkslide:ready'); } catch (e) { /* no User Timing: nothing to measure with */ }
    UI.emit('ready', { from: loaded.from, lostOwn: !!loaded.lostOwn });
    if (loaded.lostOwn && UI.edge) call('edge', 'note', UI.t('hot.own'));
  };

  // The page host (a Claude artifact) starts the page with the snapshot of a hot reload. From a local server there
  // is no root.claude, the first branch does nothing and the page starts at once.
  var hot = root.claude && root.claude.hot;
  if (hot && typeof hot.ready === 'function') hot.ready(UI.start);
  else UI.start((hot && hot.data) || {});
})(typeof window !== 'undefined' ? window : this);
