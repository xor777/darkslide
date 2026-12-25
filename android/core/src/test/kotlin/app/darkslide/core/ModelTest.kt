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
        assertEquals("~ CINESTILL 800T (ЭКСП +0,30) \u203A 2383", UI.state.formula().text)
        State.set("grain", 40, true)
        State.commit()
        off()
        assertEquals(listOf(ValueEvent("grain", 40.0, true), ValueEvent("grain", 40.0, false)), heard)
        assertEquals("Отменено: Зерно 31 \u2192 40", UI.partsText(UI.undoLine("undo", State.undo())))
        State.flush()                                    // no storage and no timer: nothing happens
        assertNull(State.undo())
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
}
