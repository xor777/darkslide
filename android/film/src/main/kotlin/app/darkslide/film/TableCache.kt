package app.darkslide.film

import kotlin.math.pow

/**
 * What a table is made from: equal keys, equal contents. rev belongs to it, so that a table kept by an older version is
 * not taken for one of this version.
 */
internal data class TableKey(
    val film: String?,
    val medium: String?,
    val a: Float = 0f,
    val b: Float = 0f,
    val rev: Int = SpectralTables.REV,
)

/**
 * Everything one picture is developed with. While the set is open its tables stay in the cache; whoever took it closes it.
 * The tables of exposure and of the largest chroma belong to the pack and are always there.
 */
internal class TableSet internal constructor(
    val choice: SpectralChoice,
    val film: FilmProfile,
    val medium: Medium,
    val chroma: Table,
    val strip: FilmStrip,
    /** Film density to the paper's log exposure, and the paper's curves; null for a slide. */
    val print: Table?,
    val paper: Table?,
    val view: Table,
    val finish: Finish,
    private val filmOff: DoubleArray,
    private val off: DoubleArray,
    private var release: (() -> Unit)?,
) : AutoCloseable {
    val exposure: Table get() = film.exposure

    /** With the two controls no table depends on: grade -1..1, print density or lamp in stops. */
    fun uniforms(grade: Float, print: Float) = SpectralUniforms(
        slide = film.positive, filmOff = filmOff, silver = strip.tops, dmax = medium.dmax,
        couplers = DoubleArray(9) { film.couplers[it / 3][it % 3] * strip.amount },
        off = off, grey = finish.grey, grade = 2.0.pow(0.5 * grade), spread = strip.spread, print = print.toDouble(),
        lamp = if (film.positive) 2.0.pow(print.toDouble()) else 1.0,
        view = medium.view.matrix, finishScale = finish.scale, finishShift = finish.shift,
    )

    override fun close() {
        val r = synchronized(this) { release.also { release = null } }
        r?.invoke()
    }
}

/**
 * Tables that were built, and those being built. Any thread may ask. A table is built once, on the thread that asks first;
 * others that need it wait, and nobody waits for a table he does not need.
 *
 * Of the film strips [STRIPS] are kept and of the print cubes [PRINTS], the ones used last; tables in an open [TableSet]
 * are never dropped, and for as long as they are needed there may be more. Tables of papers and slides all stay.
 *
 * [dropped] hears of every table that is let go of, on the thread that made it go: its texture is of no use any more. The
 * cache is locked meanwhile, so it should only pass the news on.
 */
internal class TableCache(private val pack: SpectralPack, private val dropped: (Table) -> Unit = {}) {
    private class Entry<T : Any>(build: () -> T) {
        val made = lazy(build)
        var users = 0
    }

    private inner class Shelf<T : Any>(private val limit: Int = Int.MAX_VALUE, private val table: (T) -> Table?) {
        /** The one used longest ago comes first. */
        private val entries = LinkedHashMap<TableKey, Entry<T>>(16, 0.75f, true)

        fun take(key: TableKey, held: MutableList<() -> Unit>, build: () -> T): Lazy<T> = synchronized(lock) {
            val e = entries.getOrPut(key) { Entry(build) }
            e.users++
            held.add {
                e.users--
                if (e.users == 0 && !e.made.isInitialized()) entries.remove(key)          // its building failed
                trim()
            }
            trim()
            e.made
        }

        private fun trim() {
            val i = entries.values.iterator()
            while (entries.size > limit && i.hasNext()) {
                val e = i.next()
                if (e.users > 0) continue
                i.remove()
                table(e.made.value)?.let(dropped)
            }
        }

        /** A question only: it does not count as a use, so the order stays. */
        fun has(key: TableKey) = synchronized(lock) { entries.entries.firstOrNull { it.key == key }?.value?.made?.isInitialized() == true }
        fun keys() = synchronized(lock) { entries.keys.toList() }
        fun kept() = entries.size
        fun used() = entries.values.count { it.users > 0 }
    }

    private val lock = Any()
    private val strips = Shelf<FilmStrip>(STRIPS) { it.table }
    private val prints = Shelf<Table>(PRINTS) { it }
    private val papers = Shelf<Table> { it }
    private val views = Shelf<Table> { it }
    private val finishes = Shelf<Finish> { null }

