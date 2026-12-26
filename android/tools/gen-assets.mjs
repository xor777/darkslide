#!/usr/bin/env node
/*
 * gen-assets.mjs: writes the assets of the module :film from the mockup. Nothing is retyped.
 *
 *   node android/tools/gen-assets.mjs            catalogue and shaders (Node only)
 *   node android/tools/gen-assets.mjs --scene [night,golden,target]
 *                                                also the demo scenes, all or those named (needs headless
 *                                                Chrome, through the mockup's driver, see SCENES below)
 *
 * Reads   prototype/js/engine.js   (the GLSL sources and the defaults; loaded as a module)
 *         prototype/js/films.js    (20 films, 7 print media)
 *         prototype/js/scenes.js   (the three demo scenes, painted on a browser canvas)
 *         prototype/js/spectral.js (sizes and axes of the tables of measured profiles)
 *         prototype/js/profiles.js (which film and paper has which profile)
 * Writes  android/film/src/main/assets/film/
 *           catalogue.json         { films, papers, defaultParams, constants }
 *           shaders.json           the GLSL ES 3.00 sources as the web engine compiles them, and its constants
 *           profiles.json          { films, papers }: by the id of the catalogue, the names of their measured profiles
 *           <id>_base.png, <id>_emissive.png, <id>.json   a scene's two layers and its numbers; id: night, golden, target
 *           SOURCES.txt            sha256 of the files read
 */
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const proto = path.resolve(here, '../../prototype');
const outDir = path.resolve(here, '../film/src/main/assets/film');
const require = createRequire(import.meta.url);
const args = process.argv.slice(2);

fs.mkdirSync(outDir, { recursive: true });

const FilmLab = require(path.join(proto, 'js/engine.js'));
require(path.join(proto, 'js/films.js'));
require(path.join(proto, 'js/spectral.js'));

