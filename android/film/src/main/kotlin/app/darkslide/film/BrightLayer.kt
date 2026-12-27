package app.darkslide.film

import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.hardware.SyncFence
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.view.Surface
import android.view.SurfaceControl
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A layer of the engine's own over its SurfaceView, for a picture brighter than the screen's white. The system gives headroom
 * to a layer that says how its pixels are written (setExtendedRangeBrightness), and the layer of a SurfaceView cannot be told
 * that; a child of it can. The last pass draws into [surface], a queue of buffers of this layer's own; show() hands the drawn
 * buffer to the system with the headroom it was written for. The SurfaceView under it keeps the ordinary picture.
 * Render thread; [retry] is called there when a buffer is free again after room() said there was none.
 */
internal class BrightLayer(parent: SurfaceControl, val w: Int, val h: Int, private val gl: Handler, private val retry: () -> Unit) {
    private val reader = ImageReader.newInstance(
        w, h, ImageFormat.PRIVATE, BUFFERS,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_COMPOSER_OVERLAY,
    )
    private val layer = SurfaceControl.Builder().setName("darkslide-bright").setParent(parent).setOpaque(true).build()
    /** Buffers the screen has not given back yet. */
    private val held = AtomicInteger(0)
    /** The screen says when a buffer may be drawn into again; that is waited for here, not on the render thread. */
    private val waiter = Executors.newSingleThreadExecutor { Thread(it, "film-bright").apply { isDaemon = true } }
    @Volatile private var gone = false
    @Volatile private var starved = false
    var shown = false; private set

    /**
     * Is there a buffer to draw the next frame into? When not, the frame is not drawn for this layer, and [retry] asks for
     * it again as soon as the screen gives one back.
     */
    fun room(): Boolean {
        if (held.get() < BUFFERS) return true
        starved = true
        if (held.get() < BUFFERS && starved) { starved = false; return true }     // one came back meanwhile
        return false
    }

    /** What the last pass draws into. */
    val surface: Surface get() = reader.surface

    /**
     * Puts the buffer just drawn on the screen: written for [ratio] of headroom, wishing for [wish]; [wide]: in the primaries
     * of Display P3. False when there was no buffer to show.
     */
    fun show(ratio: Float, wish: Float, wide: Boolean): Boolean {
        if (gone) return false
        val image = try { reader.acquireNextImage() } catch (e: IllegalStateException) { null } ?: return false
        val buffer = image.hardwareBuffer
        if (buffer == null) { image.close(); return false }
        held.incrementAndGet()
        val space = DataSpace.pack(if (wide) DataSpace.STANDARD_DCI_P3 else DataSpace.STANDARD_BT709, DataSpace.TRANSFER_SRGB, DataSpace.RANGE_EXTENDED)
        val fence = runCatching { image.fence }.getOrNull()
        SurfaceControl.Transaction().use { t ->
            t.setBuffer(layer, buffer, fence) { free ->
                // the screen has let go of the buffer: it goes back to the queue once nothing reads it any more
                runCatching { waiter.execute { back(image, buffer, free) } }.onFailure { back(image, buffer, null) }
            }
            t.setDataSpace(layer, space)
            t.setExtendedRangeBrightness(layer, ratio, wish)
            if (!shown) { t.setLayer(layer, 1); t.setVisibility(layer, true) }
            t.apply()
        }
        shown = true
        return true
    }

    private fun back(image: Image, buffer: HardwareBuffer, free: SyncFence?) {
        runCatching { free?.await(Duration.ofMillis(100)) }
        runCatching { free?.close() }
        runCatching { buffer.close() }
        runCatching { image.close() }
        held.decrementAndGet()
        if (starved && !gone) { starved = false; gl.post(retry) }
    }

    /** The ordinary picture of the SurfaceView shows again. */
    fun hide() {
        if (gone || !shown) return
        shown = false
        SurfaceControl.Transaction().use { t ->
            t.setVisibility(layer, false)
            t.setExtendedRangeBrightness(layer, 1f, 1f)
            t.apply()
        }
    }

    fun release() {
        if (gone) return
        gone = true
        shown = false
        runCatching {
            SurfaceControl.Transaction().use { t -> t.reparent(layer, null); t.apply() }
            layer.release()
        }
        runCatching { reader.close() }                      // the screen keeps what it still shows by itself
        waiter.shutdown()
    }

    private companion object {
        /** On the screen, on its way there, waiting to be let go, and one to spare. */
        const val BUFFERS = 4
    }
}
