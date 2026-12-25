package app.darkslide.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.darkslide.core.UI
import app.darkslide.core.iconOf

/** Text of the interface: one line that never wraps, unless [wrap]. */
@Composable
fun Txt(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, wrap: Boolean = false, align: TextAlign? = null) =
    BasicText(text, modifier, if (align == null) style else style.copy(textAlign = align), softWrap = wrap,
        maxLines = if (wrap) Int.MAX_VALUE else 1, color = { color })

/** The same with a colour that moves (Press.ink()): it is read while drawing, nothing is composed again. */
@Composable
fun Txt(text: String, style: TextStyle, color: State<Color>, modifier: Modifier = Modifier, wrap: Boolean = false, align: TextAlign? = null) =
    BasicText(text, modifier, if (align == null) style else style.copy(textAlign = align), softWrap = wrap,
        maxLines = if (wrap) Int.MAX_VALUE else 1, color = { color.value })

/** A text that follows a drag: the only thing composed again while the value moves. [key]: what [read] depends on besides the model. */
@Composable
fun LiveTxt(key: Any?, style: TextStyle, color: State<Color>, modifier: Modifier = Modifier, read: () -> String) =
    Txt(live(key, read), style, color, modifier)

private class Shape(val path: Path, val fill: String?, val stroke: Float, val alpha: Float)
private val shapes = HashMap<String, List<Shape>>()

/** An icon of the deck (UI.iconOf) at its own size, 1 px of the mockup being 1 dp. */
@Composable
fun Ico(name: String, color: () -> Color, modifier: Modifier = Modifier) {
    val icon = UI.iconOf(name) ?: return
    Canvas(modifier.size(icon.width.dp, icon.height.dp)) { drawIcon(name, color()) }
}

/** The icon inside your own drawing, its top left corner at [at], px. */
fun DrawScope.drawIcon(name: String, color: Color, at: Offset = Offset.Zero) {
    val list = shapes.getOrPut(name) {
        UI.iconOf(name)?.shapes.orEmpty().map { Shape(PathParser().parsePathString(it.d).toPath(), it.fill, it.stroke.toFloat(), it.opacity.toFloat()) }
    }
    drawContext.canvas.save()
    drawContext.canvas.translate(at.x, at.y)
    scale(density, density, Offset.Zero) {
        for (s in list) {
            val fill = when (s.fill) { null, "none" -> null; "currentColor" -> color; "var(--tick)" -> T.tick; "var(--safe)" -> T.safe; else -> color }
            if (fill != null) drawPath(s.path, fill, s.alpha)
            if (s.stroke > 0f) drawPath(s.path, color, s.alpha, Stroke(s.stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
    drawContext.canvas.restore()
}

/** The 4 dp safelight dot of modified cells, places and current rows. Place it with the modifier. */
@Composable
fun Dot(modifier: Modifier = Modifier, color: Color = T.safe, size: Dp = 4.dp) =
    Box(modifier.size(size).drawBehind { drawCircle(color) })

/** One line that does not fit fades over its last 32 dp. The content is measured without a limit and cut at the box. */
fun Modifier.fadeEnd(): Modifier {
    var cut = false
    return this
        .graphicsLayer { clip = true; compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (cut) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - 32.dp.toPx(), size.width), blendMode = BlendMode.DstIn)
        }
        .layout { m, c ->
            val p = m.measure(Constraints(maxHeight = c.maxHeight))
            cut = p.width > c.maxWidth + 1
            layout(c.maxWidth, p.height) { p.place(0, 0) }
        }
}

/** Measured, but neither drawn nor touchable nor read aloud while [gone] is true: what it holds keeps its state. */
fun Modifier.unplaced(gone: () -> Boolean): Modifier = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) { if (!gone()) p.place(0, 0) }
}
