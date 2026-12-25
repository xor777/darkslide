package app.darkslide.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.darkslide.core.Recipe
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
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
        draft.setTextAndPlaceCursorAtEnd(if (found) clip!! else "")
        asks = !found
        place.top()
        pasting = true
    }

    fun apply(text: String = draft.text.toString()) {
        val r = State.paste(text)
        if (r.understood == 0) { Edge.note(UI.t("paste.fail")); return }
        pasting = false
        if (!Page.layout.wide) Sheets.close()
        Edge.note(UI.t("paste.ok") + if (r.skipped > 0) " · " + UI.t("paste.skipped", "n" to r.skipped) else "")
    }

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        CompositionLocalProvider(LocalTextSelectionColors provides remember { TextSelectionColors(T.safe, T.sel) }) {
            Scroller(place) { if (pasting) Paste() else Text() }
        }
    }

    @Composable
    private fun Text() {
        val text = settled { Recipe.text(State.frame) }
        val light = settled { Recipe.lightLines(State.frame) }
        val focus = remember { FocusRequester() }
        val value = if (shown.text == text) shown else TextFieldValue(text)
        LaunchedEffect(value.text, value.selection) { if (value.selection.length == text.length) focus.requestFocus() }
        BasicTextField(
            value, { if (it.text == text) shown = it },
            Modifier.fillMaxWidth().focusRequester(focus).padding(16.dp, 4.dp, 16.dp, 0.dp),
            readOnly = true, textStyle = ValueText.free().copy(color = T.ink), cursorBrush = SolidColor(Color.Transparent),
        )
        Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp, 16.dp, 6.dp)) {
            Txt(UI.t("recipe.frame"), ValueText.free(), ink3, wrap = true)
            for (l in light) Txt(l, ValueText.free(), ink3, wrap = true)
        }
        Actions(UI.t("recipe.copy") to { copy() }, UI.t("recipe.paste") to { paste() })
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
