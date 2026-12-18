package app.lawnchair.folder

import android.content.Context
import android.view.View
import androidx.core.content.edit
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.Launcher
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.touch.ItemClickHandler

/**
 * "Cover mode" makes a folder display and behave like a single app: its icon shows the folder's
 * first app and a tap launches that app directly, while swiping up still opens the folder to
 * reveal its contents. Each swipe direction can be given another action per folder (see
 * [FolderCoverModeGestureListener] and [FolderGesturesSheet]). The toggle and rendering live on [FolderIcon] itself
 * ([FolderIcon.toggleCoverMode], [FolderIcon.updateCoverMode]); this object holds the shared
 * decisions both that class and [ItemClickHandler] need to agree on.
 */
object FolderCoverMode {

    fun isEnabled(info: FolderInfo): Boolean = info.hasOption(FolderInfo.FLAG_COVER_MODE)

    /**
     * The app cover mode should represent, i.e. the first item in the folder's current preview
     * order. Returns null when cover mode is off, the folder is empty, or its first item can't
     * stand in for a single app (e.g. an app pair) -- callers should fall back to the folder's
     * normal behavior in that case. This is always read live from the folder's contents, so an
     * uninstalled cover app or a reordered folder is picked up automatically the next time it's
     * checked, with no extra state to keep in sync.
     */
    fun getCoverItem(folderIcon: FolderIcon): WorkspaceItemInfo? {
        if (!isEnabled(folderIcon.mInfo)) return null
        return folderIcon.getPreviewItemsOnPage(0).firstOrNull() as? WorkspaceItemInfo
    }

    /**
     * Launches the folder's cover app in place of opening the folder.
     * @return false when cover mode isn't applicable, so the caller should open the folder as
     * usual.
     */
    fun launchCoverApp(view: View, folderIcon: FolderIcon): Boolean {
        val item = getCoverItem(folderIcon) ?: return false
        ItemClickHandler.onClickAppShortcut(view, item, Launcher.getLauncher(view.context))
        return true
    }

    fun createGestureListener(folderIcon: FolderIcon): FolderCoverModeGestureListener = FolderCoverModeGestureListener(folderIcon, PreferenceManager2.getInstance(folderIcon.context))

    /**
     * Called once a new folder has been added to the database (so it has its id): starts it from
     * the default swipe gestures, since launcher item ids can be reused after a folder is deleted,
     * and in cover mode when "Make new folders covers" is on.
     */
    fun onFolderAdded(launcher: Launcher, info: FolderInfo) {
        val prefs = PreferenceManager2.getInstance(launcher)
        prefs.resetGesturesForFolderAsync(info.id)
        if (prefs.newFoldersUseCoverMode.firstCached()) {
            info.setOption(FolderInfo.FLAG_COVER_MODE, true, launcher.modelWriter)
        }
    }

    private const val STATE_PREFS_NAME = "folder_cover_mode"
    private const val KEY_DEFAULT_LAYOUT = "default_layout"
    private const val KEY_DEFAULT_LAYOUT_FOLDERS = "default_layout_folders"

    /**
     * Called when the launcher had to load its default layout, e.g. after a restore was rolled
     * back or dropped. The user's own layout may come back later, so folder gestures aren't
     * pruned while the home screen still has the default layout's folders (see [pruneGestures]),
     * across restarts too.
     */
    @JvmStatic
    fun onDefaultLayoutLoaded(context: Context) {
        statePrefs(context).edit(commit = true) {
            putBoolean(KEY_DEFAULT_LAYOUT, true)
            remove(KEY_DEFAULT_LAYOUT_FOLDERS)
        }
    }

    /**
     * Drops the stored swipe gestures of folders that are no longer on the home screen or dock
     * (deleted, or re-created with new ids, e.g. by a grid size change). Called after a bind.
     * Not while the home screen has a default layout's folders: that layout is only taken as
     * the user's once its folders change, or another layout replaces it.
     */
    fun pruneGestures(launcher: Launcher) {
        val folderIds = mutableSetOf<Int>()
        launcher.workspace.mapOverItems { info, _ ->
            if (info is FolderInfo) folderIds += info.id
            false
        }
        val state = statePrefs(launcher)
        if (state.getBoolean(KEY_DEFAULT_LAYOUT, false)) {
            val current = folderIds.map { it.toString() }.toSet()
            val recorded = state.getStringSet(KEY_DEFAULT_LAYOUT_FOLDERS, null)
            when {
                recorded == null -> {
                    state.edit { putStringSet(KEY_DEFAULT_LAYOUT_FOLDERS, current) }
                    return
                }

                recorded == current -> return

                else -> state.edit {
                    remove(KEY_DEFAULT_LAYOUT)
                    remove(KEY_DEFAULT_LAYOUT_FOLDERS)
                }
            }
        }
        PreferenceManager2.getInstance(launcher).pruneFolderGestures(folderIds)
    }

    private fun statePrefs(context: Context) = context.applicationContext.getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)
}
