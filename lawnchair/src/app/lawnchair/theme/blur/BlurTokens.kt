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

package app.lawnchair.theme.blur

import android.content.Context
import android.graphics.Color
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils
import app.lawnchair.blur.GlassNoise
import app.lawnchair.blur.GlassSurface
import app.lawnchair.blur.glassConfigFor
import app.lawnchair.blur.isLauncherGlassSupported
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.theme.ResourceToken
import app.lawnchair.theme.UiColorMode
import app.lawnchair.theme.drawable.DrawableToken
import app.lawnchair.theme.drawable.NewDrawable
import app.lawnchair.theme.drawable.mutate
import dev.kdrag0n.monet.theme.ColorScheme

/**
 * Wraps a [GradientDrawable] token. When Glass & blur is on for [surface], it resolves to a
 * [GlassDrawable] with the same shape, color and opacity; otherwise to the original drawable.
 *
 * Components keep resolving the token as before, so switching a surface to glass needs no
 * change at the call site.
 */
data class BlurDrawableToken(
    private val token: DrawableToken<GradientDrawable>,
    private val surface: GlassSurface,
    private val blurWindowContent: Boolean = false,
    private val homeBackdrop: Boolean = false,
) : DrawableToken<GradientDrawable> {

    override fun resolve(context: Context, scheme: ColorScheme, uiColorMode: UiColorMode): GradientDrawable {
        val drawable = token.resolve(context, scheme, uiColorMode)
        val glass = PreferenceManager.getInstance(context).glassConfigFor(surface) ?: return drawable
        return GlassDrawable(glass, context.resources.displayMetrics.density).apply {
            copyShapeFrom(drawable)
            setBlurWindowContent(blurWindowContent)
            setUseHomeBackdrop(homeBackdrop)
        }
    }
}

/** Blur radius, in pixels, of the system depth blur behind [surface]. */
data class BlurRadiusToken(
    private val surface: GlassSurface,
    private val defaultRadius: (Context) -> Int,
) : ResourceToken<Int> {

    override fun resolve(context: Context, scheme: ColorScheme, uiColorMode: UiColorMode): Int {
        val glass = PreferenceManager.getInstance(context).glassConfigFor(surface)
            ?: return defaultRadius(context)
        return Math.round(glass.radiusDp * context.resources.displayMetrics.density)
    }
}

/**
 * A glass surface with its own blur, when Glass & blur is on for [surface]. It keeps the token's
 * color and opacity; opaque colors are capped at the maximum opacity setting.
 */
fun DrawableToken<GradientDrawable>.withBlur(surface: GlassSurface) = BlurDrawableToken(this, surface)

/**
 * Like [withBlur], for surfaces that float over launcher content (popups, folders, sheets): the
 * icons and widgets behind them are blurred into the glass along with the wallpaper.
 */
fun DrawableToken<GradientDrawable>.withContentBlur(surface: GlassSurface) = BlurDrawableToken(this, surface, blurWindowContent = true)

/**
 * Like [withBlur], for surfaces that sit over the home wallpaper (dock, search bars, folder
 * icons). They draw the launcher's own blurred wallpaper ([HomeBackdrop]) when it is ready, so
 * the compositor doesn't blur while the home screen scrolls.
 */
fun DrawableToken<GradientDrawable>.withHomeBlur(surface: GlassSurface) = BlurDrawableToken(this, surface, homeBackdrop = true)

/**
 * A background inside a glass surface (rows, cards, tab bars, search boxes). It gets no blur of
 * its own, so glass never stacks, but its opacity is capped so the parent's blur shows through.
 */
fun <T : Drawable> DrawableToken<T>.asGlassLayer(surface: GlassSurface) = mutate { context, _, _ ->
    val glass = PreferenceManager.getInstance(context).glassConfigFor(surface) ?: return@mutate
    capOpacity(this, glass.maxOpacity)
}

