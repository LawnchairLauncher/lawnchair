package app.lawnchair.ui.popup

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import java.util.stream.Stream

/** Which buttons appear in an app's long-press menu, chosen for each screen. */
object AppMenuItems {
    const val HOME = "home"
    const val DRAWER = "drawer"

    private fun prefs(c: Context) = c.getSharedPreferences("app_menu_items", Context.MODE_PRIVATE)

    fun isOn(c: Context, screen: String, id: String) = prefs(c).getBoolean("$screen:$id", true)

    fun setOn(c: Context, screen: String, id: String, on: Boolean) = prefs(c).edit().putBoolean("$screen:$id", on).apply()

    private fun idOf(factory: SystemShortcut.Factory<*>): String? = when (factory) {
        SystemShortcut.APP_INFO -> "info"
        SystemShortcut.WIDGETS -> "widgets"
        LawnchairShortcut.UNINSTALL -> "uninstall"
        LawnchairShortcut.CUSTOMIZE -> "customize"
        LawnchairShortcut.OPEN_IN_STORE -> "store"
        LawnchairShortcut.PAUSE_APPS -> "pause"
        ShortcutEdits.EDIT -> "edit"
        else -> null
    }

    private fun screenOf(item: ItemInfo) = when {
        item.container == Favorites.CONTAINER_DESKTOP -> HOME

        item.container == Favorites.CONTAINER_HOTSEAT -> HOME

        item.container > 0 -> HOME

        // Inside a folder.
        else -> DRAWER
    }

    @Suppress("UNCHECKED_CAST")
    fun filter(
        factories: Stream<SystemShortcut.Factory<*>>,
    ): Stream<SystemShortcut.Factory<*>> = factories.map { factory ->
        val id = idOf(factory)
        if (id == null) {
            factory
        } else {
            val original = factory as SystemShortcut.Factory<LawnchairLauncher>
            SystemShortcut.Factory<LawnchairLauncher> { launcher, item, view ->
                if (isOn(launcher, screenOf(item), id)) {
                    original.getShortcut(launcher, item, view)
                } else {
                    null
                }
            }
        }
    }
}

@Composable
private fun MenuItemSwitches(screen: String) {
    val context = LocalContext.current
    val items = listOf(
        "info" to "App info",
        "widgets" to "Widgets",
        "uninstall" to "Uninstall",
        "customize" to "Customise",
        "store" to "Open in store",
        "pause" to "Pause app",
        "edit" to "Edit shortcuts",
    )
    PreferenceGroup(heading = "App menu buttons") {
        items.forEach { (id, name) ->
            var on by remember { mutableStateOf(AppMenuItems.isOn(context, screen, id)) }
            SwitchPreference(
                checked = on,
                onCheckedChange = {
                    on = it
                    AppMenuItems.setOn(context, screen, id, it)
                },
                label = name,
            )
        }
    }
}

@Composable
fun HomeMenuItemSwitches() = MenuItemSwitches(AppMenuItems.HOME)

@Composable
fun DrawerMenuItemSwitches() = MenuItemSwitches(AppMenuItems.DRAWER)
