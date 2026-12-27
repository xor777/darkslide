package app.darkslide.film

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * The debug entry: drives the engine from intent extras, so that tests need no touches.
 *
 *   adb shell am start -n app.darkslide/.MainActivity --es film portra400 --es paper crystal \
 *       --es params '{"exposure":0.3,"grain":0}' --ei size 1024 --es export out.png
 *
 * Extras (all optional, strings unless noted):
 *   film      a film id of the catalogue
 *   paper     a print medium id
 *   params    a JSON object merged into the parameters, engine units: {"exposure":0.3,"grain":0.35}.
 *             With "defaults" (boolean or "1") the film's own defaults are taken first.
 *   defaults  "1" or true: start from defaultsFor(film) instead of the current parameters
 *   source    file name in the app's external files folder (PNG or JPEG) to use as the picture
 *   emissive  file name of its layer of light sources (optional), gain: its gain (float or string)
 *   expand, undoContrast   floats or strings, as in the web engine's setSource
 *   full      file name in the same folder: the export renders that picture through export(source = ...)
 *             instead of the current source, as «Сохранить» does with the full-size photo
 *   size      long edge of the export in pixels (int or string); 0 or absent: the source's size
 *   lose      "1": throws the OpenGL context away as a lost one would go (the engine reports LOST, rebuilds
 *             everything from the kept source and reports RESTORED); done before an export. The app then puts its own look
 *             back: to see a certain film after a loss, choose it with "ui" in a command before
 *   strength  0..1 (float or string)
 *   padding   "top,right,bottom,left" (or one number) in pixels of the SurfaceView
 *   view      "zoom,cx,cy"; with both, padding is set first. The result is logged with imageRect()
 *   scale     the render scale, 0.25..1
 *   thumbs    file name: the 20 films, each with its own defaults on its usual medium, five in a row
 *   thumb     file name: renderThumb of the current look and parameters.  thumbSize: edge in pixels (96)
 *   proba     file name: the whole view with the five bands of «Проба» on it, by renderView. probaKey:
 *             a parameter's name or "strength", probaValues: five numbers "-1,-0.5,0,0.5,1"; the free
 *             rect is the view minus the padding. "vignette" gives the five small prints
 *   window    file name: the whole view by renderView (what the screen shows, without the system bars)
 *   hist      file name: readHistogram() as JSON
 *   small     file name: renderSmall of the current photo, given at 512 px, beside the export of that size (a photo
 *             without a layer of light sources). How far the two are apart, at 512 and at 256 px, is in the log and in "<name>.txt"
 *   tables    file name: how long the tables of a measured film on a paper and of a slide take to build here. For the times
 *             of code that has not run before, ask right after a start
 *   bench     "1": 90 frames of a pan at the current zoom (2 when none), then the times in the log
 *   Every file is written as "export" writes its own, "<name>.txt" with the times included.
 *   export    file name: the engine renders the current source at that size and writes a PNG into
 *             the app's external files folder, /sdcard/Android/data/<package>/files/<name>. The file
 *             appears under its final name only when it is complete; "<name>.txt" next to it holds
 *             the look, the parameters and the engine's info(). Logcat tag: FilmDebug.
 *
 * Five more are for [model]; they stay until they are set again or the process ends:
 *   model     "profile": films that have a measured profile are drawn from it, the others as ever; "hand": all of them from
 *             the curves of the catalogue
 *   glow      "rgba8": 8-bit glow targets, as on a GPU that cannot draw into half floats; "auto": the best this one can do
 *   tableFilter   "cut": the tables of the profiles are read as by a GPU whose texture filter cuts fractions off; "cut, not
 *             shifted": the same without the half step that makes up for it; "auto": as this GPU reads them
 *             Of these two, the one that is left out goes back to "auto". Both build everything anew, as "lose" does.
 *   dither    "0": no noise against banding; "1": as ever
 *   tableDelay    ms: how much longer whoever needs a cube that is not there waits for it, as on a slow phone; counts from
 *             the first "model profile" of the process
 *
 * Returns true when the extras held anything for it. Call after the engine has been created; the
 * first source may come later (it waits up to 20 s for one).
 */
