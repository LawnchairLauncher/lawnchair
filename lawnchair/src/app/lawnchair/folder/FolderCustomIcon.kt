package app.lawnchair.folder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.override.ShortcutCustomization
import app.lawnchair.override.ShortcutOverrides
import app.lawnchair.util.kotlinxJson
import com.android.launcher3.LauncherAppState
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.util.Collections
import java.util.WeakHashMap

/**
 * LC: draws the custom icon of a home screen folder in place of its preview. Icon pack icons are
 * loaded in the background; until one is ready the folder keeps its normal preview. A failed load
 * is retried after a while, e.g. for an icon pack that is installed after a restore.
 *
 * The icon is stored in the folder's own database row ([FolderInfo.customIcon]), so it stays
 * with the folder on grid changes and is removed together with it.
 */
object FolderCustomIcon {

    private const val TAG = "FolderCustomIcon"

    // A failed load (e.g. the icon pack is not installed yet) is tried again after this time.
    private const val RETRY_MS = 30_000L

    private val cache = HashMap<FolderIconOverride, Drawable>()
    private val failedAt = HashMap<FolderIconOverride, Long>()

    // Views waiting for an icon that is being loaded; all are redrawn when it is ready.
    private val waiting = HashMap<FolderIconOverride, MutableSet<View>>()

    // Decoded FolderInfo.customIcon values, so drawing doesn't parse JSON every frame.
    private val decoded = HashMap<String, FolderIconOverride?>()

    /** The custom icon picked for [info], or null. Called on the main thread. */
    private fun iconOf(info: FolderInfo): FolderIconOverride? {
        val json = info.customIcon ?: return null
        return decoded.getOrPut(json) { FolderIconOverride.decode(json) }
    }

    /**
     * Sets the custom icon of the home screen folder or pinned shortcut [folderId], or with null
     * removes it. The item's row is updated in the launcher database and the item is redrawn.
     */
    @JvmStatic
    fun setIcon(context: Context, folderId: Int, icon: FolderIconOverride?) {
        val json = icon?.let { kotlinxJson.encodeToString(it) }
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { taskController, dataModel, _ ->
            val item = dataModel.itemsIdMap[folderId]
            if (item is WorkspaceItemInfo) {
                ShortcutOverrides.update(taskController, dataModel, item) { it.copy(icon = icon) }
                return@enqueueModelUpdateTask
            }
            val info = item as? FolderInfo ?: return@enqueueModelUpdateTask
            if (info.customIcon == json) return@enqueueModelUpdateTask
            info.customIcon = json
            taskController.getModelWriter().updateItemInDatabase(info)
            taskController.bindUpdatedWorkspaceItems(listOf(info))
        }
    }

    /**
     * Calls [callback] on the main thread with the custom icon of the folder or pinned shortcut
     * [folderId], or null.
     */
    @JvmStatic
    fun loadIcon(context: Context, folderId: Int, callback: (FolderIconOverride?) -> Unit) {
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { _, dataModel, _ ->
            val icon = when (val item = dataModel.itemsIdMap[folderId]) {
                is FolderInfo -> item.customIcon?.let(FolderIconOverride::decode)
                is WorkspaceItemInfo -> ShortcutCustomization.decode(item.customization)?.icon
                else -> null
            }
            MAIN_EXECUTOR.execute { callback(icon) }
        }
    }

    /**
     * Draws the folder's custom icon into [bounds] and returns true, or returns false when the
     * folder has none (or it is still loading) and the normal preview should be drawn.
     */
    @JvmStatic
    fun draw(view: View, info: FolderInfo, canvas: Canvas, bounds: Rect): Boolean {
        if (bounds.isEmpty) return false
        val drawable = get(view, info) ?: return false
        drawable.bounds = bounds
        drawable.draw(canvas)
        return true
    }

    /** Whether the folder's custom icon is loaded, so [draw] draws it. */
    @JvmStatic
    fun isLoaded(info: FolderInfo): Boolean {
        val icon = iconOf(info) ?: return false
        return cache.containsKey(icon)
    }

    private fun get(view: View, info: FolderInfo): Drawable? {
        val context = view.context
        val icon = iconOf(info) ?: return null
        cache[icon]?.let { return it }
        failedAt[icon]?.let { if (SystemClock.uptimeMillis() - it < RETRY_MS) return null }

        val views = waiting[icon]
        if (views != null) {
            views += view
            return null
        }
        waiting[icon] = Collections.newSetFromMap(WeakHashMap<View, Boolean>()).apply { add(view) }
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val drawable = try {
                val dpi = LauncherAppState.getIDP(appContext).fillResIconDpi
                IconPackProvider.INSTANCE.get(appContext)
                    .getDrawable(icon.toIconPickerItem().toIconEntry(), dpi, Process.myUserHandle())
            } catch (e: Exception) {
                Log.w(TAG, "Could not load folder icon $icon", e)
                null
            }
            MAIN_EXECUTOR.execute {
                if (drawable != null) {
                    cache[icon] = drawable
                    failedAt.remove(icon)
                } else {
                    failedAt[icon] = SystemClock.uptimeMillis()
                }
                // A folder's dot depends on whether its custom icon is shown (see FolderIcon).
                waiting.remove(icon)?.forEach { if (it is FolderIcon) it.updateDotInfo() else it.invalidate() }
            }
        }
        return null
    }
}
