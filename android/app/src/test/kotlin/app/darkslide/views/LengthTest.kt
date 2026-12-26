package app.darkslide.views

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LengthTest {
    // items of different heights, 1 000 px in all; 200 of them are seen
    private val l = Length(intArrayOf(100, 300, 50, 250, 300), 200)
    private fun says(vararg d: String) = d.map { month(LocalDate.parse("$it-05")) }

    @Test fun aPlaceIsTheShareOfTheLengthInPx() {
        assertEquals(1000, l.total)
        assertEquals(0f, l.place(0), 0f)
        assertEquals(.125f, l.place(1), 1e-6f)
        assertEquals(.5f, l.place(2), 1e-6f)
        assertEquals(.55f, l.place(2, 40), 1e-6f)
        assertEquals("the last screen", 1f, l.place(4, 100), 0f)
        assertEquals("beyond it", 1f, l.place(4, 250), 0f)
        assertEquals("no such item", 1f, l.place(99), 0f)
    }

    @Test fun andTheWayBack() {
        fun at(p: Float) = l.item(p) to l.offset(p)
        assertEquals(0 to 0, at(0f))
        assertEquals(0 to 99, at(99 / 800f))
        assertEquals("the edge belongs to the next one", 1 to 0, at(.125f))
        assertEquals(2 to 40, at(.55f))
        assertEquals("the end shows the last screen", 4 to 100, at(1f))
        for (y in 0..800) assertEquals(y / 800f, at(y / 800f).let { (i, o) -> l.place(i, o) }, 1e-6f)
    }

    @Test fun aLongListKeepsItsPixels() {
        val long = Length(IntArray(20_000) { 500 + it % 7 }, 2500)
        for (y in listOf(1, 77_777, 5_000_001, long.total - 2501)) {
            val p = (y / (long.total - 2500.0)).toFloat()
            val top = (0 until long.item(p)).sumOf { 500 + it % 7 } + long.offset(p)
            assertTrue("$y: $top", kotlin.math.abs(top - y) <= 1)
        }
    }

    @Test fun aListWithoutAWay() {
        for (s in listOf(Length(intArrayOf(), 100), Length(intArrayOf(40, 40), 100))) {
            assertEquals(0f, s.place(0), 0f)
            assertEquals(0, s.item(1f))
            assertEquals(0, s.offset(1f))
        }
    }

    @Test fun theHandleStandsBesideAShareOfTheWholeLength() {
        assertEquals(0, l.beside(0f))
        assertEquals(0, l.beside(.09f))
        assertEquals("the edge belongs to the next one", 1, l.beside(.1f))
        assertEquals(3, l.beside(.45f))
        assertEquals(4, l.beside(1f))
        for (i in 0..4) assertEquals(i, l.beside(l.mark(i)))
        // a month of three frames after two long ones begins on the last screen: it never comes to the top, and is named at the end
        val tail = Length(intArrayOf(500, 500, 30), 200)
        assertEquals("by the scroll it is at the end already", 1f, tail.place(2), 0f)
        assertEquals(1, tail.beside(.96f))
        assertEquals(2, tail.beside(tail.mark(2)))
        assertEquals(2, tail.beside(1f))
        assertTrue(tail.mark(2) < 1f)
        val long = Length(IntArray(20_000) { 500 + it % 7 }, 2500)
        for (i in listOf(0, 1, 7_777, 19_998, 19_999)) assertEquals(i, long.beside(long.mark(i)))
        for (s in listOf(Length(intArrayOf(), 100), Length(intArrayOf(40, 40), 100))) { assertEquals(0, s.beside(0f)); assertEquals(0f, s.mark(0), 0f) }
        assertEquals(1, Length(intArrayOf(40, 40), 100).beside(1f))
    }

    @Test fun aMarkForEveryMonthAndTheYearWithItsFirst() {
        val said = listOf(Said("Примеры")) + says("2023-11", "2023-11", "2024-03", "2026-03")
        val m = marks(l, said)
        assertEquals("where the handle comes beside them", listOf(.1f, .45f, .7f), m.map { it.at })
        assertEquals("the same month of another year is another one", listOf(2023, 2024, 2026), m.map { it.year })
        assertEquals("Март\u00A02024", said[3].text)
        val months = marks(l, says("2024-01", "2024-02", "2024-02", "2024-12", "2025-01"))
        assertEquals(listOf(2024, null, null, 2025), months.map { it.year })
    }

    @Test fun filmsHaveMarksAndNoYears() {
        val m = marks(l, listOf("GOLD", "GOLD", "TRI-X", "TRI-X", "HP5").map { Said(it, film = true) })
        assertEquals(listOf(0f, .4f, .7f), m.map { it.at })
        assertTrue(m.all { it.year == null })
        assertTrue(digits(m, 1000f, 16f).isEmpty())
    }

    @Test fun digitsThatWouldCrowdAreLeftOut() {
        fun shown(way: Float, vararg at: Float) = digits(at.mapIndexed { i, a -> Mark(a, 2020 + i) }, way, 16f).map { it.year }
        assertEquals("16 apart is enough", listOf(2020, 2022, 2023), shown(100f, 0f, .1f, .16f, .5f))
        assertEquals("the year that takes more of the tape keeps its digits", listOf(2020, 2023), shown(100f, 0f, .3f, .34f, .4f))
        assertEquals("a short year before a long one gives way", listOf(2020, 2022), shown(100f, 0f, .3f, .4f))
        assertEquals("of equal ones the earlier", listOf(2020, 2022), shown(40f, 0f, .25f, .5f, .75f))
        assertEquals(listOf(2020, 2021, 2022, 2023), shown(200f, 0f, .1f, .18f, .5f))
        assertEquals("a month is not asked", listOf(2021), digits(listOf(Mark(0f, null), Mark(.01f, 2021)), 100f, 16f).map { it.year })
    }
}
