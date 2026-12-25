package app.darkslide.stage

import app.darkslide.feel.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallTapeTest {
    @Test fun theBandNeedsItsHeightAboveThePhoto() {
        assertTrue(SmallTape.above(138.7f, 38.7f))
        assertTrue(SmallTape.above(71f, 38.7f))
        assertFalse(SmallTape.above(70f, 38.7f))
        assertFalse(SmallTape.above(0f, 38.7f))
    }

    @Test fun aStepChangesNothingUnderTheHairline() {
        assertEquals(3 * 56f, SmallTape.under(3, 10, 0f), 0f)
        assertEquals(3 * 56f + 20, SmallTape.under(3, 10, -20f), 0f)
        assertEquals(3 * 56f - 20, SmallTape.under(3, 10, 20f), 0f)
        // 56 dp to the left with entry 3 in hand is entry 4 at rest
        assertEquals(SmallTape.under(4, 10, 0f), SmallTape.under(3, 10, -56f), 0f)
    }

    @Test fun theStripStopsAtItsEnds() {
        assertEquals(0f, SmallTape.under(0, 10, 30f), 0f)
        assertEquals(9 * 56f, SmallTape.under(9, 10, -30f), 0f)
        assertEquals(0f, SmallTape.under(0, 1, 30f), 0f)
        assertEquals(0f, SmallTape.under(0, 1, -30f), 0f)
    }

    @Test fun thePhotosEdgeDoesNotRunThroughTheText() {
        assertEquals(36.7f, SmallTape.over(28.7f, 28.7f), 0f)    // no room: 8 dp under the inset
        for (i in 0..31) {
            val photo = 28f + i
            val top = SmallTape.over(photo, 28f)
            assertTrue("$photo", top >= 28f && (top + 16 <= photo || top >= photo))
        }
    }

    // ---- The steps of a strip of 3 entries

    private class Three(var i: Int) {
        val travel = Turn.Travel()
        fun move(dx: Float) = travel.move(dx) { dir ->
            if (i + dir in 0..2) { i += dir; Signal.TOOTH to true } else Signal.WALL to false
        }
    }

    @Test fun theStripStepsEvery56Dp() {
        val s = Three(0)
        assertNull(s.move(-55f)); assertEquals(0, s.i)
        assertEquals(Signal.TOOTH, s.move(-56f)); assertEquals(1, s.i); assertEquals(0f, s.travel.way, 0f)
        assertEquals(Signal.TOOTH, s.move(-120f)); assertEquals(2, s.i); assertEquals(-8f, s.travel.way, 0f)
    }

    @Test fun theWayBackFromAnEndStartsAtOnce() {
        val s = Three(2)
        assertNull(s.move(-40f))
        assertEquals(Signal.WALL, s.move(-56f))                  // where it always was
        assertNull(s.move(-100f)); assertNull(s.move(-180f))     // told once
        assertEquals(0f, s.travel.way, 0f)
        assertNull(s.move(-160f)); assertEquals(20f, s.travel.way, 0f)
        assertEquals(Signal.TOOTH, s.move(-124f)); assertEquals(1, s.i)
    }
}
