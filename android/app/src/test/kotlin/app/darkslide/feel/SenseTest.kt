package app.darkslide.feel

import app.darkslide.core.Gear
import app.darkslide.core.Scale
import app.darkslide.core.UI
import app.darkslide.core.scale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenseTest {
    private val n = Numbers()

    // ---- The click-stops of the real scales

    private fun scale(id: String, film: String = "gold200"): Scale = UI.scale(id, film)!!
    private fun values(s: Scale, gear: String = Gear.COARSE, apart: Double = n.apart) = Stops.of(s, gear, apart).map { p -> Math.round(s.v(p) * 1000) / 1000.0 }
    /** The step between two stops and the travel between them. */
    private fun check(id: String, step: Double, dp: Double, fine: Double, fineDp: Double, film: String = "gold200") {
        val s = scale(id, film)
        for ((gear, want, wide) in listOf(Triple(Gear.COARSE, step, dp), Triple(Gear.FINE, fine, fineDp))) {
            val v = values(s, gear)
            val p = Stops.of(s, gear, n.apart)
            val k = if (gear == Gear.FINE) 10 else 1
            assertEquals("$id $gear", s.min, v.first(), 1e-9)
            assertEquals("$id $gear", s.max, v.last(), 1e-9)
            v.zipWithNext { a, b -> assertEquals("$id $gear", want, b - a, 1e-6) }
            p.zipWithNext { a, b -> assertEquals("$id $gear", wide, (b - a) * k, .1) }
        }
    }

    @Test fun stopsOfTheRealScales() {
        check("exposure", .5, 53.3, .05, 53.3)
        for (id in listOf("push", "density")) check(id, .5, 80.0, .05, 80.0)
        check("lamp", .5, 80.0, .05, 80.0, "e100")
        for (id in listOf("temp", "tint", "chroma", "grade")) check(id, 25.0, 80.0, 1.0, 32.0)
        for (id in listOf("strength", "grain", "halation", "bloom", "vignette")) check(id, 10.0, 64.0, 1.0, 64.0)
    }

    @Test fun stopsOfTheRadiusAreTenthsOfADoubling() {
        val s = scale("halationRadius")
        val p = Stops.of(s, Gear.COARSE, n.apart)
        assertEquals(21, p.size)
        p.zipWithNext { a, b -> assertEquals(32.0, b - a, 1e-6) }
        val fine = Stops.of(s, Gear.FINE, n.apart)
        assertEquals(151, fine.size)
        val gaps = fine.zipWithNext { a, b -> (b - a) * 10 }
        assertEquals(23.1, gaps.min(), .1)
        assertEquals(91.4, gaps.max(), .1)
    }

    @Test fun namedScalesStopWhereTheTakenNameChanges() {
        for ((id, film) in listOf("grainSize" to "gold200", "grade" to "hp5")) {
            val s = scale(id, film)
            assertTrue(id, s.named)
            val p = Stops.of(s, Gear.COARSE, n.apart)
            assertEquals(s.stops!!.size - 1, p.size)
            p.forEachIndexed { i, at ->
                assertEquals(s.stops!![i].v, s.snap(s.v(at - .01)), 0.0)
                assertEquals(s.stops!![i + 1].v, s.snap(s.v(at + .01)), 0.0)
            }
        }
    }

    @Test fun apartDecidesWhichLinesAreStops() {
        val s = scale("exposure")
        assertEquals(61, values(s, apart = 10.0).size)
        assertEquals(13, values(s, apart = 20.0).size)
        assertEquals(listOf(-3.0, -2.0, -1.0, .0, 1.0, 2.0, 3.0), values(s, apart = 60.0))
        assertEquals(emptyList<Double>(), values(s, apart = 200.0))
    }

    @Test fun aHeldStepAnswersOnlyAtStops() {
        val s = scale("exposure")
        val lines = Stops.of(s, Gear.COARSE, n.apart)
        fun step(a: Double, b: Double) = Stops.passed(lines, s.p(a), s.p(b))
        assertTrue(step(.45, .5))
        assertFalse(step(.5, .55))
        assertTrue(step(.55, .5))
        assertFalse(step(.5, .45))
    }

    // ---- What a finger meets. A scale of 300 dp to both sides of the default, stops every 50 dp of the tape

    private val flat = 10.0
    private fun track(x: Double, lo: Double = -310.0, hi: Double = 310.0, lines: List<Double> = (-6..6).filter { it != 0 }.map { it * 50.0 + if (it < 0) -flat else flat }) =
        Track(lines, flat, lo, hi, x, n)

    private class Hand(val t: Track, var x: Double, val lo: Double, val hi: Double) {
        var time = 1000L
        /** The finger travels [by] in one sample; the ends hold the tape. */
        fun by(by: Double, ms: Long = 16): Signal? { time += ms; x = (x + by).coerceIn(lo, hi); return t.move(x, by, time) }
        fun all(vararg by: Double) = by.toList().mapNotNull { by(it) }
    }
    private fun hand(x: Double, lo: Double = -310.0, hi: Double = 310.0) = Hand(track(x, lo, hi), x, lo, hi)

    @Test fun crossingsBetweenTwoSamples() {
        assertEquals(Signal.TOOTH, hand(20.0).by(41.0))                 // over the stop at 60
        assertEquals(Signal.TOOTH, hand(20.0).by(200.0))                // over four: one
        assertEquals(Signal.NOTCH, hand(-100.0).by(200.0))              // over the default and stops
        assertEquals(Signal.WALL, hand(-100.0).by(900.0))               // to the end over all of them
        assertNull(hand(20.0).by(39.0))
        assertEquals(Signal.TOOTH, hand(20.0).by(40.0))                 // standing on it is meeting it
    }

    @Test fun aTremblingFingerIsSilent() {
        val h = hand(20.0)
        assertEquals(Signal.TOOTH, h.by(40.5))
        repeat(20) { assertNull(h.by(if (it % 2 == 0) -2.0 else 2.0)) }
        assertEquals(listOf(Signal.TOOTH), h.all(-3.6, 3.2))            // 3 dp away, and back over it
        // a drag that begins on a stop has met it already
        assertEquals(emptyList<Signal>(), hand(60.0).all(1.0, -2.0, 2.0, -2.0, 1.0))
    }

    @Test fun theRimOfTheDefault() {
        val h = hand(16.0)
        assertEquals(Signal.NOTCH, h.by(-6.5))
        repeat(20) { assertNull(h.by(if (it % 2 == 0) 2.0 else -2.0)) }
        assertEquals(emptyList<Signal>(), h.all(-9.0, -9.0, -2.0))      // through the spot and out: nothing
        assertEquals(emptyList<Signal>(), h.all(2.0))                   // 1 dp outside is not away
        assertEquals(listOf(Signal.NOTCH), h.all(-6.0, 5.0))
        // a drag that begins inside, and one that begins a step beside it
        assertEquals(emptyList<Signal>(), hand(0.0).all(9.0, 3.0, -3.0))
        assertEquals(Signal.NOTCH, hand(13.0).by(-4.0))
    }

    @Test fun noToothBesideTheRim() {
        val t = Hand(track(12.0, lines = listOf(-14.0, 15.9, 16.0, 40.0)), 12.0, -310.0, 310.0)
        assertNull(t.by(3.95))
        assertEquals(Signal.TOOTH, t.by(.1))
        assertEquals(listOf(Signal.NOTCH), t.all(-10.0, -22.0))
    }

    @Test fun anEndIsToldOnce() {
        val h = hand(280.0)
        assertEquals(Signal.WALL, h.by(40.0))
        repeat(20) { assertNull(h.by(30.0)) }
        repeat(20) { assertNull(h.by(if (it % 2 == 0) -4.0 else 6.0)) }
        assertEquals(listOf(Signal.WALL), h.all(-6.0, 5.0, 2.0))
    }

    @Test fun aPullAgainstAnEndWhereTheDragBegan() {
        val h = hand(310.0)
        assertEquals(emptyList<Signal>(), h.all(1.0, -1.0, 4.0, 4.0))
        assertEquals(Signal.WALL, h.by(4.0))
        assertEquals(emptyList<Signal>(), h.all(50.0, 50.0))
        val trembling = hand(310.0)
        repeat(40) { assertNull(trembling.by(if (it % 2 == 0) 2.0 else -2.0)) }
    }

    @Test fun aDefaultThatIsAnEnd() {
        // «Сила»: from −330 to 0, the spot is its last 10 dp
        fun strength(x: Double) = hand(x, -330.0, 0.0)
        val h = strength(-30.0)
        assertEquals(Signal.NOTCH, h.by(-21.0 + 42.0))
        assertNull(h.by(4.0, 40))
        assertNull(h.by(4.0, 40))
        assertEquals(Signal.WALL, h.by(4.0, 40))
        repeat(5) { assertNull(h.by(20.0)) }
        assertNull(h.by(-9.0))                                          // still home
        assertNull(h.by(20.0))
        assertEquals(listOf(Signal.NOTCH), h.all(-15.0, 9.0))
        // thrown at it: home first, and the Wall only for a finger that is still pulling when the Notch is over
        val fast = strength(-300.0)
        assertEquals(Signal.NOTCH, fast.by(400.0, 8))
        assertNull(fast.by(100.0, 8))
        assertEquals(Signal.WALL, fast.by(100.0, 60))
        // from its rest outward
        assertEquals(listOf(Signal.WALL), strength(0.0).all(6.0, 6.0, 6.0))
    }

    @Test fun theUprightList() {
        // five rows of 30 dp: no flat spot, two ends
        val h = Hand(Track(List(4) { (it + .5) * 30 }, -1.0, 0.0, 120.0, 30.0, n), 30.0, 0.0, 120.0)
        assertEquals(listOf(Signal.TOOTH, Signal.TOOTH, Signal.TOOTH, Signal.WALL), h.all(16.0, 1.0, -1.0, 28.0, 10.0, 10.0, 10.0, 10.0, 10.0))
        assertEquals(Signal.WALL, h.by(-200.0))
    }

    // ---- What of it is played

    private fun Gate.at(s: Signal, t: Long, w: Weight = Weight.PACE) = ask(s, t, t, w)

    @Test fun aSlowToothIsFullAFastOneLight() {
        val g = Gate(n)
        assertEquals(.7, g.at(Signal.TOOTH, 1000).strength, 0.0)
        assertEquals(.5, g.at(Signal.TOOTH, 1250).strength, 0.0)
        assertEquals(.7, g.at(Signal.TOOTH, 1501).strength, 0.0)
        assertEquals(.5, g.at(Signal.TOOTH, 2000, Weight.LIGHT).strength, 0.0)
        assertEquals(.7, g.at(Signal.TOOTH, 2100, Weight.FULL).strength, 0.0)
    }

    @Test fun teethLiftAtSpeed() {
        val g = Gate(n)
        val times = listOf(1000L, 1060, 1119, 1178, 1267, 1357, 1417, 1470)
        assertEquals(listOf(true, true, false, false, false, true, true, false), times.map { g.at(Signal.TOOTH, it).reason == null })
        assertNull(g.at(Signal.NOTCH, 1475).reason)                     // the others always play
    }

    @Test fun rankAndQuiet() {
        val g = Gate(n)
        assertNull(g.at(Signal.TOOTH, 1000).reason)
        assertNull(g.at(Signal.LATCH, 1010).reason)
        assertNull(g.at(Signal.NOTCH, 1020).reason)
        assertNull(g.at(Signal.WALL, 1030).reason)
        for (s in Signal.entries) assertTrue(g.at(s, 1089).reason!!.startsWith("quiet"))
        assertNull(g.at(Signal.NOTCH, 1090).reason)
        assertNull(g.at(Signal.TOOTH, 1150 + 90).reason)
    }

    @Test fun lateIsDropped() {
        assertNull(Gate(n).ask(Signal.TOOTH, 1000, 1050).reason)
        assertEquals("late", Gate(n).ask(Signal.TOOTH, 1000, 1051).reason)
        for (s in listOf(Signal.NOTCH, Signal.WALL, Signal.LATCH)) {
            assertNull(Gate(n).ask(s, 1000, 1100).reason)
            assertEquals("late", Gate(n).ask(s, 1000, 1101).reason)
        }
    }

    @Test fun numbersByName() {
        assertTrue(n.put("apart", 10.0) && n.put("notch", .5))
        assertEquals(10.0, n.apart, 0.0)
        assertEquals(.5, n.notch, 0.0)
        assertFalse(n.put("notch", 1.1) || n.put("lift", -1.0) || n.put("lift", Double.NaN) || n.put("nothing", 1.0))
    }
}
