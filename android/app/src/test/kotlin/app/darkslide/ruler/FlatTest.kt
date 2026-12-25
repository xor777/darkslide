package app.darkslide.ruler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlatTest {
    @Test fun restsForTwentyPixelsAndNeverJumps() {
        var s = Flat.unfold(-30.0, Flat.COARSE)
        var rest = 0
        var before = -30.0
        repeat(80) {
            s = Flat.travel(s, 1.0, 1.0, -300.0, 300.0)
            val u = Flat.fold(s, Flat.COARSE)
            assert(u - before in 0.0..1.0 + 1e-9)
            if (u == 0.0) rest++
            before = u
        }
        assertEquals(21, rest)                  // −10 … +10
        assertEquals(30.0, before, 1e-9)
        assertEquals(300.0, Flat.travel(290.0, 500.0, 1.0, -300.0, 300.0), 0.0)
        assertEquals(1.0, Flat.travel(0.0, 10.0, 10.0, -300.0, 300.0), 0.0)
    }

    @Test fun typing() {
        fun keys(vararg k: String, comma: Boolean = true, sign: Boolean = true) = k.fold("") { t, key -> Typing.type(t, key, comma, sign) }
        assertEquals("\u22120,5", keys("sign", ",", ",", "5"))
        assertEquals("5", keys("sign", "5", "sign"))
        assertEquals("35", keys("3", ",", "sign", "5", comma = false, sign = false))
        assertEquals("123456", keys("1", "2", "3", "4", "5", "6", "7"))
        assertEquals(-0.5, Typing.number("\u22120,5")!!, 0.0)
        assertEquals(1.0, Typing.number("1,")!!, 0.0)
        assertNull(Typing.number("\u2212"))
        assertNull(Typing.number(""))
    }

    @Test fun theClickIsShortAndQuiet() {
        val s = Click.samples(48000)
        assertEquals(768, s.size)                                       // 12 ms and 4 ms to ring out
        val peak = s.maxOf { kotlin.math.abs(it.toInt()) }
        assert(peak in 100..1036)                                       // audible at all, never above −30 dB
        assert(s.takeLast(48).all { kotlin.math.abs(it.toInt()) < 5 })  // no cut at its end
    }
}
