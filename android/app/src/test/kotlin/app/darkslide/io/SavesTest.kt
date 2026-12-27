package app.darkslide.io

import app.darkslide.core.Bus
import app.darkslide.core.StateModel
import app.darkslide.core.UI
import app.darkslide.core.toEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavesTest {
    private val model = StateModel(Bus()).also { it.load() }
    private val saves = Saves()

    private fun slip(key: String, edge: Int = 0, png: Boolean = false) = Slip(key, "content://x/$key", UI.toEngine(model.frame), edge, png)
    /** A tap on «Сохранить» with [key] in hand, as Io does it. */
    private fun tap(key: String, t: Long): Tap = saves.tap(key, t).also { if (it == Tap.TAKE) saves.take(slip(key)) else if (it == Tap.DROP) saves.drop(key) }

    // ---- What a tap captures

    @Test fun whatTheTapSawStaysWhateverTheHandDoesNext() {
        model.set("exposure", 0.5)
        val s = slip("a")
        val film = s.look.film!!.id
        val paper = s.look.paper?.id
        val params = s.look.params.toMap()
        model.set("exposure", -1.0)
        model.set("strength", 40.0)
        model.applyFilm("trix400")
        assertEquals(film, s.look.film!!.id)
        assertEquals(paper, s.look.paper?.id)
        assertEquals(params, s.look.params)
        assertEquals(0.5, s.look.params.getValue("exposure"), 0.0)
        assertEquals(1.0, s.look.strength, 0.0)
        assertFalse("another film is another file", s.same(slip("a")))
    }

    @Test fun anotherShareOfTheBrightnessLayerIsAnotherFile() {
        val look = UI.toEngine(model.frame)
        val plain = Slip("a", "content://x/a", look, 0, false)
        assertTrue(plain.same(Slip("a", "content://x/a", look, 0, false)))
        assertFalse(plain.same(Slip("a", "content://x/a", look, 0, false, hdr = 100)))
        assertFalse(Slip("a", "content://x/a", look, 0, false, hdr = 50).same(Slip("a", "content://x/a", look, 0, false, hdr = 100)))
    }

    @Test fun theSameFileIsWaitedForOnce() {
        assertTrue(saves.take(slip("a")))
        assertFalse("tapped again, nothing changed", saves.take(slip("a")))
        assertTrue("another photo", saves.take(slip("b")))
        assertTrue("another size", saves.take(slip("a", edge = 3000)))
        assertTrue("another type", saves.take(slip("a", png = true)))
        model.set("exposure", 1.0)
        assertTrue("developed on", saves.take(slip("a")))
        assertEquals(5, saves.left)
    }

    // ---- The queue

    @Test fun savesAreMadeInTheOrderOfTheirTaps() {
        assertTrue(saves.idle)
        assertEquals(Tap.TAKE, tap("a", 0))
        assertEquals("a", saves.next()!!.key)
        assertEquals("the hand moved on: nothing is refused or stopped", Tap.TAKE, tap("b", 100))
        assertEquals(Tap.TAKE, tap("c", 200))
        assertEquals("a", saves.now!!.key)
        saves.over(300, made = true)
        assertEquals("b", saves.next()!!.key)
        saves.over(400, made = false)
        assertEquals("one that failed does not hold up the next", "c", saves.next()!!.key)
        saves.over(500, made = true)
        assertNull(saves.next())
        assertTrue(saves.idle)
    }

    @Test fun aSecondTapStopsThisFramesOwnSaveAlone() {
        tap("a", 0)
        saves.next()
        assertEquals("a double tap", Tap.NOTHING, tap("a", 499))
        assertEquals(Tap.STOP, tap("a", 500))
        saves.over(500, made = false)
        assertEquals("nor does it begin what it stopped", Tap.NOTHING, tap("a", 900))
        assertEquals(Tap.TAKE, tap("a", 1000))
    }

    @Test fun aSecondTapCallsAWaitingFrameBackAndLeavesTheOthers() {
        tap("a", 0)
        saves.next()
        assertEquals(Tap.TAKE, tap("b", 1000))
        assertEquals("a double tap", Tap.NOTHING, tap("b", 1400))
        assertEquals(Tap.TAKE, tap("c", 1500))
        assertTrue(saves.waits("b"))
        assertEquals(Tap.DROP, tap("b", 2100))
        assertFalse(saves.waits("b"))
        assertEquals("the one being made and the other one go on", 1, saves.left)
        assertEquals("a", saves.now!!.key)
        assertEquals("nor does a double tap take back what it called back", Tap.NOTHING, tap("b", 2400))
        assertEquals(Tap.TAKE, tap("b", 2700))
        saves.over(2800, made = true)
        assertEquals("c", saves.next()!!.key)
        saves.over(2900, made = true)
        assertEquals("b", saves.next()!!.key)
        assertEquals("now it is its own", Tap.STOP, tap("b", 3300))
    }

    @Test fun callingBackTakesEveryFileThatWaitsForTheFrameAndNotTheOneBeingMade() {
        assertTrue(saves.take(slip("a")))
        saves.next()
        assertTrue(saves.take(slip("a", edge = 3000)))
        assertTrue(saves.take(slip("b")))
        assertTrue(saves.take(slip("a", png = true)))
        assertEquals(listOf(3000, 0), saves.drop("a").map { it.edge })
        assertEquals("a", saves.now!!.key)
        assertEquals(1, saves.left)
        assertTrue(saves.drop("a").isEmpty())
    }

    @Test fun aLateTapDoesNotSaveTwiceButTheNextFrameIsTakenAtOnce() {
        tap("a", 0)
        saves.next()
        saves.over(1000, made = true)
        assertEquals("it came to stop what is done", Tap.NOTHING, tap("a", 1200))
        assertEquals(Tap.TAKE, tap("b", 1201))
        assertEquals(Tap.TAKE, tap("a", 2500))
    }
}
