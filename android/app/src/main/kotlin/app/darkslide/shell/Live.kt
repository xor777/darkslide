package app.darkslide.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import app.darkslide.core.UI
import app.darkslide.core.ValueEvent

/**
 * The bridge from the model to Compose. The model holds no Compose state; two counters say when to read it again.
 *   value   raised by every event of the model, live moves of a drag included
 *   marks   raised by every event but the live moves
 * A composable that reads `value` runs again on every move: read it in small leaves only, through live { }, or in the
 * draw phase (Canvas { Live.value; … }), which draws again without composing.
 */
object Live {
    var value by mutableIntStateOf(0)
        private set
    var marks by mutableIntStateOf(0)
        private set

    internal fun init() {
        for (type in listOf("frame", "look", "select", "commit", "history", "strip", "own", "setting")) UI.on(type) { value++; marks++ }
        UI.on("value") { e -> value++; if (!(e as ValueEvent).live) marks++ }
    }
}

/** Something read from the model, up to date during a drag; the caller runs again only when the result changed. */
@Composable
fun <R> live(key: Any? = null, read: () -> R): R =
    remember(key) { derivedStateOf(structuralEqualityPolicy()) { Live.value; read() } }.value

/** The same, but still while a drag moves: for what only changes when a gesture has ended. */
@Composable
fun <R> settled(key: Any? = null, read: () -> R): R =
    remember(key) { derivedStateOf(structuralEqualityPolicy()) { Live.marks; read() } }.value
