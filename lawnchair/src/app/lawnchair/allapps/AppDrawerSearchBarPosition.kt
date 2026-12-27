package app.lawnchair.allapps

import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import com.android.launcher3.R

enum class AppDrawerSearchBarPosition(
    @param:StringRes val labelResourceId: Int,
) {
    TOP(labelResourceId = R.string.app_drawer_search_bar_position_top),
    BOTTOM(labelResourceId = R.string.app_drawer_search_bar_position_bottom),
    ;

    companion object {
        fun fromString(string: String): AppDrawerSearchBarPosition? = AppDrawerSearchBarPosition.entries.firstOrNull {
            it.name.equals(string, ignoreCase = true)
        }

        fun listEntries(): List<ListPreferenceEntry<AppDrawerSearchBarPosition>> = AppDrawerSearchBarPosition.entries.map {
            ListPreferenceEntry(value = it) { stringResource(id = it.labelResourceId) }
        }
    }
}
