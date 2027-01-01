package app.lawnchair.sidedrawer

import androidx.annotation.StringRes
import com.android.launcher3.R

/** How wide the [SideDrawer] panel is. */
enum class SideDrawerWidth(
    val key: String,
    @StringRes val labelResourceId: Int,
) {
    /** 80% of the screen width, up to 360dp. */
    STANDARD("standard", R.string.side_drawer_width_standard),

    /** Just wide enough for the longest app name in the list. */
    FIT("fit", R.string.side_drawer_width_fit),

    /** The width set with the slider in settings. */
    CUSTOM("custom", R.string.side_drawer_width_custom),
    ;

    companion object {
        fun fromString(value: String): SideDrawerWidth = entries.firstOrNull { it.key == value } ?: STANDARD
    }
}
