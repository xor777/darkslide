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
        "roll.title" to "Кадры",                                   // the sheet of all frames and the way to it
        "roll.mine" to "Мои фото",
        "roll.empty" to "Здесь будут твои фото",
        "roll.show" to "Показать мои фото",
        "roll.pick" to "Выбрать фото",
        "roll.all" to "Дать доступ ко\u00A0всем",
        "roll.view.camera" to "Камера",
        "roll.view.all" to "Все",
        "roll.view.done" to "Проявленные",
        "roll.demo" to "Примеры",
        "roll.today" to "Сегодня",
        "roll.yesterday" to "Вчера",
        "roll.forget" to "Снять проявку",                          // a hold on a frame of the sheet
        "roll.forgotten" to "Проявка снята",
        "roll.close" to "Закрыть фото",
        "roll.remove" to "Убрать",

        "save.nohost" to "Нет места",
        "save.nohost.more" to "На устройстве нет места",
        "save.fail.of" to "Кадр\u00A0{n} не сохранился",           // only here: of a frame that is not in hand
        "plate.wait" to "В\u00A0очереди",                          // only here: its file waits for another frame's

        "hint.turn" to "Вбок по кадру\u00A0— значение",             // only here: one finger on the photo
        "hint.choose" to "Вверх-вниз по кадру\u00A0— ручка",
        "hint.drawer" to "Панель вниз\u00A0— убрать",
        "hint.pull" to "Двумя пальцами вбок\u00A0— соседний кадр",   // only here: the roll
        "hint.sheet" to "Свести пальцы\u00A0— все кадры",
        "hint.film" to "Вбок по листу\u00A0— плёнка на\u00A0все кадры",

        "more.mock" to "Настройки",
        "more.licences" to "Шрифты и\u00A0лицензии",                  // only here: the last row of «Ещё»
        "licences.names" to "Плёнки и\u00A0бумаги\u00A0— по мотивам; их названия принадлежат владельцам.",      // the last line of that text

        "how.text" to listOf(
            "Кадр: касание\u00A0— полный вид, держать\u00A0— было, дважды\u00A0— 100\u202F%.",
            "По кадру вбок\u00A0— значение, вверх-вниз\u00A0— ручка.",
            "Два пальца: вбок\u00A0— соседний кадр, свести\u00A0— все кадры.",
            "Кадры: вбок по листу\u00A0— плёнка на\u00A0все нетронутые.",
            "Линейка: тянуть за число\u00A0— тоньше, дважды\u00A0— сброс.",
            "Плёнка: второе касание\u00A0— сила, держать\u00A0— примерка.",
            "Ручка, раздел: держать\u00A0— кадр без их правок.",
            "Панель: вниз\u00A0— убрать, точка внизу\u00A0— вернуть.",
            "",
            "Работает без сети. Исходник не меняется.",
            "EXIF исходника сохраняется.",
        ).joinToString("\n"),
    )
}
