package app.lawnchair.smartspace

import android.content.Context
import android.view.View
import androidx.core.content.edit
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.ShortcutAndWidgetContainer
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.widget.LauncherAppWidgetHostView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Sizes At a Glance on the home screen to its rows of cards: one grid row per card in
 * [app.lawnchair.smartspace.model.SmartspaceDisplayMode.STACKED], and in the other modes one for
 * the swipeable or side-by-side cards plus one per card on a row of its own. That's the bar
 * pinned to the top of the first page (one row otherwise) and the At a Glance widget
 * (never fewer rows than the size the user last resized it to). It only grows into empty cells
 * below, so nothing on the home screen moves; when something is in the way it stops there and the
 * cards share the rows it has.
 */
object SmartspaceWidgetSizer {

    private const val PREFS_NAME = "smartspace_widget_rows"
    private const val RETRY_DELAY_MS = 500L

    // Views whose fit was skipped while the launcher was away from the home screen, and the
    // listener (one per launcher) that fits them again once it's back.
    private val pendingFits = WeakHashMap<BcSmartspaceView, Unit>()
    private val retryListeners = WeakHashMap<Launcher, StateManager.StateListener<LauncherState>>()

    /**
     * Resizes the widget [view] is in to fit [cardRows] rows, or to its user-set size when
     * [cardRows] is 0. Does nothing outside a home screen At a Glance widget.
     */
    fun fitRows(view: View, cardRows: Int) {
        val hostView: View = findHostView(view) ?: findPinnedBar(view) ?: return
        val info = hostView.tag as? LauncherAppWidgetInfo
        val cellLayout = hostView.parent?.parent as? CellLayout ?: return
        val lp = hostView.layoutParams as? CellLayoutLayoutParams ?: return
        val launcher = runCatching { Launcher.getLauncher(view.context) }.getOrNull() ?: return
        // Leave the widget alone while the user is moving or resizing things, and fit it once
        // that's over: the cards it shows may have changed meanwhile.
        if (!launcher.isInState(LauncherState.NORMAL)) {
            retryOnHomeScreen(launcher, view)
            return
        }
        if (launcher.isWorkspaceLocked ||
            AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME) != null
        ) {
            (view as? BcSmartspaceView)?.let { smartspace ->
                smartspace.removeCallbacks(smartspace.refitRunnable)
                smartspace.postDelayed(smartspace.refitRunnable, RETRY_DELAY_MS)
            }
            return
        }

        val baseRows = if (info != null) baseRows(view.context, info) else 1
        var rows = maxOf(baseRows, cardRows).coerceAtMost(cellLayout.countY - lp.cellY).coerceAtLeast(1)
        if (rows > lp.cellVSpan) {
            var free = lp.cellVSpan
            // Checked against the items themselves: CellLayout.isRegionVacant counts every cell as
            // vacant when widget overlap is allowed, and with overlapping items the occupancy grid
            // can show a cell as free that another item still covers.
            while (free < rows && !rowHasOtherItems(cellLayout, hostView, lp.cellX, lp.cellY + free, lp.cellHSpan)) free++
            rows = free
        }
        if (rows == lp.cellVSpan) return

        cellLayout.markCellsAsUnoccupiedForView(hostView)
        lp.cellVSpan = rows
        // The pinned bar isn't part of the saved layout; the widget is.
        if (info != null) {
            launcher.modelWriter.modifyItemInDatabase(info, info.container, info.screenId, info.cellX, info.cellY, info.spanX, rows)
        }
        cellLayout.markCellsAsOccupiedForView(hostView)
        hostView.requestLayout()
    }

    /**
     * After the resize frame on [view]'s widget closed: when the user changed its height
     * ([heightChanged]), records that height as its smallest size; either way fits it to its cards
     * again.
     */
    @JvmStatic
    fun onResizedByUser(view: View, heightChanged: Boolean) {
        val hostView = findHostView(view) ?: return
        val info = hostView.tag as? LauncherAppWidgetInfo ?: return
        if (heightChanged) prefs(view.context).edit { putInt(info.appWidgetId.toString(), info.spanY) }
        hostView.findViewById<BcSmartspaceView>(R.id.bc_smartspace_view)?.refitWidget()
    }

    // Whether an item other than [self] covers part of row [y] in the columns [x] to [x] + [spanX].
    private fun rowHasOtherItems(cellLayout: CellLayout, self: View, x: Int, y: Int, spanX: Int): Boolean {
        val items = cellLayout.shortcutsAndWidgets
        for (i in 0 until items.childCount) {
            val child = items.getChildAt(i)
            if (child === self) continue
            val clp = child.layoutParams as? CellLayoutLayoutParams ?: continue
            if (y >= clp.cellY && y < clp.cellY + clp.cellVSpan && x < clp.cellX + clp.cellHSpan && clp.cellX < x + spanX) {
                return true
            }
        }
        return false
    }

    private fun retryOnHomeScreen(launcher: Launcher, view: View) {
        val smartspace = view as? BcSmartspaceView ?: return
        pendingFits[smartspace] = Unit
        if (retryListeners.containsKey(launcher)) return
        // Weak, so the map's value doesn't keep its key (a destroyed launcher) alive.
        val launcherRef = WeakReference(launcher)
        val listener = object : StateManager.StateListener<LauncherState> {
            override fun onStateTransitionComplete(finalState: LauncherState) {
                if (finalState != LauncherState.NORMAL) return
                val current = launcherRef.get() ?: return
                current.stateManager.removeStateListener(this)
                retryListeners.remove(current)
                val views = pendingFits.keys.toList()
                pendingFits.clear()
                views.filter { it.isAttachedToWindow }.forEach { it.refitWidget() }
            }
        }
        retryListeners[launcher] = listener
        launcher.stateManager.addStateListener(listener)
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

    // The At a Glance bar pinned to the top of the first page.
    private fun findPinnedBar(view: View): View? {
        var current: View? = view
        while (current != null) {
            if (current.id == R.id.search_container_workspace && current.parent is ShortcutAndWidgetContainer) return current
            current = current.parent as? View
        }
        return null
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
