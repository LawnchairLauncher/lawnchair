package app.lawnchair.ui.preferences.destinations

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.sidedrawer.SideDrawerWidth
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.SliderPreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R

/** Settings for [app.lawnchair.sidedrawer.SideDrawer], opened from Gestures. */
@Composable
fun SideDrawerPreferences(
    modifier: Modifier = Modifier,
) {
    val prefs = preferenceManager2()
    val widthAdapter = prefs.sideDrawerWidth.getAdapter()
    val widthEntries = remember {
        SideDrawerWidth.entries.map { width ->
            ListPreferenceEntry(value = width, label = { stringResource(id = width.labelResourceId) })
        }
    }
    PreferenceLayout(
        label = stringResource(id = R.string.side_drawer_label),
        modifier = modifier,
    ) {
        PreferenceGroup {
            ListPreference(
                adapter = widthAdapter,
                entries = widthEntries,
                label = stringResource(id = R.string.side_drawer_width),
            )
            ExpandAndShrink(visible = widthAdapter.state.value == SideDrawerWidth.CUSTOM) {
                SliderPreference(
                    label = stringResource(id = R.string.side_drawer_custom_width),
                    adapter = prefs.sideDrawerCustomWidth.getAdapter(),
                    valueRange = 160..480,
                    step = 10,
                    showUnit = "dp",
                )
            }
            SwitchPreference(
                adapter = prefs.sideDrawerLettersFullHeight.getAdapter(),
                label = stringResource(id = R.string.side_drawer_letters_full_height),
            )
            SwitchPreference(
                adapter = prefs.sideDrawerLettersAtEdge.getAdapter(),
                label = stringResource(id = R.string.side_drawer_letters_at_edge),
            )
        }
    }
}
