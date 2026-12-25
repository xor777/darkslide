/*
 * Darkslide — js/copy.js: every word, number format and icon of the interface.
 *
 * Pure data and pure functions. Loads as a classic script after engine.js and films.js, and in
 * Node; nothing here touches the DOM. All visible text of the page comes from this file
 * (spec section 11): a module that needs a new string adds it to the deck below under a new
 * id, in the same voice («ты», imperative singular, short; never «мы»; no gendered past tense).
 *
 * PUBLIC, under FilmLab.ui (UI):
 *
 *   UI.t(id, vars) -> string
 *       The string with this id; {name} is replaced by vars.name. An unknown id returns the
 *       id itself and logs one console.warn (once per id).
 *   UI.has(id) -> boolean                     is there such a string (no warning)
 *   UI.paras(id) -> string[]                  a long text split into its paragraphs
 *   UI.copy.thin                              the space before «%» and «EV»: U+202F. If the
 *                                             fonts lack the glyph, set it to '\u00A0' before
 *                                             the first render: UI.t and UI.fmt follow it
 *   UI.copy.ids() -> string[]                 every id of the deck
 *   UI.copy.max(id) -> number | 0             the longest text the slot holds, in characters
 *                                             (the Max column of spec section 11); 0: no limit
 *
 *   Values are the SHOWN values of a control, in the units the user sees (see controls.js):
 *   density = −print, lamp = +print, paper = a paper id or record, film = a film id or record.
 *   'film' (the frame's film, a record or an id) picks the face of the controls that change
 *   with the film type: temp is «Тепло» or, for black-and-white, «Фильтр»; grade is «Контраст»
 *   or «Градация».
 *
 *   UI.fmt.read(id, v, film, touched) -> { num, word }
 *       The readout of «окно»: the number part and the direction word ('' when there is
 *       none). «+0,30 EV» + '', «+12» + «теплее», «~2½» + «нормальная», «35 мм» + ''.
 *       touched matters only for the five film-given controls (grain, grainSize, halation,
 *       halationRadius, bloom): pass false for an untouched value and the word is
 *       «как у плёнки»; true or nothing: no word. (UI.state.read(id) does this for the
 *       current frame.)
 *   UI.fmt.cell(id, v, film) -> string        the number part alone, as in the cells:
 *                                             «+0,30», «80 %», «~2½», «35 мм», «×1,40»,
 *                                             a paper's or a film's short name
 *   UI.fmt.code(id, v, film) -> string        the item of the edge formula, capitals:
 *                                             «ЭКСП +0,30», «СИЛА 80», «ФОРМАТ 6×7»,
 *                                             a paper's or a film's code
 *   UI.fmt.name(id, film) -> string           the name alone in capitals, for tags:
 *                                             «ЗЕРНО», «ЭКСП», «ФИЛЬТР»
 *   UI.fmt.range(id, film) -> { min, max }    the ends of the scale as text, for the keypad
 *                                             («от −3 до +3») and the limit note
 *   UI.fmt.number(v, decimals, signed) -> string   decimal comma, minus U+2212, zero is «0»,
 *                                             «+» on positive values when signed
 *   UI.fmt.half(h) -> string                  a half grade: 2.5 -> «2½», 0.5 -> «½», 0 -> «0»
 *   UI.label(id, film) -> string              the label of a control as shown: «Тепло» or
 *                                             «Фильтр», «Контраст» or «Градация», …
 *
 *   UI.icon(name) -> string                   inline SVG markup, stroke currentColor, 1.5 px,
 *                                             round caps. Names and boxes: reset, undo, redo,
 *                                             more, close, back, backspace (20 x 20), plus,
 *                                             minus (14 x 14), arrow (12 x 8), proba (20 x 14),
 *                                             keys-left, keys-right, keys-up, keys-down
 *                                             (14 x 12), notch (10 x 6), mark (24 x 12, the
 *                                             maker's mark: uses var(--tick) and var(--safe)).
 *                                             An unknown name gives '' and one console.warn
 *   UI.curveGlyph(rank, n) -> string          the 20 x 16 curve of a paper tile (spec 5.5):
 *                                             rank 0 is the softest of n papers
 *
 * Typography of the deck: minus U+2212, «×» U+00D7, «ё», «ёлочки»; U+202F before % and EV;
 * U+00A0 before «—», after one-letter words, between a number and its unit and around «×»
 * in sizes. The source below is typed with ordinary spaces where a rule can place them.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};
  var UI = FilmLab.ui = FilmLab.ui || {};

  var THIN = '\u202F';      // before % and EV
  var NBSP = '\u00A0';
  var MINUS = '\u2212';
  var TIMES = '\u00D7';

  // ===========================================================================
  // The deck
  // ===========================================================================

  var DECK = {};
  var MAX = {};

  // The spaces a rule can place: before the dash, after a one-letter word, before % and EV.
  function typeset(s) {
    s = s.replace(/ \u2014/g, NBSP + '\u2014');
    // twice: «и в полную» holds two one-letter words in a row
    for (var i = 0; i < 2; i++) {
      s = s.replace(/(^|[ \u00A0\n«„(])([ВКСОУИАвксоуиа]) /g, '$1$2' + NBSP);
    }
    s = s.replace(/ %/g, THIN + '%').replace(/ EV/g, THIN + 'EV');
    return s;
  }

  // put(max, { id: text }): max is the longest text the slot holds (0: no limit).
  function put(max, entries) {
    for (var id in entries) {
      DECK[id] = typeset(entries[id]);
      MAX[id] = max;
    }
  }

  put(9, { 'app.name': 'Darkslide' });
  put(10, { 'top.frame': 'Кадр', 'top.save': 'Сохранить', 'top.more': 'Ещё' });
  put(10, { 'plate.print': 'Печатаю…', 'plate.pack': 'Сжимаю…', 'plate.confirm': 'Подтверди…', 'plate.done': 'Готово' });
  put(10, { 'win.was': 'Было', 'win.about': 'О плёнке', 'win.strength': 'Сила {n} %' });
  put(8, {
    'place.film': 'Плёнка', 'place.light': 'Свет', 'place.dev': 'Проявка', 'place.print': 'Печать',
    'place.projector': 'Проектор', 'place.texture': 'Фактура'
  });

  // Controls: labels (at most 12 characters), direction words (at most 12), format names.
  put(12, {
    'ctl.film': 'Плёнка', 'ctl.strength': 'Сила',
    'ctl.exposure': 'Экспозиция', 'ctl.temp': 'Тепло', 'ctl.filter': 'Фильтр', 'ctl.tint': 'Оттенок',
    'ctl.push': 'Пуш', 'ctl.chroma': 'Насыщенность',
    'ctl.paper': 'Бумага', 'ctl.density': 'Плотность', 'ctl.grade': 'Контраст', 'ctl.gradation': 'Градация',
    'ctl.lamp': 'Лампа',
    'ctl.grain': 'Зерно', 'ctl.grainSize': 'Формат', 'ctl.halation': 'Ореол', 'ctl.halationRadius': 'Радиус',
    'ctl.bloom': 'Свечение', 'ctl.vignette': 'Виньетка',
    // the one name that is shortened in capitals (formula and tags)
    'ctl.exposure.code': 'ЭКСП'
  });
  put(12, {
    'word.temp.plus': 'теплее', 'word.temp.minus': 'холоднее',
    'word.filter.plus': 'жёлтый', 'word.filter.minus': 'синий',
    'word.tint.plus': 'пурпурнее', 'word.tint.minus': 'зеленее',
    'word.push.plus': 'пуш', 'word.push.minus': 'пулл', 'word.push.zero': 'норма',
    'word.chroma.plus': 'гуще', 'word.chroma.minus': 'бледнее',
    'word.density.plus': 'плотнее', 'word.density.minus': 'светлее',
    'word.grade.plus': 'жёстче', 'word.grade.minus': 'мягче',
    'word.lamp.plus': 'ярче', 'word.lamp.minus': 'тусклее',
    'word.film': 'как у плёнки',
    'word.soft': 'мягкая', 'word.normal': 'нормальная', 'word.hard': 'жёсткая'
  });
  put(8, {
    'fmt.67': '6' + TIMES + '7', 'fmt.645': '6' + TIMES + '4,5', 'fmt.35': '35' + NBSP + 'мм',
    'fmt.half': 'полукадр', 'fmt.110': '110'
  });

  put(44, { 'slide.note': 'Слайд не печатают — его смотрят на просвет.' });
  put(5, { 'cell.proba': 'Проба', 'strip.all': 'Все' });
  put(6, { 'kp.reset': 'Сброс', 'kp.cancel': 'Отмена', 'kp.done': 'Готово' });
  put(18, { 'kp.range': 'от {min} до {max}' });
  put(5, { 'fine.tag': 'ТОНКО' });
  put(24, { 'tag.was': 'БЫЛО', 'tag.without': 'БЕЗ: {NAME}', 'tag.proba': 'ПРОБА: {CODE}', 'tag.zoom': '{n} %',
            'tag.shown': '{NAME}: {VALUE}' });      // a hold on «Сила», «Формат», «Бумага» names what is shown (finding D14)
  put(22, { 'stage.restoring': 'Возвращаю картинку…', 'stage.opening': 'Открываю…', 'stage.drop': 'Отпусти — проявлю' });
  put(70, { 'stage.nogl': 'Этому браузеру не хватает WebGL' + NBSP + '2. Открой макет в свежем Chrome.' });

  put(44, {
    'hint.hold': 'Подержи кадр — увидишь, как было.',
    'hint.fine': 'Тяни за число — в десять раз тоньше.',
    'hint.reset': 'Коснись линейки дважды — число вернётся.',
    'hint.face.grain': 'Коснись ещё раз — там формат плёнки.',
    'hint.face.halation': 'Коснись ещё раз — там радиус ореола.',
    'hint.peek': 'Подержи плёнку — примеришь, не меняя.',
    'hint.hide': 'Коснись кадра — останется только он.',
    'hint.cell': 'Подержи ручку — увидишь кадр без неё.',
    'hint.grain': 'О зерне суди при 100 %: дважды по кадру.',
    // the first turn of a two-faced cell, when the hint «face» was not shown yet (finding D12)
    'hint.turned.grain': 'Здесь формат плёнки. Ещё раз — снова зерно.',
    'hint.turned.halation': 'Здесь радиус ореола. Ещё раз — снова ореол.'
  });

  // {step} is a history label; its arrow is drawn as SVG (UI.undoLine gives the parts)
  put(44, { 'undo.undo': 'Отменено: {step}', 'undo.redo': 'Возвращено: {step}' });
  put(34, {
    'step.value': '{label} {from} \u2192 {to}',
    'step.film': 'Плёнка {short}', 'step.paper': 'Бумага {short}', 'step.own': 'Своя {n}',
    'step.paste': 'Рецепт из текста', 'step.open': 'Кадр открыт'
  });
  put(18, {
    'reset.light': 'Свет сброшен', 'reset.dev': 'Проявка сброшена', 'reset.print': 'Печать сброшена',
    'reset.projector': 'Проектор сброшен', 'reset.texture': 'Фактура сброшена',
    'reset.strength': 'Сила сброшена', 'reset.all': 'Поправки сброшены'
  });
  put(9, { 'act.undo': 'Вернуть', 'act.retry': 'Ещё раз', 'act.save': 'Сохранить' });
  put(28, { 'strip.on': '{short} — на ленте', 'strip.off': '{short} убрана с ленты' });
  put(22, { 'own.name': 'Своя {n}', 'own.saved': 'Сохранена: {name}', 'own.deleted': '{name} удалена' });
  put(22, { 'limit': 'Предел шкалы: {v}' });
  put(44, { 'copy.ok': 'Рецепт скопирован.', 'copy.fail': 'Не вышло. Текст выделен — скопируй его.' });
  put(40, {
    'paste.ok': 'Рецепт применён.', 'paste.skipped': 'Не разобрано строк: {n}.',
    'paste.fail': 'Не получилось разобрать рецепт.'
  });
  put(30, { 'save.ok': 'Сохранено: {w}' + NBSP + TIMES + NBSP + '{h}, {type}', 'save.stopped': 'Печать остановлена.' });
  put(32, { 'save.declined': 'Сохранение отменено. Файл готов' });
  put(30, { 'save.rate': 'Слишком часто. Подожди немного' });
  put(42, { 'save.large': 'Файл слишком большой. Уменьши в «Ещё».' });
  put(42, { 'save.nohost': 'Здесь не сохранить. Открой в браузере.' });
  put(0, { 'save.nohost.more': 'Здесь файл не сохранить. Открой макет в браузере или на компьютере.' });
  put(18, { 'save.fail': 'Не вышло сохранить' });
  put(42, {
    'open.type': 'Файл не открылся. Подойдут JPEG и PNG.',
    'open.heavy': 'Файл больше 40' + NBSP + 'МБ — для макета много.',
    'open.big': 'Кадр больше 64' + NBSP + 'Мп — для макета много.'
  });
  put(44, { 'open.reduced': 'Для макета фото уменьшено: {w}' + NBSP + TIMES + NBSP + '{h}.' });
  put(44, { 'hot.own': 'Страница обновилась. Открой фото заново.' });
  put(42, { 'src.lost': 'Фото потерялось. Открой его заново.', 'ctx.fail': 'Картинка не вернулась. Обнови страницу.' });
  put(32, { 'fs.fail': 'Здесь на весь экран не раскрыть.' });

  put(12, { 'frames.title': 'Кадр', 'frames.own': 'Своё фото', 'frames.open': 'Открыть фото' });
  put(42, {
    'frames.cap': 'JPEG или PNG. Файл остаётся на устройстве.',
    'frames.one': 'Своё фото одно: новое заменит прежнее.'
  });
  put(18, { 'frames.size': '{w}' + NBSP + TIMES + NBSP + '{h}' });

  put(18, {
    'films.title': 'Все плёнки',
    'films.tab.neg': 'НЕГ', 'films.tab.cine': 'КИНО', 'films.tab.slide': 'СЛАЙД', 'films.tab.bw': 'Ч/Б',
    'films.tab.own': 'СВОИ',
    'films.save': 'Сохранить как свою', 'films.motif': 'по мотивам',
    'films.strip.add': 'На ленту', 'films.strip.on': 'На ленте',
    'films.delete': 'Удалить', 'films.close': 'Закрыть'
  });
  put(44, { 'films.empty': 'Что получилось — сохрани и держи под рукой.' });

  // «Этикетка»: row names, group words, the honesty line, the sentences of «В этом кадре»
  put(18, {
    'label.title': 'Этикетка',
    'label.character': 'Характер', 'label.goodFor': 'Хороша для', 'label.careful': 'Осторожно',
    'label.pair': 'Пара', 'label.grainNote': 'Зерно', 'label.haloNote': 'Ореол',
    'label.tryIt': 'Попробуй', 'label.honest': 'Честно', 'label.here': 'В этом кадре',
    'label.group.neg': 'НЕГАТИВ', 'label.group.cine': 'КИНОНЕГАТИВ', 'label.group.slide': 'СЛАЙД',
    'label.group.bw': 'Ч/Б НЕГАТИВ'
  });
  put(0, {
    'label.facts': 'ISO {iso} · {group}',
    'label.motif': 'по мотивам · подобрано на глаз, не по замерам',
    'label.fact.usual': 'Бумага — {short}, как обычно.',
    'label.fact.hand': 'Бумага — {short}, выбрана тобой.',
    'label.fact.slide': 'Без бумаги: слайд смотрят на просвет.',
    'label.fact.strength': 'Сила {n} %.',
    'label.fact.changed': '{name} {v} вместо {d}.',
    'label.fact.rest': 'Остальное — как у плёнки.',
    'label.fact.rest.more': 'Остальные поправки — в рецепте.'      // while push, density, vignette … are changed (finding D26)
  });
  // paper tiles: two words per paper; a paper without an entry shows its name alone
  put(18, {
    'paper.portra_endura': 'мягкая, портретная', 'paper.edge': 'альбомная, лёгкая',
    'paper.crystal': 'чистая, прохладная', 'paper.endura_premier': 'плотная, звонкая',
    'paper.v2383': 'кино, глубокая', 'paper.v2393': 'кино, жёсткая'
  });

  put(26, {
    'recipe.title': 'Рецепт', 'recipe.head': 'Darkslide · рецепт',
    'recipe.frame': 'Свет — в рецепт не входит',
    'recipe.frame.old': 'Кадр — в рецепт не входит',       // the caption of the first draft: the parser still skips it in a pasted text
    'recipe.head.old': 'Проявка · рецепт',                  // the header before the app had its name: skipped in a pasted text too
    'recipe.copy': 'Скопировать', 'recipe.paste': 'Вставить рецепт',
    'recipe.apply': 'Применить', 'recipe.cancel': 'Отмена',
    'recipe.placeholder': 'Вставь сюда текст рецепта'
  });
  put(12, { 'history.title': 'История' });

  put(40, {
    'more.title': 'Ещё', 'more.recipe': 'Рецепт', 'more.history': 'История',
    'more.resetPlace': 'Сбросить: {place}',
    'more.size': 'Размер файла', 'more.type': 'Формат файла', 'more.type.jpeg': 'JPEG', 'more.type.png': 'PNG',
    'more.size.tile': '{w}' + NBSP + TIMES + NBSP + '{h}',
    'more.mock': 'Только в макете',
    'more.ruler': 'Линейка', 'more.ruler.tape': 'едет лента', 'more.ruler.needle': 'едет стрелка',
    'more.click': 'Щелчок на засечке', 'more.on': 'вкл', 'more.off': 'выкл',
    'more.hist': 'Гистограмма',
    'more.fs': 'На весь экран', 'more.fs.exit': 'Выйти из полного экрана',
    'more.speed': 'Скорость: {a}' + NBSP + 'мс кадр · {b}' + NBSP + 'мс миниатюра', 'more.speed.none': '—',
    'more.speed.wait': 'Скорость: потяни линейку — измерю',
    'more.resetAll': 'Сбросить поправки',
    'more.font': 'Шрифт', 'more.font.100': '100 %', 'more.font.115': '115 %', 'more.font.130': '130 %',
    'more.check': 'Проверка',
    'more.how': 'Как это устроено', 'more.honest': 'Честно о плёнках', 'more.back': 'Назад'
  });
  put(66, {
    'more.grain': 'В уменьшенном файле зерно считается под его размер.',
    'more.slow': 'Пока линейка движется, кадр грубее: ' + TIMES + '{r} вместо ' + TIMES + '{n}. Так плавнее.'
  });
  put(80, { 'check.line': 'Сорвано жестов: {a} · Отменено за 3' + NBSP + 'с: {b} · Сохранений вслед за касанием: {c}' });
  // #keys shows «← → значение · ↑ ↓ ручка · пробел — было», the arrows as SVG: the three
  // pieces are separate ids, keys.line is the whole line without the arrows
  put(40, {
    'keys.line': 'значение · ручка · пробел — было',
    'keys.value': 'значение', 'keys.control': 'ручка', 'keys.was': 'пробел — было'
  });

  // names for assistive technology (aria-label) of the controls that are drawn as icons
  put(24, {
    'aria.reset': 'Сбросить', 'aria.undo': 'Отменить', 'aria.redo': 'Повторить',
    'aria.minus': 'Меньше', 'aria.plus': 'Больше', 'aria.back': 'Назад', 'aria.backspace': 'Стереть',
    'aria.sign': 'Сменить знак', 'aria.zoom': 'Показать кадр целиком',
    'sheet.close': 'Закрыть'                 // the close button in the head of a sheet
  });

  // long texts: paragraphs are separated by a line break (UI.paras splits them)
  put(0, {
    'how.text': [
      'Кадр проходит путь отпечатка: плёнка, свет, проявка, печать, фактура. Всё считается на этом устройстве; фото никуда не уходит.',
      'Четыре жеста на всё. Коснись — выберешь. Тяни линейку — изменишь, тяни за число — в десять раз тоньше. Подержи кадр — увидишь, как было; подержи ручку или место — увидишь кадр без них. Коснись линейки дважды — число вернётся.',
      'Поправки, лента и свои рецепты сохраняются сами. Своё фото и история шагов живут, пока открыта страница. Исходник остаётся нетронутым.',
      'О зерне суди при 100 %: коснись кадра дважды.',
      'В макете нет кадрирования, масок, RAW и рамок. Файл сохраняется без данных съёмки (EXIF).'
    ].join('\n'),
    'honest.text': [
      'Плёнки и бумаги здесь — «по мотивам». Характер собран по паспортам производителей и открытым описаниям и подобран на глаз: это не замеры и не профили настоящих эмульсий. Поэтому перед названием плёнки стоит «~».',
      'Градация чёрно-белой бумаги показана приблизительно — поэтому перед числом стоит «~».',
      'Миниатюры считаются без зерна и в полную силу.',
      'На очень плотных экранах 100 % чуть мягче настоящего: ради скорости макет рисует не во всю плотность экрана.',
      'Три пробных кадра нарисованы, а не сняты: на своём фото плёнка видна вернее.',
      'Названия плёнок и бумаг принадлежат их владельцам.'
    ].join('\n')
  });

  // ===========================================================================
  // UI.t
  // ===========================================================================

  var warned = {};
  function warnOnce(key, text) {
    if (warned[key]) return;
    warned[key] = true;
    if (typeof console !== 'undefined' && console.warn) console.warn('[darkslide] ' + text);
  }

  // The deck holds U+202F; a page whose fonts lack it swaps UI.copy.thin once.
  function thin(s) {
    var t = UI.copy.thin;
    return (t === THIN || s.indexOf(THIN) < 0) ? s : s.split(THIN).join(t);
  }

  function t(id, vars) {
    var s = DECK[id];
    if (s === undefined) {
      warnOnce('t:' + id, 'copy: no string with the id "' + id + '"');
      return String(id);
    }
    if (vars) {
      s = s.replace(/\{(\w+)\}/g, function (whole, name) {
        return vars[name] === undefined || vars[name] === null ? whole : String(vars[name]);
      });
    }
    return thin(s);
  }

  UI.copy = {
    thin: THIN,
    ids: function () { return Object.keys(DECK); },
    max: function (id) { return MAX[id] || 0; }
  };
  UI.t = t;
  UI.has = function (id) { return DECK[id] !== undefined; };
  UI.paras = function (id) { return t(id).split('\n'); };

  // ===========================================================================
  // Numbers
  // ===========================================================================

  // Decimal comma, minus U+2212, zero is «0» without a sign, «+» on positive values of signed scales.
  function number(v, decimals, signed) {
    var k = Math.pow(10, decimals || 0);
    var r = Math.round(Number(v) * k) / k;
    if (!isFinite(r) || r === 0) return '0';
    var s = Math.abs(r).toFixed(decimals || 0).replace('.', ',');
    return (r < 0 ? MINUS : (signed ? '+' : '')) + s;
  }

  // A half grade as the darkroom writes it: 0, ½, 1, 1½, …
  function half(h) {
    var whole = Math.floor(h + 1e-9);
    var frac = h - whole > 0.25;
    return frac ? (whole === 0 ? '' : String(whole)) + '\u00BD' : String(whole);
  }

  function filmOf(film) {
    if (typeof film === 'string') return FilmLab.filmById ? FilmLab.filmById(film) : null;
    return film || null;
  }

  function isBw(film) {
    var f = filmOf(film);
    return !!f && f.type === 'bw';
  }

  // How each control is written. kind: pct | ev | signed (whole numbers) | signed2 (two
  // decimals) | whole | times | format | paper | film. words: the prefix of its word ids.
  var FORMAT = {
    film: { kind: 'film' },
    strength: { kind: 'pct' },
    exposure: { kind: 'ev' },
    temp: { kind: 'signed', words: 'word.temp', wordsBw: 'word.filter' },
    tint: { kind: 'signed', words: 'word.tint' },
    push: { kind: 'signed2', words: 'word.push' },
    chroma: { kind: 'signed', words: 'word.chroma' },
    paper: { kind: 'paper' },
    density: { kind: 'signed2', words: 'word.density' },
    grade: { kind: 'signed', words: 'word.grade' },      // black-and-white: «Градация», see below
    lamp: { kind: 'signed2', words: 'word.lamp' },
    grain: { kind: 'whole', given: true },
    grainSize: { kind: 'format', given: true },
    halation: { kind: 'whole', given: true },
    halationRadius: { kind: 'times', given: true },
    bloom: { kind: 'whole', given: true },
    vignette: { kind: 'whole' }
  };

  var LABEL = {
    film: 'ctl.film', strength: 'ctl.strength', exposure: 'ctl.exposure', temp: 'ctl.temp', tint: 'ctl.tint',
    push: 'ctl.push', chroma: 'ctl.chroma', paper: 'ctl.paper', density: 'ctl.density', grade: 'ctl.grade',
    lamp: 'ctl.lamp', grain: 'ctl.grain', grainSize: 'ctl.grainSize', halation: 'ctl.halation',
    halationRadius: 'ctl.halationRadius', bloom: 'ctl.bloom', vignette: 'ctl.vignette'
  };

  function labelId(id, film) {
    if (isBw(film)) {
      if (id === 'temp') return 'ctl.filter';
      if (id === 'grade') return 'ctl.gradation';
    }
    return LABEL[id];
  }

  function label(id, film) {
    var lid = labelId(id, film);
    return lid ? t(lid) : String(id);
  }

  // The stops of «Формат» live in controls.js (loaded after this file, read at call time).
  function formatText(v) {
    var stops = UI.formatStops || [];
    for (var i = 0; i < stops.length; i++) {
      if (Math.abs(v - stops[i].v) <= 0.005 + 1e-9) return t(stops[i].name);
    }
    return TIMES + number(v, 2, false).replace(/^0$/, '0,00');
  }

  function times(v) {
    return TIMES + Math.abs(Number(v)).toFixed(2).replace('.', ',');
  }

  function shortOf(list, v) {
    if (v && typeof v === 'object') return v;
    return list ? list(v) : null;
  }

  // The number part of a control, as in the cells.
  function cell(id, v, film) {
    var f = FORMAT[id];
    if (!f) return String(v);
    var rec;
    switch (f.kind) {
      case 'film':
        rec = shortOf(FilmLab.filmById, v === undefined ? film : v);
        return rec ? rec.short : '';
      case 'paper':
        rec = shortOf(FilmLab.paperById, v);
        return rec ? rec.short : '';
      case 'pct': return thin(number(v, 0, false) + THIN + '%');
      case 'ev': return number(v, 2, true);
      case 'signed':
        if (id === 'grade' && isBw(film)) return '~' + half(UI.grade.half(v));
        return number(v, 0, true);
      case 'signed2': return number(v, 2, true);
      case 'whole': return number(v, 0, false);
      case 'times': return times(v);
      case 'format': return formatText(v);
    }
    return String(v);
  }

  function read(id, v, film, touched) {
    var f = FORMAT[id];
    var out = { num: cell(id, v, film), word: '' };
    if (!f) return out;
    if (f.kind === 'ev') {
      out.num = thin(out.num + THIN + 'EV');
    } else if (id === 'grade' && isBw(film)) {
      var h = UI.grade.half(v);
      out.word = t(h < 1.5 ? 'word.soft' : (h > 3 ? 'word.hard' : 'word.normal'));
    } else if (f.words) {
      var words = (f.wordsBw && isBw(film)) ? f.wordsBw : f.words;
      var n = Number(v);
      var r = f.kind === 'signed2' ? Math.round(n * 100) : Math.round(n);
      var key = words + (r > 0 ? '.plus' : (r < 0 ? '.minus' : '.zero'));
      out.word = DECK[key] === undefined ? '' : t(key);
    } else if (f.given && touched === false) {
      out.word = t('word.film');
    }
    return out;
  }

  // The name of a control in capitals, as tags and the formula write it.
  function name(id, film) {
    if (id === 'exposure') return t('ctl.exposure.code');
    return label(id, film).toUpperCase();
  }

  // One item of the edge formula.
  function code(id, v, film) {
    var f = FORMAT[id], rec;
    if (!f) return String(v);
    if (f.kind === 'film') {
      rec = shortOf(FilmLab.filmById, v === undefined ? film : v);
      return rec ? rec.code : '';
    }
    if (f.kind === 'paper') {
      rec = shortOf(FilmLab.paperById, v);
      return rec ? rec.code : '';
    }
    var value = f.kind === 'pct' ? number(v, 0, false) : cell(id, v, film).toUpperCase();
    return name(id, film) + ' ' + value;
  }

  // The ends of a scale as text. Whole numbers where the end is whole («от −3 до +3»).
  function range(id, film) {
    var c = UI.control ? UI.control(id, film) : null;
    if (!c || c.min === undefined) return { min: '', max: '' };
    function end(v) {
      var f = FORMAT[id];
      if (f.kind === 'times' || f.kind === 'format') return cell(id, v, film);
      if (id === 'grade' && isBw(film)) return cell(id, v, film);
      return number(v, 0, c.min < 0);
    }
    return { min: end(c.min), max: end(c.max) };
  }

  UI.fmt = { read: read, cell: cell, code: code, name: name, range: range, number: number, half: half };
  UI.label = label;

  // ===========================================================================
  // Icons
  // ===========================================================================
  //
  // One family: 1.5 px strokes with round caps on a quarter-pixel grid. Straight strokes sit
  // on .25 or .75 so that at pixel ratio 1 they cover one whole pixel row and half of the
  // next, and at ratio 2 exactly three device pixels.

  var ICONS = {
    // ↺ back to the default: a circle opened at the left, its arrowhead a square corner
    reset: [20, 20, '<path d="M4.52 12.18a6.36 6.36 0 1 0 1.48-6.68L2.75 8.75"/><path d="M2.75 4.5v4.25H7"/>'],
    // ↶ ↷ one step back, one step forward: a hooked arrow and its mirror image
    undo: [20, 20, '<path d="M7.75 3.25l-4 4 4 4"/><path d="M3.75 7.25H12a4.5 4.5 0 0 1 0 9H8.75"/>'],
    redo: [20, 20, '<path d="M12.25 3.25l4 4-4 4"/><path d="M16.25 7.25H8a4.5 4.5 0 0 0 0 9h3.25"/>'],
    // ⋯ three dots: the only filled shapes besides the test strip and the mark
    more: [20, 20, '<g fill="currentColor" stroke="none"><circle cx="4" cy="10" r="1.25"/><circle cx="10" cy="10" r="1.25"/><circle cx="16" cy="10" r="1.25"/></g>'],
    close: [20, 20, '<path d="M5 7.75l5 5 5-5"/>'],
    back: [20, 20, '<path d="M12.25 5l-5 5 5 5"/>'],
    backspace: [20, 20, '<path d="M7 4.75h10.25v10.5H7L2.25 10z"/><path d="M10 7.75l4.5 4.5M14.5 7.75L10 12.25"/>'],
    plus: [14, 14, '<path d="M2.75 7.25h9M7.25 2.75v9"/>'],
    minus: [14, 14, '<path d="M2.75 7.25h9"/>'],
    // the arrow of «31 → 35»
    arrow: [12, 8, '<path d="M1.25 4.25h9M7.25 1.25l3 3-3 3"/>'],
    // a test strip: five bands, each a step denser
    proba: [20, 14, '<g fill="currentColor" stroke="none"><rect x="0.5" y="1" width="3" height="12" opacity=".3"/><rect x="4.5" y="1" width="3" height="12" opacity=".45"/><rect x="8.5" y="1" width="3" height="12" opacity=".6"/><rect x="12.5" y="1" width="3" height="12" opacity=".8"/><rect x="16.5" y="1" width="3" height="12"/></g>'],
    'keys-left': [14, 12, '<path d="M2.5 6.25h9M6 2.75l-3.5 3.5 3.5 3.5"/>'],
    'keys-right': [14, 12, '<path d="M2.5 6.25h9M8 2.75l3.5 3.5-3.5 3.5"/>'],
    'keys-up': [14, 12, '<path d="M7.25 2v8.5M3.75 5.5l3.5-3.5 3.5 3.5"/>'],
    'keys-down': [14, 12, '<path d="M7.25 1.75v8.5M3.75 6.75l3.5 3.5 3.5-3.5"/>'],
    // the triangle under the default notch of the tape; also marks a film's usual paper
    notch: [10, 6, '<path d="M1.25 5.25L5 1.25l3.75 4z" stroke-width="1"/>'],
    // the maker's mark: five graduations and the hairline (spec section 10)
    mark: [24, 12, '<g stroke="none"><rect x="2" y="6" width="1" height="6" fill="var(--tick)"/><rect x="6" y="6" width="1" height="6" fill="var(--tick)"/><rect x="10" y="6" width="1" height="6" fill="var(--tick)"/><rect x="14" y="6" width="1" height="6" fill="var(--tick)"/><rect x="18" y="6" width="1" height="6" fill="var(--tick)"/><rect x="12" y="0" width="1.5" height="12" fill="var(--safe)"/></g>']
  };

  function svg(cls, w, h, body) {
    return '<svg class="' + cls + '" viewBox="0 0 ' + w + ' ' + h + '" width="' + w + '" height="' + h +
      '" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"' +
      ' aria-hidden="true" focusable="false">' + body + '</svg>';
  }

  UI.icon = function (name) {
    var i = ICONS[name];
    if (!i) {
      warnOnce('icon:' + name, 'copy: no icon named "' + name + '"');
      return '';
    }
    return svg('ic ic-' + name, i[0], i[1], i[2]);
  };

  // The curve of a paper tile: M2 14 C a 14, 18−a 2, 18 2 with a = 3 + 6 · rank ÷ (n − 1).
  // A harder paper draws a steeper curve.
  UI.curveGlyph = function (rank, n) {
    var a = 3 + (n > 1 ? 6 * Math.max(0, Math.min(n - 1, rank)) / (n - 1) : 0);
    a = Math.round(a * 100) / 100;
    var b = Math.round((18 - a) * 100) / 100;
    return svg('ic ic-curve', 20, 16, '<path d="M2 14C' + a + ' 14 ' + b + ' 2 18 2"/>');
  };

  if (typeof module !== 'undefined' && module.exports) module.exports = FilmLab;

})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
