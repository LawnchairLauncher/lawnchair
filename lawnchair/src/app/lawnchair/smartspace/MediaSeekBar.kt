package app.lawnchair.smartspace

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import app.lawnchair.smartspace.provider.MediaListener
import com.android.launcher3.R
import kotlin.math.sin

// One listener for every card, so callbacks don't pile up.
private var sharedListener: MediaListener? = null

private fun listener(c: Context) = sharedListener
    ?: MediaListener(c.applicationContext) {}.also {
        it.onResume()
        sharedListener = it
    }

/** Adds a seek bar along the bottom of a card. It appears only on the now playing card. */
fun addMediaSeekBar(card: LinearLayout) {
    val title = card.findViewById<TextView>(R.id.title_text) ?: return
    val pane = title.parent as? ConstraintLayout ?: return
    val height = (20 * card.resources.displayMetrics.density).toInt()
    val params = ConstraintLayout.LayoutParams(0, height).apply {
        startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        // Keeps the bar above the page dots.
        bottomMargin = (16 * card.resources.displayMetrics.density).toInt()
    }
    pane.addView(MediaSeekBar(card.context, title), params)
}

/** A Material You style seek bar with a wave that moves while music plays. */
@SuppressLint("ViewConstructor")
private class MediaSeekBar(context: Context, private val title: TextView) : View(context) {

    private val density = resources.displayMetrics.density
    private val accent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getColor(android.R.color.system_accent1_200)
    } else {
        0xFFFFFFFF.toInt()
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3 * density
    }
    private val path = Path()
    private var controller: MediaController? = null
    private var token: MediaSession.Token? = null
    private var dragged: Float? = null

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            postDelayed(this, if (visibility == VISIBLE) 50L else 1000L)
        }
    }

    init {
        visibility = INVISIBLE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun duration() =
        controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    private fun refresh() {
        val tracking = runCatching { listener(context).tracking }.getOrNull()
        val matches = tracking != null &&
            tracking.info?.title?.toString() == title.text?.toString()
        if (matches) {
            @Suppress("DEPRECATION")
            val current = tracking?.sbn?.notification?.extras
                ?.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
            if (current != token) {
                token = current
                controller = current?.let { MediaController(context, it) }
            }
        }
        val wanted = if (matches && duration() > 0) VISIBLE else INVISIBLE
        if (visibility != wanted) visibility = wanted
        if (wanted == VISIBLE) invalidate()
    }

    private fun progress(): Float {
        dragged?.let { return it }
        val state = controller?.playbackState ?: return 0f
        var position = state.position
        if (state.state == PlaybackState.STATE_PLAYING) {
            val passed = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            position += (passed * state.playbackSpeed).toLong()
        }
        return (position.toFloat() / duration().coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        val start = 8 * density
        val end = width - 8 * density
        val middle = height / 2f
        val thumb = start + (end - start) * progress()

        paint.color = accent
        paint.alpha = 80
        canvas.drawLine(thumb, middle, end, middle, paint)

        paint.alpha = 255
        val playing = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
        val phase = if (playing) SystemClock.uptimeMillis() / 180f else 0f
        path.rewind()
        path.moveTo(start, middle)
        var x = start
        while (x < thumb) {
            val wave = sin(x / (5 * density) - phase) * 2.5f * density
            path.lineTo(x, middle + if (playing) wave else 0f)
            x += 2 * density
        }
        canvas.drawPath(path, paint)
        canvas.drawLine(thumb, middle - 6 * density, thumb, middle + 6 * density, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false
        val start = 8 * density
        val fraction = ((event.x - start) / (width - 2 * start)).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                dragged = fraction
            }
            MotionEvent.ACTION_UP -> {
                controller?.transportControls?.seekTo((duration() * fraction).toLong())
                dragged = null
            }
            MotionEvent.ACTION_CANCEL -> dragged = null
        }
        invalidate()
        return true
    }
}
