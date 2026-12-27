package app.darkslide.ruler

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.darkslide.core.Gear
import app.darkslide.core.Readout
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.scale
import app.darkslide.core.t
import app.darkslide.ruler.Ruler.ruling
import app.darkslide.shell.Ico
import app.darkslide.shell.Layout
import app.darkslide.shell.Live
import app.darkslide.shell.Panel
import app.darkslide.shell.T
import app.darkslide.shell.Type
import app.darkslide.shell.hit
import app.darkslide.shell.ink
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import app.darkslide.views.Kadry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val LENGTH = 640f
private const val KEY = 48f

/**
 * The heights of the band, dp from its top. In the wide column they are the mockup's. On the phone the number stands in
 * the band too: above the numerals, the hairline starting under it; compact is 60 high, roomy 80.
 */
private class Rows(L: Layout) {
    private val h = L.band
    private val k = ((h - 60f) / 20f).coerceIn(0f, 1f)
    private fun mix(a: Float, b: Float) = a + k * (b - a)
    val phone = !L.wide
    val base = h - if (phone) mix(12f, 16f) else 16f
    val numerals = h - if (phone) mix(30f, 34f) else 34f
    val hairTop = if (phone) mix(20f, 27f) else 8f
    val hairEnd = h - if (phone) mix(9f, 8f) else 8f
    val notchTop = h - if (phone) mix(8f, 7f) else 7f
    val notchEnd = h - if (phone) mix(3f, 2f) else 2f
    /** The baseline of the number, and of the tag «ТОНКО». */
    val number = mix(16f, 21f)
    val tag = if (phone) number else if (h >= 80f) 18f else 15f
    /** How far down a finger still finds the number: to drag it, and (over its middle) to tap it. */
    val read = mix(22f, 28f)
    val readTap = mix(34f, 42f)
}

/** «−», the tape, «+»; on the phone also the number with its word and ↺. */
@Composable
internal fun BandRow(L: Layout, tiles: @Composable () -> Unit) {
    // the back gesture of the system does not start on the band; under the sheet of all frames it does
    Row(Modifier.fillMaxSize().then(if (Kadry.on) Modifier else Modifier.systemGestureExclusion())) {
        Key("minus", UI.t("aria.minus"), -1)
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (Panel.mode == "tiles") tiles() else Middle(L)
        }
        Key("plus", UI.t("aria.plus"), 1)
    }
}

/** A tap steps when the finger lifts; a key still held at 400 ms steps then and every 125 ms until the end of the scale. */
@Composable
private fun Key(icon: String, label: String, dir: Int) {
    val p = rememberPress()
    val again = remember {
        object : Runnable {
            /** The first step of a hold is felt like a tap, after it only what the tape passes. */
            var felt = Felt.STEPS
            override fun run() { if (Ruler.step(dir, felt = felt)) main.postDelayed(this, 125); felt = Felt.STOPS }
        }
    }
    DisposableEffect(Unit) { onDispose { main.removeCallbacks(again) } }
    Box(
        Modifier.width(KEY.dp).fillMaxHeight()
            .press(p, label, holdMs = 400, hold = { again.felt = Felt.STEPS; again.run() }, release = { main.removeCallbacks(again) }) { Ruler.step(dir, felt = Felt.STEPS) },
        contentAlignment = Alignment.Center,
    ) {
        val ink = p.ink()
        Ico(icon, { ink.value })
    }
}