object FilmDebug {
    private const val TAG = "FilmDebug"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The extras "model", "glow", "tableFilter", "dither" and "tableDelay". They count at once, so that a start draws nothing before them. True when there were any. */
    fun model(extras: Bundle?, engine: FilmEngine): Boolean {
        val gl = engine as? GlFilmEngine ?: return false
        val model = extras?.let { str(it, "model") }
        val glow = extras?.let { str(it, "glow") }
        val filter = extras?.let { str(it, "tableFilter") }
        val dither = extras?.let { str(it, "dither") }
        val delay = extras?.let { str(it, "tableDelay") }?.toLongOrNull()
        if (model == null && glow == null && filter == null && dither == null && delay == null) return false
        if (dither != null) gl.debugDither(dither != "0")
        if (glow != null || filter != null) gl.debugBuild(glow == "rgba8", TableFilter.Force.entries.firstOrNull { it.option == filter })
        if (model != null) gl.drawByProfile(model == "profile")
        if (delay != null) gl.debugTableDelay(delay)
        engine.requestRender()
        Log.i(TAG, "model ${engine.model}")
        return true
    }

    fun handle(extras: Bundle?, engine: FilmEngine): Boolean {
        if (extras == null) return false
        val film = str(extras, "film")
        val paper = str(extras, "paper")
        val params = str(extras, "params")
        val export = str(extras, "export")
        val sourceName = str(extras, "source")
        val defaults = str(extras, "defaults").let { it == "1" || it == "true" }
        val full = str(extras, "full")
        val lose = str(extras, "lose").let { it == "1" || it == "true" }
        val strength = str(extras, "strength")?.toFloatOrNull()
        val padding = floats(str(extras, "padding"))?.let { if (it.size == 4) Padding(it[0], it[1], it[2], it[3]) else Padding(it[0]) }
        val view = floats(str(extras, "view"))
        val scale = str(extras, "scale")?.toFloatOrNull()
        val wantsPicture = FILES.any { str(extras, it) != null } || str(extras, "bench") != null
        if (scale == null && !wantsPicture && film == null && paper == null && params == null && export == null && sourceName == null && !defaults && !lose &&
            strength == null && padding == null && view == null) return false
        val size = str(extras, "size")?.toFloatOrNull()?.toInt() ?: 0
        val dir = (engine as? EngineInternals)?.appContext?.getExternalFilesDir(null)

        scope.launch {
            try {
                if (sourceName != null) {
                    if (dir == null) throw IllegalStateException("no external files folder")
                    val src = withContext(Dispatchers.IO) {
                        val base = decodeFile(File(dir, sourceName))
                        val em = str(extras, "emissive")?.let { decodeFile(File(dir, it)) }
                        Source(
                            base, em,
                            emissiveGain = str(extras, "gain")?.toFloatOrNull() ?: 24f,
                            expand = str(extras, "expand")?.toFloatOrNull(),
                            undoContrast = str(extras, "undoContrast")?.toFloatOrNull() ?: 1.25f,
                        )
                    }
                    engine.setSource(src)
                }
                if (film != null || paper != null) engine.setLook(film, paper)
                var p = if (defaults) engine.defaultsFor(engine.getLook().filmId, engine.getLook().paperId) else engine.getParams()
                if (params != null) p = p.merged(params)
                // The activity may still be applying its own opening state: ours goes last.
                delay(50)
                if (film != null || paper != null) engine.setLook(film, paper)
                engine.setParams(p)
                if (scale != null) engine.setRenderScale(scale)
                if (strength != null) engine.setStrength(strength)
                if (padding != null) engine.setPadding(padding)
                if (view != null) engine.setView(view.getOrNull(0), view.getOrNull(1), view.getOrNull(2))
                engine.requestRender()
                Log.i(TAG, "look ${engine.getLook()} params ${engine.getParams().toJson()}")
                Log.i(TAG, "strength ${engine.getStrength()} ${engine.getPadding()} ${engine.getView()} rect ${engine.imageRect()}")
                var waited = 0
                while (!engine.hasSource() && waited < 20000 && (export != null || lose || wantsPicture)) { delay(100); waited += 100 }
                if (lose && engine is GlFilmEngine) {
                    delay(300)
                    engine.debugLoseContext()
                    waited = 0
                    delay(100)
                    while (engine.isLost() && waited < 5000) { delay(50); waited += 50 }
                    Log.i(TAG, "context thrown away and rebuilt: lost=${engine.isLost()} source=${engine.hasSource()}")
                }
                if (wantsPicture) {
                    if (dir == null) throw IllegalStateException("no external files folder")
                    waited = 0
                    while (engine.imageRect().isEmpty && waited < 5000) { delay(50); waited += 50 }
                    Log.i(TAG, "placed ${engine.getPadding()} ${engine.getView()} rect ${engine.imageRect()}")
                    delay(300)
                    pictures(extras, engine, dir)
                }
                if (export != null) {
                    if (dir == null) throw IllegalStateException("no external files folder")
                    val whole = if (full != null) withContext(Dispatchers.IO) { Source(decodeFile(File(dir, full))) } else null
                    Log.i(TAG, "export begins: ${engine.getLook()} ${engine.model}")
                    val t0 = System.nanoTime()
                    val bitmap = engine.export(maxEdge = size, source = whole)
                    whole?.base?.recycle()
                    val ms = (System.nanoTime() - t0) / 1e6
                    val note = "look ${engine.getLook()}\nparams ${engine.getParams().toJson()}\n" +
                        "size ${bitmap.width}x${bitmap.height}\nexport ${"%.1f".format(ms)} ms\n" +
                        engine.info().entries.joinToString("\n") { "${it.key} ${it.value}" } + "\n"
                    withContext(Dispatchers.IO) {
                        val name = File(export).name
                        val tmp = File(dir, "$name.part")
                        FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        File(dir, "$name.txt").writeText(note)
                        val out = File(dir, name)
                        out.delete()
                        if (!tmp.renameTo(out)) throw IllegalStateException("cannot rename ${tmp.path}")
                        Log.i(TAG, "wrote ${out.path} ${bitmap.width}x${bitmap.height} in ${"%.1f".format(ms)} ms")
                    }
                    bitmap.recycle()
                }
            } catch (e: Throwable) {
                Log.e(TAG, "failed: ${e.message}", e)
                for (name in FILES.mapNotNull { str(extras, it) } + listOfNotNull(export)) {
                    if (dir != null) runCatching { File(dir, File(name).name + ".error.txt").writeText(e.toString() + "\n") }
                }
            }
        }
        return true
    }

