package app.lawnchair.smartspace

import android.content.Context
import android.content.SharedPreferences
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.RelativeLayout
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

/** Large centred clock layout, applied or removed as soon as the switch changes. */
fun applyStackedLayout(card: LinearLayout) {
    val controller = StackedController(card)
    card.addOnAttachStateChangeListener(controller)
    controller.update()
}

private class StackedController(private val card: LinearLayout) :
    View.OnAttachStateChangeListener,
    ViewTreeObserver.OnPreDrawListener,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val prefs = layoutPrefs(card.context)
    private val date: TextView? = card.findViewById(R.id.date)
    private val weather: View? = card.findViewById(R.id.smartspace_subtitle_group)
    private val weatherText: TextView? = card.findViewById(R.id.subtitle_text)
    private val original = (date ?: card.findViewById<View>(R.id.title_text))?.parent as? ViewGroup

    // Cards without the date are centred in place. Their layout is remembered to undo it.
    private val saved = mutableMapOf<View, Pair<RelativeLayout.LayoutParams, Int>>()

    private var column: LinearLayout? = null
    private var clock: TextClock? = null
    private var divider: TextView? = null
    private var dateParams: ViewGroup.LayoutParams? = null
    private var weatherParams: ViewGroup.LayoutParams? = null
    private var dateSize = 0f
    private var applied = false

    override fun onViewAttachedToWindow(v: View) {
        prefs.registerOnSharedPreferenceChangeListener(this)
        v.viewTreeObserver.addOnPreDrawListener(this)
        update()
    }

    override fun onViewDetachedFromWindow(v: View) {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?) = update()

    fun update() {
        val wanted = prefs.getBoolean(ENABLED, false)
        if (wanted == applied) return
        applied = wanted
        if (date != null) {
            if (wanted) stack() else unstack()
        } else {
            if (wanted) centre() else uncentre()
        }
        card.requestLayout()
    }

    override fun onPreDraw(): Boolean {
        val dateView = date ?: return true
        if (!applied) return true
        clock?.let {
            if (it.currentTextColor != dateView.currentTextColor) {
                it.setTextColor(dateView.textColors)
                divider?.setTextColor(dateView.textColors)
            }
        }
        val wanted = if (weatherText?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (divider?.visibility != wanted) divider?.visibility = wanted
        return true
    }

    private fun wrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    private fun stack() {
        val dateView = date ?: return
        val weatherView = weather ?: return
        val parent = original ?: return
        val context = card.context

        dateParams = dateView.layoutParams
        weatherParams = weatherView.layoutParams
        dateSize = dateView.textSize

        val time = TextClock(context).apply {
            format12Hour = "h:mm a"
            format24Hour = "H:mm"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            setTextColor(dateView.textColors)
            setShadowLayer(8f, 0f, 2f, 0x55000000)
            includeFontPadding = false
        }
        val bar = TextView(context).apply {
            text = "  |  "
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(dateView.textColors)
        }

        parent.removeView(dateView)
        parent.removeView(weatherView)
        parent.visibility = View.GONE
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)

        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(dateView, wrap())
            addView(bar, wrap())
            addView(weatherView, wrap())
        }
        val stacked = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(time, wrap())
            addView(line, wrap())
        }
        card.addView(
            stacked,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        clock = time
        divider = bar
        column = stacked
    }

    private fun unstack() {
        val dateView = date ?: return
        val weatherView = weather ?: return
        val parent = original ?: return
        val stacked = column ?: return

        (dateView.parent as ViewGroup).removeView(dateView)
        (weatherView.parent as ViewGroup).removeView(weatherView)
        card.removeView(stacked)
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_PX, dateSize)
        parent.addView(dateView, 0, dateParams)
        parent.addView(weatherView, 1, weatherParams)
        parent.visibility = View.VISIBLE
        column = null
        clock = null
        divider = null
    }

    private fun centre() {
        val parent = original as? RelativeLayout ?: return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val params = child.layoutParams as RelativeLayout.LayoutParams
            saved[child] = RelativeLayout.LayoutParams(params) to params.width
            params.width = ViewGroup.LayoutParams.WRAP_CONTENT
            params.removeRule(RelativeLayout.ALIGN_PARENT_START)
            params.removeRule(RelativeLayout.ALIGN_PARENT_END)
            params.addRule(RelativeLayout.CENTER_HORIZONTAL)
            child.layoutParams = params
        }
    }

    private fun uncentre() {
        saved.forEach { (child, state) ->
            child.layoutParams = state.first.apply { width = state.second }
        }
        saved.clear()
    }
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
