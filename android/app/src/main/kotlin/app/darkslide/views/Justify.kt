package app.darkslide.views

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** A row of frames, px: the frames [from] until [until], [height], where each begins and how wide it is. */
internal class Line(val from: Int, val until: Int, val height: Int, val x: IntArray, val w: IntArray)

/** A row left this little short is drawn out to the edge; more, and it stays as it is. */
private const val FULL = 1.15f
/** A last row that fills less than this share of the width counts as so far from the wanted height: better one frame more above. */
private const val LONE = .3f
private const val ALONE = .2f

/**
 * Whole frames of the proportions [ratios] in rows [width] px wide, [gap] px apart. A row that is full reaches from edge to
 * edge, so its height follows from what is in it; the breaks are chosen so that all heights come as near to [want] as they
 * can. The last row is not stretched: it is as high as the one before.
 */
internal fun justify(ratios: FloatArray, width: Int, gap: Int, want: Int): List<Line> {
    val n = ratios.size
    if (n == 0) return emptyList()
    val cost = FloatArray(n + 1) { Float.MAX_VALUE }.also { it[0] = 0f }
    val back = IntArray(n + 1)
    val height = FloatArray(n + 1)
    for (end in 1..n) {
        var sum = 0f
        var from = end - 1
        while (from >= 0) {
            sum += ratios[from]
            val h = (width - gap * (end - from - 1)) / sum
            if (h < want * .4f && from < end - 1) break
            val off = if (end < n || h <= want) abs(ln(h / want)) else if (h > want / LONE) ALONE else 0f
            val c = cost[from] + off * off
            if (c < cost[end]) { cost[end] = c; back[end] = from; height[end] = h }
            from--
        }
    }
    val ends = ArrayList<Int>()
    var e = n
    while (e > 0) { ends.add(e); e = back[e] }
    ends.reverse()
    val out = ArrayList<Line>(ends.size)
    var from = 0
    for (until in ends) {
        val whole = height[until]
        val full = until < n || whole <= want * FULL
        val h = if (full) whole else minOf(whole, out.lastOrNull()?.height?.toFloat() ?: want.toFloat())
        val x = IntArray(until - from)
        val w = IntArray(until - from)
        var at = 0f
        for (i in x.indices) {                       // rounded edges, not rounded widths: the last one ends on the edge
            val next = at + ratios[from + i] * h
            x[i] = at.roundToInt() + gap * i
            w[i] = (next.roundToInt() - at.roundToInt()).coerceAtLeast(1)
            at = next
        }
        out.add(Line(from, until, h.roundToInt(), x, w))
        from = until
    }
    return out
}
