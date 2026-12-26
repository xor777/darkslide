/*
 * Darkslide — js/profiles.js: the films and papers that have a measured profile, and the switch that uses them.
 *
 * Only a page opened as index.html#model=profile loads this file, js/spectral.js and js/spectral-data.js. It gives the
 * records of js/films.js, in memory, what js/engine.js looks for:
 *   film    model: 'profile', profile: its name in the pack, antihalation: its class (see FilmLab.spectral.halation)
 *   paper   model: 'profile', profile: its name in the pack
 * A record without them, black-and-white film and paper among them, stays with the curves of js/films.js.
 *
 * Three films have no profile of their own and borrow the nearest one: Velvia 50 that of Velvia 100, Superia 400 that of
 * X-TRA 400, CineStill 800T that of Vision3 500T, which it is made from, without the antihalation layer.
 *
 *   FilmLab.useProfiles(on)      the switch, for a page that shows both models; the caller draws again, the canvas with
 *                                engine.render() and the film thumbnails with UI.thumbs.stale(). An export that is
 *                                under way ends in the model it began with
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};

  var FILMS = {
    portra160: 'kodak_portra_160', portra400: 'kodak_portra_400', portra800: 'kodak_portra_800', ektar100: 'kodak_ektar_100',
    gold200: 'kodak_gold_200', ultramax400: 'kodak_ultramax_400', pro400h: 'fujifilm_pro_400h', superia400: 'fujifilm_xtra_400',
    cs800t: 'kodak_vision3_500t', v3_250d: 'kodak_vision3_250d', v3_500t: 'kodak_vision3_500t',
    velvia50: 'fujifilm_velvia_100', provia100f: 'fujifilm_provia_100f', e100: 'kodak_ektachrome_100', kodachrome64: 'kodak_kodachrome_64'
  };
  var PAPERS = {
    portra_endura: 'kodak_portra_endura', edge: 'kodak_ektacolor_edge', crystal: 'fujifilm_crystal_archive_typeii',
    endura_premier: 'kodak_endura_premier', v2383: 'kodak_2383', v2393: 'kodak_2393'
  };
  // Where the film's halation is not that of the profile it borrows
  var ANTIHALATION = { cs800t: 'none' };

  FilmLab.useProfiles = function (on) {
    var pack = FilmLab.spectral.pack();
    function mark(records, names, held) {
      records.forEach(function (r) {
        var name = names[r.id];
        if (on && name && held[name]) { r.model = 'profile'; r.profile = name; } else { delete r.model; delete r.profile; }
      });
    }
    mark(FilmLab.films, FILMS, pack.films);
    mark(FilmLab.papers, PAPERS, pack.papers);
    FilmLab.films.forEach(function (f) {
      if (f.profile) f.antihalation = ANTIHALATION[f.id] || pack.films[f.profile].antihalation; else delete f.antihalation;
    });
  };

  FilmLab.useProfiles(true);
})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
