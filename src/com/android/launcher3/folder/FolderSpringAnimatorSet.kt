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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.FloatProperty
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA
import androidx.dynamicanimation.animation.DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS
import androidx.dynamicanimation.animation.DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE
import com.android.launcher3.BubbleTextView
import com.android.launcher3.LauncherAnimUtils
import com.android.launcher3.LauncherAnimUtils.HOTSEAT_SCALE_PROPERTY_FACTORY
import com.android.launcher3.LauncherAnimUtils.SCALE_INDEX_FOLDER_ANIM
import com.android.launcher3.LauncherAnimUtils.SCALE_PROPERTY
import com.android.launcher3.LauncherAnimUtils.VIEW_ALPHA
import com.android.launcher3.LauncherAnimUtils.VIEW_TRANSLATE_X
import com.android.launcher3.LauncherAnimUtils.VIEW_TRANSLATE_Y
import com.android.launcher3.LauncherAnimUtils.VIEW_TRANSLATE_Z
import com.android.launcher3.LauncherAnimUtils.WORKSPACE_SCALE_PROPERTY_FACTORY
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities.isDarkTheme
import com.android.launcher3.anim.SpringAnimationBuilder
import com.android.launcher3.apppairs.AppPairIcon
import com.android.launcher3.folder.ClippedFolderIconLayoutRule.MAX_NUM_ITEMS_IN_PREVIEW
import com.android.launcher3.util.MultiPropertyFactory
import com.android.launcher3.util.MultiPropertyFactory.MULTI_PROPERTY_VALUE

import app.lawnchair.util.getFolderAnimDurationDelta
import app.lawnchair.util.getFolderBackgroundAlpha

/** Holder for Animators created from [FolderAnimationSpringBuilderManager] */
class FolderSpringAnimatorSet(val animatorSet: AnimatorSet) {

    fun start() {
        animatorSet.start()
    }

