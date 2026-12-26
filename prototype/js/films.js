/*
 * FilmLab film library: the looks of the mockup of Darkslide.
 *
 * Twenty films and seven print media for js/engine.js. Every look is a hand-tuned approximation
 * («по мотивам»). For the eleven colour negatives the start and the end of the straight part of the
 * curve (toe, and toe + range / gamma) were computed from the green layer of the profiles of
 * spektrafilm (Andrea Volpato, https://github.com/andreavolpato/spektrafilm, profiles under
 * CC BY-SA 4.0). Portra 800 was made 5 % steeper afterwards, so its straight part now ends earlier
 * than in the profile. Everything else was set by hand, from the makers' data sheets and by eye on
 * the three demo scenes, or solved from what was set so (see below). No code and no profile tables
 * of other projects are here, and nothing here is a measured profile.
 *
 * Licence: this file and the catalogue generated from it are under CC BY-SA 4.0
 * (https://creativecommons.org/licenses/by-sa/4.0/); the rest of the project is under the
 * GNU General Public License, version 3.
 *
 * Loads after engine.js as a classic script, and in Node, and adds to FilmLab:
 *   films          array of film records, in catalogue order
 *   papers         array of print-medium records
 *   filmById(id)   the record, or null
 *   paperById(id)  the record, or null
 *
 * A film record. Read by the engine:
 *   id, name, type ('negative' | 'slide' | 'bw'), iso
 *   curve     per layer [r, g, b]: gamma, toe, range, speed; shared: toeK, shoulderK
 *             (see FilmLab.model.curve: the slope is half of gamma at 'toe' and at toe + range / gamma)
 *   sens      what each layer sees of scene r, g, b; rows sum to 1. A negative entry stands for
 *             inter-layer inhibition: the layer is held back where another one is exposed.
 *             The red entries of the green and blue rows must stay negative enough: a red lamp far
 *             above white still holds 2 to 5 % of green and blue light, and without the inhibition
 *             that prints as magenta, orange or white.
 *   couple    sat: how far the layers push each other apart, the strength of colour
 *   cast      wanted mid-tone shift of the print per channel, as density (negative films only)
 *   grain     size (cell size), chroma (0: one pattern for all layers, as in black-and-white)
 *   halation  tint of the light that comes back through the film base. CineStill has a red above 1:
 *             a stronger red halo, and with it slightly cooler shadows away from the lights.
 *   defaults  grain, grainSize, halation, halationRadius, bloom: the values «как у плёнки»
 * Read by the interface:
 *   short     at most 10 characters, for the catalogue
 *   code      capitals, for the edge line
 *   group     'neg' | 'cine' | 'slide' | 'bw'
 *   paper     id of the usual print medium, null for slide film
 *   papers    ids of the media the film is printed on, soft to hard; empty for slide film
 *   label     texts of the card «Этикетка»: character, goodFor, careful, pair, grainNote, haloNote,
 *             tryIt, honest
 *
 * A print-medium record: gamma, range, toeK, shoulderK, blackComp, tone, base for the engine;
 * short (at most 12 characters), code, note (one line), hardness (orders the tiles soft to hard)
 * and bw (true for black-and-white paper) for the interface.
 *
 * Three kinds of numbers were solved, not typed: the speed of the slide films (18 % grey shows as
 * mid grey), couple.sat (the mean chroma of a colour chart reaches the value wanted for the film)
 * and defaults.grain (the grain is as visible as wanted next to Portra 400 on its usual paper).
 * defaults.grain was not solved again when Tri-X and Vision 2383 were made harder afterwards:
 * CineStill's default stays the 31 it was («31 как у плёнки»). On a grey card the
 * grain of Tri-X now prints 8 % stronger and that of the three cinema films 5 % stronger.
 * couple.sat and defaults.grain were not solved again either when the sens rows were set for red
 * lamps and Portra 800 was made 5 % steeper.
 * A comment above each record says what carries its look.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};

  // ===========================================================================
  // Films, in catalogue order
  // ===========================================================================

  var films = [

    // ---- Colour negative -------------------------------------------------------------------

    // Portra 160: the softest and palest of the three Portras; light skin a touch pinker than on 400, fine grain
    {
      id: 'portra160', name: 'Kodak Portra 160', short: 'Portra 160', code: 'PORTRA 160',
      group: 'neg', type: 'negative', iso: 160,
      paper: 'portra_endura', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.526, 0.52, 0.51], toe: [-1.34, -1.34, -1.34], toeK: 5.7, shoulderK: 4.3,
               range: [1.79, 1.77, 1.74], speed: [0, 0, 0] },
      sens: [[0.9, 0.12, -0.02], [-0.05, 1, 0.05], [-0.025, 0.06, 0.965]],
      couple: { sat: 1.01 },
      cast: [0, 0, 0],
      grain: { size: 0.8, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.23, grainSize: 1, halation: 0.12, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Самая тихая из Portra: мягкий контраст, светлая ровная кожа, краски слегка приглушены.',
        goodFor: 'Портрет при хорошем свете, свадьба, студия, светлая одежда.',
        careful: 'Вечером и в тени ей мало света: кадр сереет, цвет уходит. Снимай с запасом.',
        pair: 'Endura — мягкая портретная бумага Kodak. Нужен отпечаток плотнее — Premier.',
        grainNote: 'Мелкое и ровное. На большом формате пропадает совсем.',
        haloNote: 'Почти нет: противоореольный слой работает чисто.',
        tryIt: 'Бумага Premier: мягкая плёнка даст плотный, звонкий отпечаток, а кожа останется спокойной.',
        honest: 'Кривая собрана по паспорту Kodak и открытым профилям. Мягкость и цвет кожи подобраны на глаз, без измерений.'
      }
    },

    // Portra 400: soft contrast with a long shoulder, warm-neutral skin, greens leaning yellow, muted chroma
    {
      id: 'portra400', name: 'Kodak Portra 400', short: 'Portra 400', code: 'PORTRA 400',
      group: 'neg', type: 'negative', iso: 400,
      paper: 'portra_endura', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.546, 0.54, 0.529], toe: [-1.36, -1.36, -1.36], toeK: 5.5, shoulderK: 4.1,
               range: [1.91, 1.88, 1.85], speed: [0, 0, 0] },
      sens: [[0.88, 0.14, -0.02], [-0.044, 0.994, 0.05], [-0.025, 0.06, 0.965]],
      couple: { sat: 1.11 },
      cast: [0, 0, 0],
      grain: { size: 1, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.3, grainSize: 1, halation: 0.12, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Мягкий контраст, тёплая кожа, зелень уходит в жёлтое. Света держит долго и не выжигает.',
        goodFor: 'Люди при любом свете, путешествия, пасмурный день. С ней трудно ошибиться.',
        careful: 'В недодержке мутнеет: тени сереют и холоднеют. Лучше дай света.',
        pair: 'Endura — портретная бумага той же линейки. Плотнее — Premier, а для кино — Vision 2383.',
        grainNote: 'Умеренное и ровное; для 400 единиц очень мелкое.',
        haloNote: 'Слабый: вокруг ярких огней лёгкая тёплая дымка, не больше.',
        tryIt: 'Экспозиция +1,00 EV и плотность +0,50: кадр тот же, а тени становятся плотнее и чище.',
        honest: 'Характер собран по паспорту Kodak и открытым профилям; цвет подобран на глаз.'
      }
    },

    // Portra 800: denser and warmer than its siblings (a slight warm cast), more colour, coarse coloured grain
    {
      id: 'portra800', name: 'Kodak Portra 800', short: 'Portra 800', code: 'PORTRA 800',
      group: 'neg', type: 'negative', iso: 800,
      paper: 'portra_endura', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.59, 0.583, 0.571], toe: [-1.48, -1.48, -1.48], toeK: 5.3, shoulderK: 4,
               range: [1.92, 1.89, 1.86], speed: [0, 0, 0] },
      sens: [[0.88, 0.14, -0.02], [-0.044, 1.004, 0.04], [-0.024, 0.05, 0.974]],
      couple: { sat: 1.13 },
      cast: [0.008, 0, -0.01],
      grain: { size: 1.2, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.4, grainSize: 1, halation: 0.14, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Плотнее и теплее младших Portra: больше контраста и цвета, зерно на виду.',
        goodFor: 'Вечер, помещения, сумерки, концерты — когда света мало, а кожу хочется сберечь.',
        careful: 'Зерно видно всегда, а с пушем оно грубеет заметно. Для гладкой кожи при хорошем свете возьми Portra 400.',
        pair: 'Endura. На Premier становится совсем плотной, вечерней.',
        grainNote: 'Крупное, цветное, живое. Это часть её характера.',
        haloNote: 'Слабый, чуть заметнее, чем у Portra 400.',
        tryIt: 'Пуш +1: контраст и зерно вырастут — плёнка для ночного города.',
        honest: 'За основу взяты паспорт Kodak с кривыми для пуша и открытые профили. Тепло и плотность цвета выставлены на глаз; серое на отпечатке чуть уходит в тепло.'
      }
    },

    // Ektar 100: steep and saturated, strong reds and blues, skin drifting red, the finest grain of the negatives
    {
      id: 'ektar100', name: 'Kodak Ektar 100', short: 'Ektar 100', code: 'EKTAR 100',
      group: 'neg', type: 'negative', iso: 100,
      paper: 'endura_premier', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.566, 0.555, 0.558], toe: [-1.28, -1.24, -1.14], toeK: 5.3, shoulderK: 4,
               range: [1.95, 1.89, 1.85], speed: [0, 0, 0] },
      sens: [[1.06, -0.06, 0], [-0.1, 1.1, 0], [-0.025, 0.07, 0.955]],
      couple: { sat: 1.08 },
      cast: [0, 0, 0],
      grain: { size: 0.7, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.13, grainSize: 1, halation: 0.1, halationRadius: 1, bloom: 0.08 },
      label: {
        character: 'Звонкая и плотная: сильные красные и синие, чистый цвет, зерна почти нет.',
        goodFor: 'Пейзаж, путешествия, архитектура, натюрморт при ярком свете.',
        careful: 'Кожа уходит в красное, тени — в синеву. Портрет снимай осторожно и не недодерживай.',
        pair: 'Premier — плотная бумага под плотную плёнку. Для мягкости возьми Endura.',
        grainNote: 'Самое мелкое среди негативов. Гладкая, почти слайдовая картинка.',
        haloNote: 'Почти нет.',
        tryIt: 'Бумага Endura и насыщенность −15: цвет останется чистым, а кожа успокоится.',
        honest: 'Крутизна слоёв — из паспорта Kodak и открытых профилей. Насыщенность и красноватая кожа подобраны на глаз.'
      }
    },

    // Gold 200: a warm golden cast, dense yellows and reds, yellowish greens, calm greyish blues, early shoulder, visible warm halo
    {
      id: 'gold200', name: 'Kodak Gold 200', short: 'Gold 200', code: 'GOLD 200',
      group: 'neg', type: 'negative', iso: 200,
      paper: 'edge', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.553, 0.545, 0.531], toe: [-1.41, -1.41, -1.41], toeK: 5.4, shoulderK: 4.1,
               range: [1.61, 1.59, 1.55], speed: [0, 0, 0] },
      sens: [[0.82, 0.07, 0.11], [-0.065, 0.895, 0.17], [-0.022, -0.1, 1.122]],
      couple: { sat: 1.13 },
      cast: [0.015, 0.003, -0.018],
      grain: { size: 0.95, chroma: 0.65 },
      halation: { tint: [1, 0.36, 0.06] },
      defaults: { grain: 0.35, grainSize: 1, halation: 0.4, halationRadius: 1, bloom: 0.12 },
      label: {
        character: 'Тёплая, золотистая, домашняя. Жёлтые и красные густые, синие спокойные, зелень желтит.',
        goodFor: 'Солнце, лето, отпуск, семейные кадры. Те самые фотографии из альбома.',
        careful: 'Запас в светах меньше, чем у Portra, а в тени цвет грязнеет. Ошибку прощает неохотно.',
        pair: 'Edge — бумага минилабов, на такой Gold обычно и печатали. Чище и мягче — Endura.',
        grainNote: 'Заметное, слегка цветное. Для 200 единиц крупновато, но приятно.',
        haloNote: 'Заметный: вокруг ламп и бликов тёплая кайма. Защита от ореолов у неё простая.',
        tryIt: 'Тепло +15 и виньетка 30: летний кадр из девяностых.',
        honest: 'Ранний загиб в светах — из паспорта Kodak и открытых профилей. Золотистый оттенок задан на глаз: серое на отпечатке слегка уходит в тепло.'
      }
    },

    // UltraMax 400: punchier and grainier than Gold, warm but less golden, dense colour, visible warm halo
    {
      id: 'ultramax400', name: 'Kodak UltraMax 400', short: 'UltraMax', code: 'ULTRAMAX 400',
      group: 'neg', type: 'negative', iso: 400,
      paper: 'edge', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.577, 0.57, 0.56], toe: [-1.51, -1.51, -1.51], toeK: 5.2, shoulderK: 3.9,
               range: [1.96, 1.93, 1.9], speed: [0, 0, 0] },
      sens: [[0.9, 0.12, -0.02], [-0.06, 1.01, 0.05], [-0.023, 0, 1.023]],
      couple: { sat: 1.12 },
      cast: [0.005, 0, -0.008],
      grain: { size: 1.1, chroma: 0.65 },
      halation: { tint: [1, 0.36, 0.06] },
      defaults: { grain: 0.35, grainSize: 1, halation: 0.4, halationRadius: 1, bloom: 0.12 },
      label: {
        character: 'Яркая и контрастная любительская плёнка: тёплая, с плотным цветом и заметным зерном.',
        goodFor: 'Улица, поездки, компания друзей — любой свет без подготовки.',
        careful: 'Кожа выходит румяной, тени тяжёлые. Для спокойного портрета грубовата.',
        pair: 'Edge. На Endura станет мягче и светлее.',
        grainNote: 'Крупное и цветное; на ровном небе и стенах его видно сразу.',
        haloNote: 'Заметный и тёплый, как у Gold.',
        tryIt: 'Пуш +1 и зерно 50: жёсткий уличный кадр.',
        honest: 'Тон — по паспорту Kodak с оглядкой на открытые профили. Цвет собран на глаз: теплее Portra, спокойнее Gold; серое чуть теплее нейтрального.'
      }
    },

    // Pro 400H: the softest and palest look; greens to mint, blues to cyan, pale pink skin, a slight cool cast
    {
      id: 'pro400h', name: 'Fujifilm Pro 400H', short: 'Pro 400H', code: 'PRO 400H',
      group: 'neg', type: 'negative', iso: 400,
      paper: 'crystal', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.455, 0.446, 0.45], toe: [-1.44, -1.44, -1.44], toeK: 6.5, shoulderK: 4.9,
               range: [1.53, 1.5, 1.51], speed: [0, 0, 0] },
      sens: [[0.98, 0.04, -0.02], [-0.043, 0.983, 0.06], [-0.028, 0.18, 0.848]],
      couple: { sat: 1.08 },
      cast: [-0.006, 0.003, 0.008],
      grain: { size: 0.95, chroma: 0.55 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.27, grainSize: 1, halation: 0.12, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Светлая, прохладная, пастельная. Зелень уходит в мяту, синие — в голубой, кожа бледно-розовая.',
        goodFor: 'Свадьба, портрет на улице, светлые интерьеры — всё воздушное.',
        careful: 'Без света скучнеет: в недодержке серая и холодная. Ей нужна передержка на ступень.',
        pair: 'Crystal — бумага Fujifilm с чистым холодноватым белым. На Endura теплеет.',
        grainNote: 'Умеренное, мягкое, ровное.',
        haloNote: 'Почти нет.',
        tryIt: 'Экспозиция +1,00 EV и плотность +0,30: светлый пастельный кадр, за который её любят.',
        honest: 'Плёнку сняли с производства в 2021 году. Характер — по паспорту Fujifilm и открытому профилю; мятная зелень и розовая кожа подобраны на глаз.'
      }
    },

    // Superia X-TRA 400: steep and cool; cold greens, pinkish skin, coarse grain, visible halo
    {
      id: 'superia400', name: 'Fujifilm Superia X-TRA 400', short: 'Superia', code: 'SUPERIA 400',
      group: 'neg', type: 'negative', iso: 400,
      paper: 'crystal', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.591, 0.578, 0.587], toe: [-1.15, -1.15, -1.15], toeK: 5, shoulderK: 3.8,
               range: [2.21, 2.16, 2.2], speed: [0, 0, 0] },
      sens: [[1.02, -0.02, 0], [-0.044, 1.004, 0.04], [-0.028, 0.18, 0.848]],
      couple: { sat: 1.16 },
      cast: [0, 0, 0],
      grain: { size: 1.1, chroma: 0.65 },
      halation: { tint: [1, 0.36, 0.06] },
      defaults: { grain: 0.37, grainSize: 1, halation: 0.36, halationRadius: 1, bloom: 0.12 },
      label: {
        character: 'Плотная, контрастная, прохладная. Зелень холодная, кожа розоватая.',
        goodFor: 'Город, зелень, пасмурная погода, съёмка на каждый день.',
        careful: 'Кожа розовеет, а в сильной недодержке серое зеленит. За тёплым портретом иди к Portra 400.',
        pair: 'Crystal. На Edge станет теплее и проще.',
        grainNote: 'Крупное и цветное.',
        haloNote: 'Заметный: кайма вокруг ламп, как у любительских плёнок.',
        tryIt: 'Тепло +10: прохлада уйдёт, а плотная зелень останется.',
        honest: 'Кривая — по паспорту Fujifilm и открытому профилю. Палитра собрана на глаз по репутации плёнки, без измерений.'
      }
    },

    // ---- Cinema negative -------------------------------------------------------------------

    // CineStill 800T: Vision3 500T without the remjet layer; red-orange halos round lights, cool shadows, on 2383
    {
      id: 'cs800t', name: 'CineStill 800T', short: 'CS 800T', code: 'CINESTILL 800T',
      group: 'cine', type: 'negative', iso: 800,
      paper: 'v2383', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.506, 0.5, 0.494], toe: [-1.63, -1.63, -1.63], toeK: 5.9, shoulderK: 4.4,
               range: [1.93, 1.91, 1.89], speed: [-0.2, -0.2, -0.2] },
      sens: [[0.95, 0.06, -0.01], [-0.053, 1.013, 0.04], [-0.031, 0.1, 0.931]],
      couple: { sat: 0.89 },
      cast: [-0.02, 0, 0.025],
      grain: { size: 1.15, chroma: 0.6 },
      halation: { tint: [2, 0.36, 0.05] },
      defaults: { grain: 0.31, grainSize: 1, halation: 0.8, halationRadius: 1.4, bloom: 0.18 },
      label: {
        character: 'Киноплёнка под лампы накаливания. Огни тёплые, тени сине-зелёные, вокруг света красные ореолы.',
        goodFor: 'Ночной город, неон, витрины, заправки, огни в дождь.',
        careful: 'Днём без поправки синит. Яркие огни расплываются в красное — чистых светов не будет.',
        pair: 'Vision 2383 — плёнка прокатных копий: глубокий чёрный, плотный цвет.',
        grainNote: 'Заметное: это плёнка на 500 единиц, которую снимают как 800.',
        haloNote: 'Главная примета. Сажевого слоя на подложке нет, и свет возвращается красно-оранжевым кольцом.',
        tryIt: 'Пуш +1 и радиус ореола ×2,00: кольца шире, ночь контрастнее.',
        honest: 'Собрана из Vision3 500T: это та же плёнка без сажевого слоя. Сила и цвет ореола подобраны на глаз; серое чуть холодит.'
      }
    },

    // Vision3 250D: flat, neutral daylight negative with huge highlight room; deep blacks come from the 2383 print
    {
      id: 'v3_250d', name: 'Kodak Vision3 250D', short: 'V3 250D', code: 'VISION3 250D',
      group: 'cine', type: 'negative', iso: 250,
      paper: 'v2383', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.47, 0.47, 0.47], toe: [-1.56, -1.56, -1.56], toeK: 6.3, shoulderK: 4.7,
               range: [1.78, 1.78, 1.78], speed: [0, 0, 0] },
      sens: [[0.95, 0.06, -0.01], [-0.044, 1.004, 0.04], [-0.025, 0.09, 0.935]],
      couple: { sat: 0.91 },
      cast: [0, 0, 0],
      grain: { size: 0.9, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.17, grainSize: 1, halation: 0.05, halationRadius: 0.8, bloom: 0.12 },
      label: {
        character: 'Дневная киноплёнка: ровная, нейтральная, с большим запасом в светах. Чёрный ей даёт печать на 2383.',
        goodFor: 'Дневной свет, пейзаж, люди — всё, что хочется снять как кино.',
        careful: 'Сама по себе мягкая и бледная. На фотобумаге скучнеет: ей нужна киношная печать.',
        pair: 'Vision 2383. Жёстче и плотнее — Vision 2393.',
        grainNote: 'Мелкое и ровное.',
        haloNote: 'Почти нет: сажевый слой на подложке гасит отражения.',
        tryIt: 'Vision 2393 вместо 2383: чёрный глубже, цвет плотнее — парадная копия.',
        honest: 'Кривая — по паспорту Kodak и открытым профилям, печать на 2383 — тоже. Цвет сведён на глаз.'
      }
    },

    // Vision3 500T: the softest cine negative, tungsten balance (a cool cast, plain on a grey card), clean lights: remjet, no halo
    {
      id: 'v3_500t', name: 'Kodak Vision3 500T', short: 'V3 500T', code: 'VISION3 500T',
      group: 'cine', type: 'negative', iso: 500,
      paper: 'v2383', papers: ['portra_endura', 'edge', 'crystal', 'endura_premier', 'v2383', 'v2393'],
      curve: { gamma: [0.459, 0.455, 0.451], toe: [-1.63, -1.63, -1.63], toeK: 6.5, shoulderK: 4.9,
               range: [1.75, 1.74, 1.72], speed: [0, 0, 0] },
      sens: [[0.95, 0.06, -0.01], [-0.044, 1.004, 0.04], [-0.025, 0.09, 0.935]],
      couple: { sat: 0.94 },
      cast: [-0.03, 0, 0.04],
      grain: { size: 1.05, chroma: 0.6 },
      halation: { tint: [1, 0.3, 0.05] },
      defaults: { grain: 0.2, grainSize: 1, halation: 0.05, halationRadius: 0.8, bloom: 0.12 },
      label: {
        character: 'Ночная киноплёнка под лампы: мягкая, с прохладными тенями и спокойным цветом.',
        goodFor: 'Вечер, интерьеры, огни города — когда нужна чистая картинка без ореолов.',
        careful: 'При дневном свете холодит. Контраста от неё не жди: его даёт печать.',
        pair: 'Vision 2383. Для плотной картинки — Vision 2393.',
        grainNote: 'Умеренное; для 500 единиц тонкое.',
        haloNote: 'Почти нет. Нужны красные кольца — бери CineStill 800T.',
        tryIt: 'Тепло +20: огни и кожа потеплеют, а ночь останется ночью.',
        honest: 'Мягкий наклон — из паспорта Kodak на негатив 5219 и открытых профилей. Холодок добавлен на глаз: серая карта на отпечатке слегка синит.'
      }
    },

    // ---- Slide (reversal) film: projected as it is, no paper -------------------------------
    // The three layers of a slide share one curve (gamma, range, speed). There is no print step to
    // balance them, so any difference would tint grey as soon as «Насыщенность» or «Пуш» moves.

    // Velvia 50: the steepest and most saturated; dense greens, strong reds and magentas, tanned skin going red, deep black
    {
      id: 'velvia50', name: 'Fujichrome Velvia 50', short: 'Velvia 50', code: 'VELVIA 50',
      group: 'slide', type: 'slide', iso: 50,
      paper: null, papers: [],
      curve: { gamma: [1.91, 1.91, 1.91], toe: [-1.5, -1.5, -1.5], toeK: 2.5, shoulderK: 5,
               range: [3.55, 3.55, 3.55], speed: [-0.032, -0.032, -0.032] },
      sens: [[1.08, -0.08, 0], [-0.12, 1.12, 0], [-0.025, 0.07, 0.955]],
      couple: { sat: 1.03 },
      cast: [0, 0, 0],
      grain: { size: 0.7, chroma: 0.5 },
      halation: { tint: [1, 0.15, 0.02] },
      defaults: { grain: 0.3, grainSize: 1, halation: 0.15, halationRadius: 1, bloom: 0.06 },
      label: {
        character: 'Самая насыщенная. Густая зелень, сильные красные и пурпурные, глубокий чёрный.',
        goodFor: 'Пейзаж на рассвете и закате, осень, цветы, вода.',
        careful: 'Смуглая и загорелая кожа краснеет, света выгорают сразу, тени проваливаются. Ошибку в полступени уже видно.',
        pair: 'Бумаги нет. Кадр вышел тёмным — прибавь «Лампу».',
        grainNote: 'Очень мелкое: на экране его почти не видно.',
        haloNote: 'Слабый и узкий.',
        tryIt: 'Экспозиция −0,30 EV: цвет ещё плотнее, а небо не выгорит.',
        honest: 'Открытой кривой Velvia 50 нет: за основу взята Velvia 100. Краснеющая кожа и глубокий чёрный добавлены на глаз.'
      }
    },

    // Provia 100F: the neutral slide; moderate slide contrast, clean colour without excess, greys that stay grey
    {
      id: 'provia100f', name: 'Fujichrome Provia 100F', short: 'Provia 100', code: 'PROVIA 100F',
      group: 'slide', type: 'slide', iso: 100,
      paper: null, papers: [],
      curve: { gamma: [1.5, 1.5, 1.5], toe: [-1.5, -1.5, -1.5], toeK: 3, shoulderK: 5,
               range: [3, 3, 3], speed: [0.003, 0.003, 0.003] },
      sens: [[1, 0, 0], [-0.044, 1.024, 0.02], [-0.024, 0.05, 0.974]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 0.72, chroma: 0.5 },
      halation: { tint: [1, 0.15, 0.02] },
      defaults: { grain: 0.28, grainSize: 1, halation: 0.15, halationRadius: 1, bloom: 0.06 },
      label: {
        character: 'Нейтральный слайд: чистый цвет без перебора, умеренный контраст, серое остаётся серым.',
        goodFor: 'Всё, где важен верный цвет: одежда, предметы, архитектура, спокойный пейзаж.',
        careful: 'Запас в светах маленький, как у любого слайда: белое выгорает резко.',
        pair: 'Бумаги нет: слайд не печатают, его смотрят на просвет.',
        grainNote: 'Очень мелкое и ровное.',
        haloNote: 'Слабый и узкий.',
        tryIt: 'Экспозиция −0,70 EV и пуш +1: слайд плотнее и контрастнее — для серого дня.',
        honest: 'Тон — из паспорта Fujifilm и открытого профиля. Нейтральность выставлена на глаз.'
      }
    },

    // Ektachrome E100: clean and bright; neutral curve with a crisp highlight corner, clear whites, cool vivid blues
    {
      id: 'e100', name: 'Kodak Ektachrome E100', short: 'E100', code: 'E100',
      group: 'slide', type: 'slide', iso: 100,
      paper: null, papers: [],
      curve: { gamma: [1.55, 1.55, 1.55], toe: [-1.58, -1.58, -1.58], toeK: 3, shoulderK: 6,
               range: [3.2, 3.2, 3.2], speed: [0.002, 0.002, 0.002] },
      sens: [[1.02, 0, -0.02], [-0.044, 0.994, 0.05], [-0.024, 0.03, 0.994]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 0.72, chroma: 0.5 },
      halation: { tint: [1, 0.15, 0.02] },
      defaults: { grain: 0.28, grainSize: 1, halation: 0.15, halationRadius: 1, bloom: 0.06 },
      label: {
        character: 'Чистый современный слайд: белое остаётся белым, синие холодные и глубокие, цвет яркий и точный.',
        goodFor: 'Небо, вода, снег, город в ясный день, предметы.',
        careful: 'Пересвета не прощает: белое выгорает резко. Экспозицию ставь по светам.',
        pair: 'Бумага не нужна: что снято, то и видно.',
        grainNote: 'Очень мелкое.',
        haloNote: 'Слабый и узкий.',
        tryIt: 'Насыщенность +20: цвет становится праздничным, а белое остаётся белым.',
        honest: 'Кривая — по паспорту Kodak и открытому профилю. Чистый белый и холодные синие подобраны на глаз.'
      }
    },

    // Kodachrome 64: hard and dense; glowing reds and yellows, deep neutral blacks, a touch more halo
    {
      id: 'kodachrome64', name: 'Kodak Kodachrome 64', short: 'Kodachrome', code: 'KODACHROME 64',
      group: 'slide', type: 'slide', iso: 64,
      paper: null, papers: [],
      curve: { gamma: [1.7, 1.7, 1.7], toe: [-1.5, -1.5, -1.5], toeK: 3, shoulderK: 4.5,
               range: [3.2, 3.2, 3.2], speed: [-0.054, -0.054, -0.054] },
      sens: [[1.06, -0.04, -0.02], [-0.1, 1.08, 0.02], [-0.03, -0.03, 1.06]],
      couple: { sat: 0.93 },
      cast: [0, 0, 0],
      grain: { size: 0.8, chroma: 0.45 },
      halation: { tint: [1, 0.15, 0.02] },
      defaults: { grain: 0.37, grainSize: 1, halation: 0.3, halationRadius: 1, bloom: 0.07 },
      label: {
        character: 'Плотный, графичный слайд. Красные и жёлтые горят, чёрный глубокий.',
        goodFor: 'Репортаж, дорога, яркое солнце, красные машины и вывески.',
        careful: 'Контраст жёсткий: тени глухие, света короткие. В пасмурный день картинка тяжёлая.',
        pair: 'Бумаги нет. Такие слайды показывали через проектор.',
        grainNote: 'Мелкое, плотное и резкое.',
        haloNote: 'Умеренный: защита от ореолов у старой плёнки слабее.',
        tryIt: 'Виньетка 25 и тепло +10: кадр из старого журнала о путешествиях.',
        honest: 'Плёнку сняли с производства, проявить её больше негде. Характер — по старому паспорту Kodak и открытому профилю; цвет на глаз.'
      }
    },

    // ---- Black-and-white negative ----------------------------------------------------------

    // Tri-X 400: the hardest mid-tones here, deep blacks on a short toe, highlights easing off early, coarse sharp grain
    {
      id: 'trix400', name: 'Kodak Tri-X 400', short: 'Tri-X 400', code: 'TRI-X 400',
      group: 'bw', type: 'bw', iso: 400,
      paper: 'multigrade', papers: ['multigrade'],
      curve: { gamma: [0.8, 0.8, 0.8], toe: [-0.95, -0.95, -0.95], toeK: 5, shoulderK: 1.8,
               range: [2, 2, 2], speed: [0, 0, 0] },
      sens: [[0.3, 0.45, 0.25], [0.3, 0.45, 0.25], [0.3, 0.45, 0.25]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 1.4, chroma: 0 },
      halation: { tint: [1, 1, 1] },
      defaults: { grain: 0.6, grainSize: 1, halation: 0.35, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Классика репортажа: упругий контраст в полутонах, глубокий чёрный, крупное зерно.',
        goodFor: 'Улица, репортаж, портрет с характером, плохая погода.',
        careful: 'Тени короткие: без света проваливаются в чёрное. Гладкой картинки от неё не жди.',
        pair: 'Multigrade, градация 2–3. Выше — жёстче и графичнее.',
        grainNote: 'Крупное, резкое, знаменитое. Его не прячут.',
        haloNote: 'Белый, без цвета: вокруг ламп мягкое свечение.',
        tryIt: 'Пуш +1 и градация ~2½: жёсткий ночной репортаж с крупным зерном.',
        honest: 'Форма кривой — по паспорту Kodak: прямой участок и ранний загиб в светах. Контраст середины усилен на глаз; зерно и ореол — тоже на глаз.'
      }
    },

    // HP5 Plus: the long straight scale; gentler than Tri-X, open shadows, large but softer grain
    {
      id: 'hp5', name: 'Ilford HP5 Plus', short: 'HP5 Plus', code: 'HP5 PLUS',
      group: 'bw', type: 'bw', iso: 400,
      paper: 'multigrade', papers: ['multigrade'],
      curve: { gamma: [0.6, 0.6, 0.6], toe: [-1.15, -1.15, -1.15], toeK: 4, shoulderK: 3,
               range: [3.2, 3.2, 3.2], speed: [0, 0, 0] },
      sens: [[0.32, 0.44, 0.24], [0.32, 0.44, 0.24], [0.32, 0.44, 0.24]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 1.35, chroma: 0 },
      halation: { tint: [1, 1, 1] },
      defaults: { grain: 0.51, grainSize: 1, halation: 0.35, halationRadius: 1, bloom: 0.1 },
      label: {
        character: 'Мягче и ровнее Tri-X: длинная серая шкала, открытые тени, спокойный контраст.',
        goodFor: 'Портрет, пасмурный день, съёмка с рук при любом свете. Хорошо переносит пуш.',
        careful: 'При ровном свете выходит серой. Добавь градацию или пуш.',
        pair: 'Multigrade — родная бумага. Начни с градации 2½–3.',
        grainNote: 'Крупное, но мягче и рыхлее, чем у Tri-X.',
        haloNote: 'Белый, заметный вокруг ярких огней.',
        tryIt: 'Пуш +1: серые уплотнятся, зерно вырастет — плёнка оживёт.',
        honest: 'Кривая — по паспорту Ilford: почти прямая линия. Разница с Tri-X выставлена на глаз.'
      }
    },

    // T-Max 100: straight line with a crisp toe, deep clean shadows, very fine grain, less blue sensitivity
    {
      id: 'tmax100', name: 'Kodak T-Max 100', short: 'T-Max 100', code: 'T-MAX 100',
      group: 'bw', type: 'bw', iso: 100,
      paper: 'multigrade', papers: ['multigrade'],
      curve: { gamma: [0.63, 0.63, 0.63], toe: [-1.05, -1.05, -1.05], toeK: 7, shoulderK: 3,
               range: [3.4, 3.4, 3.4], speed: [0, 0, 0] },
      sens: [[0.34, 0.5, 0.16], [0.34, 0.5, 0.16], [0.34, 0.5, 0.16]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 0.75, chroma: 0 },
      halation: { tint: [1, 1, 1] },
      defaults: { grain: 0.26, grainSize: 1, halation: 0.22, halationRadius: 1, bloom: 0.08 },
      label: {
        character: 'Современная, чистая, резкая: ровная шкала, глубокие тени, зерна почти нет. Синее чуть темнее обычного.',
        goodFor: 'Пейзаж, архитектура, студия — всё, где нужны деталь и чистый тон.',
        careful: 'Характера сама не добавит: картинка может выйти стерильной. Нужен нерв — подними градацию.',
        pair: 'Multigrade, градация 2–3.',
        grainNote: 'Очень мелкое и ровное. На большом формате его не найти.',
        haloNote: 'Слабый, белый.',
        tryIt: 'Градация ~3 и зерно 15: чистый графичный отпечаток.',
        honest: 'Кривая — по паспорту Kodak. Чувствительность к синему убавлена на глаз, по описанию плёнки.'
      }
    },

    // Acros II: upswept curve (bright clean highlights, deep blacks), reds rendered darker, the finest grain here
    {
      id: 'acros2', name: 'Fujifilm Neopan Acros II', short: 'Acros II', code: 'ACROS II',
      group: 'bw', type: 'bw', iso: 100,
      paper: 'multigrade', papers: ['multigrade'],
      curve: { gamma: [0.8, 0.8, 0.8], toe: [-0.75, -0.75, -0.75], toeK: 2.5, shoulderK: 3,
               range: [3, 3, 3], speed: [0, 0, 0] },
      sens: [[0.22, 0.5, 0.28], [0.22, 0.5, 0.28], [0.22, 0.5, 0.28]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 0.7, chroma: 0 },
      halation: { tint: [1, 1, 1] },
      defaults: { grain: 0.28, grainSize: 1, halation: 0.22, halationRadius: 1, bloom: 0.08 },
      label: {
        character: 'Тонкая и звонкая: глубокий чёрный, яркие чистые света, зерна не видно. Красное темнее обычного.',
        goodFor: 'Пейзаж, архитектура, длинные выдержки, вода и туман.',
        careful: 'Губы и румянец темнеют, кожа выходит плотной. Следи за светами: они яркие.',
        pair: 'Multigrade, градация 2. Контраста у плёнки хватает своего.',
        grainNote: 'Едва заметное — самое мелкое из чёрно-белых здесь.',
        haloNote: 'Слабый, белый.',
        tryIt: 'Градация ~3: чёрный глубже, света ярче — плотная графика.',
        honest: 'Кривая — по паспорту Fujifilm: она загибается вверх, поэтому света яркие. Чувствительность к красному убавлена на глаз.'
      }
    },

    // Double-X 5222: cinema black-and-white; long soft highlights, dense shadows, wide white halo, bloom
    {
      id: 'doublex', name: 'Kodak Double-X 5222', short: 'Double-X', code: 'DOUBLE-X',
      group: 'bw', type: 'bw', iso: 250,
      paper: 'multigrade', papers: ['multigrade'],
      curve: { gamma: [0.74, 0.74, 0.74], toe: [-1.1, -1.1, -1.1], toeK: 7, shoulderK: 1.5,
               range: [1.8, 1.8, 1.8], speed: [0, 0, 0] },
      sens: [[0.29, 0.43, 0.28], [0.29, 0.43, 0.28], [0.29, 0.43, 0.28]],
      couple: { sat: 1 },
      cast: [0, 0, 0],
      grain: { size: 1.3, chroma: 0 },
      halation: { tint: [1, 1, 1] },
      defaults: { grain: 0.48, grainSize: 1, halation: 0.38, halationRadius: 1.2, bloom: 0.16 },
      label: {
        character: 'Чёрно-белая киноплёнка: мягкие света, плотные тени и свечение вокруг ламп.',
        goodFor: 'Ночь, интерьеры, портрет у окна, дождь — всё, что просится в нуар.',
        careful: 'Тени закрываются рано: без света детали в них тонут. Света мягкие, без блеска.',
        pair: 'Multigrade. Попробуй градацию ~3: тени станут глубже.',
        grainNote: 'Крупное и живое: ровного серого у неё не бывает.',
        haloNote: 'Сильный, широкий, белый: каждый огонь в мягком облаке.',
        tryIt: 'Свечение 40 и формат «полукадр»: ночная сцена из старого кино.',
        honest: 'Паспорт Kodak даёт только наклон кривой. Мягкие света и глубокие тени добавлены на глаз, как и зерно с ореолом.'
      }
    }
  ];

  // ===========================================================================
  // Print media
  // ===========================================================================

  var papers = [
    // the softest colour paper: gentle mid-tones, a slightly warm white
    {
      id: 'portra_endura', name: 'Kodak Portra Endura', short: 'Endura', code: 'ENDURA',
      gamma: 2.34, range: 2.1, toeK: 4, shoulderK: 3.5, blackComp: 0.7,
      tone: [1, 1, 1], base: [1, 0.997, 0.991],
      hardness: 1, bw: false,
      note: 'Мягкая портретная бумага. Бережёт кожу и света.'
    },

    // minilab paper: a little harder, the thinnest black of the papers
    {
      id: 'edge', name: 'Kodak Ektacolor Edge', short: 'Edge', code: 'EDGE',
      gamma: 2.48, range: 2, toeK: 4, shoulderK: 4, blackComp: 0.6,
      tone: [1, 1, 1], base: [1, 0.997, 0.99],
      hardness: 2, bw: false,
      note: 'Бумага минилабов. Те самые отпечатки 10 × 15.'
    },

    // Fuji paper: harder, clean slightly cool white, deeper black
    {
      id: 'crystal', name: 'Fujicolor Crystal Archive', short: 'Crystal', code: 'CRYSTAL',
      gamma: 2.56, range: 2.2, toeK: 4.5, shoulderK: 4, blackComp: 0.75,
      tone: [1, 1, 1], base: [0.992, 0.998, 1],
      hardness: 3, bw: false,
      note: 'Бумага Fujifilm: плотнее, белый чистый и чуть холодный.'
    },

    // the hardest of the photo papers: deep black, warm white
    {
      id: 'endura_premier', name: 'Kodak Endura Premier', short: 'Premier', code: 'PREMIER',
      gamma: 2.87, range: 2.25, toeK: 4, shoulderK: 4.5, blackComp: 0.8,
      tone: [1, 1, 1], base: [1, 0.996, 0.987],
      hardness: 4, bw: false,
      note: 'Плотная и звонкая: глубокий чёрный, тёплый белый.'
    },

    // cinema print film: steep, very deep blacks with a cool tint, long soft highlights
    {
      id: 'v2383', name: 'Kodak Vision 2383', short: 'Vision 2383', code: '2383',
      gamma: 3.5, range: 3.3, toeK: 3, shoulderK: 3, blackComp: 0.5,
      tone: [0.975, 0.99, 1], base: [1, 0.996, 0.98],
      hardness: 5, bw: false,
      note: 'Киноплёнка для прокатных копий. Глубокий чёрный, плотный цвет.'
    },

    // the harder cinema print film: still deeper blacks, more contrast and colour
    {
      id: 'v2393', name: 'Kodak Vision Premier 2393', short: 'Vision 2393', code: '2393',
      gamma: 4, range: 4, toeK: 2.8, shoulderK: 3, blackComp: 0.5,
      tone: [0.975, 0.99, 1], base: [1, 0.996, 0.98],
      hardness: 6, bw: false,
      note: 'Прокатная копия пожёстче: чёрный ещё глубже, цвет плотнее.'
    },

    // variable-contrast black-and-white paper; grade 0 of the engine is about Harman grade 2 (ISO R 110)
    {
      id: 'multigrade', name: 'Ilford Multigrade', short: 'Multigrade', code: 'MULTIGRADE',
      gamma: 2.3, range: 2.1, toeK: 3.5, shoulderK: 4, blackComp: 0.9,
      tone: [1, 1, 1], base: [1, 1, 1],
      hardness: 3, bw: true,
      note: 'Чёрно-белая бумага с переменным контрастом. Градацию выбираешь ты.'
    }
  ];

  function byId(list, id) {
    for (var i = 0; i < list.length; i++) if (list[i].id === id) return list[i];
    return null;
  }

  FilmLab.films = films;
  FilmLab.papers = papers;
  /** The film record with this id, or null. */
  FilmLab.filmById = function (id) { return byId(films, id); };
  /** The print-medium record with this id, or null. */
  FilmLab.paperById = function (id) { return byId(papers, id); };

  // For Node: require('./films.js') returns the same object as the global.
  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