    private val FILES = listOf("thumbs", "thumb", "proba", "window", "hist", "small", "tables")

    private inline fun <T> timed(block: () -> T): Pair<T, Double> {
        val t0 = System.nanoTime()
        val r = block()
        return r to (System.nanoTime() - t0) / 1e6
    }

    /** The extras that ask for something other than an export. */
    private suspend fun pictures(extras: Bundle, engine: FilmEngine, dir: File) {
        val size = str(extras, "thumbSize")?.toIntOrNull() ?: 96
        str(extras, "thumbs")?.let { name ->
            val list = engine.catalogue.films.map { Thumb(it.id, it.paper) }
            val times = ArrayList<Double>()
            var pics = emptyList<Bitmap>()
            repeat(5) {
                pics.forEach(Bitmap::recycle)
                val (r, ms) = timed { engine.renderThumbs(list, size) }
                pics = r
                times.add(ms)
            }
            val pairs = timed { list.chunked(2).forEach { two -> engine.renderThumbs(two, size).forEach(Bitmap::recycle) } }.second
            val sheet = Bitmap.createBitmap(size * 5, size * ((pics.size + 4) / 5), Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            pics.forEachIndexed { i, b -> c.drawBitmap(b, (i % 5 * size).toFloat(), (i / 5 * size).toFloat(), null) }
            val alone = engine.renderThumb(list[7], size)
            save(dir, name, sheet, "20 of $size px, ms: ${times.joinToString { "%.1f".format(it) }}; two by two: ${"%.1f".format(pairs)}; " +
                "alone the same as on the sheet: ${alone.sameAs(pics[7])}")
        }
        str(extras, "thumb")?.let { name ->
            val look = engine.getLook()
            val (b, ms) = timed { engine.renderThumb(Thumb(look.filmId, look.paperId, engine.getParams()), size) }
            save(dir, name, b, "one of $size px: ${"%.1f".format(ms)} ms")
        }
        str(extras, "window")?.let { name ->
            val all = Rect(0, 0, 1 shl 20, 1 shl 20)
            val (r, ms) = timed { engine.renderView(listOf(ViewPart(all))) }
            save(dir, name, r[0].bitmap, "the view: ${"%.1f".format(ms)} ms")
        }
        str(extras, "proba")?.let { name ->
            val key = str(extras, "probaKey") ?: "exposure"
            val values = floats(str(extras, "probaValues")) ?: listOf(-1f, -0.5f, 0f, 0.5f, 1f)
            val whole = engine.renderView(listOf(ViewPart(Rect(0, 0, 1 shl 20, 1 shl 20))))[0].bitmap
            val pad = engine.getPadding()
            val free = RectF(pad.left, pad.top, whole.width - pad.right, whole.height - pad.bottom)
            val density = (engine as EngineInternals).appContext.resources.displayMetrics.density
            val t0 = System.nanoTime()
            val rects = if (key == "vignette") null else Proba.bands(engine.imageRect(), free, density)
            val pads = if (key == "vignette") Proba.prints(whole.width, whole.height, free, density) else null
            val parts = List(rects?.size ?: pads!!.size) { i ->
                val p = engine.getParams()
                ViewPart(
                    rect = rects?.get(i), padding = pads?.get(i),
                    params = if (key == "strength") p else p.with(key, values[i]),
                    strength = if (key == "strength") values[i] else null,
                )
            }
            val pics = engine.renderView(parts)
            val ms = (System.nanoTime() - t0) / 1e6
            val c = Canvas(whole)
            if (pads != null) c.drawColor(Color.rgb(0x11, 0x11, 0x11))
            pics.forEach { c.drawBitmap(it.bitmap, it.rect.left.toFloat(), it.rect.top.toFloat(), null) }
            save(dir, name, whole, "$key ${values.joinToString()} in ${"%.1f".format(ms)} ms: ${pics.joinToString { it.rect.toShortString() }}")
        }
        str(extras, "hist")?.let { name ->
            val (h, ms) = timed { engine.readHistogram() }
            val json = listOf("l" to h.l, "r" to h.r, "g" to h.g, "b" to h.b)
                .joinToString(",", "{", "}") { (n, v) -> "\"$n\":${v.joinToString(",", "[", "]")}" }
            withContext(Dispatchers.IO) { File(dir, File(name).name).writeText(json) }
            Log.i(TAG, "histogram in ${"%.1f".format(ms)} ms")
        }
        str(extras, "small")?.let { name ->
            val look = engine.getLook()
            val params = engine.getParams()
            val strength = engine.getStrength()
            engine.setStrength(0f)
            val given = engine.export(512)
            engine.setStrength(strength)
            engine.setParams(params.copy(grain = 0f))
            val notes = ArrayList<String>()
            var pair: Bitmap? = null
            for (edge in intArrayOf(512, 256)) {
                val photo = engine.export(edge)
                val (small, ms) = timed { engine.renderSmall(listOf(Small(given, look.filmId, look.paperId, params, strength)), edge)[0]!! }
                notes.add("$edge px in ${"%.1f".format(ms)} ms, ${apart(photo, small)}")
                if (pair == null) pair = Bitmap.createBitmap(photo.width + small.width, photo.height, Bitmap.Config.ARGB_8888).also {
                    Canvas(it).apply { drawBitmap(photo, 0f, 0f, null); drawBitmap(small, photo.width.toFloat(), 0f, null) }
                }
            }
            engine.setParams(params)
            save(dir, name, pair!!, "$look: ${notes.joinToString("; ")}")
        }
        str(extras, "tables")?.let { name ->
            val assets = (engine as EngineInternals).appContext.assets
            val said = withContext(Dispatchers.Default) { tableTimes(assets.open(SpectralPack.ASSET).use { it.readBytes() }) }
            withContext(Dispatchers.IO) { File(dir, File(name).name).writeText(said) }
            Log.i(TAG, "tables, ms:\n$said")
        }
        if (str(extras, "bench") != null) {
            if (engine.getView().zoom <= 1f) engine.setView(zoom = 2f)
            val v = engine.getView()
            val times = ArrayList<Float>()
            repeat(90) { i ->
                engine.setView(cx = 0.5f + 0.2f * kotlin.math.sin(i / 14f), cy = 0.5f + 0.2f * kotlin.math.cos(i / 14f))
                engine.requestRender()
                delay(16)
                times.add(engine.frameMs())
            }
            times.sort()
            Log.i(TAG, "bench at zoom ${v.zoom}, scale ${engine.getRenderScale()}: frame ms median ${times[45]}, 90 % ${times[81]}, most ${times.last()}")
        }
    }

    /** A line for each kind of table: ms the first time, then the middle and the longest of 30 more. */
    private fun tableTimes(bytes: ByteArray): String {
        val out = StringBuilder()
        fun <T> line(name: String, make: () -> T): T {
            val (made, first) = timed(make)
            val more = List(30) { timed(make).second }.sorted()
            out.append("%-28s %7.2f %7.2f %7.2f\n".format(java.util.Locale.ROOT, name, first, more[15], more.last()))
            return made
        }
        val pack = line("pack") { SpectralPack.read(bytes) }
        val film = pack.film("kodak_portra_400")
        val paper = pack.paper("kodak_portra_endura")
        val slide = pack.film("fujifilm_velvia_100")
        val strip = line("film strip") { SpectralTables.filmStrip(film, 0.7f, 0.3f) }
        line("film strip of a slide") { SpectralTables.filmStrip(slide, 0.7f, 0.3f) }
        val print = line("print cube") { SpectralTables.printCube(pack, film, paper, 0f, 0f) }
        val curves = line("paper strip") { SpectralTables.paperStrip(paper) }
        val view = line("view cube of a paper") { SpectralTables.viewCube(paper) }
        line("view cube of a slide") { SpectralTables.viewCube(slide) }
        val finish = line("white, black and grey") { SpectralLook.finish(pack, paper, view, curves, film, Black.PAPER) }
        line("offset of the paper") { SpectralLook.paperOffset(pack, film, paper, strip, print, finish, 0f, 0f) }
        line("noise") { Noise.bytes() }
        return out.toString()
    }

    /** The differences of two pictures of one size, in code values of 255. */
    private fun apart(a: Bitmap, b: Bitmap): String {
        val n = a.width * a.height
        val p = IntArray(n).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
        val q = IntArray(n).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val d = IntArray(n * 3) { i -> val s = i % 3 * 8; kotlin.math.abs((p[i / 3] shr s and 0xff) - (q[i / 3] shr s and 0xff)) }
        d.sort()
        return "apart by ${"%.2f".format(d.average())} on average, 99 % within ${d[d.size * 99 / 100]}, most ${d.last()}"
    }

    private suspend fun save(dir: File, wanted: String, bitmap: Bitmap, note: String) = withContext(Dispatchers.IO) {
        val name = File(wanted).name
        val tmp = File(dir, "$name.part")
        FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "$name.txt").writeText(note + "\n")
        val out = File(dir, name)
        out.delete()
        if (!tmp.renameTo(out)) throw IllegalStateException("cannot rename ${tmp.path}")
        Log.i(TAG, "wrote $name ${bitmap.width}x${bitmap.height}: $note")
    }

    // adb's "--es", "--ei", "--ef" and "--ez" all end up readable this way.
    @Suppress("DEPRECATION")
    private fun str(extras: Bundle, key: String): String? = extras.get(key)?.toString()?.takeIf { it.isNotEmpty() }

    private fun floats(s: String?): List<Float>? = s?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.isNotEmpty() }

    private fun decodeFile(file: File): Bitmap {
        val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }
        return BitmapFactory.decodeFile(file.path, o) ?: throw IllegalStateException("cannot decode ${file.path}")
    }
}
