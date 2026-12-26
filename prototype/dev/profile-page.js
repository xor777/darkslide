/*
 * Darkslide — dev/profile-page.js: the part of dev/profile-test.js that runs in the page index.html#model=profile.
 *
 * One expression, evaluated once in the loaded page. It leaves window.profileCheck there: a function for each check. Each
 * answers with JSON text; what the numbers are held against stands in dev/profile-test.js.
 */
(function () {
  'use strict';

  var FilmLab = window.FilmLab, S = FilmLab.spectral, GREY = [0.18, 0.18, 0.18];
  var PLAIN = { exposure: 0, temp: 0, tint: 0, push: 0, print: 0, grade: 0, chroma: 0, grain: 0, grainSize: 1, halation: 0, halationRadius: 1, bloom: 0, vignette: 0 };

  function canvasOf(w, h) {
    var c = document.createElement('canvas');
    c.width = w;
    c.height = h;
    return c;
  }
  function start(w, h, options) {
    var canvas = canvasOf(w, h), engine = FilmLab.createEngine(canvas, options);
    return { canvas: canvas, engine: engine, gl: canvas.getContext('webgl2') };
  }
  function scene(id) { return FilmLab.scenes.filter(function (s) { return s.id === id; })[0]; }
  function lookOf(id, paper) {
    var film = FilmLab.filmById(id);
    return { film: film, paper: FilmLab.paperById(paper || film.paper) };
  }
  // the records of the catalogue that carry the names of two profiles
  function lookOfProfiles(film, paper) {
    return {
      film: FilmLab.films.filter(function (f) { return f.profile === film; })[0],
      paper: paper ? FilmLab.papers.filter(function (p) { return p.profile === paper; })[0] : null
    };
  }
  function use(engine, look, params) {
    engine.setLook(look);
    engine.setParams(PLAIN);
    engine.setParams(params || look.film.defaults);
  }
  // a frame of the canvas, top row first; the canvas keeps none, so it is drawn and read in one task
  function screen(on) {
    var w = on.canvas.width, h = on.canvas.height, up = new Uint8Array(w * h * 4), px = new Uint8Array(w * h * 4);
    on.engine.render();
    on.gl.bindFramebuffer(on.gl.FRAMEBUFFER, null);
    on.gl.readPixels(0, 0, w, h, on.gl.RGBA, on.gl.UNSIGNED_BYTE, up);
    for (var y = 0; y < h; y++) px.set(up.subarray((h - 1 - y) * w * 4, (h - y) * w * 4), y * w * 4);
    return px;
  }
  function exported(engine, edge) {
    var c = engine.exportCanvas(edge);
    return c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
  }
  // how far two pictures are apart, in codes
  function apart(a, b) {
    var sum = 0, most = 0, differ = 0, n = 0;
    if (a.length !== b.length) return { mean: -1, most: -1, differ: -1 };
    for (var i = 0; i < a.length; i++) {
      if (i % 4 === 3) continue;
      var d = Math.abs(a[i] - b[i]);
      n++; sum += d;
      if (d) differ++;
      if (d > most) most = d;
    }
    return { mean: sum / n, most: most, differ: differ / n };
  }
  function errors(on) { return on.gl.getError(); }

  /*
   * The light a texture returns for each of the 256 codes of sRGB. A GPU may decode them coarsely: one that was measured keeps
   * steps of 1/4095, and its code 1 comes back a fifth too dark. Pictures of today's cameras do not suffer from that, a check
   * of colours against numbers does.
   */
  function decoded() {
    var gl = canvasOf(1, 1).getContext('webgl2'), P = gl.createProgram(), codes = new Uint8Array(1024), bits = new Uint32Array(1024), i;
    function shader(kind, text) {
      var s = gl.createShader(kind);
      gl.shaderSource(s, '#version 300 es\nprecision highp float;\nprecision highp int;\n' + text);
      gl.compileShader(s);
      gl.attachShader(P, s);
    }
    function texture(unit) {
      var t = gl.createTexture();
      gl.activeTexture(gl.TEXTURE0 + unit);
      gl.bindTexture(gl.TEXTURE_2D, t);
      return t;
    }
    shader(gl.VERTEX_SHADER, 'void main() { vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)); gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0); }');
    shader(gl.FRAGMENT_SHADER, 'uniform highp sampler2D t; out highp uvec4 o; void main() { o = uvec4(floatBitsToUint(texelFetch(t, ivec2(gl_FragCoord.xy), 0))); }');
    gl.linkProgram(P);
    gl.useProgram(P);
    for (i = 0; i < 256; i++) codes.set([i, i, i, 255], i * 4);
    var target = texture(1), fbo = gl.createFramebuffer();
    gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA32UI, 256, 1);
    texture(0);
    gl.texStorage2D(gl.TEXTURE_2D, 1, gl.SRGB8_ALPHA8, 256, 1);
    gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, 256, 1, gl.RGBA, gl.UNSIGNED_BYTE, codes);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, target, 0);
    gl.viewport(0, 0, 256, 1);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
    gl.readPixels(0, 0, 256, 1, gl.RGBA_INTEGER, gl.UNSIGNED_INT, bits);
    var out = Array.from(new Float32Array(bits.buffer)).filter(function (v, n) { return n % 4 === 0; });
    if (gl.getError() || !(out[255] > 0.99)) throw new Error('the decoding of sRGB could not be measured');
    gl.getExtension('WEBGL_lose_context').loseContext();
    return out;
  }
  var LIGHT = decoded();
  // the code whose light is nearest to v; below: the last one that does not exceed it
  function codeOf(v, below) {
    var n = 0;
    while (n < 255 && LIGHT[n + 1] <= v) n++;
    return !below && n < 255 && LIGHT[n + 1] - v < v - LIGHT[n] ? n + 1 : n;
  }

  /*
   * A picture of plain cells, 16 x 16 px each and 16 to a row, whose light is given as numbers. Eight bits are not enough
   * for that, so the light is split: the base holds the nearest code below, the layer of light sources the rest, with a
   * gain so small that its 256 steps lie between two codes of the base. Light of up to 5 times white is wanted, so the picture
   * holds an eighth of it, and an exposure of STOPS brings it back. held: the light that really arrives.
   */
  var CELL = 16, GAIN = 0.0095, STOPS = 3;
  function sheet(colours) {
    var rows = Math.ceil(colours.length / 16), w = 16 * CELL, h = rows * CELL;
    var base = canvasOf(w, h), rest = canvasOf(w, h), a = new ImageData(w, h), b = new ImageData(w, h), held = [];
    a.data.fill(255);
    b.data.fill(255);
    colours.forEach(function (rgb, n) {
      var codes = rgb.map(function (v) {
        // the engine takes a black of the base for a little light, 1e-6: see undoDisplay
        var part = v / 8, low = codeOf(part, true), least = Math.max(LIGHT[low], 1e-6), more = codeOf(Math.max(part - least, 0) / GAIN);
        return [low, more, 8 * (least + LIGHT[more] * GAIN)];
      });
      held.push(codes.map(function (c) { return c[2]; }));
      for (var y = 0; y < CELL; y++) for (var x = 0; x < CELL; x++) {
        var o = (((n >> 4) * CELL + y) * w + (n % 16) * CELL + x) * 4;
        for (var c = 0; c < 3; c++) { a.data[o + c] = codes[c][0]; b.data[o + c] = codes[c][1]; }
      }
    });
    base.getContext('2d').putImageData(a, 0, 0);
    rest.getContext('2d').putImageData(b, 0, 0);
    return { source: { base: base, emissive: rest, emissiveGain: GAIN, expand: 0, undoContrast: 1 }, held: held, edge: Math.max(w, h) };
  }
  // the cells of a developed sheet: one pixel of each, and the mean of all
  function cells(px, count) {
    var one = [], mean = [];
    for (var n = 0; n < count; n++) {
      var sum = [0, 0, 0], x0 = (n % 16) * CELL, y0 = (n >> 4) * CELL;
      for (var y = 0; y < CELL; y++) for (var x = 0; x < CELL; x++) for (var c = 0; c < 3; c++) sum[c] += px[((y0 + y) * 16 * CELL + x0 + x) * 4 + c];
      for (c = 0; c < 3; c++) {
        one.push(px[((y0 + 8) * 16 * CELL + x0 + 8) * 4 + c]);
        mean.push(Math.round(sum[c] / CELL / CELL * 1000) / 1000);
      }
    }
    return { one: one, mean: mean };
  }

  window.profileCheck = {
    /*
     * The given colours through the shader for each look { film, paper } (names of profiles), with the engine's options and
     * parameters: codes of one pixel without dither, the mean of 256 pixels with it (finer than a code), and what the
     * chain of tables in JavaScript answers for the light that really arrives.
     */
    colours: function (colours, looks, options, params) {
      var s = sheet(colours), plain = start(16, 16, Object.assign({ dither: false }, options)), fine = start(16, 16, options), p = Object.assign({}, PLAIN, params);
      p.exposure = STOPS;
      plain.engine.setSource(s.source);
      fine.engine.setSource(s.source);
      var out = looks.map(function (l) {
        var look = lookOfProfiles(l.film, l.paper), chain = S.look({ film: l.film, paper: l.paper, reference: !!options.reference }).tables(p);
        use(plain.engine, look, p);
        use(fine.engine, look, p);
        return {
          one: cells(exported(plain.engine, s.edge), colours.length).one, mean: cells(exported(fine.engine, s.edge), colours.length).mean,
          chain: [].concat.apply([], s.held.map(function (E) { return chain(E).map(function (v) { return Math.round(255 * S.encode(Math.min(Math.max(v, 0), 1)) * 1000) / 1000; }); }))
        };
      });
      var off = 0;
      s.held.forEach(function (h, n) { h.forEach(function (v, c) { off = Math.max(off, Math.abs(v - colours[n][c]) / Math.max(colours[n][c], 0.002)); }); });
      var answer = { looks: out, light: off, error: errors(plain) || errors(fine), filter: plain.engine.info().tables.filter };
      plain.engine.dispose();
      fine.engine.dispose();
      return JSON.stringify(answer);
    },

    // Mid grey on every pair of film and medium at the ends of push and saturation: the mean over 256 px, and one pixel
    grey: function () {
      var s = sheet([GREY]), fine = start(16, 16), plain = start(16, 16, { dither: false }), rows = [];
      fine.engine.setSource(s.source);
      plain.engine.setSource(s.source);
      FilmLab.films.forEach(function (film) {
        if (film.model !== 'profile') return;
        (film.papers.length ? film.papers : [null]).forEach(function (paper) {
          [-2, -1, 0, 1, 2].forEach(function (push) { [-1, 0, 1].forEach(function (chroma) {
            var p = Object.assign({}, PLAIN, { exposure: STOPS, push: push, chroma: chroma }), look = { film: film, paper: FilmLab.paperById(paper) };
            use(fine.engine, look, p);
            use(plain.engine, look, p);
            rows.push([film.id + '/' + paper + ' push ' + push + ' saturation ' + chroma * 100, cells(exported(fine.engine, s.edge), 1).mean, cells(exported(plain.engine, s.edge), 1).one]);
          }); });
        });
      });
      var answer = { rows: rows, error: errors(fine) || errors(plain) };
      fine.engine.dispose();
      plain.engine.dispose();
      return JSON.stringify(answer);
    },

    /*
     * The canvas and an export of the same size, without dither: that one is tied to the pixels of its target. The size is
     * the scene's own: larger than a tile of an export, so the seams between tiles are looked at too.
     */
    sizes: function (films) {
      var out = {};
      FilmLab.scenes.forEach(function (s) {
        var on = start(s.width, s.height, { dither: false });
        on.engine.setSource(s.render());
        films.forEach(function (id) {
          use(on.engine, lookOf(id));
          on.engine.setStrength(0.8);
          out[s.id + ' ' + s.width + ' x ' + s.height + ' ' + id] = apart(screen(on), exported(on.engine, Math.max(s.width, s.height)));
        });
        out.error = out.error || errors(on);
        on.engine.dispose();
      });
      return JSON.stringify(out);
    },

    /*
     * An export in tiles goes on over many turns of the page while the canvas shows other films, more of them than tables are
     * kept: against the same export with nothing in between.
     */
    meanwhile: async function (films) {
      var out = {}, on = start(300, 400), others = FilmLab.films.filter(function (f) { return f.model === 'profile'; });
      on.engine.setSource(scene('night').render());
      for (var i = 0; i < films.length; i++) {
        use(on.engine, lookOf(films[i]));
        var alone = on.engine.exportCanvas(3000), size = [alone.width, alone.height], turns = 0;
        var job = on.engine.exportAsync({ maxEdge: 3000, onProgress: function () {
          for (var n = 0; n < 6; n++) {
            var film = others[turns % others.length];
            use(on.engine, { film: film, paper: FilmLab.paperById(film.papers[turns % (film.papers.length || 1)] || null) }, Object.assign({}, film.defaults, { push: turns % 40 / 10 - 2 }));
            on.engine.render();
            turns++;
          }
        } });
        var file = await job;
        out[films[i]] = Object.assign(apart(alone.getContext('2d').getImageData(0, 0, size[0], size[1]).data, file.getContext('2d').getImageData(0, 0, size[0], size[1]).data), { turns: turns, used: on.engine.info().tables.used });
      }
      out.error = errors(on);
      on.engine.dispose();
      return JSON.stringify(out);
    },

    // The switch of js/profiles.js thrown after the first tile of an export, both ways: the file ends in the model it began with
    switched: async function (films) {
      var out = {}, on = start(300, 400);
      on.engine.setSource(scene('night').render());
      for (var i = 0; i < films.length; i++) for (var from = 1; from >= 0; from--) {
        FilmLab.useProfiles(!!from);
        use(on.engine, lookOf(films[i]));
        var alone = exported(on.engine, 2600), tiles = 0;
        var file = await on.engine.exportAsync({ maxEdge: 2600, onProgress: function () { if (tiles++ === 0) FilmLab.useProfiles(!from); } });
        var other = exported(on.engine, 2600);
        out[films[i] + (from ? ', switched off' : ', switched on')] = Object.assign(apart(alone, file.getContext('2d').getImageData(0, 0, file.width, file.height).data), { tiles: tiles, other: apart(alone, other).mean });
      }
      FilmLab.useProfiles(true);
      out.error = errors(on);
      on.engine.dispose();
      return JSON.stringify(out);
    },

    // A film's thumbnail as the page keeps it (js/thumbs.js), with the switch off and on again: bytes that changed
    kept: function (id) {
      var c = canvasOf(192, 192), thumbs = FilmLab.ui.thumbs, shots;
      document.body.appendChild(c);
      thumbs.want(c, { film: id });
      shots = [true, false, true].map(function (on) {
        FilmLab.useProfiles(on);
        thumbs.flush();
        return c.getContext('2d').getImageData(0, 0, 192, 192).data;
      });
      c.remove();
      return JSON.stringify({ off: apart(shots[0], shots[1]), again: apart(shots[0], shots[2]) });
    },

    // What the engine makes of its filter when the read-back of the measurement leaves nothing behind
    blind: function () {
      var gl2 = WebGL2RenderingContext.prototype, read = gl2.readPixels, on = start(30, 40);
      gl2.readPixels = function () { if (arguments[4] !== this.RGBA_INTEGER) return read.apply(this, arguments); };
      try {
        on.engine.setSource(scene('night').render());
        use(on.engine, lookOf('portra400'));
        on.engine.render();
      } finally { gl2.readPixels = read; }
      var filter = on.engine.info().tables.filter;
      on.engine.dispose();
      return JSON.stringify(filter);
    },

    // A film chosen after a photo was loaded, and a photo loaded after a film was chosen, against an engine that saw nothing else
    order: function () {
      var a = scene('golden').render(), b = scene('target').render(), out = {};
      ['portra400', 'provia100f', 'cs800t'].forEach(function (id) {
        var one = start(480, 600), two = start(480, 600);
        one.engine.setSource(a);
        use(one.engine, lookOf('trix400'));
        screen(one);
        use(one.engine, lookOf('gold200'));
        screen(one);
        one.engine.setSource(b);                     // leaves premultiplying on for whatever is uploaded next
        use(one.engine, lookOf(id));
        two.engine.setSource(b);
        use(two.engine, lookOf(id));
        out[id] = apart(screen(one), screen(two));
        out.error = out.error || errors(one) || errors(two);
        one.engine.dispose();
        two.engine.dispose();
      });
      return JSON.stringify(out);
    },

    // The forced 8-bit glow against half floats
    glow: function (films) {
      var out = {};
      FilmLab.scenes.forEach(function (s) {
        var wide = s.width > s.height, w = wide ? 900 : 600, h = Math.round(w * s.height / s.width), source = s.render();
        var half = start(w, h, { dither: false }), eight = start(w, h, { dither: false, glowFormat: 'rgba8' });
        half.engine.setSource(source);
        eight.engine.setSource(source);
        films.forEach(function (id) {
          var p = Object.assign({}, FilmLab.filmById(id).defaults, { grain: 0, exposure: 0.5, temp: 0.2 });
          use(half.engine, lookOf(id), p);
          use(eight.engine, lookOf(id), p);
          out[s.id + ' ' + id] = apart(screen(half), screen(eight));
        });
        out.error = out.error || errors(half) || errors(eight);
        out.format = eight.engine.info().glowTargets;
        half.engine.dispose();
        eight.engine.dispose();
      });
      return JSON.stringify(out);
    },

    /*
     * Five looks beside each other in one test strip, each drawn whole by one engine and cut to its band, against engines
     * that draw one look only; then the same five as thumbnails on one sheet against thumbnails drawn alone.
     */
    five: function (films) {
      var source = scene('night').render(), on = start(600, 800), out = {}, w = 600, h = 800, png = canvasOf(w, h), picture = new ImageData(w, h);
      on.engine.setSource(source);
      films.forEach(function (id, n) {
        use(on.engine, lookOf(id));
        var px = screen(on), alone = start(w, h);
        alone.engine.setSource(source);
        use(alone.engine, lookOf(id));
        out['band ' + id] = apart(px, screen(alone));
        out.error = out.error || errors(alone);
        alone.engine.dispose();
        for (var y = 0; y < h; y++) for (var x = n * w / 5; x < (n + 1) * w / 5 - 1; x++) for (var c = 0; c < 4; c++) picture.data[(y * w + x) * 4 + c] = px[(y * w + x) * 4 + c];
      });
      var list = films.map(function (id) { return Object.assign(lookOf(id), { params: { exposure: 0.3 } }); });
      on.engine.renderThumbs(list, { size: 192 }).forEach(function (image, n) {
        out['thumb ' + films[n]] = apart(image.data, on.engine.renderThumb(Object.assign({ size: 192 }, list[n])).data);
      });
      out.error = out.error || errors(on);
      on.engine.dispose();
      png.getContext('2d').putImageData(picture, 0, 0);
      out.png = png.toDataURL('image/png');
      return JSON.stringify(out);
    },

    // The remaining draw paths of one film: histogram, compare, strength, thumbnail, each against the export
    paths: function (films) {
      var source = scene('golden').render(), out = {};
      films.forEach(function (id) {
        var on = start(810, 540, { dither: false }), look = lookOf(id), plain = Object.assign({}, look.film.defaults, { grain: 0 });
        on.engine.setSource(source);
        use(on.engine, look, plain);
        var h = on.engine.readHistogram(), px = exported(on.engine, 256), bins = { r: new Uint32Array(64), g: new Uint32Array(64), b: new Uint32Array(64) }, off = 0;
        for (var i = 0; i < px.length; i += 4) { bins.r[px[i] >> 2]++; bins.g[px[i + 1] >> 2]++; bins.b[px[i + 2] >> 2]++; }
        ['r', 'g', 'b'].forEach(function (c) { for (var k = 0; k < 64; k++) off += Math.abs(h[c][k] - bins[c][k]); });
        out[id + ' histogram'] = { mean: off, most: off, differ: off };

        var whole = screen(on), hand = Object.assign({}, look.film, { model: 'hand' });
        on.engine.setCompare(1);
        var original = screen(on);
        on.engine.setLook({ film: hand, paper: look.paper });
        out[id + ' compare'] = apart(original, screen(on));
        on.engine.setLook(look);
        on.engine.setCompare(0);
        on.engine.setStrength(0.5);
        var half = screen(on), between = new Uint8Array(whole.length);
        for (i = 0; i < whole.length; i++) between[i] = Math.round((whole[i] + original[i]) / 2);
        out[id + ' strength'] = apart(half, between);
        on.engine.setStrength(1);

        // a square picture without glow: a thumbnail of it is the whole of it
        var square = canvasOf(700, 700);
        square.getContext('2d').drawImage(source.base, 0, 0, 700, 700);
        on.engine.setSource({ base: square });
        use(on.engine, look, Object.assign({}, plain, { halation: 0, bloom: 0 }));
        out[id + ' thumbnail'] = apart(on.engine.renderThumb({ size: 192, params: { halation: 0, bloom: 0 } }).data, exported(on.engine, 192));
        out.error = out.error || errors(on);
        on.engine.dispose();
      });
      return JSON.stringify(out);
    },

    // The context is taken away and given back: the same picture, tables uploaded again from memory, and an export on the way fails
    loss: async function () {
      var out = {}, looks = ['portra400', 'provia100f', 'trix400'];
      for (var i = 0; i < looks.length; i++) {
        var on = start(600, 750), kinds = [], back;
        on.engine.setSource(scene('target').render());
        use(on.engine, lookOf(looks[i]));
        var before = screen(on), first = on.engine.info().tables, lose = on.gl.getExtension('WEBGL_lose_context');
        var failed = on.engine.exportAsync({ maxEdge: 1400 }).then(function () { return 'no error'; }, function (e) { return e.message; });
        back = new Promise(function (done) { on.engine.onChange = function (kind) { kinds.push(kind); if (kind !== 'lost') done(); }; });
        lose.loseContext();
        await new Promise(function (done) { setTimeout(done, 50); });
        on.engine.render();                          // draws nothing and does not fail
        lose.restoreContext();
        await back;
        out[looks[i]] = Object.assign(apart(before, screen(on)), { kinds: kinds, before: first, after: on.engine.info().tables, exported: await failed });
        out.error = out.error || errors(on);
        on.engine.dispose();
      }
      return JSON.stringify(out);
    },

    // Textures that are alive after many looks, counted at the calls that make and delete them
    textures: function (changes) {
      // counted from before the engine is there: it makes a texture at its start
      var gl2 = WebGL2RenderingContext.prototype, made = gl2.createTexture, gone = gl2.deleteTexture, alive = 0, counts = [], films = [], seed = 7;
      gl2.createTexture = function () { alive++; return made.call(this); };
      gl2.deleteTexture = function (t) { if (t) alive--; gone.call(this, t); };
      var on = start(120, 160);
      function random(n) { seed = Math.imul(seed, 1664525) + 1013904223 | 0; return (seed >>> 8) % n; }
      on.engine.setSource(scene('night').render());
      FilmLab.films.forEach(function (f) { if (f.model === 'profile') films.push(f); });
      for (var i = 1; i <= changes; i++) {
        var film = films[random(films.length)], paper = film.papers.length ? film.papers[random(film.papers.length)] : null;
        use(on.engine, { film: film, paper: FilmLab.paperById(paper) }, Object.assign({}, film.defaults, { push: random(41) / 10 - 2, chroma: random(21) / 10 - 1 }));
        on.engine.render();
        if (i % 50 === 0) counts.push({ changes: i, alive: alive, tables: on.engine.info().tables });
      }
      on.engine.setLook(lookOf('trix400'));
      on.engine.render();
      var hand = on.engine.info().tables, error = errors(on);
      on.engine.dispose();
      gl2.createTexture = made;
      gl2.deleteTexture = gone;
      return JSON.stringify({ counts: counts, hand: hand, disposed: alive, error: error });
    },

    // Strength of the grain on plain grey by cells per pixel, over the strength asked for: it must not depend on them
    grain: function (films) {
      var grey = canvasOf(1024, 1024), out = {};
      grey.getContext('2d').fillStyle = 'rgb(118,118,118)';
      grey.getContext('2d').fillRect(0, 0, 1024, 1024);
      films.forEach(function (id) {
        var on = start(16, 16, { dither: false }), look = lookOf(id), rows = [];
        on.engine.setSource({ base: grey, expand: 0, undoContrast: 1 });
        [1, 0.7, 0.5, 0.37].forEach(function (cells) {
          // 1024 px along the edge and 2200 / size cells
          var size = 2200 / (1024 * cells) / look.film.grain.size, p = { grain: 1, grainSize: size };
          use(on.engine, look, p);
          var px = exported(on.engine, 1024), sum = 0, square = 0, n = px.length / 4;
          for (var i = 1; i < px.length; i += 4) { sum += px[i]; square += px[i] * px[i]; }
          rows.push([cells, Math.sqrt(square / n - sum / n * sum / n), sum / n]);
        });
        out[id] = rows;
        out.error = out.error || errors(on);
        on.engine.dispose();
      });
      return JSON.stringify(out);
    },

    /*
     * Glow and grain against the same arithmetic in JavaScript. How strong they are shows in no other check: canvas,
     * export, strip and thumbnail agree with each other at any strength. Answers [name, codes of the shader, codes of the
     * model] for each colour.
     *   glow     two colours in turn, pixel by pixel, in a picture as large as the first glow target. Blurred they are one
     *            light everywhere, while the pixels under it differ. Half floats blur the exposures of the layers, so the
     *            glow is the mean of both exposures; 8-bit targets blur light, so there it is the exposure of the mean.
     *            Means over each kind of pixel
     *   grain    plain grey in a picture that is not square, some pixels: the noise is known to the byte. The second
     *            setting moves the camera too
     */
    stages: function (films) {
      var out = { glow: [], grain: [], error: 0 }, N = 512, A = [214, 96, 40], B = [22, 60, 150], i;
      var two = canvasOf(N, N), image = new ImageData(N, N);
      function kindOf(i) { return (i + (i / N | 0)) % 2; }
      for (i = 0; i < N * N; i++) image.data.set((kindOf(i) ? B : A).concat(255), i * 4);
      two.getContext('2d').putImageData(image, 0, 0);
      function code(v) { return 255 * S.encode(Math.min(Math.max(v, 0), 1)); }
      function names(look) { return { film: look.film.profile, paper: look.film.type === 'slide' ? null : look.paper.profile }; }
      function logs(e) { return e.map(function (v) { return Math.log10(v + S.TINY); }); }
      function lightOf(codes) { return codes.map(function (v) { return LIGHT[v]; }); }
      function between(a, b) { return a.map(function (v, c) { return (v + b[c]) / 2; }); }

      [{}, { glowFormat: 'rgba8' }].forEach(function (options) {
        var on = start(16, 16, Object.assign({ dither: false }, options)), lights = [A, B].map(lightOf);
        on.engine.setSource({ base: two, expand: 0, undoContrast: 1 });
        films.forEach(function (id) {
          [{ halation: 1 }, { halation: 0.1 }, { bloom: 1 }, { halation: 0.7, bloom: 0.6, exposure: 1, temp: 0.4, tint: -0.3 }].forEach(function (wanted) {
            var p = Object.assign({}, PLAIN, wanted), look = lookOf(id), chain = S.look(names(look)).tables({}), expose = S.exposure(S.pack().films[look.film.profile]);
            function layers(light) { return expose(FilmLab.model.camera(light, p, 0)); }
            use(on.engine, look, p);
            var px = exported(on.engine, N), sums = [[0, 0, 0], [0, 0, 0]];
            for (var i = 0; i < N * N; i++) for (var c = 0; c < 3; c++) sums[kindOf(i)][c] += px[i * 4 + c];
            var hal = S.halation(look.film.antihalation, p.halation, look.film.defaults.halation || 0), bloom = 0.35 * p.bloom;
            var glow = options.glowFormat ? layers(between(lights[0], lights[1])) : between(layers(lights[0]), layers(lights[1]));
            lights.forEach(function (light, kind) {
              var raw = layers(light).map(function (v, c) { return ((1 - bloom) * v + bloom * glow[c] + hal[c] * glow[c]) / (1 + hal[c]); });
              out.glow.push([id + ' ' + JSON.stringify(Object.assign({}, wanted, options)), sums[kind].map(function (v) { return v / (N * N / 2); }), chain.trace(logs(raw)).out.map(code)]);
            });
          });
        });
        out.error = out.error || errors(on);
        on.engine.dispose();
      });

      // one octave: the nine lattice points around a place with the weights of a quadratic B-spline, over their exact deviation
      var bytes = FilmLab.model.noiseBytes(), W = 512, H = 384, grey = canvasOf(W, H);
      function octave(x, y) {
        var cx = Math.floor(x + 0.5), cy = Math.floor(y + 0.5), sum = [0, 0, 0], squares = 0;
        function weights(d) { return [0.5 * (0.5 - d) * (0.5 - d), 0.75 - d * d, 0.5 * (0.5 + d) * (0.5 + d)]; }
        var a = weights(x - cx), b = weights(y - cy);
        for (var j = 0; j < 3; j++) for (var i = 0; i < 3; i++) {
          var w = a[i] * b[j], o = ((cy + j - 1 & 511) * 512 + (cx + i - 1 & 511)) * 4;
          squares += w * w;
          for (var c = 0; c < 3; c++) sum[c] += w * (bytes[o + c] / 255 - 0.5);
        }
        return sum.map(function (v) { return v / Math.sqrt(squares * 65535 / 65025 / 12); });
      }
      grey.getContext('2d').fillStyle = 'rgb(118,118,118)';
      grey.getContext('2d').fillRect(0, 0, W, H);
      var on = start(16, 16, { dither: false });
      on.engine.setSource({ base: grey, expand: 0, undoContrast: 1 });
      films.forEach(function (id) {
        [{ grain: 0.6, grainSize: 1 }, { grain: 1, grainSize: 6, push: 1.5, chroma: 0.5, exposure: 0.4, temp: 0.3, vignette: 0.6 }].forEach(function (wanted) {
          var p = Object.assign({}, PLAIN, wanted), look = lookOf(id), g = look.film.grain, run = S.look(names(look)).tables(p), plain = run.controls.develop, noise;
          // 2200 cells along the long edge at size 1, never finer than a pixel; grain finer than that averages out
          var full = 2200 / (g.size * p.grainSize), cells = Math.min(full, W), rms = 0.06 * p.grain * (1 + 0.35 * p.push) * Math.min(1, W / full);
          var norm = 1 / Math.sqrt((1 - g.chroma) * (1 - g.chroma) + g.chroma * g.chroma), expose = S.exposure(S.pack().films[look.film.profile]);
          run.controls.develop = function (x) { return plain(x).map(function (v, c) { return v + rms * Math.sqrt(Math.max(v, 0.02)) * noise[c]; }); };
          use(on.engine, look, p);
          var px = exported(on.engine, W);
          for (var k = 0; k < 60; k++) {
            var ix = k * 197 % W, iy = k * 331 % H, qx = (ix + 0.5) / W * cells, qy = (iy + 0.5) / W * cells, dx = ix + 0.5 - W / 2, dy = iy + 0.5 - H / 2;
            var one = octave(qx + 1.5, qy + 1.5), half = octave(2 * qx + 77, 2 * qy + 77);
            var n = one.map(function (v, c) { return (v + 0.6 * half[(c + 1) % 3]) / Math.sqrt(1.36); });
            noise = [norm * (n[1] + g.chroma * (n[0] - n[1])), n[1], norm * (n[1] + g.chroma * (n[2] - n[1]))];
            var light = FilmLab.model.camera(lightOf([118, 118, 118]), p, 4 * (dx * dx + dy * dy) / (W * W + H * H));
            out.grain.push([id + ' ' + JSON.stringify(wanted), [0, 1, 2].map(function (c) { return px[(iy * W + ix) * 4 + c]; }), run.trace(logs(expose(light))).out.map(code)]);
          }
        });
      });
      out.error = out.error || errors(on);
      on.engine.dispose();
      return JSON.stringify(out);
    },

    /*
     * Which blur feeds what. A lamp in the dark: the radius of the halation is a matter of the tight blur alone, so it must
     * move the halation and leave the veil of the bloom as it is. In half floats and in 8 bits.
     */
    blurs: function (films) {
      var lamp = canvasOf(512, 384), g = lamp.getContext('2d'), out = {};
      g.fillStyle = 'rgb(20,20,24)';
      g.fillRect(0, 0, 512, 384);
      g.fillStyle = 'rgb(255,240,220)';
      g.fillRect(230, 170, 40, 40);
      [undefined, 'rgba8'].forEach(function (format) {
        var on = start(16, 16, { dither: false, glowFormat: format });
        on.engine.setSource({ base: lamp, expand: 0, undoContrast: 1 });
        films.forEach(function (id) {
          function at(p) { use(on.engine, lookOf(id), p); return exported(on.engine, 512); }
          var plain = at({});
          out[id + (format ? ' 8-bit' : '')] = {
            halation: apart(at({ halation: 1, halationRadius: 1 }), at({ halation: 1, halationRadius: 3 })),
            bloom: apart(at({ bloom: 1, halationRadius: 1 }), at({ bloom: 1, halationRadius: 3 })), veil: apart(plain, at({ bloom: 1 })).mean
          };
        });
        out.error = out.error || errors(on);
        on.engine.dispose();
      });
      return JSON.stringify(out);
    },

    /*
     * Two films of one profile that differ in antihalation alone: apart without halation and with it. Drawn in turn on one
     * canvas, where the second finds the tables of the first in use, which are its own too.
     */
    twins: function (one, two) {
      var on = start(480, 640, { dither: false }), out = {};
      on.engine.setSource(scene('night').render());
      [0, 1].forEach(function (h) {
        var a = [one, two, one].map(function (id) { use(on.engine, lookOf(id), { halation: h }); return screen(on); });
        out[h ? 'halation' : 'plain'] = apart(a[0], a[1]);
        out.again = Math.max(out.again || 0, apart(a[0], a[2]).most);
        if (h) out.redder = a[0].reduce(function (sum, v, i) { return i % 4 ? sum : sum + v - a[1][i]; }, 0) / (a[0].length / 4);
      });
      out.error = errors(on);
      on.engine.dispose();
      return JSON.stringify(out);
    },

    /*
     * The dither over the seams of an export in tiles. On a plain picture a pixel is v + h rounded, v being one number for all
     * and h the noise of its place, the first word of pcg3d(x, y, 5). So every pixel leaves an interval for v: answers the
     * width of what they have in common, for each channel. It is negative when some pixel had other noise.
     */
    dither: function (films) {
      var W = 1400, H = 1100, c = canvasOf(W, H), out = {}, on = start(16, 16);
      c.getContext('2d').fillStyle = 'rgb(118,118,118)';
      c.getContext('2d').fillRect(0, 0, W, H);
      on.engine.setSource({ base: c, expand: 0, undoContrast: 1 });
      function noise(x, y) {
        var z = Math.imul(5, 1664525) + 1013904223 | 0;
        x = Math.imul(x, 1664525) + 1013904223 | 0; y = Math.imul(y, 1664525) + 1013904223 | 0;
        x = x + Math.imul(y, z) | 0; y = y + Math.imul(z, x) | 0; z = z + Math.imul(x, y) | 0;
        x ^= x >>> 16; y ^= y >>> 16; z ^= z >>> 16;
        return (x + Math.imul(y, z) >>> 8) / 16777216 - 0.5;
      }
      films.forEach(function (id) {
        use(on.engine, lookOf(id), {});
        var px = exported(on.engine, W), least = [-1e9, -1e9, -1e9], most = [1e9, 1e9, 1e9];
        for (var y = 0, o = 0; y < H; y++) for (var x = 0; x < W; x++, o += 4) {
          var h = noise(x, y);
          for (var k = 0; k < 3; k++) { least[k] = Math.max(least[k], px[o + k] - 0.5 - h); most[k] = Math.min(most[k], px[o + k] + 0.5 - h); }
        }
        out[id] = most.map(function (v, k) { return v - least[k]; });
      });
      out.error = errors(on);
      on.engine.dispose();
      return JSON.stringify(out);
    },

    /*
     * A picture for the eye: one scene with several films, each as the model by hand draws it and beside it as its profile
     * does, at the size of the board, so nothing is resampled. across: pairs in a row.
     */
    board: async function (id, films, across) {
      var WIDTH = 1600, EDGE = 20, GAP = 6, HEAD = 64, CAPTION = 46, s = scene(id), on = start(16, 16);
      var w = Math.floor((WIDTH - 2 * EDGE - (across - 1) * EDGE - across * GAP) / (2 * across)), h = Math.round(w * s.height / s.width);
      var rows = Math.ceil(films.length / across), c = canvasOf(WIDTH, HEAD + rows * (h + CAPTION) + EDGE), g = c.getContext('2d');
      await document.fonts.ready;
      on.engine.setSource(s.render());
      g.fillStyle = '#111111';
      g.fillRect(0, 0, c.width, c.height);
      g.textBaseline = 'middle';
      g.fillStyle = '#EDEDED';
      g.font = '500 24px "Golos Text", system-ui, sans-serif';
      g.fillText('Слева: сейчас, плёнка подобрана вручную.  Справа: по измеренному профилю.', EDGE, HEAD / 2);
      films.forEach(function (filmId, n) {
        var look = lookOf(filmId), x = EDGE + n % across * (2 * w + GAP + EDGE), y = HEAD + Math.floor(n / across) * (h + CAPTION);
        [Object.assign({}, look.film, { model: 'hand' }), look.film].forEach(function (film, k) {
          use(on.engine, { film: film, paper: look.paper });
          g.drawImage(on.engine.exportCanvas(Math.max(w, h)), x + k * (w + GAP), y, w, h);
        });
        g.fillStyle = '#BDBDBD';
        g.font = '500 19px "Golos Text", system-ui, sans-serif';
        g.fillText(look.film.name + (look.paper ? ' \u203A ' + look.paper.name : '') + (filmId === 'velvia50' ? ' (профиль Velvia 100)' : ''), x, y + h + 20);
      });
      var error = errors(on);
      on.engine.dispose();
      return JSON.stringify({ png: c.toDataURL('image/png'), cell: [w, h], error: error });
    },

    noise: async function () {
      var sum = await crypto.subtle.digest('SHA-256', FilmLab.model.noiseBytes());
      return JSON.stringify({ sha256: Array.from(new Uint8Array(sum), function (b) { return (b + 256).toString(16).slice(1); }).join(''), first: Array.from(FilmLab.model.noiseBytes().subarray(0, 12)) });
    },

    // What a look costs, in ms until its frame can be read: the median of some repeats, each in an engine of its own
    times: function () {
      var out = {}, source = scene('night').render();
      function median(list) { return Math.round(list.sort(function (a, b) { return a - b; })[list.length >> 1] * 100) / 100; }
      function frame(on) {
        var t = performance.now(), px = new Uint8Array(4);
        on.engine.render();
        on.gl.readPixels(0, 0, 1, 1, on.gl.RGBA, on.gl.UNSIGNED_BYTE, px);
        return performance.now() - t;
      }
      function note(name, ms) { (out[name] = out[name] || []).push(ms); }
      for (var n = 0; n < 7; n++) {
        var on = start(1200, 1600);
        on.engine.setSource(source);
        use(on.engine, lookOf('trix400'));
        frame(on);
        note('hand: the same frame again', (frame(on), frame(on)));
        use(on.engine, lookOf('hp5'));
        note('hand: another film', frame(on));
        use(on.engine, lookOf('portra400'));
        note('profile: the first film, programs compiled too', frame(on));
        note('profile: the same frame again', (frame(on), frame(on)));
        use(on.engine, lookOf('portra160'));
        note('profile: another film, the paper known', frame(on));
        use(on.engine, lookOf('portra160', 'crystal'));
        note('profile: another paper (33 nodes)', frame(on));
        use(on.engine, lookOf('v3_250d'));
        note('profile: another film on 2383 (49 nodes)', frame(on));
        use(on.engine, lookOf('provia100f'));
        note('profile: a slide', frame(on));
        use(on.engine, lookOf('portra400'));
        note('profile: back to the first film', frame(on));
        for (var k = 1; k <= 10; k++) {
          on.engine.setParams({ push: k / 10 + n / 100 });
          note('profile: a new push', frame(on));
        }
        for (k = 1; k <= 10; k++) {
          on.engine.setParams({ grade: k / 10 + n / 100 });
          note('profile: a new grade', frame(on));
        }
        for (k = 1; k <= 10; k++) {
          on.engine.setParams({ exposure: k / 10 });
          note('profile: a new exposure', frame(on));
        }
        on.engine.dispose();
      }
      Object.keys(out).forEach(function (name) { out[name] = median(out[name]); });
      return JSON.stringify(out);
    }
  };
  return 'ready';
})()
