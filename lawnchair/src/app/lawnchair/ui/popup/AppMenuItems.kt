package app.lawnchair.ui.popup

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.View
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceGroupHeading
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.reorderable.ReorderableDragHandle
import app.lawnchair.ui.preferences.components.reorderable.ReorderablePreferenceGroup
import app.lawnchair.ui.preferences.components.reorderable.ReorderableSwitchPreference
import app.lawnchair.ui.preferences.navigation.AppMenu
import app.lawnchair.ui.theme.isSelectedThemeDark
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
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

        item.container > 0 -> HOME

        // Inside a folder.
        else -> DRAWER
    }

    fun isOn(c: Context, screen: String, id: String) = prefs(c).getBoolean("$screen:$id", id != "action_edit_shortcuts")

    fun setOn(c: Context, screen: String, id: String, on: Boolean) = prefs(c).edit().putBoolean("$screen:$id", on).apply()

    /** The buttons every app menu can show, in the launcher's own order. */
    val known = linkedMapOf(
        "app_info_drop_target_label" to
            (R.string.app_info_drop_target_label to R.drawable.ic_info_no_shadow),
        "widget_button_text" to (R.string.widget_button_text to R.drawable.ic_widget),
        "uninstall_drop_target_label" to
            (R.string.uninstall_drop_target_label to R.drawable.ic_uninstall_no_shadow),
        "action_customize" to (R.string.action_customize to R.drawable.ic_edit),
        "open_in_store_drop_target_label" to
            (R.string.open_in_store_drop_target_label to R.drawable.ic_open_in_store),
        "paused_apps_drop_target_label" to
            (R.string.paused_apps_drop_target_label to R.drawable.ic_hourglass_top),
        "action_edit_shortcuts" to
            (R.string.action_edit_shortcuts to R.drawable.ic_edit_shortcuts),
    )

    /** Whether Widgets is turned on for the menu of this item. */
    @JvmStatic
    fun isWidgetsOn(c: Context, item: ItemInfo) = isOn(c, screenOf(item), "widget_button_text")

    /** Known buttons this phone allows, plus any others that have appeared. */
    fun defaults(c: Context, screen: String): List<String> {
        val canPause = c.checkSelfPermission("android.permission.SUSPEND_APPS") ==
            PackageManager.PERMISSION_GRANTED
        val usual = known.keys.filter { canPause || it != "paused_apps_drop_target_label" }
        val seen = prefs(c).getStringSet("seen:$screen", emptySet()).orEmpty()
        val others = (seen - known.keys).filterNot { isSuggestion(c, it) }
        val suggestions = if (screen == HOME) {
            listOf(HOME, DRAWER)
                .flatMap { prefs(c).getStringSet("seen:$it", emptySet()).orEmpty() }
                .filter { isSuggestion(c, it) }
                .distinct()
        } else {
            emptyList()
        }
        return usual + (others + suggestions).sorted()
    }

    /** "Don't suggest app" and "Pin prediction". */
    private fun isSuggestion(c: Context, id: String) = listOf(id, name(c, id)).any {
        it.contains("predict", ignoreCase = true) || it.contains("suggest", ignoreCase = true)
    }

    fun items(c: Context, screen: String): List<String> {
        val order = order(c, screen)
        return defaults(c, screen).sortedBy { position(order, it) }
    }

    /** Turns every button back on and restores the launcher's order. */
    fun reset(c: Context, screen: String) {
        val edit = prefs(c).edit().remove("order:$screen")
        prefs(c).all.keys
            .filter { it.startsWith("$screen:") }
            .forEach { edit.remove(it) }
        edit.apply()
    }

    fun setOrder(c: Context, screen: String, ids: List<String>) = prefs(c).edit().putString("order:$screen", ids.joinToString(",")).apply()

    fun name(c: Context, id: String): String = known[id]?.let { c.getString(it.first) } ?: prefs(c).getString("name:$id", null) ?: id

    fun icon(c: Context, id: String): Bitmap? {
        val data = prefs(c).getString("icon:$id", null) ?: return null
        val bytes = Base64.decode(data, Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun order(c: Context, screen: String) = prefs(c).getString("order:$screen", "").orEmpty().split(",")

    private fun position(order: List<String>, id: String) = order.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }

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
            .filter { isOn(launcher, if (isSuggestion(launcher, it.first)) HOME else screen, it.first) }
            .sortedBy { position(order, it.first) }
            .map { it.second }
        shortcuts.clear()
        shortcuts.addAll(result)
    }
}

