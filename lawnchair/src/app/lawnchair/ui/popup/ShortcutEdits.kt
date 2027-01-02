package app.lawnchair.ui.popup

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.OneShotPreDrawListener
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.theme.blur.GlassDrawable
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.preferences.navigation.AppShortcuts
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.DeepShortcutView

/** User edits (hide, rename, reorder, turn off) for app shortcuts. */
object ShortcutEdits {
    private const val PREFS = "shortcut_edits"
    private const val SLOTS = 4
    private const val HANDLE_TAG = "shortcut_drag_handle"
    private const val FLAGS =
        ShortcutQuery.FLAG_MATCH_MANIFEST or ShortcutQuery.FLAG_MATCH_DYNAMIC

    /** The button in the long-press icon strip. */
    val EDIT =
        SystemShortcut.Factory { activity: LawnchairLauncher, itemInfo: ItemInfo, originalView: View ->
            val component = itemInfo.targetComponent
            val locked = PreferenceManager2.getInstance(activity).lockHomeScreen.firstCached()
            if (locked || component == null || itemInfo.itemType != ITEM_TYPE_APPLICATION) {
                null
            } else {
                Edit(activity, itemInfo, originalView, component)
            }
        }

    class Edit(
        private val launcher: LawnchairLauncher,
        itemInfo: ItemInfo,
        originalView: View,
        private val component: ComponentName,
    ) : SystemShortcut<LawnchairLauncher>(
        R.drawable.ic_edit_shortcuts,
        R.string.action_edit_shortcuts,
        launcher,
        itemInfo,
        originalView,
    ) {
        override fun onClick(v: View) {
            AbstractFloatingView.closeAllOpenViews(launcher)
            val route = AppShortcuts(component.flattenToString(), mItemInfo.user.hashCode())
            launcher.startActivity(PreferenceActivity.createIntent(launcher, route))
        }
    }

    private fun deepRows(v: View): List<DeepShortcutView> = when {
        v is DeepShortcutView ->
            if (v.tag is SystemShortcut<*> || !v.isShown) emptyList() else listOf(v)

        v is ViewGroup -> (0 until v.childCount).flatMap { deepRows(v.getChildAt(it)) }

        else -> emptyList()
    }

    /** Puts a drag handle on a shortcut row in the popup. */
    @SuppressLint("ClickableViewAccessibility")
    @JvmStatic
    fun addDragHandle(row: DeepShortcutView, info: ShortcutInfo) {
        val c = row.context
        if (PreferenceManager2.getInstance(c).lockHomeScreen.firstCached()) return
        if (row.findViewWithTag<View>(HANDLE_TAG) != null) return

        val dp = c.resources.displayMetrics.density
        val size = (40 * dp).toInt()
        val pad = (10 * dp).toInt()
        val handle = ImageView(c).apply {
            tag = HANDLE_TAG
            setImageResource(R.drawable.ic_reorder_shortcuts)
            setPadding(pad, pad, pad, pad)
            alpha = 0.6f
            contentDescription = c.getString(R.string.action_reorder_shortcuts)
        }
        row.addView(
            handle,
            FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL),
        )
        val text: View = row.bubbleText
        text.setPaddingRelative(text.paddingStart, text.paddingTop, size, text.paddingBottom)

        var startY = 0f
        var ready = false
        val arm = Runnable {
            ready = true
            handle.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            row.requestDisallowInterceptTouchEvent(true)
            lift(row, true)
        }
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    ready = false
                    handle.postDelayed(arm, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                }

