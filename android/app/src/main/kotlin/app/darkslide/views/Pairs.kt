package app.darkslide.views

/**
 * Lines set two in a row (0 and 1, 2 and 3, …), the second ones at one place, [x]. A pair that does not fit there is
 * parted: each of its lines takes a row. [parted]: how many were.
 */
internal class Pairs(val x: Int, private val broken: Set<Int>) {
    val parted get() = broken.size
    /** Line [i] and the next of [size] stand in one row. */
    fun together(i: Int, size: Int) = x > 0 && i % 2 == 0 && i + 1 < size && i !in broken
}

/**
 * [widths] of the lines, the [room] and the least [gap] between the columns, px. The place is the middle, or as far to the
 * right of it as parts the fewest pairs. More than one pair parted: one column.
 */
internal fun pairs(widths: List<Int>, room: Int, gap: Int): Pairs {
    val all = (0 until widths.size - 1 step 2).toList()
    val middle = (room + gap) / 2
    fun broken(x: Int) = all.filter { widths[it] + gap > x || widths[it + 1] > room - x }.toSet()
    val x = (listOf(middle) + all.map { widths[it] + gap }.filter { it > middle }.sorted()).minBy { broken(it).size }
    val broken = broken(x)
    return if (broken.size > 1) Pairs(0, all.toSet()) else Pairs(x, broken)
}
