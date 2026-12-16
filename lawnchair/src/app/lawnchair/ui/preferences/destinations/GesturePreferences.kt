package app.lawnchair.ui.preferences.destinations

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lawnchair.gestures.handlers.SleepMode
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.sidedrawer.SideDrawerWidth
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.GestureHandlerPreference
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.SliderPreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R

@Composable
fun GesturePreferences(
    modifier: Modifier = Modifier,
) {
    val prefs = preferenceManager2()
    PreferenceLayout(
        label = stringResource(id = R.string.gestures_label),
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        PreferenceGroup {
            GestureHandlerPreference(
                adapter = prefs.doubleTapGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_double_tap),
            )
            GestureHandlerPreference(
                adapter = prefs.swipeUpGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_swipe_up),
            )
            GestureHandlerPreference(
                adapter = prefs.swipeDownGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_swipe_down),
            )
            GestureHandlerPreference(
                adapter = prefs.twoFingerSwipeUpGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_two_finger_swipe_up),
            )
            GestureHandlerPreference(
                adapter = prefs.twoFingerSwipeDownGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_two_finger_swipe_down),
            )
            GestureHandlerPreference(
                adapter = prefs.leftEdgeSwipeGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_left_edge_swipe),
            )
            GestureHandlerPreference(
                adapter = prefs.rightEdgeSwipeGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_right_edge_swipe),
            )
            GestureHandlerPreference(
                adapter = prefs.homePressGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_home_tap),
            )
            GestureHandlerPreference(
                adapter = prefs.backPressGestureHandler.getAdapter(),
                label = stringResource(id = R.string.gesture_back_tap),
            )
        }
        SideDrawerPreferences()
        PreferenceGroup(heading = stringResource(id = R.string.sleep_mode_label)) {
            ListPreference(
                adapter = prefs.sleepMode.getAdapter(),
                entries = SleepMode.entries(),
                label = stringResource(id = R.string.sleep_mode_label),
            )
        }
    }
}

@Composable
private fun SideDrawerPreferences(
    modifier: Modifier = Modifier,
) {
    val prefs = preferenceManager2()
    val widthAdapter = prefs.sideDrawerWidth.getAdapter()
    val widthEntries = remember {
        SideDrawerWidth.entries.map { width ->
            ListPreferenceEntry(value = width, label = { stringResource(id = width.labelResourceId) })
        }
    }
    PreferenceGroup(
        heading = stringResource(id = R.string.side_drawer_label),
        modifier = modifier,
    ) {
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