/** Row for the Home screen settings. */
@Composable
fun HomeAppMenuEntry() {
    val navController = LocalNavController.current
    ClickablePreference(
        label = "Edit apps pop-up menu items",
        onClick = { navController.navigate(AppMenu(AppMenuItems.HOME)) },
    )
}

/** Section for the App drawer settings. */
@Composable
fun DrawerMenuItemSwitches() {
    val navController = LocalNavController.current
    PreferenceGroup(heading = stringResource(R.string.popup_menu)) {
        ClickablePreference(
            label = "Edit pop-up menu items",
            onClick = { navController.navigate(AppMenu(AppMenuItems.DRAWER)) },
        )
    }
}

/** The editor, laid out like the home screen's own pop-up menu editor. */
@Composable
fun AppMenuPreferences(screen: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var order by remember(screen) { mutableStateOf(AppMenuItems.items(context, screen)) }
    var resets by remember { mutableIntStateOf(0) }
    val enabled = remember(screen) {
        mutableStateMapOf<String, Boolean>().apply {
            order.forEach { put(it, AppMenuItems.isOn(context, screen, it)) }
        }
    }

    PreferenceLayout(
        label = stringResource(R.string.popup_menu),
        backArrowVisible = !LocalIsExpandedScreen.current,
        isExpandedScreen = true,
        modifier = modifier,
    ) {
        Column {
            PreferenceGroupHeading(stringResource(R.string.preview_label))
            AppMenuPreview(order, enabled)
        }

        key(resets) {
            ReorderablePreferenceGroup(
                label = stringResource(R.string.popup_menu_items),
                items = order,
                defaultList = AppMenuItems.defaults(context, screen),
                onOrderChange = {
                    order = it
                    AppMenuItems.setOrder(context, screen, it)
                },
            ) { id, _, _ ->
                val interactionSource = remember { MutableInteractionSource() }
                ReorderableSwitchPreference(
                    label = AppMenuItems.name(context, id),
                    description = null,
                    checked = enabled[id] != false,
                    onCheckedChange = {
                        enabled[id] = it
                        AppMenuItems.setOn(context, screen, id, it)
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

        PreferenceGroup {
            ClickablePreference(
                label = "Reset to default",
                confirmationText = "Restore the default items and order?",
                onClick = {
                    AppMenuItems.reset(context, screen)
                    order = AppMenuItems.items(context, screen)
                    order.forEach { enabled[it] = AppMenuItems.isOn(context, screen, it) }
                    resets++
                },
            )
        }
    }
}

@Composable
private fun AppMenuPreview(order: List<String>, enabled: Map<String, Boolean>) {
    val shown = order.filter { enabled[it] != false }
    Surface(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxSize()
            .clip(MaterialTheme.shapes.large),
        color = if (isSelectedThemeDark) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceDim
        },
    ) {
        Column(modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp)) {
            order.forEach { id ->
                key(id) {
                    val index = shown.indexOf(id)
                    val large = MaterialTheme.shapes.large
                    val small = CornerSize(10)
                    val shape = when {
                        shown.size == 1 -> CircleShape

                        index == 0 -> RoundedCornerShape(large.topStart, large.topEnd, small, small)

                        index == shown.lastIndex ->
                            RoundedCornerShape(small, small, large.bottomStart, large.bottomEnd)

                        else -> RoundedCornerShape(small)
                    }
                    AnimatedVisibility(index >= 0) {
                        Column {
                            Surface(
                                shape = shape,
                                color = MaterialTheme.colorScheme.surfaceBright,
                                modifier = Modifier.widthIn(max = 240.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(16.dp).fillMaxWidth(),
                                ) {
                                    MenuIcon(id)
                                    Spacer(Modifier.width(16.dp))
                                    Text(AppMenuItems.name(LocalContext.current, id))
                                }
                            }
                            if (index != shown.lastIndex) Spacer(Modifier.height(2.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuIcon(id: String) {
    val context = LocalContext.current
    val known = AppMenuItems.known[id]
    if (known != null) {
        Icon(painterResource(known.second), null, Modifier.size(24.dp))
    } else {
        val bitmap = remember(id) { AppMenuItems.icon(context, id) }
        if (bitmap != null) Icon(bitmap.asImageBitmap(), null, Modifier.size(24.dp))
    }
}
