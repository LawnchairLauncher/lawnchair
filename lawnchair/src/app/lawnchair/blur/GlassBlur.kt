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

package app.lawnchair.blur

import android.os.Build
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import dev.blurengine.mrsluffy.compose.blurSurface
import kotlin.random.Random

const val GLASS_STYLE_STANDARD = "standard"
const val GLASS_STYLE_LIQUID = "liquid_glass"

/** blur-engine needs API 29. Below that the existing blur code paths stay in use. */
val isGlassBlurSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

/** Liquid glass refraction and dispersion need an AGSL shader (API 33). The rim light works everywhere. */
val isGlassRefractionSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

enum class GlassSurface {
    SHEETS,
    FOLDERS,
    DOCK,
    SEARCH,
    DRAWER,
    POPUPS,
    WIDGETS,

    /** The wallpaper itself on the home screen, blurred behind the whole launcher window. */
    WALLPAPER,
}

/** Resolved glass settings for one surface. A null config means the old blur behaviour applies. */
data class GlassBlurConfig(
    val radiusDp: Int,
    /**
     * Cap on each surface's own background opacity. Glass keeps the surface's default color and
     * opacity, so translucent defaults stay as they are and opaque ones let the blur through.
     */
    val maxOpacity: Float,
    val liquidGlass: Boolean,
    val textureIntensity: Float,
)

fun PreferenceManager.isGlassSurfaceEnabled(surface: GlassSurface): Boolean = when (surface) {
    GlassSurface.SHEETS -> glassSurfaceSheets.get()
    GlassSurface.FOLDERS -> glassSurfaceFolders.get()
    GlassSurface.DOCK -> glassSurfaceDock.get()
    GlassSurface.SEARCH -> glassSurfaceSearch.get()
    GlassSurface.DRAWER -> glassSurfaceDrawer.get()
    GlassSurface.POPUPS -> glassSurfacePopups.get()
    GlassSurface.WIDGETS -> glassSurfaceWidgets.get()
    GlassSurface.WALLPAPER -> glassSurfaceWallpaper.get()
}

/**
 * Launcher surfaces blur through the window compositor (BackgroundBlurDrawable and window
 * background blur), which needs API 31. Below that they keep their normal drawables, so the
 * opacity caps and clear layers that assume a blur behind them don't apply either.
 */
val isLauncherGlassSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Whether [surface] can be glass on this device: settings sheets from API 29, the rest from 31. */
fun isGlassSupported(surface: GlassSurface): Boolean = if (surface == GlassSurface.SHEETS) isGlassBlurSupported else isLauncherGlassSupported

/** Non-Compose lookup, for Launcher3 views. */
fun PreferenceManager.glassConfigFor(surface: GlassSurface): GlassBlurConfig? {
    if (!isGlassSupported(surface) || !glassBlurEnabled.get() || !isGlassSurfaceEnabled(surface)) return null
    return GlassBlurConfig(
        radiusDp = glassBlurRadius.get(),
        maxOpacity = glassMaxOpacity.get() / 100f,
        liquidGlass = glassBlurStyle.get() == GLASS_STYLE_LIQUID,
        textureIntensity = if (glassTextureEnabled.get()) glassTextureIntensity.get() / 100f else 0f,
    )
}

/** Compose lookup. Reads through the preference adapters so the UI updates when a setting changes. */
@Composable
fun rememberGlassConfig(surface: GlassSurface): GlassBlurConfig? {
    val prefs = preferenceManager()
    val enabled = prefs.glassBlurEnabled.getAdapter().state.value
    val surfaceEnabled = when (surface) {
        GlassSurface.SHEETS -> prefs.glassSurfaceSheets
        GlassSurface.FOLDERS -> prefs.glassSurfaceFolders
        GlassSurface.DOCK -> prefs.glassSurfaceDock
        GlassSurface.SEARCH -> prefs.glassSurfaceSearch
        GlassSurface.DRAWER -> prefs.glassSurfaceDrawer
        GlassSurface.POPUPS -> prefs.glassSurfacePopups
        GlassSurface.WIDGETS -> prefs.glassSurfaceWidgets
        GlassSurface.WALLPAPER -> prefs.glassSurfaceWallpaper
    }.getAdapter().state.value
    val radius = prefs.glassBlurRadius.getAdapter().state.value
    val maxOpacity = prefs.glassMaxOpacity.getAdapter().state.value
    val style = prefs.glassBlurStyle.getAdapter().state.value
    val textureOn = prefs.glassTextureEnabled.getAdapter().state.value
    val texture = prefs.glassTextureIntensity.getAdapter().state.value
    if (!isGlassSupported(surface) || !enabled || !surfaceEnabled) return null
    return GlassBlurConfig(
        radiusDp = radius,
        maxOpacity = maxOpacity / 100f,
        liquidGlass = style == GLASS_STYLE_LIQUID,
        textureIntensity = if (textureOn) texture / 100f else 0f,
    )
}

/**
 * Draws blur-engine glass behind this element, then the optional grain texture on top.
 *
 * [tint] keeps its own alpha, capped at the configured maximum opacity.
 *
 * [progress] is read while drawing, so animating it does not recompose.
 */
fun Modifier.glassBlur(
    config: GlassBlurConfig,
    tint: Color,
    cornerRadius: Dp = 0.dp,
    source: View? = null,
    progress: () -> Float = { 1f },
): Modifier = this
    .blurSurface {
        this.source = source
        this.radius = config.radiusDp.dp
        tint(tint.copy(alpha = minOf(tint.alpha, config.maxOpacity)))
        this.progress = progress()
        if (cornerRadius > 0.dp) cornerRadius(cornerRadius)
        if (config.liquidGlass) {
            saturation = 1.3f
            glass(
                refraction = 14.dp,
                edgeWidth = 20.dp,
                dispersion = 0.35f,
                highlight = 0.8f,
                gloss = 0.16f,
            )
        }
    }
    .glassTexture(config.textureIntensity, progress)

/** Tiled film grain. [intensity] is 0..1 and 0 draws nothing. */
fun Modifier.glassTexture(intensity: Float, progress: () -> Float = { 1f }): Modifier {
    if (intensity <= 0f) return this
    return drawWithCache {
        val brush = ShaderBrush(ImageShader(GlassNoise.bitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
        onDrawBehind {
            drawRect(brush = brush, alpha = (intensity * progress()).coerceIn(0f, 1f))
        }
    }
}

/** A small tileable black and white noise bitmap. Black and white grains balance out, so the overlay does not shift brightness. */
object GlassNoise {
    private const val SIZE = 128

    val bitmap: android.graphics.Bitmap by lazy {
        val random = Random(SEED)
        val pixels = IntArray(SIZE * SIZE) {
            val alpha = random.nextInt(256)
            val channel = if (random.nextBoolean()) 255 else 0
            (alpha shl 24) or (channel shl 16) or (channel shl 8) or channel
        }
        android.graphics.Bitmap.createBitmap(pixels, SIZE, SIZE, android.graphics.Bitmap.Config.ARGB_8888)
    }

    private const val SEED = 20260101
}
