/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.theme.blur

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RecordingCanvas
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import dev.blurengine.mrsluffy.capture.ReusableBitmap
import dev.blurengine.mrsluffy.core.BlurBackend
import dev.blurengine.mrsluffy.core.BlurConfig
import dev.blurengine.mrsluffy.core.blurConfig
import dev.blurengine.mrsluffy.platform.BitmapImage
import dev.blurengine.mrsluffy.platform.DeviceCapabilitiesDetector
import dev.blurengine.mrsluffy.platform.SoftwareBlurBackend
import dev.blurengine.mrsluffy.render.BlurBackendSelector
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Blurs the launcher content behind floating glass (popups, folder panels, the widget picker)
 * when neither the compositor nor RenderEffect can: API 29 and 30.
 *
 * One capture and one blur per frame are shared by every glass item over the same content. The
 * views drawn before the floating view are drawn into a small software bitmap with a software canvas
 * that copies hardware bitmaps, blurred by blur-engine's backend (GLES, or the
 * CPU when GLES isn't available), and kept in a [RenderNode] that the items draw slices of, like
 * [HomeBackdrop]. Content that didn't change is not blurred again.
 */
@SuppressLint("NewApi") // Instances only exist on API 29+, see the constructor.
class ContentBackdrop
@RequiresApi(Build.VERSION_CODES.Q)
private constructor(
    private val context: Context,
    private val radiusPx: Float,
) {

    private val node = RenderNode("GlassContentBackdrop")
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val captureCanvas = GlassCaptureCanvas()
    private val dest = RectF()
    private val tmp = Matrix()

    // Two capture buffers: the new capture is compared with the previous one.
    private var front: Bitmap? = null
    private var back: Bitmap? = null

    // Two output buffers: the one in the node's display list is never written to.
    private val outputs = arrayOfNulls<Bitmap>(2)
    private var outputIndex = 0
    private var hasContent = false

    private var backend: BlurBackend? = null
    private var backendState = BACKEND_NONE
    private var failed = false

    /** The floating view whose content behind is captured. */
    private var top: View? = null

    // Views that draw a slice, with the window-to-view matrix their slice was recorded with.
    private val hosts = WeakHashMap<View, Matrix>()
    private var observedRoot: View? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        update()
        true
    }

    /** Capture and blur buffer downsampling; the blur radius in the buffer stays at 8 px or less. */
    private val downsample = (radiusPx / MAX_BUFFER_RADIUS).roundToInt().coerceIn(2, 16)

    private val config: BlurConfig = blurConfig(BlurConfig()) {
        radius = radiusPx / downsample
        this.downsample = 1
    }

    /**
     * Draws the blurred content behind [top] under [host] into [canvas], clipped to [shape], at
     * [alpha]. Returns false while there is nothing to draw yet; the host is redrawn when there is.
     */
    fun drawSlice(
        canvas: Canvas,
        host: View,
        top: View,
        shape: Path?,
        alpha: Float,
        originX: Float,
        originY: Float,
    ): Boolean {
        // Software canvases are another capture: leave the content out of it.
        if (failed || canvas !is RecordingCanvas || !host.isAttachedToWindow) return false
        if (this.top !== top) {
            this.top = top
            hasContent = false
        }
        val matrix = hosts.getOrPut(host) { Matrix() }
        matrix.reset()
        host.transformMatrixToLocal(matrix)
        observe(host.rootView)
        if (!hasContent || !node.hasDisplayList()) {
            hasContent = false
            // The first capture runs before the next frame; ask for one if nothing else will.
            if (backendState == BACKEND_READY) host.postInvalidateOnAnimation()
            return false
        }
        if (alpha <= 0f) return true
        val save = if (alpha < 1f && shape != null) {
            shape.computeBounds(dest, false)
            canvas.saveLayerAlpha(dest, (alpha * 255).roundToInt())
        } else {
            canvas.save()
        }
        if (shape != null) canvas.clipPath(shape)
        canvas.translate(-originX, -originY)
        canvas.concat(matrix)
        canvas.drawRenderNode(node)
        canvas.restoreToCount(save)
        return true
    }

    private fun observe(root: View) {
        if (observedRoot === root) return
        observedRoot?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observedRoot = root
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    /** Once per frame, before drawing: capture, blur if changed, and keep slices in place. */
    private fun update() {
        val iterator = hosts.keys.iterator()
        while (iterator.hasNext()) {
            if (!iterator.next().isAttachedToWindow) iterator.remove()
        }
        val topView = top
        if (hosts.isEmpty() || topView == null || !topView.isAttachedToWindow) {
            stop()
            return
        }
        val blur = backend
        if (blur == null) {
            warmUp()
            return
        }
        val captured = capture(topView) ?: return
        val changed = lastCaptureChanged || !hasContent
        if (changed) {
            val out = ReusableBitmap.fit(outputs[outputIndex], captured.width, captured.height)
            outputs[outputIndex] = out
            try {
                blur.render(BitmapImage(captured), BitmapImage(out))
            } catch (t: Throwable) {
                Log.w(TAG, "Content blur failed", t)
                fail()
                return
            }
            if (!verified) {
                verified = true
                // A backend can finish without blurring anything; the CPU one always works.
                if (out.sameAs(captured) && blur !is SoftwareBlurBackend) {
                    Log.w(TAG, "Blur backend ${blur.id} returned an unblurred image")
                    blur.release()
                    backend = null
                    backendState = BACKEND_NONE
                    preferSoftware = true
                    return
                }
            }
            record(out, topView.rootView)
            outputIndex = outputIndex xor 1
            val first = !hasContent
            hasContent = true
            // Hosts that drew before there was content redraw with it.
            if (first) hosts.keys.toList().forEach { it.invalidate() }
        }
        invalidateMovedHosts()
    }

    private var lastCaptureChanged = true
    private var verified = false
    private var preferSoftware = false

    /** Draws the views behind [topView] into the back buffer, in window coordinates. */
    private fun capture(topView: View): Bitmap? {
        val parent = topView.parent as? ViewGroup ?: return null
        val root = topView.rootView
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return null
        val bw = ceil(w / downsample.toFloat()).toInt()
        val bh = ceil(h / downsample.toFloat()).toInt()
        val bmp = ReusableBitmap.fit(back, bw, bh).also { back = it }
        bmp.eraseColor(0)
        captureCanvas.setBitmap(bmp)
        captureCanvas.copyScale = 1f / downsample
        val save = captureCanvas.save()
        try {
            captureCanvas.scale(1f / downsample, 1f / downsample)
            val index = parent.indexOfChild(topView)
            for (i in 0 until index) {
                val v = parent.getChildAt(i)
                if (v.visibility != View.VISIBLE || v.alpha <= 0f || v.width <= 0 || v.height <= 0) continue
                // A sheet's scrim tints what's around the sheet; blurred inside it, it's a haze.
                if (GlassDrawable.isExcludedFromBackdrop(v)) continue
                // The view's own position and transform, then its scroll, as its parent applies them.
                tmp.reset()
                v.transformMatrixToGlobal(tmp)
                tmp.preTranslate(-v.scrollX.toFloat(), -v.scrollY.toFloat())
                val viewSave = if (v.alpha < 1f) {
                    captureCanvas.saveLayerAlpha(null, (v.alpha * 255).roundToInt())
                } else {
                    captureCanvas.save()
                }
                captureCanvas.concat(tmp)
                v.draw(captureCanvas)
                captureCanvas.restoreToCount(viewSave)
            }
        } catch (e: RuntimeException) {
            // Typically a view that can't draw into a software canvas.
            Log.w(TAG, "Content capture failed", e)
            fail()
            return null
        } finally {
            captureCanvas.restoreToCount(save)
            captureCanvas.setBitmap(null)
        }
        val previous = front
        lastCaptureChanged = !(previous != null && previous.width == bw && previous.height == bh && bmp.sameAs(previous))
        if (!lastCaptureChanged) return previous
        back = previous
        front = bmp
        return bmp
    }

    private fun record(blurred: Bitmap, root: View) {
        node.setPosition(0, 0, root.width, root.height)
        val c = node.beginRecording()
        try {
            dest.set(0f, 0f, blurred.width * downsample.toFloat(), blurred.height * downsample.toFloat())
            c.drawBitmap(blurred, null, dest, paint)
        } finally {
            node.endRecording()
        }
    }

    /** Slices are recorded with their view's position; views that move without redrawing are redrawn. */
    private fun invalidateMovedHosts() {
        for ((view, recorded) in hosts) {
            tmp.reset()
            view.transformMatrixToLocal(tmp)
            if (tmp != recorded) view.invalidate()
        }
    }

    /** Creates the blur backend off the main thread; GLES setup takes a few hundred milliseconds. */
    private fun warmUp() {
        if (backendState != BACKEND_NONE || failed) return
        backendState = BACKEND_LOADING
        val app = context.applicationContext
        val cfg = config
        val software = preferSoftware
        THREAD_POOL_EXECUTOR.execute {
            val created = (if (software) null else createSelected(app, cfg)) ?: createSoftware(cfg)
            MAIN_EXECUTOR.execute {
                if (released || created == null) {
                    created?.release()
                    if (created == null) fail()
                    return@execute
                }
                backend = created
                backendState = BACKEND_READY
                Log.d(TAG, "Content blur with ${created.id}")
                // A frame is needed for the first capture.
                hosts.keys.toList().forEach { it.invalidate() }
            }
        }
    }

    private fun createSelected(app: Context, cfg: BlurConfig): BlurBackend? = try {
        BlurBackendSelector().selectAndInitialize(cfg, DeviceCapabilitiesDetector.detect(app))
    } catch (t: Throwable) {
        Log.w(TAG, "Blur backend unavailable", t)
        null
    }

    private fun createSoftware(cfg: BlurConfig): BlurBackend? = try {
        SoftwareBlurBackend.fastFactory.create().also { it.initialize(cfg) }
    } catch (t: Throwable) {
        Log.w(TAG, "Software blur unavailable", t)
        null
    }

    /** Stops for good: the glass surfaces keep the wallpaper blur and their tint. */
    private fun fail() {
        failed = true
        stop()
        hosts.keys.toList().forEach { it.invalidate() }
    }

    /** No surface uses the content blur now. The backend is kept for the next popup. */
    private fun stop() {
        observedRoot?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observedRoot = null
        hosts.clear()
        top = null
        hasContent = false
        node.discardDisplayList()
        front = null
        back = null
        outputs.fill(null)
    }

    private var released = false

    private fun release() {
        released = true
        stop()
        backend?.release()
        backend = null
    }

    companion object {
        private const val TAG = "ContentBackdrop"
        private const val MAX_BUFFER_RADIUS = 8f
        private const val BACKEND_NONE = 0
        private const val BACKEND_LOADING = 1
        private const val BACKEND_READY = 2

        private var current: ContentBackdrop? = null

        /** The content blur for glass with [radiusPx], created on first use. API 29+. */
        @JvmStatic
        fun get(context: Context, radiusPx: Float): ContentBackdrop? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val existing = current
            if (existing != null && existing.radiusPx == radiusPx && !existing.released) return existing
            existing?.release()
            return ContentBackdrop(context.applicationContext, radiusPx).also { current = it }
        }

        /** Releases the backend, for when the launcher is destroyed. */
        @JvmStatic
        fun releaseAll() {
            current?.release()
            current = null
        }
    }
}

