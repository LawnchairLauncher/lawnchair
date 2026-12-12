package app.lawnchair.override

import android.content.Context
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.View
import app.lawnchair.folder.FolderIconOverride
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.BubbleTextView
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.folder.Folder
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.LauncherIcons
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * LC: own name and icon for pinned shortcuts on the home screen (e.g. a chat or a contact),
 * like apps have. Both are stored per item and applied whenever the shortcut is shown, so an
 * update of the shortcut by its app does not undo them.
 */
object ShortcutOverrides {

    private const val TAG = "ShortcutOverrides"

    /**
     * The shortcut's own name, icon and accessibility label, to go back to when the override is
     * removed, and the values put into the item last, to notice updates by the shortcut's app.
     */
    private class Original(
        val title: CharSequence?,
        val bitmap: BitmapInfo,
        val contentDescription: CharSequence?,
        val appliedTitle: CharSequence?,
        val appliedBitmap: BitmapInfo,
        val appliedContentDescription: CharSequence?,
    )

    private val originals = WeakHashMap<WorkspaceItemInfo, Original>()

    // An icon for a profile: work profile shortcuts get a badged icon.
    private data class IconKey(val icon: FolderIconOverride, val user: UserHandle)

    // A failed load (e.g. the icon pack is not installed yet) is tried again after this time,
    // for shortcuts still shown, at most this many times; later binds try again as well.
    private const val RETRY_MS = 30_000L
    private const val MAX_RETRIES = 3

    // Icon pack icons turned into launcher icons.
    private val icons = HashMap<IconKey, BitmapInfo>()
    private val failedAt = HashMap<IconKey, Long>()
    private val retries = HashMap<IconKey, Int>()

    // Shortcuts waiting for an icon that is being loaded; all are bound again when it is ready.
    private val waiting = HashMap<IconKey, MutableList<Pair<WeakReference<View>, WorkspaceItemInfo>>>()

    /** Pinned shortcuts on the home screen, in the dock or in a folder. */
    @JvmStatic
    fun isCustomizable(info: ItemInfo?): Boolean = info is WorkspaceItemInfo &&
        info.id != ItemInfo.NO_ID &&
        (info.itemType == Favorites.ITEM_TYPE_DEEP_SHORTCUT || info.itemType == Favorites.ITEM_TYPE_SHORTCUT) &&
        (info.container == Favorites.CONTAINER_DESKTOP || info.container == Favorites.CONTAINER_HOTSEAT || info.container >= 0)

    /** The shortcut's name as its app set it, without the user's own name. */
    fun originalTitle(info: WorkspaceItemInfo): String = (currentOriginal(info)?.title ?: info.title)?.toString().orEmpty()

    /**
     * The item's original values. Values in the item that differ from what was put in last were
     * set by the shortcut's app in the meantime (e.g. a new name) and become the new originals.
     */
    private fun currentOriginal(info: WorkspaceItemInfo): Original? {
        val original = originals[info] ?: return null
        return Original(
            title = if (info.title?.toString() != original.appliedTitle?.toString()) info.title else original.title,
            bitmap = if (info.bitmap !== original.appliedBitmap) info.bitmap else original.bitmap,
            contentDescription = if (info.contentDescription?.toString() != original.appliedContentDescription?.toString()) {
                info.contentDescription
            } else {
                original.contentDescription
            },
            appliedTitle = original.appliedTitle,
            appliedBitmap = original.appliedBitmap,
            appliedContentDescription = original.appliedContentDescription,
        )
    }

    /** Puts the user's name and icon into [info] before [view] shows it. */
    @JvmStatic
    fun apply(view: View, info: WorkspaceItemInfo) {
        if (!isCustomizable(info)) return
        val bitmapBefore = info.bitmap
        applyTo(view, info)
        // A folder draws its preview from the items, not from their views.
        if (info.bitmap !== bitmapBefore) refreshFolderPreview(view, info)
    }

