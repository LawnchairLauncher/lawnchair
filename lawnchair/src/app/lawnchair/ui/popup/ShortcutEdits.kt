package app.lawnchair.ui.popup

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.view.View
import android.widget.EditText
import android.widget.Toast
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut

/** User edits (hide, rename, reorder) for the app shortcuts in the long-press popup. */
object ShortcutEdits {
    private const val PREFS = "shortcut_edits"
    private const val THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert

    /** The "Edit shortcuts" button in the long-press menu. */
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
        R.drawable.ic_edit,
        R.string.action_edit_shortcuts,
        launcher,
        itemInfo,
        originalView,
    ) {
        override fun onClick(v: View) {
            AbstractFloatingView.closeAllOpenViews(launcher)
            showEditor(launcher, component, mItemInfo.user)
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(s: ShortcutInfo) = "${s.`package`}/${s.id}/${s.userHandle.hashCode()}"

    private fun isHidden(c: Context, s: ShortcutInfo) =
        prefs(c).getBoolean("hidden:${key(s)}", false)

    /** Call on the list BEFORE the popup trims it, so hidden items free their slot. */
    @JvmStatic
    fun visible(c: Context, list: List<ShortcutInfo>): List<ShortcutInfo> =
        list.filterNot { isHidden(c, it) }

    /** Call on the list AFTER the popup sorts it, to apply the user's order. */
    @JvmStatic
    fun ordered(c: Context, list: List<ShortcutInfo>): List<ShortcutInfo> =
        list.sortedBy { prefs(c).getInt("order:${key(it)}", Int.MAX_VALUE) }

    /** The user's own name for a shortcut, or null if it has not been renamed. */
    @JvmStatic
    fun customLabel(c: Context, s: ShortcutInfo): CharSequence? =
        prefs(c).getString("label:${key(s)}", null)

    private fun label(c: Context, s: ShortcutInfo): CharSequence =
        customLabel(c, s) ?: s.shortLabel ?: s.id

    /** Opens the editor for one app. Lawnchair must be the default launcher. */
    @JvmStatic
    fun showEditor(c: Context, component: ComponentName, user: UserHandle) {
        val apps = c.getSystemService(LauncherApps::class.java)
        val query = ShortcutQuery()
            .setPackage(component.packageName)
            .setActivity(component)
            .setQueryFlags(ShortcutQuery.FLAG_MATCH_MANIFEST or ShortcutQuery.FLAG_MATCH_DYNAMIC)
        val found = try {
            apps.getShortcuts(query, user).orEmpty()
        } catch (e: SecurityException) {
            emptyList<ShortcutInfo>()
        } catch (e: IllegalStateException) {
            emptyList<ShortcutInfo>()
        }
        if (found.isEmpty()) {
            Toast.makeText(c, "No editable shortcuts", Toast.LENGTH_SHORT).show()
            return
        }
        showList(c, ordered(c, found.sortedBy { it.rank }))
    }

    private fun showList(c: Context, list: List<ShortcutInfo>) {
        val names = list.map {
            val suffix = if (isHidden(c, it)) " (hidden)" else ""
            "${label(c, it)}$suffix"
        }.toTypedArray()
        AlertDialog.Builder(c, THEME)
            .setTitle("Edit shortcuts")
            .setItems(names) { _, i -> showActions(c, list, i) }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun showActions(c: Context, list: List<ShortcutInfo>, index: Int) {
        val item = list[index]
        val toggle = if (isHidden(c, item)) "Show" else "Hide"
        val actions = arrayOf("Rename", toggle, "Move up", "Reset")
        AlertDialog.Builder(c, THEME)
            .setTitle(label(c, item))
            .setItems(actions) { _, which ->
                val edit = prefs(c).edit()
                when (which) {
                    0 -> return@setItems rename(c, list, item)
                    1 -> edit.putBoolean("hidden:${key(item)}", !isHidden(c, item))
                    3 -> listOf("hidden:", "label:", "order:")
                        .forEach { edit.remove(it + key(item)) }
                }
                var next = list
                if (which == 2 && index > 0) {
                    next = list.toMutableList().apply { add(index - 1, removeAt(index)) }
                    next.forEachIndexed { i, s -> edit.putInt("order:${key(s)}", i) }
                }
                edit.apply()
                showList(c, next)
            }
            .show()
    }

    private fun rename(c: Context, list: List<ShortcutInfo>, item: ShortcutInfo) {
        val input = EditText(c).apply { setText(label(c, item)) }
        AlertDialog.Builder(c, THEME)
            .setTitle("Rename")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val text = input.text.toString().trim()
                val edit = prefs(c).edit()
                if (text.isEmpty()) {
                    edit.remove("label:${key(item)}")
                } else {
                    edit.putString("label:${key(item)}", text)
                }
                edit.apply()
                showList(c, list)
            }
            .setNegativeButton("Cancel") { _, _ -> showList(c, list) }
            .show()
    }
}
