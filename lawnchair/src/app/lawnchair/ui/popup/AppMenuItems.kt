package app.lawnchair.ui.popup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.View
import android.widget.TextView
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.components.reorderable.ReorderableDragHandle
import app.lawnchair.ui.preferences.components.reorderable.ReorderablePreferenceGroup
import app.lawnchair.ui.preferences.components.reorderable.ReorderableSwitchPreference
import app.lawnchair.ui.preferences.navigation.AppMenu
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import java.io.ByteArrayOutputStream
import java.util.stream.Stream

/** Which buttons appear in an app's long-press menu, and in what order, for each screen. */
object AppMenuItems {
    const val HOME = "home"
    const val DRAWER = "drawer"

    private fun prefs(c: Context) = c.getSharedPreferences("app_menu_items", Context.MODE_PRIVATE)

    fun filter(
        factories: Stream<SystemShortcut.Factory<*>>,
    ): Stream<SystemShortcut.Factory<*>> = factories

    private fun screenOf(item: ItemInfo) = when {
        item.container == Favorites.CONTAINER_DESKTOP -> HOME
        item.container == Favorites.CONTAINER_HOTSEAT -> HOME
        item.container > 0 -> HOME // Inside a folder.
        else -> DRAWER
    }

    fun isOn(c: Context, screen: String, id: String) = prefs(c).getBoolean("$screen:$id", true)

    fun setOn(c: Context, screen: String, id: String, on: Boolean) =
        prefs(c).edit().putBoolean("$screen:$id", on).apply()

    /** Buttons that have really appeared on this screen, in the user's order. */
    fun items(c: Context, screen: String): List<String> {
        val order = order(c, screen)
        val seen = prefs(c).getStringSet("seen:$screen", emptySet()).orEmpty()
        return seen.sortedWith(compareBy({ position(order, it) }, { name(c, it) }))
    }

    fun setOrder(c: Context, screen: String, ids: List<String>) =
        prefs(c).edit().putString("order:$screen", ids.joinToString(",")).apply()

    fun name(c: Context, id: String): String = prefs(c).getString("name:$id", null) ?: id

    fun icon(c: Context, id: String): Bitmap? {
        val data = prefs(c).getString("icon:$id", null) ?: return null
        val bytes = Base64.decode(data, Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun order(c: Context, screen: String) =
        prefs(c).getString("order:$screen", "").orEmpty().split(",")

    private fun position(order: List<String>, id: String) =
        order.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }

    /** Remembers what a button looks like, for the settings page, and returns its id. */
    private fun record(launcher: Context, shortcut: SystemShortcut<*>): String {
        val action = shortcut.createAccessibilityAction(launcher)
        val id = runCatching { launcher.resources.getResourceEntryName(action.id) }
            .getOrDefault(action.label.toString())
        val edit = prefs(launcher).edit().putString("name:$id", action.label.toString())
        if (!prefs(launcher).contains("icon:$id")) {
            val view = View(launcher)
            shortcut.setIconAndLabelFor(view, TextView(launcher))
            view.background?.let { drawable ->
                val out = ByteArrayOutputStream()
                drawable.toBitmap(72, 72).compress(Bitmap.CompressFormat.PNG, 100, out)
                edit.putString("icon:$id", Base64.encodeToString(out.toByteArray(), Base64.DEFAULT))
            }
        }
        edit.apply()
        return id
    }

    /** Applies the user's choices to the buttons the popup is about to show. */
    @JvmStatic
    fun arrange(
        launcher: Context,
        item: ItemInfo,
        shortcuts: MutableList<SystemShortcut<*>>,
    ) {
        val screen = screenOf(item)
        val withIds = shortcuts.map { record(launcher, it) to it }
        val seen = prefs(launcher).getStringSet("seen:$screen", emptySet()).orEmpty()
        prefs(launcher).edit()
            .putStringSet("seen:$screen", seen + withIds.map { it.first })
            .apply()
        val order = order(launcher, screen)
        val result = withIds
            .filter { isOn(launcher, screen, it.first) }
            .sortedBy { position(order, it.first) }
            .map { it.second }
        shortcuts.clear()
        shortcuts.addAll(result)
    }
}

/** Row for the Home screen settings. */
@Composable
fun HomeAppMenuEntry() {
    NavigationActionPreference(
        label = "Edit apps pop-up menu items",
        destination = AppMenu(AppMenuItems.HOME),
    )
}

/** Section for the App drawer settings. */
@Composable
fun DrawerMenuItemSwitches() {
    PreferenceGroup(heading = "Pop-up menu") {
        NavigationActionPreference(
            label = "Edit pop-up menu items",
            destination = AppMenu(AppMenuItems.DRAWER),
        )
    }
}

@Composable
private fun MenuIcon(id: String) {
    val context = LocalContext.current
    val bitmap = remember(id) { AppMenuItems.icon(context, id) } ?: return
    Icon(bitmap.asImageBitmap(), null, Modifier.size(24.dp))
}

@Composable
fun AppMenuPreferences(screen: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var order by remember(screen) { mutableStateOf(AppMenuItems.items(context, screen)) }
    var changes by remember { mutableIntStateOf(0) }
    val title = if (screen == AppMenuItems.HOME) "Home screen app menu" else "App drawer app menu"

    PreferenceLayout(
        label = title,
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        if (order.isEmpty()) {
            PreferenceGroup {
                PreferenceTemplate(
                    title = { Text("Nothing to edit yet") },
                    description = { Text("Long-press an app there once, then come back.") },
                )
            }
        } else {
            PreferenceGroup(heading = "Preview") {
                val shown = remember(order, changes) {
                    order.filter { AppMenuItems.isOn(context, screen, it) }
                }
                shown.forEach { id ->
                    PreferenceTemplate(
                        title = { Text(AppMenuItems.name(context, id)) },
                        startWidget = { MenuIcon(id) },
                    )
                }
            }
            ReorderablePreferenceGroup(
                label = "Menu items",
                items = order,
                defaultList = order.sortedBy { AppMenuItems.name(context, it) },
                onOrderChange = {
                    order = it
                    AppMenuItems.setOrder(context, screen, it)
                },
            ) { id, _, _ ->
                val interactionSource = remember { MutableInteractionSource() }
                ReorderableSwitchPreference(
                    label = AppMenuItems.name(context, id),
                    description = null,
                    checked = remember(changes, id) { AppMenuItems.isOn(context, screen, id) },
                    onCheckedChange = {
                        AppMenuItems.setOn(context, screen, id, it)
                        changes++
                    },
                    dragHandle = {
                        ReorderableDragHandle(
                            scope = this,
                            interactionSource = interactionSource,
                            isDraggable = true,
                        )
                    },
                    enabled = true,
                    interactionSource = interactionSource,
                )
            }
        }
    }
}
