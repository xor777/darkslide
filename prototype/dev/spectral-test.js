/*
 * «Проявка» — dev/spectral-test.js: checks of film and paper from measured profiles (js/spectral.js, js/spectral-data.js).
 *
 *   node prototype/dev/spectral-test.js
 *   node prototype/dev/spectral-test.js --data <spektrafilm data> --colour <colour-tables.json>
 *                                          also runs the pack's generator twice; without the options it looks for the data
 *                                          under docs/design and, when they are not there, says so and goes on
 *
 * What the numbers are held against:
 *   dev/fixtures/port.json, port.f32   answers of a separate port of spektrafilm, stage by stage. The exact chain in its
 *                                      reference mode must repeat them.
 *   the exact chain                    the chain of tables, which is what a shader can do, must stay close to it.
 *
 * Prints PASS or FAIL for every check and a total; the exit code is 1 when a check fails.
 */
'use strict';

var crypto = require('crypto'), fs = require('fs'), os = require('os'), path = require('path');
var childProcess = require('child_process'), zlib = require('zlib');
var ROOT = path.join(__dirname, '..', '..'), FIXTURES = path.join(__dirname, 'fixtures');
require(path.join(ROOT, 'prototype/js/spectral-data.js'));
var S = require(path.join(ROOT, 'prototype/js/spectral.js')).spectral, P = S.pack();

// ---------------------------------------------------------------------------
// Harness
// ---------------------------------------------------------------------------

var passed = 0, failed = 0;
function ok(name, cond, detail) {
  if (cond) { passed++; console.log('PASS  ' + name + (detail ? '  ' + detail : '')); }
  else { failed++; console.log('FAIL  ' + name + (detail ? '  ' + detail : '')); }
}
function head(text) { console.log('\n' + text); }
function sha(bytes) { return crypto.createHash('sha256').update(bytes).digest('hex'); }
function code(v) { return 255 * S.encode(Math.max(v, 0)); }
function far(a, b) { return Math.max(Math.abs(a[0] - b[0]), Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])); }
function throws(fn) { try { fn(); return false; } catch (e) { return true; } }
var GREY = [S.GREY, S.GREY, S.GREY], GREY_CODE = code(S.GREY);

var films = Object.keys(P.films).map(function (k) { return P.films[k]; }), papers = Object.keys(P.papers);
var pairs = [];
films.forEach(function (f) { (f.positive ? [null] : papers).forEach(function (p) { pairs.push([f.name, p]); }); });
function named(film, paper) { return (film + '/' + (paper || 'view')).replace(/kodak_|fujifilm_/g, ''); }

// CIEDE2000 between two colours of linear sRGB, each clipped to what a screen shows
function lab(rgb) {
  var q = S.mul(S.TO_XYZ, rgb.map(function (v) { return Math.min(Math.max(v, 0), 1); })).map(function (v, i) {
    v /= S.D65[i];
    return v > 216 / 24389 ? Math.cbrt(v) : (24389 / 27 * v + 16) / 116;
  });
  return [116 * q[1] - 16, 500 * (q[0] - q[1]), 200 * (q[1] - q[2])];
}
function de00(x, y) {
  var rad = Math.PI / 180, mean = (Math.hypot(x[1], x[2]) + Math.hypot(y[1], y[2])) / 2, m7 = Math.pow(mean, 7), g = 1.5 - 0.5 * Math.sqrt(m7 / (m7 + 6103515625));
  var a1 = x[1] * g, a2 = y[1] * g, c1 = Math.hypot(a1, x[2]), c2 = Math.hypot(a2, y[2]);
  function hue(a, b) { return a || b ? (Math.atan2(b, a) / rad + 360) % 360 : 0; }
  var h1 = hue(a1, x[2]), h2 = hue(a2, y[2]), grey = c1 * c2 === 0, dh = grey ? 0 : h2 - h1;
  if (dh > 180) dh -= 360; else if (dh < -180) dh += 360;
  var h = grey ? h1 + h2 : Math.abs(h1 - h2) <= 180 ? (h1 + h2) / 2 : (h1 + h2 + (h1 + h2 < 360 ? 360 : -360)) / 2;
  var L = (x[0] + y[0]) / 2 - 50, C = (c1 + c2) / 2, C7 = Math.pow(C, 7);
  var T = 1 - 0.17 * Math.cos((h - 30) * rad) + 0.24 * Math.cos(2 * h * rad) + 0.32 * Math.cos((3 * h + 6) * rad) - 0.2 * Math.cos((4 * h - 63) * rad);
  var l = (y[0] - x[0]) / (1 + 0.015 * L * L / Math.sqrt(20 + L * L)), c = (c2 - c1) / (1 + 0.045 * C);
  var t = 2 * Math.sqrt(c1 * c2) * Math.sin(dh / 2 * rad) / (1 + 0.015 * C * T);
  var turn = -2 * Math.sqrt(C7 / (C7 + 6103515625)) * Math.sin(60 * Math.exp(-Math.pow((h - 275) / 25, 2)) * rad);
  return Math.sqrt(l * l + c * c + t * t + turn * c * t);
}

