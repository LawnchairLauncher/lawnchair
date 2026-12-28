package app.lawnchair.gestures.folder

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.annotation.WorkerThread
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.util.kotlinxJson
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.BitmapInfo.Companion.FLAG_THEMED
import com.android.launcher3.icons.LauncherIcons
import com.android.launcher3.icons.mono.ThemedIconDrawable
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * LC: draws the custom icon of a home screen folder in place of its preview, with the same shape
 * and theme as app icons. Icons are preloaded together with the workspace. Otherwise, e.g. after
 * picking one, they are loaded in the background; until one is ready the folder keeps its normal
 * preview. A failed load is retried after a while, e.g. for an icon pack that is installed after a
 * restore.
 *
 * The icon is stored in the folder's own database row ([FolderInfo.customIcon]), so it stays
 * with the folder on grid changes and is removed together with it.
 */
object FolderCustomIcon {

    private const val TAG = "FolderCustomIcon"

    // A failed load (e.g. the icon pack is not installed yet) is tried again after this time.
    private const val RETRY_MS = 30_000L

    private const val IS_FOLDER = "${Favorites.ITEM_TYPE} = ${Favorites.ITEM_TYPE_FOLDER}"
    private const val HAS_CUSTOM_ICON = "$IS_FOLDER AND ${Favorites.APPWIDGET_PROVIDER} IS NOT NULL"

    /** An icon together with everything its rendering depends on. */
    private data class Key(
        val icon: FolderIconOverride,
        val iconState: ThemeManager.IconState,
        val bitmapSize: Int,
        val themeColors: List<Int>?,
    ) {
        /** The colors depend on the theme of the launcher, which isn't known to [preload]. */
        fun withoutColors() = copy(themeColors = null)
    }

    // Only written on the main thread, but also checked by [preload].
    private val cache: MutableMap<Key, Drawable> = ConcurrentHashMap()

    // Icons loaded by [preload], by their key without colors, until [get] has loaded them completely.
    private val preloaded: MutableMap<Key, BitmapInfo> = ConcurrentHashMap()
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

    private fun keyOf(context: Context, info: FolderInfo): Key? = iconOf(info)?.let { keyOf(context, it) }

    private fun keyOf(context: Context, icon: FolderIconOverride, withColors: Boolean = true): Key {
        val themeManager = ThemeManager.INSTANCE.get(context)
        return Key(
            icon = icon,
            iconState = themeManager.iconState,
            bitmapSize = LauncherAppState.getIDP(context).iconBitmapSize,
            themeColors = if (withColors && themeManager.isIconThemeEnabled) ThemedIconDrawable.getColors(context).toList() else null,
        )
    }

    /**
     * Sets the custom icon of the home screen folder [folderId], or with null removes it. The
     * folder is redrawn if the workspace is loaded, otherwise the next load picks up the icon.
     * Returns once the icon is stored, which happens even if the caller is cancelled.
     */
    suspend fun setIcon(context: Context, folderId: Int, icon: FolderIconOverride?) {
        val json = icon?.let { kotlinxJson.encodeToString(it) }
        val model = LauncherAppState.getInstance(context).model
        withContext(NonCancellable + MODEL_EXECUTOR.asCoroutineDispatcher()) {
            writeIcon(model, json, "$IS_FOLDER AND ${Favorites._ID} = $folderId") { it.id == folderId }
        }
    }

    /** Calls [callback] on the main thread with the custom icon of the folder [folderId], or null. */
    @JvmStatic
    fun loadIcon(context: Context, folderId: Int, callback: (FolderIconOverride?) -> Unit) {
        val model = LauncherAppState.getInstance(context).model
        MODEL_EXECUTOR.execute {
            val json = queryIcons(model, "$IS_FOLDER AND ${Favorites._ID} = $folderId") {
                if (it.moveToFirst()) it.getString(0) else null
            }
            MAIN_EXECUTOR.execute { callback(json?.let(FolderIconOverride::decode)) }
        }
    }

    /** Calls [callback] on the main thread with the number of home screen folders with a custom icon. */
    fun countIcons(context: Context, callback: (Int) -> Unit) {
        val model = LauncherAppState.getInstance(context).model
        MODEL_EXECUTOR.execute {
            val count = queryIcons(model, HAS_CUSTOM_ICON) { it.count }
            MAIN_EXECUTOR.execute { callback(count) }
        }
    }

    /**
     * Removes the custom icons of all home screen folders, including those kept in the database
     * but not shown, e.g. past the end of a smaller dock. Returns once the icons are removed.
     */
    suspend fun resetAll(context: Context) {
        val model = LauncherAppState.getInstance(context).model
        withContext(MODEL_EXECUTOR.asCoroutineDispatcher()) {
            writeIcon(model, null, HAS_CUSTOM_ICON) { it.customIcon != null }
        }
    }

