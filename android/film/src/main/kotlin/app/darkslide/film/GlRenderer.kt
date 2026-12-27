package app.darkslide.film

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** The GLSL of the web engine, as generated into assets/film/shaders.json. */
internal class ShaderSources(val parts: Map<String, String>) {
    operator fun get(name: String): String = parts[name] ?: throw FilmEngineException("shaders.json: $name is missing")

    companion object {
        const val ASSET = "film/shaders.json"

        fun parse(json: String): ShaderSources {
            val sources = Json.obj(Json.obj(Json.parse(json))["sources"])
            return ShaderSources(sources.mapValues { it.value as String })
        }
    }
}

/**
 * The web engine's passes on OpenGL ES 3.0: section 4 of prototype/js/engine.js, function by
 * function, with the same names where there is a counterpart. Every method runs on the render
 * thread with the engine's context current. It knows nothing of surfaces or threads.
 *
 * A film is developed by one of two programs: by the curves of the catalogue, or, where the caller
 * hands over [Measured] with the picture, by the tables of its measured profile.
 */
internal class GlRenderer(private val shaders: ShaderSources) {

    class Target(val tex: Int, val fbo: Int, val w: Int, val h: Int)

    class Program(val id: Int, private val u: Map<String, Int>) {
        fun loc(name: String): Int = u[name] ?: -1
    }

    class Pyramid(val w: Int, val h: Int) {
        val down = arrayOfNulls<Target>(LookMaths.GLOW_LEVELS)
        val hal = arrayOfNulls<Target>(LookMaths.GLOW_LEVELS)
        val bloom = arrayOfNulls<Target>(LookMaths.GLOW_LEVELS)
        var downKey = ""
        var halKey = ""
    }

    /** A picture on the GPU: the source given to the engine, its textures and its glow pyramid. */
    class GlSource(val def: Source) {
        val width = def.base.width
        val height = def.base.height
        val s = LookMaths.deriveSource(
            def.emissive != null, def.emissiveGain.toDouble(), def.expand?.toDouble(), def.undoContrast.toDouble(),
        )
        var texBase = 0
        var texEmis = 0
        /** Long edge of the base texture in texels. */
        var baseEdge = 0
        var pyramid: Pyramid? = null
        /** Thumbnails whose glow differs from the screen's have a pyramid of their own (updateGlow). */
        var thumbPyramid: Pyramid? = null
        val uploaded: Boolean get() = texBase != 0
        /** Long edge of the picture as held: the source's, or less when it was scaled to the texture limit. */
        val heldEdge: Int get() = if (baseEdge > 0) min(max(width, height), baseEdge) else max(width, height)
    }

    /** What develop() draws (job in engine.js). */
    class Job(
        val film: Film,
        val paper: Paper?,
        val p: Params,
        /** The tables of the film's profile; null: by the curves of the catalogue. */
        val own: Measured?,
        /** image uv = position in the picture * [0], [1] + [2], [3]. */
        val uv: DoubleArray,
        /** Output pixels along the image's long edge (0: no grain). */
        val pxPerWidth: Double,
        /** 0..1, the share of the untouched original. */
        val original: Double,
        val pixelOffsetX: Int = 0,
        val pixelOffsetY: Int = 0,
        /** Where the picture starts in the target (a cell of a sheet of thumbnails). */
        val cellX: Int = 0,
        val cellY: Int = 0,
        val dither: Boolean = true,
    )

    var rgba8 = false; private set
    var renderMips = false; private set
    var maxTexture = 0; private set
    var rendererName = ""; private set
    var built = false; private set
    /** For tests: false takes the noise against banding out of every picture. */
    var dither = true

    private lateinit var pSource: Program
    private lateinit var pDown: Program
    private lateinit var pUp: Program
    private lateinit var pDevelop: Program
    private var pMip: Program? = null
    /** Null until the first film from a measured profile is drawn in this context. */
    private var tables: Tables? = null
    private var vao = 0
    private var vbo = 0
    private var texBlack = 0
    private var scratch: Target? = null
    /** A sheet of thumbnails larger than the scratch target. */
    private var sheet: Target? = null
    /** The screen's picture while it is drawn with fewer pixels (render scale). */
    private var reduced: Target? = null
    private var readBuffer: ByteBuffer? = null

    // --- GL plumbing -------------------------------------------------------------------------

