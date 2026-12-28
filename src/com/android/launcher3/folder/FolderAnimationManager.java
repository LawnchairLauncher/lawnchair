/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.launcher3.folder;

import static android.view.View.ALPHA;

import static com.android.launcher3.BubbleTextView.TEXT_ALPHA_PROPERTY;
import static com.android.launcher3.LauncherAnimUtils.SCALE_PROPERTY;
import static com.android.launcher3.folder.ClippedFolderIconLayoutRule.MAX_NUM_ITEMS_IN_PREVIEW;
import static com.android.launcher3.folder.FolderGridOrganizer.createFolderGridOrganizer;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.Property;
import android.view.View;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;

import androidx.annotation.NonNull;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.CellLayout;
import com.android.launcher3.DeviceProfile;
import com.android.launcher3.R;
import com.android.launcher3.ShortcutAndWidgetContainer;
import com.android.launcher3.Utilities;
import com.android.launcher3.anim.PropertyResetListener;
import com.android.launcher3.apppairs.AppPairIcon;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;
import com.android.launcher3.graphics.ShapeDelegate;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.views.BaseDragLayer;

import java.util.List;

import app.lawnchair.gestures.folder.CoverOpenAnimationParams;
import app.lawnchair.gestures.folder.FolderCoverMode;
import app.lawnchair.util.LawnchairUtilsKt;

/**
 * Manages the opening and closing animations for a {@link Folder}.
 *
 * All of the animations are done in the Folder.
 * ie. When the user taps on the FolderIcon, we immediately hide the FolderIcon and show the Folder
 * in its place before starting the animation.
 */
public class FolderAnimationManager implements FolderAnimationCreator {

    private static final float EXTRA_FOLDER_REVEAL_RADIUS_PERCENTAGE = 0.125F;
    private static final int FOLDER_NAME_ALPHA_DURATION = 32;
    private static final int LARGE_FOLDER_FOOTER_DURATION = 128;

    private Folder mFolder;
    private FolderPagedView mContent;
    private GradientDrawable mFolderBackground;

    private FolderIcon mFolderIcon;
    private PreviewBackground mPreviewBackground;

    private Context mContext;

    private boolean mIsOpening;

    private final int mDuration;
    private final int mDelay;

    private final Interpolator mFolderOpenInterpolator;
    private final Interpolator mFolderCloseInterpolator;
    private final Interpolator mLargeFolderPreviewItemOpenInterpolator;
    private final Interpolator mLargeFolderPreviewItemCloseInterpolator;

    private final PreviewItemDrawingParams mTmpParams = new PreviewItemDrawingParams(0, 0, 0);
    private final FolderGridOrganizer mPreviewVerifier;

    private ObjectAnimator mBgColorAnimator;

    private DeviceProfile mDeviceProfile;

    public FolderAnimationManager(Folder folder) {
        mFolder = folder;
        mContent = folder.mContent;
        mFolderBackground = (GradientDrawable) mFolder.getBackground();

        mFolderIcon = folder.mFolderIcon;
        mPreviewBackground = mFolderIcon.mBackground;

        mContext = folder.getContext();
        mDeviceProfile = folder.mActivityContext.getDeviceProfile();
        mPreviewVerifier = createFolderGridOrganizer(mDeviceProfile);

        mIsOpening = true;

        Resources res = mContent.getResources();
        mDuration = LawnchairUtilsKt.getFolderAnimDuration(mContext);
        mDelay = res.getInteger(R.integer.config_folderDelay);

        mFolderOpenInterpolator = AnimationUtils.loadInterpolator(mContext,
                R.interpolator.standard_interpolator);
        mFolderCloseInterpolator = AnimationUtils.loadInterpolator(mContext,
                R.interpolator.standard_interpolator);
        mLargeFolderPreviewItemOpenInterpolator = AnimationUtils.loadInterpolator(mContext,
                R.interpolator.large_folder_preview_item_open_interpolator);
        mLargeFolderPreviewItemCloseInterpolator = AnimationUtils.loadInterpolator(mContext,
                R.interpolator.standard_accelerate_interpolator);
    }

    /**
     * Returns the animator that changes the background color.
     */
    public ObjectAnimator getBgColorAnimator() {
        return mBgColorAnimator;
    }

