package app.darkslide.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the recorded sequences do not reach: the bus, the default environment, icons for a canvas, number texts. */
class ModelTest {
    @Test fun aListenerThatThrowsDoesNotStopTheOthers() {
        val log = UI.log
        val said = ArrayList<String>()
        UI.log = { text, _ -> said.add(text) }
        try {
            val bus = Bus()
            val heard = ArrayList<Any?>()
            bus.on("x") { throw IllegalStateException() }
            val off = bus.on("x") { heard.add(it) }
            bus.emit("x", 1)
            off()
            bus.emit("x", 2)
            assertEquals(listOf<Any?>(1), heard)
            assertEquals(2, said.size)
        } finally {
            UI.log = log
        }
    }

    @Test fun theSharedStateSpeaksOnTheSharedBus() {
        val heard = ArrayList<ValueEvent>()
        val off = UI.on<ValueEvent> { heard.add(it) }
        State.load()
        assertEquals("CINESTILL 800T (ЭКСП +0,30) \u203A 2383", UI.state.formula().text)
        State.set("grain", 40, true)
        State.commit()
        off()
        assertEquals(listOf(ValueEvent("grain", 40.0, true), ValueEvent("grain", 40.0, false)), heard)
        assertEquals("Отменено: Зерно 31 \u2192 40", UI.partsText(UI.undoLine("undo", State.undo())))
        State.flush()                                    // no storage and no timer: nothing happens
        assertNull(State.undo())
    }

    @Test fun aSweepTakenBackLeavesTheHistoryAsItWas() {
        val s = StateModel()
        s.load()
        s.set("exposure", 1.0)
        s.applyFilm("gold200")
        s.undo()                                         // one step to redo
        s.select("film", "film")
        val list = s.history().steps.map { it.toJson() }
        val frame = s.frame.toJson()
        val m = s.mark()
        for (id in listOf("velvia50", "trix400", "portra400")) s.applyFilm(id)
        assertEquals(4, s.history().i)
        assertTrue(s.restore(m))
        assertEquals(1, s.history().i)
        assertEquals(list, s.history().steps.map { it.toJson() })
        assertEquals(frame, s.frame.toJson())
        s.redo()
        assertEquals("gold200", s.frame.film)

        // papers in quick succession are one step that comes and goes: it too takes the redo branch along
        s.undo()
        val usual = UI.paperOf(s.frame)!!.id
        val other = FilmLab.filmById(s.frame.film)!!.papers.first { it != usual }
        val n = s.mark()
        s.setPaper(other)
        s.setPaper(usual)
        assertEquals(false, s.canRedo())
        assertTrue(s.restore(n))
        assertEquals(list, s.history().steps.map { it.toJson() })

        // a run that goes on after the mark does not reach into it
        s.set("temp", 10)
        val t = s.mark()
        val step = s.history().steps.last().toJson()
        s.set("temp", 20)
        assertTrue(s.restore(t))
        assertEquals(step, s.history().steps.last().toJson())
        assertEquals(10.0, s.num("temp"), 0.0)

        // another frame has a history of its own
        val here = s.frameId
        s.openFrame(FilmLab.scenes!!.first { it.id != here }.id)
        assertEquals(false, s.restore(t))
    }

    @Test fun everyIconHasShapes() {
        for ((name, icon) in DeckData.icons) assertTrue(name, icon.shapes.isNotEmpty())
        assertEquals(3, UI.iconOf("more")!!.shapes.size)
        assertEquals(IconShape("M0.5 1h3v12h-3z", "currentColor", 0.0, 0.3), UI.iconOf("proba")!!.shapes[0])
        assertEquals(IconShape("M1.25 5.25L5 1.25l3.75 4z", null, 1.0, 1.0), UI.iconOf("notch")!!.shapes[0])
        assertEquals("var(--safe)", UI.iconOf("mark")!!.shapes.last().fill)
    }

    @Test fun numbersReadAsInJavaScript() {
        val texts = listOf("0", "5", "-0.5", "0.1", "1.15", "123456789012345680000", "1e+21", "1.5e-7", "0.000001", "5e-324", "1.7976931348623157e+308", "0.30000000000000004")
        for (t in texts) assertEquals(t, jsNumber(t.toDouble()))
        assertEquals("""{"a":[1,"\u2028\n\u0001",null]}""".replace("\\u2028", "\u2028"), Json.stringify(Json.parse("""{"a":[1.0,"\u2028\n\u0001",null]}""")))
    }

    private fun said(l: EngineLook) = listOf(l.film?.id, l.paper?.id, l.strength, l.params)

    @Test fun anOriginalIsTheUntouchedPhoto() {
        val s = StateModel()
        s.load()
        s.set("exposure", 1.0)
        s.set("grain", 60)
        val was = s.frame.toJson(withSel = false)
        assertEquals("Оригинал", UI.partsText(UI.stepLabel(s.applyFilm(UI.NONE)!!)))
        assertEquals("ОРИГИНАЛ", s.formula().text)
        assertEquals(UI.frameNew(UI.NONE)!!.toJson(withSel = false), s.frame.toJson(withSel = false))
        assertEquals(StepSel("film", "film"), s.frame.sel.let { StepSel(it.place, it.control) })
        val look = UI.toEngine(s.frame)
        assertEquals(0.0, look.strength, 0.0)
        assertTrue(FilmLab.filmById(look.film!!.id) != null)
        for (id in listOf("grain", "halation", "bloom", "vignette")) assertEquals(id, 0.0, look.params.getValue(id), 0.0)
        assertEquals(said(look), said(s.lookFor(UI.NONE)!!))
        assertNull(s.applyFilm(UI.NONE))
        val n = s.history().steps.size
        s.set("exposure", 2.0)
        s.reset("grain")
        assertNull(s.saveOwn())
        assertTrue(!s.select("light") && !s.select("film", "strength"))
        assertEquals(n, s.history().steps.size)
        s.undo()
        assertEquals(was, s.frame.toJson(withSel = false))
    }

    @Test fun aRecipeIsPutOnAFrameWhoseLightStays() {
        val s = StateModel()
        s.load()
        s.applyFilm("gold200")
        s.set("grain", 44)
        s.set("exposure", 1.0)
        val kept = UI.frameCopy(s.frame)
        s.openFrame("golden")
        assertEquals("a frame never opened is as shot", UI.NONE, s.frame.film)
        val look = s.lookForRecipe(kept)
        assertEquals("Прошлая", UI.partsText(UI.stepLabel(s.applyRecipe(kept, UI.t("strip.last"))!!)))
        assertEquals(said(look), said(UI.toEngine(s.frame)))
        assertEquals("gold200", s.frame.film)
        assertEquals(44.0, s.num("grain"), 0.0)
        assertEquals("the light of the other frame stays there", 0.0, s.num("exposure"), 0.0)
        assertEquals(2, s.history().steps.size)
        assertNull("the same again is no step", s.applyRecipe(kept, "x"))
        s.applyFilm("trix400")
        s.set("exposure", -0.5)
        s.applyRecipe(kept, "x")
        assertEquals(-0.5, s.num("exposure"), 0.0)
        assertNull(s.applyRecipe(UI.frameNew(UI.NONE)!!, "x"))
    }
}