/**
 * A software canvas for the content capture. Launcher icons are often HARDWARE bitmaps, which a
 * software canvas can't draw; each one is copied once into a small software bitmap (at the
 * capture's scale, so the copies stay tiny) and kept while the original is alive.
 */
private class GlassCaptureCanvas : Canvas() {
    var copyScale = 1f
    private val copies = WeakHashMap<Bitmap, Bitmap>()
    private val rect = android.graphics.Rect()
    private val rectF = RectF()

    private fun soft(bitmap: Bitmap): Bitmap {
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        copies[bitmap]?.let { return it }
        val w = (bitmap.width * copyScale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * copyScale).roundToInt().coerceAtLeast(1)
        val full = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val small = if (w < bitmap.width) Bitmap.createScaledBitmap(full, w, h, true).also { full.recycle() } else full
        copies[bitmap] = small
        return small
    }

    override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
        val s = soft(bitmap)
        if (s === bitmap) return super.drawBitmap(bitmap, left, top, paint)
        rectF.set(left, top, left + bitmap.width, top + bitmap.height)
        super.drawBitmap(s, null, rectF, paint)
    }

    override fun drawBitmap(bitmap: Bitmap, src: android.graphics.Rect?, dst: RectF, paint: Paint?) {
        val s = soft(bitmap)
        super.drawBitmap(s, scaled(src, bitmap, s), dst, paint)
    }

    override fun drawBitmap(bitmap: Bitmap, src: android.graphics.Rect?, dst: android.graphics.Rect, paint: Paint?) {
        val s = soft(bitmap)
        super.drawBitmap(s, scaled(src, bitmap, s), dst, paint)
    }

    override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) {
        val s = soft(bitmap)
        if (s === bitmap) return super.drawBitmap(bitmap, matrix, paint)
        save()
        concat(matrix)
        rectF.set(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        super.drawBitmap(s, null, rectF, paint)
        restore()
    }

    /** [src] in [original]'s pixels, mapped onto the smaller [copy]. */
    private fun scaled(src: android.graphics.Rect?, original: Bitmap, copy: Bitmap): android.graphics.Rect? {
        if (src == null || copy === original) return src
        val sx = copy.width / original.width.toFloat()
        val sy = copy.height / original.height.toFloat()
        rect.set(
            (src.left * sx).roundToInt(),
            (src.top * sy).roundToInt(),
            (src.right * sx).roundToInt(),
            (src.bottom * sy).roundToInt(),
        )
        return rect
    }
}
