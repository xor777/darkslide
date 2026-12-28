/*
 * Darkslide — js/io.js: saving the picture, opening a photo, the drop on the page.
 *
 * DOM it owns: #btn-save (the plate: button > span.plate > span.plate-t, plus span.plate-bar made here),
 * input#file-open, #drop.
 *
 * Saving. The plate walks idle → «Печатаю…» (engine.exportAsync, a 2 px line growing with the progress)
 * → «Сжимаю…» (canvas.toBlob) → «Подтверди…» (only inside the publishing host: downloads.save) → «Готово».
 * Outside the host the file leaves through an <a download>. Every other end has its own line in the
 * edge line (outcome() below sorts the host's error codes).
 *
 * Opening. A File from #file-open or from a drop is checked (type, 40 MB, 64 Mp), reduced to at most
 * 4096 px on its long edge, turned as the file says, and handed to UI.state.openFrame('own', …); the
 * stage sets the source and closes the bitmap it held before.
 *
 * PUBLIC, under FilmLab.ui.io:
 *   init()
 *   save()        the key Ctrl/⌘+S: starts an export or stops the running one; ignored while a pointer is down
 *   cancel()      stops a running export without a word
 *   open(file)    opens a File as the own photo -> Promise of boolean
 *   available     false once the host has said that files cannot be saved here (the plate is hidden);
 *   nohost        the same, the other way round (true then). The bus event 'nohost' { on: true } says so
 *                 at that moment: the view «Ещё» then shows save.nohost.more in place of its export rows
 *   state         'idle' | 'print' | 'pack' | 'confirm' | 'done'
 * Bus: 'busy' { on, why: 'export' } round printing and packing; 'busy' { on, why: 'open' } round opening.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};
  var doc = root.document;

  // The plate must be read: a state that the machine passes in 30 ms would only flash.
  // On a phone the work itself lasts longer than this.
  var DWELL = 260;
  var DONE_MS = 1200, QUIET_MS = 1500;        // «Готово» stays 1,2 s; taps are ignored for 1,5 s
  var MAX_BYTES = 40 * 1024 * 1024, MAX_PIXELS = 64e6, MAX_EDGE = 4096;

  // The platform's codes for downloads.save (its type definitions). Anything unknown counts as NOHOST.
  var NOHOST = ['host_unavailable', 'unavailable', 'not_granted', 'capability_disabled', 'capability_removed'];
  var FAULT = ['bad_request', 'transform_error', 'rejected_extension', 'extension_not_enabled', 'request_unknown', 'not_signed'];

  var host = false;          // inside the publishing host: the page itself starts no download there
  var dl = null;             // Promise of the downloads namespace or null; never awaited at boot
  var btn = null, text = null, bar = null;
  var run = null;            // the export under way: { off, ctrl }
  var kept = null;           // the packed file a message or a failure offers to send again
  var doneAt = -1e9, doneTimer = 0;
  var openSeq = 0, drags = 0;
  var badOpen = false;       // the last failure said here is a photo that did not open

  function now() { return root.performance.now(); }
  function until(t) {
    var ms = t - now();
    return ms > 0 ? new Promise(function (res) { root.setTimeout(res, ms); }) : Promise.resolve();
  }

  // ---------------------------------------------------------------------------
  // The plate
  // ---------------------------------------------------------------------------

  var WORDS = { idle: 'top.save', print: 'plate.print', pack: 'plate.pack', confirm: 'plate.confirm', done: 'plate.done' };

  function setState(s) {
    IO.state = s;
    btn.setAttribute('data-state', s);
    text.textContent = UI.t(WORDS[s]);
    if (s !== 'print') progress(0);
  }

  function progress(p) { bar.style.transform = 'scaleX(' + Math.max(0, Math.min(1, p)) + ')'; }

  function busy(on) { UI.emit('busy', { on: on, why: 'export' }); }

  // Ends a run: nothing it still awaits may touch the plate afterwards.
  function drop(r) {
    r.off = true;
    if (run === r) run = null;
    if (r.busy) { r.busy = false; busy(false); }
  }

  function noHost(say) {
    IO.available = false;
    btn.style.visibility = 'hidden';            // the slot stays: nothing in the top strip moves
    setState('idle');
    IO.nohost = true;
    UI.emit('nohost', { on: true });
    if (say) UI.edge.fail(UI.t('save.nohost'));
  }

  // ---------------------------------------------------------------------------
  // Saving
  // ---------------------------------------------------------------------------

  // `look` is the film and paper ids as they stood at the tap; the number is taken when the file is ready.
  function fileName(type, look) {
    var n = (UI.state.settings.exportSeq || 0) + 1;
    UI.state.setting('exportSeq', n);
    return 'darkslide_' + look + '_' + ('000' + n).slice(-4) +
           (type === 'png' ? '.png' : '.jpg');
  }

  function start() {
    var engine = UI.stage && UI.stage.engine;
    if (!engine || engine.isLost() || !engine.hasSource()) { failed(); return; }
    if (UI.proba && UI.proba.isOpen) UI.proba.close();
    root.clearTimeout(doneTimer);
    kept = null;
    badOpen = false;
    UI.edge.clear(true);

    var r = run = { off: false, busy: true, ctrl: new root.AbortController() };
    var type = UI.state.settings.exportType === 'png' ? 'png' : 'jpeg';
    var t0 = now(), canvas = null;
    var look = UI.state.applied() === UI.NONE ? 'original'
      : UI.state.film().id + '_' + (UI.state.paper() ? UI.state.paper().id : 'slide');
    setState('print');
    busy(true);                                 // thumbnails pause, «Проявление» ends

    // The file is the picture as the state has it: a hold or «Проявление» may have left view-only values
    // in the engine, and exportAsync takes what the engine holds at the call. Same task.
    var job;
    try {
      if (UI.stage.release) UI.stage.release();
      var e = UI.toEngine(UI.state.frame);
      engine.setLook({ film: e.film, paper: e.paper });
      engine.setParams(e.params);
      engine.setStrength(e.strength);
      engine.requestRender();
      job = engine.exportAsync({
        maxEdge: UI.state.settings.exportEdge || 0,
        onProgress: function (p) { if (!r.off) progress(p); },
        signal: r.ctrl.signal
      });
    } catch (err) { job = Promise.reject(err); }

    job.then(function (c) {
      canvas = c;
      return until(t0 + DWELL);
    }).then(function () {
      if (r.off) return null;
      setState('pack');
      t0 = now();
      return new Promise(function (res) {
        canvas.toBlob(res, type === 'png' ? 'image/png' : 'image/jpeg', 0.92);
      }).then(function (blob) {
        if (!blob) throw new Error('the picture could not be packed');
        return until(t0 + DWELL).then(function () { return blob; });
      });
    }).then(function (blob) {
      if (r.off || !blob) return;               // stopped meanwhile: the blob is dropped
      if (r.busy) { r.busy = false; busy(false); }
      deliver(r, { blob: blob, name: fileName(type, look), w: canvas.width, h: canvas.height, type: type === 'png' ? 'PNG' : 'JPEG' });
    }).catch(function (err) {
      if (r.off) return;                        // stopped by a tap or by another frame: said there
      drop(r);
      setState('idle');
      if (err && err.name === 'AbortError') return;
      console.error('[darkslide] the export failed', err);
      failed();
    });
  }

  function failed() {
    UI.edge.fail(UI.t('save.fail'), UI.t('act.retry'), function () { tapped(); });
  }

  // Hands a packed file over: to the host's downloads capability, or to the browser.
  function deliver(r, file) {
    if (!host) {
      try {
        var a = doc.createElement('a'), url = root.URL.createObjectURL(file.blob);
        a.href = url;
        a.download = file.name;
        IO.last = { name: file.name, size: file.blob.size, type: file.blob.type, w: file.w, h: file.h };
        a.click();
        root.setTimeout(function () { root.URL.revokeObjectURL(url); }, 10000);
      } catch (err) {
        drop(r); setState('idle'); failed();
        return;
      }
      done(r, file);
      return;
    }
    // dl may still be pending when the file is ready: the plate keeps «Сжимаю…» and a tap still stops
    dl.then(function (ns) {
      if (r.off) return;
      if (!ns) { drop(r); noHost(true); return; }
      setState('confirm');
      var asked;
      try { asked = Promise.resolve(ns.save({ filename: file.name, data: file.blob })); }
      catch (err) { asked = Promise.reject(err); }
      asked.then(function () { done(r, file); }, function (err) { drop(r); outcome(err, file); });
    });
  }

  function again(file) {
    var r = run = { off: false, busy: false, ctrl: null };
    kept = null;
    setState('pack');
    deliver(r, file);
  }

  function outcome(err, file) {
    var code = err && typeof err.code === 'string' ? err.code : null;
    setState('idle');
    if (code === 'declined') {
      kept = file;                              // kept while the message shows; never sent without a tap
      UI.edge.message(UI.t('save.declined'), UI.t('act.save'), function () { if (kept === file) again(file); });
      root.setTimeout(function () { if (kept === file) kept = null; }, 6000);
    } else if (code === 'rate_limited') {
      kept = file;
      UI.edge.fail(UI.t('save.rate'), UI.t('act.retry'), function () { if (kept === file) again(file); });
    } else if (code === 'too_large') {
      UI.edge.fail(UI.t('save.large'));
    } else if (code && FAULT.indexOf(code) < 0) {
      noHost(true);                             // the five lifecycle codes and any code we do not know
    } else {
      console.error('[darkslide] the file was not saved', err);
      failed();
    }
  }

  function done(r, file) {
    drop(r);
    setState('done');
    doneAt = now();
    UI.edge.note(UI.t('save.ok', { w: file.w, h: file.h, type: file.type }));
    doneTimer = root.setTimeout(function () { if (IO.state === 'done') setState('idle'); }, DONE_MS);
  }

  function stop(say) {
    var r = run;
    if (!r) return;
    drop(r);
    if (r.ctrl) r.ctrl.abort();
    setState('idle');
    if (say) UI.edge.note(UI.t('save.stopped'));
  }

  // A tap on the plate, the key, «Ещё раз».
  function tapped() {
    if (!IO.available) { UI.edge.fail(UI.t('save.nohost')); return; }
    if (IO.state === 'print' || IO.state === 'pack') { stop(true); return; }
    if (IO.state === 'confirm' || IO.state === 'done' || now() - doneAt < QUIET_MS) return;
    start();
  }

  // ---------------------------------------------------------------------------
  // Opening a photo
  // ---------------------------------------------------------------------------

  function refuse(id) { var e = new Error(id); e.copy = id; return e; }

  function typeOf(file) {
    if (file.type) return file.type;
    return /\.jpe?g$/i.test(file.name || '') ? 'image/jpeg' : /\.png$/i.test(file.name || '') ? 'image/png' : '';
  }

  // The size as the file means it (already turned), from an Image that never enters the page.
  function measure(url) {
    return new Promise(function (res, rej) {
      var img = new root.Image();
      img.onload = function () { res({ w: img.naturalWidth, h: img.naturalHeight }); };
      img.onerror = function () { rej(refuse('open.type')); };
      img.src = url;
    });
  }

  function open(file) {
    if (!file) return Promise.resolve(false);
    var my = ++openSeq, url = null, k = 1;
    badOpen = false;
    UI.edge.clear(true);                        // a new attempt: what the line said of the last one is over
    UI.stage.plate(UI.t('stage.opening'));
    UI.emit('busy', { on: true, why: 'open' });

    return Promise.resolve().then(function () {
      var type = typeOf(file);
      if (type !== 'image/jpeg' && type !== 'image/png') throw refuse('open.type');
      if (file.size > MAX_BYTES) throw refuse('open.heavy');
      url = root.URL.createObjectURL(file);
      return measure(url);
    }).then(function (size) {
      if (!(size.w > 0 && size.h > 0)) throw refuse('open.type');
      if (size.w * size.h > MAX_PIXELS) throw refuse('open.big');
      k = Math.min(1, MAX_EDGE / Math.max(size.w, size.h));
      return root.createImageBitmap(file, {
        imageOrientation: 'from-image',
        resizeWidth: Math.max(1, Math.round(size.w * k)),
        resizeHeight: Math.max(1, Math.round(size.h * k)),
        resizeQuality: 'high'
      });
    }).then(function (bmp) {
      if (my !== openSeq) { bmp.close(); return false; }      // a newer file took over
      // the bitmap's own size: it is what the engine holds, what «100 %» means and what is saved
      if (!UI.state.openFrame('own', { base: bmp, width: bmp.width, height: bmp.height })) {
        bmp.close();
        throw refuse('open.type');
      }
      if (k < 1) UI.edge.note(UI.t('open.reduced', { w: bmp.width, h: bmp.height }));
      return true;
    }).catch(function (err) {
      if (my !== openSeq) return false;
      UI.stage.plate(null);                     // the previous frame stays
      if (!(err && err.copy)) console.error('[darkslide] the photo could not be opened', err);
      UI.edge.fail(UI.t(err && err.copy ? err.copy : 'open.type'));
      badOpen = true;
      return false;
    }).then(function (ok) {
      if (url) root.URL.revokeObjectURL(url);
      UI.emit('busy', { on: false, why: 'open' });
      return ok;
    });
  }

  // ---------------------------------------------------------------------------
  // The drop on the page
  // ---------------------------------------------------------------------------

  function hasFiles(e) {
    var t = e.dataTransfer && e.dataTransfer.types;
    if (!t) return false;
    for (var i = 0; i < t.length; i++) if (t[i] === 'Files') return true;
    return false;
  }

  function overlay(on) { doc.getElementById('drop').classList.toggle('is-on', on); }

  function initDrop() {
    var el = doc.getElementById('drop');
    el.appendChild(doc.createElement('span')).textContent = UI.t('stage.drop');
    root.addEventListener('dragenter', function (e) {
      if (!hasFiles(e)) return;
      e.preventDefault();
      drags++;
      overlay(true);
    });
    root.addEventListener('dragover', function (e) {
      if (!hasFiles(e)) return;
      e.preventDefault();                        // without this the browser would open the file itself
      e.dataTransfer.dropEffect = 'copy';
    });
    root.addEventListener('dragleave', function (e) {
      if (!hasFiles(e)) return;
      drags = Math.max(0, drags - 1);
      if (!drags) overlay(false);
    });
    root.addEventListener('drop', function (e) {
      if (!hasFiles(e)) return;
      e.preventDefault();
      drags = 0;
      overlay(false);
      var f = e.dataTransfer.files && e.dataTransfer.files[0];
      if (f) open(f);
    });
  }

  // ---------------------------------------------------------------------------

  var IO = UI.io = {
    available: true,
    nohost: false,
    state: 'idle',
    last: null,                                 // outside the host: what the last <a download> carried

    init: function () {
      btn = doc.getElementById('btn-save');
      text = btn.querySelector('.plate-t');
      bar = btn.querySelector('.plate').appendChild(doc.createElement('span'));
      bar.className = 'plate-bar';
      setState('idle');
      // UI.press taps only on this: down on the plate, under 8 px of travel, no other pointer
      UI.press(btn, { tap: tapped });

      // The page host (a Claude artifact) lets no page start a download and saves files itself, through its
      // "downloads". From a local server there is no root.claude: this does nothing, the file leaves through <a download>.
      host = !!(root.claude && typeof root.claude.use === 'function');
      if (host) {
        try { dl = Promise.resolve(root.claude.use('downloads')).catch(function () { return null; }); }
        catch (e) { dl = Promise.resolve(null); }
        // an answer «no» before any tap hides the plate without a word; one that comes during a save is
        // said by that save
        dl.then(function (ns) { if (!ns && !run && IO.available) noHost(false); });
      }

      var input = doc.getElementById('file-open');
      input.addEventListener('change', function () {
        var f = input.files && input.files[0];
        input.value = '';                        // the same file may be chosen again
        if (f) open(f);
      });
      initDrop();

      // opening another frame stops a running print first; a packed file is already that picture
      UI.on('frame', function () {
        if (run && IO.state === 'print') stop(false);
        // «Файл не открылся» would now stand under a picture that did open
        if (badOpen) { badOpen = false; UI.edge.clear(true); }
      });
    },

    save: function () {
      if (UI.pointers && UI.pointers.n > 0) return;      // a held cell or place must not reach the file
      tapped();
    },
    cancel: function () { stop(false); },
    open: open
  };
})(typeof window !== 'undefined' ? window : this);
