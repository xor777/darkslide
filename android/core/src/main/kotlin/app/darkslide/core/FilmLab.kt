package app.darkslide.core

/** A film of the catalogue, the fields the interface reads (the engine's numbers live in :film). */
data class FilmRecord(
    val id: String,
    val name: String,
    /** At most 10 characters, for the catalogue. */
    val short: String,
    /** Capitals, for the edge line. */
    val code: String,
    /** "neg", "cine", "slide" or "bw". */
    val group: String,
    /** "negative", "slide" or "bw". */
    val type: String,
    val iso: Int,
    /** The usual print medium; null for slide film. */
    val paper: String?,
    /** The media the film is printed on, soft to hard; empty for slide film. */
    val papers: List<String>,
    /** grain, grainSize, halation, halationRadius, bloom in engine units. */
    val defaults: Map<String, Double>,
    /** «Этикетка»: character, goodFor, careful, pair, grainNote, haloNote, tryIt, honest. */
    val label: Map<String, String>,
)

data class PaperRecord(
    val id: String,
    val name: String,
    val short: String,
    val code: String,
    /** Orders the tiles, soft to hard. */
    val hardness: Double,
    val bw: Boolean,
    val note: String,
)

/** A demo frame. */
data class SceneRecord(val id: String, val name: String, val hint: String)

/** The catalogue, generated from the mockup. Set the lists only before the first use of the model (tests do). */
object FilmLab {
    var films: List<FilmRecord> = CatalogueData.films
        set(v) { field = v; clearCaches() }
    var papers: List<PaperRecord> = CatalogueData.papers
        set(v) { field = v; clearCaches() }
    /** The demo frames; null: any id except "own" names a frame. */
    var scenes: List<SceneRecord>? = CatalogueData.scenes
    val DEFAULT_PARAMS: Map<String, Double> = CatalogueData.defaultParams

    fun filmById(id: String?): FilmRecord? = films.firstOrNull { it.id == id }
    fun paperById(id: String?): PaperRecord? = papers.firstOrNull { it.id == id }
}

/** «Оригинал»: what stands in place of a film record while the frame has no film. The catalogue does not know it. */
private val NO_FILM: FilmRecord by lazy {
    val name = UI.t("film.none")
    FilmRecord(UI.NONE, name, name, name.uppercase(), group = UI.NONE, type = UI.NONE, iso = 0, paper = null, papers = emptyList(),
        defaults = linkedMapOf("grain" to 0.0, "grainSize" to 1.0, "halation" to 0.0, "halationRadius" to 1.0, "bloom" to 0.0), label = emptyMap())
}

/** 'film' arguments take a film record or a film id, UI.NONE too. */
internal fun filmRec(film: Any?): FilmRecord? = when (film) {
    is FilmRecord -> film
    UI.NONE -> NO_FILM
    is String -> FilmLab.filmById(film)
    else -> null
}