    /**
     * Prepares the Folder for animating between open / closed states.
     */
    @NonNull
    @Override
    public AnimatorSet createAnimatorSet(boolean isOpening) {
        mIsOpening = isOpening;
        final BaseDragLayer.LayoutParams lp =
                (BaseDragLayer.LayoutParams) mFolder.getLayoutParams();
        mFolderIcon.getPreviewItemManager().recomputePreviewDrawingParams();
        ClippedFolderIconLayoutRule rule = mFolderIcon.getLayoutRule();
        final List<View> itemsInPreview = getPreviewIconsOnPage(0);

        // Match position of the FolderIcon
        final Rect folderIconPos = new Rect();
        float scaleRelativeToDragLayer = mFolder.mActivityContext.getDragLayer()
                .getDescendantRectRelativeToSelf(mFolderIcon, folderIconPos);
        int scaledRadius = mPreviewBackground.getScaledRadius();
        float initialSize = (scaledRadius * 2) * scaleRelativeToDragLayer;

        // Match size/scale of icons in the preview
        float previewScale = rule.scaleForItem(itemsInPreview.size(), 0);
        float previewSize = rule.getIconSize() * previewScale;
        float baseIconSize = getBubbleTextView(itemsInPreview.get(0)).getIconSize();
        float initialScale = previewSize / baseIconSize * scaleRelativeToDragLayer;
        final float finalScale = 1f;
        float scale = mIsOpening ? initialScale : finalScale;
        mFolder.setPivotX(0);
        mFolder.setPivotY(0);

        // Scale the contents of the folder.
        mFolder.mContent.setScaleX(scale);
        mFolder.mContent.setScaleY(scale);
        mFolder.mContent.setPivotX(0);
        mFolder.mContent.setPivotY(0);
        updateCoverCounterScale();
        mFolder.mFooter.setScaleX(scale);
        mFolder.mFooter.setScaleY(scale);
        mFolder.mFooter.setPivotX(0);
        mFolder.mFooter.setPivotY(0);

        int previewItemOffsetX = 0;
        if (Utilities.isRtl(mContext.getResources())) {
            previewItemOffsetX = (int) (lp.width * initialScale - initialSize);
        }

        final int paddingOffsetX = (int) (mContent.getPaddingLeft() * initialScale);
        final int paddingOffsetY = (int) (mContent.getPaddingTop() * initialScale);

        int initialX = folderIconPos.left + mFolder.getPaddingLeft()
                + Math.round(mPreviewBackground.getOffsetX() * scaleRelativeToDragLayer)
                - paddingOffsetX - previewItemOffsetX;
        int initialY = folderIconPos.top + mFolder.getPaddingTop()
                + Math.round(mPreviewBackground.getOffsetY() * scaleRelativeToDragLayer)
                - paddingOffsetY;
        final float xDistance = initialX - lp.x;
        final float yDistance = initialY - lp.y;

        // Set up the Folder background (respects Lawnchair folder color pref).
        int initialColor = LawnchairUtilsKt.resolveFolderPreviewColor(mContext);
        int finalColor = LawnchairUtilsKt.resolveFolderBackgroundColor(mContext);

        mFolderBackground.mutate();
        mFolderBackground.setColor(mIsOpening ? initialColor : finalColor);

        // Set up the reveal animation that clips the Folder.
        int totalOffsetX = paddingOffsetX + previewItemOffsetX;
        Rect startRect = new Rect(totalOffsetX,
                paddingOffsetY,
                Math.round((totalOffsetX + initialSize)),
                Math.round((paddingOffsetY + initialSize)));
        Rect endRect = new Rect(0, 0, lp.width, lp.height);
        float finalRadius = mFolderBackground.getCornerRadius();

        // Create the animators.
        AnimatorSet a = new AnimatorSet();

        // Initialize the Folder items' text.
        PropertyResetListener colorResetListener =
                new PropertyResetListener<>(TEXT_ALPHA_PROPERTY, 1f);
        for (View icon : mFolder.getItemsOnPage(mFolder.mContent.getCurrentPage())) {
            BubbleTextView titleText = getBubbleTextView(icon);
            if (mIsOpening) {
                titleText.setTextVisibility(false);
            }
            ObjectAnimator anim = titleText.createTextAlphaAnimator(mIsOpening);
            anim.addListener(colorResetListener);
            play(a, anim);
        }

        mBgColorAnimator = getAnimator(mFolderBackground, "color", initialColor, finalColor);
        play(a, mBgColorAnimator);
        play(a, getAnimator(mFolder, View.TRANSLATION_X, xDistance, 0f));
        play(a, getAnimator(mFolder, View.TRANSLATION_Y, yDistance, 0f));
        // LC-Note: Fix cover icon scale
        Animator contentScaleAnimator = getAnimator(mFolder.mContent, SCALE_PROPERTY, initialScale, finalScale);
        if (contentScaleAnimator instanceof ValueAnimator) {
            ((ValueAnimator) contentScaleAnimator).addUpdateListener(animation ->
                    updateCoverCounterScale((Float) animation.getAnimatedValue()));
        }
        play(a, contentScaleAnimator);
        play(a, getAnimator(mFolder.mFooter, SCALE_PROPERTY, initialScale, finalScale));

        final int footerAlphaDuration;
        final int footerStartDelay;
        if (isLargeFolder()) {
            if (mIsOpening) {
                mFolder.mFooter.setAlpha(0);
                footerAlphaDuration = Math.min(LARGE_FOLDER_FOOTER_DURATION, mDuration);
                footerStartDelay = Math.max(0, mDuration - footerAlphaDuration);
            } else {
                footerAlphaDuration = 0;
                footerStartDelay = 0;
            }
        } else {
            footerStartDelay = 0;
            footerAlphaDuration = mDuration;
        }
        play(a, getAnimator(mFolder.mFooter, ALPHA, 0, 1f), footerStartDelay, footerAlphaDuration);

        ShapeDelegate shapeDelegate = ThemeManager.INSTANCE.get(mContext).getFolderShape();
        // Create reveal animator for the folder background
        play(a, shapeDelegate.createRevealAnimator(
                mFolder, startRect, endRect, finalRadius, !mIsOpening));

        int page = mIsOpening ? mContent.getCurrentPage() : mContent.getDestinationPage();
        if (Utilities.isRtl(mContext.getResources())) {
            page = (mContent.getPageCount() - 1) - page;
        }
        int left = page * lp.width;

        int extraRadius = (int) ((mDeviceProfile.folderIconSizePx / initialScale)
                * EXTRA_FOLDER_REVEAL_RADIUS_PERCENTAGE);
        Rect contentStart = new Rect(
                (int) (left + (startRect.left / initialScale)) - extraRadius,
                (int) (startRect.top / initialScale) - extraRadius,
                (int) (left + (startRect.right / initialScale)) + extraRadius,
                (int) (startRect.bottom / initialScale) + extraRadius);
        Rect contentEnd = new Rect(left, 0, left + lp.width, lp.height);
        // animated contents of folder with the folder background
        play(a, shapeDelegate.createRevealAnimator(
                mFolder.getContent(), contentStart, contentEnd, finalRadius, !mIsOpening));

        // Fade in the folder name, as the text can overlap the icons when grid size is small.
        mFolder.getFolderName().setAlpha(mIsOpening ? 0f : 1f);
        play(a, getAnimator(mFolder.getFolderName(), View.ALPHA, 0, 1),
                mIsOpening ? FOLDER_NAME_ALPHA_DURATION : 0,
                mIsOpening ? mDuration - FOLDER_NAME_ALPHA_DURATION : FOLDER_NAME_ALPHA_DURATION);

        // Translate the footer so that it tracks the bottom of the content.
        float normalHeight = mFolder.getContentAreaHeight();
        float scaledHeight = normalHeight * initialScale;
        float diff = normalHeight - scaledHeight;
        play(a, getAnimator(mFolder.mFooter, View.TRANSLATION_Y, -diff, 0f));

        // Animate the elevation midway so that the shadow is not noticeable in the background.
        int midDuration = mDuration / 2;
        Animator z = getAnimator(mFolder, View.TRANSLATION_Z, -mFolder.getElevation(), 0);
        play(a, z, mIsOpening ? midDuration : 0, midDuration);

        // Store clip variables.
        // Because {@link #onAnimationStart} and {@link #onAnimationEnd} callbacks are sent to
        // message queue and executed on separate frame, we should save states in
        // {@link #onAnimationStart} instead of before creating animator, so that cancelling
        // animation A and restarting animation B allows A to reset states in
        // {@link #onAnimationEnd} before B reads new UI state from {@link #onAnimationStart}.
        a.addListener(new AnimatorListenerAdapter() {
            private CellLayout mCellLayout;

            private boolean mFolderClipChildren;
            private boolean mFolderClipToPadding;
            private boolean mContentClipChildren;
            private boolean mContentClipToPadding;
            private boolean mCellLayoutClipChildren;
            private boolean mCellLayoutClipPadding;

            // LC-Note: The page's ShortcutAndWidgetContainer clips by default
            // (allow-widget-overlap off), via clipToOutline; the cover-mode morph
            // counter-scales the icon past the page, so lift it like the rest of
            // the chain below, or the icon's bottom is cut right before the hand-off.
            private boolean mShortcutsAndWidgetsClipToOutline;

            @Override
            public void onAnimationStart(Animator animator) {
                super.onAnimationStart(animator);
                mCellLayout = mContent.getCurrentCellLayout();
                mFolderClipChildren = mFolder.getClipChildren();
                mFolderClipToPadding = mFolder.getClipToPadding();
                mContentClipChildren = mContent.getClipChildren();
                mContentClipToPadding = mContent.getClipToPadding();
                mCellLayoutClipChildren = mCellLayout.getClipChildren();
                mCellLayoutClipPadding = mCellLayout.getClipToPadding();
                mShortcutsAndWidgetsClipToOutline = mCellLayout.getShortcutsAndWidgets().getClipToOutline();

                mFolder.setClipChildren(false);
                mFolder.setClipToPadding(false);
                mContent.setClipChildren(false);
                mContent.setClipToPadding(false);
                mCellLayout.setClipChildren(false);
                mCellLayout.setClipToPadding(false);
                mCellLayout.getShortcutsAndWidgets().setClipToOutline(false);
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                super.onAnimationEnd(animation);
                mFolder.setTranslationX(0.0f);
                mFolder.setTranslationY(0.0f);
                mFolder.setTranslationZ(0.0f);
                mFolder.mContent.setScaleX(1f);
                mFolder.mContent.setScaleY(1f);
                mFolder.mFooter.setScaleX(1f);
                mFolder.mFooter.setScaleY(1f);
                mFolder.mFooter.setTranslationX(0f);
                mFolder.getFolderName().setAlpha(1f);

                mFolder.setClipChildren(mFolderClipChildren);
                mFolder.setClipToPadding(mFolderClipToPadding);
                mContent.setClipChildren(mContentClipChildren);
                mContent.setClipToPadding(mContentClipToPadding);
                mCellLayout.setClipChildren(mCellLayoutClipChildren);
                mCellLayout.setClipToPadding(mCellLayoutClipPadding);
                mCellLayout.getShortcutsAndWidgets().setClipToOutline(mShortcutsAndWidgetsClipToOutline);
            }
        });

        // We set the interpolator on all current child animators here, because the preview item
        // animators may use a different interpolator.
        for (Animator animator : a.getChildAnimations()) {
            animator.setInterpolator(
                    mIsOpening
                    ? mFolderOpenInterpolator
                    : mFolderCloseInterpolator
            );
        }

        int radiusDiff = scaledRadius - mPreviewBackground.getRadius();
        addPreviewItemAnimators(a, initialScale / scaleRelativeToDragLayer,
                // Background can have a scaled radius in drag and drop mode, so we need to add the
                // difference to keep the preview items centered.
                (int) (previewItemOffsetX / scaleRelativeToDragLayer) + radiusDiff, radiusDiff);
        return a;
    }