/** Caps [drawable]'s fill opacity, through its color for shapes or its alpha otherwise. */
private fun capOpacity(drawable: Drawable, maxOpacity: Float) {
    val max = Math.round(maxOpacity * 255)
    if (drawable is GradientDrawable) {
        val color = drawable.color?.defaultColor ?: return
        drawable.setColor(ColorUtils.setAlphaComponent(color, minOf(Color.alpha(color), max)))
    } else {
        drawable.alpha = minOf(drawable.alpha, max)
    }
}

object BlurTokens {

    @JvmField
    val DockBackground = NewDrawable { _, _, _ -> GradientDrawable() }
        .withHomeBlur(GlassSurface.DOCK)

    @JvmField
    val SearchBarBackground = NewDrawable { _, _, _ -> GradientDrawable() }
        .withHomeBlur(GlassSurface.SEARCH)

    /**
     * The closed folder icon. Same switch as the open folder panel. Drag previews move without
     * redrawing, so they turn the home backdrop off and use the compositor blur.
     */
    @JvmField
    val FolderPreviewBackground = NewDrawable { _, _, _ -> GradientDrawable() }
        .withHomeBlur(GlassSurface.FOLDERS)

    /**
     * [color] as a layer inside a glass surface: unchanged when glass is off, otherwise its opacity
     * is capped at the maximum opacity so the surface's blur shows through. No blur of its own.
     */
    @JvmStatic
    fun glassLayerColor(context: Context, surface: GlassSurface, color: Int): Int {
        val glass = PreferenceManager.getInstance(context).glassConfigFor(surface) ?: return color
        val max = Math.round(glass.maxOpacity * 255)
        return ColorUtils.setAlphaComponent(color, minOf(Color.alpha(color), max))
    }

    /** Whether Glass & blur is on for [surface]. */
    @JvmStatic
    fun isGlass(context: Context, surface: GlassSurface): Boolean = PreferenceManager.getInstance(context).glassConfigFor(surface) != null

    /** Whether Glass & blur is on and supported here. */
    @JvmStatic
    fun isGlassEnabled(context: Context): Boolean = isLauncherGlassSupported && PreferenceManager.getInstance(context).glassBlurEnabled.get()

    /**
     * Whether there is a blur behind the drawer, recents, folders and widget picker. With Glass
     * & blur off it's Launcher3's default; with it on, its drawer surface switch decides.
     */
    @JvmStatic
    fun isDepthBlurEnabled(context: Context): Boolean {
        val prefs = PreferenceManager.getInstance(context)
        val glassActive = isLauncherGlassSupported && prefs.glassBlurEnabled.get()
        return !glassActive || prefs.glassConfigFor(GlassSurface.DRAWER) != null
    }

    /** The Glass & blur radius drives the depth (wallpaper) blur of the drawer, recents and folders. */
    @JvmStatic
    fun depthBlurRadius(context: Context, defaultRadiusPx: Int): Int = BlurRadiusToken(GlassSurface.DRAWER) { defaultRadiusPx }.resolve(context)

    /**
     * Blur radius, in pixels, that the wallpaper keeps on the home screen, or 0 when the wallpaper
     * surface is off. Only the wallpaper behind the launcher window is blurred, not its content.
     */
    @JvmStatic
    fun homeWallpaperBlurRadius(context: Context): Int = BlurRadiusToken(GlassSurface.WALLPAPER) { 0 }.resolve(context)

    /** Grain over the blurred home wallpaper, drawn behind icons and widgets, or null when off. */
    @JvmStatic
    fun homeWallpaperTexture(context: Context): Drawable? {
        val glass = PreferenceManager.getInstance(context).glassConfigFor(GlassSurface.WALLPAPER) ?: return null
        if (glass.textureIntensity <= 0f) return null
        return BitmapDrawable(context.resources, GlassNoise.bitmap).apply {
            setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            alpha = Math.round(glass.textureIntensity.coerceIn(0f, 1f) * 255)
        }
    }
}
