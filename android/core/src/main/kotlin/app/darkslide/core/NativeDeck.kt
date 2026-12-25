package app.darkslide.core

/*
 * Written by hand: what the app says where the mockup's deck (DeckData.kt, generated) speaks of a page, a browser or a
 * mockup, or says what is not so on Android; and the strings only the app has. UI.t looks here first. The variables in
 * braces are the mockup's. The spaces: U+00A0 before «—», after one-letter words, between a number and its unit.
 */
internal object NativeDeck {
    val texts: Map<String, String> = linkedMapOf(
        "app.name" to "Darkslide",
        "recipe.head" to "Darkslide · рецепт",
        "stage.nogl" to "Этому устройству не хватает OpenGL ES\u00A03.0. Плёнку здесь не показать.",
        "ctx.fail" to "Кадр пропал. Перезапусти приложение.",
        "hot.own" to "Приложение закрывалось. Открой фото заново.",

        "open.type" to "Не открыть. Подойдут JPEG, PNG и\u00A0HEIC.",
        "open.heavy" to "Файл больше 40\u00A0МБ\u00A0— это слишком много.",
        "open.big" to "Кадр больше 64\u00A0Мп\u00A0— это слишком много.",
        "open.reduced" to "На экране фото уменьшено: {w}\u00A0×\u00A0{h}.",
        "open.type.named" to "{type} не открыть. Нужен JPEG или PNG.",
        "open.broken.named" to "{type} не читается: файл повреждён.",
        "open.gone" to "Этого файла уже нет. Открой другой.",
        "frames.closed" to "Своё фото закрыто",
        "frames.cap" to "JPEG, PNG, HEIC. Фото остаётся у\u00A0тебя.",

        "save.nohost" to "Нет места для файла.",
        "save.nohost.more" to "Файл сохранить некуда: на устройстве не хватает места.",

        "hint.turn" to "Веди по кадру вбок\u00A0— значение.",             // only here: one finger on the photo
        "hint.choose" to "Вверх-вниз по кадру\u00A0— выбор ручки.",

        "more.mock" to "Настройки",
        "more.slow" to "Пока линейка движется, кадр грубее. Так плавнее.",
        "more.licences" to "Шрифты и\u00A0лицензии",                  // only here: the last row of «Ещё»

        "hint.drawer" to "Панель уходит свайпом вниз.",

        "how.text" to listOf(
            "Кадр проходит путь отпечатка: плёнка, свет, проявка, печать, фактура. Всё считается на этом устройстве; фото никуда не уходит.",
            "Четыре жеста на всё. Коснись\u00A0— выберешь. Тяни линейку\u00A0— изменишь, тяни за число\u00A0— в\u00A0десять раз тоньше. Подержи кадр\u00A0— увидишь, как было; подержи ручку или место\u00A0— увидишь кадр без них. Коснись линейки дважды\u00A0— число вернётся.",
            "Поправки и\u00A0свои рецепты сохраняются сами. Своё фото откроется и\u00A0после перезапуска, а\u00A0история шагов живёт, пока открыто приложение. Исходник остаётся нетронутым.",
            "О\u00A0зерне суди при 100\u202F%: коснись кадра дважды.",
            "Здесь нет кадрирования, масок, RAW и\u00A0рамок. Данные съёмки (EXIF) переходят из исходника в\u00A0сохранённый JPEG.",
        ).joinToString("\n"),
        "honest.text" to listOf(
            "Плёнки и\u00A0бумаги здесь\u00A0— «по мотивам». Характер собран по паспортам производителей и\u00A0открытым описаниям и\u00A0подобран на глаз: это не замеры и\u00A0не профили настоящих эмульсий. Поэтому перед названием плёнки стоит «~».",
            "Градация чёрно-белой бумаги показана приблизительно\u00A0— поэтому перед числом стоит «~».",
            "Миниатюры считаются без зерна и\u00A0в\u00A0полную силу.",
            "Три пробных кадра нарисованы, а\u00A0не сняты: на своём фото плёнка видна вернее.",
            "Названия плёнок и\u00A0бумаг принадлежат их владельцам.",
        ).joinToString("\n"),
    )
}
