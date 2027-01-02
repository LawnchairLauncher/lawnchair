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
import app.lawnchair.gestures.folder.FolderCoverMode
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.folder.ClippedFolderIconLayoutRule.MAX_NUM_ITEMS_IN_PREVIEW
import com.android.launcher3.folder.FolderAnimationSpringBuilderManager.Companion.getBubbleTextView
import com.android.launcher3.folder.FolderAnimationSpringBuilderManager.Companion.getPreviewIconsOnPage

/** Animation Values for animating icons inside Folder Content */
data class IconAnimationData(
    /** icon in folder content to animate */
    val icon: View,
    /** delay for animating this icon */
    val iconDelay: Int,
    /** icons to display in Folder Preview */
    val itemsInPreview: List<View>,
    /** x distance to translate this icon */
    val xDistance: Float,
    /** y distance to translate this icon */
    val yDistance: Float,
    /** initial scale of this icon when folder is closed */
    val initialIconScale: Float,
    /** if folder is opening or closing */
    val isOpening: Boolean,
    /** if set, icon is counter-scaled against this container to keep a constant on-screen size */
    val counterScaleContainer: View? = null,
    /** LC-Note: if the icon is a cover icon */
    val isCoverIcon: Boolean = false,
    /** LC-Note: to hide other preview icons */
    val isSecondaryCoverItem: Boolean = false,
) {

    companion object Factory {
        private const val ICON_DELAY_INCREMENT = 5

        /**
         * Animates the icons within the folder. Icons start at the Preview Icon scale and then are
         * translated and scaled to the final folder content icon size. Their animations are also
         * delayed one by one from top left to bottom right.
         */
        fun Folder.getIconAnimationDataList(
            folderAnimationData: FolderAnimationData,
        ): List<IconAnimationData> {
            val isOpening = folderAnimationData.isOpening
            // current page data
            val page = content.currentPage
            val folderItemsOnPage = getItemsOnPage(page)
            val numItemsOnPage = folderItemsOnPage.size
            // layout and preview data
            val itemsInPreview = getPreviewIconsOnPage(this, page)
            val shortcutsAndWidgets = content.getPageAt(0)?.shortcutsAndWidgets
            val mTmpParams = PreviewItemDrawingParams(0f, 0f, 0f)
            val layoutRule = folderIcon.layoutRule

            // LC-Note: Cover mode
            val coverItem = FolderCoverMode.getAnimatedCoverItem(folderIcon)
            val isCoverMode = coverItem != null
            val coverMorphData = folderAnimationData.coverMorphData

            // We delay the animation of each icon from top left to bottom right
            var iconDelay = if (isOpening) 0 else (numItemsOnPage * ICON_DELAY_INCREMENT)
            val iconDataList = mutableListOf<IconAnimationData>()

            for (i in 0..<numItemsOnPage) {
                val currentIcon = folderItemsOnPage[i]
                // Calculate the final values in the LayoutParams.
                val iconLayoutParams = currentIcon.layoutParams as CellLayoutLayoutParams
                iconLayoutParams.isLockedToGrid = true
                shortcutsAndWidgets?.setupLp(currentIcon)

                // LC-Note: Cover mode changes
                val baseIconSize = getBubbleTextView(currentIcon).iconSize.toFloat()

                val initialIconScale: Float
                val iconPositionX: Int
                val iconPositionY: Int

                val isCoverIcon = isCoverMode && page == 0 && currentIcon.tag === coverItem
                val coverMorph = coverMorphData?.takeIf { it.coverItem === currentIcon.tag }

                if (isCoverIcon) {
                    val btv = getBubbleTextView(currentIcon)
                    // LC-Note: fix icon bounds
                    val iconBounds = Rect().apply {
                        if (isOpening) {
                            set(0, 0, baseIconSize.toInt(), baseIconSize.toInt())
                            offset((iconLayoutParams.width - baseIconSize.toInt()) / 2, btv.paddingTop)
                        } else {
                            btv.getIconBounds(this)
                        }
                    }
                    val coverParams = FolderCoverMode.getDefaultCoverOpenAnimationParams(
                        scaledRadius = folderIcon.mBackground.scaledRadius,
                        pivotX = btv.pivotX,
                        pivotY = btv.pivotY,
                        iconBounds = iconBounds,
                        scale = coverMorph?.endScale ?: 1f,
                        folderScale = folderAnimationData.folderScale,
                        previewOffsetX = folderAnimationData.scaledPreviewOffsetX,
                        previewOffsetY = folderAnimationData.folderRadiusDifference,
                    )
                    initialIconScale = coverParams.initialScale
                    iconPositionX = coverParams.posX
                    iconPositionY = coverParams.posY
                } else {
                    // Match scale of icons in the preview of the items on the first page.
                    val previewIconScale = layoutRule.scaleForItem(numItemsOnPage, page)
                    val previewIconSize = layoutRule.iconSize * previewIconScale
                    val iconScale = previewIconSize / baseIconSize

                    initialIconScale = iconScale / folderAnimationData.folderScale

                    val pageLayoutCount =
                        if (numItemsOnPage < MAX_NUM_ITEMS_IN_PREVIEW && page > 0) {
                            // If not on first page, we don't want preview items to position in a
                            // circle.
                            MAX_NUM_ITEMS_IN_PREVIEW
                        } else {
                            numItemsOnPage
                        }

                    // Calculate positions for each icon
                    layoutRule.computeSpringAnimationItemParams(i, pageLayoutCount, page, mTmpParams)

                    // The PreviewLayoutRule assumes that the icon size takes up the entire width so we
                    // offset by the actual size.
                    val iconOffsetX = ((iconLayoutParams.width - baseIconSize) * iconScale).toInt() / 2

                    // Calculate positions for each icon
                    iconPositionX =
                        ((mTmpParams.transX - iconOffsetX + folderAnimationData.scaledPreviewOffsetX) /
                                folderAnimationData.folderScale)
                            .toInt()
                    val paddingTop = currentIcon.paddingTop * iconScale
                    iconPositionY =
                        ((mTmpParams.transY + folderAnimationData.folderRadiusDifference - paddingTop) /
                                folderAnimationData.folderScale)
                            .toInt()
                }

                val effectiveInitialScale = if (isOpening) initialIconScale else coverMorph?.endScale ?: initialIconScale

                val xDistance = coverMorph?.endTranslationX ?: (iconPositionX - iconLayoutParams.x).toFloat()
                val yDistance = coverMorph?.endTranslationY ?: (iconPositionY - iconLayoutParams.y).toFloat()
                val effectiveIconDelay = if (coverMorph != null) 0 else iconDelay

                val finalIconScale = 1f
                // Scale to start with in Animation
                val startScale = if (isOpening) effectiveInitialScale else finalIconScale
                currentIcon.scaleX = startScale
                currentIcon.scaleY = startScale

                iconDataList.add(
                    IconAnimationData(
                        icon = currentIcon,
                        iconDelay = effectiveIconDelay,
                        itemsInPreview = itemsInPreview,
                        xDistance = xDistance,
                        yDistance = yDistance,
                        initialIconScale = effectiveInitialScale,
                        isOpening = isOpening,
                        counterScaleContainer = if (isCoverIcon) content else null,
                        isCoverIcon = isCoverIcon,
                        isSecondaryCoverItem = isCoverMode && page == 0 && currentIcon.tag !== coverItem && !folderAnimationData.isOpening,
                    ),
                )
                if (isOpening) {
                    iconDelay += ICON_DELAY_INCREMENT
                } else {
                    iconDelay -= ICON_DELAY_INCREMENT
                }
            }
            return iconDataList
        }
    }
}
