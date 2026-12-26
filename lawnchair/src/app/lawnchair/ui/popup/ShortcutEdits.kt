package app.lawnchair.ui.popup

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.os.Process
import android.os.UserHandle
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut

/** User edits (hide, rename, reorder, turn off) for app shortcuts. */
object ShortcutEdits {
    private const val PREFS = "shortcut_edits"
    private const val THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert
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
            showEditor(launcher, component, mItemInfo.user)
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

    /** Settings entry: every app that has shortcuts. */
    @JvmStatic
    fun showAppList(c: Context) {
        val apps = c.getSystemService(LauncherApps::class.java)
        val found = apps.profiles.flatMap { user ->
            query(c, user, null).mapNotNull { it.activity }.distinct().mapNotNull { cn ->
                val info = apps.getActivityList(cn.packageName, user)
                    .firstOrNull { it.componentName == cn } ?: return@mapNotNull null
                val work = if (user == Process.myUserHandle()) "" else " (work)"
                Triple("${info.label}$work", cn, user)
            }
        }.sortedBy { it.first.lowercase() }
        if (found.isEmpty()) {
            toast(c, "No shortcuts found. Is Lawnchair your default launcher?")
            return
        }
        AlertDialog.Builder(c, THEME)
            .setTitle("App shortcuts")
            .setItems(found.map { it.first }.toTypedArray()) { _, i ->
                showEditor(c, found[i].second, found[i].third)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Editor for one app: drag to reorder, tap for more. */
    @JvmStatic
    fun showEditor(c: Context, app: ComponentName, user: UserHandle) {
        val list = ordered(c, query(c, user, app).sortedBy { it.rank }).toMutableList()
        if (list.isEmpty()) {
            toast(c, "No editable shortcuts")
            return
        }
        val themed = ContextThemeWrapper(c, THEME)
        val off = offKey(app.packageName, user)
        val isOff = prefs(c).getBoolean(off, false)
        var dialog: AlertDialog? = null

        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = list.size

            override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
                val pad = (16 * themed.resources.displayMetrics.density).toInt()
                val text = TextView(themed).apply {
                    textSize = 16f
                    setPadding(pad, pad, pad, pad)
                    layoutParams = ViewGroup.LayoutParams(-1, -2)
                }
                return object : RecyclerView.ViewHolder(text) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, i: Int) {
                val s = list[i]
                val note = if (isHidden(c, s)) " (hidden)" else ""
                (holder.itemView as TextView).text = "☰   ${label(c, s)}$note"
                holder.itemView.setOnClickListener {
                    dialog?.dismiss()
                    showActions(c, app, user, s, list)
                }
            }
        }

        val view = RecyclerView(themed)
        view.layoutManager = LinearLayoutManager(themed)
        view.adapter = adapter
        ItemTouchHelper(
            object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
                override fun onMove(
                    r: RecyclerView,
                    from: RecyclerView.ViewHolder,
                    to: RecyclerView.ViewHolder,
                ): Boolean {
                    val a = from.bindingAdapterPosition
                    val b = to.bindingAdapterPosition
                    list.add(b, list.removeAt(a))
                    adapter.notifyItemMoved(a, b)
                    return true
                }

                override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {}

                override fun clearView(r: RecyclerView, holder: RecyclerView.ViewHolder) {
                    super.clearView(r, holder)
                    saveOrder(c, list)
                    adapter.notifyDataSetChanged()
                }
            },
        ).attachToRecyclerView(view)

        dialog = AlertDialog.Builder(c, THEME)
            .setTitle(if (isOff) "All shortcuts are off" else "Hold and drag to reorder")
            .setView(view)
            .setPositiveButton("Done", null)
            .setNeutralButton(if (isOff) "Turn all on" else "Turn all off") { _, _ ->
                prefs(c).edit().putBoolean(off, !isOff).apply()
                showEditor(c, app, user)
            }
            .show()
    }

    private fun saveOrder(c: Context, list: List<ShortcutInfo>) {
        val edit = prefs(c).edit()
        list.forEachIndexed { i, s -> edit.putInt("order:${key(s)}", i) }
        edit.apply()
    }

    private fun showActions(
        c: Context,
        app: ComponentName,
        user: UserHandle,
        item: ShortcutInfo,
        list: List<ShortcutInfo>,
    ) {
        val toggle = if (isHidden(c, item)) "Show" else "Hide"
        AlertDialog.Builder(c, THEME)
            .setTitle(label(c, item))
            .setItems(arrayOf("Rename", toggle, "Pin to top", "Reset")) { _, which ->
                val edit = prefs(c).edit()
                when (which) {
                    0 -> {
                        rename(c, app, user, item)
                        return@setItems
                    }
                    1 -> edit.putBoolean("hidden:${key(item)}", !isHidden(c, item)).apply()
                    2 -> saveOrder(c, listOf(item) + (list - item))
                    else -> {
                        listOf("hidden:", "label:", "order:").forEach { edit.remove(it + key(item)) }
                        edit.apply()
                    }
                }
                showEditor(c, app, user)
            }
            .setOnCancelListener { showEditor(c, app, user) }
            .show()
    }

    private fun rename(c: Context, app: ComponentName, user: UserHandle, item: ShortcutInfo) {
        val input = EditText(ContextThemeWrapper(c, THEME)).apply { setText(label(c, item)) }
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
                showEditor(c, app, user)
            }
            .setNegativeButton("Cancel") { _, _ -> showEditor(c, app, user) }
            .show()
    }

    private fun toast(c: Context, text: String) =
        Toast.makeText(c, text, Toast.LENGTH_SHORT).show()
}
