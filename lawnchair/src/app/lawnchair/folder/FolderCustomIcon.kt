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
import app.lawnchair.util.kotlinxJson
import com.android.launcher3.LauncherAppState
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BitmapInfo.Companion.FLAG_THEMED
import com.android.launcher3.icons.LauncherIcons
import com.android.launcher3.icons.mono.ThemedIconDrawable
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * LC: draws the custom icon of a home screen folder in place of its preview, with the same shape
 * and theme as app icons. Icon pack icons are loaded in the background; until one is ready the
 * folder keeps its normal preview. A failed load is retried after a while, e.g. for an icon pack
 * that is installed after a restore.
 *
 * The icon is stored in the folder's own database row ([FolderInfo.customIcon]), so it stays
 * with the folder on grid changes and is removed together with it.
 */
object FolderCustomIcon {

    private const val TAG = "FolderCustomIcon"

    // A failed load (e.g. the icon pack is not installed yet) is tried again after this time.
    private const val RETRY_MS = 30_000L

    /** An icon together with everything its rendering depends on. */
    private data class Key(
        val icon: FolderIconOverride,
        val iconState: ThemeManager.IconState,
        val bitmapSize: Int,
        val themeColors: List<Int>?,
    )

    private val cache = HashMap<Key, Drawable>()
    private val failedAt = HashMap<Key, Long>()

    // Views waiting for an icon that is being loaded; all are redrawn when it is ready.
    private val waiting = HashMap<Key, MutableSet<View>>()

    // Decoded FolderInfo.customIcon values, so drawing doesn't parse JSON every frame.
    private val decoded = HashMap<String, FolderIconOverride?>()

    /** The custom icon picked for [info], or null. Called on the main thread. */
    private fun iconOf(info: FolderInfo): FolderIconOverride? {
        val json = info.customIcon ?: return null
        return decoded.getOrPut(json) { FolderIconOverride.decode(json) }
    }

    private fun keyOf(context: Context, info: FolderInfo): Key? {
        val icon = iconOf(info) ?: return null
        val themeManager = ThemeManager.INSTANCE.get(context)
        return Key(
            icon = icon,
            iconState = themeManager.iconState,
            bitmapSize = LauncherAppState.getIDP(context).iconBitmapSize,
            themeColors = if (themeManager.isIconThemeEnabled) ThemedIconDrawable.getColors(context).toList() else null,
        )
    }

    /**
     * Sets the custom icon of the home screen folder [folderId], or with null removes it. The
     * folder's row is updated in the launcher database and the folder is redrawn.
     */
    @JvmStatic
    fun setIcon(context: Context, folderId: Int, icon: FolderIconOverride?) {
        val json = icon?.let { kotlinxJson.encodeToString(it) }
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { taskController, dataModel, _ ->
            val info = dataModel.itemsIdMap[folderId] as? FolderInfo ?: return@enqueueModelUpdateTask
            if (info.customIcon == json) return@enqueueModelUpdateTask
            info.customIcon = json
            taskController.getModelWriter().updateItemInDatabase(info)
            taskController.bindUpdatedWorkspaceItems(listOf(info))
        }
    }

    /** Calls [callback] on the main thread with the custom icon of the folder [folderId], or null. */
    @JvmStatic
    fun loadIcon(context: Context, folderId: Int, callback: (FolderIconOverride?) -> Unit) {
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { _, dataModel, _ ->
            val json = (dataModel.itemsIdMap[folderId] as? FolderInfo)?.customIcon
            MAIN_EXECUTOR.execute { callback(json?.let(FolderIconOverride::decode)) }
        }
    }

    /** Calls [callback] on the main thread with the number of home screen folders with a custom icon. */
    fun countIcons(context: Context, callback: (Int) -> Unit) {
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { _, dataModel, _ ->
            val count = dataModel.itemsIdMap.count { it is FolderInfo && it.customIcon != null }
            MAIN_EXECUTOR.execute { callback(count) }
        }
    }

    /**
     * Removes the custom icons of all home screen folders. Returns once the model thread is done
     * with it, so the model can safely be reloaded afterwards.
     */
    suspend fun resetAll(context: Context) {
        LauncherAppState.getInstance(context).model.enqueueModelUpdateTask { taskController, dataModel, _ ->
            val folders = dataModel.itemsIdMap.filterIsInstance<FolderInfo>().filter { it.customIcon != null }
            val writer = taskController.getModelWriter()
            folders.forEach {
                it.customIcon = null
                writer.updateItemInDatabase(it)
            }
            taskController.bindUpdatedWorkspaceItems(folders)
        }
        withContext(MODEL_EXECUTOR.asCoroutineDispatcher()) {}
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
    fun isLoaded(context: Context, info: FolderInfo): Boolean {
        val key = keyOf(context, info) ?: return false
        return cache.containsKey(key)
    }

    private fun get(view: View, info: FolderInfo): Drawable? {
        val context = view.context
        val key = keyOf(context, info) ?: return null
        cache[key]?.let { return it }
        failedAt[key]?.let { if (SystemClock.uptimeMillis() - it < RETRY_MS) return null }

        val views = waiting[key]
        if (views != null) {
            views += view
            return null
        }
        waiting[key] = Collections.newSetFromMap(WeakHashMap<View, Boolean>()).apply { add(view) }
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val bitmap = try {
                val dpi = LauncherAppState.getIDP(appContext).fillResIconDpi
                IconPackProvider.INSTANCE.get(appContext)
                    .getDrawable(key.icon.toIconPickerItem().toIconEntry(), dpi, Process.myUserHandle())
                    ?.let { icon -> LauncherIcons.obtain(appContext).use { it.createBadgedIconBitmap(icon) } }
            } catch (e: Exception) {
                Log.w(TAG, "Could not load folder icon ${key.icon}", e)
                null
            }
            MAIN_EXECUTOR.execute {
                if (bitmap != null) {
                    // Icons rendered for a previous shape, size or theme are not used anymore.
                    cache.keys.removeAll { it.copy(icon = key.icon) != key }
                    val flags = if (key.themeColors != null) FLAG_THEMED else 0
                    cache[key] = bitmap.newIcon(context, flags, Utilities.getIconShapeOrNull(context))
                    failedAt.remove(key)
                } else {
                    failedAt[key] = SystemClock.uptimeMillis()
                }
                // A folder's dot depends on whether its custom icon is shown (see FolderIcon).
                waiting.remove(key)?.forEach { if (it is FolderIcon) it.updateDotInfo() else it.invalidate() }
            }
        }
        return null
    }
}