// ---------------------------------------------------------------------------
head('Numbers');
// ---------------------------------------------------------------------------
(function () {
  var bad = 0;
  for (var h = 0; h < 0x7C00; h++) {
    var v = S.fromHalf(h), next = h < 0x7BFF ? S.fromHalf(h + 1) : 0;
    if (S.toHalf(v) !== h || h && S.toHalf(-v) !== (h | 0x8000)) bad++;
    if (next && (S.toHalf(v + (next - v) * 0.4999) !== h || S.toHalf(v + (next - v) / 2) !== h + 1)) bad++;
  }
  ok('every half float comes back, and the nearest is taken', bad === 0, bad + ' wrong');
  ok('what does not fit a half float is an error', throws(function () { S.toHalf(65520); }) && throws(function () { S.toHalf(NaN); }));
  ok('erf at 0.5, 1, 2, 3', [[0.5, 0.5204998778130465], [1, 0.8427007929497149], [2, 0.9953222650189527], [3, 0.9999779095030014], [-1, -0.8427007929497149]]
    .every(function (r) { return Math.abs(S.erf(r[0]) - r[1]) < 1e-15; }));
  // published test pairs of the formula (Sharma, Wu, Dalal, 2005)
  ok('the colour difference meets its published examples', [
    [[50, 2.6772, -79.7751], [50, 0, -82.7485], 2.0425], [[50, 2.5, 0], [50, 0, -2.5], 4.3065], [[2.0776, 0.0795, -1.135], [0.9033, -0.0636, -0.5514], 0.9082],
    [[90.8027, -2.0831, 1.441], [91.1528, -1.6435, 0.0447], 1.4441], [[22.7233, 20.0904, -46.694], [23.0331, 14.973, -42.5619], 2.0373]
  ].every(function (r) { return Math.abs(de00(r[0], r[1]) - r[2]) < 1e-4; }));
})();

// ---------------------------------------------------------------------------
head('The pack');
// ---------------------------------------------------------------------------
var bin = fs.readFileSync(path.join(ROOT, 'android/film/src/main/assets/film/spectral.bin'));
ok('the app and the mockup hold the same bytes', sha(bin) === sha(Buffer.from(globalThis.FilmLab.spectralData, 'base64')), bin.length + ' bytes, sha256 ' + sha(bin).slice(0, 16));
ok('it names its author, source, licence and that it was changed', /Andrea Volpato/.test(P.header.about) && /github\.com\/andreavolpato\/spektrafilm/.test(P.header.about)
  && /CC BY-SA 4\.0/.test(P.header.about) && /Modified/.test(P.header.about));
ok('something else is not read as a pack', throws(function () { S.read(new Uint8Array(16)); }));

// ---------------------------------------------------------------------------
head('The exact chain against the port of spektrafilm: largest difference of any colour and layer');
// ---------------------------------------------------------------------------
var fixture = JSON.parse(fs.readFileSync(path.join(FIXTURES, 'port.json'), 'utf8'));
var data = fs.readFileSync(path.join(FIXTURES, fixture.data.file)), colours = fixture.colours;
ok('the fixture is the one its header describes', sha(data) === fixture.data.sha256 && fixture.shape[0] === fixture.looks.length && fixture.shape[1] === colours.length
  && fixture.order === 'look, colour, tap, channel');

