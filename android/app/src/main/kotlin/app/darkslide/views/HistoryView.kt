package app.darkslide.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.darkslide.core.Part
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.partsText
import app.darkslide.core.stepLabel
import app.darkslide.shell.Dot
import app.darkslide.shell.Ico
import app.darkslide.shell.T
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled

/** «История»: the steps, the newest first; a tap goes to that step and writes none. */
internal object HistoryView {
    private var list by mutableStateOf(LazyListState())

    fun opened() { list = LazyListState() }

    private data class Steps(val at: Int, val labels: List<List<Part>>)

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        val steps = settled { State.history().let { h -> Steps(h.i, h.steps.map { UI.stepLabel(it) }) } }
        // no keys: a step written while the list stands at its top appears there
        LazyColumn(Modifier.fillMaxWidth().weight(1f, false), list, PaddingValues(bottom = 8.dp)) {
            items(steps.labels.size) { n ->
                val i = steps.labels.size - 1 - n
                StepRow(steps.labels[i], i == steps.at, i > steps.at) { if (i != State.history().i) State.jump(i) }
            }
        }
    }

    @Composable
    private fun StepRow(parts: List<Part>, on: Boolean, undone: Boolean, tap: () -> Unit) {
        val p = rememberPress()
        val ink = p.ink(if (on) T.ink else if (undone) ink3 else T.ink2)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).press(p, UI.partsText(parts), selected = on, scroll = true, tap = tap).padding(16.dp, 6.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            val text = buildAnnotatedString { for (part in parts) part.icon?.let { appendInlineContent(it, "\u2192") } ?: append(part.text.orEmpty()) }
            val icons = parts.mapNotNull { it.icon }.associateWith { name ->
                InlineTextContent(Placeholder(24.sp, 8.sp, PlaceholderVerticalAlign.AboveBaseline)) {
                    Box(contentAlignment = Alignment.Center) { Ico(name, { ink.value }, Modifier.padding(horizontal = 6.dp)) }
                }
            }
            BasicText(text, Modifier.weight(1f), Type.word.free(), inlineContent = icons, color = { ink.value })
            Box(Modifier.size(4.dp)) { if (on) Dot() }
        }
    }
}
