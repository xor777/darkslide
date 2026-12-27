package app.darkslide

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The light a texture returns for each of the 256 codes of sRGB on this GPU. One may decode them coarsely: steps of 1/4095
 * have been seen, with code 1 a fifth too dark. Photos do not suffer from that, a check of colours against numbers does: it
 * has to reckon with the light that really arrives. In a context of its own, on a thread that has none.
 */
internal fun decodedLight(): FloatArray {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
    val configs = arrayOfNulls<EGLConfig>(1)
    val wanted = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
    check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "no configuration for OpenGL ES 3" }
    val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
    val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
    check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "no context" }
    try {
        val head = "#version 300 es\nprecision highp float;\nprecision highp int;\n"
        val program = GLES30.glCreateProgram()
        for ((kind, text) in listOf(
            GLES30.GL_VERTEX_SHADER to "void main() { vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)); gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0); }",
            GLES30.GL_FRAGMENT_SHADER to "uniform highp sampler2D t; out highp uvec4 o; void main() { o = uvec4(floatBitsToUint(texelFetch(t, ivec2(gl_FragCoord.xy), 0))); }",
        )) {
            val s = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(s, head + text)
            GLES30.glCompileShader(s)
            GLES30.glAttachShader(program, s)
        }
        GLES30.glLinkProgram(program)
        GLES30.glUseProgram(program)
        val names = IntArray(2)
        GLES30.glGenTextures(2, names, 0)
        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, names[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA32UI, 256, 1)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, names[0], 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, names[1])
        val codes = ByteBuffer.allocateDirect(1024)
        for (i in 0 until 256) for (c in 0 until 4) codes.put((if (c < 3) i else 255).toByte())
        codes.position(0)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_SRGB8_ALPHA8, 256, 1)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 256, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, codes)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glViewport(0, 0, 256, 1)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        val bits = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, 256, 1, GLES30.GL_RGBA_INTEGER, GLES30.GL_UNSIGNED_INT, bits)
        val light = FloatArray(256) { bits.getFloat(it * 16) }
        val error = GLES30.glGetError()
        check(error == 0 && light[255] > 0.99f) { "the decoding of sRGB could not be measured: 0x${error.toString(16)}, white ${light[255]}" }
        return light
    } finally {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}