function sha(file) { return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex'); }

// ---- catalogue ----------------------------------------------------------------------------------

function film(f) {
  // everything but the texts of the card «Этикетка»: :film has no use for them, :core gets them from gen-core-data.mjs
  const out = {};
  for (const k of Object.keys(f)) if (k !== 'label') out[k] = f[k];
  return out;
}

const catalogue = {
  generatedFrom: 'prototype/js/films.js, prototype/js/engine.js',
  defaultParams: FilmLab.DEFAULT_PARAMS,
  films: FilmLab.films.map(film),
  papers: FilmLab.papers
};
fs.writeFileSync(path.join(outDir, 'catalogue.json'), JSON.stringify(catalogue, null, 1) + '\n');
console.log('catalogue.json:', catalogue.films.length, 'films,', catalogue.papers.length, 'print media');

// ---- shaders ------------------------------------------------------------------------------------
// The GLSL lives in template literals inside engine.js (var NAME = `...`;). They are cut out of the
// file's text as they stand; the Kotlin renderer joins them the way build() in engine.js does.

const engineText = fs.readFileSync(path.join(proto, 'js/engine.js'), 'utf8');

function literal(name) {
  const m = new RegExp('\\n  var ' + name + ' = `([^`]*)`;').exec(engineText);
  if (!m) throw new Error('engine.js: the shader ' + name + ' was not found');
  if (m[1].indexOf('${') >= 0) throw new Error('engine.js: ' + name + ' has an interpolation');
  return m[1];
}

// The whole statement is run: it may declare several names, and its values are literals.
function constant(name) {
  const m = new RegExp('\\n  (var (?:[^;\\n]*[ ,])?' + name + ' = [^;]+;)').exec(engineText);
  if (!m) throw new Error('engine.js: the constant ' + name + ' was not found');
  return new Function(m[1] + ' return ' + name + ';')();
}

/** The text of a function that stands at the top level of engine.js. */
function code(name) {
  const m = new RegExp('\\n  function ' + name + '\\([^]*?\\n  }\\n').exec(engineText);
  if (!m) throw new Error('engine.js: the function ' + name + ' was not found');
  return m[0];
}

const SHADERS = ['VERTEX_SHADER', 'GLSL_HEAD', 'GLSL_HASH', 'GLSL_GLOW_CODEC', 'GLSL_SCENE',
  'FS_GLOW_SOURCE', 'FS_GLOW_DOWN', 'FS_GLOW_UP', 'FS_DEVELOP', 'FS_MIPMAP',
  'GLSL_TABLES', 'GLSL_KNEE', 'FS_DEVELOP_TABLES', 'FS_FILTER'];
const CONSTANTS = ['MAX_SOURCE_EDGE', 'GLOW_LONG_EDGE', 'GLOW_LEVELS', 'GLOW_RANGE_LIMIT', 'SCRATCH_SIZE',
  'AREA_TEXELS', 'BLOOM_WEIGHTS', 'HALATION_STAGE', 'HALATION_SKIRT', 'DEFAULT_UNDO_CONTRAST', 'DEFAULT_EMISSIVE_GAIN',
  'REV', 'NOISE_SIZE', 'NOISE_SEED', 'KEPT_TABLES'];

const shaders = { generatedFrom: 'prototype/js/engine.js', constants: {}, sources: {} };
SHADERS.forEach(function (n) { shaders.sources[n] = literal(n); });
CONSTANTS.forEach(function (n) { shaders.constants[n] = constant(n); });
shaders.sources.TABLE_CONSTANTS = tableConstants();
fs.writeFileSync(path.join(outDir, 'shaders.json'), JSON.stringify(shaders, null, 1) + '\n');
console.log('shaders.json:', Object.keys(shaders.sources).length, 'sources,', CONSTANTS.length, 'constants');

// What tableConstants() of engine.js writes in front of the shaders that read tables, without the last two lines: how the
// texture filter behaves is found out on the device, and the renderer adds them (TableShaders.kt).
function tableConstants() {
  const text = new Function('S', 'NOISE_SIZE', code('columns') + code('tableConstants') + 'return tableConstants(S, { steps: 256, shift: 0 });')(
    FilmLab.spectral, shaders.constants.NOISE_SIZE);
  const own = 'const float FILTER_STEPS = 256.0;\nconst float FILTER_SHIFT = 0.0;\n';
  if (!text.endsWith(own)) throw new Error('engine.js: tableConstants() does not end with the two numbers of the filter');
  return text.slice(0, -own.length);
}

// ---- measured profiles ----------------------------------------------------------------------------
// js/profiles.js marks the records of the catalogue in memory. The marks are read here and taken off again: the catalogue
// of the app has no field for them.

require(path.join(proto, 'js/spectral-data.js'));
require(path.join(proto, 'js/profiles.js'));
const pack = FilmLab.spectral.pack(), profiles = { generatedFrom: 'prototype/js/profiles.js', films: {}, papers: {} };
FilmLab.films.forEach(function (f) {
  if (f.model !== 'profile') return;
  profiles.films[f.id] = { profile: f.profile };
  // the class of the halation only where it is not the profile's own
  if (f.antihalation !== pack.films[f.profile].antihalation) profiles.films[f.id].antihalation = f.antihalation;
});
FilmLab.papers.forEach(function (p) { if (p.model === 'profile') profiles.papers[p.id] = p.profile; });
FilmLab.useProfiles(false);
fs.writeFileSync(path.join(outDir, 'profiles.json'), JSON.stringify(profiles, null, 1) + '\n');
console.log('profiles.json:', Object.keys(profiles.films).length, 'films,', Object.keys(profiles.papers).length, 'papers');

// ---- fixture for the unit tests -----------------------------------------------------------------
// What the web engine's own model (FilmLab.model) answers for every film on every one of its print
// media and a few parameter sets: the Kotlin port of the maths is tested against these numbers.

const fixtureDir = path.resolve(here, '../film/src/test/resources');
fs.mkdirSync(fixtureDir, { recursive: true });
const PARAM_SETS = [
  {},
  { exposure: 0.3, grain: 0.35 },
  { exposure: -1.2, temp: 0.4, tint: -0.3, push: 1, print: 0.5, grade: 0.4, chroma: 0.5 },
  { push: -2, print: -1, grade: -1, chroma: -1, temp: -1, tint: 1 }
];
const PATCHES = [[0.18, 0.18, 0.18], [0.02, 0.03, 0.05], [0.9, 0.5, 0.2], [0.05, 0.6, 0.1], [3, 2.5, 6], [0.001, 0.0005, 0.002]];
const cases = [];
FilmLab.films.forEach(function (f) {
  const papers = f.type === 'slide' ? [null] : f.papers.map(FilmLab.paperById);
  papers.forEach(function (paper) {
    PARAM_SETS.forEach(function (ps, pi) {
      // every film with its usual medium on all sets; the other media on the first two
      if (paper && paper.id !== f.paper && pi > 1) return;
      const look = { film: f, paper: paper };
      cases.push({
        film: f.id, paper: paper ? paper.id : null, params: ps,
        printLight: FilmLab.model.printLight(look, ps),
        whiteBalance: FilmLab.model.whiteBalance(ps),
        develop: PATCHES.map(function (E) { return FilmLab.model.develop(E, look, ps); })
      });
    });
  });
});
const SOURCES = [
  { emissive: true, emissiveGain: 24, expand: 0, undoContrast: 1.25 },
  { },
  { expand: 0.5, undoContrast: 1 }
];
const fixture = {
  generatedFrom: 'FilmLab.model of prototype/js/engine.js with prototype/js/films.js',
  patches: PATCHES,
  cases: cases,
  sceneLight: SOURCES.map(function (src) {
    return {
      source: src,
      rows: [[0.18, 0.18, 0.18], [1, 1, 1], [0.9, 0.2, 0.1], [0.6, 0.62, 0.7], [0.01, 0.02, 0.0]].map(function (rgb) {
        return { rgb: rgb, light: FilmLab.model.sceneLight(rgb, src, src.emissive ? [0.5, 0.25, 0.1] : null) };
      })
    };
  })
};
fs.writeFileSync(path.join(fixtureDir, 'model-fixture.json'), JSON.stringify(fixture) + '\n');
console.log('model-fixture.json:', cases.length, 'cases');

// ---- SCENES: the demo scenes ----------------------------------------------------------------------------
// scenes.js paints on a browser canvas, so this part runs the mockup's own developer page
// (prototype/dev/scenes-test.html) in headless Chrome through the mockup's DevTools driver and
// takes the two layers out as PNG. Nothing is written into the mockup.

if (args.indexOf('--scene') >= 0) {
  const at = args.indexOf('--driver');
  const driver = at >= 0 ? args[at + 1] : process.env.DARKSLIDE_DRIVE_JS || path.join(here, 'drive.js');
  if (!driver || !fs.existsSync(driver)) {
    throw new Error('--scene needs the DevTools driver: tools/drive.js, or --driver /path/to/drive.js (or DARKSLIDE_DRIVE_JS)');
  }
  const named = args[args.indexOf('--scene') + 1];
  const ids = named && named.indexOf('--') !== 0 ? named.split(',') : ['night', 'golden', 'target'];
  const tmp = path.resolve(here, '../build/gen-assets');
  fs.mkdirSync(tmp, { recursive: true });
  for (const id of ids) {
    const expr = `(async function () {
      var scene = FilmLab.scenes.filter(function (s) { return s.id === '${id}'; })[0];
      var layers = scene.render();
      async function png(c) {
        if (typeof c.toDataURL === 'function') return c.toDataURL('image/png');
        var blob = await c.convertToBlob({ type: 'image/png' });
        return await new Promise(function (ok) { var r = new FileReader(); r.onload = function () { ok(r.result); }; r.readAsDataURL(blob); });
      }
      return 'SCENE' + JSON.stringify({
        id: scene.id, name: scene.name, width: layers.width, height: layers.height,
        emissiveGain: layers.emissiveGain, expand: layers.expand, undoContrast: layers.undoContrast,
        base: await png(layers.base), emissive: await png(layers.emissive)
      });
    })()`;
    fs.writeFileSync(path.join(tmp, 'scene-expr.js'), expr);
    fs.writeFileSync(path.join(tmp, 'plan.json'), JSON.stringify({
      root: proto, size: '800x600', dpr: 1, mobile: false, outDir: tmp,
      flags: ['--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],       // nothing outside this machine is asked
      jobs: [{ name: 'scene', path: 'dev/scenes-test.html#' + id, wait: 1500, steps: [{ evalFile: path.join(tmp, 'scene-expr.js') }] }]
    }));
    const out = execFileSync('node', [driver, path.join(tmp, 'plan.json')], { maxBuffer: 256 * 1024 * 1024 }).toString();
    const line = out.split('\n').filter(function (l) { return l.indexOf('eval> SCENE') >= 0; })[0];
    if (!line || out.indexOf('outside hosts: none') < 0) throw new Error('the scene did not come back from the page:\n' + out.slice(0, 2000));
    const scene = JSON.parse(line.slice(line.indexOf('SCENE') + 5));
    ['base', 'emissive'].forEach(function (layer) {
      const data = Buffer.from(scene[layer].replace(/^data:image\/png;base64,/, ''), 'base64');
      fs.writeFileSync(path.join(outDir, id + '_' + layer + '.png'), data);
      console.log(id + '_' + layer + '.png:', data.length, 'bytes');
      delete scene[layer];
    });
    fs.writeFileSync(path.join(outDir, id + '.json'), JSON.stringify(scene, null, 1) + '\n');
    console.log(id + '.json:', JSON.stringify(scene));
  }
}

// ---- sources ------------------------------------------------------------------------------------

// The lines under '# spectral.bin' belong to gen-spectral.mjs and stay as they are.

const read = ['js/engine.js', 'js/films.js', 'js/scenes.js', 'js/spectral.js', 'js/profiles.js'], list = path.join(outDir, 'SOURCES.txt');
const before = fs.existsSync(list) ? fs.readFileSync(list, 'utf8') : '', spectral = before.indexOf('# spectral.bin');
fs.writeFileSync(list, read.map(function (f) { return sha(path.join(proto, f)) + '  prototype/' + f; }).join('\n') + '\n'
  + (spectral < 0 ? '' : '\n' + before.slice(spectral)));