/** What the port answered: a triple. */
function port(look, colour, tap) {
  var o = ((look * fixture.shape[1] + colour) * fixture.shape[2] + fixture.taps.indexOf(tap)) * 12;
  return [data.readFloatLE(o), data.readFloatLE(o + 4), data.readFloatLE(o + 8)];
}

/*
 * Behind the exposure of the film nothing is left between the two but float32: the pack and the fixture both store it, and
 * one step of it is 1.2e-7 at a density of 1 to 2. The exposure itself is a table in the pack, 48 x 48 in place of the
 * spectra, and that is as near as it comes.
 */
var worst = {};
fixture.looks.forEach(function (l, i) {
  var chain = S.look({ film: l.film, paper: l.print, reference: true }).exact(), d = { exposure: 0, film: 0, paper: 0, linear: 0, out: 0 };
  colours.forEach(function (E, n) {
    var x = port(i, n, 'log_e_film'), t = chain.trace(x);
    d.exposure = Math.max(d.exposure, far(chain.logs(E), x));
    d.film = Math.max(d.film, far(t.film, port(i, n, 'cmy_film')));
    if (l.print) d.paper = Math.max(d.paper, far(t.medium, port(i, n, 'cmy_print')));
    d.linear = Math.max(d.linear, far(t.linear, port(i, n, 'rgb_linear')));
    d.out = Math.max(d.out, far(t.out.map(S.encode), port(i, n, 'rgb_out')));
  });
  for (var k in d) worst[k] = Math.max(worst[k] || 0, d[k]);
  ok(l.id, d.film < 1e-6 && d.paper < 1e-6 && d.linear < 1e-6 && d.out < 1e-6 && d.exposure < 5e-3,
    'film ' + d.film.toExponential(1) + ', paper ' + d.paper.toExponential(1) + ', linear ' + d.linear.toExponential(1) + ', sRGB ' + d.out.toExponential(1)
    + '; exposure from the table ' + d.exposure.toExponential(1));
});

// ---------------------------------------------------------------------------
head('The chain of tables against the exact one: CIEDE2000, mean / 99 % / largest');
// ---------------------------------------------------------------------------

/*
 * Every look of the fixture with every control at both ends and in the middle. The exact chain starts from the port's
 * exposure, so the error of the exposure table counts too. The colours are those of the fixture, each at two amounts of
 * light between -5 and +3 stops, others for every setting. The gates are per look and setting.
 *
 * This is a sample. Among thousands of colours a setting, single ones lie outside the gate of the largest difference:
 *   slides with the lamp raised, up to about 1.1   light yellows and greens close to white, where the room for chroma falls
 *                                                  to nothing within two steps of lightness and the rounding of the view
 *                                                  table to half floats shows
 *   papers at push +2, up to about 0.8             colours close to grey, where strong couplers make the inner curve steep
 */