    private fun applyTo(view: View, info: WorkspaceItemInfo) {
        val context = view.context
        val prefs = PreferenceManager2.getInstance(context)
        val title = prefs.getItemTitleCached(info.id)
        val icon = prefs.getFolderIconCached(info.id)
        val original = currentOriginal(info)
        if (title == null && icon == null) {
            if (original != null) {
                info.title = original.title
                info.bitmap = original.bitmap
                info.contentDescription = original.contentDescription
                originals.remove(info)
            }
            return
        }
        val baseTitle = original?.title ?: info.title
        val baseBitmap = original?.bitmap ?: info.bitmap
        val baseDescription = original?.contentDescription ?: info.contentDescription
        info.title = title ?: baseTitle
        // Screen readers announce the user's name, still marked with the work profile if needed.
        info.contentDescription = if (title != null) {
            context.packageManager.getUserBadgedLabel(title, info.user)
        } else {
            baseDescription
        }
        info.bitmap = if (icon == null) baseBitmap else iconFor(view, info, IconKey(icon, info.user)) ?: baseBitmap
        originals[info] = Original(baseTitle, baseBitmap, baseDescription, info.title, info.bitmap, info.contentDescription)
    }

    private fun refreshFolderPreview(view: View, info: WorkspaceItemInfo) {
        if (info.container < 0) return
        var parent = view.parent
        while (parent != null && parent !is Folder) parent = parent.parent
        (parent as? Folder)?.folderIcon?.updatePreviewItems { it === info }
    }

    /** The loaded icon, or null while it is loading or after a recent failed load. */
    private fun iconFor(view: View, info: WorkspaceItemInfo, key: IconKey): BitmapInfo? {
        icons[key]?.let { return it }
        failedAt[key]?.let { if (SystemClock.uptimeMillis() - it < RETRY_MS) return null }
        load(view, info, key)
        return null
    }

    private fun load(view: View, info: WorkspaceItemInfo, key: IconKey) {
        val binding = WeakReference(view) to info
        waiting[key]?.let {
            it += binding
            return
        }
        waiting[key] = mutableListOf(binding)
        val context = view.context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val bitmap = try {
                createIcon(context, key)
            } catch (e: Exception) {
                Log.w(TAG, "Could not load icon ${key.icon}", e)
                null
            }
            MAIN_EXECUTOR.execute {
                val bindings = waiting.remove(key).orEmpty()
                if (bitmap != null) {
                    icons[key] = bitmap
                    failedAt.remove(key)
                    retries.remove(key)
                } else {
                    // Not retried by the rebind below, only by a bind after RETRY_MS.
                    failedAt[key] = SystemClock.uptimeMillis()
                    val retry = (retries[key] ?: 0) + 1
                    if (retry <= MAX_RETRIES) {
                        retries[key] = retry
                        MAIN_EXECUTOR.handler.postDelayed({ rebind(bindings) }, RETRY_MS)
                    }
                }
                rebind(bindings)
            }
        }
    }

    private fun rebind(bindings: List<Pair<WeakReference<View>, WorkspaceItemInfo>>) {
        bindings.forEach { (viewRef, item) ->
            val target = viewRef.get()
            if (target is BubbleTextView && target.tag === item) target.applyFromWorkspaceItem(item)
        }
    }

    private fun createIcon(context: Context, key: IconKey): BitmapInfo? {
        val dpi = LauncherAppState.getIDP(context).fillResIconDpi
        val drawable = IconPackProvider.INSTANCE.get(context)
            .getDrawable(key.icon.toIconPickerItem().toIconEntry(), dpi, key.user) ?: return null
        return LauncherIcons.obtain(context).use {
            it.createBadgedIconBitmap(drawable, BaseIconFactory.IconOptions().setUser(UserCache.INSTANCE.get(context).getUserInfo(key.user)))
        }
    }
}
