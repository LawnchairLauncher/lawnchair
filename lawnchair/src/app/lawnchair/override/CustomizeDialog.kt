package app.lawnchair.override

import android.app.Activity
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.BlankActivity
import app.lawnchair.gestures.type.GestureType
import app.lawnchair.launcher
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.preferences2.asState
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.preferences.components.AppGesturePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ClickableIcon
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.navigation.SelectIcon
import app.lawnchair.ui.util.addIfNotNull
import app.lawnchair.util.navigationBarsOrDisplayCutoutPadding
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.util.ComponentKey
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlinx.coroutines.launch

@Composable
fun CustomizeDialog(
    icon: @Composable () -> Unit,
    launchSelectIcon: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .navigationBarsOrDisplayCutoutPadding()
            .fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 24.dp)
                .clip(MaterialTheme.shapes.small)
                .addIfNotNull(launchSelectIcon) {
                    clickable(onClick = it)
                }
                .padding(all = 8.dp),
        ) {
            icon()
            if (launchSelectIcon != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(12.dp),
                    )
                }
            }
        }
        content?.let { it() }
    }
}

@Composable
fun CustomizeDialog(
    icon: Drawable,
    title: String,
    onTitleChange: (String) -> Unit,
    defaultTitle: String,
    launchSelectIcon: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val iconPainter = rememberDrawablePainter(drawable = icon)
    CustomizeDialog(
        icon = {
            Image(
                painter = iconPainter,
                contentDescription = null,
                modifier = Modifier.size(54.dp),
            )
        },
        launchSelectIcon = launchSelectIcon,
        modifier = modifier,
    ) {
        CustomizeDialogTextField(title, onTitleChange, defaultTitle)
        content?.let { it() }
    }
}

@Composable
fun CustomizeAppDialog(
    icon: Drawable,
    defaultTitle: String,
    componentKey: ComponentKey,
    modifier: Modifier = Modifier,
    onClose: () -> Unit,
) {
    val prefs = preferenceManager()
    val preferenceManager2 = preferenceManager2()
    val showComponentNames by preferenceManager2.showComponentNames.asState()
    val hiddenApps by preferenceManager2.hiddenApps.asState()
    val hiddenAppsAdapter = preferenceManager2.hiddenApps.getAdapter()
    val appsWithoutBadges by preferenceManager2.appsWithoutBadges.asState()
    val appsWithoutBadgesAdapter = preferenceManager2.appsWithoutBadges.getAdapter()
    val context = LocalContext.current
    var title by remember {
        mutableStateOf(prefs.customAppName[componentKey] ?: defaultTitle)
    }
    val launcherAppState = LauncherAppState.getInstance(context)

    val route = SelectIcon(componentKey.toString())

    Log.d("CustomizeDialog", route.toString())

    val scope = rememberCoroutineScope()
    val openIconPicker = {
        val intent = PreferenceActivity.createIntent(context, route)
        scope.launch {
            val result = BlankActivity.startBlankActivityForResult(context as Activity, intent)
            if (result.resultCode == Activity.RESULT_OK) {
                onClose()
            }
        }
        Unit
    }

    DisposableEffect(Unit) {
        onDispose {
            val previousTitle = prefs.customAppName[componentKey]
            val newTitle = if (title != defaultTitle) title else null
            if (newTitle != previousTitle) {
                prefs.customAppName[componentKey] = newTitle
                val model = launcherAppState.model
                model.onAppIconChanged(componentKey.componentName.packageName, componentKey.user)
            }
        }
    }
    CustomizeDialog(
        icon = icon,
        title = title,
        onTitleChange = { title = it },
        defaultTitle = defaultTitle,
        launchSelectIcon = openIconPicker,
        modifier = modifier,
    ) {
        PreferenceGroup(
            description = componentKey.componentName.flattenToString(),
            showDescription = showComponentNames,
        ) {
            val stringKey = componentKey.toString()
            SwitchPreference(
                checked = hiddenApps.contains(stringKey),
                label = stringResource(id = R.string.hide_from_drawer),
                onCheckedChange = { newValue ->
                    val newSet = hiddenApps.toMutableSet()
                    if (newValue) newSet.add(stringKey) else newSet.remove(stringKey)
                    hiddenAppsAdapter.onChange(newSet)
                },
            )
            SwitchPreference(
                checked = appsWithoutBadges.contains(stringKey),
                label = stringResource(id = R.string.hide_badge),
                onCheckedChange = { newValue ->
                    val newSet = appsWithoutBadges.toMutableSet()
                    if (newValue) newSet.add(stringKey) else newSet.remove(stringKey)
                    appsWithoutBadgesAdapter.onChange(newSet)
                },
            )
        }
        if (context.launcher.stateManager.state != LauncherState.ALL_APPS) {
            PreferenceGroup(heading = stringResource(R.string.gestures_label)) {
                listOf(
                    GestureType.SWIPE_UP,
                    GestureType.SWIPE_DOWN,
                    GestureType.SWIPE_LEFT,
                    GestureType.SWIPE_RIGHT,
                ).map { gestureType ->
                    AppGesturePreference(
                        componentKey,
                        gestureType,
                        stringResource(id = gestureType.labelResId),
                    )
                }
            }
        }
    }
}

@Composable
fun CustomizeDialogTextField(
    title: String,
    onTitleChange: (String) -> Unit,
    defaultTitle: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = title,
        onValueChange = onTitleChange,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        trailingIcon = {
            if (title != defaultTitle) {
                ClickableIcon(
                    painter = painterResource(id = R.drawable.ic_undo),
                    onClick = { onTitleChange(defaultTitle) },
                )
            }
        },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedTextColor = MaterialTheme.colorScheme.onSurface,
        ),
        shape = MaterialTheme.shapes.large,
        label = { Text(text = stringResource(id = R.string.label)) },
        isError = title.isEmpty(),
    )
}

@Composable
fun CustomizeFolderDialog(
    icon: @Composable () -> Unit,
    title: String,
    coverMode: Boolean,
    onTitleChange: (String) -> Unit,
    onCoverModeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    CustomizeDialog(
        icon = icon,
        launchSelectIcon = null,
        modifier = modifier,
        content = {
            OutlinedTextField(
                value = title,
                onValueChange = onTitleChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                ),
                shape = MaterialTheme.shapes.large,
                placeholder = { Text(text = stringResource(id = R.string.unnamed_folder)) },
                label = { Text(text = stringResource(id = R.string.label)) },
            )
            PreferenceGroup {
                SwitchPreference(
                    checked = coverMode,
                    label = stringResource(id = R.string.enable_cover_mode),
                    description = stringResource(id = R.string.enable_cover_mode_description),
                    onCheckedChange = onCoverModeChange,
                )
            }
        },
    )
}
