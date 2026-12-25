package app.darkslide.views

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The recipe in two columns: no pair overlaps or leaves the room, whatever its lines are. */
class PairsTest {
    @Test fun shortLinesStandInPairs() {
        val p = pairs(listOf(100, 40, 134, 125, 90, 90), 288, 8)
        assertEquals(148, p.x)
        assertEquals(0, p.parted)
        assertTrue(p.together(0, 6) && p.together(2, 6) && p.together(4, 6))
    }

    @Test fun oneLongPairIsPartedAndTheRestStay() {
        val p = pairs(listOf(100, 40, 134, 171, 90, 90), 288, 8)
        assertEquals(1, p.parted)
        assertTrue(p.together(0, 6) && !p.together(2, 6) && p.together(4, 6))
    }

    @Test fun largeTextIsOneColumn() {
        val p = pairs(listOf(200, 100, 200, 100, 60, 60), 288, 8)
        assertEquals(3, p.parted)
        assertFalse((0 until 6).any { p.together(it, 6) })
    }

    @Test fun theColumnMovesOnlyWhereItPartsFewer() {
        assertEquals(172, pairs(listOf(160, 100, 90, 90), 288, 12).x)
        val p = pairs(listOf(160, 100, 90, 116, 90, 124), 288, 12)      // at 172 two pairs would be parted, at the middle one
        assertEquals(150, p.x)
        assertEquals(1, p.parted)
    }

    @Test fun nothingOverlaps() {
        val r = java.util.Random(7)
        repeat(2000) {
            val w = List(1 + r.nextInt(13)) { 30 + r.nextInt(180) }
            val p = pairs(w, 288, 8)
            for (i in w.indices) if (p.together(i, w.size)) assertTrue(w[i] + 8 <= p.x && p.x + w[i + 1] <= 288)
        }
    }
}
