package app.darkslide.film

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        /** The brightness layer of the base picture, when it has one, and its numbers. */
        var texGain = 0
        var gain: GainFacts? = null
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

    private lateinit var pSource: Program
    private lateinit var pDown: Program
    private lateinit var pUp: Program
    private lateinit var pDevelop: Program
    private var pMip: Program? = null
    private lateinit var pBright: Program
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

    private fun genTexture(): Int { val a = IntArray(1); GLES30.glGenTextures(1, a, 0); return a[0] }
    private fun genFramebuffer(): Int { val a = IntArray(1); GLES30.glGenFramebuffers(1, a, 0); return a[0] }
    private fun deleteTexture(t: Int) { if (t != 0) GLES30.glDeleteTextures(1, intArrayOf(t), 0) }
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

    private fun bindTexture(unit: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
    }

    private fun drawInto(target: Target) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.w, target.h)
    }

    /** Creates every GL object. Runs at start-up and again after a context loss. */
    fun build(forceRgba8: Boolean = false, forceRenderMips: Boolean = false) {
        forgetAll()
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
        // the last pass of a window with headroom; it runs in a context of its own, so it takes no vertex array
        val bare = compileShader(GLES30.GL_VERTEX_SHADER, VS_BARE)
        pBright = makeProgram(bare, shaders["GLSL_HEAD"] + FS_BRIGHT, mapOf("uFrame" to 0, "uGain" to 1))
        GLES30.glDeleteShader(bare)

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
            if (pyramid == null) gainTexture(src)              // the screen's picture alone: an export's layer goes into its file
            val code = GLES30.glGetError()
            if (code != GLES30.GL_NO_ERROR) throw FilmEngineException("OpenGL error 0x${code.toString(16)} while the picture was uploaded")
        } catch (e: Throwable) {
            if (pyramid != null) src.pyramid = null           // the caller's own
            free(src)
            throw if (e is FilmEngineException) e else FilmEngineException("the picture could not be uploaded: ${e.message}", e)
        }
    }

    /**
     * The brightness layer of the picture as a texture of raw values: red alone for a layer of one channel. A picture without
     * one, or whose layer cannot be read, is an ordinary picture.
     */
    private fun gainTexture(src: GlSource) {
        val base = src.def.base
        val map = if (!base.isRecycled && base.hasGainmap()) base.gainmap else null
        var c = map?.gainmapContents ?: return
        var tex = 0
        try {
            if (c.isRecycled || c.width <= 0 || c.height <= 0) return
            val one = c.config == Bitmap.Config.ALPHA_8
            if (!one && c.config != Bitmap.Config.ARGB_8888) c = c.copy(Bitmap.Config.ARGB_8888, false) ?: return
            tex = genTexture()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            val buf = ByteBuffer.allocateDirect(c.rowBytes * c.height).order(ByteOrder.nativeOrder())
            c.copyPixelsToBuffer(buf)
            buf.position(0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, c.rowBytes / if (one) 1 else 4)
            if (one) {
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, c.width, c.height, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
            } else {
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, c.width, c.height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            }
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            setFilter(GLES30.GL_LINEAR, GLES30.GL_LINEAR)
            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) throw FilmEngineException("OpenGL did not take the layer")
            src.texGain = tex
            src.gain = GainFacts.of(map, one)
        } catch (e: Throwable) {
            android.util.Log.w("FilmEngine", "the brightness layer of the picture was left out: ${e.message}")
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            deleteTexture(tex)
            clearErrors()
        } finally {
            if (c !== map.gainmapContents) c.recycle()
        }
    }

    /** Deletes a source's textures and pyramid. */
    fun free(src: GlSource) {
        deleteTexture(src.texBase)
        deleteTexture(src.texEmis)
        deleteTexture(src.texGain)
        freePyramid(src.pyramid)
        freePyramid(src.thumbPyramid)
        forget(src)
    }

    /** After a context loss the GL names mean nothing: forget them without deleting. */
    fun forget(src: GlSource) {
        src.texBase = 0
        src.texEmis = 0
        src.texGain = 0
        src.gain = null
        src.baseEdge = 0
        src.pyramid = null
        src.thumbPyramid = null
    }

    // --- glow --------------------------------------------------------------------------------

    private fun setGlowRange(src: GlSource) {
        if (!rgba8) return
        val range = LookMaths.glowRange(src.s).toFloat()
        for (p in arrayOf(pSource, pDown, pUp, pDevelop)) {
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
    private class GlowState(val cam: DoubleArray, val radius: Double, val downKey: String, val halKey: String)

    private fun glowState(p: Params): GlowState {
        val cam = LookMaths.cameraGain(p)
        val radius = LookMaths.clamp(p.halationRadius.toDouble(), 0.25, 4.0)
        val downKey = if (rgba8) "${p.vignette}" else "${cam[0]},${cam[1]},${cam[2]},${p.vignette}"
        return GlowState(cam, radius, downKey, "$downKey,$radius")
    }

    private fun hasGlow(p: Params) = p.bloom > 0 || p.halation > 0

    /**
     * Brings halation and bloom up to date for a parameter set and returns the pyramid that holds
     * them (updateGlow in engine.js): screen, export and histogram share one, thumbnails get their
     * own when their glow differs, so that neither makes the other rebuild.
     */
    private fun updateGlow(src: GlSource, p: Params, forThumb: Boolean = false): Pyramid {
        val main = src.pyramid!!
        if (!hasGlow(p)) return main                         // nothing will be read from it
        val state = glowState(p)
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
            var pr = pSource
            GLES30.glUseProgram(pr.id)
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

    /** Draws the developed picture into the framebuffer and viewport that are bound now. */
    private fun develop(src: GlSource, py: Pyramid, job: Job) {
        val pr = pDevelop
        val p = job.p
        val film = job.film
        val d = LookMaths.deriveLook(film, job.paper, p)

        setGlowRange(src)      // per source here: the screen's picture and an export's own may differ
        GLES30.glUseProgram(pr.id)
        GLES30.glBindVertexArray(vao)
        bindTexture(0, src.texBase)
        bindTexture(1, if (src.texEmis != 0) src.texEmis else texBlack)
        bindTexture(2, py.hal[0]!!.tex)
        bindTexture(3, py.bloom[1]!!.tex)

        setSceneUniforms(pr, src, LookMaths.cameraGain(p), p.vignette.toDouble())
        GLES30.glUniform4f(pr.loc("uUv"), job.uv[0].toFloat(), job.uv[1].toFloat(), job.uv[2].toFloat(), job.uv[3].toFloat())
        GLES30.glUniform2f(pr.loc("uCell"), job.cellX.toFloat(), job.cellY.toFloat())

        val bloomMix = LookMaths.clamp(0.35 * p.bloom, 0.0, 1.0)
        val halGain = 0.15 * max(0.0, p.halation.toDouble()).pow(1.5)
        val tint = film.look.halationTint
        GLES30.glUniform2f(pr.loc("uGlow"), bloomMix.toFloat(), halGain.toFloat())
        GLES30.glUniform2f(pr.loc("uGlowSize"), py.hal[0]!!.w.toFloat(), py.hal[0]!!.h.toFloat())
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

        val g = LookMaths.grainSettings(film, p, job.pxPerWidth)
        val long = max(src.width, src.height).toDouble()
        GLES30.glUniform4f(pr.loc("uGrain"), g.cells.toFloat(), g.rms.toFloat(), g.chroma.toFloat(), g.norm.toFloat())
        GLES30.glUniform2f(pr.loc("uGrainAxis"), (src.width / long).toFloat(), (src.height / long).toFloat())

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

        GLES30.glUniform1f(pr.loc("uOriginal"), LookMaths.clamp(job.original, 0.0, 1.0).toFloat())
        GLES30.glUniform1f(pr.loc("uDither"), if (job.dither) 1f / 255f else 0f)
        GLES30.glUniform2f(pr.loc("uPixelOffset"), job.pixelOffsetX.toFloat(), job.pixelOffsetY.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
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
     *   pixelOffset             where the target lies in a larger picture, for the dither
     */
    fun render(
        src: GlSource?, film: Film, paper: Paper?, p: Params,
        fbo: Int, targetW: Int, targetH: Int,
        rect: DoubleArray, flipY: Boolean, background: FloatArray?, original: Double,
        pixelOffsetX: Int = 0, pixelOffsetY: Int = 0, dither: Boolean = true,
    ) {
        val pyramid = if (src != null && src.uploaded) updateGlow(src, p) else null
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
        develop(src, pyramid, Job(film, paper, p, uv, max(rect[2], rect[3]), original, pixelOffsetX, pixelOffsetY, dither = dither))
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

    /**
     * The last pass of a window with headroom, in the window's own context: the developed frame [from], stretched over the
     * w x h of the window, under the brightness layer of [src] at the weight [weight]. [rect] is where the whole picture lies
     * in the window, as render() takes it; outside it the frame goes through as it is. The window is written for a screen
     * that gives [ratio] of headroom: its 1 is that much above white, and white stands at 1 / ratio of linear light.
     * [wide]: the window's primaries are those of Display P3. [grey]: the film is black-and-white, and a layer in colour
     * would tint its highlights: its channels gain alike, by their share in the brightness, as in a saved file.
     */
    fun present(from: Target, w: Int, h: Int, src: GlSource, rect: DoubleArray, weight: Float, ratio: Float, wide: Boolean, grey: Boolean) {
        val f = src.gain ?: return
        val p = pBright
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glUseProgram(p.id)
        bindTexture(0, from.tex)
        bindTexture(1, src.texGain)
        GLES30.glUniform2f(p.loc("uFrameUv"), 1f / w, 1f / h)
        // the same pixels render() shades, counted from the bottom of the window as gl_FragCoord counts them
        val x0 = LookMaths.clamp(rect[0], 0.0, w.toDouble()).toInt()
        val x1 = LookMaths.clamp(LookMaths.jsRound(rect[0] + rect[2]), 0.0, w.toDouble()).toInt()
        val y0 = LookMaths.clamp(rect[1], 0.0, h.toDouble()).toInt()
        val y1 = LookMaths.clamp(LookMaths.jsRound(rect[1] + rect[3]), 0.0, h.toDouble()).toInt()
        GLES30.glUniform4f(p.loc("uInside"), x0.toFloat(), (h - y1).toFloat(), x1.toFloat(), (h - y0).toFloat())
        GLES30.glUniform4f(
            p.loc("uUv"), (1 / rect[2]).toFloat(), (-1 / rect[3]).toFloat(), (-rect[0] / rect[2]).toFloat(), ((h - rect[1]) / rect[3]).toFloat(),
        )
        GLES30.glUniform3f(p.loc("uLogMin"), f.logMin[0], f.logMin[1], f.logMin[2])
        GLES30.glUniform3f(p.loc("uLogMax"), f.logMax[0], f.logMax[1], f.logMax[2])
        GLES30.glUniform3f(p.loc("uInvGamma"), f.invGamma[0], f.invGamma[1], f.invGamma[2])
        GLES30.glUniform3f(p.loc("uEpsSdr"), f.epsSdr[0], f.epsSdr[1], f.epsSdr[2])
        GLES30.glUniform3f(p.loc("uEpsHdr"), f.epsHdr[0], f.epsHdr[1], f.epsHdr[2])
        GLES30.glUniform1f(p.loc("uWeight"), weight)
        GLES30.glUniform1i(p.loc("uOne"), if (f.one) 1 else 0)
        GLES30.glUniform1f(p.loc("uScale"), 1f / max(1f, ratio))
        GLES30.glUniform1i(p.loc("uWide"), if (wide) 1 else 0)
        GLES30.glUniform1i(p.loc("uGrey"), if (grey && !f.one) 1 else 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        bindTexture(1, 0)
        bindTexture(0, 0)
    }

    // --- thumbnails --------------------------------------------------------------------------

    /** What one thumbnail shows: a complete look and parameter set, grain off already (thumbJob in engine.js). */
    class ThumbJob(val film: Film, val paper: Paper?, val p: Params)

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
        val keys = list.map { if (hasGlow(it.p)) glowState(it.p).halKey else "" }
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
                val pyramid = updateGlow(src, job.p, forThumb = true)       // may draw into the pyramid: the sheet is bound after it
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
                GLES30.glViewport(x, y, size, size)
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                GLES30.glScissor(x, y, size, size)
                develop(src, pyramid, Job(job.film, job.paper, job.p, uv, 0.0, 0.0, cellX = x, cellY = y))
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
    fun drawSmall(bitmap: Bitmap, film: Film, paper: Paper?, p: Params, original: Double, edge: Int): Bitmap {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) throw FilmEngineException("the picture holds no pixels")
        val src = GlSource(Source(bitmap))
        try {
            upload(src, maxTexture, smallPyramid(src.width, src.height))
            val size = Tiles.exportSize(src.width, src.height, edge, src.heldEdge)
            val w = size[0]
            val h = size[1]
            val pixels = renderTile(src, film, paper, p, original, doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble()), Tiles.Tile(0, 0, w, h))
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
        src: GlSource, film: Film, paper: Paper?, p: Params, original: Double,
        rect: DoubleArray, tile: Tiles.Tile, background: FloatArray? = null, dither: Boolean = true,
    ): ByteBuffer {
        val t = scratchTarget()
        require(tile.w <= t.w && tile.h <= t.h) { "a tile larger than the scratch target" }
        render(
            src, film, paper, p, t.fbo, tile.w, tile.h,
            doubleArrayOf(rect[0] - tile.x, rect[1] - tile.y, rect[2], rect[3]),
            flipY = false, background = background, original = original,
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
        for (p in listOfNotNull(pSource, pDown, pUp, pDevelop, pMip, pBright)) GLES30.glDeleteProgram(p.id)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
    }

    /** After a context loss: the names mean nothing any more. */
    fun forgetAll() {
        built = false
        smallPyramids.clear()
        scratch = null
        sheet = null
        reduced = null
    }

    private companion object {
        /** Proportions of small pictures whose glow targets are kept: about 5 MB each. */
        const val SMALL_KINDS = 4
        val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

        /** One triangle over the viewport from the number of the vertex alone. */
        const val VS_BARE = """#version 300 es
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

        /**
         * The developed frame under the brightness layer of the photo (BrightMaths.apply is its twin). The frame is sRGB in 8
         * bits; the gain is applied in linear light; the window's 1 is the brightest the screen gives now, so everything
         * is divided by that headroom before it is encoded as sRGB again.
         */
        const val FS_BRIGHT = """
uniform sampler2D uFrame;
uniform sampler2D uGain;
uniform vec2 uFrameUv;
uniform vec4 uInside;
uniform vec4 uUv;
uniform vec3 uLogMin;
uniform vec3 uLogMax;
uniform vec3 uInvGamma;
uniform vec3 uEpsSdr;
uniform vec3 uEpsHdr;
uniform float uWeight;
uniform int uOne;
uniform float uScale;
uniform int uWide;
uniform int uGrey;
out vec4 fragColor;

// linear sRGB to linear Display P3
const mat3 WIDE = mat3(0.8224621, 0.0331941, 0.0170827, 0.1775380, 0.9668058, 0.0723974, 0.0, 0.0, 0.9105199);

vec3 toLinear(vec3 c) {
  return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 toSrgb(vec3 l) {
  vec3 a = max(l, vec3(0.0));
  return mix(a * 12.92, 1.055 * pow(a, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), a));
}
void main() {
  vec2 pos = gl_FragCoord.xy;
  vec3 c = texture(uFrame, pos * uFrameUv).rgb;
  bool inside = pos.x > uInside.x && pos.x < uInside.z && pos.y > uInside.y && pos.y < uInside.w;
  vec3 lin = toLinear(c);
  if (uWeight > 0.0 && inside) {
    vec4 t = texture(uGain, pos * uUv.xy + uUv.zw);
    vec3 g = uOne == 1 ? vec3(t.r) : t.rgb;
    vec3 boost = mix(uLogMin, uLogMax, pow(g, uInvGamma));
    if (uGrey == 1) boost = vec3(dot(boost, vec3(0.2126, 0.7152, 0.0722)));
    lin = (lin + uEpsSdr) * exp(boost * uWeight) - uEpsHdr;
  }
  lin *= uScale;
  if (uWide == 1) lin = WIDE * lin;
  fragColor = vec4(toSrgb(lin), 1.0);
}
"""
    }
}