(function () {
  var groups = [], rows = [], done = {};
  fixture.looks.forEach(function (l, i) {
    if (done[l.film + l.print]) return;            // two films of the catalogue share a profile
    done[l.film + l.print] = true;
    var greyRow = colours.findIndex(function (E) { return far(E, GREY) < 1e-7; });
    var grey = port(i, greyRow, 'log_e_film').map(function (v) { return Math.pow(10, v); });
    var look = S.look({ film: l.film, paper: l.print, expose: function (E) { return grey.map(function (v) { return v * E[1] / S.GREY; }); } });
    var turn = 0;
    [0, -2, 2].forEach(function (push) { [0, -1, 1].forEach(function (chroma) { (l.print ? [0, -1, 1] : [0]).forEach(function (grade) { [0, -2, 2].forEach(function (print) {
      var params = { push: push, chroma: chroma, grade: grade, print: print }, exact = look.exact(params), tables = look.tables(params), all = [], n, k;
      for (n = 0; n < colours.length; n++) for (k = 0; k < 2; k++) {
        var stops = (n * 5 + turn * 7 + k * 4) % 9 - 5, light = Math.pow(2, stops), x = port(i, n, 'log_e_film');
        var a = exact.trace(x.map(function (v) { return v + stops * Math.log10(2); })).out;
        var b = tables(colours[n].map(function (v) { return v * light; }));
        all.push(de00(lab(a), lab(b)));
      }
      turn++;
      all.sort(function (p, q) { return p - q; });
      rows.push({
        name: l.id + ' push ' + push + ', saturation ' + chroma * 100 + ', grade ' + grade + ', print ' + print, ends: [push, chroma, grade, print].filter(Boolean).length,
        all: all, d: [all.reduce(function (s, v) { return s + v; }, 0) / all.length, all[Math.floor(all.length * 0.99)], all[all.length - 1]]
      });
    }); }); }); });
  });
  function show(d) { return d.map(function (v) { return v.toFixed(3); }).join(' / '); }
  [['the neutral setting', 0, 0], ['one control at an end', 1, 1], ['two controls at their ends', 2, 2], ['three', 3, 3], ['all four', 4, 4]].forEach(function (g) {
    var gate = g[1] > 2 ? [0.10, 0.35, 0.7] : [0.08, 0.25, 0.6];
    var set = rows.filter(function (r) { return r.ends === g[1]; });
    var out = set.filter(function (r) { return r.d.some(function (v, i) { return v > gate[i]; }); });
    ok(g[0] + ': ' + set.length + ' settings within ' + show(gate), out.length === 0,
      'worst of each ' + show([0, 1, 2].map(function (i) { return Math.max.apply(null, set.map(function (r) { return r.d[i]; })); }))
      + out.map(function (r) { return '\n        outside: ' + r.name + '  ' + show(r.d); }).join(''));
  });
})();

// ---------------------------------------------------------------------------
head('Grey, black and white on every pair of film and medium');
// ---------------------------------------------------------------------------
(function () {
  var tint = 0, off = 0, where = '', rises = Infinity, steep = '', wrong = [], exactOff = 0, blacks = 0, whites = 0;
  pairs.forEach(function (pair) {
    var film = P.films[pair[0]], look = S.look({ film: pair[0], paper: pair[1] });
    [-2, -1, 0, 0.5, 1, 2].forEach(function (push) { [-1, 0, 0.5, 1].forEach(function (chroma) {
      var chain = look.tables({ push: push, chroma: chroma }), v = chain(GREY).map(code), least = Math.min.apply(null, v), most = Math.max.apply(null, v);
      if (most - least > tint) { tint = most - least; where = named(pair[0], pair[1]) + ' push ' + push + ' saturation ' + chroma * 100; }
      off = Math.max(off, most - GREY_CODE, GREY_CODE - least);
      exactOff = Math.max(exactOff, far(look.exact({ push: push, chroma: chroma })(GREY).map(code), [GREY_CODE, GREY_CODE, GREY_CODE]));
      // the strips do not depend on the medium
      if (pair[1] && pair[1] !== papers[0]) return;
      var strip = chain.tables.film;
      if (strip.rises < rises) { rises = strip.rises; steep = pair[0] + ' push ' + push + ' saturation ' + chroma * 100 + ', couplers x ' + chain.controls.amount.toFixed(2); }
      for (var c = 0; c < 3; c++) for (var i = 1; i < strip.width; i++) {
        var step = strip.values[(strip.width + i) * 3 + c] - strip.values[(strip.width + i - 1) * 3 + c];
        // the measured curves themselves fall here and there, by up to 0.001
        if ((film.positive ? step : -step) > 1e-3 && wrong.indexOf(pair[0]) < 0) wrong.push(pair[0]);
      }
    }); });
    if (!pair[1]) return;
    ['paper', 'frame'].forEach(function (black) {
      var l = S.look({ film: pair[0], paper: pair[1], black: black }), weights = [0.2126, 0.7152, 0.0722], paper = P.papers[pair[1]];
      function shown(d) {
        var t = S.look({ film: pair[0], paper: pair[1], reference: true }).see(d), Y = t[0] * weights[0] + t[1] * weights[1] + t[2] * weights[2];
        return code(l.finish[0] * Y + l.finish[1]);
      }
      whites = Math.max(whites, Math.abs(shown([0, 0, 0]) - S.WHITE_CODE));
      if (black === 'paper') blacks = Math.max(blacks, Math.abs(shown(paper.dmax) - S.BLACK_CODE[pair[1]]));
    });
  });
  ok('tables: grey at every end of push and saturation is within 1 code between channels', tint <= 1, tint.toFixed(3) + ', ' + where);
  ok('and within 1 code of ' + GREY_CODE.toFixed(1), off <= 1, off.toFixed(3));
  ok('exact: the same', exactOff <= 1, exactOff.toFixed(4));
  ok('the inner axis rises at every end of push and saturation', rises > 0, 'smallest step ' + rises.toFixed(3) + ' of an outer one: ' + steep);
  ok('and the curves without couplers never turn back', wrong.length === 0, wrong.join(', '));
  ok('clear paper is ' + S.WHITE_CODE + ' of 255, whatever counts as black', whites < 1e-6, whites.toExponential(1));
  ok('the darkest a paper gets has its own code', blacks < 1e-6, blacks.toExponential(1));
})();

