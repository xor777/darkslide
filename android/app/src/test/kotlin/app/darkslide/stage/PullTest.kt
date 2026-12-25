package app.darkslide.stage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PullTest {
    @Test fun nothingIsDecidedWithin12Dp() {
        assertNull(Gestures.told(8f, 8f, 11f))
        assertNull(Gestures.told(-11.9f, 0f, -11.9f))
    }

    @Test fun theMiddleMovedMoreThanTheDistance() {
        assertEquals(true, Gestures.told(13f, 2f, 5f))
        assertEquals(true, Gestures.told(-13f, 2f, -12f))
        assertEquals(false, Gestures.told(6f, 0f, 12f))          // one finger stands, the other leaves it
        assertEquals(false, Gestures.told(0f, 0f, -14f))
    }

    @Test fun upAndDownIsNoPull() = assertEquals(false, Gestures.told(5f, 14f, 0f))

    @Test fun aThirdOrAThrowLands() {
        assertFalse(Pull.lands(-100f, 0f, 320f))
        assertTrue(Pull.lands(-107f, 0f, 320f))
        assertTrue(Pull.lands(107f, 0f, 320f))
        assertTrue(Pull.lands(-20f, -900f, 320f))
        assertTrue(Pull.lands(20f, 900f, 320f))
    }

    @Test fun aHandThatTakesItBackDoesNotLandIt() {
        assertFalse(Pull.lands(-200f, 900f, 320f))
        assertFalse(Pull.lands(20f, -900f, 320f))
        assertFalse(Pull.lands(0f, 2000f, 320f))
    }

    @Test fun aQuickWayBackFromALookIsNoThrow() {
        // 140 dp to the left and back to where the fingers came down, or 5 dp beyond: the film stands 12 or 17 dp to the right
        assertFalse(Pull.out(12f, 0f, -140f, 0f))
        assertFalse(Pull.out(17f, 5f, -140f, 0f))
        assertFalse(Pull.out(-7f, 5f, 0f, 90f))
        assertFalse(Pull.lands(17f, 900f, 320f, out = false))
        // past a third of the width it lands all the same, and a tremble at the beginning takes no throw away
        assertTrue(Pull.lands(120f, 900f, 320f, out = false))
        assertTrue(Pull.out(-20f, -32f, -32f, 3f))
        assertTrue(Pull.out(60f, 72f, -40f, 72f))
    }

    @Test fun fingersThatOpenAgainFindTheWholePhoto() {
        // 200 dp apart, a pinch from 188 on: down to 90, back to 200, on to 220
        val give = 200 / 188f
        var all = 1f
        var spare = 1f
        fun to(from: Float, gap: Float) { val (a, s) = Pull.sized(all, spare, gap / from, give); all = a; spare = s }
        to(188f, 90f); assertEquals(90 / 188f, all, 1e-4f)
        to(90f, 170f); assertEquals(170 / 188f, all, 1e-4f)
        to(170f, 194f); assertEquals(1f, all, 0f)
        to(194f, 200f); assertEquals(1f, all, 0f)
        to(200f, 220f); assertEquals(1.1f, all, 1e-4f)
        to(220f, 194f); assertEquals(1f, all, 0f)
        to(194f, 141f); assertEquals(.75f, all, 1e-4f)
        // fingers that opened first have nothing to spare
        assertEquals(1.2f, Pull.sized(1f, 1f, 1.2f, 1f).first, 1e-4f)
        assertEquals(1.5f, Pull.sized(1.2f, 1f, 1.25f, 1f).first, 1e-4f)
    }

    @Test fun aThrowNeedsTwoSamplesAndNoRest() {
        val s = Gestures.Speed()
        s.at(1000, 100f)
        assertEquals(0f, s.now(1001), 0f)
        s.at(1016, 60f)
        assertEquals(-2500f, s.now(1020), 1f)
        assertEquals(0f, s.now(1100), 0f)                        // it stood still before the lift
        for (i in 1..20) s.at(1016L + 16 * i, 60f + 8 * i)       // the way back counts from the last 80 ms
        assertEquals(500f, s.now(1340), 1f)
    }

    @Test fun theBandHasTheFramesInSightOnly() {
        assertEquals(82..118, SmallTape.seen(100f, 320f, 4000))
        assertEquals(0..18, SmallTape.seen(0f, 320f, 4000))
        assertEquals(0..2, SmallTape.seen(1f, 320f, 3))
    }
}
