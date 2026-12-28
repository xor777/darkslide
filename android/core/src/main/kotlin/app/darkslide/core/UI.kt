package app.darkslide.core

/**
 * FilmLab.ui of the mockup. Import app.darkslide.core.* : UI.t, UI.label, UI.places, UI.control, UI.scale, UI.toEngine,
 * UI.formula and the rest are functions of this object, spread over the files Copy, Controls, Frames and Recipe.
 *
 * The whole model belongs to one thread, the main thread of the app: nothing here is synchronised.
 */
object UI {
    val copy: Copy get() = Copy
    val fmt: Fmt get() = Fmt
    val grade: Grade get() = Grade
    val recipe: Recipe get() = Recipe
    val state: StateModel get() = State
    val ids: Ids get() = Ids
    val formatStops: List<Named> get() = FORMAT_STOPS

    /**
     * The film id of a frame without a film: «Оригинал», the photo as shot. Every 'film' argument takes it. Such a frame
     * has one form (UI.frameNew(UI.NONE)): every value neutral, the light too, nothing touched, strength 100.
     */
    const val NONE: String = "none"
    /** The record of a film id, or the record given; for [NONE] one of the same shape: type "none", no papers, neutral defaults. */
    fun filmOf(film: Any?): FilmRecord? = filmRec(film)

    /** Where warnings go (the mockup's console): an unknown copy id, a listener that failed. */
    var log: (String, Throwable?) -> Unit = { text, e -> System.err.println("[darkslide] $text" + if (e == null) "" else ": $e") }

    internal val bus = Bus()

    /** Adds a listener; the returned function removes it. Payloads: see [ModelEvent]. */
    fun on(type: String, fn: (Any?) -> Unit): () -> Unit = bus.on(type, fn)
    /** The typed way: UI.on<ValueEvent> { e -> … }. */
    inline fun <reified E : ModelEvent> on(noinline fn: (E) -> Unit): () -> Unit = on(ModelEvent.typeOf(E::class.java)) { fn(it as E) }
    fun emit(type: String, payload: Any?) = bus.emit(type, payload)
}
