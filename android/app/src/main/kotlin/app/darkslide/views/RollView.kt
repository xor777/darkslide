package app.darkslide.views

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.roll.Access
import app.darkslide.roll.Roll
import app.darkslide.roll.Shot
import app.darkslide.shell.Dot
import app.darkslide.shell.T
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled

/** The roll in «Кадр», plain: it drives roll/Roll.kt until the designed one is here. Nothing else knows this file but FramesView. */
internal object RollView {
    private const val ACROSS = 4

    /** The row that asks for the gallery, or for more photos of it. */
    @Composable
    fun Door() = when (Roll.access) {
        Access.NONE -> Line(UI.t("roll.ask"), main = true) { Roll.ask() }
        Access.CHOSEN -> Line(UI.t("roll.more")) { Roll.ask() }
        Access.ALL -> Unit
    }

    /** [head] as it was while there are no photos ([alone]); else over the grid, scrolling with it. */
    @Composable
    fun Frame(scope: ColumnScope, alone: @Composable (@Composable ColumnScope.() -> Unit) -> Unit, head: @Composable ColumnScope.() -> Unit) = with(scope) {
        val list = Roll.list
        if (list.isEmpty()) { alone(head); return@with }
        val current = settled { Roll.current?.key }
        LazyVerticalGrid(
            GridCells.Fixed(ACROSS), Modifier.fillMaxWidth().weight(1f, false),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { Column(Modifier.fillMaxWidth(), content = head) }
            items(list, key = { it.key }, contentType = { 0 }) { Cell(it, it.key == current) }
        }
    }

    @Composable
    private fun Cell(shot: Shot, on: Boolean) {
        val p = rememberPress()
        val mark = Roll.marks[shot.key]
        // leaves with the cell; an old picture stays until the new one is there
        val picture by produceState<Bitmap?>(Roll.ready(shot), shot, mark?.stamp) { Roll.picture(shot)?.let { value = it } }
        Box(Modifier.aspectRatio(1f).background(T.line).press(p, shot.name, selected = on, scroll = true) { Views.clearWay(); Roll.open(shot) }) {
            picture?.let { b -> Image(remember(b) { b.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (mark != null) Dot(Modifier.align(Alignment.BottomEnd).padding(6.dp), T.ink, 6.dp)
            if (on) Box(Modifier.fillMaxSize().border(2.dp, T.safe))
        }
    }
}
