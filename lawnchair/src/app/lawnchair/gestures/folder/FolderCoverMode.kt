package app.lawnchair.gestures.folder

import android.graphics.Rect
import android.view.View
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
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

object FolderCoverMode {

    fun isEnabled(info: FolderInfo): Boolean = info.hasOption(FolderInfo.FLAG_COVER_MODE)

    fun getCoverItem(folderIcon: FolderIcon): WorkspaceItemInfo? {
        if (!isEnabled(folderIcon.mInfo)) return null
        return folderIcon.mInfo.getContents().firstOrNull() as? WorkspaceItemInfo
    }

    /**
     * The cover item to open the folder from and close it to, or null to animate the regular
     * preview. That is also the case if the folder shows a custom icon instead of its cover.
     */
    fun getAnimatedCoverItem(folderIcon: FolderIcon): WorkspaceItemInfo? = if (folderIcon.customIconLoaded()) null else getCoverItem(folderIcon)

    fun launchCoverApp(view: View, folderIcon: FolderIcon): Boolean {
        val item = getCoverItem(folderIcon) ?: return false
        ItemClickHandler.onClickAppShortcut(view, item, Launcher.getLauncher(view.context))
        return true
    }

    fun createGestureListener(folderIcon: FolderIcon): View.OnTouchListener = FolderCoverModeGestureListener(folderIcon)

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
        val coverItem = getAnimatedCoverItem(folder.folderIcon) ?: return null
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
