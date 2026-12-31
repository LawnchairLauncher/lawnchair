package app.lawnchair.smartspace.model

import android.graphics.drawable.Icon

/**
 * What the now playing card shows on a row of its own (see
 * [app.lawnchair.smartspace.SmartspaceMediaCard]): the album art and playback controls.
 */
data class SmartspaceMedia(
    /** The album art, or the app's large notification icon; null when there is neither. */
    val art: Icon?,
    val isPlaying: Boolean,
    val canSkipToPrevious: Boolean,
    val canSkipToNext: Boolean,
    val playPause: () -> Unit,
    val skipToPrevious: () -> Unit,
    val skipToNext: () -> Unit,
)
