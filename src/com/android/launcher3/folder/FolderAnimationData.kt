/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.folder

import android.graphics.Rect
import android.view.View
import com.android.launcher3.BubbleTextView
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderAnimationSpringBuilderManager.Companion.getBubbleTextView
import com.android.launcher3.folder.FolderAnimationSpringBuilderManager.Companion.getPreviewIconsOnPage
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.BaseDragLayer

import app.lawnchair.folder.FolderCoverMode
import app.lawnchair.util.getFolderAnimDuration

/**
 * LC-Note: End-state values for the cover-mode close morph. When a cover-mode folder closes, the
 * cover item's content view animates to land exactly on the [FolderIcon]'s cover icon rect (the
 * geometry [FolderIcon.drawCoverIcon] uses), so the hand-off to the FolderIcon is seamless instead
 * of popping from the collapsed preview to a full-size icon. The values below are the cover view's
 * translation and scale at the animation's end; combined with the folder translation and content
 * scale from [FolderAnimationData], they map the view's icon square exactly onto the target rect.
 */
data class CoverMorphData(
    /** The folder item the cover icon represents; the content view tagged with it morphs. */
    val coverItem: ItemInfo,
    /** End translation X of the cover view, in its parent's coordinate space. */
    val endTranslationX: Float,
    /** End translation Y of the cover view, in its parent's coordinate space. */
    val endTranslationY: Float,
    /** End scale of the cover view. */
    val endScale: Float,
)

