package app.lawnchair.icons

import android.content.Context
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import app.lawnchair.ui.preferences.components.controls.SwitchPreference

private const val PREFS = "dot_colors"
private const val PER_APP = "match_app_icon"

private fun dotPrefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** A soft shade of the app icon's colour for its notification dot, if switched on. */
object DotColors {
    @JvmStatic
    fun pick(c: Context, appColor: Int, fallback: Int): Int {
        if (!dotPrefs(c).getBoolean(PER_APP, false) || appColor == 0) return fallback
        return ColorUtils.blendARGB(appColor or 0xFF000000.toInt(), Color.WHITE, 0.55f)
    }
}

@Composable
fun DotColorPreference() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(dotPrefs(context).getBoolean(PER_APP, false)) }
    SwitchPreference(
        checked = on,
        onCheckedChange = {
            on = it
            dotPrefs(context).edit().putBoolean(PER_APP, it).apply()
        },
        label = "Match dot colour to app icon",
    )
}