@Composable
private fun Middle(L: Layout) {
    val rows = remember(L) { Rows(L) }
    val measurer = rememberTextMeasurer(0)
    val code = Type.code.fixed()
    val numerals = remember(measurer, L.density) { Numerals(measurer, code) }
    val id = settled { State.frame.sel.control }
    val label = settled(id) { State.label(id) }
    val value = settled(id) { State.read(id) }
    Box(Modifier.fillMaxSize()) {
        // its own layer: a move draws the tape again and nothing else of the page
        Canvas(
            Modifier.fillMaxSize().graphicsLayer { clip = true }.hit()
                .semantics {
                    contentDescription = label
                    stateDescription = spoken(value)
                    UI.scale(id, State.film())?.let { s ->
                        progressBarRangeInfo = ProgressBarRangeInfo(State.num(id).toFloat(), s.min.toFloat()..s.max.toFloat())
                        setProgress { v -> State.set(id, s.round(v.toDouble(), Gear.FINE)); true }
                    }
                }
                .ruling(read = false) { at -> rows.phone && at.y < rows.readTap && abs(at.x - (L.W.coerceAtMost(L.cap) / 2 - KEY)) < 56f },
        ) { Ruler.redraw; tape(rows, numerals) }
        if (rows.phone) {
            Number(L, rows, measurer)
            // it stands while anything is changed, and is pale where the control in hand is as the film gives it
            if (settled { State.anyModified() }) {
                val own = settled(id) { State.isModified(id) }
                val p = rememberPress()
                Box(
                    Modifier.align(Alignment.TopEnd).width(44.dp).height((rows.read + 2).dp)
                        .press(p, UI.t("aria.reset"), hold = { Ruler.arrowHold() }) { Ruler.arrowTap() }.padding(start = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val ink = p.ink(if (own) T.ink2 else T.ink3)
                    Ico("reset", { ink.value }, Modifier.offset(y = (rows.number - 5.5f - (rows.read + 2) / 2).dp))
                }
            }
        }
    }
}

private fun spoken(r: Readout) = if (r.word.isEmpty()) r.num else r.num + " " + r.word

/** The number and its word over the hairline, on the phone. Drawn from the model: a move composes nothing. */
@Composable
private fun Number(L: Layout, rows: Rows, measurer: TextMeasurer) {
    val p = rememberPress()
    val num = Type.roNum.bound()
    val word = Type.roWord.bound()
    val ink = p.ink()
    val value = settled { State.read(State.frame.sel.control) }
    Canvas(
        Modifier.fillMaxWidth().height(rows.read.dp).graphicsLayer()
            .then(Ruler.readout(p)).semantics { contentDescription = spoken(value) },
    ) {
        Live.value
        val id = State.frame.sel.control
        val r = State.read(id)
        val n = measurer.measure(r.num, num, softWrap = false, maxLines = 1)
        val w = if (r.word.isEmpty()) null else measurer.measure(r.word, word, softWrap = false, maxLines = 1)
        val gap = 5.dp.toPx()
        // ↺ on the right and «ТОНКО» on the left are left alone; a word that does not fit drops out whole
        val side = if (Ruler.dragging || State.isModified(id)) 40.dp else 4.dp
        val fits = w != null && n.size.width + gap + w.size.width <= size.width - 2 * side.toPx()
        val x = ((size.width - n.size.width - if (fits) gap + w!!.size.width else 0f) / 2).roundToInt().toFloat()
        val y = rows.number.dp.toPx()
        drawText(n, T.ink, Offset(x, y - n.firstBaseline))
        if (fits) drawText(w!!, ink.value, Offset(x + n.size.width + gap, y - w.firstBaseline))
    }
}

/** The numerals of the tape, laid out once each. */
private class Numerals(private val measurer: TextMeasurer, private val style: TextStyle) {
    private val done = HashMap<String, TextLayoutResult>()
    fun of(text: String): TextLayoutResult {
        if (done.size > 400) done.clear()
        return done.getOrPut(text) { measurer.measure(text.uppercase(), style, softWrap = false, maxLines = 1) }
    }
    /** The tracking after the last letter, em of 12 px. */
    fun track(density: Float) = .48f * density
}

private val triangle = Path()

/** One drawing of the tape, on whole pixels. */
private fun DrawScope.tape(rows: Rows, numerals: Numerals) {
    val s = Ruler.scale ?: return
    val r = density
    val W = size.width / r
    val t = SystemClock.uptimeMillis()
    val fixed = Ruler.needle
    val pos = Ruler.pos.toFloat()
    val mag = Ruler.mag
    val one = max(1, r.roundToInt()).toFloat()
    val half = (one.toInt() shr 1).toFloat()
    val thick = max(1, (1.5f * r).roundToInt()).toFloat()
    fun px(v: Float) = (v * r).roundToInt().toFloat()
    val yb = px(rows.base)
    val bottom = yb + one
    fun bar(color: Color, x: Float, y: Float, w: Float, h: Float, a: Float) = drawRect(color, Offset(x, y), Size(w, h), a)

    /** One scale. k: 1, or 10 for the magnified tape of the fine gear. In the second drawing the range spans the window less 12 on each side. */
    fun layer(k: Float, a: Float) {
        fun at(p: Double) = if (fixed) 12 + p.toFloat() * (W - 24) / LENGTH else W / 2 + k * (p.toFloat() - pos)

        // the baseline, only as long as the scale: beyond its ends the band is empty
        val b0 = max(0f, px(at(0.0)) - half)
        val b1 = min(size.width, px(at(LENGTH.toDouble())) - half + one)
        if (b1 > b0) bar(T.line, b0, yb, b1 - b0, one, a)

        val list = if (fixed || k == 1f) Ruler.coarse
        else s.ticks(Gear.FINE, s.v(pos - W / (2 * k) - 6.0), s.v(pos + W / (2 * k) + 6.0))
        val yText = px(rows.numerals)
        val track = numerals.track(r)
        for (tick in list) {
            if (fixed && tick.kind == "minor") continue
            val x = at(tick.p)
            if (x < -48 || x > W + 48) continue
            val len = px(if (tick.kind == "minor") 6f else if (tick.kind == "major") 12f else 18f)
            bar(if (tick.kind == "minor") T.tick else T.ink3, px(x) - half, bottom - len, one, len, a)
            val text = tick.label
            if (text != null && (!fixed || tick.kind == "end")) {
                // A numeral is whole or absent: cut at the end of the tape, «−1» would read as «1». It fades over its last 12 dp.
                val m = numerals.of(text)
                val wide = (m.size.width - track) / 2
                var xt = x * r
                val room = min(xt - wide, size.width - xt - wide)
                if (fixed) xt = xt.coerceIn(wide, size.width - wide) else if (room <= 0) continue
                // On the phone the number itself stands right above the hairline: a numeral gives way there instead of being struck through.
                val clear = if (rows.phone && !fixed) ((abs(xt - size.width / 2) - wide) / (8 * r)).coerceIn(0f, 1f) else 1f
                drawText(m, T.ink3, Offset(xt - wide, yText - m.firstBaseline), if (fixed) a else a * clear * min(1f, room / (12 * r)))
            }
        }

        // the default: its notch, the numeral of the second drawing, the triangle under the baseline
        val xd = at(Ruler.pd)
        val xv = at(Ruler.pos)
        if (xd > -8 && xd < W + 8) {
            val x = (xd * r - thick / 2).roundToInt().toFloat()
            bar(T.ink2, x, bottom - px(18f), thick, px(18f), a)
            if (fixed && xd > 52 && xd < W - 52) {
                val m = numerals.of(Ruler.defLabel)
                drawText(m, T.ink3, Offset(xd * r - (m.size.width - track) / 2, yText - m.firstBaseline), a)
            }
            val cx = x + thick / 2
            val hw = 3 * r
            triangle.rewind()
            triangle.moveTo(cx, px(rows.notchTop))
            triangle.lineTo(cx + hw, px(rows.notchEnd))
            triangle.lineTo(cx - hw, px(rows.notchEnd))
            triangle.close()
            if (State.get(Ruler.id) == s.def) drawPath(triangle, T.ink, a) else drawPath(triangle, T.tick, a, Stroke(one))
        }

        // the exposed strip: from the default to the value
        val e0 = px(min(xd, xv).coerceIn(0f, W))
        val e1 = px(max(xd, xv).coerceIn(0f, W))
        if (e1 - e0 > .5f * r) bar(T.ink2, e0, (yb + one / 2 - r).roundToInt().toFloat(), e1 - e0, max(2, (2 * r).roundToInt()).toFloat(), a)
    }

    if (fixed) layer(1f, 1f) else {
        if (mag < 1f) layer(1f, 1f - mag)
        if (mag > 0f) layer(10f, mag)
    }
    val hx = if (fixed) 12 + pos * (W - 24) / LENGTH else W / 2

    if (mag > 0f) numerals.of(UI.t("fine.tag")).let { drawText(it, T.ink2, Offset(px(2f), px(rows.tag) - it.firstBaseline), mag) }

    // the hairline: the value is what stands under it
    bar(if (t < Ruler.hairUntil) T.ink else T.safe, (hx * r - thick / 2).roundToInt().toFloat(), px(rows.hairTop), thick, px(rows.hairEnd) - px(rows.hairTop), 1f)

    if (t < Ruler.endUntil) {               // the end tick answers a hard stop; it lies under the hairline, so it goes on top
        val xe = if (fixed) 12 + Ruler.endP.toFloat() * (W - 24) / LENGTH else W / 2 + (if (mag > .5f) 10 else 1) * (Ruler.endP.toFloat() - pos)
        bar(T.ink, px(xe) - half, bottom - px(18f), one, px(18f), 1f)
    }
}
