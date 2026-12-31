package app.lawnchair.smartspace

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import app.lawnchair.smartspace.model.SmartspaceTarget
import com.android.launcher3.R

/**
 * The now playing card on a row of its own: album art, title, artist and playback controls.
 */
class SmartspaceMediaCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private lateinit var artView: ImageView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var previousButton: ImageButton
    private lateinit var playPauseButton: ImageButton
    private lateinit var nextButton: ImageButton
    private var textColor = 0
    private var hasArt = false
    private var isPlaying = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        artView = findViewById(R.id.smartspace_media_art)
        titleView = findViewById(R.id.smartspace_media_title)
        subtitleView = findViewById(R.id.smartspace_media_subtitle)
        previousButton = findViewById(R.id.smartspace_media_previous)
        playPauseButton = findViewById(R.id.smartspace_media_play_pause)
        nextButton = findViewById(R.id.smartspace_media_next)
        val radius = resources.getDimension(R.dimen.smartspace_media_art_radius)
        artView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        artView.clipToOutline = true
    }

    fun bind(target: SmartspaceTarget) {
        val action = target.headerAction
        val media = target.media ?: return
        titleView.text = action?.title
        subtitleView.text = action?.subtitle
        subtitleView.isVisible = !action?.subtitle.isNullOrEmpty()
        contentDescription = listOfNotNull(action?.title, action?.subtitle).joinToString(", ")
        BcSmartSpaceUtil.setOnClickListener(this, action, null, TAG)

        val art = media.art?.loadDrawable(context)
        hasArt = art != null
        if (art != null) {
            artView.setImageDrawable(art)
            artView.scaleType = ImageView.ScaleType.CENTER_CROP
        } else {
            artView.setImageResource(R.drawable.ic_music_note)
            artView.scaleType = ImageView.ScaleType.CENTER
        }

        isPlaying = media.isPlaying
        playPauseButton.contentDescription = context.getString(
            if (media.isPlaying) R.string.smartspace_media_pause else R.string.smartspace_media_play,
        )
        playPauseButton.setOnClickListener { media.playPause() }
        previousButton.isVisible = media.canSkipToPrevious
        previousButton.setOnClickListener { media.skipToPrevious() }
        nextButton.isVisible = media.canSkipToNext
        nextButton.setOnClickListener { media.skipToNext() }
        updateColors()
    }

    fun setPrimaryTextColor(color: Int) {
        textColor = color
        updateColors()
    }

    private fun updateColors() {
        titleView.setTextColor(textColor)
        subtitleView.setTextColor(textColor)
        if (hasArt) {
            artView.imageTintList = null
            artView.background = null
        } else {
            artView.imageTintList = ColorStateList.valueOf(textColor)
            artView.setBackgroundColor(ColorUtils.setAlphaComponent(textColor, PLACEHOLDER_ALPHA))
        }
        setButtonIcon(previousButton, R.drawable.ic_smartspace_media_skip_previous)
        setButtonIcon(playPauseButton, if (isPlaying) R.drawable.ic_smartspace_media_pause else R.drawable.ic_smartspace_media_play)
        setButtonIcon(nextButton, R.drawable.ic_smartspace_media_skip_next)
    }

    // With the same shadow as the card's text and icons, so the buttons stay legible on any wallpaper.
    private fun setButtonIcon(button: ImageButton, @DrawableRes iconRes: Int) {
        val icon = ContextCompat.getDrawable(context, iconRes) ?: return
        button.setImageDrawable(DoubleShadowIconDrawable(icon, context).apply { setTint(textColor) })
    }

    companion object {
        private const val TAG = "SmartspaceMediaCard"
        private const val PLACEHOLDER_ALPHA = 0x33
    }
}