// ---------------------------------------------------------------------------
head('Controls');
// ---------------------------------------------------------------------------
(function () {
  function grey(options, params) { return S.look(options).exact(params)(GREY).map(code); }
  var pair = { film: 'kodak_portra_400', paper: 'kodak_portra_endura' }, slide = { film: 'kodak_ektachrome_100', paper: null };
  var look = S.look(pair), film = P.films[pair.film], pushed = P.films.kodak_portra_800;
  function film800(push) { return S.controls(pushed, { push: push }).curves; }
  function filtered(f) { return grey({ film: pair.film, paper: pair.paper, filter: f }); }
  var m = filtered([10, 0]), y = filtered([0, 10]);
  ok('a wanted magenta filter turns grey green, a yellow one blue: a negative turns them round', m[1] > m[0] + 10 && m[1] > m[2] + 10 && y[2] > y[0] + 10 && y[2] > y[1] + 10,
    m.map(Math.round).join('/') + ', ' + y.map(Math.round).join('/'));
  ok('grade turns around grey', far(grey(pair, { grade: 1 }), grey(pair, { grade: -1 })) < 1e-3);
  ok('print density: plus is lighter, on paper and on a slide', grey(pair, { print: 1 })[1] > GREY_CODE + 10 && grey(slide, { print: 1 })[1] > GREY_CODE + 10);
  ok('on a slide it is the light of the lamp', Math.abs(S.look(slide).exact({ print: 1 }).trace([0, 0, 0]).linear[1] / S.look(slide).exact().trace([0, 0, 0]).linear[1] - 2) < 1e-9);
  var own = grey({ film: slide.film, paper: null, cast: true });
  ok('a slide can keep its own tint: only the lightness of grey is set', own[0] - own[2] > 3 && Math.abs(code(0.2126 * S.decode(own[0] / 255) + 0.7152 * S.decode(own[1] / 255) + 0.0722 * S.decode(own[2] / 255)) - GREY_CODE) < 0.01,
    own.map(function (v) { return v.toFixed(1); }).join('/'));
  ok('Portra 800 has its measured curves at push +1 and +2 and halves in between', far(S.controls(pushed, { push: 1 }).curves.map(function (c) { return c[128]; }), pushed.pushed[0].map(function (c) { return c[128]; })) === 0
    && far(S.controls(pushed, { push: 2 }).curves.map(function (c) { return c[128]; }), pushed.pushed[1].map(function (c) { return c[128]; })) === 0
    && far(S.controls(pushed, { push: 1.5 }).curves.map(function (c) { return c[128]; }), [0, 1, 2].map(function (c) { return (pushed.pushed[0][c][128] + pushed.pushed[1][c][128]) / 2; })) < 1e-12);
  ok('and each of them is steeper than the one before', [0, 1, 2].every(function (c) {
    var steep = [film800(0), film800(1), film800(2)].map(function (k) { return k[c][128 + 18] - k[c][128 - 18]; });
    return steep[0] < steep[1] && steep[1] < steep[2];
  }));
  ok('saturation -100 takes the couplers away, +100 never goes past 0.9 of the fold', films.every(function (f) {
    return [-2, 0, 2].every(function (push) {
      var least = S.controls(f, { push: push, chroma: -1 }), most = S.controls(f, { push: push, chroma: 1 });
      return least.amount === 0 && most.amount >= 1 && most.amount <= Math.max(1, Math.min(1.45, 0.9 * most.fold)) + 1e-12;
    });
  }));
  ok('parameters count as the app holds them, in float32', S.controls(film, { print: 0.1, chroma: 0.3 }).print === Math.fround(0.1) && S.controls(film, { chroma: 0.3 }).amount === S.controls(film, { chroma: Math.fround(0.3) }).amount);
  ok('halation: none at 0, the class at the film\'s own value, the top at 1, always growing', Object.keys(S.HALATION).every(function (k) {
    var last = [0, 0, 0];
    if (far(S.halation(k, 0, 0.4), last) !== 0 || far(S.halation(k, 0.4, 0.4), S.HALATION[k]) !== 0 || far(S.halation(k, 1, 0.4), S.HALATION_TOP[k]) > 1e-15) return false;
    for (var h = 0; h <= 1; h += 0.05) { var v = S.halation(k, h, 0.4); if (v.some(function (q, c) { return q < last[c]; })) return false; last = v; }
    return true;
  }));
  ok('halation of a film that has none of its own: nothing at 0, the top at 1, no step at the start', Object.keys(S.HALATION).every(function (k) {
    return far(S.halation(k, 0, 0), [0, 0, 0]) === 0 && far(S.halation(k, 1, 0), S.HALATION_TOP[k]) === 0 && far(S.halation(k, 0.01, 0), [0, 0, 0]) < 1e-3;
  }));
  // the laws themselves, with their numbers written out: elsewhere the exact chain and the tables share them
  function near(a, b, by) { return Math.abs(a - b) <= by; }
  ok('grade: 2^(g / 2) times the contrast', near(S.controls(film, { grade: 1 }).grade, Math.SQRT2, 1e-12) && near(S.controls(film, { grade: -1 }).grade, Math.SQRT1_2, 1e-12)
    && S.controls(film, null).grade === 1);
  ok('push: a stop makes the axis 0.2 steeper around log exposure 0', [-2, 1, 2].every(function (push) {
    var curves = S.controls(film, { push: push }).curves;
    return curves.every(function (curve, c) { return [70, 100, 109, 130, 160].every(function (i) {
      var p = ((1 + 0.2 * push) * (i * 7 / 255 - 3) + 3) * 255 / 7, k = Math.floor(p), whole = film.curves[c];
      return near(curve[i], whole[k] + (p - k) * (whole[k + 1] - whole[k]), 1e-9);
    }); });
  }));
  ok('print density: a stop is log10 2 of the paper\'s exposure', (function () {
    var chain = look.exact({ print: 1 }), density = chain.trace(chain.logs(GREY)).medium, m = P.papers[pair.paper].model;
    return density.every(function (d, c) {
      return near(d, [0, 1, 2].reduce(function (s, n) {
        return s + m.amplitudes[c][n] * (0.5 + 0.5 * S.erf((chain.uniforms.grey[c] - 0.30103 - m.centers[c][n]) / m.sigmas[c][n] / Math.SQRT2));
      }, 0), 1e-3);
    });
  })());
  ok('saturation spreads the layers: slides both ways, negatives by what the couplers cannot give', films.every(function (f) {
    var least = S.controls(f, { chroma: -1 }), most = S.controls(f, { chroma: 1 });
    return f.positive ? near(least.spread, Math.pow(2, -0.25), 1e-12) && near(most.spread, Math.pow(2, 0.25), 1e-12)
      : least.spread === 1 && near(most.spread, Math.pow(2, 0.25 * (3 - 2 * (most.amount - 1) / 0.45)), 1e-9);
  }));
  ok('couplers go up to 0.9 of the fold, 1.45 at most, and at the fold the inner axis stands still', films.every(function (f) {
    return [-2, 0, 2].every(function (push) {
      var k = S.controls(f, { push: push, chroma: 1 });
      return near(k.amount, 1 + Math.min(Math.max(0.9 * k.fold - 1, 0), 0.45), 1e-12) && near(S.filmStrip(f, k.curves, k.fold).rises, 0, 1e-9)
        && near(S.controls(f, { push: push, chroma: -0.5 }).amount, 0.5, 1e-12) && near(S.controls(f, { push: push, chroma: 0.5 }).amount, (1 + k.amount) / 2, 1e-12);
    });
  }));
  ok('on a slide the spread fades out towards clear film: none at density 0, half at 0.2, all from 0.4', (function () {
    var chain = S.look(slide).exact({ chroma: 1 }), grey = chain.uniforms.grey, full = Math.pow(2, 0.25), seen = [0, 0];
    function mean(v) { return (v[0] + v[1] + v[2]) / 3; }
    for (var x = -2; x < 1.5; x += 0.01) {
      var t = chain.trace([x, x - 0.1, x + 0.1]), u = t.film.map(function (v, c) { return v - grey[c]; }), d = t.medium.map(function (v, c) { return v - grey[c]; });
      var s = Math.min(mean(t.film) / 0.4, 1), wanted = 1 + (full - 1) * s * s * (3 - 2 * s);
      if (t.medium.some(function (v, c) { return v === 0 || v === chain.uniforms.dmax[c]; })) continue;      // held at the ends
      if (!u.every(function (v, c) { return near(d[c] - mean(d), wanted * (v - mean(u)), 1e-9); })) return false;
      seen[s < 1 ? 0 : 1]++;
    }
    return seen[0] > 5 && seen[1] > 5;
  })());
  // black of the light, not of a layer: the shadows of a paper have a tint
  ok('white and the blacks of the papers have the codes that were chosen', S.WHITE_CODE === 250 && JSON.stringify(S.BLACK_CODE) === JSON.stringify({
    kodak_portra_endura: 7.9, kodak_ektacolor_edge: 13, fujifilm_crystal_archive_typeii: 5.2, kodak_endura_premier: 3.7, kodak_2383: 0.8, kodak_2393: 0.16 }));
  ok('black is the paper\'s own, or a print of an unexposed frame', (function () {
    function dark(options) {
      var t = S.look(options).exact().trace([-10, -10, -10]).linear;
      return code(0.2126 * t[0] + 0.7152 * t[1] + 0.0722 * t[2]);
    }
    var paper = dark(pair), frame = dark({ film: pair.film, paper: pair.paper, black: 'frame' });
    return near(frame, 7.9, 0.7) && paper > frame + 2;     // grey is solved after the line, which moves it a little
  })());
  ok('halation has the strengths of its classes', JSON.stringify([S.HALATION, S.HALATION_TOP]) === JSON.stringify([
    { strong: [0.015, 0.005, 0], weak: [0.08, 0.02, 0], none: [0.3, 0.1, 0.015] },
    { strong: [0.3, 0.1, 0.015], weak: [0.3, 0.1, 0.015], none: [0.42, 0.14, 0.021] }]) && near(S.halation('none', 0.2, 0.8)[0], 0.3 / 8, 1e-7));
  ok('a chain does not change the tables of another', (function () {
    var a = look.tables({ push: 1 }), before = a(GREY); look.tables({ push: -2, chroma: 1 })([1, 0.2, 0]);
    return far(a(GREY), before) === 0;
  })());
  ok('a slide on paper and a negative without one are errors', throws(function () { S.look({ film: slide.film, paper: pair.paper }); }) && throws(function () { S.look({ film: pair.film, paper: null }); }));
})();

