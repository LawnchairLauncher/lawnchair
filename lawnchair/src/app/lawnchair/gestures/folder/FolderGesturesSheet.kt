package app.lawnchair.gestures.folder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.gestures.type.GestureType
import app.lawnchair.ui.preferences.components.FolderGesturePreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.util.navigationBarsOrDisplayCutoutPadding
import app.lawnchair.views.ComposeBottomSheet
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.folder.FolderIcon

/**
 * Bottom sheet for picking a cover-mode folder's swipe gestures, one row per direction, reached
 * from the folder's long-press menu (see [FolderLongPress]).
 */
object FolderGesturesSheet {

    fun show(folderIcon: FolderIcon) {
        val launcher = Launcher.getLauncher(folderIcon.context)
        val folderId = folderIcon.mInfo.id
        AbstractFloatingView.closeAllOpenViews(launcher)
        ComposeBottomSheet.show(
            context = launcher,
            contentPaddings = PaddingValues(bottom = 64.dp),
        ) {
            FolderGestures(folderId = folderId)
        }
    }
}

@Composable
private fun FolderGestures(
    folderId: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .navigationBarsOrDisplayCutoutPadding()
            .fillMaxWidth()
            .padding(top = 16.dp),
    ) {
        PreferenceGroup(heading = stringResource(R.string.gestures_label)) {
            listOf(
                GestureType.SWIPE_UP,
                GestureType.SWIPE_DOWN,
                GestureType.SWIPE_LEFT,
                GestureType.SWIPE_RIGHT,
            ).forEach { gestureType ->
                FolderGesturePreference(
                    folderId = folderId,
                    gestureType = gestureType,
                    label = stringResource(id = gestureType.labelResId),
                )
            }
        }
    }
}
