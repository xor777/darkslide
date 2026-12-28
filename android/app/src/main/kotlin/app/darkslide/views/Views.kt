package app.darkslide.views

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.shell.Back
import app.darkslide.shell.Debug
import app.darkslide.shell.Page
import app.darkslide.shell.Sheets
import app.darkslide.shell.View

/**
 * «Рецепт», «История», «Ещё» (js/views.js). The mechanics of the sheet and of the column are the shell's.
 * «Ещё» draws its own head: its texts have another one than its list.
 * The bodies scroll themselves (scroll = false), so that «Назад» in «Ещё» finds the list where it was left.
 */
object Views {
    /** «Рецепт» or «История» was opened from «Ещё», and Back leads there. Compose state. */
    private var fromMore by mutableStateOf(false)
    internal fun beyond(name: String) { if (Sheets.open(name)) fromMore = true }

    fun init() {
        Sheets.register("recipe", View("recipe.title", scroll = false, onOpen = RecipeView::opened, onClose = { RecipeView.closed(); fromMore = false }) { RecipeView.Body(this) })
        Sheets.register("history", View("history.title", scroll = false, onOpen = HistoryView::opened, onClose = { fromMore = false }) { HistoryView.Body(this) })
        Sheets.register("more", View(head = false, scroll = false, onOpen = MoreView::opened, onClose = MoreView::closed) { MoreView.Body(this) })
        Back.on(12, { fromMore }) { Sheets.open("more") }
        MoreView.init()
        RecipeView.init()
        Kadry.init()
        TimeTape.init()
        // "card how|fonts", "recipe copy|paste|apply", "own close", with the view open
        Debug.on("card") { MoreView.open(it.firstOrNull()) }
        Debug.on("recipe") { when (it.firstOrNull()) { "copy" -> RecipeView.copy(); "paste" -> RecipeView.paste(); "apply" -> RecipeView.apply() } }
        Debug.on("own") { if (it.firstOrNull() == "close") Kadry.closeOwn() }
    }

    /** On the phone the sheet covers the picture: it closes after an action whose result is the picture. */
    internal fun clearWay() { if (!Page.layout.wide) Sheets.close() }
}

/** The scroll position of a view: a new one at every opening. */
internal class Place {
    var scroll by mutableStateOf(ScrollState(0))
        private set
    fun top() { scroll = ScrollState(0) }
}
