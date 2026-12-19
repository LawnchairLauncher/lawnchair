package app.lawnchair.folder

import android.view.View
import com.android.launcher3.Launcher
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.touch.ItemClickHandler

object FolderCoverMode {

    fun isEnabled(info: FolderInfo): Boolean = info.hasOption(FolderInfo.FLAG_COVER_MODE)

    fun getCoverItem(folderIcon: FolderIcon): WorkspaceItemInfo? {
        if (!isEnabled(folderIcon.mInfo)) return null
        return folderIcon.mInfo.getContents().firstOrNull() as? WorkspaceItemInfo
    }

    fun launchCoverApp(view: View, folderIcon: FolderIcon): Boolean {
        val item = getCoverItem(folderIcon) ?: return false
        ItemClickHandler.onClickAppShortcut(view, item, Launcher.getLauncher(view.context))
        return true
    }

    fun createGestureListener(folderIcon: FolderIcon): View.OnTouchListener = FolderCoverModeGestureListener(folderIcon)
}
