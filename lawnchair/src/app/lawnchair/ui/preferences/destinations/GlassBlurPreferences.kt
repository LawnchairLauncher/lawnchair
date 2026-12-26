/*
 * Copyright 2026, Lawnchair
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

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lawnchair.blur.GLASS_STYLE_LIQUID
import app.lawnchair.blur.GLASS_STYLE_STANDARD
import app.lawnchair.blur.hasCompositorBlur
import app.lawnchair.blur.isGlassBlurSupported
import app.lawnchair.blur.isLauncherGlassSupported
import app.lawnchair.blur.isLiveWallpaper
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.WallpaperAccessPermissionDialog
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.MainSwitchPreference
import app.lawnchair.ui.preferences.components.controls.SliderPreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.controls.WarningPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.util.FileAccessManager
import app.lawnchair.util.FileAccessState
import com.android.launcher3.R

@Composable
fun GlassBlurPreferences(
    modifier: Modifier = Modifier,
) {
    val prefs = preferenceManager()

    PreferenceLayout(
        label = stringResource(id = R.string.glass_blur_label),
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        if (!isGlassBlurSupported) {
            WarningPreference(
                text = stringResource(id = R.string.glass_blur_unsupported),
                modifier = Modifier.padding(horizontal = 16.dp),
                standalone = true,
            )
        }

        MainSwitchPreference(
            adapter = prefs.glassBlurEnabled.getAdapter(),
            label = stringResource(id = R.string.glass_blur_enable),
            enabled = isGlassBlurSupported,
        ) {
            val styleAdapter = prefs.glassBlurStyle.getAdapter()
            val textureAdapter = prefs.glassTextureEnabled.getAdapter()

            PreferenceGroup(
                heading = stringResource(id = R.string.style),
                description = stringResource(id = R.string.glass_blur_max_opacity_description),
            ) {
                ListPreference(
                    adapter = styleAdapter,
                    entries = glassStyleEntries,
                    label = stringResource(id = R.string.glass_blur_style_label),
                    description = if (styleAdapter.state.value == GLASS_STYLE_LIQUID) {
                        stringResource(id = R.string.glass_blur_style_liquid_note)
                    } else {
                        null
                    },
                )
                SliderPreference(
                    label = stringResource(id = R.string.glass_blur_radius),
                    adapter = prefs.glassBlurRadius.getAdapter(),
                    step = 2,
                    valueRange = 4..64,
                    showUnit = "dp",
                )
                SliderPreference(
                    label = stringResource(id = R.string.glass_blur_max_opacity),
                    adapter = prefs.glassMaxOpacity.getAdapter(),
                    step = 5,
                    valueRange = 5..100,
                    showUnit = "%",
                )
            }

            PreferenceGroup(heading = stringResource(id = R.string.glass_texture_label)) {
                SwitchPreference(
                    adapter = textureAdapter,
                    label = stringResource(id = R.string.glass_texture_enable),
                    description = stringResource(id = R.string.glass_texture_enable_description),
                )
                ExpandAndShrink(visible = textureAdapter.state.value) {
                    SliderPreference(
                        label = stringResource(id = R.string.glass_texture_intensity),
                        adapter = prefs.glassTextureIntensity.getAdapter(),
                        step = 5,
                        valueRange = 5..60,
                        showUnit = "%",
                    )
                }
            }

            PreferenceGroup(
                heading = stringResource(id = R.string.glass_surfaces_label),
                description = stringResource(id = R.string.glass_blur_system_note),
            ) {
                SwitchPreference(
                    adapter = prefs.glassSurfaceWallpaper.getAdapter(),
                    label = stringResource(id = R.string.glass_surface_wallpaper),
                    description = stringResource(id = R.string.glass_surface_wallpaper_description),
                    enabled = isLauncherGlassSupported,
                )
                SmootherHomeBlurPreference()
                SwitchPreference(
                    adapter = prefs.glassSurfaceDock.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_dock),
                    description = stringResource(id = R.string.glass_surface_dock_description),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfaceSearch.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_search),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfaceFolders.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_folders),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfacePopups.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_popups),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfaceWidgets.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_widgets),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfaceDrawer.getAdapter(),
                    enabled = isLauncherGlassSupported,
                    label = stringResource(id = R.string.glass_surface_drawer),
                    description = stringResource(id = R.string.glass_surface_drawer_description),
                )
                SwitchPreference(
                    adapter = prefs.glassSurfaceSheets.getAdapter(),
                    label = stringResource(id = R.string.glass_surface_sheets),
                )
            }
        }
    }
}

/**
 * Offers wallpaper access when a home screen surface is glass. With it, the launcher blurs the
 * static wallpaper once itself (HomeBackdrop) instead of the compositor blurring every frame.
 */
@Composable
private fun SmootherHomeBlurPreference() {
    if (!isLauncherGlassSupported) return
    val prefs = preferenceManager()
    val context = LocalContext.current
    // Without compositor blur (Android 10 and 11, or a device without window blur), the copy is
    // the only way launcher glass can blur, so every launcher surface needs the access.
    val noWindowBlur = remember { !hasCompositorBlur() }
    val launcherGlass = listOfNotNull(
        prefs.glassSurfaceWallpaper,
        prefs.glassSurfaceDock,
        prefs.glassSurfaceSearch,
        prefs.glassSurfaceFolders,
        prefs.glassSurfaceDrawer,
        prefs.glassSurfacePopups.takeIf { noWindowBlur },
        prefs.glassSurfaceWidgets.takeIf { noWindowBlur },
    ).any { it.getAdapter().state.value }
    val fileAccessManager = remember { FileAccessManager.getInstance(context) }
    val wallpaperAccess by fileAccessManager.wallpaperAccessState.collectAsStateWithLifecycle()
    val allFilesAccess by fileAccessManager.allFilesAccessState.collectAsStateWithLifecycle()
    var showDialog by remember { mutableStateOf(false) }
    var liveWallpaper by remember { mutableStateOf(isLiveWallpaper(refresh = true)) }
    LifecycleResumeEffect(Unit) {
        fileAccessManager.refresh()
        liveWallpaper = isLiveWallpaper(refresh = true)
        onPauseOrDispose { }
    }

    // Without the compositor, only the copy of a static wallpaper can be blurred.
    ExpandAndShrink(visible = launcherGlass && noWindowBlur && liveWallpaper) {
        WarningPreference(text = stringResource(id = R.string.glass_live_wallpaper_unsupported))
    }
    ExpandAndShrink(visible = launcherGlass && wallpaperAccess == FileAccessState.Denied && !(noWindowBlur && liveWallpaper)) {
        ClickablePreference(
            label = stringResource(
                id = if (noWindowBlur) R.string.glass_wallpaper_access_label else R.string.glass_smoother_home_label,
            ),
            subtitle = stringResource(
                id = if (noWindowBlur) {
                    R.string.glass_wallpaper_access_required_description
                } else {
                    R.string.glass_smoother_home_description
                },
            ),
            onClick = { showDialog = true },
        )
    }
    if (showDialog) {
        WallpaperAccessPermissionDialog(
            managedFilesChecked = allFilesAccess != FileAccessState.Denied,
            onDismiss = { showDialog = false },
            onPermissionRequest = { fileAccessManager.refresh() },
        )
    }
}

private val glassStyleEntries = listOf(
    ListPreferenceEntry(GLASS_STYLE_STANDARD) { stringResource(id = R.string.glass_blur_style_standard) },
    ListPreferenceEntry(GLASS_STYLE_LIQUID) { stringResource(id = R.string.glass_blur_style_liquid) },
)
