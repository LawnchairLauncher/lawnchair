package app.lawnchair.smartspace

import android.content.Context
import android.view.View
import androidx.core.content.edit
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView

/**
 * Sizes the At a Glance home screen widget to its cards in
 * [app.lawnchair.smartspace.model.SmartspaceDisplayMode.STACKED]: one grid row per card, never
 * fewer rows than the size the user last resized it to. It only grows into empty cells below it,
 * so nothing on the home screen moves; when something is in the way it stops there and the cards
 * share the rows it has.
 */
object SmartspaceWidgetSizer {

    private const val PREFS_NAME = "smartspace_widget_rows"

    /**
     * Resizes the widget [view] is in to fit [cardRows] rows, or to its user-set size when
     * [cardRows] is 0. Does nothing outside a home screen At a Glance widget.
     */
    fun fitRows(view: View, cardRows: Int) {
        val hostView = findHostView(view) ?: return
        val info = hostView.tag as? LauncherAppWidgetInfo ?: return
        val cellLayout = hostView.parent?.parent as? CellLayout ?: return
        val lp = hostView.layoutParams as? CellLayoutLayoutParams ?: return
        val launcher = runCatching { Launcher.getLauncher(view.context) }.getOrNull() ?: return
        // Leave the widget alone while the user is moving or resizing things.
        if (!launcher.isInState(LauncherState.NORMAL) || launcher.isWorkspaceLocked ||
            AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME) != null
        ) {
            return
        }

        val baseRows = baseRows(view.context, info)
        var rows = maxOf(baseRows, cardRows).coerceAtMost(cellLayout.countY - lp.cellY).coerceAtLeast(1)
        if (rows > lp.cellVSpan) {
            var free = lp.cellVSpan
            while (free < rows && cellLayout.isRegionVacant(lp.cellX, lp.cellY + free, lp.cellHSpan, 1)) free++
            rows = free
        }
        if (rows == lp.cellVSpan) return

        cellLayout.markCellsAsUnoccupiedForView(hostView)
        lp.cellVSpan = rows
        launcher.modelWriter.modifyItemInDatabase(info, info.container, info.screenId, info.cellX, info.cellY, info.spanX, rows)
        cellLayout.markCellsAsOccupiedForView(hostView)
        hostView.requestLayout()
    }

    /**
     * Records the size the user resized [view]'s widget to as its smallest size, then fits it to
     * its cards again.
     */
    @JvmStatic
    fun onResizedByUser(view: View) {
        val hostView = findHostView(view) ?: return
        val info = hostView.tag as? LauncherAppWidgetInfo ?: return
        prefs(view.context).edit { putInt(info.appWidgetId.toString(), info.spanY) }
        hostView.findViewById<BcSmartspaceView>(R.id.bc_smartspace_view)?.refitWidget()
    }

    private fun baseRows(context: Context, info: LauncherAppWidgetInfo): Int {
        val key = info.appWidgetId.toString()
        val prefs = prefs(context)
        if (!prefs.contains(key)) prefs.edit { putInt(key, info.spanY) }
        return prefs.getInt(key, info.spanY)
    }

    private fun findHostView(view: View): LauncherAppWidgetHostView? {
        var current: View? = view
        while (current != null) {
            if (current is LauncherAppWidgetHostView) {
                val info = current.tag as? LauncherAppWidgetInfo
                return current.takeIf { info?.providerName == SmartspaceAppWidgetProvider.componentName }
            }
            current = current.parent as? View
        }
        return null
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
