package app.darkslide.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {
    private fun near(want: Float, got: Float) = assertEquals(want, got, 0.01f)

    @Test fun theRowsKeepOutOfTheSystemsSwipeStrip() {
        // the owner's phone: gesture navigation with its bar hidden, 320 x 704 dp, status bar 35.6
        near(24f, bottomInset(0f, 24f, 320f, 668.4f))
        // navigation buttons, and a bar that already covers the strip
        near(48f, bottomInset(48f, 0f, 360f, 700f))
        near(48f, bottomInset(48f, 24f, 360f, 700f))
        // a visible gesture bar lower than the strip: the rows rise by the difference
        near(24f, bottomInset(16f, 24f, 320f, 652f))
        // held sideways the strip is kept whole
        near(24f, bottomInset(0f, 24f, 704f, 284f))
    }

    @Test fun theFullViewIsTheWholeWindowHeldEitherWay() {
        val inset = Edges(28f, 0f, 24f, 30f)
        assertEquals(Edges(), Layout(320f, 652f, inset).padding(true))
        val wide = Layout(674f, 268f, inset, wide = true, short = true)
        assertEquals(Edges(), wide.padding(true))
        assertEquals(Edges(52f, wide.col + 24f, 48f, 54f), wide.padding(false))
    }

    @Test fun theBackStripIsWhatTheSystemSays() {
        near(30f, backStrip(30f, true))
        near(24f, backStrip(0f, true))              // gestures whose bar is hidden, nothing reported
        near(0f, backStrip(0f, false))              // buttons: the whole width is the photo's
    }

    @Test fun thePhotoComesFirst() {
        // the strip takes no more than the rows can give: 652 - 426.67 - 214 = 11.33
        near(27.33f, bottomInset(16f, 32f, 320f, 652f))
        // a short screen has nothing to give
        near(0f, bottomInset(0f, 24f, 360f, 640f))
        // and on the owner's phone a 3:4 photo still has the full width above the rows
        val h = 668.4f - bottomInset(0f, 24f, 320f, 668.4f)
        val L = Layout(320f, h, Edges(35.6f, 0f, 24f, 0f), false, h < 700f, 1f, 0f, 4.5f)
        assertTrue("free height ${L.mid}", L.mid >= 320f * 4 / 3 - 0.5f)
    }
}
