package app.lawnchair.smartspace

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import com.android.launcher3.R

private const val PREFS = "stacked_clock"
private const val ENABLED = "enabled"

private fun layoutPrefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** Large centred clock, with the date and weather on the line below. */
fun applyStackedLayout(card: LinearLayout) {
    val context = card.context
    if (!layoutPrefs(context).getBoolean(ENABLED, false)) return
    val date = card.findViewById<TextView>(R.id.date) ?: return
    val weather = card.findViewById<View>(R.id.smartspace_subtitle_group) ?: return
    val weatherText = card.findViewById<TextView>(R.id.subtitle_text)
    val original = date.parent as? ViewGroup ?: return

    fun wrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    val clock = TextClock(context).apply {
        format12Hour = "h:mm a"
        format24Hour = "H:mm"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
        setTextColor(date.textColors)
        setShadowLayer(8f, 0f, 2f, 0x55000000)
        includeFontPadding = false
    }
    val divider = TextView(context).apply {
        text = "  |  "
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(date.textColors)
    }

    original.removeView(date)
    original.removeView(weather)
    original.visibility = View.GONE
    date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)

    val line = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(date, wrap())
        addView(divider, wrap())
        addView(weather, wrap())
    }
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(clock, wrap())
        addView(line, wrap())
    }
    card.addView(
        column,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
    )

    // Follow the wallpaper text colour and hide the divider when there is no weather.
    column.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            private val sync = android.view.ViewTreeObserver.OnPreDrawListener {
                if (clock.currentTextColor != date.currentTextColor) {
                    clock.setTextColor(date.textColors)
                    divider.setTextColor(date.textColors)
                }
                val wanted = if (weatherText?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (divider.visibility != wanted) divider.visibility = wanted
                true
            }

            override fun onViewAttachedToWindow(v: View) {
                v.viewTreeObserver.addOnPreDrawListener(sync)
            }

            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.removeOnPreDrawListener(sync)
            }
        },
    )
}

/** Settings switch for the layout. */
@Composable
fun StackedClockPreference() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(layoutPrefs(context).getBoolean(ENABLED, false)) }
    PreferenceGroup(heading = "Layout") {
        SwitchPreference(
            checked = on,
            onCheckedChange = {
                on = it
                layoutPrefs(context).edit().putBoolean(ENABLED, it).apply()
            },
            label = "Large centred clock",
        )
    }
}