    private fun compileShader(type: Int, text: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, text)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw FilmEngineException("a shader did not compile.\n$log")
        }
        return shader
    }

    /** Links a program and looks up its uniforms; 'samplers' maps sampler names to texture units. */
    private fun makeProgram(vertexShader: Int, fragmentText: String, samplers: Map<String, Int>): Program {
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentText)
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, vertexShader)
        GLES30.glAttachShader(id, fragmentShader)
        GLES30.glBindAttribLocation(id, 0, "aPos")
        GLES30.glLinkProgram(id)
        GLES30.glDeleteShader(fragmentShader)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw FilmEngineException("a shader program did not link.\n" + GLES30.glGetProgramInfoLog(id))
        val count = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_ACTIVE_UNIFORMS, count, 0)
        val u = HashMap<String, Int>()
        val size = IntArray(1)
        val type = IntArray(1)
        for (i in 0 until count[0]) {
            val name = GLES30.glGetActiveUniform(id, i, size, 0, type, 0)
            u[name] = GLES30.glGetUniformLocation(id, name)
        }
        GLES30.glUseProgram(id)
        for ((name, unit) in samplers) GLES30.glUniform1i(u[name] ?: -1, unit)
        return Program(id, u)
    }

    private fun setFilter(minFilter: Int, magFilter: Int, wrap: Int = GLES30.GL_CLAMP_TO_EDGE) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, minFilter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, magFilter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
    }

    /** Textures made in this context and not deleted yet. One that was forgotten without deleting it shows here only. */
    var liveTextures = 0; private set

    private fun genTexture(): Int { val a = IntArray(1); GLES30.glGenTextures(1, a, 0); liveTextures++; return a[0] }
    private fun genFramebuffer(): Int { val a = IntArray(1); GLES30.glGenFramebuffers(1, a, 0); return a[0] }
    private fun deleteTexture(t: Int) { if (t != 0) { GLES30.glDeleteTextures(1, intArrayOf(t), 0); liveTextures-- } }
    private fun deleteFramebuffer(f: Int) { if (f != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(f), 0) }

    /** A texture one can render into. */
    private fun makeTarget(w: Int, h: Int, internalFormat: Int, wrap: Int = GLES30.GL_CLAMP_TO_EDGE): Target {
        val tex = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, w, h)
        setFilter(GLES30.GL_LINEAR, GLES30.GL_LINEAR, wrap)
        val fbo = genFramebuffer()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        return Target(tex, fbo, w, h)
    }

    private fun freeTarget(t: Target?) {
        if (t != null) { deleteFramebuffer(t.fbo); deleteTexture(t.tex) }
    }

    /** Can this GPU render into half-float textures? The extension alone is not proof, so an attachment is tried. */
    private fun halfFloatTargets(): Boolean {
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (!ext.contains("EXT_color_buffer_float") && !ext.contains("EXT_color_buffer_half_float")) return false
        clearErrors()
        val t = makeTarget(4, 4, GLES30.GL_RGBA16F)
        val ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE &&
            GLES30.glGetError() == GLES30.GL_NO_ERROR
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        freeTarget(t)
        return ok
    }

    /** Does glGenerateMipmap reduce an sRGB texture in linear light? (linearMipmaps in engine.js) */
    private fun linearMipmaps(): Boolean {
        val tex = genTexture()
        val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        val board = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        board.put(byteArrayOf(-1, -1, -1, -1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1, -1)).position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_SRGB8_ALPHA8, 2, 2, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, board)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        val fbo = genFramebuffer()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 1)
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glReadPixels(0, 0, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        deleteFramebuffer(fbo)
        deleteTexture(tex)
        clearErrors()
        val r = px.get(0).toInt() and 0xff
        val a = px.get(3).toInt() and 0xff
        // No answer (the level could not be read) is no reason to distrust the driver.
        return !(a == 255 && r < 158)
    }

    private fun clearErrors() {
        var i = 0
        while (i < 8 && GLES30.glGetError() != GLES30.GL_NO_ERROR) i++
    }

    private fun bindTexture(unit: Int, tex: Int, kind: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(kind, tex)
    }

    private fun drawInto(target: Target) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.w, target.h)
    }

    /**
     * Creates every GL object. Runs at start-up and again after a context loss. What films from measured profiles need is
     * made with the first of them. The arguments are for tests; [filter] sets how the tables are read, see [TableFilter].
     */
    fun build(forceRgba8: Boolean = false, forceRenderMips: Boolean = false, filter: TableFilter.Force? = null) {
        forgetAll()
        forcedFilter = filter
        rgba8 = forceRgba8 || !halfFloatTargets()
        renderMips = forceRenderMips || !linearMipmaps()
        val head = shaders["GLSL_HEAD"] + (if (rgba8) "#define GLOW_RGBA8\n" else "") + shaders["GLSL_HASH"] + shaders["GLSL_GLOW_CODEC"]
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, shaders["VERTEX_SHADER"])
        pSource = makeProgram(vertexShader, head + shaders["GLSL_SCENE"] + shaders["FS_GLOW_SOURCE"], mapOf("uBase" to 0, "uEmis" to 1))
        pDown = makeProgram(vertexShader, head + shaders["FS_GLOW_DOWN"], mapOf("uTex" to 0))
        pUp = makeProgram(vertexShader, head + shaders["FS_GLOW_UP"], mapOf("uCur" to 0, "uCoarse" to 1))
        pDevelop = makeProgram(
            vertexShader, head + shaders["GLSL_SCENE"] + shaders["FS_DEVELOP"],
            mapOf("uBase" to 0, "uEmis" to 1, "uGlowH" to 2, "uGlowB" to 3),
        )
        pMip = if (renderMips) makeProgram(vertexShader, shaders["GLSL_HEAD"] + shaders["FS_MIPMAP"], mapOf("uTex" to 0)) else null
        GLES30.glDeleteShader(vertexShader)

        // one triangle that covers the viewport
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0)
        vao = a[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, a, 0)
        vbo = a[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val tri = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asFloatBuffer()
        tri.put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 24, tri, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)

        // stands in for the emissive layer of sources that have none
        texBlack = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texBlack)
        val black = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        black.put(byteArrayOf(0, 0, 0, -1)).position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_SRGB8_ALPHA8, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, black)
        setFilter(GLES30.GL_NEAREST, GLES30.GL_NEAREST)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        val m = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, m, 0)
        maxTexture = m[0]
        rendererName = GLES30.glGetString(GLES30.GL_RENDERER) ?: ""
        clearErrors()
        built = true
    }

    // --- tables ------------------------------------------------------------------------------

    /**
     * What only films from measured profiles need of a context: two programs, the texture of each table that was drawn with
     * here, and the noise behind the grain (tableParts in engine.js). The textures go with the context, the tables stay:
     * after a loss they are uploaded again at their next use.
     */
    private class Tables(val filter: TableFilter, val pSource: Program?, val pDevelop: Program) {
        val textures = IdentityHashMap<Table, Int>()
        var noise = 0
    }

    private var forcedFilter: TableFilter.Force? = null

    /** What the GPU's filter was found to do, and how many textures of tables there are; null without the programs. */
    val tableFilter: String? get() = tables?.filter?.note
    val tableTextures: Int get() = tables?.textures?.size ?: 0

    /** Makes the programs if they are not there. It draws on the way, so it comes before a target is bound. */
    fun prepareTables() { tables() }

    private fun tables(): Tables = tables ?: run {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, shaders["VERTEX_SHADER"])
        try {
            val filter = forcedFilter?.let(TableFilter::of) ?: TableFilter.of(filterOf(vertexShader, false), filterOf(vertexShader, true))
            val develop = makeProgram(
                vertexShader, TableShaders.develop(shaders, rgba8, filter),
                mapOf("uBase" to 0, "uEmis" to 1, "uGlowH" to 2, "uGlowB" to 3, "tE" to 4, "tS" to 5, "tN" to 6, "tP" to 7, "tV" to 8, "tC" to 9, "tG" to 10),
            )
            // 8-bit targets hold light, whatever the film
            val source = if (rgba8) null else makeProgram(vertexShader, TableShaders.glowSource(shaders, filter), mapOf("uBase" to 0, "uEmis" to 1, "tE" to 4))
            Tables(filter, source, develop).also { tables = it }
        } finally {
            GLES30.glDeleteShader(vertexShader)
        }
    }

    /** A texture of numbers, bound to the active unit: half floats, or bytes for the noise (tableTexture in engine.js). */
    private fun tableTexture(w: Int, h: Int, d: Int, channels: Int, half: ShortArray?, bytes: ByteArray?, wrapX: Int, wrapY: Int): Int {
        val kind = if (d > 1) GLES30.GL_TEXTURE_3D else GLES30.GL_TEXTURE_2D
        val format = if (channels == 1) GLES30.GL_RED else GLES30.GL_RGBA
        val store = if (bytes != null) GLES30.GL_RGBA8 else if (channels == 1) GLES30.GL_R16F else GLES30.GL_RGBA16F
        val type = if (bytes != null) GLES30.GL_UNSIGNED_BYTE else GLES30.GL_HALF_FLOAT
        val data = ByteBuffer.allocateDirect(bytes?.size ?: (half!!.size * 2)).order(ByteOrder.nativeOrder())
        if (bytes != null) data.put(bytes) else data.asShortBuffer().put(half!!)
        data.position(0)
        val pixels: Buffer = data
        val tex = genTexture()
        GLES30.glBindTexture(kind, tex)
        if (d > 1) {
            GLES30.glTexStorage3D(kind, 1, store, w, h, d)
            GLES30.glTexSubImage3D(kind, 0, 0, 0, 0, w, h, d, format, type, pixels)
            GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        } else {
            GLES30.glTexStorage2D(kind, 1, store, w, h)
            GLES30.glTexSubImage2D(kind, 0, 0, 0, w, h, format, type, pixels)
        }
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_S, wrapX)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_T, wrapY)
        return tex
    }

    /** Binds a table; its texture is made at its first use in this context. */
    private fun bindTable(unit: Int, t: Table, wrapX: Int = GLES30.GL_CLAMP_TO_EDGE) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        val textures = tables().textures
        val tex = textures[t]
        if (tex != null) GLES30.glBindTexture(if (t.depth > 1) GLES30.GL_TEXTURE_3D else GLES30.GL_TEXTURE_2D, tex)
        else textures[t] = tableTexture(t.width, t.height, t.depth, t.channels, t.half, null, wrapX, GLES30.GL_CLAMP_TO_EDGE)
    }

    /** Nobody will draw with this table any more. */
    fun drop(t: Table) { tables?.textures?.remove(t)?.let(::deleteTexture) }

    /** Reads between two texels of a table, for flat ones or for cubes (filterOf in engine.js). */
    private fun filterOf(vertexShader: Int, cube: Boolean): TableFilter.Ramp {
        val p = makeProgram(vertexShader, TableShaders.probe(shaders, cube), mapOf("uTex" to 0))
        // 1 in the second half of the texels: along x of a flat table, along z of a cube
        val half = ShortArray(if (cube) 32 else 8) { if (it >= (if (cube) 16 else 4)) Half.ONE else 0 }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val edge = if (cube) 2 else 1
        val tex = tableTexture(2, edge, edge, 4, half, null, GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_CLAMP_TO_EDGE)
        val kind = if (cube) GLES30.GL_TEXTURE_3D else GLES30.GL_TEXTURE_2D
        val side = 64
        val out = genTexture()
        bindTexture(1, out)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA32UI, side, side)
        setFilter(GLES30.GL_NEAREST, GLES30.GL_NEAREST)
        val fbo = genFramebuffer()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, out, 0)
        GLES30.glViewport(0, 0, side, side)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindVertexArray(vao)
        bindTexture(0, tex, kind)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        val bits = ByteBuffer.allocateDirect(TableFilter.PLACES * 16).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, side, side, GLES30.GL_RGBA_INTEGER, GLES30.GL_UNSIGNED_INT, bits)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        deleteFramebuffer(fbo)
        deleteTexture(out)
        deleteTexture(tex)
        GLES30.glDeleteProgram(p.id)
        clearErrors()
        return TableFilter.ramp(FloatArray(TableFilter.PLACES) { bits.getFloat(it * 16) })
    }

    // --- source ------------------------------------------------------------------------------

    /** The bitmap itself, or a smaller copy when it exceeds the limit; halved step by step first. */
    private fun fitForUpload(b: Bitmap, maxEdge: Int): Bitmap {
        val long = max(b.width, b.height)
        if (long <= maxEdge) return b
        val k = maxEdge.toDouble() / long
        val w = max(1, Math.round(b.width * k).toInt())
        val h = max(1, Math.round(b.height * k).toInt())
        var cur = b
        var cw = b.width
        var ch = b.height
        while (cw >= 2 * w && ch >= 2 * h) {
            cw = max(1, Math.round(cw / 2.0).toInt())
            ch = max(1, Math.round(ch / 2.0).toInt())
            val step = Bitmap.createScaledBitmap(cur, cw, ch, true)
            if (cur !== b) cur.recycle()
            cur = step
        }
        val out = Bitmap.createScaledBitmap(cur, w, h, true)
        if (cur !== b && cur !== out) cur.recycle()
        return out
    }

    /** What GLUtils can upload as it is: software, 8 bits a channel, sRGB. Anything else is copied. */
    private fun plain(b: Bitmap): Bitmap {
        var cur = b
        if (cur.config != Bitmap.Config.ARGB_8888) {
            cur = cur.copy(Bitmap.Config.ARGB_8888, false) ?: throw FilmEngineException("the picture could not be copied")
        }
        val cs = cur.colorSpace
        if (cs != null && !cs.isSrgb) {
            val out = Bitmap.createBitmap(cur.width, cur.height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
            Canvas(out).drawBitmap(cur, 0f, 0f, null)
            if (cur !== b) cur.recycle()
            cur = out
        }
        return cur
    }

    /** Uploads a picture as an sRGB texture with mipmaps: sampling returns linear light. Returns [tex, w, h]. */
    private fun imageTexture(bitmap: Bitmap, limit: Int): IntArray {
        val fitted = fitForUpload(bitmap, limit)
        val b = plain(fitted)
        val tex = genTexture()
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            // Android bitmaps are premultiplied, as the web engine asks of its uploads:
            // transparent areas (of an emissive layer) read as black.
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_SRGB8_ALPHA8, b, GLES30.GL_UNSIGNED_BYTE, 0)
            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                // the plain way, for a driver that does not take the bitmap directly
                clearErrors()
                val buf = ByteBuffer.allocateDirect(b.width * b.height * 4).order(ByteOrder.nativeOrder())
                b.copyPixelsToBuffer(buf)
                buf.position(0)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_SRGB8_ALPHA8, b.width, b.height, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            }
            val code = GLES30.glGetError()
            if (code != GLES30.GL_NO_ERROR) throw FilmEngineException("OpenGL did not take the pixels (0x${code.toString(16)})")
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            setFilter(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_LINEAR)
            return intArrayOf(tex, b.width, b.height)
        } catch (e: Throwable) {
            deleteTexture(tex)
            throw e
        } finally {
            if (b !== bitmap) b.recycle()
            if (fitted !== bitmap && fitted !== b) fitted.recycle()
        }
    }

    /** The mip chain of an sRGB texture, rendered level by level from the level above. */
    private fun renderMipmaps(tex: Int, w0: Int, h0: Int) {
        val p = pMip ?: return
        var w = w0
        var h = h0
        val fbo = genFramebuffer()
        GLES30.glUseProgram(p.id)
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        bindTexture(0, tex)
        setFilter(GLES30.GL_LINEAR, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        var k = 1
        while (w > 1 || h > 1) {
            w = max(1, w shr 1)
            h = max(1, h shr 1)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, k - 1)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, k)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, k)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) break
            GLES30.glViewport(0, 0, w, h)
            GLES30.glUniform2f(p.loc("uInvSize"), 1f / w, 1f / h)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            k++
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        deleteFramebuffer(fbo)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, 1000)
        setFilter(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_LINEAR)
    }

    private fun freePyramid(py: Pyramid?) {
        if (py == null) return
        py.down.forEach(::freeTarget)
        py.hal.forEach(::freeTarget)
        py.bloom.forEach(::freeTarget)
    }

    /** The targets of one glow pyramid; beyond their border they read as the mirror image. */
    private fun allocPyramid(w0: Int, h0: Int): Pyramid {
        val format = if (rgba8) GLES30.GL_RGBA8 else GLES30.GL_RGBA16F
        val py = Pyramid(w0, h0)
        val levels = LookMaths.GLOW_LEVELS
        for (k in 0 until levels) {
            val w = w0 shr k
            val h = h0 shr k
            py.down[k] = makeTarget(w, h, format, GLES30.GL_MIRRORED_REPEAT)
            if (k < levels - 1) py.hal[k] = makeTarget(w, h, format, GLES30.GL_MIRRORED_REPEAT)
            if (k >= 1 && k < levels - 1) py.bloom[k] = makeTarget(w, h, format, GLES30.GL_MIRRORED_REPEAT)
        }
        // WebGL hands out zeroed textures, OpenGL ES does not: with halation and bloom both at 0
        // the develop pass still reads these targets (times 0), and must not read rubbish.
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        for (t in py.down + py.hal + py.bloom) {
            if (t == null) continue
            drawInto(t)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return py
    }

    /**
     * Uploads a source (uploadSource in engine.js). [limit] is the longest edge a texture may have:
     * the web engine's 4096 for the picture on screen, the GPU's own for a full-size export.
     * [pyramid]: glow targets of the caller's to use instead of new ones.
     * Throws FilmEngineException when it fails; nothing of a failed upload is kept.
     */
    fun upload(src: GlSource, limit: Int, pyramid: Pyramid? = null) {
        free(src)
        clearErrors()
        val edge = min(limit, maxTexture)
        try {
            if (src.def.base.isRecycled) throw FilmEngineException("the base picture holds no pixels any more")
            if (src.def.emissive?.isRecycled == true) throw FilmEngineException("the emissive layer holds no pixels any more")
            val base = imageTexture(src.def.base, edge)
            src.texBase = base[0]
            src.baseEdge = max(base[1], base[2])
            if (renderMips) renderMipmaps(src.texBase, base[1], base[2])
            src.def.emissive?.let {
                val em = imageTexture(it, edge)
                src.texEmis = em[0]
                if (renderMips) renderMipmaps(src.texEmis, em[1], em[2])
            }
            src.pyramid = pyramid ?: LookMaths.pyramidSize(src.width, src.height).let { allocPyramid(it[0], it[1]) }
            val code = GLES30.glGetError()
            if (code != GLES30.GL_NO_ERROR) throw FilmEngineException("OpenGL error 0x${code.toString(16)} while the picture was uploaded")
        } catch (e: Throwable) {
            if (pyramid != null) src.pyramid = null           // the caller's own
            free(src)
            throw if (e is FilmEngineException) e else FilmEngineException("the picture could not be uploaded: ${e.message}", e)
        }
    }

    /** Deletes a source's textures and pyramid. */
    fun free(src: GlSource) {
        deleteTexture(src.texBase)
        deleteTexture(src.texEmis)
        freePyramid(src.pyramid)
        freePyramid(src.thumbPyramid)
        forget(src)
    }

    /** After a context loss the GL names mean nothing: forget them without deleting. */
    fun forget(src: GlSource) {
        src.texBase = 0
        src.texEmis = 0
        src.baseEdge = 0
        src.pyramid = null
        src.thumbPyramid = null
    }

    // --- glow --------------------------------------------------------------------------------

    private fun setGlowRange(src: GlSource) {
        if (!rgba8) return
        val range = LookMaths.glowRange(src.s).toFloat()
        for (p in listOfNotNull(pSource, pDown, pUp, pDevelop, tables?.pDevelop)) {
            GLES30.glUseProgram(p.id)
            GLES30.glUniform1f(p.loc("uGlowRange"), range)
        }
    }

    private fun setSceneUniforms(p: Program, src: GlSource, cam: DoubleArray, vignette: Double) {
        val s = src.s
        val diag = sqrt(src.width.toDouble() * src.width + src.height.toDouble() * src.height)
        GLES30.glUniform4f(p.loc("uSrc"), s.invContrast.toFloat(), s.expand.toFloat(), s.emissiveGain.toFloat(), s.white.toFloat())
        if (p.loc("uCam") >= 0) GLES30.glUniform3f(p.loc("uCam"), cam[0].toFloat(), cam[1].toFloat(), cam[2].toFloat())
        GLES30.glUniform3f(
            p.loc("uVig"), (2 * src.width / diag).toFloat(), (2 * src.height / diag).toFloat(),
            LookMaths.clamp(vignette, 0.0, 1.0).toFloat(),
        )
    }

    /** Walks up a pyramid: out[k] = weights[k] * down[k] + tent(out[k + 1]), for k down to 'last'. */
    private fun accumulate(py: Pyramid, out: Array<Target?>, weights: DoubleArray, last: Int) {
        val p = pUp
        var top = LookMaths.GLOW_LEVELS - 1
        while (top > last + 1 && weights[top] == 0.0) top--
        GLES30.glUseProgram(p.id)
        for (k in top - 1 downTo last) {
            val first = k == top - 1
            val coarse = if (first) py.down[top]!! else out[k + 1]!!
            val dst = out[k]!!
            val cur = py.down[k]!!
            drawInto(dst)
            bindTexture(0, cur.tex)
            bindTexture(1, coarse.tex)
            GLES30.glUniform2f(p.loc("uInvSize"), (1.0 / dst.w).toFloat(), (1.0 / dst.h).toFloat())
            val spread = if (k == 0) 0.5 else 0.0
            GLES30.glUniform2f(p.loc("uCurSpread"), (spread / cur.w).toFloat(), (spread / cur.h).toFloat())
            GLES30.glUniform2f(p.loc("uCoarseTexel"), (1.0 / coarse.w).toFloat(), (1.0 / coarse.h).toFloat())
            GLES30.glUniform2f(p.loc("uWeights"), weights[k].toFloat(), (if (first) weights[top] else 1.0).toFloat())
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
    }

    /** What the glow targets depend on (glowState in engine.js); the source is not part of the keys, it owns the pyramid. */
    private class GlowState(val cam: DoubleArray, val radius: Double, val downKey: String, val halKey: String, val layers: FilmProfile?)

    /** With [layers] the targets hold the exposures of that film's layers, not light, and depend on the film. */
    private fun glowState(p: Params, layers: FilmProfile?): GlowState {
        val cam = LookMaths.cameraGain(p)
        val radius = LookMaths.clamp(p.halationRadius.toDouble(), 0.25, 4.0)
        var downKey = if (rgba8) "${p.vignette}" else "${cam[0]},${cam[1]},${cam[2]},${p.vignette}"
        if (layers != null) downKey += ",${layers.name}"
        return GlowState(cam, radius, downKey, "$downKey,$radius", layers)
    }

    /**
     * The film whose layers' exposures the glow targets hold. A blur of exposures is exact, the exposure of a blurred colour
     * is not. But thumbnails share one pyramid between films, and 8-bit targets hold light: null there, and the develop pass
     * exposes what it reads.
     */
    private fun layersOf(own: Measured?, forThumb: Boolean): FilmProfile? = if (own == null || forThumb || rgba8) null else own.set.film

    private fun hasGlow(p: Params) = p.bloom > 0 || p.halation > 0

    /**
     * Brings halation and bloom up to date for a parameter set and returns the pyramid that holds
     * them (updateGlow in engine.js): screen, export and histogram share one, thumbnails get their
     * own when their glow differs, so that neither makes the other rebuild.
     */
    private fun updateGlow(src: GlSource, p: Params, own: Measured?, forThumb: Boolean = false): Pyramid {
        if (own != null) tables()                            // before the caller binds his target
        val main = src.pyramid!!
        if (!hasGlow(p)) return main                         // nothing will be read from it
        val state = glowState(p, layersOf(own, forThumb))
        // a main pyramid that holds nothing yet may as well be filled for the thumbnail
        if (forThumb && main.downKey != "" && (main.downKey != state.downKey || main.halKey != state.halKey)) {
            val own = src.thumbPyramid ?: allocPyramid(main.w, main.h).also { src.thumbPyramid = it }
            fillPyramid(src, own, p, state)
            return own
        }
        fillPyramid(src, main, p, state)
        return main
    }

    /** Renders what is out of date in one pyramid (fillPyramid in engine.js). */
    private fun fillPyramid(src: GlSource, py: Pyramid, p: Params, state: GlowState) {
        val cam = state.cam
        val radius = state.radius
        val downKey = state.downKey
        val halKey = state.halKey
        if (downKey == py.downKey && halKey == py.halKey) return

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindVertexArray(vao)
        setGlowRange(src)
        if (downKey != py.downKey) {
            // what the film sees, small
            var pr = if (state.layers != null) tables().pSource!! else pSource
            GLES30.glUseProgram(pr.id)
            if (state.layers != null) bindTable(4, state.layers.exposure)
            val d0 = py.down[0]!!
            drawInto(d0)
            bindTexture(0, src.texBase)
            bindTexture(1, if (src.texEmis != 0) src.texEmis else texBlack)
            setSceneUniforms(pr, src, cam, p.vignette.toDouble())
            GLES30.glUniform2f(pr.loc("uInvSize"), (1.0 / d0.w).toFloat(), (1.0 / d0.h).toFloat())
            GLES30.glUniform1f(pr.loc("uAreaLod"), max(0.0, ln(src.baseEdge / LookMaths.AREA_TEXELS) / ln(2.0)).toFloat())
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

            // repeated halving
            pr = pDown
            GLES30.glUseProgram(pr.id)
            for (k in 1 until LookMaths.GLOW_LEVELS) {
                val dst = py.down[k]!!
                val from = py.down[k - 1]!!
                drawInto(dst)
                bindTexture(0, from.tex)
                GLES30.glUniform2f(pr.loc("uTexel"), (1.0 / from.w).toFloat(), (1.0 / from.h).toFloat())
                GLES30.glUniform2f(pr.loc("uInvSize"), (1.0 / dst.w).toFloat(), (1.0 / dst.h).toFloat())
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            }
            accumulate(py, py.bloom, LookMaths.BLOOM_WEIGHTS, 1)
            py.downKey = downKey
        }
        accumulate(py, py.hal, LookMaths.halationWeights(radius), 0)
        py.halKey = halKey
    }

    // --- develop -----------------------------------------------------------------------------

    private fun columns(m: DoubleArray): FloatArray = floatArrayOf(
        m[0].toFloat(), m[3].toFloat(), m[6].toFloat(),
        m[1].toFloat(), m[4].toFloat(), m[7].toFloat(),
        m[2].toFloat(), m[5].toFloat(), m[8].toFloat(),
    )

    private fun uniform3(p: Program, name: String, v: DoubleArray) =
        GLES30.glUniform3f(p.loc(name), v[0].toFloat(), v[1].toFloat(), v[2].toFloat())

    /** Draws the developed picture into the framebuffer and viewport that are bound now; [py] is from updateGlow(). */
    private fun develop(src: GlSource, py: Pyramid, job: Job, forThumb: Boolean = false) {
        val pr = if (job.own != null) tables().pDevelop else pDevelop
        setGlowRange(src)      // per source here: the screen's picture and an export's own may differ
        GLES30.glUseProgram(pr.id)
        GLES30.glBindVertexArray(vao)
        setPicture(pr, src, py, job)
        if (job.own != null) setProfile(pr, job, job.own, forThumb) else setLookByHand(pr, job)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** What both programs share: the picture, the camera, the glow targets, grain, display. */
    private fun setPicture(pr: Program, src: GlSource, py: Pyramid, job: Job) {
        val p = job.p
        bindTexture(0, src.texBase)
        bindTexture(1, if (src.texEmis != 0) src.texEmis else texBlack)
        bindTexture(2, py.hal[0]!!.tex)
        bindTexture(3, py.bloom[1]!!.tex)

        setSceneUniforms(pr, src, LookMaths.cameraGain(p), p.vignette.toDouble())
        GLES30.glUniform4f(pr.loc("uUv"), job.uv[0].toFloat(), job.uv[1].toFloat(), job.uv[2].toFloat(), job.uv[3].toFloat())
        GLES30.glUniform2f(pr.loc("uCell"), job.cellX.toFloat(), job.cellY.toFloat())
        GLES30.glUniform2f(pr.loc("uGlowSize"), py.hal[0]!!.w.toFloat(), py.hal[0]!!.h.toFloat())

        val g = LookMaths.grainSettings(job.film, p, job.pxPerWidth)
        val long = max(src.width, src.height).toDouble()
        GLES30.glUniform4f(pr.loc("uGrain"), g.cells.toFloat(), g.rms.toFloat(), g.chroma.toFloat(), g.norm.toFloat())
        GLES30.glUniform2f(pr.loc("uGrainAxis"), (src.width / long).toFloat(), (src.height / long).toFloat())

        GLES30.glUniform1f(pr.loc("uOriginal"), LookMaths.clamp(job.original, 0.0, 1.0).toFloat())
        GLES30.glUniform1f(pr.loc("uDither"), if (job.dither && dither) 1f / 255f else 0f)
        GLES30.glUniform2f(pr.loc("uPixelOffset"), job.pixelOffsetX.toFloat(), job.pixelOffsetY.toFloat())
    }

    /** Film and print from the curves of the catalogue. */
    private fun setLookByHand(pr: Program, job: Job) {
        val p = job.p
        val d = LookMaths.deriveLook(job.film, job.paper, p)

        val bloomMix = LookMaths.clamp(0.35 * p.bloom, 0.0, 1.0)
        val halGain = 0.15 * max(0.0, p.halation.toDouble()).pow(1.5)
        val tint = job.film.look.halationTint
        GLES30.glUniform2f(pr.loc("uGlow"), bloomMix.toFloat(), halGain.toFloat())
        uniform3(pr, "uHalTint", tint)
        GLES30.glUniform3f(
            pr.loc("uHalNorm"), (1 / (1 + halGain * tint[0])).toFloat(),
            (1 / (1 + halGain * tint[1])).toFloat(), (1 / (1 + halGain * tint[2])).toFloat(),
        )

        GLES30.glUniformMatrix3fv(pr.loc("uSens"), 1, false, columns(d.sens), 0)
        uniform3(pr, "uLeOffset", d.leOffset)
        uniform3(pr, "uGamma", d.gamma)
        uniform3(pr, "uToe", d.toe)
        uniform3(pr, "uRange", d.range)
        GLES30.glUniform2f(pr.loc("uFilmK"), d.toeK.toFloat(), d.shoulderK.toFloat())

        GLES30.glUniform1f(pr.loc("uSat"), d.sat.toFloat())
        GLES30.glUniformMatrix3fv(pr.loc("uCouple"), 1, false, columns(d.matrix ?: IDENTITY), 0)

        GLES30.glUniform1i(pr.loc("uType"), if (d.slide) 1 else 0)
        if (d.slide) {
            GLES30.glUniform1f(pr.loc("uSlideGain"), d.slideGain.toFloat())
        } else {
            uniform3(pr, "uPrintLight", d.printLight)
            GLES30.glUniform4f(
                pr.loc("uPaper"), d.paperGamma.toFloat(), d.paperRange.toFloat(),
                d.paperToeK.toFloat(), d.paperShoulderK.toFloat(),
            )
            GLES30.glUniform2f(pr.loc("uBlack"), d.blackOffset.toFloat(), d.blackScale.toFloat())
            uniform3(pr, "uPaperTone", d.paperTone)
            uniform3(pr, "uPaperBase", d.paperBase)
        }
    }

    /** Film and print from a measured profile: its tables and the numbers beside them. */
    private fun setProfile(pr: Program, job: Job, own: Measured, forThumb: Boolean) {
        val p = job.p
        val set = own.set
        val u = set.uniforms(p.grade, p.print)

        bindTable(4, set.exposure)
        bindTable(5, set.strip.table)
        // a slide has no paper, but no sampler may point at nothing
        bindTable(6, set.print ?: set.view)
        bindTable(7, set.paper ?: set.strip.table)
        bindTable(8, set.view)
        bindTable(9, set.chroma, GLES30.GL_REPEAT)
        if (p.grain > 0 && job.pxPerWidth > 0) bindNoise(10, own) else bindTexture(10, texBlack)

        GLES30.glUniform1f(pr.loc("uBloom"), LookMaths.clamp(0.35 * p.bloom, 0.0, 1.0).toFloat())
        uniform3(pr, "uHal", own.halation(LookMaths.clamp(p.halation.toDouble(), 0.0, 1.0).toFloat(), job.film.defaults.halation))
        GLES30.glUniform1i(pr.loc("uGlowRgb"), if (layersOf(own, forThumb) == null) 1 else 0)

        GLES30.glUniform1i(pr.loc("uSlide"), if (u.slide) 1 else 0)
        uniform3(pr, "uFilmOff", u.filmOff)
        uniform3(pr, "uSilver", u.silver)
        // by rows, a row to the layer that holds back: laid down as columns it is what the shader multiplies by
        GLES30.glUniformMatrix3fv(pr.loc("uCouplers"), 1, false, FloatArray(9) { u.couplers[it].toFloat() }, 0)
        uniform3(pr, "uReach", if (set.print != null) SpectralTables.printTop(set.film) else ONES)
        uniform3(pr, "uGrey", u.grey)
        uniform3(pr, "uOff", DoubleArray(3) { u.off[it] - u.grey[it] })
        uniform3(pr, "uDmax", u.dmax)
        GLES30.glUniform4f(pr.loc("uPrint"), u.grade.toFloat(), u.spread.toFloat(), (LookMaths.STOP * u.print).toFloat(), u.lamp.toFloat())
        GLES30.glUniformMatrix3fv(pr.loc("uView"), 1, false, columns(u.view), 0)
        GLES30.glUniform2f(pr.loc("uFinish"), u.finishScale.toFloat(), u.finishShift.toFloat())
    }

    private fun bindNoise(unit: Int, own: Measured) {
        val t = tables()
        if (t.noise != 0) return bindTexture(unit, t.noise)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        t.noise = tableTexture(Noise.SIZE, Noise.SIZE, 1, 4, null, own.noise, GLES30.GL_REPEAT, GLES30.GL_REPEAT)
    }

    /**
     * THE render function, for the screen and for the tiles of an export alike: draws the part of
     * the picture that falls into a target.
     *
     *   fbo, targetW, targetH   the target (0: the window surface) and its size in pixels
     *   rect                    [x, y, w, h]: where the whole picture lies in the target, in target
     *                           pixels, y down from the target's top row; w and h are the scale
     *                           (output pixels the picture spans), and may exceed the target
     *   flipY                   true for the window, whose rows GL counts from the bottom; false
     *                           for an off-screen target that is read back top row first
     *   background              cleared first when given (the screen); null leaves the target alone
     *   original                share of the untouched original (LookMaths.originalShare)
     *   own                     the tables of the film's measured profile, if it is drawn by one
     *   pixelOffset             where the target lies in a larger picture, for the dither
     */
    fun render(
        src: GlSource?, film: Film, paper: Paper?, p: Params,
        fbo: Int, targetW: Int, targetH: Int,
        rect: DoubleArray, flipY: Boolean, background: FloatArray?, original: Double, own: Measured?,
        pixelOffsetX: Int = 0, pixelOffsetY: Int = 0, dither: Boolean = true,
    ) {
        val pyramid = if (src != null && src.uploaded) updateGlow(src, p, own) else null
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, targetW, targetH)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        if (background != null) {
            GLES30.glClearColor(background[0], background[1], background[2], 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        if (src == null || pyramid == null) return

        // only the pixels the image covers are shaded
        val x0 = LookMaths.clamp(rect[0], 0.0, targetW.toDouble()).toInt()
        val x1 = LookMaths.clamp(LookMaths.jsRound(rect[0] + rect[2]), 0.0, targetW.toDouble()).toInt()
        val y0 = LookMaths.clamp(rect[1], 0.0, targetH.toDouble()).toInt()
        val y1 = LookMaths.clamp(LookMaths.jsRound(rect[1] + rect[3]), 0.0, targetH.toDouble()).toInt()
        if (x1 <= x0 || y1 <= y0) return
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        val uv: DoubleArray
        if (flipY) {
            // gl_FragCoord counts from the bottom of the window, image rows from the top
            GLES30.glScissor(x0, targetH - y1, x1 - x0, y1 - y0)
            uv = doubleArrayOf(1 / rect[2], -1 / rect[3], -rect[0] / rect[2], (targetH - rect[1]) / rect[3])
        } else {
            GLES30.glScissor(x0, y0, x1 - x0, y1 - y0)
            uv = doubleArrayOf(1 / rect[2], 1 / rect[3], -rect[0] / rect[2], -rect[1] / rect[3])
        }
        develop(src, pyramid, Job(film, paper, p, own, uv, max(rect[2], rect[3]), original, pixelOffsetX, pixelOffsetY, dither = dither))
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    /** The target the screen is drawn into while its render scale is below 1, w x h pixels. */
    fun reducedTarget(w: Int, h: Int): Target {
        reduced?.let { if (it.w == w && it.h == h) return it }
        dropReduced()
        return makeTarget(w, h, GLES30.GL_RGBA8).also { reduced = it }
    }

    fun dropReduced() {
        freeTarget(reduced)
        reduced = null
    }

    /** Stretches the reduced target over the window. */
    fun stretchToWindow(from: Target, w: Int, h: Int) {
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, from.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(0, 0, from.w, from.h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    // --- thumbnails --------------------------------------------------------------------------

    /** What one thumbnail shows: a complete look and parameter set, grain off already (thumbJob in engine.js); [own] as in [Job]. */
    class ThumbJob(val film: Film, val paper: Paper?, val p: Params, val own: Measured? = null) {
        fun with(own: Measured?) = ThumbJob(film, paper, p, own)
    }

    /** The scratch target when the sheet fits in it, else a larger one that is kept; null when the GPU has no room. */
    private fun sheetTarget(w: Int, h: Int): Target? {
        val s = scratchTarget()
        if (w <= s.w && h <= s.h) return s
        sheet?.let { if (it.w >= w && it.h >= h) return it }
        val sw = max(w, sheet?.w ?: 0)
        val sh = max(h, sheet?.h ?: 0)
        freeTarget(sheet)
        sheet = null
        clearErrors()
        val made = makeTarget(sw, sh, GLES30.GL_RGBA8)
        val ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE &&
            GLES30.glGetError() == GLES30.GL_NO_ERROR
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!ok) { freeTarget(made); clearErrors(); return null }
        sheet = made
        return made
    }

    /**
     * Thumbnails of the centre crop, each size x size, drawn side by side on one sheet and read back
     * together (drawThumbs in engine.js). Each is the same as when it is drawn alone: the shader
     * counts from the corner of its own cell, and the cells start on even pixels, which keeps the
     * 2 x 2 blocks a GPU picks the mip level from where they are.
     */
    fun drawThumbs(src: GlSource, list: List<ThumbJob>, size: Int): List<Bitmap> {
        if (list.isEmpty()) return emptyList()
        val layout = Tiles.sheet(list.size, size, scratchEdge(), min(LookMaths.SHEET_LIMIT, maxTexture))
        val step = layout.step
        var cols = layout.cols
        var rows = layout.rows
        val target = sheetTarget((cols - 1) * step + size, (rows - 1) * step + size) ?: scratchTarget().also {
            cols = max(1, it.w / step)
            rows = cols
        }
        val side = min(src.width, src.height).toDouble()
        val su = side / src.width
        val sv = side / src.height
        val uv = doubleArrayOf(su / size, sv / size, 0.5 - su / 2, 0.5 - sv / 2)
        val keys = list.map { if (hasGlow(it.p)) glowState(it.p, null).halKey else "" }
        val out = ArrayList<Bitmap>(list.size)
        val cell = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder())
        clearErrors()
        for (first in list.indices step cols * rows) {
            val count = min(cols * rows, list.size - first)
            val w = (min(count, cols) - 1) * step + size
            val h = ((count + cols - 1) / cols - 1) * step + size
            // the same glow one after the other: a pyramid is rebuilt once for each kind of glow
            for (n in (0 until count).sortedBy { keys[first + it] }) {
                val job = list[first + n]
                val x = n % cols * step
                val y = n / cols * step
                val pyramid = updateGlow(src, job.p, job.own, forThumb = true)       // may draw into the pyramid: the sheet is bound after it
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
                GLES30.glViewport(x, y, size, size)
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                GLES30.glScissor(x, y, size, size)
                develop(src, pyramid, Job(job.film, job.paper, job.p, job.own, uv, 0.0, 0.0, cellX = x, cellY = y), forThumb = true)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            val pixels = readTarget(target, w, h)
            for (i in 0 until count) {
                val x = i % cols * step
                val y = i / cols * step
                cell.clear()
                for (row in 0 until size) {
                    val from = ((y + row) * w + x) * 4
                    pixels.limit(from + size * 4).position(from)
                    cell.put(pixels)
                }
                cell.position(0)
                out.add(Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(cell) })
            }
        }
        return out
    }

    // --- small pictures of other photos ------------------------------------------------------

    /** Glow targets for them, by size: photos come in few proportions, and making the targets takes longer than filling them. */
    private val smallPyramids = ArrayList<Pyramid>()

    private fun smallPyramid(w: Int, h: Int): Pyramid {
        val size = LookMaths.pyramidSize(w, h)
        val at = smallPyramids.indexOfFirst { it.w == size[0] && it.h == size[1] }
        val py = if (at >= 0) smallPyramids.removeAt(at) else allocPyramid(size[0], size[1])
        smallPyramids.add(0, py)
        while (smallPyramids.size > SMALL_KINDS) freePyramid(smallPyramids.removeAt(smallPyramids.size - 1))
        py.downKey = ""                                       // it holds the light of another photo
        py.halKey = ""
        return py
    }

    /** [bitmap] whole through a look, its long edge at most [edge] px. It is uploaded for this one picture; the screen's source is not touched. */
    fun drawSmall(bitmap: Bitmap, film: Film, paper: Paper?, p: Params, own: Measured?, original: Double, edge: Int): Bitmap {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) throw FilmEngineException("the picture holds no pixels")
        val src = GlSource(Source(bitmap))
        try {
            upload(src, maxTexture, smallPyramid(src.width, src.height))
            val size = Tiles.exportSize(src.width, src.height, edge, src.heldEdge)
            val w = size[0]
            val h = size[1]
            val pixels = renderTile(src, film, paper, p, own, original, doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble()), Tiles.Tile(0, 0, w, h))
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(pixels) }
        } finally {
            src.pyramid = null                                // it stays for the next one
            free(src)
        }
    }

    // --- export ------------------------------------------------------------------------------

    fun scratchEdge(): Int = min(LookMaths.SCRATCH_SIZE, maxTexture)

    private fun scratchTarget(): Target {
        scratch?.let { return it }
        val edge = scratchEdge()
        return makeTarget(edge, edge, GLES30.GL_RGBA8).also { scratch = it }
    }

    /**
     * One tile of an output in which the whole picture lies at [rect] (x, y, w, h, in output
     * pixels), rendered into the scratch target and read back, top row first, RGBA. For an export
     * the picture is the output; for a piece of the screen it may lie anywhere, and [background] is
     * what surrounds it. The returned buffer is reused by the next call.
     */
    fun renderTile(
        src: GlSource, film: Film, paper: Paper?, p: Params, own: Measured?, original: Double,
        rect: DoubleArray, tile: Tiles.Tile, background: FloatArray? = null, dither: Boolean = true,
    ): ByteBuffer {
        val t = scratchTarget()
        require(tile.w <= t.w && tile.h <= t.h) { "a tile larger than the scratch target" }
        render(
            src, film, paper, p, t.fbo, tile.w, tile.h,
            doubleArrayOf(rect[0] - tile.x, rect[1] - tile.y, rect[2], rect[3]),
            flipY = false, background = background, original = original, own = own,
            pixelOffsetX = tile.x, pixelOffsetY = tile.y, dither = dither,
        )
        return readTarget(t, tile.w, tile.h)
    }

    /** Reads w x h pixels from a target's first row on. The returned buffer is reused by the next call. */
    private fun readTarget(t: Target, w: Int, h: Int): ByteBuffer {
        val need = t.w * t.h * 4
        val buf = readBuffer?.takeIf { it.capacity() >= need }
            ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { readBuffer = it }
        buf.clear()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val code = GLES30.glGetError()
        if (code != GLES30.GL_NO_ERROR) throw FilmEngineException("OpenGL error 0x${code.toString(16)} while pixels were rendered and read back")
        buf.position(0)
        buf.limit(w * h * 4)
        return buf
    }

    /** Frees every GL object of the renderer itself (sources are freed by their owner). */
    fun destroy() {
        if (!built) return
        built = false
        freeTarget(scratch)
        freeTarget(sheet)
        freeTarget(reduced)
        smallPyramids.forEach(::freePyramid)
        smallPyramids.clear()
        scratch = null
        sheet = null
        reduced = null
        deleteTexture(texBlack)
        tables?.let { t -> t.textures.values.forEach(::deleteTexture); deleteTexture(t.noise) }
        for (p in listOfNotNull(pSource, pDown, pUp, pDevelop, pMip, tables?.pSource, tables?.pDevelop)) GLES30.glDeleteProgram(p.id)
        tables = null
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
    }

    /** After a context loss: the names mean nothing any more. */
    fun forgetAll() {
        built = false
        liveTextures = 0
        tables = null
        smallPyramids.clear()
        scratch = null
        sheet = null
        reduced = null
    }

    private companion object {
        /** Proportions of small pictures whose glow targets are kept: about 5 MB each. */
        const val SMALL_KINDS = 4
        val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val ONES = doubleArrayOf(1.0, 1.0, 1.0)
    }
}
