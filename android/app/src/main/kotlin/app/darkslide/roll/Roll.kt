package app.darkslide.roll

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.HandoverActivity
import app.darkslide.core.FrameEvent
import app.darkslide.core.HistoryEvent
import app.darkslide.core.Json
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.io.Io
import app.darkslide.io.MAX_BYTES
import app.darkslide.io.MAX_PIXELS
import app.darkslide.io.Refused
import app.darkslide.shell.Debug
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import app.darkslide.stage.Stage
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The roll: every photo of the owner's as a frame of its own. The model goes on holding one own photo; the roll knows
 * which one that is ([hand]), keeps the development of each frame that was touched, and gives it back when the frame is
 * opened again. An untouched frame leaves nothing behind. Main thread; the files and the gallery are read off it.
 *
 * The photo itself is opened by [Io]. The interface reads [access], [list], [marks] and [hand] (all Compose state).
 */
object Roll {
    var access by mutableStateOf(Access.NONE)
        private set
    /** All frames, newest first. */
    var list by mutableStateOf<List<Shot>>(emptyList())
        private set
    /** The touched frames by key. */
    val marks: Map<String, Mark> get() = touched
    private val touched = mutableStateMapOf<String, Mark>()
    /** The own photo the model holds; behind a demo frame it still does. */
    var hand by mutableStateOf<Shot?>(null)
        private set
    /** The frame on the stage; null while that is a demo frame. */
    val current: Shot? get() = hand.takeIf { State.frameId == "own" }

    private var order = Order()
    private var picked = emptyList<Shot>()
    private val bad = Misses()
    private var gone = false                         // the photo in hand was deleted: nothing of it is kept any more

    private lateinit var kept: Kept
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs get() = Shell.app.getSharedPreferences("roll", Context.MODE_PRIVATE)
    private val resolver get() = Shell.app.contentResolver

    private var visible = true
    private var ready = false

    fun init() {
        // the states travel to another phone with a backup, the pictures can be made again
        kept = Kept(File(Shell.app.filesDir, "roll"), File(Shell.app.noBackupFilesDir, "roll"))
        picked = runCatching { (Json.parse(prefs.getString("picked", null) ?: "[]") as List<*>).mapNotNull(Shot::of) }.getOrDefault(emptyList())
        access = Gallery.access(Shell.app)
        UI.on<HistoryEvent> { noted() }
        UI.on<FrameEvent> { if (it.prev == "own" && it.id != "own") left() }
        Shell.app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible = true; refresh() }
            override fun onActivityStopped(a: Activity) { visible = false; flush(); cache.trimToSize(REST) }
            override fun onActivityResumed(a: Activity) { if (Gallery.access(Shell.app) != access) refresh() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        Shell.scope.launch {
            for ((key, mark) in withContext(disk) { kept.all() }) touched.putIfAbsent(key, mark)
            ready = true
            refresh()
        }
        debug()
    }

    // ---- Access

    /** Set by the page: shows the system's dialog. */
    internal var asker: (() -> Unit)? = null
    private var askedAt = 0L

    /**
     * Asks for the gallery, or, with chosen photos, lets the person choose others. Call it from a tap on the control that
     * says so. Where the system no longer shows its dialog (refused twice), its page about the app opens.
     */
    fun ask() {
        if (access == Access.ALL) return
        askedAt = SystemClock.uptimeMillis()
        asker?.invoke()
    }