    /** The set for a choice; builds what is missing before it returns. Throws IllegalArgumentException for a wrong choice. */
    fun get(choice: SpectralChoice): TableSet {
        val film = pack.film(choice.film)
        val paper = choice.paper?.let(pack::paper)
        require((paper == null) == film.positive) { "spectral: a slide is seen directly, a negative needs a paper" }
        val medium: Medium = paper ?: film
        val push = clean(choice.push)
        val chroma = clean(choice.chroma)
        val magenta = clean(choice.magenta)
        val yellow = clean(choice.yellow)

        val held = ArrayList<() -> Unit>()
        val release = { synchronized(lock) { for (r in held) r() } }
        try {
            val strip = strips.take(stripKey(film.name, push, chroma), held) { SpectralTables.filmStrip(film, push, chroma) }
            val print = paper?.let {
                prints.take(printKey(film.name, it.name, magenta, yellow), held) { SpectralTables.printCube(pack, film, it, magenta, yellow) }
            }
            val curves = paper?.let { papers.take(TableKey(null, it.name), held) { SpectralTables.paperStrip(it) } }
            val view = views.take(TableKey(null, medium.name), held) { SpectralTables.viewCube(medium) }
            // with black at an unexposed frame the line depends on the film too
            val black = if (paper == null) Black.PAPER else choice.black
            val finish = finishes.take(TableKey(if (black == Black.FRAME) film.name else null, medium.name), held) {
                SpectralLook.finish(pack, medium, view.value, curves?.value, film, black)
            }
            val zero = DoubleArray(3)
            return TableSet(
                choice, film, medium, pack.chroma, strip.value, print?.value, curves?.value, view.value, finish.value,
                filmOff = if (paper != null) zero else SpectralLook.filmOffset(film, strip.value, view.value, finish.value, choice.cast),
                off = if (paper == null) zero
                else SpectralLook.paperOffset(pack, film, paper, strip.value, print!!.value, finish.value, magenta, yellow),
                release,
            )
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    /** Whether the cubes are there: then [get] builds a film strip at most, quick enough for the thread that draws. */
    fun ready(choice: SpectralChoice): Boolean = views.has(TableKey(null, choice.paper ?: choice.film)) &&
        (choice.paper == null || prints.has(printKey(choice.film, choice.paper, clean(choice.magenta), clean(choice.yellow))))

    /**
     * Builds what belongs to a medium alone for the first paper or slide that nobody has asked for yet; a film on it then
     * needs little more. False when all are there.
     */
    fun ahead(): Boolean {
        val medium = (pack.papers.values + pack.films.values.filter { it.positive }).firstOrNull { !finishes.has(TableKey(null, it.name)) } ?: return false
        val key = TableKey(null, medium.name)
        val held = ArrayList<() -> Unit>()
        try {
            val curves = (medium as? PaperProfile)?.let { papers.take(key, held) { SpectralTables.paperStrip(it) } }
            val view = views.take(key, held) { SpectralTables.viewCube(medium) }
            finishes.take(key, held) { SpectralLook.finish(pack, medium, view.value, curves?.value, null, Black.PAPER) }.value
        } finally {
            synchronized(lock) { for (r in held) r() }
        }
        return true
    }

    /** How many tables are kept, those of the pack left out, and how many of them open sets hold. */
    fun count(): Pair<Int, Int> = synchronized(lock) {
        val all = listOf(strips, prints, papers, views)
        all.sumOf { it.kept() } to all.sumOf { it.used() }
    }

    /** What is kept, for tests: the keys of the film strips and of the print cubes, the one used longest ago first. */
    fun stripKeys(): List<TableKey> = strips.keys()
    fun printKeys(): List<TableKey> = prints.keys()

    private fun stripKey(film: String, push: Float, chroma: Float) = TableKey(film, null, push, chroma)
    private fun printKey(film: String, paper: String, magenta: Float, yellow: Float) = TableKey(film, paper, magenta, yellow)

    /** One zero for both, and no number that equals nothing. */
    private fun clean(v: Float) = if (v.isNaN() || v == 0f) 0f else v

    companion object {
        const val STRIPS = 16
        const val PRINTS = 32
    }
}
