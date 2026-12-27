package app.darkslide.film

import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** What a picture asks for: profiles, and the settings their tables depend on. */
internal data class Order(val pair: ProfilePair, val choice: SpectralChoice) {
    constructor(pair: ProfilePair, p: Params) : this(pair, SpectralChoice(pair.film, pair.paper, p.push, p.chroma))

    override fun toString() = "${choice.film} on ${choice.paper ?: "itself"}"
}

/** What a picture through a measured profile is developed with: its tables, held until [close], and what they do not say. */
internal class Measured(val order: Order, val set: TableSet, noise: Lazy<ByteArray>) : AutoCloseable {
    /** Behind the grain, see [Noise]. */
    val noise by noise

    /** The light that comes back into each layer: the control at [h], in a film whose own value is [own]. */
    fun halation(h: Float, own: Float) = SpectralLook.halation(order.pair.antihalation ?: set.film.antihalation, h, own)

    override fun close() = set.close()
}

/**
 * The tables of films from measured profiles on their way to the pictures. An app that draws none of these films has none of
 * this: no pack is read, no thread started.
 *
 * A film's strip takes a fraction of a millisecond and is built by whoever asks. A cube takes many; a thread of its own
 * builds it, and reads the pack before the first one, so that neither a finger nor a frame waits. When nobody asks for
 * anything it goes on with the other papers and slides: a change of paper then finds its cube.
 *
 * [asset] reads a file of the assets. [dropped]: see [TableCache].
 */
internal class ProfileTables(private val asset: (String) -> ByteArray, private val dropped: (Table) -> Unit) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "film-tables") }
    private val onWorker = worker.asCoroutineDispatcher()
    private val profiles = Profiles.parse(asset(Profiles.ASSET).toString(Charsets.UTF_8))
    private val noise = lazy { Noise.bytes() }

    /** Read by the worker with the first order. */
    @Volatile private var cache: TableCache? = null

    /** Null for what is drawn from the curves of the catalogue. */
    fun pairOf(film: Film, paper: Paper?): ProfilePair? = profiles.of(film, paper)

    /** The tables at once, a missing strip built on this thread; null when a cube is missing. Any thread. */
    fun now(order: Order): Measured? = cache?.takeIf { it.ready(order.choice) }?.let { Measured(order, it.get(order.choice), noise) }

    /** The same, waiting for the cubes; it suspends only when some are missing. Throws FilmEngineException when they cannot be made. */
    suspend fun take(order: Order): Measured {
        now(order)?.let { return it }
        var made: Measured? = null
        try {
            withContext(onWorker) { made = build(order) }
        } catch (e: Throwable) {
            made?.close()                                    // the caller was cancelled while they were built
            throw e
        }
        return made!!
    }

    /**
     * The same for a caller who does not wait. [order] is asked for when its turn has come, so that the newest is built and
     * not those before it; null: nobody needs it any more. [done] hears on the worker what came of it.
     */
    fun later(order: () -> Order?, done: (Order?, Result<Measured>?) -> Unit) = run {
        val o = order()
        done(o, o?.let { runCatching { build(it) } })
    }

    /** For tests: how much longer an order takes whose cubes are not there, ms. Pictures then wait as on a slow phone. */
    @Volatile var delay = 0L

    private fun build(order: Order): Measured {
        try {
            if (delay > 0) Thread.sleep(delay)
            val from = cache ?: TableCache(SpectralPack.read(asset(SpectralPack.ASSET)), dropped)
            val made = Measured(order, from.get(order.choice), noise)
            if (cache == null) {
                cache = from
                run { noise.value }
                run { ahead(from) }
            }
            return made
        } catch (e: Throwable) {
            throw FilmEngineException("the tables of $order could not be made: ${e.message}", e)
        }
    }

    /** One paper or slide, then to the end of the queue: whoever has asked for tables meanwhile goes first. */
    private fun ahead(from: TableCache) { if (from.ahead()) run { ahead(from) } }

    /** What fails here was built for nobody in particular: whoever needs it builds it once more and hears why it cannot be had. */
    private fun run(block: () -> Unit) {
        try {
            worker.execute { try { block() } catch (e: Throwable) { Log.w("FilmEngine", "tables: ${e.message}", e) } }
        } catch (e: RejectedExecutionException) { /* shut */ }
    }

    /** How many tables are kept and how many of them are in use, the pack's own left out. */
    fun count(): Pair<Int, Int> = cache?.count() ?: (0 to 0)

    /** No more tables are built. Those that were given out stay good. */
    fun shut() = worker.shutdown()
}

/**
 * Runs [draw] with the tables that its looks ask for, a null for each that needs none, and gives them back when it is over,
 * however it ends. Not sooner: the texture of a table that was let go of while its picture was drawn would be made once more,
 * and nobody would delete it. Without any tables it goes straight on; with some it waits only for cubes that are missing.
 */
internal suspend fun <T> ProfileTables?.holding(orders: List<Order?>, draw: suspend (List<Measured?>) -> T): T {
    val own = ArrayList<Measured?>(orders.size)
    try {
        for (o in orders) own.add(o?.let { this!!.take(it) })
        return draw(own)
    } finally {
        for (m in own) m?.close()
    }
}
