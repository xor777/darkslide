package app.darkslide.roll

import app.darkslide.core.Bus
import app.darkslide.core.FrameSource
import app.darkslide.core.HistoryEvent
import app.darkslide.core.OwnEvent
import app.darkslide.core.StateModel
import app.darkslide.core.UI
import app.darkslide.core.frameNew
import app.darkslide.core.frameNormal
import app.darkslide.core.frameWithFilm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The loaded recipe follows a real model through its own bus, as Loaded does. */
class LoadedTest {
    private val bus = Bus()
    private val s = StateModel(bus).also { it.load() }
    private val hand = Hand(s.frame)
    private var changes = 0
    private val film get() = hand.frame.film

    init {
        fun here() = hand.arrived(s.frame, s.history().i, s.history().steps.size)
        here()
        bus.on("frame") { here() }
        bus.on("history") { e -> e as HistoryEvent; if (hand.stepped(s.frame, e.i, e.n, e.kind)) changes++ }
        bus.on("own") { e -> e as OwnEvent; here(); if (hand.named(s.own(), e.id.takeIf { _ -> e.kind != "deleted" })) changes++ }
    }

    private fun undeveloped(f: app.darkslide.core.Frame, m: Mark?) = app.darkslide.roll.untouched(f, m)
    private fun source() = FrameSource(null, 40, 30)
    /** An untouched photo comes as Io brings it. */
    private fun untouched() { assertTrue(s.reviveOwn(mapOf("frame" to UI.frameNew(UI.NONE)!!.toJson()), source())) }
    private fun developed(film: String, exposure: Double = 0.5) =
        assertTrue(s.reviveOwn(mapOf("frame" to UI.frameWithFilm(s.frame, film).also { it.light["exposure"] = exposure }.toJson()), source()))

    @Test fun atFirstItIsTheRecipeOfTheFrameInHandWithoutItsLight() {
        assertEquals("cs800t", film)
        assertEquals(0.3, s.frame.light["exposure"], 0.0)
        assertEquals(0.0, hand.frame.light["exposure"], 0.0)
    }

    @Test fun aStepOfTheRecipeLoadsItAndAStepOfTheLightDoesNot() {
        s.applyFilm("gold200")
        assertEquals("gold200", film)
        s.set("grain", 44.0)
        assertEquals(44.0, hand.frame.recipe["grain"], 0.0)
        val n = changes
        s.set("exposure", 1.0)
        s.set("temp", 20.0)
        s.undo()
        assertEquals(n, changes)
        s.set("strength", 60.0)
        assertEquals(60.0, hand.frame.strength, 0.0)
        s.resetAll()
        assertEquals(100.0, hand.frame.strength, 0.0)
        assertEquals("the light stays out of it", 0.0, hand.frame.light["exposure"], 0.0)
    }

    @Test fun lookingAtAFrameLoadsNothing() {
        s.applyFilm("gold200")
        untouched()
        assertEquals("nothing is carried over", UI.NONE, s.frame.film)
        assertEquals(1, s.history().steps.size)
        assertEquals("gold200", film)
        developed("trix400")
        s.set("exposure", 1.0)                       // light on a frame with a recipe of its own
        untouched()
        assertEquals("gold200", film)
    }

    @Test fun theOriginalIsNeverLoaded() {
        s.applyFilm("gold200")
        s.set("grain", 44.0)
        val n = changes
        s.applyFilm(UI.NONE)
        assertEquals(n, changes)
        assertEquals("gold200", film)
        assertEquals(44.0, hand.frame.recipe["grain"], 0.0)
        s.undo()
        assertEquals("gold200", film)
        s.redo()
        s.applyFilm("trix400")
        assertEquals("trix400", film)
        s.undo()                                     // to «Оригинал» again: what was changed last stays
        assertEquals("trix400", film)
    }

    @Test fun thePastRecipeGoesOnAnotherPhoto() {
        s.applyFilm("gold200")
        s.set("grain", 44.0)
        s.set("exposure", 1.0)
        untouched()
        s.applyRecipe(hand.frame, "x")
        assertEquals("gold200", s.frame.film)
        assertEquals(44.0, s.frame.recipe["grain"], 0.0)
        assertEquals(0.0, s.frame.light["exposure"], 0.0)
        assertEquals(2, s.history().steps.size)
        assertEquals(44.0, hand.frame.recipe["grain"], 0.0)
    }

    @Test fun aFrameWithoutAFilmIsUndevelopedUnlessItWasSaved() {
        val bare = UI.frameNew(UI.NONE)!!
        val film = UI.frameNew("gold200")!!
        assertTrue(undeveloped(bare, null))
        assertTrue(undeveloped(bare, Mark()))
        assertFalse(undeveloped(bare, Mark(saved = 1)))
        assertFalse(undeveloped(film, null))
        assertFalse(undeveloped(film, Mark()))
    }

    @Test fun anUndoLoadsWhatItBringsBack() {
        s.applyFilm("gold200")
        s.applyFilm("velvia50")
        s.undo()
        assertEquals("gold200", film)
        s.redo()
        assertEquals("velvia50", film)
        s.jump(0)
        assertEquals("cs800t", film)
        developed("trix400")
        s.applyFilm("portra400")
        s.undo()
        assertEquals("changed by hand, so loaded", "trix400", film)
    }

    @Test fun aSweepTakenBackLoadsNothing() {
        s.applyFilm("gold200")
        developed("trix400")
        val m = s.mark()
        for (id in listOf("velvia50", "trix400", "portra400")) s.applyFilm(id)
        assertEquals("portra400", film)
        s.restore(m)
        assertEquals("gold200", film)
        val back = s.mark()
        for (id in listOf(UI.NONE, "trix400")) s.applyFilm(id)                 // over «Оригинал» and back to where it began
        s.restore(back)
        assertEquals("gold200", film)
        s.applyFilm("portra400")                     // as the sweep ends when the finger lifts: taken back, then one step
        assertEquals("portra400", film)
    }

    @Test fun theNameOfAnOwnRecipeComesAndGoes() {
        s.set("grain", 44.0)
        val own = s.saveOwn()!!
        assertEquals(own.id, hand.frame.ownId)
        val n = changes
        s.set("exposure", 1.0)
        assertEquals("saving is no step", n, changes)
        val gone = s.deleteOwn(own.id)
        assertNull(hand.frame.ownId)
        assertEquals(44.0, hand.frame.recipe["grain"], 0.0)
        s.restoreOwn(gone)
        assertEquals(own.id, hand.frame.ownId)
        s.applyFilm("gold200")
        s.saveOwn()
        s.applyFilm("trix400")
        s.deleteOwn(own.id)
        assertEquals("trix400", film)
        assertNull(hand.frame.ownId)
        assertFalse(hand.named(s.own()))
    }

    @Test fun itSurvivesItsText() {
        s.set("push", 1.0)
        s.setPaper("crystal")
        val text = app.darkslide.core.Json.stringify(recipeOf(hand.frame))
        assertEquals(recipeOf(hand.frame), recipeOf(UI.frameNormal(app.darkslide.core.Json.parse(text))!!))
    }
}
