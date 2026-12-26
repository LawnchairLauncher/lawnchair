package app.lawnchair.ui.popup

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.preferences.navigation.AppShortcuts
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut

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
        val pkg = item.targetComponent?.packageName ?: return count
        if (prefs(c).getBoolean(offKey(pkg, item.user), false)) return 0
        val hidden = prefs(c).all.count {
            it.key.startsWith("hidden:$pkg/") &&
                it.key.endsWith("/${item.user.hashCode()}") &&
                it.value == true
        }
        return (count - hidden).coerceAtLeast(0)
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
        val q = ShortcutQuery().setQueryFlags(FLAGS)
        if (app != null) q.setPackage(app.packageName).setActivity(app)
        return try {
            c.getSystemService(LauncherApps::class.java).getShortcuts(q, user).orEmpty()
        } catch (e: SecurityException) {
            emptyList()
        } catch (e: IllegalStateException) {
            emptyList()
        }
    }

    fun shortcuts(c: Context, app: ComponentName, user: UserHandle): List<ShortcutInfo> =
        ordered(c, query(c, user, app).sortedBy { it.rank })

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