    companion object Factory {
        private const val LAUNCHER_SCALE = 0.975f
        private const val FOLDER_NAME_ALPHA_DURATION = 32
        private const val LARGE_FOLDER_FOOTER_DURATION = 128
        private const val STIFFNESS_SHAPE_POSITION = 380f
        private const val DAMPING_SHAPE_POSITION = 0.8f
        private const val STIFFNESS_ALPHA = 1600f
        private const val DAMPING_ALPHA = 0.9f
        private const val STIFFNESS_LAUNCHER_SCRIM = 380f
        private const val DAMPING_LAUNCHER_SCRIM = 0.98f
        private const val WALLPAPER_ZOOM = 0.125f

        /**
         * Factory method to take data calculated from [FolderAnimationSpringBuilderManager], and
         * create a [FolderSpringAnimatorSet] with [SpringAnimationBuilder].
         */
        fun build(
            folder: Folder,
            launcherDelegate: LauncherDelegate,
            folderAnimData: FolderAnimationData,
            clipRevealData: ClipRevealData,
            iconAnimData: List<IconAnimationData>,
        ): FolderSpringAnimatorSet {
            val animatorSet = AnimatorSet()
            setupFolder(folder, folderAnimData)
            addFolderScaleAndTranslateAnimators(folder, animatorSet, folderAnimData)
            if (folderAnimData.coverMorphData == null) {
                addClipRevealAnimators(folder, animatorSet, clipRevealData)
            } else {
                // LC-Note: The cover-mode close morph keeps the plate clip reveal (the plate
                // shrinks onto the FolderIcon's rect while it moves), but skips the content clip
                // reveal -- the morphing cover icon must stay unclipped on its way to the
                // FolderIcon's cover rect, and the non-cover icons fade out instead (see
                // addCoverMorphAnimators / addContentIconAnimators). While mIsAnimatingClosed,
                // Folder#dispatchDraw applies the clip path to the background only, so the
                // content is unaffected.
                addBackgroundClipRevealAnimator(folder, animatorSet, clipRevealData)
            }
            addAlphaAndColorAnimators(folder, animatorSet, folderAnimData)
            val coverMorphFade =
                if (folderAnimData.coverMorphData != null) {
                    addCoverMorphAnimators(folder, animatorSet)
                } else {
                    null
                }
            addWorkspaceAnimators(
                folder.context,
                animatorSet,
                folderAnimData.isOpening,
                launcherDelegate,
            )
            launcherDelegate.launcher?.depthController?.folderZoom?.let {
                addWallpaperZoomAnimator(folder.context, animatorSet, folderAnimData.isOpening, it)
            }
            iconAnimData.forEach {
                addContentIconAnimators(
                    folder.context,
                    animatorSet,
                    it,
                    folderAnimData.coverMorphData,
                )
            }
            folderAnimData.coverMorphData?.let { morphData ->
                unclipCoverIconAncestors(folder, animatorSet, morphData)
                hideNonCurrentFolderPages(folder, animatorSet)
            }

            // LC-Note: Custom folder animation duration
            val delta = getFolderAnimDurationDelta(folder.context)
            if (delta != 0) {
                adjustAnimatorDurations(animatorSet, delta)
            }
            // LC-Note: Dissolve the plate across the whole close (movement springs plus the icon
            // stagger), not the nominal duration, so it reaches alpha 0 exactly when the cover
            // icon is handed off to the FolderIcon at closeComplete.
            coverMorphFade?.duration = animatorSet.totalDuration

            return FolderSpringAnimatorSet(animatorSet)
        }

        /**
         * Adjust duration of the animator based on delta
         *
         * LC-Note: Custom folder animation duration
         */
        private fun adjustAnimatorDurations(animator: Animator, delta: Int) {
            if (animator is AnimatorSet) {
                animator.childAnimations.forEach { adjustAnimatorDurations(it, delta) }
            } else if (animator !is ObjectAnimator) {
                animator.duration = (animator.duration + delta).coerceAtLeast(1L)
            }
        }

        private fun <T : Any> playSpringAnimation(
            context: Context,
            animatorSet: AnimatorSet,
            isOpening: Boolean,
            startDelay: Int,
            stiffness: Float,
            damping: Float,
            startValue: Float,
            endValue: Float,
            minVisibleChange: Float,
            property: FloatProperty<T>,
            view: T,
        ) {
            val animatorBuilder =
                SpringAnimationBuilder(context)
                    .setStiffness(stiffness)
                    .setDampingRatio(damping)
                    .setStartValue(if (isOpening) startValue else endValue)
                    .setEndValue(if (isOpening) endValue else startValue)
                    .setMinimumVisibleChange(minVisibleChange)

            val animator =
                animatorBuilder.build(view, property).apply {
                    setStartDelay(startDelay.toLong())
                }
            animatorSet.play(animator)
        }

        private fun setupFolder(folder: Folder, folderAnimationData: FolderAnimationData) {
            folder.folderIcon.previewItemManager.recomputePreviewDrawingParams()
            folder.apply {
                pivotX = 0f
                pivotY = 0f
            }
            // LC-Note: The cover-mode close morph dissolves the plate to alpha 0, and the Folder
            // view is reused across open/close cycles, so restore the configured plate alpha here.
            // Every animation (open or close) then starts from it, and a morph close never leaves
            // the next open with an invisible plate.
            (folder.background as GradientDrawable).alpha =
                getFolderBackgroundAlpha(folder.context)
            folder.content.apply {
                scaleX = folderAnimationData.startScale
                scaleY = folderAnimationData.startScale
                pivotX = 0f
                pivotY = 0f
            }
            folder.mFooter.apply {
                scaleX = folderAnimationData.startScale
                scaleY = folderAnimationData.startScale
                pivotX = 0f
                pivotY = 0f
            }
        }

        private fun addFolderScaleAndTranslateAnimators(
            folder: Folder,
            animatorSet: AnimatorSet,
            animationData: FolderAnimationData,
        ) {
            val isOpening = animationData.isOpening
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = animationData.xDistance,
                endValue = 0f,
                minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                property = VIEW_TRANSLATE_X,
                view = folder,
            )
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = animationData.yDistance,
                endValue = 0f,
                minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                property = VIEW_TRANSLATE_Y,
                view = folder,
            )
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = animationData.initialFolderScale,
                endValue = 1f,
                minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                property = SCALE_PROPERTY,
                view = folder.content,
            )
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = animationData.initialFolderScale,
                endValue = 1f,
                minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                property = SCALE_PROPERTY,
                view = folder.mFooter,
            )
            // Translate the footer so that it tracks the bottom of the content.
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = -(animationData.contentHeightDifference),
                endValue = 0f,
                minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                property = VIEW_TRANSLATE_Y,
                view = folder.mFooter,
            )

            // Animate the elevation midway so that the shadow is not noticeable in the background.
            val midDuration = animationData.defaultDuration / 2
            playSpringAnimation(
                context = folder.context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = if (animationData.isOpening) midDuration else 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = -folder.elevation,
                endValue = 0f,
                minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                property = VIEW_TRANSLATE_Z,
                view = folder,
            )
            // store clip variables
            animatorSet.addListener(
                FolderOpenCloseAnimationListener(folder, animationData.isOpening)
            )
        }

        private fun addWallpaperZoomAnimator(
            context: Context,
            animatorSet: AnimatorSet,
            isOpening: Boolean,
            property: MultiPropertyFactory<*>.MultiProperty,
        ) {
            playSpringAnimation(
                context = context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_SHAPE_POSITION,
                damping = DAMPING_SHAPE_POSITION,
                startValue = 0f,
                endValue = WALLPAPER_ZOOM,
                minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                property = MULTI_PROPERTY_VALUE,
                view = property,
            )
        }

        private fun addAlphaAndColorAnimators(
            folder: Folder,
            animatorSet: AnimatorSet,
            animationData: FolderAnimationData,
        ) {
            with(folder) {
                val folderBackground = folder.background as GradientDrawable
                // Set up the Folder background (respects Lawnchair folder color pref).
                val isOpening = animationData.isOpening
                val initialColor = app.lawnchair.util.resolveFolderPreviewColor(context)
                val finalColor = app.lawnchair.util.resolveFolderBackgroundColor(context)
                folderBackground.mutate()
                folderBackground.setColor(if (isOpening) initialColor else finalColor)
                // TODO: convert to spring animation?
                animatorSet.play(
                    ObjectAnimator.ofArgb(
                            folderBackground,
                            "color",
                            if (isOpening) initialColor else finalColor,
                            if (isOpening) finalColor else initialColor,
                        )
                        .apply { duration = animationData.defaultDuration.toLong() }
                )

                val footerAlphaDuration: Int
                var footerStartDelay = 0
                val isLargeFolder = folder.itemCount > MAX_NUM_ITEMS_IN_PREVIEW
                if (isLargeFolder) {
                    if (isOpening) {
                        folder.mFooter.alpha = 0f
                        footerAlphaDuration = LARGE_FOLDER_FOOTER_DURATION
                        footerStartDelay =
                            animationData.defaultDuration -
                                footerAlphaDuration -
                                getFolderAnimDurationDelta(folder.context)
                    }
                }

                playSpringAnimation(
                    context = folder.context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = if (animationData.isOpening) footerStartDelay else 0,
                    stiffness = STIFFNESS_ALPHA,
                    damping = DAMPING_ALPHA,
                    startValue = 0f,
                    endValue = 1f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_ALPHA,
                    property = VIEW_ALPHA,
                    view = mFooter,
                )
                // Fade in the folder name, as the text can overlap the icons when grid size is
                // small.
                folder.folderName.alpha = if (animationData.isOpening) 0f else 1f
                playSpringAnimation(
                    context = folder.context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = if (animationData.isOpening) FOLDER_NAME_ALPHA_DURATION else 0,
                    stiffness = STIFFNESS_ALPHA,
                    damping = DAMPING_ALPHA,
                    startValue = 0f,
                    endValue = 1f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_ALPHA,
                    property = VIEW_ALPHA,
                    view = folderName,
                )
            }
        }

        /**
         * LC-Note: Cover-mode close morph -- additionally to the background clip reveal that
         * shrinks the plate onto the FolderIcon's rect (content is not clipped, so the morphing
         * cover icon stays unclipped), dissolve the plate's alpha to 0 across the whole close, so
         * the hand-off to the FolderIcon doesn't pop when the folder view is removed. The cover
         * icon's notification dot shrinks, and the non-cover icons fade out, in
         * [addContentIconAnimators]; the cover icon itself stays fully opaque because it is the
         * landing target. The plate alpha is user-configurable (folder background opacity), so the
         * fade starts from the plate's current alpha and a cancel restores it.
         */
        private fun addCoverMorphAnimators(
            folder: Folder,
            animatorSet: AnimatorSet,
        ): ObjectAnimator {
            val folderBackground = folder.background as GradientDrawable
            val startAlpha = folderBackground.alpha
            val fadeAnimator = ObjectAnimator.ofInt(folderBackground, "alpha", startAlpha, 0)
            fadeAnimator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        // Restore the plate if the close is interrupted (e.g. re-opened).
                        folderBackground.alpha = startAlpha
                    }
                }
            )
            animatorSet.play(fadeAnimator)
            return fadeAnimator
        }

        /**
         * LC-Note: The cover morph scales the cover icon up by 1/contentScale in its parent's
         * coordinate space so that, once the content scales down, the icon lands on the
         * FolderIcon's cover rect at the right on-screen size. For small folders (e.g. a 2-app,
         * single-row folder) that magnified icon is taller than its cell/container/content, and
         * the clipping ancestors cut the icon's bottom off right before the hand-off. Disable
         * every kind of child clipping from the icon's parent up to (but not including) the
         * DragLayer for the duration of the morph close; the end listener restores the original
         * state (the end callback also fires after a cancel).
         *
         * [ShortcutAndWidgetContainer] additionally enables clipToPadding/clipToOutline when the
         * "allow widget overlap" preference is off (the default), so those have to be lifted too
         * -- clipChildren alone is not enough.
         */
        private fun unclipCoverIconAncestors(
            folder: Folder,
            animatorSet: AnimatorSet,
            morphData: CoverMorphData,
        ) {
            val coverView = folder.getItemsOnPage(0).firstOrNull { it.tag === morphData.coverItem }
                ?: return
            val clipChain = mutableListOf<ClipFlags>()
            var ancestor = coverView.parent
            while (ancestor is ViewGroup && ancestor !== folder.parent) {
                clipChain.add(
                    ClipFlags(ancestor, ancestor.clipChildren, ancestor.clipToPadding, ancestor.clipToOutline),
                )
                ancestor.clipChildren = false
                ancestor.clipToPadding = false
                ancestor.clipToOutline = false
                ancestor = ancestor.parent
            }
            animatorSet.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        clipChain.forEach { flags ->
                            flags.view.clipChildren = flags.clipChildren
                            flags.view.clipToPadding = flags.clipToPadding
                            flags.view.clipToOutline = flags.clipToOutline
                        }
                    }
                }
            )
        }

        /**
         * LC-Note: The cover-morph close skips the content clip reveal (the morphing cover icon
         * must stay unclipped), and [FolderOpenCloseAnimationListener] disables child clipping on
         * the folder/content for the whole animation, so pages other than the current one would
         * otherwise stay visible and opaque while the folder shrinks onto the FolderIcon
         * ([IconAnimationData] only creates fade/converge animators for the current page's icons).
         * Hide them for the duration of the close. The end listener is added after
         * [FolderOpenCloseAnimationListener]'s, so child clipping is restored before the pages
         * become visible again -- no flash on cancel or re-open.
         */
        private fun hideNonCurrentFolderPages(folder: Folder, animatorSet: AnimatorSet) {
            val content = folder.content
            val currentPage = content.currentCellLayout ?: return
            val hiddenPages = mutableListOf<View>()
            for (i in 0 until content.childCount) {
                val child = content.getChildAt(i)
                if (child !== currentPage && child.visibility == View.VISIBLE) {
                    child.visibility = View.INVISIBLE
                    hiddenPages.add(child)
                }
            }
            if (hiddenPages.isEmpty()) return
            animatorSet.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        hiddenPages.forEach { it.visibility = View.VISIBLE }
                    }
                }
            )
        }

        /** LC-Note: Saved clipping flags of one ancestor, lifted during a cover-morph close. */
        private data class ClipFlags(
            val view: ViewGroup,
            val clipChildren: Boolean,
            val clipToPadding: Boolean,
            val clipToOutline: Boolean,
        )

        private fun addClipRevealAnimators(
            folder: Folder,
            animatorSet: AnimatorSet,
            revealData: ClipRevealData,
        ) {
            addBackgroundClipRevealAnimator(folder, animatorSet, revealData)
            addContentClipRevealAnimator(folder, animatorSet, revealData)
        }

        /**
         * LC-Note: Background clip reveal, also used standalone by the cover-mode close morph,
         * which skips the content reveal to keep the morphing cover icon unclipped.
         */
        private fun addBackgroundClipRevealAnimator(
            folder: Folder,
            animatorSet: AnimatorSet,
            revealData: ClipRevealData,
        ) {
            with(revealData) {
                animatorSet.play(
                    shapeDelegate.createRevealAnimator(
                        target = folder,
                        startRect = backgroundStartRect,
                        endRect = backgroundEndRect,
                        endRadius = finalRadius,
                        isReversed = !isOpening,
                    )
                )
            }
        }

        private fun addContentClipRevealAnimator(
            folder: Folder,
            animatorSet: AnimatorSet,
            revealData: ClipRevealData,
        ) {
            with(revealData) {
                if (!isOpening) {
                    // Clip reveal for folder content icons.
                    // Only necessary while closing, where content is not affected by clipPath.
                    animatorSet.play(
                        shapeDelegate.createRevealAnimator(
                            target = folder.content,
                            startRect = contentStart,
                            endRect = contentEnd,
                            endRadius = finalRadius,
                            isReversed = true,
                        )
                    )
                }
            }
        }

        private fun addWorkspaceAnimators(
            context: Context,
            animatorSet: AnimatorSet,
            isOpening: Boolean,
            launcherDelegate: LauncherDelegate,
        ) {
            val launcher = launcherDelegate.launcher ?: return
            // Folder scrim uses a black overlay with alpha 0→dimmed; that replaces the app drawer
            // scrim colors and starts fully transparent, so the list background disappears (#6551).
            if (launcher.isInState(LauncherState.ALL_APPS)) {
                return
            }
            val scrimView = launcher.scrimView
            val workspace = launcher.workspace
            val hotseat = launcher.hotseat
            val workspaceScale = WORKSPACE_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_FOLDER_ANIM)
            val hotseatScale = HOTSEAT_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_FOLDER_ANIM)
            val finalScrimAlpha = if (isDarkTheme(context)) 0.32f else 0.2f
            scrimView.setBackgroundColor(Color.BLACK)
            playSpringAnimation(
                context = context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_LAUNCHER_SCRIM,
                damping = DAMPING_LAUNCHER_SCRIM,
                startValue = 0f,
                endValue = finalScrimAlpha,
                minVisibleChange = MIN_VISIBLE_CHANGE_ALPHA,
                property = LauncherAnimUtils.VIEW_ALPHA,
                view = scrimView,
            )
            playSpringAnimation(
                context = context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_LAUNCHER_SCRIM,
                damping = DAMPING_LAUNCHER_SCRIM,
                startValue = 1f,
                endValue = LAUNCHER_SCALE,
                minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                property = workspaceScale,
                view = workspace,
            )
            playSpringAnimation(
                context = context,
                animatorSet = animatorSet,
                isOpening = isOpening,
                startDelay = 0,
                stiffness = STIFFNESS_LAUNCHER_SCRIM,
                damping = DAMPING_LAUNCHER_SCRIM,
                startValue = 1f,
                endValue = LAUNCHER_SCALE,
                minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                property = hotseatScale,
                view = hotseat,
            )
            animatorSet.addListener(FolderScrimAnimationListener(scrimView, isOpening, launcher))
        }

        /**
         * Gets the [BubbleTextView] from an icon. In some cases the BubbleTextView is the whole
         * icon itself, while in others it is contained within the view and only serves to store the
         * title text.
         */
        private fun getBubbleTextView(v: View): BubbleTextView {
            return if (v is AppPairIcon) v.titleTextView else (v as BubbleTextView)
        }

        private fun addContentIconAnimators(
            context: Context,
            animatorSet: AnimatorSet,
            iconData: IconAnimationData,
            coverMorphData: CoverMorphData?,
        ) {
            with(iconData) {
                val titleText = getBubbleTextView(icon)
                if (isOpening) {
                    titleText.setTextVisibility(false)
                }
                // LC-Note: With the cover morph, the plate dissolves, so every non-cover icon
                // fades out as it converges; the cover icon stays fully opaque -- it is the
                // landing target for the FolderIcon hand-off. Without the morph, only icons
                // outside the preview fade (the clip reveal hides the rest), as before.
                val isCoverMorphIcon =
                    coverMorphData != null && icon.tag === coverMorphData.coverItem
                val shouldFadeIcon =
                    if (coverMorphData != null) !isCoverMorphIcon
                    else !itemsInPreview.contains(icon)
                playSpringAnimation(
                    context = context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = if (isOpening) iconDelay + 100 else iconDelay,
                    stiffness = STIFFNESS_ALPHA,
                    damping = DAMPING_ALPHA,
                    startValue = 0f,
                    endValue = 1f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_ALPHA,
                    property = BubbleTextView.TEXT_ALPHA_PROPERTY,
                    view = titleText,
                )
                if (shouldFadeIcon) {
                    playSpringAnimation(
                        context = context,
                        animatorSet = animatorSet,
                        isOpening = isOpening,
                        startDelay = iconDelay,
                        stiffness = STIFFNESS_ALPHA,
                        damping = DAMPING_ALPHA,
                        startValue = 0f,
                        endValue = 1f,
                        minVisibleChange = MIN_VISIBLE_CHANGE_ALPHA,
                        property = VIEW_ALPHA,
                        view = icon,
                    )
                }
                if (isCoverMorphIcon && titleText.hasDot()) {
                    // LC-Note: Shrink the notification dot along with the morph so the hand-off
                    // to the FolderIcon (whose own dot scales in at closeComplete) doesn't cut
                    // from a full-size dot. Played inside the set instead of via
                    // animateDotScale (which starts a detached animator the set can't cancel or
                    // time), so a cancelled close restores the dot.
                    // LC-Note: Cancel a dot appearance animator that may still be running (a
                    // detached ObjectAnimator on the same property, started e.g. by a
                    // notification landing while the folder was open); otherwise it keeps
                    // writing toward 1f after this spring settles at 0f and the dot grows back
                    // during the hand-off.
                    titleText.cancelDotScaleAnim()
                    // LC-Note: A cancelled, partially complete appearance animation leaves a
                    // fractional scale; start the shrink from the current value so the dot
                    // doesn't jump to full size first. A full-size dot still starts at 1f.
                    val startDotScale = BubbleTextView.DOT_SCALE_PROPERTY.get(titleText)
                    val dotAnimator =
                        SpringAnimationBuilder(context)
                            .setStiffness(STIFFNESS_ALPHA)
                            .setDampingRatio(DAMPING_ALPHA)
                            .setStartValue(startDotScale)
                            .setEndValue(0f)
                            .setMinimumVisibleChange(MIN_VISIBLE_CHANGE_ALPHA)
                            .build(titleText, BubbleTextView.DOT_SCALE_PROPERTY)
                    dotAnimator.addListener(
                        object : AnimatorListenerAdapter() {
                            override fun onAnimationCancel(animation: Animator) {
                                BubbleTextView.DOT_SCALE_PROPERTY.set(titleText, 1f)
                            }
                        }
                    )
                    animatorSet.play(dotAnimator)
                }
                playSpringAnimation(
                    context = context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = iconDelay,
                    stiffness = STIFFNESS_SHAPE_POSITION,
                    damping = DAMPING_SHAPE_POSITION,
                    startValue = xDistance,
                    endValue = 0f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                    property = VIEW_TRANSLATE_X,
                    view = icon,
                )
                playSpringAnimation(
                    context = context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = iconDelay,
                    stiffness = STIFFNESS_SHAPE_POSITION,
                    damping = DAMPING_SHAPE_POSITION,
                    startValue = yDistance,
                    endValue = 0f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_PIXELS,
                    property = VIEW_TRANSLATE_Y,
                    view = icon,
                )
                playSpringAnimation(
                    context = context,
                    animatorSet = animatorSet,
                    isOpening = isOpening,
                    startDelay = iconDelay,
                    stiffness = STIFFNESS_SHAPE_POSITION,
                    damping = DAMPING_SHAPE_POSITION,
                    startValue = initialIconScale,
                    endValue = 1f,
                    minVisibleChange = MIN_VISIBLE_CHANGE_SCALE,
                    property = SCALE_PROPERTY,
                    view = icon,
                )
                animatorSet.addListener(
                    getIconAnimatorListener(
                        icon = icon,
                        xDistance = xDistance,
                        yDistance = yDistance,
                        initialScale = initialIconScale,
                        itemsInPreview = itemsInPreview,
                        // LC-Note: The cover morph fades every non-cover icon (including the
                        // preview-quadrant ones), so the end reset must cover all of them --
                        // otherwise faded views are recycled by unbindItems() with alpha 0 and
                        // reappear invisible on the next open.
                        fadedIcon = shouldFadeIcon,
                        isOpening = isOpening,
                    )
                )
            }
        }

        private fun getIconAnimatorListener(
            icon: View,
            xDistance: Float,
            yDistance: Float,
            initialScale: Float,
            itemsInPreview: List<View>,
            /** True iff this icon gets the fade-out [VIEW_ALPHA] animation (see
             *  [addContentIconAnimators]); its alpha must be restored when the animation ends.
             *  Covers cancellation too: an animator's end callback always follows its cancel. */
            fadedIcon: Boolean,
            isOpening: Boolean,
        ) =
            object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    super.onAnimationStart(animation)
                    // Necessary to initialize values here because of the start delay.
                    if (isOpening) {
                        icon.translationX = xDistance
                        icon.translationY = yDistance
                        icon.scaleX = initialScale
                        icon.scaleY = initialScale
                        if (!itemsInPreview.contains(icon)) {
                            icon.alpha = 0f
                        }
                    }
                }

                override fun onAnimationEnd(animation: Animator) {
                    super.onAnimationEnd(animation)
                    icon.translationX = 0.0f
                    icon.translationY = 0.0f
                    icon.scaleX = 1f
                    icon.scaleY = 1f
                    // LC-Note: Reset every faded icon (was: only non-preview icons), so a
                    // cover-morph close never recycles a view with alpha 0 via unbindItems().
                    if (fadedIcon) {
                        icon.alpha = 1f
                    }
                }
            }
    }
}
