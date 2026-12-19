/*
 * Copyright 2022, Lawnchair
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

package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.lawnchair.preferences.PreferenceAdapter
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.smartspace.SmartspaceViewContainer
import app.lawnchair.smartspace.model.LawnchairSmartspace
import app.lawnchair.smartspace.model.SmartspaceCalendar
import app.lawnchair.smartspace.model.SmartspaceDisplayMode
import app.lawnchair.smartspace.model.SmartspaceMode
import app.lawnchair.smartspace.model.SmartspaceTimeFormat
import app.lawnchair.smartspace.model.Smartspacer
import app.lawnchair.smartspace.provider.CalendarEventsProvider
import app.lawnchair.smartspace.provider.SmartspaceProvider
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.MainSwitchPreference
import app.lawnchair.ui.preferences.components.controls.SliderPreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceGroupDescription
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.reorderable.ReorderableDragHandle
import app.lawnchair.ui.preferences.components.reorderable.ReorderablePreferenceGroup
import app.lawnchair.ui.preferences.components.reorderable.ReorderableSwitchPreference
import app.lawnchair.ui.theme.isSelectedThemeDark
import app.lawnchair.ui.theme.preferenceGroupColor
import com.android.launcher3.R
import com.kieronquinn.app.smartspacer.sdk.SmartspacerConstants

@Composable
fun SmartspacePreferences(
    fromWidget: Boolean,
    modifier: Modifier = Modifier,
) {
    val preferenceManager2 = preferenceManager2()
    val smartspaceProvider = SmartspaceProvider.INSTANCE.get(LocalContext.current)
    val smartspaceAdapter = preferenceManager2.enableSmartspace.getAdapter()
    val smartspaceModeAdapter = preferenceManager2.smartspaceMode.getAdapter()
    val selectedMode = smartspaceModeAdapter.state.value
    val modeIsLawnchair = selectedMode == LawnchairSmartspace

    PreferenceLayout(
        label = stringResource(id = R.string.smartspace_widget),
        backArrowVisible = !LocalIsExpandedScreen.current && !fromWidget,
        modifier = modifier,
    ) {
        if (fromWidget) {
            SmartspacePreview()
            LawnchairSmartspaceSettings(smartspaceProvider)
        } else {
            MainSwitchPreference(
                adapter = smartspaceAdapter,
                label = stringResource(R.string.smartspace_widget_toggle_label),
                description = stringResource(id = R.string.smartspace_widget_toggle_description).takeIf { modeIsLawnchair },
            ) {
                if (modeIsLawnchair) {
                    SmartspacePreview()
                }
                PreferenceGroup {
                    SmartspaceProviderPreference(
                        adapter = smartspaceModeAdapter,
                    )
                }

                Crossfade(
                    targetState = selectedMode,
                    label = "Smartspace setting transition",
                ) { targetState ->
                    when (targetState) {
                        LawnchairSmartspace -> {
                            LawnchairSmartspaceSettings(smartspaceProvider)
                        }

                        Smartspacer -> {
                            SmartspacerSettings()
                        }

                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
private fun LawnchairSmartspaceSettings(
    smartspaceProvider: SmartspaceProvider,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
    ) {
        SmartspaceCardsPreference(
            smartspaceProvider = smartspaceProvider,
            modifier = Modifier.padding(top = 8.dp),
        )
        SmartspaceCalendarPreferences()
        SmartspaceLayoutPreferences(smartspaceProvider)
        SmartspaceDateAndTimePreferences()
    }
}

/**
 * What At a Glance shows, in the order it shows it: each source can be turned off and dragged to
 * where its cards go.
 */
@Composable
private fun SmartspaceCardsPreference(
    smartspaceProvider: SmartspaceProvider,
    modifier: Modifier = Modifier,
) {
    val orderAdapter = preferenceManager2().smartspaceCardOrder.getAdapter()
    val defaultSources = remember(smartspaceProvider) { smartspaceProvider.dataSources.filter { it.isAvailable } }
    val order = orderAdapter.state.value
    val sources = remember(order, defaultSources) {
        if (order.isEmpty()) {
            defaultSources
        } else {
            // Sources the saved order doesn't know yet go last.
            defaultSources.sortedBy { source -> order.indexOf(source.sourceKey).takeIf { it >= 0 } ?: order.size }
        }
    }

    Column(modifier = modifier) {
        ReorderablePreferenceGroup(
            label = stringResource(id = R.string.what_to_show),
            items = sources,
            defaultList = defaultSources,
            onOrderChange = { newOrder ->
                // The default list stands for "most relevant first", which is also how a reset is saved.
                orderAdapter.onChange(if (newOrder == defaultSources) emptyList() else newOrder.map { it.sourceKey })
            },
        ) { source, _, _ ->
            val enabledAdapter = source.enabledPref.getAdapter()
            val interactionSource = remember { MutableInteractionSource() }
            ReorderableSwitchPreference(
                label = stringResource(id = source.providerName),
                checked = enabledAdapter.state.value,
                onCheckedChange = enabledAdapter::onChange,
                dragHandle = {
                    ReorderableDragHandle(scope = this, interactionSource = interactionSource)
                },
                interactionSource = interactionSource,
            )
        }
        PreferenceGroupDescription(description = stringResource(id = R.string.smartspace_card_order_description))
    }
}

