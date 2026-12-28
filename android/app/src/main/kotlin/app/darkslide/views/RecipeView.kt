package app.darkslide.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import app.darkslide.core.Recipe
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.shell.Back
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.settled

/** «Рецепт»: the recipe as text, copied and pasted through the system's clipboard. */
internal object RecipeView {
    private val place = Place()
    private var pasting by mutableStateOf(false)
    private val draft = TextFieldState()
    /** The recipe with what is selected in it. */
    private var shown by mutableStateOf(TextFieldValue())
    /** The field is empty and waits for typing: it takes the focus, and the keyboard comes. */
    private var asks = false

    /** Back from the field is the recipe, as from a text of «Ещё» its list. */
    fun init() = Back.on(15, { pasting && Sheets.name == "recipe" }) { pasting = false }
    fun opened() { place.top(); shown = TextFieldValue() }
    fun closed() { pasting = false }

    private val clipboard get() = Shell.app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun copy(): Boolean {
        val text = Recipe.text(State.frame)
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText(UI.t("recipe.title"), text))
            Edge.note(UI.t("copy.ok"))
            true
        } catch (e: Exception) {
            Shell.fail("the recipe was not copied", e)
            shown = TextFieldValue(text, TextRange(0, text.length))
            Edge.note(UI.t("copy.fail"))
            false
        }
    }

    /** The field opens with the recipe that is on the clipboard; anything else there is left alone. */
    fun paste() {
        val clip = try { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() } catch (e: Exception) { null }
        val found = clip != null && clip.length < 10_000 && Recipe.parse(clip).understood > 0
        draft.setTextAndPlaceCursorAtEnd(if (found) clip else "")
        asks = !found
        place.top()
        pasting = true
    }

    fun apply(text: String = draft.text.toString()) {
        // values without a film have nothing to stand on
        if (State.frame.film == UI.NONE && Recipe.parse(text).let { it.understood > 0 && "film" !in it.patch }) { Edge.note(UI.t("none.first")); return }
        val r = State.paste(text)
        if (r.understood == 0) { Edge.note(UI.t("paste.fail")); return }
        pasting = false
        if (!Page.layout.wide) Sheets.close()
        Edge.note(UI.t("paste.ok") + if (r.skipped > 0) " · " + UI.t("paste.skipped", "n" to r.skipped) else "")
    }

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        CompositionLocalProvider(LocalTextSelectionColors provides remember { TextSelectionColors(T.safe, T.sel) }) {
            if (pasting) Scroller(place) { Paste() }
            else {
                Scroller(place, 4f) { Text() }
                Foot(Triple(UI.t("recipe.copy"), null) { copy() }, Triple(UI.t("recipe.paste.short"), UI.t("recipe.paste")) { paste() })
            }
        }
    }

    /** The lines as they are copied; the short ones two in a row where they fit (up to 115 %). A copy that failed shows them selected, one under another. */
    @Composable
    private fun Text() {
        val text = settled { Recipe.text(State.frame) }
        val light = settled { Recipe.lightLines(State.frame) }
        if (shown.text == text) { Selected(text); Lines(emptyList(), emptyList(), light) }
        else text.split('\n').let { Lines(it.take(2), it.drop(2), light) }
    }

    @Composable
    private fun Selected(text: String) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(shown) { if (shown.selection.length == text.length) focus.requestFocus() }
        BasicTextField(
            shown, { if (it.text == text) shown = it },
            Modifier.fillMaxWidth().focusRequester(focus).padding(horizontal = 16.dp),
            readOnly = true, textStyle = ValueText.free().copy(color = T.ink), cursorBrush = SolidColor(Color.Transparent),
        )
    }

    /**
     * [top] and the caption of the light stand alone in their rows, and so does the first line of the light, the widest one:
     * the rest of it keeps the second column of the recipe. A film's name a little too long for its row makes the page smaller.
     */
    @Composable
    private fun Lines(top: List<String>, lines: List<String>, light: List<String>) {
        val full = ValueText.free()
        val measurer = rememberTextMeasurer(0)
        SelectionContainer {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val d = LocalDensity.current
                val room = constraints.maxWidth
                fun width(s: String, style: TextStyle) = measurer.measure(s, style, softWrap = false, density = d).size.width
                val fit = (room - 1f) / maxOf(1, top.maxOfOrNull { width(it, full) } ?: 1)
                val style = if (fit < 1f && fit >= .9f) full.copy(fontSize = full.fontSize * fit) else full
                val gap = with(d) { 12.dp.roundToPx() }
                val columns = Page.layout.ts <= 1.15f               // larger text reads better in one
                val alone = light.size % 2
                val all = lines + List(lines.size % 2) { "" } + light.drop(alone)       // the light begins a pair of its own
                val p = if (columns) pairs(all.map { width(it, style) }, room, gap) else Pairs(0, emptySet())

                @Composable
                fun One(s: String, color: Color, modifier: Modifier = Modifier) = Txt(s, style, color, modifier, wrap = true)
                @Composable
                fun Block(from: Int, to: Int, color: Color) {
                    var i = from
                    while (i < to) {
                        if (p.together(i, to)) {
                            Row { One(all[i], color, Modifier.width(with(d) { p.x.toDp() })); One(all[i + 1], color) }
                            i += 2
                        } else One(all[i++], color)
                    }
                }
                Column {
                    for (l in top) Txt(l, style.copy(lineBreak = LineBreak.Heading), T.ink, wrap = true)
                    Block(0, lines.size, T.ink)
                    Spacer(Modifier.height(8.dp))
                    if (light.isNotEmpty()) One(UI.t("recipe.frame"), ink3)
                    for (l in light.take(alone)) One(l, ink3)
                    Block(lines.size + lines.size % 2, all.size, ink3)
                }
            }
        }
    }

    // The field stands right under the head, its buttons above it, so that the keyboard does not cover them.
    @Composable
    private fun Paste() {
        Actions(UI.t("recipe.apply") to { apply() }, UI.t("recipe.cancel") to { pasting = false })
        val focus = remember { FocusRequester() }
        var on by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { if (asks) focus.requestFocus() }
        BasicTextField(
            draft,
            Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 10.dp).heightIn(min = 168.dp).focusRequester(focus)
                .onFocusChanged { on = it.isFocused }.semantics { contentDescription = UI.t("recipe.paste") },
            textStyle = ValueText.free().copy(color = T.ink), cursorBrush = SolidColor(T.safe),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
            decorator = { field ->
                Box(Modifier.heightIn(min = 168.dp).background(ground).border(1.dp, if (on) T.tick else T.line).padding(12.dp, 10.dp)) {
                    if (draft.text.isEmpty()) Txt(UI.t("recipe.placeholder"), ValueText.free(), ink3, wrap = true)
                    field()
                }
            },
        )
    }
}
