package app.lawnchair.ui.preferences.destinations

import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.smartspace.provider.CalendarEventsProvider
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import com.android.launcher3.R

/**
 * At a Glance's calendar events: which calendars they come from, and the app they open in.
 */
@Composable
fun SmartspaceCalendarPreferences(
    modifier: Modifier = Modifier,
) {
    val preferenceManager2 = preferenceManager2()
    val context = LocalContext.current
    val entries = remember {
        listOf(ListPreferenceEntry(value = "", label = { stringResource(id = R.string.smartspace_calendar_open_with_default) })) +
            CalendarEventsProvider.calendarApps(context).map { (packageName, label) ->
                ListPreferenceEntry(value = packageName, label = { label.toString() })
            }
    }
    val calendars = remember { CalendarEventsProvider.calendars(context) }
    val excludedAdapter = preferenceManager2.smartspaceCalendarExcluded.getAdapter()
    val excluded = excludedAdapter.state.value

    PreferenceLayout(
        label = stringResource(id = R.string.smartspace_calendar_events),
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        PreferenceGroup(
            heading = stringResource(id = R.string.smartspace_calendar_show_from),
            description = stringResource(id = R.string.smartspace_calendar_none).takeIf { calendars.isEmpty() },
        ) {
            calendars.forEach { calendar ->
                key(calendar.key) {
                    val shown = calendar.key !in excluded
                    PreferenceTemplate(
                        title = { Text(text = calendar.name) },
                        description = calendar.accountName.takeIf { it.isNotBlank() && it != calendar.name }
                            ?.let { { Text(text = it) } },
                        endWidget = { Checkbox(checked = shown, onCheckedChange = null) },
                        onClick = {
                            excludedAdapter.onChange(if (shown) excluded + calendar.key else excluded - calendar.key)
                        },
                    )
                }
            }
        }
        PreferenceGroup {
            ListPreference(
                adapter = preferenceManager2.smartspaceCalendarApp.getAdapter(),
                entries = entries,
                label = stringResource(id = R.string.smartspace_calendar_open_with),
            )
        }
    }
}
