/*
 * Copyright 2024, Lawnchair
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

package app.lawnchair.ui.preferences.destinations.icons

import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lawnchair.preferences.PreferenceAdapter
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalPreferenceInteractor
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.components.layout.ProvideDescriptionTextStyle
import app.lawnchair.ui.preferences.components.reorderable.ReorderableDragHandle
import app.lawnchair.ui.preferences.components.reorderable.ReorderablePreferenceGroup
import app.lawnchair.ui.util.addIf
import app.lawnchair.util.Constants
import app.lawnchair.util.getThemedIconPacksInstalled
import app.lawnchair.util.isPackageInstalled
import com.android.launcher3.R
import com.android.launcher3.util.painterResource
import sh.calvin.reorderable.ReorderableListItemScope

enum class ThemedIconsState(
    @StringRes val labelResourceId: Int,
    val themedIcons: Boolean = true,
    val drawerThemedIcons: Boolean = false,
) {
    Off(labelResourceId = R.string.themed_icons_off_label, themedIcons = false),
    Home(labelResourceId = R.string.themed_icons_home_label),
    HomeAndDrawer(
        labelResourceId = R.string.themed_icons_home_and_drawer_label,
        drawerThemedIcons = true,
    ),
    ;

    companion object {
        fun getForSettings(
            themedIcons: Boolean,
            drawerThemedIcons: Boolean,
        ) = entries.find {
            it.themedIcons == themedIcons && it.drawerThemedIcons == drawerThemedIcons
        } ?: Off
    }
}

enum class ThemedIconSource {
    SupportedApps,
    ThemedIconPack,
    ;

    companion object {
        fun getForSettings(
            prioritizeThemedIconSource: Boolean,
        ) = if (prioritizeThemedIconSource) {
            listOf(
                ThemedIconPack,
                SupportedApps,
            )
        } else {
            defaultOrder
        }

        fun saveSettings(
            list: List<ThemedIconSource>,
            onSave: (Boolean) -> Unit,
        ) {
            require(list.size == defaultOrder.size)
            require(list.toSet() == defaultOrder.toSet())

            onSave(list.first() == ThemedIconPack)
        }

        val defaultOrder = listOf(
            SupportedApps,
            ThemedIconPack,
        )
    }
}

@Composable
fun ThemedIconsPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val packageManager = context.packageManager

    val prefs = preferenceManager()
    val themedIconsAdapter = prefs.themedIcons.getAdapter()
    val drawerThemedIconsAdapter = prefs.drawerThemedIcons.getAdapter()
    val themedIconPackAdapter = prefs.themedIconPackPackage.getAdapter()
    val forceMonochromeAdapter = prefs.forceIconMonochrome.getAdapter()
    val useAppThemedIcons = prefs.useAppThemedIcons.getAdapter()
    val prioritizeThemedIconSourceAdapter = prefs.prioritizeThemedIconSource.getAdapter()

    val currentState = ThemedIconsState.getForSettings(
        themedIcons = themedIconsAdapter.state.value,
        drawerThemedIcons = drawerThemedIconsAdapter.state.value,
    )

    val themedIconSources = ThemedIconSource.getForSettings(
        prioritizeThemedIconSource = prioritizeThemedIconSourceAdapter.state.value,
    )

    val preferenceInteractor = LocalPreferenceInteractor.current
    val themedIconPacks by preferenceInteractor.themedIconPacks.collectAsStateWithLifecycle()

    val themedIconPackEntries = themedIconPacks.map { item ->
        ListPreferenceEntry(
            value = item.packageName,
            label = { item.name },
        )
    }

    val themedIconPacksAvailable = packageManager
        .getThemedIconPacksInstalled(context)
        .any { packageManager.isPackageInstalled(it) } ||
        packageManager
            .isPackageInstalled(Constants.LAWNICONS_PACKAGE_NAME)

    PreferenceLayout(
        label = stringResource(id = R.string.themed_icon_title),
        modifier = modifier,
    ) {
        PreferenceGroup {
            ThemedIconsState.entries.forEach { state ->
                PreferenceTemplate(
                    title = { Text(text = stringResource(id = state.labelResourceId)) },
                    startWidget = {
                        RadioButton(
                            selected = currentState == state,
                            onClick = null,
                        )
                    },
                    onClick = {
                        themedIconsAdapter.onChange(newValue = state.themedIcons)
                        drawerThemedIconsAdapter.onChange(newValue = state.drawerThemedIcons)
                    },
                )
            }
        }

        PreferenceTemplate(
            title = {
                ProvideDescriptionTextStyle {
                    Text(
                        text = stringResource(id = R.string.themed_icons_description),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            startWidget = {
                Icon(
                    painter = painterResource(R.drawable.info_24px),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            },
            colors = ListItemDefaults.colors().copy(
                containerColor = Color.Transparent,
                selectedContainerColor = Color.Unspecified,
            ),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Crossfade(currentState != ThemedIconsState.Off) { themedIconsEnabled ->
            if (themedIconsEnabled) {
                Column {
                    val fallbackEnabled = !forceMonochromeAdapter.state.value
                    val hasPack = themedIconPackAdapter.state.value.isNotEmpty()
                    ReorderablePreferenceGroup(
                        label = stringResource(R.string.what_to_apply_first),
                        items = themedIconSources,
                        defaultList = ThemedIconSource.defaultOrder,
                        allowReorder = fallbackEnabled,
                        onOrderChange = { list ->
                            if (fallbackEnabled) {
                                ThemedIconSource.saveSettings(
                                    list = list,
                                    onSave = { prioritizeThemedIconSourceAdapter.onChange(it) },
                                )
                            }
                        },
                        showReset = false,
                    ) { item, _, _ ->
                        when (item) {
                            ThemedIconSource.SupportedApps -> {
                                SystemThemedIconsSwitch(
                                    checked = !hasPack || useAppThemedIcons.state.value,
                                    onCheckedChange = useAppThemedIcons::onChange,
                                    enabled = fallbackEnabled && hasPack,
                                    allowReorder = fallbackEnabled,
                                )
                            }

                            ThemedIconSource.ThemedIconPack -> {
                                ThemedIconPackList(
                                    themedIconPackAdapter,
                                    themedIconPackEntries,
                                    fallbackEnabled,
                                    themedIconPacks,
                                    themedIconPacksAvailable,
                                )
                            }
                        }
                    }

                    PreferenceGroup(heading = stringResource(id = R.string.style)) {
                        SwitchPreference(
                            adapter = forceMonochromeAdapter,
                            label = stringResource(id = R.string.enforce_themed_icons_title),
                            description = stringResource(id = R.string.enforce_themed_icons_description),
                        )
                        SwitchPreference(
                            adapter = prefs.transparentIconBackground.getAdapter(),
                            label = stringResource(id = R.string.transparent_background_icons_label),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReorderableListItemScope.SystemThemedIconsSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
    allowReorder: Boolean,
) {
    PreferenceTemplate(
        contentModifier = Modifier
            .fillMaxHeight(),
        title = { Text(text = stringResource(R.string.themed_icons_system)) },
        onClick = if (enabled) ({ onCheckedChange(!checked) }) else null,
        startWidget = {
            ReorderableDragHandle(this, isDraggable = allowReorder)
        },
        endWidget = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                thumbContent = {
                    Icon(
                        imageVector = if (checked) Icons.Filled.Check else Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(SwitchDefaults.IconSize),
                    )
                },
            )
        },
    )
}

@Composable
private fun ReorderableListItemScope.ThemedIconPackList(
    themedIconPackAdapter: PreferenceAdapter<String>,
    themedIconPackEntries: List<ListPreferenceEntry<String>>,
    fallbackEnabled: Boolean,
    themedIconPacks: List<IconPackInfo>,
    themedIconPacksAvailable: Boolean,
) {
    if (themedIconPacksAvailable) {
        ListPreference(
            value = themedIconPackAdapter.state.value,
            onValueChange = { themedIconPackAdapter.onChange(it) },
            entries = themedIconPackEntries,
            label = stringResource(id = R.string.themed_icons_source_title),
            enabled = fallbackEnabled,
            startWidget = {
                ReorderableDragHandle(this, isDraggable = fallbackEnabled)
            },
            endWidget = {
                themedIconPacks.firstOrNull { it.packageName == themedIconPackAdapter.state.value }
                    .let {
                        if (it?.icon !== null) {
                            Image(
                                painter = painterResource(it.icon),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(42.dp)
                                    .addIf(!fallbackEnabled) {
                                        alpha(0.38f)
                                    },
                            )
                        }
                    }
            },
        )
    } else {
        PreferenceTemplate(
            title = {
                Text(stringResource(R.string.themed_icons_source_title))
            },
            description = {
                Text(stringResource(R.string.lawnicons_not_installed_description))
            },
            enabled = false,
            startWidget = {
                ReorderableDragHandle(this, isDraggable = false)
            },
        )
    }
}
