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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import androidx.annotation.RequiresApi
import app.lawnchair.blur.LiveWallpaperCapture
import com.android.launcher3.BuildConfig
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Follows a live wallpaper frame by frame for [HomeBackdrop].
 *
 * A worker thread captures small frames of the wallpaper layer through [LiveWallpaperCapture],
 * paced by its own [Choreographer] so captures line up with the display's vsync, at the chosen
 * frame rate. The newest frame goes into [frameNode], which blurs it on the GPU; nothing is
 * blurred or copied on the CPU.
 *
 * Threads: [resume], [pause], [stop], [draw] and [ensureRecorded] run on the main thread, and so
 * do the [Listener] calls. Capturing and its scheduling state stay on the worker thread.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class LiveWallpaperStream(
    /** Window size the frames cover. */
    private val width: Int,
    private val height: Int,
    /** How much smaller than the window the frames are captured and blurred. */
    private val scale: Float,
    /** Blur radius at the frame's scale, in pixels. */
    blurRadius: Float,
    /** Frames per second to take, read again on each [resume]: the setting or the display. */
    private val frameRate: () -> Float,
    private val listener: Listener,
) {

    interface Listener {
        /** The first frame is in the stream; [draw] shows it. */
        fun onFirstFrame()

        /** A newer frame is in the stream; the surfaces showing it need a redraw. */
        fun onFrame()

        /** No frame came in time; the caller falls back to slower captures. */
        fun onFailed()
    }

    private val frameNode = RenderNode("LiveWallpaperFrame").apply {
        setRenderEffect(RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP))
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("GlassWallpaperStream").apply { start() }
    private val worker = Handler(thread.looper)

    /** Whether frames are wanted. Written on the main thread, read on the worker. */
    @Volatile
    private var running = false

    /** Time between captures; set from [frameRate] on [resume]. */
    @Volatile
    private var frameIntervalNanos = nanosPerFrame(60f)

    /** The newest captured frame not yet shown. A newer one replaces and recycles it. */
    private val pending = AtomicReference<Bitmap?>()

    // Main thread.
    private var frame: Bitmap? = null
    private var stopped = false

    // Worker thread.
    private lateinit var choreographer: Choreographer
    private var callbackPosted = false
    private var nextCaptureNanos = 0L
    private var firstAttemptNanos = 0L
    private var hasCaptured = false
    private val stats = if (BuildConfig.DEBUG) Stats() else null

    init {
        // A Choreographer belongs to the looper it is created on.
        worker.post { choreographer = Choreographer.getInstance() }
    }

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        callbackPosted = false
        if (!running) return@FrameCallback
        // Half a millisecond of slack keeps a capture on the vsync it is due on.
        if (frameTimeNanos >= nextCaptureNanos - SLACK_NANOS && !capture(frameTimeNanos)) return@FrameCallback
        postFrameCallback()
    }

    /** Posts [frameCallback] unless it is already posted. Worker thread. */
    private fun postFrameCallback() {
        if (!running || callbackPosted) return
        callbackPosted = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun cancelFrameCallback() {
        choreographer.removeFrameCallback(frameCallback)
        callbackPosted = false
    }

    /** Captures one frame. Returns false when frames don't work here and the stream gave up. Worker thread. */
    private fun capture(frameTimeNanos: Long): Boolean {
        val started = System.nanoTime()
        val buffer = LiveWallpaperCapture.captureFrame(width, height, scale)
        if (buffer == null) {
            if (firstAttemptNanos == 0L) firstAttemptNanos = frameTimeNanos
            if (!hasCaptured && frameTimeNanos - firstAttemptNanos > FIRST_FRAME_TIMEOUT_NANOS) {
                running = false
                main.post { if (!stopped) listener.onFailed() }
                return false
            }
            nextCaptureNanos = frameTimeNanos + RETRY_NANOS
            return true
        }
        hasCaptured = true
        nextCaptureNanos = frameTimeNanos + frameIntervalNanos
        // The bitmap holds its own reference to the buffer.
        val bitmap = try {
            Bitmap.wrapHardwareBuffer(buffer, null)
        } finally {
            buffer.close()
        } ?: return true
        val replaced = pending.getAndSet(bitmap)
        if (replaced == null) main.post(deliver) else replaced.recycle()
        stats?.add(System.nanoTime() - started)
        return true
    }

    private val deliver = Runnable {
        val bitmap = pending.getAndSet(null) ?: return@Runnable
        if (stopped) {
            bitmap.recycle()
            return@Runnable
        }
        val previous = frame
        frame = bitmap
        record(bitmap)
        // The render thread keeps its own reference to a frame it still draws.
        previous?.recycle()
        if (previous == null) listener.onFirstFrame() else listener.onFrame()
    }

    private fun record(bitmap: Bitmap) {
        frameNode.setPosition(0, 0, bitmap.width, bitmap.height)
        val canvas = frameNode.beginRecording()
        try {
            canvas.drawBitmap(bitmap, 0f, 0f, paint)
        } finally {
            frameNode.endRecording()
        }
    }

    /** Records the last frame again if the system dropped the display list in the background. */
    fun ensureRecorded() {
        if (!frameNode.hasDisplayList()) frame?.let(::record)
    }

    /** Draws the blurred frame stretched over [w] by [h]. */
    fun draw(canvas: Canvas, w: Float, h: Float) {
        val bitmap = frame ?: return
        ensureRecorded()
        val save = canvas.save()
        canvas.scale(w / bitmap.width, h / bitmap.height)
        canvas.drawRenderNode(frameNode)
        canvas.restoreToCount(save)
    }

    /** Starts or continues taking frames. */
    fun resume() {
        if (stopped) return
        // The setting or the display's refresh rate may have changed while away.
        frameIntervalNanos = nanosPerFrame(frameRate())
        running = true
        worker.post { postFrameCallback() }
    }

    /** Stops taking frames for now; the last one stays on screen. */
    fun pause() {
        running = false
        worker.post { cancelFrameCallback() }
    }

    /** Stops for good and releases the frames. */
    fun stop() {
        if (stopped) return
        stopped = true
        pause()
        // Runs after the cancel above; a capture in progress finishes first and sees !running.
        thread.quitSafely()
        main.removeCallbacks(deliver)
        pending.getAndSet(null)?.recycle()
        frameNode.discardDisplayList()
        frame?.recycle()
        frame = null
    }

    /** Capture rate and time, logged in debug builds to compare frame rate settings. Worker thread. */
    private class Stats {
        private var frames = 0
        private var captureNanos = 0L
        private var startNanos = 0L

        fun add(nanos: Long) {
            if (frames == 0) startNanos = System.nanoTime()
            frames++
            captureNanos += nanos
            if (frames < STAT_FRAMES) return
            val seconds = (System.nanoTime() - startNanos) / 1e9
            val fps = frames / seconds
            val ms = captureNanos / frames / 1e6
            Log.d(TAG, "frames ${"%.1f".format(fps)}/s, capture ${"%.1f".format(ms)} ms")
            frames = 0
            captureNanos = 0
        }
    }

    companion object {
        private const val TAG = "LiveWallpaperStream"
        private const val STAT_FRAMES = 300

        private val SLACK_NANOS = TimeUnit.MICROSECONDS.toNanos(500)

        /** How long to retry before deciding frames don't work on this device. */
        private val FIRST_FRAME_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2)

        /** Time between attempts while captures fail, for example with the wallpaper hidden. */
        private val RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(100)

        private fun nanosPerFrame(fps: Float): Long = (1e9 / fps.coerceIn(1f, 240f)).toLong()
    }
}
