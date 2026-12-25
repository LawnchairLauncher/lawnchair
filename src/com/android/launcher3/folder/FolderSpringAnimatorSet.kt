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
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.FloatProperty
import android.view.View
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

        /** Opacity of the black scrim behind an open folder on the home screen. */
        fun getScrimAlpha(context: Context): Float = if (isDarkTheme(context)) 0.32f else 0.2f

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
            val counterScaledIcons = iconAnimData.filter { it.counterScaleContainer != null }
            setupFolder(folder, folderAnimData)
            addFolderScaleAndTranslateAnimators(folder, animatorSet, folderAnimData, counterScaledIcons)
            addClipRevealAnimators(folder, animatorSet, clipRevealData)
            addAlphaAndColorAnimators(folder, animatorSet, folderAnimData)
            addWorkspaceAnimators(
                folder.context,
                animatorSet,
                folderAnimData.isOpening,
                launcherDelegate,
            )
            launcherDelegate.launcher?.depthController?.folderZoom?.let {
                addWallpaperZoomAnimator(folder.context, animatorSet, folderAnimData.isOpening, it)
            }
            iconAnimData.forEach { addContentIconAnimators(folder.context, animatorSet, it) }

            // LC-Note: Custom folder animation duration
            val delta = getFolderAnimDurationDelta(folder.context)
            if (delta != 0) {
                adjustAnimatorDurations(animatorSet, delta)
            }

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
            onUpdate: (() -> Unit)? = null,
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
                    onUpdate?.let { callback -> addUpdateListener { callback() } }
                }
            animatorSet.play(animator)
        }

        private fun setupFolder(folder: Folder, folderAnimationData: FolderAnimationData) {
            folder.folderIcon.previewItemManager.recomputePreviewDrawingParams()
            folder.apply {
                pivotX = 0f
                pivotY = 0f
            }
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
            counterScaledIcons: List<IconAnimationData>,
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
                onUpdate = {
                    counterScaledIcons.forEach { data ->
                        val container = data.counterScaleContainer ?: return@forEach

                        if (container.scaleX != 0f && container.scaleY != 0f) {
                            val targetRatio = data.initialIconScale * animationData.initialFolderScale
                            val ratio = if (!data.isOpening) {
                                if (targetRatio == 1f) {
                                    1f
                                } else {
                                    val startScale = animationData.initialFolderScale
                                    val progress = if (1f != startScale) (1f - container.scaleX) / (1f - startScale) else 1f
                                    1f + (targetRatio - 1f) * progress.coerceIn(0f, 1f)
                                }
                            } else {
                                1f
                            }
                            data.icon.scaleX = ratio / container.scaleX
                            data.icon.scaleY = ratio / container.scaleY
                        }
                    }
                },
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

        private fun addClipRevealAnimators(
            folder: Folder,
            animatorSet: AnimatorSet,
            revealData: ClipRevealData,
        ) {
            with(revealData) {
                // Clip reveal for folder background.
                animatorSet.play(
                    shapeDelegate.createRevealAnimator(
                        target = folder,
                        startRect = backgroundStartRect,
                        endRect = backgroundEndRect,
                        endRadius = finalRadius,
                        isReversed = !isOpening,
                    )
                )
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
            val finalScrimAlpha = getScrimAlpha(context)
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
        ) {
            with(iconData) {
                val titleText = getBubbleTextView(icon)
                if (isOpening) {
                    titleText.setTextVisibility(false)
                }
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
                if (!itemsInPreview.contains(icon) || isSecondaryCoverItem) {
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
                if (counterScaleContainer == null) {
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
                }
                animatorSet.addListener(
                    getIconAnimatorListener(
                        icon = icon,
                        xDistance = xDistance,
                        yDistance = yDistance,
                        initialScale = initialIconScale,
                        itemsInPreview = itemsInPreview,
                        isOpening = isOpening,
                        isCoverIcon = isCoverIcon,
                        isSecondaryCoverItem = isSecondaryCoverItem,
                        counterScaleContainer = counterScaleContainer,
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
            isOpening: Boolean,
            isCoverIcon: Boolean,
            isSecondaryCoverItem: Boolean,
            counterScaleContainer: View?,
        ) =
            object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    super.onAnimationStart(animation)
                    if (isCoverIcon) {
                        icon.translationZ = 100f
                    }
                    // Necessary to initialize values here because of the start delay.
                    if (isOpening) {
                        icon.translationX = xDistance
                        icon.translationY = yDistance

                        if (counterScaleContainer != null) {
                            val scaleX = counterScaleContainer.scaleX
                            val scaleY = counterScaleContainer.scaleY

                            if (scaleX != 0f && scaleY != 0f) {
                                icon.scaleX = 1f / scaleX
                                icon.scaleY = 1f / scaleY
                            }
                        } else {
                            icon.scaleX = initialScale
                            icon.scaleY = initialScale
                        }

                        if (!itemsInPreview.contains(icon) || isSecondaryCoverItem) {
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
                    if (!itemsInPreview.contains(icon) || isSecondaryCoverItem) {
                        icon.alpha = 1f
                    }
                    if (isCoverIcon) {
                        icon.translationZ = 0f
                    }
                }
            }
    }
}
