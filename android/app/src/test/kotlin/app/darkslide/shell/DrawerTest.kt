package app.darkslide.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerTest {
    // the owner's phone: 320 x 704 dp, 24 dp at the bottom are the system's
    private val phone = Layout(320f, 644f, Edges(36f, 0f, 24f, 0f), zone = 24f)
    private val bottom = 704f - 24f

    @Test fun theHandleKeepsOutOfTheSystemsStrip() {
        val d = Drawer.dot(phone)
        assertTrue(Drawer.onHandle(phone, d.x, d.y))
        assertTrue(Drawer.onHandle(phone, d.x - 80f, d.y - 28f))
        assertFalse(Drawer.onHandle(phone, d.x - 81f, d.y))
        assertFalse(Drawer.onHandle(phone, d.x, d.y - 29f))
        assertTrue(Drawer.onHandle(phone, d.x, bottom - 1f))
        assertFalse(Drawer.onHandle(phone, d.x, bottom))
        // a screen too short to give the strip its height
        val short = Layout(360f, 640f, Edges(), zone = 24f)
        assertFalse(Drawer.onHandle(short, 180f, 640f - 24f))
        assertTrue(Drawer.onHandle(short, 180f, 640f - 25f))
    }

    @Test fun thePanelIsTakenWhereItStands() {
        val top = 704f - 24f - phone.panel
        assertFalse(Drawer.onPanel(phone, 160f, top - 1f, 0f, false))
        assertTrue(Drawer.onPanel(phone, 160f, top + 1f, 0f, false))
        assertTrue(Drawer.onPanel(phone, 160f, bottom - 1f, 0f, false))
        assertFalse(Drawer.onPanel(phone, 160f, bottom, 0f, false))
        assertFalse(Drawer.onPanel(phone, 160f, top + 1f, .5f, false))
        assertTrue(Drawer.onPanel(phone, 160f, top + 1f + (phone.panel + 24f) / 2, .5f, false))
    }

    @Test fun aShortPullIsEnough() {
        // from the interface shown: speed positive is away
        assertTrue(Drawer.lands(false, .18f, 0f))
        assertTrue(Drawer.lands(false, .12f, -100f))
        assertTrue(Drawer.lands(false, .02f, 160f))
        assertFalse(Drawer.lands(false, .11f, 140f))
        assertFalse(Drawer.lands(false, .5f, -160f))
        assertFalse(Drawer.lands(false, 0f, 0f))
        // from the dot, the other way round: true is "it stays away"
        assertFalse(Drawer.lands(true, .8f, 0f))
        assertFalse(Drawer.lands(true, .99f, -160f))
        assertTrue(Drawer.lands(true, .9f, -140f))
        assertTrue(Drawer.lands(true, .3f, 160f))
        assertTrue(Drawer.lands(true, 1f, 0f))
    }

    @Test fun theColumnLeavesTheTapeItsSidewaysDrag() {
        val wide = Layout(914f, 411f, Edges(), wide = true)
        val rail = 411f - wide.rail
        assertFalse(Drawer.onPanel(wide, 914f - 393f, rail + 5f, 0f, false))
        assertTrue(Drawer.onPanel(wide, 914f - 391f, rail + 5f, 0f, false))
        assertFalse(Drawer.onPanel(wide, 700f, rail - wide.cells - 5f, 0f, false))
        assertTrue(Drawer.onPanel(wide, 700f, rail - wide.cells + 5f, 0f, false))
        assertFalse(Drawer.onPanel(wide, 700f, rail - wide.cells + 5f, 0f, true))
    }
}
