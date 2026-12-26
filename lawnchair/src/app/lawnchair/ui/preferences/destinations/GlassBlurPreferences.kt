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

import android.os.Build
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
import app.lawnchair.blur.LiveWallpaperCapture
import app.lawnchair.blur.hasCompositorBlur
import app.lawnchair.blur.isGlassBlurSupported
import app.lawnchair.blur.isLauncherGlassSupported
import app.lawnchair.blur.isLiveWallpaper
import app.lawnchair.preferences.PreferenceManager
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

/**
 * Glass & blur settings, in the order a user needs them: what the wallpaper needs before glass
 * can blur it (only when something is missing), how glass looks, then where it applies.
 */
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
            GlassWallpaperGroup(prefs)
            GlassStyleGroup(prefs)
            GlassHomeScreenGroup(prefs)
            GlassPanelsGroup(prefs)
        }
    }
}

/** How glass looks: the blur, how much of each surface's color stays, and the grain. */
@Composable
private fun GlassStyleGroup(prefs: PreferenceManager) {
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
}

/** Glass over the home screen wallpaper. */
@Composable
private fun GlassHomeScreenGroup(prefs: PreferenceManager) {
    PreferenceGroup(
        heading = stringResource(id = R.string.home_screen_label),
        description = stringResource(id = R.string.glass_blur_system_note),
    ) {
        SwitchPreference(
            adapter = prefs.glassSurfaceWallpaper.getAdapter(),
            label = stringResource(id = R.string.glass_surface_wallpaper),
            description = stringResource(id = R.string.glass_surface_wallpaper_description),
            enabled = isLauncherGlassSupported,
        )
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
    }
}

/** Glass on what opens over the home screen: menus, pickers, the drawer and sheets. */
@Composable
private fun GlassPanelsGroup(prefs: PreferenceManager) {
    PreferenceGroup(heading = stringResource(id = R.string.glass_panels_label)) {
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

/**
 * What glass needs from the wallpaper, shown only while something is missing. Without the
 * compositor blur, launcher glass blurs its own copy of the wallpaper: a static one needs
 * wallpaper access, and a live one a Shizuku capture. With the compositor, the copy is optional
 * and only makes the home screen smoother (HomeBackdrop).
 */
@Composable
private fun GlassWallpaperGroup(prefs: PreferenceManager) {
    if (!isLauncherGlassSupported) return
    val context = LocalContext.current
    // Android 10 and 11, or a device without window blur.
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
    var shizukuRunning by remember { mutableStateOf(LiveWallpaperCapture.isShizukuRunning()) }
    LifecycleResumeEffect(Unit) {
        fileAccessManager.refresh()
        liveWallpaper = isLiveWallpaper(refresh = true)
        shizukuRunning = LiveWallpaperCapture.isShizukuRunning()
        onPauseOrDispose { }
    }

    val showCapture = launcherGlass && noWindowBlur && liveWallpaper
    val showAccess = launcherGlass && wallpaperAccess == FileAccessState.Denied && !showCapture
    ExpandAndShrink(visible = showCapture || showAccess) {
        PreferenceGroup(heading = stringResource(id = R.string.wallpaper)) {
            if (showCapture) {
                LiveWallpaperCaptureSettings(prefs, shizukuRunning)
            } else {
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
        }
    }
    if (showDialog) {
        WallpaperAccessPermissionDialog(
            managedFilesChecked = allFilesAccess != FileAccessState.Denied,
            onDismiss = { showDialog = false },
            onPermissionRequest = { fileAccessManager.refresh() },
        )
    }
}

/** The Shizuku capture of a live wallpaper, its frame rate, and why it's needed while it's off. */
@Composable
private fun LiveWallpaperCaptureSettings(prefs: PreferenceManager, shizukuRunning: Boolean) {
    val context = LocalContext.current
    val capture = prefs.glassLiveWallpaperCapture.getAdapter()
    val on = capture.state.value
    ExpandAndShrink(visible = !on) {
        WarningPreference(text = stringResource(id = R.string.glass_live_wallpaper_unsupported))
    }
    SwitchPreference(
        checked = on,
        onCheckedChange = { checked ->
            when {
                !checked -> {
                    capture.onChange(false)
                    LiveWallpaperCapture.disconnect()
                }

                LiveWallpaperCapture.hasPermission() -> capture.onChange(true)

                // The result turns the setting on.
                else -> LiveWallpaperCapture.requestPermission()
            }
        },
        label = stringResource(id = R.string.glass_live_wallpaper_capture_label),
        description = stringResource(
            id = if (shizukuRunning || on) {
                R.string.glass_live_wallpaper_capture_description
            } else {
                R.string.glass_live_wallpaper_capture_no_shizuku
            },
        ),
        enabled = shizukuRunning || on,
    )
    // Frame by frame needs API 31; below it the capture runs twice a second.
    ExpandAndShrink(visible = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val entries = remember {
            listOf(
                ListPreferenceEntry(0) { stringResource(id = R.string.glass_live_wallpaper_fps_display) },
            ) + LiveWallpaperCapture.frameRateChoices(context).map { fps ->
                ListPreferenceEntry(fps) { stringResource(id = R.string.glass_live_wallpaper_fps_value, fps) }
            }
        }
        ListPreference(
            adapter = prefs.glassLiveWallpaperFps.getAdapter(),
            entries = entries,
            // No description, so the row shows the chosen rate.
            label = stringResource(id = R.string.glass_live_wallpaper_fps_label),
        )
    }
}

private val glassStyleEntries = listOf(
    ListPreferenceEntry(GLASS_STYLE_STANDARD) { stringResource(id = R.string.glass_blur_style_standard) },
    ListPreferenceEntry(GLASS_STYLE_LIQUID) { stringResource(id = R.string.glass_blur_style_liquid) },
)
