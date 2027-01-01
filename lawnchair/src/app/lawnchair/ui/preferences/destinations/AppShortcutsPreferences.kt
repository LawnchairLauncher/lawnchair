package app.lawnchair.ui.preferences.destinations

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import android.os.UserHandle
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.lawnchair.ui.popup.ShortcutEdits
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.components.reorderable.ReorderableDragHandle
import app.lawnchair.ui.preferences.components.reorderable.ReorderablePreferenceGroup
import app.lawnchair.ui.preferences.components.reorderable.ReorderableSwitchPreference
import app.lawnchair.ui.preferences.navigation.AppShortcuts

@Composable
fun AppShortcutsPreferences(
    app: String,
    userHash: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val component = remember(app) { ComponentName.unflattenFromString(app) }
    val user = remember(userHash) {
        context.getSystemService(LauncherApps::class.java).profiles
            .firstOrNull { it.hashCode() == userHash } ?: Process.myUserHandle()
    }
    PreferenceLayout(
        label = remember(component) { component?.let { appName(context, it, user) } ?: "App shortcuts" },
        backArrowVisible = component != null || !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        // Drawing the page again after a reset makes every row read the defaults.
        var resets by remember { mutableIntStateOf(0) }
        if (component == null) {
            AppList()
        } else {
            key(resets) { AppDetail(component, user) { resets++ } }
        }
    }
}

/** Changes whenever the dock preview needs to be drawn again. */
var dockPreviewVersion by mutableIntStateOf(0)

@Composable
fun DockSuggestionsSwitch() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ShortcutEdits.dockSuggestions(context)) }
    PreferenceGroup {
        SwitchPreference(
            checked = on,
            onCheckedChange = {
                on = it
                ShortcutEdits.setDockSuggestions(context, it)
                dockPreviewVersion++
            },
            label = "App suggestions in empty dock spaces",
        )
    }
}

private fun appName(c: Context, app: ComponentName, user: UserHandle): String? = c.getSystemService(LauncherApps::class.java)
    .getActivityList(app.packageName, user)
    .firstOrNull { it.componentName == app }
    ?.label?.toString()

private data class AppRow(
    val component: ComponentName,
    val user: Int,
    val name: String,
    val count: Int,
    val icon: android.graphics.Bitmap,
)

@Composable
private fun AppList() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val rows = remember {
        val apps = context.getSystemService(LauncherApps::class.java)
        apps.profiles.flatMap { user ->
            ShortcutEdits.allShortcuts(context, user).groupBy { ShortcutEdits.owner(context, it) }
                .mapNotNull { (cn, list) ->
                    if (cn == null) return@mapNotNull null
                    val info = apps.getActivityList(cn.packageName, user)
                        .firstOrNull { it.componentName == cn } ?: return@mapNotNull null
                    val work = if (user == Process.myUserHandle()) "" else " (work)"
                    val icon = info.getBadgedIcon(0).toBitmap(96, 96)
                    AppRow(cn, user.hashCode(), "${info.label}$work", list.size, icon)
                }
        }.sortedBy { it.name.lowercase() }
    }
    PreferenceGroup {
        if (rows.isEmpty()) {
            PreferenceTemplate(
                title = { Text("No shortcuts found") },
                description = { Text("Lawnchair must be your default launcher") },
            )
        }
        rows.forEach { row ->
            PreferenceTemplate(
                title = { Text(row.name) },
                description = { Text("Shortcuts: ${row.count}") },
                startWidget = {
                    Image(row.icon.asImageBitmap(), null, Modifier.size(36.dp))
                },
                onClick = {
                    navController.navigate(AppShortcuts(row.component.flattenToString(), row.user))
                },
            )
        }
    }
}

@Composable
private fun AppDetail(app: ComponentName, user: UserHandle, onReset: () -> Unit) {
    val context = LocalContext.current
    var home by remember { mutableStateOf(ShortcutEdits.isHomeScreenOn(context, app, user)) }
    val byId = remember(home) {
        ShortcutEdits.shortcuts(context, app, user).associateBy { it.id }
    }
    var order by remember(home) { mutableStateOf(byId.keys.toList()) }
    val defaults = remember(home) { byId.values.sortedBy { it.rank }.map { it.id } }
    var on by remember { mutableStateOf(ShortcutEdits.isAppOn(context, app, user)) }
    var changes by remember { mutableIntStateOf(0) }
    var renaming by remember { mutableStateOf<ShortcutInfo?>(null) }

    PreferenceGroup {
        SwitchPreference(
            checked = on,
            onCheckedChange = {
                on = it
                ShortcutEdits.setAppOn(context, app, user, it)
            },
            label = "Show shortcuts for this app",
        )
        SwitchPreference(
            checked = home,
            onCheckedChange = {
                ShortcutEdits.setHomeScreenOn(context, app, user, it)
                home = it
            },
            label = "Include home screen shortcuts",
        )
    }

    key(home) {
        ReorderablePreferenceGroup(
            label = "Hold a handle and drag to reorder",
            items = order,
            defaultList = defaults,
            onOrderChange = { new ->
                order = new
                ShortcutEdits.saveOrder(context, new.mapNotNull { byId[it] })
            },
        ) { id, _, _ ->
            val shortcut = byId[id] ?: return@ReorderablePreferenceGroup
            val interactionSource = remember { MutableInteractionSource() }
            ReorderableSwitchPreference(
                label = remember(changes, id) { ShortcutEdits.name(context, shortcut) },
                description = null,
                checked = remember(changes, id) { ShortcutEdits.isShown(context, shortcut) },
                onCheckedChange = {
                    ShortcutEdits.setShown(context, shortcut, it)
                    changes++
                },
                dragHandle = {
                    ReorderableDragHandle(
                        scope = this,
                        interactionSource = interactionSource,
                        isDraggable = true,
                    )
                },
                enabled = on,
                interactionSource = interactionSource,
            )
        }
    }

    PreferenceGroup(heading = "Rename") {
        order.mapNotNull { byId[it] }.forEach { shortcut ->
            ClickablePreference(
                label = remember(changes, shortcut.id) { ShortcutEdits.name(context, shortcut) },
                onClick = { renaming = shortcut },
            )
        }
    }

    PreferenceGroup(heading = "Disable") {
        order.mapNotNull { byId[it] }.forEach { shortcut ->
            val shown = remember(changes, shortcut.id) { ShortcutEdits.isShown(context, shortcut) }
            val name = remember(changes, shortcut.id) { ShortcutEdits.name(context, shortcut) }
            ClickablePreference(
                label = if (shown) "Disable $name" else "Enable $name",
                onClick = {
                    ShortcutEdits.setShown(context, shortcut, !shown)
                    changes++
                },
            )
        }
    }

    PreferenceGroup {
        ClickablePreference(
            label = "Reset to default",
            confirmationText = "Restore this app's shortcut order, names and switches?",
            onClick = {
                ShortcutEdits.reset(context, app, user)
                onReset()
            },
        )
    }

    renaming?.let { shortcut ->
        var text by remember(shortcut.id) { mutableStateOf(ShortcutEdits.name(context, shortcut)) }
        fun save(value: String) {
            ShortcutEdits.rename(context, shortcut, value)
            changes++
            renaming = null
        }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { save(text) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { save("") }) { Text("Reset name") } },
        )
    }
}