@Composable
private fun SmartspaceCalendarPreferences(
    modifier: Modifier = Modifier,
) {
    val preferenceManager2 = preferenceManager2()
    val calendarEnabled = preferenceManager2.smartspaceCalendarEvents.getAdapter().state.value
    val context = LocalContext.current
    val entries = remember(calendarEnabled) {
        listOf(ListPreferenceEntry(value = "", label = { stringResource(id = R.string.smartspace_calendar_open_with_default) })) +
            CalendarEventsProvider.calendarApps(context).map { (packageName, label) ->
                ListPreferenceEntry(value = packageName, label = { label.toString() })
            }
    }
    val calendars = remember(calendarEnabled) {
        if (calendarEnabled) CalendarEventsProvider.calendars(context) else emptyList()
    }
    Column(modifier = modifier) {
        ExpandAndShrink(visible = calendarEnabled) {
            PreferenceGroup(
                heading = stringResource(id = R.string.smartspace_calendar_events),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                ListPreference(
                    adapter = preferenceManager2.smartspaceCalendarApp.getAdapter(),
                    entries = entries,
                    label = stringResource(id = R.string.smartspace_calendar_open_with),
                )
            }
        }
        ExpandAndShrink(visible = calendarEnabled && calendars.isNotEmpty()) {
            val excludedAdapter = preferenceManager2.smartspaceCalendarExcluded.getAdapter()
            val excluded = excludedAdapter.state.value
            PreferenceGroup(
                heading = stringResource(id = R.string.smartspace_calendar_show_from),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                calendars.forEach { calendar ->
                    key(calendar.key) {
                        SwitchPreference(
                            checked = calendar.key !in excluded,
                            onCheckedChange = { checked ->
                                excludedAdapter.onChange(if (checked) excluded - calendar.key else excluded + calendar.key)
                            },
                            label = calendar.name,
                            description = calendar.accountName.takeIf { it.isNotBlank() && it != calendar.name },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartspaceLayoutPreferences(
    smartspaceProvider: SmartspaceProvider,
    modifier: Modifier = Modifier,
) {
    val preferenceManager2 = preferenceManager2()
    val displayModeAdapter = preferenceManager2.smartspaceDisplayMode.getAdapter()
    val excludedSourcesAdapter = preferenceManager2.smartspaceSideBySideExcludedSources.getAdapter()
    val displayMode = displayModeAdapter.state.value
    val entries = remember {
        SmartspaceDisplayMode.entries.map { mode ->
            ListPreferenceEntry(value = mode, label = { stringResource(id = mode.labelResourceId) })
        }
    }

    Column(modifier = modifier) {
        PreferenceGroup(
            heading = stringResource(id = R.string.smartspace_display_mode_label),
            description = stringResource(id = R.string.smartspace_display_mode_stacked_description)
                .takeIf { displayMode == SmartspaceDisplayMode.STACKED },
            modifier = Modifier.padding(top = 8.dp),
        ) {
            ListPreference(
                adapter = displayModeAdapter,
                entries = entries,
                label = stringResource(id = R.string.smartspace_display_mode_label),
            )
        }
        val ownRowSources = smartspaceProvider.dataSources.filter { it.isAvailable && it.supportsOwnRow }
        if (ownRowSources.isNotEmpty()) {
            val ownRowAdapter = preferenceManager2.smartspaceOwnRowSources.getAdapter()
            val ownRow = ownRowAdapter.state.value
            PreferenceGroup(
                heading = stringResource(id = R.string.smartspace_own_row_heading),
                description = stringResource(id = R.string.smartspace_own_row_description),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                ownRowSources.forEach { source ->
                    key(source.sourceKey) {
                        SwitchPreference(
                            checked = source.sourceKey in ownRow,
                            onCheckedChange = { checked ->
                                ownRowAdapter.onChange(if (checked) ownRow + source.sourceKey else ownRow - source.sourceKey)
                            },
                            label = stringResource(id = source.providerName),
                        )
                    }
                }
            }
        }
        ExpandAndShrink(visible = displayMode == SmartspaceDisplayMode.SIDE_BY_SIDE) {
            PreferenceGroup(
                heading = stringResource(id = R.string.smartspace_side_by_side_heading),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                val excludedSources = excludedSourcesAdapter.state.value
                smartspaceProvider.dataSources
                    .asSequence()
                    .filter { it.isAvailable }
                    .forEach { source ->
                        key(source.sourceKey) {
                            SwitchPreference(
                                checked = source.sourceKey !in excludedSources,
                                onCheckedChange = { checked ->
                                    excludedSourcesAdapter.onChange(
                                        if (checked) excludedSources - source.sourceKey else excludedSources + source.sourceKey,
                                    )
                                },
                                label = stringResource(id = source.providerName),
                            )
                        }
                    }
            }
        }
    }
}

@Composable
fun SmartspaceProviderPreference(
    adapter: PreferenceAdapter<SmartspaceMode>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    val entries = remember {
        SmartspaceMode.values().map { mode ->
            ListPreferenceEntry(
                value = mode,
                label = { stringResource(id = mode.nameResourceId) },
                enabled = mode.isAvailable(context = context),
            )
        }.toList()
    }

    ListPreference(
        adapter = adapter,
        entries = entries,
        label = stringResource(id = R.string.smartspace_mode_label),
        modifier = modifier,
    )
}

@Composable
fun SmartspacePreview(
    modifier: Modifier = Modifier,
) {
    val themeRes = if (isSelectedThemeDark) R.style.AppTheme_Dark else R.style.AppTheme_DarkText
    val context = LocalContext.current
    val themedContext = remember(themeRes) { ContextThemeWrapper(context, themeRes) }

    PreferenceGroup(
        heading = stringResource(id = R.string.preview_label),
        modifier = modifier,
    ) {
        Surface(
            color = preferenceGroupColor(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            CompositionLocalProvider(LocalContext provides themedContext) {
                AndroidView(
                    factory = {
                        val view = SmartspaceViewContainer(it, previewMode = true)
                        val height = it.resources
                            .getDimensionPixelSize(R.dimen.enhanced_smartspace_height)
                        view.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, height)
                        view
                    },
                    modifier = Modifier.padding(
                        start = 8.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                )
            }
        }
        LaunchedEffect(key1 = null) {
            SmartspaceProvider.INSTANCE.get(context).startSetup(context as Activity)
        }
    }
}

@Composable
fun SmartspaceDateAndTimePreferences(
    modifier: Modifier = Modifier,
) {
    val preferenceManager2 = preferenceManager2()

    val calendarAdapter = preferenceManager2.smartspaceCalendar.getAdapter()
    val showDateAdapter = preferenceManager2.smartspaceShowDate.getAdapter()
    val showTimeAdapter = preferenceManager2.smartspaceShowTime.getAdapter()

    val calendarHasMinimumContent = !showDateAdapter.state.value || !showTimeAdapter.state.value
    val calendar = calendarAdapter.state.value

    PreferenceGroup(
        heading = stringResource(id = R.string.smartspace_date_and_time),
        modifier = modifier.padding(top = 8.dp),
    ) {
        val supportCustomizationFormat = calendar.formatCustomizationSupport
        ExpandAndShrink(visible = supportCustomizationFormat) {
            SwitchPreference(
                adapter = showDateAdapter,
                label = stringResource(id = R.string.smartspace_date),
                enabled = if (showDateAdapter.state.value) !calendarHasMinimumContent else true,
            )
        }
        ExpandAndShrink(visible = supportCustomizationFormat && showDateAdapter.state.value) {
            SmartspaceCalendarPreference()
        }
        ExpandAndShrink(visible = supportCustomizationFormat) {
            SwitchPreference(
                adapter = showTimeAdapter,
                label = stringResource(id = R.string.smartspace_time),
                enabled = if (showTimeAdapter.state.value) !calendarHasMinimumContent else true,
            )
        }
        ExpandAndShrink(visible = supportCustomizationFormat && showTimeAdapter.state.value) {
            SmartspaceTimeFormatPreference()
        }
    }
}

@Composable
fun SmartspaceTimeFormatPreference(
    modifier: Modifier = Modifier,
) {
    val entries = remember {
        SmartspaceTimeFormat.values().map { format ->
            ListPreferenceEntry(format) { stringResource(id = format.nameResourceId) }
        }
    }

    val adapter = preferenceManager2().smartspaceTimeFormat.getAdapter()

    ListPreference(
        adapter = adapter,
        entries = entries,
        label = stringResource(id = R.string.smartspace_time_format),
        modifier = modifier,
    )
}

@Composable
fun SmartspaceCalendarPreference(
    modifier: Modifier = Modifier,
) {
    val entries = remember {
        SmartspaceCalendar.values().map { calendar ->
            ListPreferenceEntry(calendar) { stringResource(id = calendar.nameResourceId) }
        }
    }

    val adapter = preferenceManager2().smartspaceCalendar.getAdapter()

    ListPreference(
        adapter = adapter,
        entries = entries,
        label = stringResource(id = R.string.smartspace_calendar),
        modifier = modifier,
    )
}

@Composable
fun SmartspacerSettings(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs2 = preferenceManager2()

    Column(modifier) {
        PreferenceGroup(
            heading = stringResource(id = R.string.smartspacer_settings),
        ) {
            SliderPreference(
                label = stringResource(R.string.maximum_number_of_targets),
                adapter = prefs2.smartspacerMaxCount.getAdapter(),
                valueRange = 5..15,
                step = 1,
            )
            ClickablePreference(label = stringResource(R.string.open_smartspacer_settings)) {
                val intent = context.packageManager.getLaunchIntentForPackage(
                    SmartspacerConstants.SMARTSPACER_PACKAGE_NAME,
                )
                context.startActivity(intent)
            }
        }
    }
}
