package app.lawnchair.smartspace

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.constraintlayout.widget.ConstraintLayout
import app.lawnchair.smartspace.model.SmartspaceTimeFormat
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import com.android.launcher3.R

private const val PREFS = "stacked_clock"
private const val ENABLED = "enabled"
private val mediumFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)

private fun layoutPrefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** Centred At a Glance layout, applied or removed as soon as the switch changes. */
fun applyStackedLayout(card: LinearLayout) {
    val controller = StackedController(card)
    card.addOnAttachStateChangeListener(controller)
    controller.update()
    if (card.findViewById<View>(R.id.date) == null) addMediaSeekBar(card)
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
    private val saved = mutableMapOf<View, Triple<Int, Int, Boolean>>()

    private var column: LinearLayout? = null
    private var clock: TextClock? = null
    private var line: LinearLayout? = null
    private val smallWeather = weatherText?.textSize ?: 0f
    private var divider: TextView? = null
    private var dateParams: ViewGroup.LayoutParams? = null
    private var weatherParams: ViewGroup.LayoutParams? = null
    private var dateSize = 0f
    private var datePadding: IntArray? = null
    private var weatherPadding: IntArray? = null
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
        (date as? IcuDateTextView)?.hideTime = wanted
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
        align()
        val dateView = date ?: return true
        styleWeather(dateView)
        if (!applied) return true
        val options = (dateView as? IcuDateTextView)?.options ?: return true

        clock?.let {
            val pattern = when (options.timeFormat) {
                is SmartspaceTimeFormat.TwelveHourFormat -> "h:mm a"
                is SmartspaceTimeFormat.TwentyFourHourFormat -> "HH:mm"
                else -> if (DateFormat.is24HourFormat(card.context)) "HH:mm" else "h:mm a"
            }
            if (it.format12Hour?.toString() != pattern) {
                it.format12Hour = pattern
                it.format24Hour = pattern
            }
            show(it, options.showTime)
            if (it.currentTextColor != dateView.currentTextColor) {
                it.setTextColor(dateView.textColors)
                divider?.setTextColor(dateView.textColors)
            }
        }
        show(dateView, options.showDate)

        // Without the clock, the date sits in the middle with the weather under it.
        val vertical = !options.showTime
        line?.let {
            val wanted = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (it.orientation != wanted) {
                it.orientation = wanted
                it.gravity = Gravity.CENTER
            }
        }
        val size = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            if (vertical) 26f else 20f,
            card.resources.displayMetrics,
        )
        if (dateView.textSize != size) dateView.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)

        dateView.gravity = Gravity.CENTER
        dateView.translationX = 0f
        weather?.translationX = 0f

        divider?.let {
            show(it, !vertical && options.showDate && !weatherText?.text.isNullOrEmpty())
        }
        return true
    }

    /** Moves the content to the middle of the screen, a little higher than before. */
    private fun align() {
        val pane = (if (date != null) column else original) ?: return
        var view = card.parent as? View ?: return
        // The pages sit inside the pager's padding.
        var left = view.paddingLeft
        val screen = card.resources.displayMetrics.widthPixels
        // Uses layout positions only, so swiping pages doesn't move the target.
        while (true) {
            val parent = view.parent as? View ?: return
            left += view.left
            view = parent
            if (parent.width >= screen) break
        }
        val x = if (applied) view.width / 2f - (left + pane.left + pane.width / 2f) else 0f
        val y = if (applied) -6 * card.resources.displayMetrics.density else 0f
        if (date != null) {
            pane.translationX = x
            pane.translationY = y
            return
        }
        val group = pane as? ViewGroup ?: return
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            child.translationX = x
            if (child.id == R.id.title_text || child.id == R.id.smartspace_subtitle_group) {
                child.translationY = y
            }
        }
    }

    private fun show(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }

    /** Makes the weather larger, bolder and as bright as the date. */
    private fun styleWeather(dateView: TextView) {
        val text = weatherText ?: return
        val metrics = card.resources.displayMetrics
        val medium = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 17f, metrics)
        val large = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 19f, metrics)
        val size = if (applied) large else maxOf(medium, smallWeather)
        if (text.textSize != size) text.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        if (text.typeface != mediumFont) text.typeface = mediumFont
        if (text.currentTextColor != dateView.currentTextColor) {
            text.setTextColor(dateView.textColors)
        }
        if (text.alpha != 1f) text.alpha = 1f
    }

    private fun wrapCentered() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply {
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun stack() {
        val dateView = date ?: return
        val weatherView = weather ?: return
        val parent = original ?: return
        val context = card.context

        dateParams = dateView.layoutParams
        weatherParams = weatherView.layoutParams
        dateSize = dateView.textSize
        datePadding = intArrayOf(
            dateView.paddingLeft,
            dateView.paddingTop,
            dateView.paddingRight,
            dateView.paddingBottom,
        )
        weatherPadding = intArrayOf(
            weatherView.paddingLeft,
            weatherView.paddingTop,
            weatherView.paddingRight,
            weatherView.paddingBottom,
        )

        val time = TextClock(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            setTextColor(dateView.textColors)
            setShadowLayer(8f, 0f, 2f, 0x55000000)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        val bar = TextView(context).apply {
            text = "  |  "
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(dateView.textColors)
            gravity = Gravity.CENTER
        }

        parent.removeView(dateView)
        parent.removeView(weatherView)
        parent.visibility = View.GONE

        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        dateView.gravity = Gravity.CENTER
        dateView.setPadding(0, dateView.paddingTop, 0, dateView.paddingBottom)
        weatherView.setPadding(0, weatherView.paddingTop, 0, weatherView.paddingBottom)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            addView(dateView, wrapCentered())
            addView(bar, wrapCentered())
            addView(weatherView, wrapCentered())
        }
        val stacked = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            addView(time, wrapCentered())
            addView(row, wrapCentered())
        }
        card.clipChildren = false
        card.clipToPadding = false
        card.addView(
            stacked,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        clock = time
        divider = bar
        column = stacked
        line = row
    }

    private fun unstack() {
        val dateView = date ?: return
        val weatherView = weather ?: return
        val parent = original ?: return
        val stacked = column ?: return

        (dateView.parent as ViewGroup).removeView(dateView)
        (weatherView.parent as ViewGroup).removeView(weatherView)
        card.removeView(stacked)
        dateView.translationX = 0f
        weatherView.translationX = 0f
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_PX, dateSize)
        datePadding?.let { dateView.setPadding(it[0], it[1], it[2], it[3]) }
        weatherPadding?.let { weatherView.setPadding(it[0], it[1], it[2], it[3]) }
        parent.addView(dateView, 0, dateParams)
        parent.addView(weatherView, 1, weatherParams)
        parent.visibility = View.VISIBLE
        dateView.visibility = View.VISIBLE
        column = null
        line = null
        clock = null
        divider = null
    }

    private fun centre() {
        val parent = original as? ConstraintLayout ?: return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val params = child.layoutParams as ConstraintLayout.LayoutParams
            saved[child] = Triple(params.width, params.endToEnd, params.constrainedWidth)
            if (child.id == R.id.title_text) {
                params.width = ViewGroup.LayoutParams.WRAP_CONTENT
                params.constrainedWidth = true
            }
            params.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            child.layoutParams = params
        }
    }

    private fun uncentre() {
        saved.forEach { (child, state) ->
            val params = child.layoutParams as ConstraintLayout.LayoutParams
            params.width = state.first
            params.endToEnd = state.second
            params.constrainedWidth = state.third
            child.layoutParams = params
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
            label = "Centred layout",
        )
    }
}