// ---------------------------------------------------------------------------
head('The answers recorded for the app');
// ---------------------------------------------------------------------------
/*
 * The Kotlin twin is held against android/film/src/test/resources/spectral-vectors.bin.gz, not against this file: when
 * spectral.js changes and nobody records again, its tests go on passing. Here the answers are made anew and compared as
 * numbers, since another version of Node may round a last digit the other way.
 */
(function () {
  function open(file) {
    var bytes = zlib.gunzipSync(fs.readFileSync(file)), length = bytes.readUInt32LE(0);
    return { header: JSON.parse(bytes.toString('latin1', 4, 4 + length)), data: bytes.subarray(4 + length) };
  }
  var temp = fs.mkdtempSync(path.join(os.tmpdir(), 'spectral-')), file = path.join(temp, 'vectors.gz');
  try {
    childProcess.execFileSync(process.execPath, [path.join(ROOT, 'android/tools/gen-spectral-vectors.mjs'), '--out', file]);
    var now = open(file), kept = open(path.join(ROOT, 'android/film/src/test/resources/spectral-vectors.bin.gz')), far = 0, uniforms = 36;
    var same = now.data.length === kept.data.length && ['pack', 'tables', 'looks', 'colours'].every(function (k) { return JSON.stringify(now.header[k]) === JSON.stringify(kept.header[k]); })
      && now.header.halation.length === kept.header.halation.length;
    function compare(at, n, size) {
      for (var i = 0; i < n; i++) {
        var read = size === 8 ? 'readDoubleLE' : 'readFloatLE', d = Math.abs(now.data[read](at + i * size) - kept.data[read](at + i * size));
        if (!(d <= far)) far = d;
      }
    }
    if (same) {
      now.header.tables.forEach(function (t) { compare(t.at, 6 + t.texels * 3, 8); });
      now.header.looks.forEach(function (l) { compare(l.at, uniforms, 8); compare(l.at + uniforms * 8, now.header.colours.length * 6, 4); });
      now.header.halation.forEach(function (h, i) { h[3].forEach(function (v, c) { far = Math.max(far, Math.abs(v - kept.header.halation[i][3][c])); }); });
    }
    ok('they are those of spectral.js as it is; if not, run android/tools/gen-spectral-vectors.mjs and change the Kotlin twin', same && far < 1e-6, same ? far.toExponential(1) : 'others were recorded');
  } finally { fs.rmSync(temp, { recursive: true, force: true }); }
})();

