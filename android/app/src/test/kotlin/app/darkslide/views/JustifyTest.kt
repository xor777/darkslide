package app.darkslide.views

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JustifyTest {
    private val W = 1440
    private val GAP = 9
    private val WANT = 450
    private fun rows(vararg r: Float) = justify(r, W, GAP, WANT)

    @Test fun fullRowsReachTheEdgeAndFramesStayWhole() {
        val random = Random(7)
        val kinds = floatArrayOf(.45f, .5625f, .75f, .75f, 1f, 1.333f, 1.333f, 1.5f, 1.778f)
        repeat(200) {
            val ratios = FloatArray(1 + random.nextInt(60)) { kinds[random.nextInt(kinds.size)] }
            val rows = justify(ratios, W, GAP, WANT)
            assertEquals(0, rows.first().from)
            assertEquals(ratios.size, rows.last().until)
            rows.zipWithNext { a, b -> assertEquals(a.until, b.from) }
            for (r in rows) {
                for (i in r.x.indices) {
                    if (i > 0) assertEquals(r.x[i - 1] + r.w[i - 1] + GAP, r.x[i])
                    assertTrue(abs(r.w[i] - ratios[r.from + i] * r.height) <= 2.5f)
                }
                val end = r.x.last() + r.w.last()
                assertTrue(end <= W + 1)
                if (r !== rows.last()) { assertEquals(W, end); assertTrue("${r.height}", r.height in 300..700) }
            }
        }
    }

    @Test fun theLastRowIsNotStretched() {
        val rows = rows(.75f, .75f, .75f, .75f, .75f, .75f)
        assertEquals(listOf(4, 6), rows.map { it.until })
        assertEquals("as high as the one before", rows[0].height, rows[1].height)
        assertEquals(WANT, rows(1.333f).single().height)
        assertTrue(justify(FloatArray(0), W, GAP, WANT).isEmpty())
    }

    @Test fun aNarrowFrameIsNotLeftAlone() {
        val five = rows(.75f, .75f, .75f, .75f, .75f).single()
        assertEquals("a full row, a little lower", W, five.x.last() + five.w.last())
        assertTrue("${five.height}", five.height in 360 until WANT)
    }
}
