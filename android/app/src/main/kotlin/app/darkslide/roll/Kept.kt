package app.darkslide.roll

import app.darkslide.core.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * What the roll knows of a touched frame without reading its state. [saved]: how many files were made of it. [id]: its
 * number in the gallery. [seen]: the state of the gallery's index that listed it last. [copy]: there is a developed copy.
 * [stamp] changes with the copy. [film]: the id of its film. [look]: a sign for how it is developed now, [print]: the same
 * for the last file that was made of it; both null in what an older version kept.
 */
data class Mark(val saved: Int = 0, val id: Long? = null, val seen: String? = null, val copy: Boolean = false, val stamp: Long = 0,
    val film: String? = null, val look: String? = null, val print: String? = null) {
    /** The last file shows the frame as it is developed now. */
    val printed get() = saved > 0 && look == print
    /** One more file was made of it, developed as [print] says. */
    fun made(print: String) = copy(saved = saved + 1, print = print)
}

/**
 * The developments of the frames: [states] holds a file for each touched frame, [copies] its small developed picture. That is
 * there only while it shows the frame as it is developed; one that an older version cut from the screen, grain and all, is none.
 * A file has two lines: who it is, and State.dumpOwn(). Both are written beside the old one and take its place whole.
 * No Android here. Every call blocks; the caller keeps them on one thread.
 */
class Kept(private val states: File, private val copies: File) {
    private fun state(key: String) = File(states, fileOf(key) + ".json")
    fun copy(key: String) = File(copies, fileOf(key) + SMALL)

    /** Every frame that is kept. A file that is none goes away; one that does not let itself be read now is passed over and stays. */
    fun all(): Map<String, Mark> {
        val out = LinkedHashMap<String, Mark>()
        val names = HashSet<String>()                // of the copies that stay
        for (f in (states.listFiles() ?: return out)) {
            val line = if (!f.name.endsWith(".json")) null else try { f.bufferedReader().use { it.readLine() } } catch (e: IOException) {
                names.add(f.nameWithoutExtension + SMALL)
                continue
            }
            val head = line?.let(::object_)
            val key = head?.get("key") as? String
            if (key == null || f.name != fileOf(key) + ".json") { f.delete(); continue }
            out[key] = markOf(head, copy(key))
            names.add(copy(key).name)
        }
        for (f in copies.listFiles().orEmpty()) if (f.name !in names) f.delete()
        return out
    }

    /** The mark of one frame, as [all] gives it; null when the frame is not kept. */
    fun one(key: String): Mark? {
        val head = runCatching { state(key).bufferedReader().use { it.readLine() } }.getOrNull()?.let(::object_) ?: return null
        return if (head["key"] == key) markOf(head, copy(key)) else null
    }

    private fun markOf(head: Map<*, *>, copy: File) =
        Mark((head["saved"] as? Number)?.toInt() ?: 0, (head["id"] as? Number)?.toLong(), head["seen"] as? String, copy.length() > 0, copy.lastModified(),
            head["film"] as? String, head["look"] as? String, head["print"] as? String)

    private fun object_(text: String): Map<*, *>? = runCatching { Json.parse(text) as? Map<*, *> }.getOrNull()

    /** The state for State.reviveOwn, or null when there is none that can be read. */
    fun read(key: String): Any? = runCatching {
        state(key).bufferedReader().use { r ->
            if (object_(r.readLine())?.get("key") != key) null else object_(r.readText())?.takeIf { it["frame"] is Map<*, *> }
        }
    }.getOrNull()

    /** [state] as State.dumpOwn() gave it. */
    fun write(key: String, mark: Mark, state: Any?) = put(state(key)) { out ->
        out.write((head(key, mark) + "\n" + Json.stringify(state)).toByteArray())
    }

    private fun head(key: String, mark: Mark) = Json.stringify(linkedMapOf("v" to 1, "key" to key, "saved" to mark.saved, "id" to mark.id, "seen" to mark.seen,
        "film" to mark.film, "look" to mark.look, "print" to mark.print))

    /** Another first line, the same state; false when there is no such frame. */
    fun mark(key: String, mark: Mark): Boolean {
        val rest = runCatching { state(key).readText() }.getOrNull()?.substringAfter('\n', "")?.takeIf { it.isNotEmpty() } ?: return false
        put(state(key)) { it.write((head(key, mark) + "\n" + rest).toByteArray()) }
        return true
    }

    /** Writes the developed picture; returns its stamp. */
    fun writeCopy(key: String, pack: (FileOutputStream) -> Unit): Long {
        put(copy(key), pack)
        return copy(key).lastModified()
    }

    /** The frame goes on under another key, unless that one is kept already. */
    fun rename(from: String, to: String, mark: Mark): Boolean {
        val s = read(from) ?: return false
        if (state(to).exists()) return false
        write(to, mark, s)
        copy(from).renameTo(copy(to))
        remove(from)
        return true
    }

    fun remove(key: String) { state(key).delete(); noCopy(key) }
    fun noCopy(key: String) { copy(key).delete() }

    private fun put(file: File, write: (FileOutputStream) -> Unit) {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".new")
        try {
            FileOutputStream(next).use { write(it); it.fd.sync() }
            if (!next.renameTo(file)) throw IOException("cannot write ${file.name}")
        } finally { next.delete() }
    }

    private companion object { const val SMALL = ".small.jpg" }
}