    /**
     * Returns the list of "preview items" on {@param page}.
     */
    private List<View> getPreviewIconsOnPage(int page) {
        return mPreviewVerifier.setFolderInfo(mFolder.mInfo)
                .previewItemsForPage(page, mFolder.getIconsInReadingOrder());
    }

    /**
     * Animate the items on the current page.
     */
    private void addPreviewItemAnimators(AnimatorSet animatorSet, final float folderScale,
                                         int previewItemOffsetX, int previewItemOffsetY) {
        ClippedFolderIconLayoutRule rule = mFolderIcon.getLayoutRule();
        boolean isOnFirstPage = mFolder.mContent.getCurrentPage() == 0;
        final List<View> itemsInPreview = getPreviewIconsOnPage(
                isOnFirstPage ? 0 : mFolder.mContent.getCurrentPage());
        final int numItemsInPreview = itemsInPreview.size();
        final int numItemsInFirstPagePreview = isOnFirstPage
                ? numItemsInPreview : MAX_NUM_ITEMS_IN_PREVIEW;

        TimeInterpolator previewItemInterpolator = getPreviewItemInterpolator();

        ShortcutAndWidgetContainer cwc = mContent.getPageAt(0).getShortcutsAndWidgets();
        
        // LC-Note: For cover mode
        boolean isCoverMode = FolderCoverMode.INSTANCE.getAnimatedCoverItem(mFolderIcon) != null;
        
        for (int i = 0; i < numItemsInPreview; ++i) {
            final View v = itemsInPreview.get(i);
            CellLayoutLayoutParams vLp = (CellLayoutLayoutParams) v.getLayoutParams();

            // Calculate the final values in the LayoutParams.
            vLp.isLockedToGrid = true;
            cwc.setupLp(v);

            float baseIconSize = getBubbleTextView(v).getIconSize();

            final float initialScale;
            final int previewPosX;
            final int previewPosY;

            // LC-Note: Animate cover mode icon
            if (isCoverMode && isOnFirstPage && i == 0) {
                BubbleTextView btv = getBubbleTextView(v);
                Rect iconBounds = new Rect();
                if (mIsOpening) {
                    iconBounds.set(0, 0, (int) baseIconSize, (int) baseIconSize);
                    iconBounds.offset((vLp.width - (int) baseIconSize) / 2, v.getPaddingTop());
                } else {
                    btv.getIconBounds(iconBounds);
                }
                CoverOpenAnimationParams params = FolderCoverMode.getDefaultCoverOpenAnimationParams(
                        mPreviewBackground.getScaledRadius(),
                        btv.getPivotX(),
                        btv.getPivotY(),
                        iconBounds,
                        1f,
                        folderScale,
                        previewItemOffsetX,
                        previewItemOffsetY
                );
                initialScale = params.initialScale;
                previewPosX = params.posX;
                previewPosY = params.posY;
            } else {
                // Match scale of icons in the preview of the items on the first page.
                float previewScale = rule.scaleForItem(numItemsInFirstPagePreview, 0);
                float previewSize = rule.getIconSize() * previewScale;
                float iconScale = previewSize / baseIconSize;

                initialScale = iconScale / folderScale;

                // Match positions of the icons in the folder with their positions in the preview
                rule.computePreviewItemDrawingParams(i, numItemsInFirstPagePreview, mTmpParams);
                // The PreviewLayoutRule assumes that the icon size takes up the entire width so we
                // offset by the actual size.
                int iconOffsetX = (int) ((vLp.width - baseIconSize) * iconScale) / 2;

                previewPosX = (int) ((mTmpParams.transX - iconOffsetX + previewItemOffsetX) / folderScale);
                float paddingTop = v.getPaddingTop() * iconScale;
                previewPosY = (int) ((mTmpParams.transY + previewItemOffsetY - paddingTop) / folderScale);
            }

            final boolean isCoverIcon = isCoverMode && isOnFirstPage && i == 0;
            final float finalScale = 1f;
            float scale = mIsOpening ? initialScale : finalScale;
            if (isCoverIcon) {
                float s = mContent.getScaleX();
                float counterScale = s > 0f ? 1f / s : scale;
                v.setScaleX(counterScale);
                v.setScaleY(counterScale);
            } else {
                v.setScaleX(scale);
                v.setScaleY(scale);
            }

            final float xDistance = previewPosX - vLp.x;
            final float yDistance = previewPosY - vLp.y;

            Animator translationX = getAnimator(v, View.TRANSLATION_X, xDistance, 0f);
            translationX.setInterpolator(previewItemInterpolator);
            play(animatorSet, translationX);

            Animator translationY = getAnimator(v, View.TRANSLATION_Y, yDistance, 0f);
            translationY.setInterpolator(previewItemInterpolator);
            play(animatorSet, translationY);

            Animator scaleAnimator = null;
            if (!isCoverIcon) {
                scaleAnimator = getAnimator(v, SCALE_PROPERTY, initialScale, finalScale);
                scaleAnimator.setInterpolator(previewItemInterpolator);
                play(animatorSet, scaleAnimator);
            }

            if (mFolder.getItemCount() > MAX_NUM_ITEMS_IN_PREVIEW) {
                // These delays allows the preview items to move as part of the Folder's motion,
                // and its only necessary for large folders because of differing interpolators.
                int delay = mIsOpening ? mDelay : mDelay * 2;
                if (mIsOpening) {
                    translationX.setStartDelay(delay);
                    translationY.setStartDelay(delay);
                    if (scaleAnimator != null) {
                        scaleAnimator.setStartDelay(delay);
                    }
                }
                translationX.setDuration(translationX.getDuration() - delay);
                translationY.setDuration(translationY.getDuration() - delay);
                if (scaleAnimator != null) {
                    scaleAnimator.setDuration(scaleAnimator.getDuration() - delay);
                }
            }

            // LC-Note: Fade non-first items in cover mode closing
            final boolean isSecondaryCoverItem = isCoverMode && isOnFirstPage && i > 0 && !mIsOpening;

            if (!itemsInPreview.contains(v) || isSecondaryCoverItem) {
                v.setAlpha(mIsOpening ? 0f : 1f);
                Animator alphaAnimator = getAnimator(v, View.ALPHA, 0f, 1f);
                alphaAnimator.setInterpolator(previewItemInterpolator);
                play(animatorSet, alphaAnimator);
            }


            animatorSet.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationStart(Animator animation) {
                    super.onAnimationStart(animation);
                    // LC-Note: Elevate cover icon on top during animation
                    if (isCoverIcon) {
                        v.setTranslationZ(100f);
                    }
                    // Necessary to initialize values here because of the start delay.
                    if (mIsOpening) {
                        v.setTranslationX(xDistance);
                        v.setTranslationY(yDistance);
                        if (isCoverIcon) {
                            float s = mContent.getScaleX();
                            float counterScale = s > 0f ? 1f / s : initialScale;
                            v.setScaleX(counterScale);
                            v.setScaleY(counterScale);
                        } else {
                            v.setScaleX(initialScale);
                            v.setScaleY(initialScale);
                        }
                        if (!itemsInPreview.contains(v) || isSecondaryCoverItem) {
                            v.setAlpha(0f);
                        }
                    }
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    super.onAnimationEnd(animation);
                    v.setTranslationX(0.0f);
                    v.setTranslationY(0.0f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    // LC-Note: Reset cover icon elevation on end
                    if (isCoverIcon) {
                        v.setTranslationZ(0.0f);
                    }
                    if (!itemsInPreview.contains(v) || isSecondaryCoverItem) {
                        v.setAlpha(1f);
                    }
                }
            });
        }
    }

    // LC-Note: Drive cover counter-scaling from content scale updates
    private void updateCoverCounterScale() {
        updateCoverCounterScale(mContent.getScaleX());
    }

    // LC-Note: see above
    private void updateCoverCounterScale(float scale) {
        boolean isOnFirstPage = mContent.getCurrentPage() == 0;
        if (FolderCoverMode.INSTANCE.getAnimatedCoverItem(mFolderIcon) == null || !isOnFirstPage) {
            return;
        }
        List<View> itemsInPreview = getPreviewIconsOnPage(0);
        if (itemsInPreview.isEmpty()) {
            return;
        }
        View coverIcon = itemsInPreview.get(0);
        if (scale > 0f) {
            coverIcon.setScaleX(1f / scale);
            coverIcon.setScaleY(1f / scale);
        }
    }

    private void play(AnimatorSet as, Animator a) {
        play(as, a, a.getStartDelay(), mDuration);
    }

    private void play(AnimatorSet as, Animator a, long startDelay, int duration) {
        a.setStartDelay(startDelay);
        a.setDuration(duration);
        as.play(a);
    }

    private boolean isLargeFolder() {
        return mFolder.getItemCount() > MAX_NUM_ITEMS_IN_PREVIEW;
    }

    private Interpolator getPreviewItemInterpolator() {
        if (isLargeFolder()) {
            // With larger folders, we want the preview items to reach their final positions faster
            // (when opening) and later (when closing) so that they appear aligned with the rest of
            // the folder items when they are both visible.
            return mIsOpening
                    ? mLargeFolderPreviewItemOpenInterpolator
                    : mLargeFolderPreviewItemCloseInterpolator;
        }
        return mIsOpening ? mFolderOpenInterpolator : mFolderCloseInterpolator;
    }

    private Animator getAnimator(View view, Property property, float v1, float v2) {
        return mIsOpening
                ? ObjectAnimator.ofFloat(view, property, v1, v2)
                : ObjectAnimator.ofFloat(view, property, v2, v1);
    }

    private ObjectAnimator getAnimator(GradientDrawable drawable, String property, int v1, int v2) {
        return mIsOpening
                ? ObjectAnimator.ofArgb(drawable, property, v1, v2)
                : ObjectAnimator.ofArgb(drawable, property, v2, v1);
    }

    /**
     * Gets the {@link com.android.launcher3.BubbleTextView} from an icon. In some cases the
     * BubbleTextView is the whole icon itself, while in others it is contained within the view and
     * only serves to store the title text.
     */
    private BubbleTextView getBubbleTextView(View v) {
        return v instanceof AppPairIcon
                ? ((AppPairIcon) v).getTitleTextView()
                : (BubbleTextView) v;
    }
}
