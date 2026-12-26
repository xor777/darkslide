package app.darkslide.views

import java.time.LocalDate
import kotlin.math.abs

/* The arithmetic of the time tape (TimeTape.kt), without Android. */

/** A list as long as it is laid out, px: its items are [heights] high and [room] of it is seen at once. A place on it is 0 at its beginning and 1 at its end. */
internal class Length(heights: IntArray, val room: Int) {
    private val tops = IntArray(heights.size + 1).also { for (i in heights.indices) it[i + 1] = it[i] + heights[i] }
    val total get() = tops.last()
    /** So far the list scrolls. */
    private val span = maxOf(0, total - room)

    /** The place of a list that stands [offset] px into its item [first]. What begins on the last screen never comes to its top: it is at the end. */
    fun place(first: Int, offset: Int = 0): Float =
        if (span == 0) 0f else ((tops[first.coerceIn(tops.indices)] + offset) / span.toDouble()).toFloat().coerceIn(0f, 1f)

    /** The item at the top of the list at [place]. */
    fun item(place: Float): Int = find(px(place))
    /** How far the list stands into its [item] there, px. */
    fun offset(place: Float): Int = px(place) - tops[item(place)]
    private fun px(place: Float) = Math.round(place.toDouble() * span).toInt()
    private fun find(px: Int) = tops.binarySearch(px).let { if (it >= 0) it else -it - 2 }.coerceIn(0, maxOf(0, tops.size - 2))

    /**
     * The item beside the handle at [place]. The handle goes down the room while the list goes through it, so what stands
     * beside it is at the same share of the whole length: the first item at 0, the last one at 1, also when it began on the last screen.
     */
    fun beside(place: Float): Int = find(Math.round(place.toDouble() * total).toInt().coerceAtMost(total - 1))
    /** The place at which the handle comes beside the beginning of [item]. */
    fun mark(item: Int): Float = if (total == 0) 0f else (tops[item.coerceIn(tops.indices)] / total.toDouble()).toFloat()
}

/** What the plate says over a part of the list: a month of a [year], a [film], or, without both, the examples. */
internal data class Said(val text: String, val year: Int? = null, val film: Boolean = false)

private val MONTHS = "Январь Февраль Март Апрель Май Июнь Июль Август Сентябрь Октябрь Ноябрь Декабрь".split(' ')
internal fun month(d: LocalDate) = Said("${MONTHS[d.monthValue - 1]}\u00A0${d.year}", d.year)

/** The handle comes beside the beginning of a month or a film at the place [at]; [year]: a year begins with it. */
internal class Mark(val at: Float, val year: Int?)

/** [said]: over each item of the list. The examples have no mark. */
internal fun marks(length: Length, said: List<Said>): List<Mark> {
    val out = ArrayList<Mark>()
    var before: Said? = null
    said.forEachIndexed { i, s ->
        if (s != before && (s.year != null || s.film)) out.add(Mark(length.mark(i), s.year.takeIf { it != before?.year }))
        before = s
    }
    return out
}

/**
 * Those of [marks] that carry the digits of their year: on a tape [way] long none stands closer than [apart] to another.
 * Of two that would, the year that takes more of the tape keeps its digits; of two equal ones, the earlier.
 */
internal fun digits(marks: List<Mark>, way: Float, apart: Float): List<Mark> {
    val years = marks.filter { it.year != null }
    fun long(i: Int) = (years.getOrNull(i + 1)?.at ?: 1f) - years[i].at
    val out = ArrayList<Mark>()
    for (i in years.indices.sortedByDescending { long(it) }) if (out.all { abs(it.at - years[i].at) * way >= apart }) out.add(years[i])
    return out.sortedBy { it.at }
}