    internal fun answered() {
        refresh()
        if (access == Access.NONE && SystemClock.uptimeMillis() - askedAt < 400) runCatching {
            Shell.app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", Shell.app.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Shell.fail("the settings did not open", it) }
    }

    // ---- The list

    private var listing: Job? = null
    private var stale = false
    private val relist = Runnable { waiting = false; refresh() }
    private var waiting = false
    private var watching = false
    private val watch = object : ContentObserver(main) {
        override fun onChange(self: Boolean) {
            if (!visible || waiting) return               // a return to the app lists anew
            waiting = true
            main.postDelayed(relist, 300)                 // changes come in swarms
        }
    }

    /** Reads the gallery again; what changed shows in [list]. The roll does it by itself when a photo comes or goes. */
    fun refresh() {
        access = Gallery.access(Shell.app)
        if (!watching && access != Access.NONE) {
            watching = true
            resolver.registerContentObserver(Gallery.images, true, watch)
        }
        if (!ready) return
        stale = true
        if (listing?.isActive == true) return
        listing = Shell.scope.launch { while (stale) { stale = false; once() } }
    }

    /**
     * [order]: null when the gallery does not answer; [alive]: of the picked ones those that stay; [barred]: may not be read
     * any more; [dead]: deleted; [moved]: renamed, by the old key; [lost]: the photo in hand was deleted.
     */
    private class Found(val order: Order?, val same: Boolean, val index: String?, val alive: List<Shot>, val barred: Set<String>, val dead: Set<String>,
        val moved: Map<String, Shot>, val lost: Boolean)

    private suspend fun once() {
        val t0 = SystemClock.uptimeMillis()
        val may = access
        val mine = picked
        val shown = list
        val had = marks.toMap()
        val held = hand
        val found = withContext(Dispatchers.IO) {
            // the index with the volumes it speaks of: numbers and absences mean something only within one
            val index = runCatching { MediaStore.getVersion(Shell.app) + "|" + MediaStore.getExternalVolumeNames(Shell.app).sorted() }.getOrNull()
            val gallery = if (may == Access.NONE) emptyList() else runCatching { Gallery.photos(resolver) }.getOrNull()
            val alive = ArrayList<Shot>()
            val hidden = HashSet<String>()
            val barred = HashSet<String>()
            val dead = HashSet<String>()
            for (p in mine) {
                val t = twin(p, gallery.orEmpty())
                if (t != null) { alive.add(p.copy(key = t.key, name = t.name, at = t.at, w = t.w, h = t.h)); continue }
                try {
                    val uri = Uri.parse(p.uri)
                    if (Gallery.shot(resolver, uri) != null) alive.add(p)
                    else if (p.id != null && (may == Access.ALL || Gallery.isPicker(uri))) { if (Gallery.away(resolver, p.id)) { alive.add(p); hidden.add(p.key) } else dead.add(p.key) }
                    else if (p.id != null) barred.add(p.key)              // the gallery says nothing of what the app may not see
                    else { alive.add(p); hidden.add(p.key) }
                } catch (e: SecurityException) { barred.add(p.key) }                  // shared by another app: its right ended with that process
                catch (e: Exception) { alive.add(p); hidden.add(p.key) }              // a cloud that is away
            }
            val order = gallery?.let { g -> Order(join(g, alive.filter { it.key !in hidden })) }
            val moved = HashMap<String, Shot>()
            var lost = false
            if (order != null) {
                fun gone(id: Long?) = id == null || !Gallery.away(resolver, id)
                for ((key, m) in had) if (order[key] == null && (m.seen == null || m.seen == index)) {
                    val now = order.again(key, m.id)
                    if (now != null) moved[key] = now else if (may == Access.ALL && m.seen != null && gone(m.id)) dead.add(key)
                }
                if (held != null && order[held.key] == null && held.key !in moved) {
                    val now = if (had[held.key] == null) order.again(held.key, held.id) else null
                    if (now != null) moved[held.key] = now else lost = held.key in dead || may == Access.ALL && held.listed && gone(held.id)
                }
            }
            Found(order, order?.list == shown, index, alive, barred, dead, moved, lost)
        }
        val next = found.order ?: return Shell.fail("the gallery does not answer", null)
        if (may != Gallery.access(Shell.app) || mine !== picked) { stale = true; return }

        // a photo was renamed, or a picked one has got its real name
        for ((was, now) in found.moved) renamed(was, now)
        for ((was, now) in mine.filter { it.key !in found.dead && it.key !in found.barred }.zip(found.alive)) if (was.key != now.key) renamed(was.key, now)
        for ((key, m) in marks.toMap()) {
            val s = next[key]
            if (s != null && s.listed && (m.seen != found.index || m.id != s.id)) head(key, m.copy(seen = found.index, id = s.id))
        }
        if (found.alive != mine) keepPicked(found.alive)
        index = found.index
        order = next
        if (!found.same) list = next.list
        hand?.let { h ->
            val s = next[h.key]
            if (s != null) { if (s != h) hand = s.also(::remember); if (gone) { gone = false; noted() } }
            else if (found.lost && h.key == held?.key) { gone = true; state = null }
        }
        for (key in found.dead) if (next[key] == null) drop(key)
        Log.i("darkslide", "roll: $may, ${list.size} frames, ${marks.size} touched, ${found.moved.size} renamed, ${found.dead.size} gone, in ${SystemClock.uptimeMillis() - t0} ms")
    }

    private var index: String? = null

    private fun renamed(from: String, to: Shot) {
        hand?.let { if (it.key == from) hand = it.copy(key = to.key, name = to.name).also(::remember) }
        val m = touched.remove(from) ?: return
        if (touched.putIfAbsent(to.key, m) != null) return files { kept.remove(from) }
        cache.remove("$from|${m.stamp}")?.let { cache.put("${to.key}|${m.stamp}", it) }
        files { kept.rename(from, to.key, m) }
    }
    /** The key [s] has by now: it may have been renamed since it was read. */
    private fun now(s: Shot): String = if (s.key in touched) s.key else order.again(s.key, s.id)?.key ?: s.key

    private fun keepPicked(next: List<Shot>) {
        picked = next
        prefs.edit().putString("picked", Json.stringify(next.map { it.toJson() })).apply()
    }

    /** [shot]'s place in [list], or -1. */
    fun place(shot: Shot): Int = order.at(shot.key)
    /** The frame after (1) or before (-1) the one in hand, or null at the end. While one is being opened it counts as in hand. */
    fun beside(dir: Int): Shot? = order.beside(Io.aim ?: hand, dir, ::opens)
    /** False for a photo the app is known not to open: too large, or damaged. It is in the list; [beside] passes it over. */
    fun opens(shot: Shot) = shot.bytes <= MAX_BYTES && shot.w.toLong() * shot.h <= MAX_PIXELS && shot.key !in bad

    // ---- Opening

    fun open(shot: Shot) = Io.open(shot)
    /** Opens the next (1) or previous (-1) frame; false at the end. */
    fun step(dir: Int): Boolean { open(beside(dir) ?: return false); return true }

    /** Photos from elsewhere (the system's picker, another app) become frames of the roll; the first one opens. */
    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) return
        Shell.scope.launch {
            val got = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    // the right to read outlives the process
                    runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    runCatching { Gallery.shot(resolver, uri) ?: throw FileNotFoundException("nothing behind $uri") }
                }
            }
            val shots = got.mapNotNull { it.getOrNull() }.map(::known)
            val new = shots.filter { s -> !s.listed && picked.none { it.key == s.key } }.distinctBy { it.key }
            if (new.isNotEmpty()) { keepPicked(picked + new); refresh() }
            val first = shots.firstOrNull()
            if (first != null) Io.open(first, chosen = true) else Io.refused(got.first().exceptionOrNull()!!)
        }
    }

    /** What HandoverActivity brings from another app. */
    internal fun receive(intent: Intent) = take(intent.getParcelableArrayListExtra(HandoverActivity.URIS, Uri::class.java).orEmpty().filter { it.scheme == "content" })

    /** The picker does not always say the name of a file: a photo the roll has met is known by its number and size. */
    private fun known(s: Shot): Shot {
        order[s.key]?.let { return it }
        if (s.id == null) return s
        fun same(id: Long?, key: String) = id == s.id && key.endsWith("|${s.bytes}")
        (list.firstOrNull { same(it.id, it.key) } ?: picked.firstOrNull { same(it.id, it.key) })?.let { return it }
        val key = marks.entries.firstOrNull { same(it.value.id, it.key) }?.key ?: s.key
        // an address of the gallery that another app lent: the list will not hold it
        return s.copy(key = key, name = key.substringBeforeLast('|'), listed = s.listed && access == Access.ALL)
    }

    /** A photo that was picked leaves the roll with its development and the right to read it. Not the one in hand, nor one of the gallery. */
    fun remove(shot: Shot) {
        if (shot.key == hand?.key) return
        drop(shot.key)
        val p = picked.filter { it.key == shot.key }
        if (p.isEmpty()) return
        keepPicked(picked - p.toSet())
        for (s in p) runCatching { resolver.releasePersistableUriPermission(Uri.parse(s.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        refresh()
    }

    // ---- What Io tells

    /** The photo in hand gives way to another own one: called while it is still there. */
    internal fun leave() {
        if (State.frameId != "own") return                // it was left when the demo frame came
        State.commit()
        val s = hand ?: return
        val m = marks[s.key]
        if (m == null || gone) return
        state = State.dumpOwn()
        flush()
        if (!copied || !m.copy) copy(s)
    }

    /** A demo frame has come: the model speaks of that one already, the engine still holds the photo. */
    private fun left() {
        flush()
        val s = hand ?: return
        if (!gone && marks[s.key].let { it != null && (!copied || !it.copy) }) copy(s)
    }

    /** [came] is the own photo from now on. [lost]: it comes back after the end of the process, which may have come before its copy. */
    internal fun arrive(came: Shot, lost: Boolean) {
        val shot = order[now(came)] ?: came
        state = null
        copied = !lost
        gone = false
        owed = false
        hand = shot
        remember(shot)
    }
    private fun remember(shot: Shot) = prefs.edit().putString("hand", Json.stringify(shot.toJson())).apply()
    /** The frame that was in hand when the last process ended. */
    internal fun last(): Shot? {
        val s = runCatching { Shot.of(Json.parse(prefs.getString("hand", null)!!)) }.getOrNull() ?: return null
        // the gallery may be closed to the app since: a photo that was picked as well still has its own right
        return if (access == Access.ALL) s else picked.firstOrNull { it.key == s.key } ?: s
    }

    internal suspend fun development(shot: Shot): Any? = now(shot).let { key -> withContext(disk) { kept.read(key) } }

    internal fun failed(shot: Shot, e: Throwable) {
        // a decoder that could not read says nothing of the file
        if (e !is SecurityException) bad.failed(shot.key, e is Refused && (e.cause as? ImageDecoder.DecodeException)?.error != ImageDecoder.DecodeException.SOURCE_EXCEPTION)
        refresh()
    }
    internal fun opened(shot: Shot) = bad.opened(shot.key)

    /** The frame a file is being made of, as it stands at the tap. */
    internal class Print(val shot: Shot, val state: Any?)
    internal fun printing(): Print? = current?.let { State.commit(); Print(it, State.dumpOwn()) }
    /** The file is there. The frame may have been left meanwhile. */
    internal fun printed(p: Print) {
        val key = now(p.shot)
        val here = current?.key == key
        if (here && gone) return
        val m = marks[key]
        val next = (m ?: born(p.shot)).let { it.copy(saved = it.saved + 1) }
        touched[key] = next
        if (m != null) files { kept.mark(key, next) } else files { kept.write(key, next, p.state) }
        if (here) copy(p.shot)
    }

    // ---- Keeping

    private var state: Any? = null                   // of the frame in hand, not yet written
    private var copied = true                        // the copy shows the frame in hand as it is
    private var owed = false                         // forgotten behind a demo frame: begins anew when it comes back
    private var quiet = false
    private val write = Runnable { flush() }

    private fun born(s: Shot) = Mark(id = s.id, seen = index.takeIf { s.listed })

    /** A step was written, undone, redone or jumped to: the frame is touched. Written soon, before the model writes itself. */
    private fun noted() {
        if (quiet || gone) return
        val s = current ?: return
        val m = marks[s.key]
        if (State.history().steps.size < 2 && (m == null || m.saved == 0)) {              // a run came back to where it began
            state = null
            if (m != null) drop(s.key)
            return
        }
        if (m == null) touched[s.key] = born(s)
        state = State.dumpOwn()
        copied = false
        main.removeCallbacks(write)
        main.postDelayed(write, 250)
    }

    private fun flush() {
        main.removeCallbacks(write)
        val key = hand?.key ?: return
        val s = state ?: return
        state = null
        val m = marks[key] ?: return
        files { kept.write(key, m, s) }
    }

    private fun head(key: String, m: Mark) { touched[key] = m; files { kept.mark(key, m) } }

    private fun files(run: () -> Unit) {
        Shell.scope.launch(disk) { runCatching(run).onFailure { Shell.fail("the roll was not written", it) } }
    }

    private fun copy(s: Shot) {
        copied = true
        Stage.copy(Gallery.SMALL) { picture ->
            if (now(s) !in marks) return@copy
            Shell.scope.launch {
                val key = now(s)
                val stamp = withContext(disk) {
                    runCatching { kept.writeCopy(key) { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) } }.onFailure { Shell.fail("no copy of the frame", it) }.getOrNull()
                } ?: return@launch
                val m = marks[key] ?: return@launch
                cache.put("$key|$stamp", picture)
                touched[key] = m.copy(copy = true, stamp = stamp)
            }
        }
    }

    // ---- Forgetting

    private fun drop(key: String) {
        val m = touched.remove(key)
        if (m != null) cache.remove("$key|${m.stamp}")
        files { kept.remove(key) }
    }

    /** Throws the development of a frame away: state, history and copy. The one in hand begins anew with the recipe it was opened with. */
    fun forget(shot: Shot) {
        if (shot.key == hand?.key) {
            if (State.frameId == "own") anew() else owed = true
            main.removeCallbacks(write)
            state = null
            copied = true
        }
        drop(shot.key)
    }

    fun forgetAll() {
        hand?.let(::forget)
        for (key in marks.keys.toList()) drop(key)
    }

    private fun anew() {
        val source = Io.source ?: return
        quiet = true
        State.commit()
        State.jump(0)
        quiet = false
        State.openFrame("own", source)
    }

    /** Io heard that the own photo came back from behind a demo frame. */
    internal fun back() { if (owed) { owed = false; anew() } }

    // ---- Pictures of the list

    // about sixty pictures; a few while the app is out of sight
    private const val REST = 8 shl 20
    private val cache = object : LruCache<String, Bitmap>(48 shl 20) { override fun sizeOf(key: String, b: Bitmap) = b.allocationByteCount }

    /** What [picture] would give if it is at hand already. */
    fun ready(shot: Shot): Bitmap? = cache[name(shot)]
    private fun name(shot: Shot) = marks[shot.key].let { if (it != null && it.copy) "${shot.key}|${it.stamp}" else shot.key }

    /** The small picture of a frame, at most 512 px: as developed when it was touched, else the system's. Cancel it when it is out of sight. */
    suspend fun picture(shot: Shot): Bitmap? {
        val name = name(shot)
        cache[name]?.let { return it }
        fun read() = BitmapFactory.decodeFile(kept.copy(shot.key).path)
        // not there: perhaps it is just being renamed, and that is over when the disk's turn comes
        val copy = if (name == shot.key) null else withContext(Dispatchers.IO) { read() } ?: withContext(disk) { read() }
        return (copy ?: thumbnail(shot, false))?.also { if (copy != null) cache.put(name, it) }
    }

    /** The undeveloped small picture. [now]: the frame is being opened. */
    internal suspend fun thumbnail(shot: Shot, now: Boolean): Bitmap? =
        cache[shot.key] ?: Gallery.thumbnail(resolver, Uri.parse(shot.uri), now)?.also { cache.put(shot.key, it) }

    /** The neighbours' small pictures, so that a step shows something at once. */
    internal fun prefetch() {
        for (dir in intArrayOf(1, -1)) beside(dir)?.let { s -> if (cache[s.key] == null) Shell.scope.launch { thumbnail(s, false) } }
    }

    // ---- Tests

    private fun debug() = Debug.on("roll") { a ->
        fun nth(i: Int = 1) = a.getOrNull(i)?.toIntOrNull()?.let(list::getOrNull)
        fun line(s: Shot) = "${place(s)} ${s.key} ${s.w}x${s.h} ${s.mime} at ${s.at} id ${s.id} ${if (s.listed) "listed" else "picked"} ${marks[s.key] ?: "-"}"
        when (a.firstOrNull()) {
            null -> Log.i("darkslide", "roll $access, ${list.size} frames (${picked.size} picked), touched ${marks.size}, hand ${hand?.let(::line)}${if (gone) " GONE" else ""}" +
                " on stage ${current != null}, next ${beside(1)?.name}, prev ${beside(-1)?.name}, cache ${cache.size() shr 10} KB")
            "ask" -> ask()
            "open" -> nth()?.let(::open)
            "next" -> if (!step(1)) Log.i("darkslide", "roll: the end")
            "prev" -> if (!step(-1)) Log.i("darkslide", "roll: the beginning")
            "forget" -> if (a.getOrNull(1) == "all") forgetAll() else nth()?.let(::forget)
            "remove" -> nth()?.let(::remove)
            "take" -> take(a.drop(1).map(Uri::parse))
            "time" -> Io.timing = a.getOrNull(1) != "off"
            "list" -> for (s in list.take(a.getOrNull(1)?.toIntOrNull() ?: 10)) Log.i("darkslide", "roll ${line(s)}")
            "run" -> run(a.getOrNull(1)?.toIntOrNull() ?: 10, a.getOrNull(2)?.toLongOrNull() ?: 1000)
        }
    }

    /** [n] steps on, one every [ms]. */
    private fun run(n: Int, ms: Long) { if (n > 0 && step(1)) main.postDelayed({ run(n - 1, ms) }, ms) else Log.i("darkslide", "roll: run over") }
}
