package app.lawnchair.theme.blur

import android.content.Context
import app.lawnchair.blur.GlassSurface
import app.lawnchair.blur.glassConfigFor
import app.lawnchair.preferences.PreferenceManager

/** Whether liquid glass is in use right now, read from the settings every time. */
object LiquidGlass {
    @Volatile
    var context: Context? = null

    @JvmStatic
    fun isOn(): Boolean {
        val c = context ?: return false
        if (!BlurTokens.isGlassEnabled(c)) return false
        val prefs = PreferenceManager.getInstance(c)
        return GlassSurface.values().any { prefs.glassConfigFor(it)?.liquidGlass == true }
    }
}
