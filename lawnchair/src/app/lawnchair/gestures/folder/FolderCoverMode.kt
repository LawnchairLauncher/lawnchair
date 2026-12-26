package app.lawnchair.gestures.folder

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.provider.BaseColumns
import android.util.Log
import android.view.View
import androidx.core.content.edit
import app.lawnchair.backup.LawnchairBackup
import app.lawnchair.deck.LawndeckManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.touch.ItemClickHandler
import com.android.launcher3.views.BaseDragLayer

data class CoverOpenAnimationParams(
    @JvmField val initialScale: Float,
    @JvmField val posX: Int,
    @JvmField val posY: Int,
)

data class CoverCloseMorphData(
    @JvmField val coverItem: ItemInfo,
    @JvmField val endTranslationX: Float,
    @JvmField val endTranslationY: Float,
    @JvmField val endScale: Float,
)

/**
 * "Cover mode" makes a folder display and behave like a single app: its icon shows the folder's
 * first app and a tap launches that app directly, while swiping up still opens the folder to
 * reveal its contents. Each swipe direction can be given another action per folder (see
 * [FolderCoverModeGestureListener] and [FolderGesturesSheet]).
 */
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
     * Drops the stored swipe gestures of folders that no longer exist (deleted, or re-created with
     * new ids, e.g. by a grid size change). Called after a bind. The folders come from the loaded
     * model, not the placed views, so a folder that's only out of view (e.g. on a dock page a
     * vertical dock doesn't show) keeps its gestures, and from the layouts Lawn Deck keeps aside.
     * Not while the home screen has a default layout's folders: that layout is only taken as the
     * user's once its folders change, or another layout replaces it. Not at all while a restore
     * that didn't complete can still put the earlier layout back
     * ([LawnchairBackup.isRollbackPending]).
     */
    fun pruneGestures(launcher: Launcher) {
        val context = launcher.applicationContext
        launcher.model.loadAsync { dataModel ->
            // Runs on the model thread; without a loaded model, nothing is known to be gone.
            dataModel ?: return@loadAsync
            // The layout in place may only stand in until the earlier one goes back.
            if (LawnchairBackup.isRollbackPending(context)) return@loadAsync
            // The stored gestures first: one saved after this, e.g. for a new folder, is never pruned.
            val prefs = PreferenceManager2.getInstance(context)
            val storedKeys = prefs.folderGestureKeys()
            // Folders of a layout Lawn Deck keeps aside to switch back to count as existing too.
            val savedLayoutFolderIds = savedLayoutFolderIds(context) ?: return@loadAsync
            val folderIds = dataModel.itemsIdMap.filterIsInstance<FolderInfo>().mapTo(mutableSetOf()) { it.id } + savedLayoutFolderIds
            val state = statePrefs(context)
            if (state.getBoolean(KEY_DEFAULT_LAYOUT, false)) {
                val current = folderIds.map { it.toString() }.toSet()
                val recorded = state.getStringSet(KEY_DEFAULT_LAYOUT_FOLDERS, null)
                when {
                    recorded == null -> {
                        state.edit { putStringSet(KEY_DEFAULT_LAYOUT_FOLDERS, current) }
                        return@loadAsync
                    }

                    recorded == current -> return@loadAsync

                    else -> state.edit {
                        remove(KEY_DEFAULT_LAYOUT)
                        remove(KEY_DEFAULT_LAYOUT_FOLDERS)
                    }
                }
            }
            prefs.pruneFolderGestures(storedKeys, folderIds)
        }
    }

    /**
     * The folder ids in the layouts Lawn Deck keeps aside (see
     * [LawndeckManager.savedLayoutDatabases]), or null when they can't be listed or one of them
     * can't be read, so nothing is pruned that time.
     */
    private fun savedLayoutFolderIds(context: Context): Set<Int>? {
        val ids = mutableSetOf<Int>()
        val files = LawndeckManager.savedLayoutDatabases(context) ?: run {
            Log.w(TAG, "Can't list the saved layouts; not pruning folder gestures")
            return null
        }
        for (file in files) {
            try {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery(
                        "SELECT ${BaseColumns._ID} FROM ${LauncherSettings.Favorites.TABLE_NAME} " +
                            "WHERE ${LauncherSettings.Favorites.ITEM_TYPE} = ${LauncherSettings.Favorites.ITEM_TYPE_FOLDER}",
                        null,
                    ).use { cursor ->
                        while (cursor.moveToNext()) ids += cursor.getInt(0)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Can't read the saved layout ${file.name}; not pruning folder gestures", e)
                return null
            }
        }
        return ids
    }

    private const val TAG = "FolderCoverMode"

    private fun statePrefs(context: Context) = context.applicationContext.getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)

    /** Fallback when spring animations are disabled */
    @JvmStatic
    fun getDefaultCoverOpenAnimationParams(
        scaledRadius: Int,
        pivotX: Float,
        pivotY: Float,
        iconBounds: Rect,
        scale: Float,
        folderScale: Float,
        previewOffsetX: Int,
        previewOffsetY: Int,
    ): CoverOpenAnimationParams {
        val initialScale = scale
        val targetX = (scaledRadius + previewOffsetX) / folderScale
        val targetY = (scaledRadius + previewOffsetY) / folderScale

        val posX =
            if (scale == 1f) {
                (targetX - iconBounds.centerX()).toInt()
            } else {
                (targetX - pivotX - scale * (iconBounds.centerX() - pivotX)).toInt()
            }

        val posY =
            if (scale == 1f) {
                (targetY - iconBounds.centerY()).toInt()
            } else {
                (targetY - pivotY - scale * (iconBounds.centerY() - pivotY)).toInt()
            }

        return CoverOpenAnimationParams(
            initialScale = initialScale,
            posX = posX,
            posY = posY,
        )
    }

    /** Default closing animation when spring animation is enabled */
    @JvmStatic
    fun computeSpringCoverCloseMorphData(
        folder: Folder,
        dragLayer: BaseDragLayer<*>,
        deviceProfile: DeviceProfile,
        xDistance: Float,
        yDistance: Float,
        contentEndScale: Float,
    ): CoverCloseMorphData? {
        val coverItem = getCoverItem(folder.folderIcon) ?: return null
        if (folder.content.currentPage != 0) return null
        val coverView =
            folder.getItemsOnPage(0).firstOrNull { it.tag === coverItem } as? BubbleTextView
                ?: return null

        val iconSizePx = deviceProfile.iconSizePx
        val targetPts =
            floatArrayOf(
                ((folder.folderIcon.width - iconSizePx) / 2).toFloat(),
                folder.folderIcon.paddingTop.toFloat(),
            )
        val folderIconScale =
            dragLayer.getDescendantCoordRelativeToSelf(folder.folderIcon, targetPts)
        val targetSize = iconSizePx * folderIconScale

        val contentTL = floatArrayOf(0f, 0f)
        dragLayer.getDescendantCoordRelativeToSelf(folder.content, contentTL)

        val iconBounds = Rect()
        coverView.getIconBounds(iconBounds)
        val iconSize = coverView.iconSize.toFloat()
        val viewOrigin = floatArrayOf(0f, 0f)
        dragLayer.getDescendantCoordRelativeToSelf(coverView, viewOrigin)
        contentTL[0] -= folder.translationX
        contentTL[1] -= folder.translationY
        viewOrigin[0] -= folder.translationX
        viewOrigin[1] -= folder.translationY
        val iconTLInContentX = viewOrigin[0] - contentTL[0]
        val iconTLInContentY = viewOrigin[1] - contentTL[1]

        val pivotX = coverView.pivotX
        val pivotY = coverView.pivotY
        val endScale = targetSize / (contentEndScale * iconSize)
        val endTranslationX =
            (targetPts[0] - contentTL[0] - xDistance) / contentEndScale -
                iconTLInContentX -
                pivotX -
                endScale * (iconBounds.left - pivotX)
        val endTranslationY =
            (targetPts[1] - contentTL[1] - yDistance) / contentEndScale -
                iconTLInContentY -
                pivotY -
                endScale * (iconBounds.top - pivotY)
        return CoverCloseMorphData(
            coverItem = coverItem,
            endTranslationX = endTranslationX,
            endTranslationY = endTranslationY,
            endScale = endScale,
        )
    }
}
