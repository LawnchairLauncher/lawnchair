package app.lawnchair.ui.preferences.destinations

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.LawnchairApp
import app.lawnchair.ui.preferences.components.controls.PreferenceCategory
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.navigation.About
import app.lawnchair.ui.preferences.navigation.AppDrawer
import app.lawnchair.ui.preferences.navigation.AppShortcuts
import app.lawnchair.ui.preferences.navigation.BackupAndRestore
import app.lawnchair.ui.preferences.navigation.Dock
import app.lawnchair.ui.preferences.navigation.ExperimentalFeatures
import app.lawnchair.ui.preferences.navigation.Folders
import app.lawnchair.ui.preferences.navigation.General
import app.lawnchair.ui.preferences.navigation.Gestures
import app.lawnchair.ui.preferences.navigation.GlassBlur
import app.lawnchair.ui.preferences.navigation.HomeScreen
import app.lawnchair.ui.preferences.navigation.PreferenceRootRoute
import app.lawnchair.ui.preferences.navigation.Quickstep
import app.lawnchair.ui.preferences.navigation.Search
import app.lawnchair.ui.preferences.navigation.Smartspace
import com.android.launcher3.BuildConfig
import com.android.launcher3.R

private class Page(
    val title: String,
    val keywords: String,
    val icon: Int,
    val route: PreferenceRootRoute,
    val id: String = "",
)

// Individual settings, listed under the page that holds them.
private val settingNames = mapOf(
    "general" to "Icon pack|Themed icons|Icon shape|Reshape unthemed icons|Make adaptive|Colored backgrounds|Replace white backgrounds|Theme|Accent color|Font|Home screen rotation|Notification dots|Background lightness",
    "home" to "Home screen grid|Status bar|Icon size|Show labels|Lock home screen|Add new apps to home screen|Wallpaper scrolling|Edit apps pop-up menu items|Edit shortcuts",
    "smartspace" to "Date|Time|Weather|Battery status|Now playing",
    "dock" to "Dock icons|Dock search bar|Dock background|App suggestions in empty dock spaces",
    "drawer" to "App drawer columns|Hidden apps|App drawer folders|Edit pop-up menu items|Background opacity",
    "search" to "Web suggestions|Search provider|Contacts|Files|Auto show keyboard",
    "folders" to "Folder columns|Folder rows|Folder background opacity",
    "gestures" to "Double tap|Swipe up|Swipe down|Home button|Back press",
)

@Composable
fun SettingsSearch(
    onNavigate: (PreferenceRootRoute) -> Unit,
    showAppDrawer: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }

    val pages = listOfNotNull(
        Page(stringResource(R.string.general_label), "icon pack themed icons shape theme dark color accent font rotation notification dots", R.drawable.ic_general, General, "general"),
        Page(stringResource(R.string.home_screen_label), "grid rows columns wallpaper status bar icon size label lock layout", R.drawable.ic_home_screen, HomeScreen, "home"),
        Page(stringResource(R.string.smartspace_widget), "at a glance date time weather battery now playing", R.drawable.ic_smartspace, Smartspace, "smartspace"),
        Page(stringResource(R.string.dock_label), "hotseat dock icons search bar background", R.drawable.ic_dock, Dock, "dock"),
        Page("App shortcuts", "hide rename reorder long press menu edit", R.drawable.ic_edit_shortcuts, AppShortcuts()),
        Page(stringResource(R.string.app_drawer_label), "hidden apps columns drawer folders sort background opacity", R.drawable.ic_apps, AppDrawer, "drawer")
            .takeIf { showAppDrawer },
        Page(stringResource(R.string.search_bar_label), "search web suggestions provider contacts files keyboard", R.drawable.ic_search, Search(), "search"),
        Page(stringResource(R.string.folders_label), "folder columns rows preview background", R.drawable.ic_folder, Folders, "folders"),
        Page(stringResource(R.string.glass_blur_label), "blur glass transparency", R.drawable.ic_glass_blur, GlassBlur),
        Page(stringResource(R.string.gestures_label), "double tap swipe home button back sleep", R.drawable.ic_gestures, Gestures, "gestures"),
        Page(stringResource(R.string.quickstep_label), "recents quickswitch overview multitasking clear all", R.drawable.ic_quickstep, Quickstep)
            .takeIf { LawnchairApp.isRecentsEnabled || BuildConfig.DEBUG },
        Page(stringResource(R.string.backup_and_restore_label), "backup restore export import", R.drawable.backup_restore, BackupAndRestore),
        Page(stringResource(R.string.experimental_features_label), "experimental labs", R.drawable.ic_about, ExperimentalFeatures),
        Page(stringResource(R.string.about_label), "version update licenses credits", R.drawable.ic_about, About),
    )

    Column(modifier) {
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            placeholder = { Text("Search settings") },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = if (query.isEmpty()) {
                null
            } else {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                    }
                }
            },
        )
        Spacer(Modifier.height(12.dp))

        AnimatedContent(
            targetState = query.isNotBlank(),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "settingsSearch",
        ) { searching ->
            if (!searching) {
                Column { content() }
            } else {
                // Every typed word must appear in the page name or its keywords.
                val words = query.trim().lowercase().split(Regex("\\s+"))
                fun matches(text: String) = words.all { it in text.lowercase() }
                val settings = pages.flatMap { page ->
                    settingNames[page.id].orEmpty().split("|")
                        .filter { it.isNotEmpty() && matches(it) }
                        .map { Page(it, "In ${page.title}", page.icon, page.route) }
                }
                val results = settings + pages.filter { matches("${it.title} ${it.keywords}") }
                Column(Modifier.animateContentSize()) {
                    if (results.isEmpty()) {
                        Text("No settings found", Modifier.padding(horizontal = 32.dp, vertical = 16.dp))
                    } else {
                        PreferenceGroup {
                            results.forEach { page ->
                                PreferenceCategory(
                                    label = page.title,
                                    description = page.keywords,
                                    iconResource = page.icon,
                                    onNavigate = { onNavigate(page.route) },
                                    isSelected = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
