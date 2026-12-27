package app.darkslide.film

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.ln

class BrightTest {
    /** A layer of one channel that gains up to four times, whole on a screen with four times the headroom. */
    private fun facts(from: Float = 1f, full: Float = 4f, gamma: Float = 1f, eps: Float = 0f) = GainFacts(
        FloatArray(3) { 0f }, FloatArray(3) { ln(4f) }, FloatArray(3) { 1f / gamma }, FloatArray(3) { eps }, FloatArray(3) { eps }, from, full, true,
    )

    @Test fun `a screen without headroom shows none of the layer and one with enough shows all`() {
        assertEquals(0f, BrightMaths.weight(1f, 1f, 4f), 0f)
        assertEquals(0f, BrightMaths.weight(.5f, 1f, 4f), 0f)
        assertEquals(1f, BrightMaths.weight(4f, 1f, 4f), 0f)
        assertEquals(1f, BrightMaths.weight(9f, 1f, 4f), 0f)
    }

    @Test fun `between them the layer comes in by stops`() {
        assertEquals("one stop of two", .5f, BrightMaths.weight(2f, 1f, 4f), 1e-6f)
        assertEquals("a layer that begins at a stop: none below it", 0f, BrightMaths.weight(2f, 2f, 8f), 0f)
        assertEquals("and half of it a stop above", .5f, BrightMaths.weight(4f, 2f, 8f), 1e-6f)
        assertEquals("a layer that is whole from the start", 1f, BrightMaths.weight(1.5f, 1f, 1f), 0f)
    }

    @Test fun `white under the brightest of the layer is the brightest of the screen`() {
        val f = facts()
        assertEquals("all of the layer on a screen of four: 1 x 4 / 4", 1f, BrightMaths.apply(1f, 1f, f, 0, 1f, 4f), 1e-6f)
        assertEquals("white where the layer is empty stands at a quarter", .25f, BrightMaths.apply(1f, 0f, f, 0, 1f, 4f), 1e-6f)
        assertEquals("half of the layer's stops", .5f, BrightMaths.apply(1f, .5f, f, 0, 1f, 4f), 1e-6f)
        assertEquals("half the weight on a screen of two: 1 x 2 / 2", 1f, BrightMaths.apply(1f, 1f, f, 0, .5f, 2f), 1e-6f)
        assertEquals("no weight: the picture as it is", .3f, BrightMaths.apply(.3f, 1f, f, 0, 0f, 1f), 1e-6f)
    }

    @Test fun `the layer's own gamma and offsets are taken`() {
        assertEquals("gamma 2: a quarter stands for a half", .5f, BrightMaths.apply(1f, .25f, facts(gamma = 2f), 0, 1f, 4f), 1e-6f)
        val e = 1f / 64
        assertEquals("(0.5 + e) x 4 - e", ((.5f + e) * 4 - e) / 4, BrightMaths.apply(.5f, 1f, facts(eps = e), 0, 1f, 4f), 1e-6f)
    }
}
