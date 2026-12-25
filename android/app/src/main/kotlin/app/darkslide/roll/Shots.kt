package app.darkslide.roll

import java.security.MessageDigest

/* The roll without Android: what a frame of it is, how frames are told apart, their order. */

/**
 * One photo of the owner's. [w] × [h] upright, 0 when not known. [at]: when it was taken, else changed, ms. [id]: its
 * number in the phone's gallery, null for a photo from elsewhere. [listed]: the gallery lists it; else it was picked.
 * [camera]: it lies in the camera's folder.
 */
data class Shot(
    val key: String, val uri: String, val name: String, val bytes: Long, val mime: String?,
    val w: Int, val h: Int, val at: Long, val id: Long?, val listed: Boolean, val camera: Boolean = false,
) {
    fun toJson(): Map<String, Any?> = linkedMapOf("key" to key, "uri" to uri, "name" to name, "bytes" to bytes, "mime" to mime,
        "w" to w, "h" to h, "at" to at, "id" to id, "listed" to listed, "camera" to camera)

    companion object {
        /** Null for anything that is not a frame. */
        fun of(data: Any?): Shot? {
            val m = data as? Map<*, *> ?: return null
            fun s(k: String) = m[k] as? String
            fun n(k: String) = (m[k] as? Number)?.toLong()
            val name = s("name") ?: return null
            val bytes = n("bytes") ?: return null
            return Shot(s("key") ?: shotKey(name, bytes), s("uri") ?: return null, name, bytes, s("mime"),
                (n("w") ?: 0).toInt(), (n("h") ?: 0).toInt(), n("at") ?: 0, n("id"), m["listed"] == true, m["camera"] == true)
        }
    }
}

/** What a frame's development is kept under: the same after a restart, after a move to another folder and on another phone. */
fun shotKey(name: String, bytes: Long) = "$name|$bytes"

/** A file name for a key: names of photos may hold anything. */
fun fileOf(key: String): String =
    MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

/** Newest first; the order never depends on chance. */
val NEWEST: Comparator<Shot> = compareByDescending<Shot> { it.at }.thenByDescending { it.id ?: -1 }.thenBy { it.key }

/**
 * The gallery's photos and the picked ones as one list. A photo is there once: a copy in another folder has the same key,
 * the one in the camera's folder stands for both, and a picked photo is known by its number in the gallery too (the system's picker does not tell the name of a file).
 */
fun join(gallery: List<Shot>, picked: List<Shot>): List<Shot> {
    val out = LinkedHashMap<String, Shot>(gallery.size * 2)
    for (s in gallery) out[s.key].let { if (it == null || s.camera && !it.camera) out[s.key] = s }
    for (s in picked) if (twin(s, gallery) == null) out.putIfAbsent(s.key, s)
    return out.values.sortedWith(NEWEST)
}

/** The gallery's entry for a picked photo, or null. */
fun twin(picked: Shot, gallery: List<Shot>): Shot? =
    gallery.firstOrNull { it.key == picked.key || picked.id != null && it.id == picked.id && it.bytes == picked.bytes }

/** The list with its neighbours. A frame that is not in it (deleted, or no longer shown to the app) stands where its date puts it. */
class Order(val list: List<Shot> = emptyList()) {
    private val index = HashMap<String, Int>(list.size * 2).also { m -> list.forEachIndexed { i, s -> m[s.key] = i } }

    /** Its place, or -1. */
    fun at(key: String): Int = index[key] ?: -1
    operator fun get(key: String): Shot? = index[key]?.let(list::get)

    private val numbers by lazy(LazyThreadSafetyMode.NONE) { list.filter { it.listed && it.id != null }.associateBy { it.id } }
    /** The photo of the gallery that [key] was before it was renamed: another name, the same number and size. Null when [key] is listed itself. */
    fun again(key: String, id: Long?): Shot? =
        if (id == null || key in index) null else numbers[id]?.takeIf { it.bytes.toString() == key.substringAfterLast('|') }

    /**
     * [dir] 1: the next in the list, an older photo; -1: the one before. Null at the ends. Without a frame in hand the
     * first one follows. Those that are not [good] are passed over.
     */
    fun beside(shot: Shot?, dir: Int, good: (Shot) -> Boolean = { true }): Shot? {
        val step = if (dir > 0) 1 else -1
        var i = if (shot == null) (if (dir > 0) 0 else -1) else {
            val here = at(shot.key)
            if (here >= 0) here + step else {
                val gap = list.binarySearch(shot, NEWEST).let { if (it >= 0) it else -it - 1 }
                if (dir > 0) gap else gap - 1
            }
        }
        while (i in list.indices) { if (good(list[i])) return list[i]; i += step }
        return null
    }
}

/**
 * The photos that would not open, in this process. One whose file is at fault ([lasting]) counts at once; anything else may
 * pass (no memory, a cloud that is away) and counts from the second time on, so that the neighbours are not barred by it for good.
 */
class Misses {
    private val once = HashSet<String>()
    private val bad = HashSet<String>()
    operator fun contains(key: String) = key in bad
    fun failed(key: String, lasting: Boolean) { if (lasting || !once.add(key)) bad.add(key) }
    fun opened(key: String) { once.remove(key); bad.remove(key) }
}
