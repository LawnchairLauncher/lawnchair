package app.lawnchair.ui.popup

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.preferences.navigation.AppShortcuts
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.PopupContainerWithArrow
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.DeepShortcutView
import kotlin.math.roundToInt

/** User edits (hide, rename, reorder, turn off) for app shortcuts. */
object ShortcutEdits {
    private const val PREFS = "shortcut_edits"
    private const val SLOTS = 4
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

    /** The button that lets the popup's shortcuts be dragged into a new order. */
    val REORDER =
        SystemShortcut.Factory { activity: LawnchairLauncher, itemInfo: ItemInfo, originalView: View ->
            val component = itemInfo.targetComponent
            val locked = PreferenceManager2.getInstance(activity).lockHomeScreen.firstCached()
            val count = rowCount(
                activity,
                itemInfo,
                activity.popupDataProvider.getShortcutCountForItem(itemInfo),
            )
            if (locked || component == null || count < 2) {
                null
            } else {
                Reorder(activity, itemInfo, originalView, component)
            }
        }

    class Reorder(
        private val launcher: LawnchairLauncher,
        itemInfo: ItemInfo,
        originalView: View,
        private val component: ComponentName,
    ) : SystemShortcut<LawnchairLauncher>(
        R.drawable.ic_reorder_shortcuts,
        R.string.action_reorder_shortcuts,
        launcher,
        itemInfo,
        originalView,
    ) {
        override fun onClick(v: View) {
            startReorder(v, component, mItemInfo.user)
        }
    }

    private fun deepRows(v: View): List<DeepShortcutView> = when {
        v is DeepShortcutView ->
            if (v.tag is SystemShortcut<*> || !v.isShown) emptyList() else listOf(v)
        v is ViewGroup -> (0 until v.childCount).flatMap { deepRows(v.getChildAt(it)) }
        else -> emptyList()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun startReorder(button: View, app: ComponentName, user: UserHandle) {
        var parent = button.parent
        while (parent != null && parent !is PopupContainerWithArrow<*>) parent = parent.parent
        val popup = parent as? PopupContainerWithArrow<*> ?: return
        val rows = deepRows(popup)
        if (rows.size < 2) return
        rows.forEach { row ->
            var startY = 0f
            val drag = View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = event.rawY
                        row.parent.requestDisallowInterceptTouchEvent(true)
                        row.translationZ = 8f
                    }
                    MotionEvent.ACTION_MOVE -> row.translationY = event.rawY - startY
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop(row, app, user)
                }
                true
            }
            listOf<View>(row, row.bubbleText, row.iconView).forEach {
                it.setOnLongClickListener(null)
                it.setOnTouchListener(drag)
            }
        }
        Toast.makeText(button.context, "Drag shortcuts up or down", Toast.LENGTH_SHORT).show()
    }

    private fun drop(row: DeepShortcutView, app: ComponentName, user: UserHandle) {
        val group = row.parent as ViewGroup
        val rows = deepRows(group)
        val from = rows.indexOf(row)
        val steps = (row.translationY / row.height.coerceAtLeast(1)).roundToInt()
        row.translationY = 0f
        row.translationZ = 0f
        if (from < 0) return
        val to = (from + steps).coerceIn(0, rows.lastIndex)
        if (to == from) return

        val slots = rows.map { group.indexOfChild(it) }
        val params = rows.map { it.layoutParams }
        val backgrounds = rows.map { it.background }
        val moved = rows.toMutableList().apply { add(to, removeAt(from)) }
        rows.forEach { group.removeView(it) }
        moved.forEachIndexed { i, view ->
            view.background = backgrounds[i]
            group.addView(view, slots[i], params[i])
        }

        val c = row.context
        val all = shortcuts(c, app, user)
        val ids = moved.map { it.finalInfo.deepShortcutId }
        val next = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }.iterator()
        saveOrder(c, all.map { if (it.id in ids && next.hasNext()) next.next() else it })
    }

    @JvmStatic
    fun dockSuggestions(c: Context) = prefs(c).getBoolean("dock_suggestions", true)

    fun setDockSuggestions(c: Context, on: Boolean) =
        prefs(c).edit().putBoolean("dock_suggestions", on).apply()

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

    private fun isHidden(c: Context, s: ShortcutInfo) =
        prefs(c).getBoolean("hidden:${key(s)}", false)

    private fun position(c: Context, s: ShortcutInfo) =
        prefs(c).getInt("order:${key(s)}", Int.MAX_VALUE)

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
        if (shown.none { position(c, it) != Int.MAX_VALUE }) return shown
        return ordered(c, shown.sortedBy { it.rank }).take(SLOTS)
    }

    /** Applies the user's order. */
    @JvmStatic
    fun ordered(c: Context, list: List<ShortcutInfo>): List<ShortcutInfo> =
        list.sortedBy { position(c, it) }

    @JvmStatic
    fun customLabel(c: Context, s: ShortcutInfo): CharSequence? =
        prefs(c).getString("label:${key(s)}", null)

    private fun label(c: Context, s: ShortcutInfo): CharSequence =
        customLabel(c, s) ?: s.shortLabel ?: s.id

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
            it.isEnabled && (app == null || it.activity == null || it.activity == app)
        }
    }

    /** A shortcut the app placed on the home screen, not one it lists for the popup. */
    fun isHomeScreenOnly(s: ShortcutInfo) = !s.isDynamic && !s.isDeclaredInManifest

    private fun homeKey(app: ComponentName, user: UserHandle) =
        "nohome:${app.packageName}/${user.hashCode()}"

    fun isHomeScreenOn(c: Context, app: ComponentName, user: UserHandle) =
        !prefs(c).getBoolean(homeKey(app, user), false)

    fun setHomeScreenOn(c: Context, app: ComponentName, user: UserHandle, on: Boolean) =
        prefs(c).edit().putBoolean(homeKey(app, user), !on).apply()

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

    fun setShown(c: Context, s: ShortcutInfo, shown: Boolean) =
        prefs(c).edit().putBoolean("hidden:${key(s)}", !shown).apply()

    fun isAppOn(c: Context, app: ComponentName, user: UserHandle) =
        !prefs(c).getBoolean(offKey(app.packageName, user), false)

    fun setAppOn(c: Context, app: ComponentName, user: UserHandle, on: Boolean) =
        prefs(c).edit().putBoolean(offKey(app.packageName, user), !on).apply()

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
