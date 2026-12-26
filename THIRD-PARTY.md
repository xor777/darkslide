# Чужое в проекте

## Числа плёнок

Модель плёнки строением следует открытому проекту [spektrafilm](https://github.com/andreavolpato/spektrafilm) (автор Andrea Volpato). Его профили плёнок распространяются по лицензии [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).

По зелёному слою этих профилей посчитаны начало и конец прямого участка кривой у одиннадцати цветных негативов: Portra 160, 400 и 800, Ektar 100, Gold 200, UltraMax 400, Pro 400H, Superia X-TRA 400, CineStill 800T, Vision3 250D и 500T. Для CineStill 800T взят профиль Vision3 500T. Числа зелёного слоя поставлены и на красный с синим. Изменено: у Ektar 100 начало в красном и синем слоях своё, у Portra 800 конец сдвинут, потому что кривая сделана круче.

Как получены остальные числа, сказано в [docs/film.md](docs/film.md#каталог).

Из-за этих чисел каталог плёнок распространяется по той же лицензии CC BY-SA 4.0: это `prototype/js/films.js` и файлы, которые собирают из него генераторы (`catalogue.json`, `CatalogueData.kt`, записанные векторы модели). Остальной код проекта — под [GPL-3.0](LICENSE), как и код spektrafilm.

## Профили плёнок и бумаг

Файл `android/film/src/main/assets/film/spectral.bin` и его копия текстом, `prototype/js/spectral-data.js`, сделаны из профилей spektrafilm: четырнадцать плёнок и шесть бумаг. Автор профилей Andrea Volpato, лицензия [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), она же действует на оба файла и на ответы, записанные по ним для тестов: `prototype/dev/fixtures/port.json`, `port.f32` и `spectral-vectors.bin.gz`. Профили изменены для Darkslide. Что изменено, сказано в `CHANGELOG.txt` рядом с `spectral.bin`, там же лежит лицензия автора, `SPEKTRAFILM_LICENSE.txt`. Плёнки приложения этими данными пока не пользуются.

Расчёт по профилям в `prototype/js/spectral.js` и `android/tools/gen-spectral.mjs` следует модели и коду spektrafilm (GPL-3.0). Оттуда же сила связей между слоями.

Таблицы экспозиции в `spectral.bin` посчитаны с помощью таблицы спектров `irradiance_xy_tc.npy` из spektrafilm, её основа — работа hanatos. Лицензия самой таблицы в spektrafilm отдельно не указана. Самих спектров в файле нет: на каждую плёнку приходится 48 × 48 цветов по три числа, и каждое — сумма по всем длинам волн.

Кривые наблюдателя МКО 1931 года и спектры источников света D50, D55, лампы накаливания и Kinoton 75P взяты из библиотеки [colour-science](https://github.com/colour-science/colour), лицензия BSD-3-Clause, текст в `COLOUR_SCIENCE_LICENSE.txt` рядом с `spectral.bin`. Выписка этих таблиц лежит в `android/tools/colour-tables.json`.

## Код

| Что | Откуда | Где | Лицензия |
|---|---|---|---|
| хеш-функция `pcg3d`, из неё получается шум зерна | Mark Jarzynski, Marc Olano. [Hash Functions for GPU Rendering](https://www.jcgt.org/published/0009/03/02/), JCGT, 2020 | `prototype/js/engine.js`, оттуда в `android/film/src/main/assets/film/shaders.json` | в статье не названа; девять строк |
| генератор случайных чисел `mulberry32`, им рисуются сцены-примеры и выбираются случаи для тестов | Tommy Ettinger | `prototype/js/scenes.js`, `android/tools/gen-model-vectors.mjs`, `android/tools/gen-spectral-vectors.mjs` | общественное достояние |
| Gradle Wrapper | [Gradle](https://github.com/gradle/gradle) | `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper`; в приложение не входит | Apache License 2.0 |

## Библиотеки

Входят в приложение:

| Библиотека | Лицензия |
|---|---|
| AndroidX и Jetpack Compose | Apache License 2.0 |
| Kotlin и JetBrains annotations | Apache License 2.0 |
| kotlinx.coroutines | Apache License 2.0 |
| kotlinx.serialization | Apache License 2.0 |
| JSpecify | Apache License 2.0 |
| Guava listenablefuture | Apache License 2.0 |

Прямые зависимости и их версии записаны в `android/gradle/libs.versions.toml`, остальные приходят вместе с ними.

## Шрифты

| Шрифт | Авторы | Лицензия | Исходник |
|---|---|---|---|
| Golos Text | The Golos Text Project Authors, 2019 | SIL Open Font License 1.1 | <https://github.com/googlefonts/golos-text> |
| Martian Mono | The Martian Mono Project Authors, 2021 | SIL Open Font License 1.1 | <https://github.com/evilmartians/mono> |

Файлы шрифтов не изменены. Они лежат с текстами лицензий в `android/fonts-src`.

## Тексты лицензий в приложении

Лицензии шрифтов, Apache License 2.0 и GPL 3 открываются в приложении: «Ещё» → «Шрифты и лицензии». Там же названы лицензии самого проекта и spektrafilm. Файлы лежат в `android/app/src/main/assets/licences`.

## Названия плёнок и бумаг

Kodak, Portra, Ektar, Fujifilm, Velvia, Ilford, Harman, CineStill и другие названия принадлежат их владельцам. Они указывают, какой материал служил образцом. Darkslide с владельцами не связан.