                MotionEvent.ACTION_MOVE -> if (ready) {
                    // Stops at the first and last rows so it can't leave the popup.
                    val tops = deepRows(row.parent as ViewGroup).map { it.top }
                    row.translationY = (event.rawY - startY).coerceIn(
                        ((tops.minOrNull() ?: row.top) - row.top).toFloat(),
                        ((tops.maxOrNull() ?: row.top) - row.top).toFloat(),
                    )
                    makeRoom(row)
                } else if (kotlin.math.abs(event.rawY - startY) > 8 * dp) {
                    handle.removeCallbacks(arm)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handle.removeCallbacks(arm)
                    if (ready) drop(row, info.`package`, info.userHandle)
                    ready = false
                }
            }
            true
        }
    }

    /** The slot under the dragged row: the number of other rows it has passed. */
    private fun slotFor(rows: List<DeepShortcutView>, row: DeepShortcutView): Int {
        val middle = row.top + row.translationY + row.height / 2f
        return rows.count { other ->
            val edge = if (other.top > row.top) other.top else other.top + other.height
            other !== row && middle > edge
        }
    }

    /** Slides the other rows aside to show where the dragged one will land. */
    private fun makeRoom(row: DeepShortcutView) {
        val rows = deepRows(row.parent as ViewGroup)
        val from = rows.indexOf(row)
        if (from < 0) return
        val to = slotFor(rows, row)
        rows.forEachIndexed { i, other ->
            if (other === row) return@forEachIndexed
            val shift = when {
                i in (from + 1)..to -> rows[i - 1].top - other.top
                i in to until from -> rows[i + 1].top - other.top
                else -> 0
            }
            val bounce = if (GlassDrawable.isLiquidActive()) 2f else 0f
            other.animate().translationY(shift.toFloat()).setDuration(220)
                .setInterpolator(OvershootInterpolator(bounce)).start()
        }
    }

    /** Raises the dragged row and, with liquid glass, stretches it like liquid. */
    private fun lift(row: DeepShortcutView, up: Boolean) {
        row.translationZ = if (up) 8f else 0f
        if (!GlassDrawable.isLiquidActive()) return
        row.animate()
            .scaleX(if (up) 0.96f else 1f)
            .scaleY(if (up) 1.12f else 1f)
            .setDuration(300)
            .setInterpolator(OvershootInterpolator(4f))
            .start()
    }

    /** With liquid glass, the row wobbles from the finger into its place. */
    private fun settle(row: DeepShortcutView, from: Float) {
        if (!GlassDrawable.isLiquidActive()) {
            row.translationZ = 0f
            return
        }
        row.translationY = from
        row.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(420)
            .setInterpolator(OvershootInterpolator(2.5f))
            .withEndAction { row.translationZ = 0f }
            .start()
    }

    /** True while rows are being moved, which cancels their touch. */
    private var moving = false

    private fun drop(row: DeepShortcutView, pkg: String, user: UserHandle) {
        if (moving) return
        val group = row.parent as ViewGroup
        val rows = deepRows(group)
        val from = rows.indexOf(row)
        val target = slotFor(rows, row)
        val left = row.top + row.translationY
        rows.forEach {
            it.animate().cancel()
            if (it !== row) it.translationY = 0f
        }
        row.translationY = 0f
        if (from < 0) return lift(row, false)
        val to = target.coerceIn(0, rows.lastIndex)
        if (to == from) return settle(row, left - row.top)

        val slots = rows.map { group.indexOfChild(it) }
        val params = rows.map { it.layoutParams }
        val backgrounds = rows.map { it.background }
        val moved = rows.toMutableList().apply { add(to, removeAt(from)) }
        moving = true
        group.post { moving = false }
        rows.forEach { group.removeView(it) }
        rows.forEach { it.background = null }
        moved.forEachIndexed { i, view ->
            view.background = backgrounds[i]
            group.addView(view, slots[i], params[i])
        }

        OneShotPreDrawListener.add(group) { settle(row, left - row.top) }

        val c = row.context
        val all = ordered(
            c,
            query(c, user, null).filter { it.`package` == pkg }.sortedBy { it.rank },
        )
        // A popup opened above its icon can list the rows bottom-up. Save in the launcher's order.
        val before = rows.map { it.finalInfo.deepShortcutId }
        val expected = all.map { it.id }.filter { it in before }
        val upsideDown = before.size > 1 && before == expected.reversed()
        val ids = moved.map { it.finalInfo.deepShortcutId }
            .let { if (upsideDown) it.reversed() else it }
        val next = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }.iterator()
        saveOrder(c, all.map { if (it.id in ids && next.hasNext()) next.next() else it })
    }

    /** Forgets every change made to one app's shortcuts. */
    fun reset(c: Context, app: ComponentName, user: UserHandle) {
        val pkg = app.packageName
        val suffix = "/${user.hashCode()}"
        val edit = prefs(c).edit()
        prefs(c).all.keys
            .filter { key ->
                key.endsWith(suffix) &&
                    listOf("hidden:", "label:", "order:").any { key.startsWith("$it$pkg/") }
            }
            .forEach { edit.remove(it) }
        edit.remove(offKey(pkg, user)).remove(homeKey(app, user)).apply()
    }

    @JvmStatic
    fun dockSuggestions(c: Context) = prefs(c).getBoolean("dock_suggestions", true)

    fun setDockSuggestions(c: Context, on: Boolean) = prefs(c).edit().putBoolean("dock_suggestions", on).apply()

    /** Shrinks the icons in the strip so they all fit in the popup's width. */
    @JvmStatic
    fun fitStrip(strip: ViewGroup?, width: Int) {
        if (strip == null) return
        val icons = (0 until strip.childCount)
            .map { strip.getChildAt(it) }
            .filterIsInstance<ImageView>()
        if (icons.isEmpty()) return
        val each = width / icons.size
        val glyph = (20 * strip.resources.displayMetrics.density).toInt()
        val side = ((each - glyph) / 2).coerceAtLeast(0)
        icons.forEach {
            if (it.layoutParams.width > each) {
                it.layoutParams.width = each
                it.setPadding(side, it.paddingTop, side, it.paddingBottom)
            }
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(s: ShortcutInfo) = "${s.`package`}/${s.id}/${s.userHandle.hashCode()}"

    private fun offKey(pkg: String, user: UserHandle) = "off:$pkg/${user.hashCode()}"

    private fun isHidden(c: Context, s: ShortcutInfo) = prefs(c).getBoolean("hidden:${key(s)}", false)

    private fun position(c: Context, s: ShortcutInfo) = prefs(c).getInt("order:${key(s)}", Int.MAX_VALUE)

    /** How many shortcut rows the popup should make room for. */
    @JvmStatic
    fun rowCount(c: Context, item: ItemInfo, count: Int): Int {
        val app = item.targetComponent ?: return count
        if (!isAppOn(c, app, item.user)) return 0
        val all = shortcuts(c, app, item.user)
        return if (all.isEmpty()) count else visible(c, all).size
    }

    /** Call on the list BEFORE the popup sorts and trims it. */
    @JvmStatic
    fun visible(c: Context, list: List<ShortcutInfo>): List<ShortcutInfo> {
        val shown = list.filterNot {
            isHidden(c, it) || prefs(c).getBoolean(offKey(it.`package`, it.userHandle), false)
        }
        val custom = shown.any { position(c, it) != Int.MAX_VALUE }
        val sorted = if (custom) ordered(c, shown.sortedBy { it.rank }) else shown
        val (extra, own) = sorted.partition { isHomeScreenOnly(it) }
        if (!custom && extra.isEmpty()) return shown
        // The app's own shortcuts take the slots first; home screen ones only fill what is left.
        val defaults = if (custom) own.take(SLOTS) else own
        val keep = defaults + extra.take((SLOTS - defaults.size).coerceAtLeast(0))
        return if (custom) ordered(c, keep) else keep
    }

    /** Applies the user's order. */
    @JvmStatic
    fun ordered(c: Context, list: List<ShortcutInfo>): List<ShortcutInfo> = list.sortedBy { position(c, it) }

    @JvmStatic
    fun customLabel(c: Context, s: ShortcutInfo): CharSequence? = prefs(c).getString("label:${key(s)}", null)

    private fun label(c: Context, s: ShortcutInfo): CharSequence = customLabel(c, s) ?: s.shortLabel ?: s.id

    private fun query(c: Context, user: UserHandle, app: ComponentName?): List<ShortcutInfo> {
        val q = ShortcutQuery().setQueryFlags(FLAGS or ShortcutQuery.FLAG_MATCH_PINNED)
        if (app != null) q.setPackage(app.packageName)
        val found = try {
            c.getSystemService(LauncherApps::class.java).getShortcuts(q, user).orEmpty()
        } catch (e: SecurityException) {
            emptyList<ShortcutInfo>()
        } catch (e: IllegalStateException) {
            emptyList<ShortcutInfo>()
        }
        return found.filter {
            it.isEnabled && (app == null || belongsTo(c, it, app))
        }
    }

    private fun belongsTo(c: Context, s: ShortcutInfo, app: ComponentName): Boolean = if (isHomeScreenOnly(s)) {
        owner(c, s) == app
    } else {
        s.activity == null || s.activity == app
    }

    /** The app icon a shortcut is listed under. */
    fun owner(c: Context, s: ShortcutInfo): ComponentName? {
        if (!isHomeScreenOnly(s)) return s.activity
        val icons = c.getSystemService(LauncherApps::class.java)
            .getActivityList(s.`package`, s.userHandle)
            .map { it.componentName }
        return s.activity?.takeIf { it in icons } ?: icons.firstOrNull()
    }

    /** A shortcut the app placed on the home screen, not one it lists for the popup. */
    fun isHomeScreenOnly(s: ShortcutInfo) = !s.isDynamic && !s.isDeclaredInManifest

    private fun homeKey(app: ComponentName, user: UserHandle) = "nohome:${app.packageName}/${user.hashCode()}"

    fun isHomeScreenOn(c: Context, app: ComponentName, user: UserHandle) = !prefs(c).getBoolean(homeKey(app, user), false)

    fun setHomeScreenOn(c: Context, app: ComponentName, user: UserHandle, on: Boolean) = prefs(c).edit().putBoolean(homeKey(app, user), !on).apply()

    fun shortcuts(c: Context, app: ComponentName, user: UserHandle): List<ShortcutInfo> {
        val home = isHomeScreenOn(c, app, user)
        val list = query(c, user, app).filter { home || !isHomeScreenOnly(it) }
        return ordered(c, list.sortedBy { it.rank })
    }

    /** Adds the home screen shortcuts to the list the popup loaded. */
    @JvmStatic
    fun withHomeScreen(
        c: Context,
        published: List<ShortcutInfo>,
        app: ComponentName?,
        user: UserHandle,
    ): List<ShortcutInfo> {
        if (app == null) return published
        val ids = published.map { it.id }.toSet()
        val extra = shortcuts(c, app, user).filter { isHomeScreenOnly(it) && it.id !in ids }
        return (published + extra).toMutableList()
    }

    fun allShortcuts(c: Context, user: UserHandle): List<ShortcutInfo> = query(c, user, null)

    fun name(c: Context, s: ShortcutInfo): String = label(c, s).toString()

    fun isShown(c: Context, s: ShortcutInfo) = !isHidden(c, s)

    fun setShown(c: Context, s: ShortcutInfo, shown: Boolean) = prefs(c).edit().putBoolean("hidden:${key(s)}", !shown).apply()

    fun isAppOn(c: Context, app: ComponentName, user: UserHandle) = !prefs(c).getBoolean(offKey(app.packageName, user), false)

    fun setAppOn(c: Context, app: ComponentName, user: UserHandle, on: Boolean) = prefs(c).edit().putBoolean(offKey(app.packageName, user), !on).apply()

    fun rename(c: Context, s: ShortcutInfo, text: String) {
        val edit = prefs(c).edit()
        if (text.isBlank()) {
            edit.remove("label:${key(s)}")
        } else {
            edit.putString("label:${key(s)}", text.trim())
        }
        edit.apply()
    }

    fun saveOrder(c: Context, list: List<ShortcutInfo>) {
        val edit = prefs(c).edit()
        list.forEachIndexed { i, s -> edit.putInt("order:${key(s)}", i) }
        edit.apply()
    }
}