// ---------------------------------------------------------------------------
head('The generator');
// ---------------------------------------------------------------------------
(function () {
  function option(name, otherwise) { var i = process.argv.indexOf(name); return path.resolve(i < 0 ? path.join(ROOT, otherwise) : process.argv[i + 1]); }
  var folder = option('--data', 'docs/design/spektrafilm-data'), colour = option('--colour', 'android/tools/colour-tables.json');
  if (!fs.existsSync(folder) || !fs.existsSync(colour)) { console.log('SKIP  the downloaded profiles are not here, so the pack was not made anew'); return; }
  var temp = fs.mkdtempSync(path.join(os.tmpdir(), 'spectral-')), tool = path.join(ROOT, 'android/tools/gen-spectral.mjs');
  try {
    var made = ['one', 'two'].map(function (name) {
      var out = path.join(temp, name);
      childProcess.execFileSync(process.execPath, [tool, folder, '--colour', colour, '--out', out]);
      return fs.readdirSync(out).sort().map(function (f) { return f + ' ' + sha(fs.readFileSync(path.join(out, f))); });
    });
    ok('writes the same bytes twice', JSON.stringify(made[0]) === JSON.stringify(made[1]), made[0].length + ' files');
    var assets = path.join(ROOT, 'android/film/src/main/assets/film');
    var kept = ['CHANGELOG.txt', 'SPEKTRAFILM_LICENSE.txt', 'spectral.bin'].map(function (f) { return f + ' ' + sha(fs.readFileSync(path.join(assets, f))); })
      .concat('spectral-data.js ' + sha(fs.readFileSync(path.join(ROOT, 'prototype/js/spectral-data.js'))));
    var other = kept.filter(function (l) { return made[0].indexOf(l) < 0; });
    ok('and they are those of the repository', other.length === 0, other.map(function (l) { return l.split(' ')[0]; }).join(', '));
    var broken = path.join(temp, 'broken.json');
    fs.writeFileSync(broken, fs.readFileSync(colour, 'utf8') + ' ');
    ok('stops at an input it does not know', throws(function () { childProcess.execFileSync(process.execPath, [tool, folder, '--colour', broken, '--out', path.join(temp, 'three')], { stdio: 'pipe' }); })
      && !fs.existsSync(path.join(temp, 'three')));
  } finally { fs.rmSync(temp, { recursive: true, force: true }); }
})();

console.log('\n' + (failed ? 'FAILED' : 'PASSED') + ': ' + passed + ' of ' + (passed + failed) + ' checks passed' + (failed ? ', ' + failed + ' failed' : ''));
process.exit(failed ? 1 : 0);
