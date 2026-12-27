/*
 * Darkslide — dev/readback.js: what the engine draws, as SHA-256 of the bytes that come back.
 *
 * Not a script of a page but one expression, evaluated in a loaded index.html by dev/profile-test.js (evalFile of
 * android/tools/drive.js). So it can look at any version of the mockup, one without this file too: it asks for nothing
 * but FilmLab.createEngine, FilmLab.scenes, FilmLab.films and FilmLab.paperById. Its answer is JSON:
 *
 *   { "<scene> <what> <film>[/<paper>]": "<sha256>", ... }
 *
 * what: screen (the canvas), worked (the canvas with every control moved, half a look and a trace of compare), export
 * (1300 px, two tiles), histogram, thumb; '8-bit' before it: the glow in 8-bit targets.
 *
 * And "<scene> painted base", "<scene> painted emissive": the scene itself, as a texture takes its two canvases. Chrome
 * does not paint a scene alike to the bit every time (dev/profile-test.js says how often and what follows), so two pages
 * can be held against each other only where these agree.
 */
(async function () {
  var FilmLab = window.FilmLab, out = {};
  var WORKED = { exposure: 0.7, temp: 0.3, tint: -0.2, push: 1, print: -0.3, grade: 0.4, chroma: 0.5, grain: 0.6, grainSize: 1.3,
    halation: 0.6, halationRadius: 1.4, bloom: 0.4, vignette: 0.5 };

  async function note(name, bytes) {
    var sum = await crypto.subtle.digest('SHA-256', bytes);
    out[name] = Array.from(new Uint8Array(sum), function (b) { return (b + 256).toString(16).slice(1); }).join('');
  }

  // a context of its own, so that the engine's is left as the engine keeps it
  var scratch = document.createElement('canvas').getContext('webgl2'), target = scratch.createFramebuffer();
  function painted(layer) {
    var tex = scratch.createTexture(), px = new Uint8Array(layer.width * layer.height * 4);
    scratch.bindTexture(scratch.TEXTURE_2D, tex);
    scratch.texImage2D(scratch.TEXTURE_2D, 0, scratch.RGBA8, scratch.RGBA, scratch.UNSIGNED_BYTE, layer);
    scratch.bindFramebuffer(scratch.FRAMEBUFFER, target);
    scratch.framebufferTexture2D(scratch.FRAMEBUFFER, scratch.COLOR_ATTACHMENT0, scratch.TEXTURE_2D, tex, 0);
    scratch.readPixels(0, 0, layer.width, layer.height, scratch.RGBA, scratch.UNSIGNED_BYTE, px);
    scratch.deleteTexture(tex);
    return px;
  }

  for (var s = 0; s < FilmLab.scenes.length; s++) for (var mode = 0; mode < 2; mode++) {
    var scene = FilmLab.scenes[s], before = scene.id + (mode ? ' 8-bit ' : ' '), canvas = document.createElement('canvas');
    canvas.width = scene.width > scene.height ? 640 : 480;
    canvas.height = Math.round(canvas.width * scene.height / scene.width);
    var engine = FilmLab.createEngine(canvas, { glowFormat: mode ? 'rgba8' : undefined }), gl = canvas.getContext('webgl2');
    var source = scene.render();
    engine.setSource(source);
    await note(before + 'painted base', painted(source.base));
    await note(before + 'painted emissive', painted(source.emissive));

    // the canvas keeps no frame: drawn and read in one task
    var screen = function () {
      var px = new Uint8Array(canvas.width * canvas.height * 4);
      engine.render();
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.readPixels(0, 0, canvas.width, canvas.height, gl.RGBA, gl.UNSIGNED_BYTE, px);
      return px;
    };

    for (var i = 0; i < FilmLab.films.length; i++) {
      var film = FilmLab.films[i], papers = film.papers && film.papers.length ? film.papers : [null];
      for (var k = 0; k < papers.length; k++) {
        if (mode && papers[k] !== film.paper) continue;
        engine.setLook({ film: film, paper: FilmLab.paperById(papers[k]) });
        engine.setParams(FilmLab.DEFAULT_PARAMS);
        engine.setParams(film.defaults);
        await note(before + 'screen ' + film.id + '/' + papers[k], screen());
      }
      engine.setLook({ film: film, paper: FilmLab.paperById(film.paper) });
      if (!mode) {
        var file = engine.exportCanvas(1300);
        await note(before + 'export ' + film.id, file.getContext('2d').getImageData(0, 0, file.width, file.height).data);
        var h = engine.readHistogram(), bins = new Uint32Array(256);
        ['l', 'r', 'g', 'b'].forEach(function (c, n) { bins.set(h[c], n * 64); });
        await note(before + 'histogram ' + film.id, bins);
      }
      engine.setParams(WORKED);
      engine.setStrength(0.7);
      engine.setCompare(0.2);
      await note(before + 'worked ' + film.id, screen());
      engine.setStrength(1);
      engine.setCompare(0);
    }
    engine.setParams(FilmLab.DEFAULT_PARAMS);
    var thumbs = engine.renderThumbs(FilmLab.films.map(function (f) { return { film: f, paper: FilmLab.paperById(f.paper) }; }), { size: 192 });
    for (i = 0; i < thumbs.length; i++) await note(before + 'thumb ' + FilmLab.films[i].id, thumbs[i].data);
    out.renderer = engine.info().renderer;
    engine.dispose();
    scene.release();
  }
  return JSON.stringify(out);
})()
