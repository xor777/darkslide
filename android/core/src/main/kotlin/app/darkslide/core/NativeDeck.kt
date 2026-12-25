package app.darkslide.core

/*
 * Written by hand: what the app says where the mockup's deck (DeckData.kt, generated) speaks of a page, a browser or a
 * mockup, or says what is not so on Android; and the strings only the app has. UI.t looks here first. The variables in
 * braces are the mockup's. The spaces: U+00A0 before «—», after one-letter words, between a number and its unit.
 */
internal object NativeDeck {
    val texts: Map<String, String> = linkedMapOf(
        "stage.nogl" to "Нужен OpenGL ES\u00A03.0",
        "ctx.fail" to "Сбой графики. Перезапусти приложение",
        "hot.own" to "Открой фото заново",

        "open.type" to "Не открылось. Нужен JPEG, PNG или HEIC",
        "open.type.named" to "{type} не открылся. Нужен JPEG, PNG или HEIC",
        "open.broken.named" to "{type} повреждён",
        "open.reduced" to "На экране уменьшено: {w}\u00A0×\u00A0{h}",
        "open.gone" to "Файла уже нет",
        "frames.closed" to "Своё фото закрыто",
        "frames.cap" to "JPEG · PNG · HEIC",
        "roll.ask" to "Все фото телефона",                        // only here: the roll
        "roll.more" to "Выбрать ещё",

        "save.nohost" to "Нет места",
        "save.nohost.more" to "На устройстве нет места",

        "hint.turn" to "Вбок по кадру\u00A0— значение",             // only here: one finger on the photo
        "hint.choose" to "Вверх-вниз по кадру\u00A0— ручка",
        "hint.drawer" to "Панель вниз\u00A0— убрать",

        "more.mock" to "Настройки",
        "more.licences" to "Шрифты и\u00A0лицензии",                  // only here: the last row of «Ещё»
        "licences.names" to "Плёнки и\u00A0бумаги\u00A0— по мотивам; их названия принадлежат владельцам.",      // the last line of that text

        "how.text" to listOf(
            "Кадр: касание\u00A0— полный вид, держать\u00A0— было, дважды\u00A0— 100\u202F%.",
            "По кадру вбок\u00A0— значение, вверх-вниз\u00A0— ручка.",
            "Линейка: тянуть за число\u00A0— тоньше, дважды\u00A0— сброс.",
            "Плёнка: второе касание\u00A0— сила, держать\u00A0— примерка.",
            "Ручка, раздел: держать\u00A0— кадр без их правок.",
            "Панель: вниз\u00A0— убрать, точка внизу\u00A0— вернуть.",
            "",
            "Работает без сети. Исходник не меняется.",
            "EXIF исходника переходит в\u00A0JPEG.",
        ).joinToString("\n"),
    )
}
