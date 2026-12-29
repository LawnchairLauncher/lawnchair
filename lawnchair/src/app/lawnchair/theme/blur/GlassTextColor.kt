package app.lawnchair.theme.blur

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.drawable.VectorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState

object GlassTextColor {
    @JvmStatic
    fun isLiquid(popup: ViewGroup) = findGlass(popup) != null && GlassDrawable.isLiquidActive()

    @JvmStatic
    fun apply(popup: ViewGroup) {
        popup.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                popup.viewTreeObserver.removeOnPreDrawListener(this)
                update(popup)
                return true
            }
        })
    }

    private fun update(popup: ViewGroup) {
        val glass = findGlass(popup) ?: return
        var c: Context? = popup.context
        while (c is ContextWrapper && c !is Launcher) c = c.baseContext
        // Over the app drawer the wallpaper isn't what's behind, so keep the theme colours.
        if ((c as? Launcher)?.isInState(LauncherState.ALL_APPS) == true) return
        val parent = popup.parent as? View ?: return
        val origin = IntArray(2)
        parent.getLocationInWindow(origin)
        val wall = HomeBackdrop.current()?.luminance(
            origin[0] + popup.x,
            origin[1] + popup.y,
            popup.width.toFloat(),
            popup.height.toFloat(),
        ) ?: wallpaperGuess(popup.context)
        val dark = glass.backgroundLuminance(wall) > 0.55f
        val color = if (dark) 0xFF1B1B1F.toInt() else 0xFFFFFFFF.toInt()
        val shadow = if (dark) 0x40FFFFFF else 0x40000000
        paint(popup, color, shadow)
    }

    private fun wallpaperGuess(c: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0.4f
        val colors = WallpaperManager.getInstance(c)
            .getWallpaperColors(WallpaperManager.FLAG_SYSTEM) ?: return 0.4f
        val light = colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
        return if (light) 0.75f else 0.3f
    }

    private fun findGlass(v: View): GlassDrawable? {
        (v.background as? GlassDrawable)?.let { return it }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findGlass(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun paint(v: View, color: Int, shadow: Int) {
        val tint = ColorStateList.valueOf(color)
        if (v is TextView) {
            v.setTextColor(color)
            v.setShadowLayer(3 * v.resources.displayMetrics.density, 0f, 0f, shadow)
        }
        // Only plain symbols are tinted; app icons keep their colours.
        if (v is ImageView && v.drawable is VectorDrawable) v.imageTintList = tint
        if (v.background is VectorDrawable) v.backgroundTintList = tint
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) paint(v.getChildAt(i), color, shadow)
        }
    }
}