/** Position and Scale values for animating opened/closed [Folder] */
data class FolderAnimationData(
    /** is folder opening or closing */
    val isOpening: Boolean,
    /** scale to set folder to */
    val startScale: Float,
    /** ratio of folder scale to drag layer scale */
    val folderScale: Float,
    /** x distance to translate folder */
    val xDistance: Float,
    /** y distance to translate folder */
    val yDistance: Float,
    /** change in content area height from scaling */
    val contentHeightDifference: Float,
    /** change in preview background radius from scaling */
    val folderRadiusDifference: Int,
    /** initial scale of folder icon before animation */
    val initialFolderScale: Float,
    /** initial size of preview background before animation */
    val initialFolderSize: Float,
    /** initial x offset of folder content */
    val previewOffsetX: Int,
    /** scaled offset X for folder preview */
    val scaledPreviewOffsetX: Int,
    /** initial y padding of folder content */
    val contentOffsetY: Int,
    /** default duration */
    val defaultDuration: Int,
    /**
     * LC-Note: End-state values for the cover item's content view during a cover-mode close
     * morph; null when opening or when the morph doesn't apply.
     */
    val coverMorphData: CoverMorphData? = null,
) {

    companion object Factory {
        fun Folder.getAnimationData(isOpening: Boolean): FolderAnimationData {
            /** Calculates all values required for Folder Animators. */
            // Position and Scale values
            val layoutParams = layoutParams as BaseDragLayer.LayoutParams
            val previewBackground = folderIcon.mBackground

            // Get items in Preview and their scaling
            val itemsInPreview: List<View> = getPreviewIconsOnPage(this, 0)
            val previewScale: Float = folderIcon.layoutRule.scaleForItem(itemsInPreview.size, 0)
            val previewSize: Float = folderIcon.layoutRule.iconSize * previewScale

            // Get scale and position of FolderIcon relative to DragLayer
            val folderIconWorkspacePosition = Rect()
            val scaleRelativeToDragLayer: Float =
                mActivityContext.dragLayer.getDescendantRectRelativeToSelf(
                    folderIcon,
                    folderIconWorkspacePosition,
                )
            val scaledFolderRadius: Int = previewBackground.scaledRadius
            // The preview can be empty when the folder has no bound child views yet. Fall back
            // to the device profile icon size so that opening the folder does not crash.
            val baseIconSize: Float =
                itemsInPreview.firstOrNull()?.let { getBubbleTextView(it).iconSize.toFloat() }
                    ?: mActivityContext.deviceProfile.iconSizePx.toFloat()
            val initialFolderSize = (scaledFolderRadius * 2) * scaleRelativeToDragLayer
            val initialFolderScale = previewSize / baseIconSize * scaleRelativeToDragLayer

            // Get offsets for Previews and Content
            val initialPreviewItemOffsetX =
                if (Utilities.isRtl(context.resources)) {
                    (layoutParams.width * initialFolderScale - initialFolderSize).toInt()
                } else 0
            val contentOffsetX = (content.paddingLeft * initialFolderScale).toInt()
            val contentOffsetY = (content.paddingTop * initialFolderScale).toInt()

            // Get initial position of folder
            val initialX =
                ((folderIconWorkspacePosition.left +
                    paddingLeft +
                    Math.round(previewBackground.offsetX * scaleRelativeToDragLayer)) -
                    contentOffsetX -
                    initialPreviewItemOffsetX)
            val initialY =
                ((folderIconWorkspacePosition.top +
                    paddingTop +
                    Math.round(previewBackground.offsetY * scaleRelativeToDragLayer)) -
                    contentOffsetY)

            // Get scaled height of content and radius of background
            val scaledContentHeight = contentAreaHeight.toFloat() * initialFolderScale
            val contentHeightDifference = contentAreaHeight.toFloat() - scaledContentHeight
            val folderRadiusDifference = previewBackground.scaledRadius - previewBackground.radius
            /**
             * Background can have a scaled radius in drag and drop mode, so we need to add the
             * difference to keep the preview items centered.
             */
            val xDistance = (initialX - layoutParams.x).toFloat()
            val yDistance = (initialY - layoutParams.y).toFloat()
            return FolderAnimationData(
                isOpening = isOpening,
                startScale = if (isOpening) initialFolderScale else 1f,
                folderScale = initialFolderScale / scaleRelativeToDragLayer,
                xDistance = xDistance,
                yDistance = yDistance,
                contentHeightDifference = contentHeightDifference,
                folderRadiusDifference = folderRadiusDifference,
                initialFolderScale = initialFolderScale,
                initialFolderSize = initialFolderSize,
                previewOffsetX = initialPreviewItemOffsetX + contentOffsetX,
                scaledPreviewOffsetX =
                    (initialPreviewItemOffsetX / scaleRelativeToDragLayer).toInt() +
                        folderRadiusDifference,
                contentOffsetY = contentOffsetY,
                defaultDuration =
                    getFolderAnimDuration(context),
                coverMorphData =
                    if (isOpening) {
                        null
                    } else {
                        computeCoverMorphData(xDistance, yDistance, initialFolderScale)
                    },
            )
        }

        /**
         * LC-Note: Solves for the cover view's end translation and scale so that, at the end of a
         * cover-mode close, the view's icon square lands exactly on the [FolderIcon]'s cover icon
         * rect (as drawn by [FolderIcon.drawCoverIcon]).
         *
         * The derivation assumes the folder view is at rest at build time (zero translation, scale
         * 1): [Folder.animateClosed] cancels any running animation before building the set, and
         * the close end listeners normalize the folder/content/icon transforms.
         *
         * Between build time and animation end the view is transformed by: its own
         * translation/scale (pivot included), the folder content scale [contentEndScale] about the
         * content's top-left (pivot 0, 0), and the folder translation ([xDistance], [yDistance]).
         * The DragLayer position of an icon-space point p at the animation end is
         * `P(p) = contentTL + deltaFolder + S * (iconTLInContent + pivot + s * (p - pivot) + T)`,
         * where contentTL is the build-time DragLayer position of the content's top-left and
         * iconTLInContent is the build-time position of the icon view's top-left inside the
         * content -- the content scale multiplies it, so it must not be folded into the scaled
         * term. Requiring the icon square's top-left corner (p = Q, the top-left of
         * [BubbleTextView.getIconBounds]) to map onto the target rect's top-left yields:
         *   s = targetSize / (S * iconSize)
         *   T = (targetTL - contentTL - deltaFolder) / S - iconTLInContent - pivot -
         *       s * (Q - pivot)
         *
         * Returns null when the morph doesn't apply: folder not in cover mode, no valid cover
         * item, the cover item isn't on the current page, or the cover view isn't a plain
         * BubbleTextView (e.g. an app pair).
         */
        private fun Folder.computeCoverMorphData(
            xDistance: Float,
            yDistance: Float,
            contentEndScale: Float,
        ): CoverMorphData? {
            val coverItem = FolderCoverMode.getCoverItem(folderIcon) ?: return null
            // The cover view lives on the first page; only morph when it's the page being closed.
            if (content.currentPage != 0) return null
            val coverView =
                getItemsOnPage(0).firstOrNull { it.tag === coverItem } as? BubbleTextView
                    ?: return null

            val dragLayer = mActivityContext.dragLayer
            val deviceProfile = mActivityContext.deviceProfile

            // Target rect: the cover icon square's top-left in FolderIcon coords (see
            // FolderIcon.drawCoverIcon), mapped into DragLayer space along with the FolderIcon's
            // scale relative to it. Integer division matches drawCoverIcon's bounds exactly.
            val iconSizePx = deviceProfile.iconSizePx
            val targetPts =
                floatArrayOf(
                    ((folderIcon.width - iconSizePx) / 2).toFloat(),
                    folderIcon.paddingTop.toFloat(),
                )
            val folderIconScale =
                dragLayer.getDescendantCoordRelativeToSelf(folderIcon, targetPts)
            val targetSize = iconSizePx * folderIconScale

            // Build-time DragLayer position of the folder content's top-left: the pivot of the
            // content scale that runs 1 -> contentEndScale during the close.
            val contentTL = floatArrayOf(0f, 0f)
            dragLayer.getDescendantCoordRelativeToSelf(content, contentTL)

            // The cover view's icon square top-left Q in view coords, and the build-time
            // DragLayer position of the view's top-left; the view origin minus the content
            // origin is the icon view's layout offset inside the content, which the content
            // scale multiplies at animation end.
            val iconBounds = Rect()
            coverView.getIconBounds(iconBounds)
            val iconSize = coverView.iconSize.toFloat()
            val viewOrigin = floatArrayOf(0f, 0f)
            dragLayer.getDescendantCoordRelativeToSelf(coverView, viewOrigin)
            // LC-Note: Strip the folder's current translation (e.g. a settled IME shift that a
            // cancelled animation never cleared) from both measured origins. The close springs
            // replace the folder translation with absolute values, so the morph math has to be
            // relative to the un-translated layout position; the viewOrigin - contentTL offset
            // is translation-invariant either way, but the target term below is not. No-op when
            // the folder is un-translated.
            contentTL[0] -= translationX
            contentTL[1] -= translationY
            viewOrigin[0] -= translationX
            viewOrigin[1] -= translationY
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
            return CoverMorphData(
                coverItem = coverItem,
                endTranslationX = endTranslationX,
                endTranslationY = endTranslationY,
                endScale = endScale,
            )
        }
    }
}
