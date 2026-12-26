package app.lawnchair.smartspace.model

import androidx.annotation.StringRes
import com.android.launcher3.R

/**
 * How At a Glance lays out its cards when there is more than one.
 */
enum class SmartspaceDisplayMode(
    val key: String,
    @StringRes val labelResourceId: Int,
) {
    /** One card at a time; swipe sideways for the others. */
    SWIPE("swipe", R.string.smartspace_display_mode_swipe),

    /** Every card, one per row. Cards shrink when the widget is too short to fit them all. */
    STACKED("stacked", R.string.smartspace_display_mode_stacked),

    /** Cards from the chosen sources share the bar side by side; any others can be swiped to. */
    SIDE_BY_SIDE("side_by_side", R.string.smartspace_display_mode_side_by_side),
    ;

    companion object {
        fun fromString(value: String): SmartspaceDisplayMode = entries.firstOrNull { it.key == value } ?: SWIPE
    }
}
