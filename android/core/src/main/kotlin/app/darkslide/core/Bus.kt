package app.darkslide.core

/** The events the state emits. The payloads of the other modules' events (layout, drag, sheet, …) are theirs to define. */
sealed interface ModelEvent {
    companion object {
        @PublishedApi internal fun typeOf(c: Class<out ModelEvent>): String = when (c) {
            FrameEvent::class.java -> "frame"
            ValueEvent::class.java -> "value"
            LookEvent::class.java -> "look"
            SelectEvent::class.java -> "select"
            CommitEvent::class.java -> "commit"
            HistoryEvent::class.java -> "history"
            StripEvent::class.java -> "strip"
            OwnEvent::class.java -> "own"
            SettingEvent::class.java -> "setting"
            else -> throw IllegalArgumentException("not one event: $c")
        }
    }
}

/** 'frame': another frame is current. Re-read everything; nothing else follows. */
data class FrameEvent(val id: String, val prev: String, val source: FrameSource?, val fresh: Boolean) : ModelEvent
/** 'value': one control changed; live while a gesture moves it, and one that is not live at its end. */
data class ValueEvent(val id: String, val v: Double, val live: Boolean, val cancelled: Boolean = false) : ModelEvent
/** 'look': film, paper or several values changed. Re-read every value. paper is null for slide film. */
data class LookEvent(val film: String, val paper: String?) : ModelEvent
data class SelectEvent(val place: String, val control: String) : ModelEvent
/** 'commit': a step was written; removed: a run came back to its start and its step is gone (step is the current one). */
data class CommitEvent(val step: Step, val merged: Boolean, val removed: Boolean = false) : ModelEvent
/** 'history': kind is "commit", "undo", "redo" or "jump"; step the one written, undone, redone or jumped to. */
data class HistoryEvent(val i: Int, val n: Int, val kind: String, val step: Step) : ModelEvent
data class StripEvent(val entry: String, val on: Boolean) : ModelEvent
/** 'own': kind is "saved", "deleted" or "restored". */
data class OwnEvent(val id: Int, val kind: String) : ModelEvent
data class SettingEvent(val key: String, val v: Any?) : ModelEvent

/** The event bus: listeners run in the order added; one that throws is logged and the others still run. */
class Bus {
    private val listeners = HashMap<String, MutableList<(Any?) -> Unit>>()

    fun on(type: String, fn: (Any?) -> Unit): () -> Unit {
        val own: (Any?) -> Unit = { fn(it) }           // so that removing takes away exactly this one
        listeners.getOrPut(type) { ArrayList() }.add(own)
        return { listeners[type]?.removeAll { it === own } }
    }

    fun emit(type: String, payload: Any?) {
        val list = listeners[type]?.toList() ?: return
        for (fn in list) {
            try {
                fn(payload)
            } catch (e: Exception) {
                UI.log("a listener of \"$type\" failed", e)
            }
        }
    }
}