    /**
     * Stores [json] as the icon of the folder rows matching [selection], then updates the loaded
     * folders matching [filter]. Model tasks are dropped while the workspace isn't loaded, so the
     * rows are written outside of one.
     */
    @WorkerThread
    private fun writeIcon(model: LauncherModel, json: String?, selection: String, filter: (FolderInfo) -> Boolean) {
        val values = ContentValues().apply { put(Favorites.APPWIDGET_PROVIDER, json) }
        model.modelDbController.update(values, selection, null)
        model.enqueueModelUpdateTask { taskController, dataModel, _ ->
            val folders = dataModel.itemsIdMap.filterIsInstance<FolderInfo>().filter(filter)
            folders.forEach { it.customIcon = json }
            taskController.bindUpdatedWorkspaceItems(folders)
        }
    }

    @WorkerThread
    private fun <T> queryIcons(model: LauncherModel, selection: String, read: (Cursor) -> T): T = model.modelDbController.query(arrayOf(Favorites.APPWIDGET_PROVIDER), selection, null, null).use(read)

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
        return getCached(context, key) != null
    }

    /** A copy of the folder's custom icon to show elsewhere, or null if it isn't loaded. */
    fun newDrawable(context: Context, info: FolderInfo): Drawable? {
        val key = keyOf(context, info) ?: return null
        return getCached(context, key)?.constantState?.newDrawable()
    }

    /**
     * Loads the custom icon of [info] while the workspace is being loaded, so that it is ready when
     * the folder is first drawn.
     *
     * Parsing an icon pack can take a while and would delay the whole workspace, so this doesn't
     * wait for it. Only the metadata of clock icons is missing then, therefore [get] loads the icon
     * once more in the background.
     */
    @JvmStatic
    @WorkerThread
    fun preload(context: Context, info: FolderInfo) {
        val icon = info.customIcon?.let(FolderIconOverride::decode) ?: return
        val key = keyOf(context, icon, withColors = false)
        preloaded.keys.removeAll { it.copy(icon = icon) != key }
        if (key in preloaded || cache.keys.any { it.withoutColors() == key }) return
        loadBitmap(context, key, waitForPack = false)?.let { preloaded[key] = it }
    }

    /** The icon if it is already loaded or preloaded. Called on the main thread. */
    private fun getCached(context: Context, key: Key): Drawable? {
        cache[key]?.let { return it }
        val bitmap = preloaded[key.withoutColors()] ?: return null
        return addToCache(context, key, bitmap)
    }

    @WorkerThread
    private fun loadBitmap(context: Context, key: Key, waitForPack: Boolean): BitmapInfo? = try {
        val dpi = LauncherAppState.getIDP(context).fillResIconDpi
        val entry = key.icon.toIconPickerItem().toIconEntry()
        val provider = IconPackProvider.INSTANCE.get(context)
        val drawable = if (waitForPack) {
            provider.getDrawable(entry, dpi, Process.myUserHandle())
        } else {
            provider.getIconPackOrSystem(entry.packPackageName)?.getIcon(entry, dpi)
        }
        drawable?.let { icon -> LauncherIcons.obtain(context).use { it.createBadgedIconBitmap(icon) } }
    } catch (e: Exception) {
        Log.w(TAG, "Could not load folder icon ${key.icon}", e)
        null
    }

    private fun addToCache(context: Context, key: Key, bitmap: BitmapInfo): Drawable {
        // Icons rendered for a previous shape, size or theme are not used anymore.
        cache.keys.removeAll { it.copy(icon = key.icon) != key }
        val flags = if (key.themeColors != null) FLAG_THEMED else 0
        return bitmap.newIcon(context, flags, Utilities.getIconShapeOrNull(context)).also { cache[key] = it }
    }

    private fun get(view: View, info: FolderInfo): Drawable? {
        val context = view.context
        val key = keyOf(context, info) ?: return null
        val cached = getCached(context, key)
        if (cached != null && key.withoutColors() !in preloaded) return cached
        failedAt[key]?.let { if (SystemClock.uptimeMillis() - it < RETRY_MS) return cached }

        val views = waiting[key]
        if (views != null) {
            views += view
            return cached
        }
        waiting[key] = Collections.newSetFromMap(WeakHashMap<View, Boolean>()).apply { add(view) }
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val bitmap = loadBitmap(appContext, key, waitForPack = true)
            MAIN_EXECUTOR.execute {
                if (bitmap != null) {
                    preloaded.remove(key.withoutColors())
                    addToCache(context, key, bitmap)
                    failedAt.remove(key)
                } else {
                    failedAt[key] = SystemClock.uptimeMillis()
                }
                // A folder's dot depends on whether its custom icon is shown (see FolderIcon).
                waiting.remove(key)?.forEach { if (it is FolderIcon) it.updateDotInfo() else it.invalidate() }
            }
        }
        return cached
    }
}
