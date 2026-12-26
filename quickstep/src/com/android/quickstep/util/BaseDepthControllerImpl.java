/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.quickstep.util;

import static android.os.Trace.TRACE_TAG_APP;

import static com.android.launcher3.Flags.enableOverviewBackgroundWallpaperBlur;
import static com.android.launcher3.Flags.enableScalingRevealHomeAnimation;

import android.app.WallpaperManager;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.gui.EarlyWakeupInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Trace;
import android.util.FloatProperty;
import android.util.Log;
import android.view.AttachedSurfaceControl;
import android.view.CrossWindowBlurListeners;
import android.view.SurfaceControl;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.android.app.animation.Interpolators;
import com.android.launcher3.Flags;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherState;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.anim.AnimatedFloat;
import com.android.launcher3.statehandlers.BaseDepthController;
import com.android.launcher3.statemanager.StateManager;
import com.android.launcher3.uioverrides.QuickstepLauncher;
import com.android.launcher3.util.MultiPropertyFactory;
import com.android.launcher3.util.MultiPropertyFactory.MultiProperty;
import com.android.systemui.shared.system.BlurUtils;

import app.lawnchair.blur.GlassPowerSave;
import app.lawnchair.blur.GlassSurface;
import app.lawnchair.theme.blur.BlurTokens;
import app.lawnchair.theme.blur.GlassDrawable;
import app.lawnchair.theme.blur.HomeBackdrop;

/**
 * Utility class for applying depth effect
 */
public class BaseDepthControllerImpl implements BaseDepthController {
    public static final float DEPTH_0_PERCENT = 0f;
    public static final float DEPTH_60_PERCENT = 0.6f;
    public static final float DEPTH_70_PERCENT = 0.7f;

    // Includes both Wallpaper Zoom and Blur
    private static final FloatProperty<BaseDepthControllerImpl> DEPTH =
            new FloatProperty<BaseDepthControllerImpl>("depth") {
                @Override
                public void setValue(BaseDepthControllerImpl depthController, float depth) {
                    depthController.setDepth(depth);
                }

                @Override
                public Float get(BaseDepthControllerImpl depthController) {
                    return depthController.mDepth;
                }
            };

    private static final int DEPTH_INDEX_STATE_TRANSITION = 0;
    private static final int DEPTH_INDEX_WIDGET = 1;
    private static final int DEPTH_INDEX_COUNT = 2;

    private static final int ZOOM_INDEX_FOLDER = 0;
    private static final int ZOOM_INDEX_COUNT = 1;

    // b/291401432
    private static final String TAG = "BaseDepthController";

    protected final QuickstepLauncher mLauncher;
    /** Property to set the depth for state transition. */
    public final MultiProperty stateDepth;
    /** Property to set the depth for widget picker. */
    public final MultiProperty widgetDepth;
    /** Property to set just the wallpaper zoom for folder expansion. */
    public final MultiProperty folderZoom;

    /**
     * Blur radius when completely zoomed out, in pixels.
     */
    protected final int mMaxBlurRadius;
    /**
     * LC: Glass & blur home wallpaper radius. The window blur never goes below it while nothing
     * is behind the launcher, so the wallpaper stays blurred on the home screen.
     */
    private final int mHomeWallpaperBlurRadius;
    /** LC: Depth part of {@link #mCurrentBlur}, without the home wallpaper radius. */
    private int mCurrentDepthBlur;
    /**
     * LC: False when Glass & blur is on with its drawer surface off: no blur behind the drawer,
     * folders, widget picker or recents. The wallpaper zoom stays.
     */
    private final boolean mDepthBlurEnabled;
    /**
     * LC: Whether the depth blur falls back to the cached backdrop without compositor blur:
     * Glass & blur's drawer surface. Upstream has no drawer blur without the compositor.
     */
    private final boolean mDepthFallback;
    protected final WallpaperManager mWallpaperManager;
    protected boolean mCrossWindowBlursEnabled;

    /**
     * Ratio from 0 to 1, where 0 is fully zoomed out, and 1 is zoomed in.
     *
     * @see android.service.wallpaper.WallpaperService.Engine#onZoomChanged(float)
     */
    private float mDepth;
    // Used just for animating wallpaper zoom without affecting blur.
    private final AnimatedFloat mWallpaperZoomOnly = new AnimatedFloat(this::applyDepthAndBlur);

    protected SurfaceControl mBaseSurface;

    protected SurfaceControl mBaseSurfaceOverride;

    // Hints that there is potentially content behind Launcher and that we shouldn't optimize by
    // marking the launcher surface as opaque.  Only used in certain Launcher states.
    private boolean mHasContentBehindLauncher;

    /** Pause blur but allow transparent, can be used when launch something behind the Launcher. */
    protected boolean mPauseBlurs;

    /**
     * Last blur value, in pixels, that was applied.
     */
    protected int mCurrentBlur;
    /**
     * If we requested early wake-up offsets to SurfaceFlinger.
     */
    protected boolean mInEarlyWakeUp;

    protected boolean mWaitingOnSurfaceValidity;

    private SurfaceControl mBlurSurface = null;
    /**
     * Info for early wakeup requests to SurfaceFlinger.
     */
//    private EarlyWakeupInfo mEarlyWakeupInfo = new EarlyWakeupInfo();

    public BaseDepthControllerImpl(QuickstepLauncher activity) {
        mLauncher = activity;
        if (Flags.allAppsBlur() || enableOverviewBackgroundWallpaperBlur()) {
            if (Utilities.ATLEAST_S) {
                mCrossWindowBlursEnabled =
                        CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled();
            } else {
                mCrossWindowBlursEnabled = false;
            }
            mMaxBlurRadius = BlurTokens.depthBlurRadius(activity, activity.getResources()
                    .getDimensionPixelSize(R.dimen.max_depth_blur_radius_enhanced));
        } else {
            mMaxBlurRadius = BlurTokens.depthBlurRadius(activity,
                    activity.getResources().getInteger(R.integer.max_depth_blur_radius));
        }
        mHomeWallpaperBlurRadius = BlurTokens.homeWallpaperBlurRadius(activity);
        mDepthBlurEnabled = BlurTokens.isDepthBlurEnabled(activity);
        mDepthFallback = BlurTokens.isGlass(activity, GlassSurface.DRAWER);
        mWallpaperManager = activity.getSystemService(WallpaperManager.class);

        MultiPropertyFactory<BaseDepthControllerImpl> depthProperty =
                new MultiPropertyFactory<>(this, DEPTH, DEPTH_INDEX_COUNT, Float::max);
        stateDepth = depthProperty.get(DEPTH_INDEX_STATE_TRANSITION);
        widgetDepth = depthProperty.get(DEPTH_INDEX_WIDGET);

        if (Flags.enableExpressiveFolderExpansion()) {
            MultiPropertyFactory<AnimatedFloat> folderZoomFactory =
                    new MultiPropertyFactory<>(mWallpaperZoomOnly, AnimatedFloat.VALUE,
                            ZOOM_INDEX_COUNT, Float::max);
            folderZoom = folderZoomFactory.get(ZOOM_INDEX_FOLDER);
        } else {
            folderZoom = null;
        }

//        mEarlyWakeupInfo.token = new Binder();
//        mEarlyWakeupInfo.trace = BaseDepthControllerImpl.class.getName();
    }

    @Override
    public MultiProperty getStateDepth() {
        return stateDepth;
    }

    @Override
    public MultiProperty getWidgetDepth() {
        return widgetDepth;
    }

    @Override
    public MultiProperty getFolderZoom() {
        return folderZoom;
    }

    /**
     * Returns if cross window blurs are enabled. In other words, whether launcher should use blurs
     * style UI or fallback style UI.
     */
    public boolean isCrossWindowBlursEnabled() {
        return mCrossWindowBlursEnabled;
    }

    protected void setCrossWindowBlursEnabled(boolean isEnabled) {
        if (mCrossWindowBlursEnabled == isEnabled) {
            return;
        }
        mCrossWindowBlursEnabled = isEnabled;
        // LC: Glass follows window blur too (battery saver): the cached wallpaper's surfaces
        // and the compositor-backed ones such as popups.
        HomeBackdrop.notifyWindowBlurChanged();
        GlassDrawable.invalidateGlassHosts();
        mLauncher.updateBlurStyle();
        applyDepthAndBlur();
    }

    public void setHasContentBehindLauncher(boolean hasContentBehindLauncher) {
        mHasContentBehindLauncher = hasContentBehindLauncher;
    }

    public void pauseBlursOnWindows(boolean pause) {
        if (mPauseBlurs == pause) {
            return;
        }
        mPauseBlurs = pause;
        applyDepthAndBlur();
    }

    protected void onInvalidSurface() { }

    /** LC: Whether the launcher depth (zoom and blur) follows its state. */
    protected boolean isDepthEffectEnabled() {
        return true;
    }

    /** LC: Whether Glass & blur keeps the home wallpaper blurred. */
    protected boolean hasHomeWallpaperBlur() {
        return mHomeWallpaperBlurRadius > 0;
    }

    protected void applyDepthAndBlur() {
        applyDepthAndBlur(null, /* applyImmediately */ false, /* skipSimilarBlur */ true);
    }

    /**
     * LC: Radius, in pixels, of the blur behind the drawer, folders and widget picker, or 0 when
     * there is none (depth effect off, or Glass & blur's drawer surface off).
     */
    public int getDepthBlurRadiusPx() {
        return isDepthEffectEnabled() && mDepthBlurEnabled ? mMaxBlurRadius : 0;
    }

    /** LC: Applies the blur again, for when what the compositor must blur has changed. */
    public void reapplyBlur() {
        applyDepthAndBlur();
    }

    /**
     * LC: API 29 has neither window blur nor wallpaper zoom, so only the cached backdrop follows
     * the depth there, for Glass & blur's drawer surface.
     */
    protected void applyBackdropDepthOnly() {
        float depth = isDepthEffectEnabled() ? mDepth : 0f;
        float blurAmount = enableScalingRevealHomeAnimation() ? mapDepthToBlur(depth) : depth;
        boolean blur = mDepthFallback && mDepthBlurEnabled && !mPauseBlurs
                && !mLauncher.getScrimView().isFullyOpaque() && !GlassPowerSave.isOn(mLauncher);
        HomeBackdrop.onDepthBlur(blur ? blurAmount : 0f);
    }

    /**
     * Applies depth and blur to the launcher.
     *
     * @param transaction      optional Surface to apply to the blur to.
     * @param applyImmediately whether to apply the blur immediately or defer to the next frame.
     */
    protected void applyDepthAndBlur(SurfaceControl.Transaction transaction,
            boolean applyImmediately, boolean skipSimilarBlur) {
        try (transaction) {
            applyDepthAndBlurInternal(transaction, applyImmediately, skipSimilarBlur);
        }
    }

    private void applyDepthAndBlurInternal(SurfaceControl.Transaction transaction,
            boolean applyImmediately, boolean skipSimilarBlur) {
        // LC: With the depth effect off, only the Glass & blur home wallpaper radius applies.
        boolean depthEnabled = isDepthEffectEnabled();
        float depth = depthEnabled ? mDepth : 0f;
        float wallpaperZoom = depth;
        if (Flags.enableExpressiveFolderExpansion()) {
            wallpaperZoom = Math.max(wallpaperZoom, mWallpaperZoomOnly.value);
        }
        IBinder windowToken = mLauncher.getRootView().getWindowToken();
        if (depthEnabled && windowToken != null && Utilities.ATLEAST_R) {
            float zoomOut;
            if (enableScalingRevealHomeAnimation()) {
                zoomOut = wallpaperZoom;
            } else {
                // The API's full zoom-out is three times larger than the zoom-out we apply
                // to the
                // icons. To keep the two consistent throughout the animation while keeping
                // Launcher's concept of full depth unchanged, we divide the depth by 3 here.
                zoomOut = wallpaperZoom / 3;
            }
            mWallpaperManager.setWallpaperZoomOut(windowToken, zoomOut);
            // LC: The cached blurred wallpaper zooms with the system one, which it covers.
            HomeBackdrop.onWallpaperZoom(zoomOut);
        }

        boolean hasOpaqueBg = mLauncher.getScrimView().isFullyOpaque();
        boolean isSurfaceOpaque = !mHasContentBehindLauncher && hasOpaqueBg && !mPauseBlurs;

        float blurAmount;
        if (enableScalingRevealHomeAnimation()) {
            blurAmount = mapDepthToBlur(depth);
        } else {
            blurAmount = depth;
        }

        int previousBlur = mCurrentBlur;
        boolean windowBlur = BlurUtils.supportsBlursOnWindows() && mCrossWindowBlursEnabled;
        boolean canBlur = windowBlur && !hasOpaqueBg && !mPauseBlurs;
        // LC: Without compositor blur, Glass & blur's drawer surface still blurs: the cached
        // backdrop draws the wallpaper and RenderEffect (API 31+) the icons. Battery saver
        // turns it off, like it does the compositor blur.
        boolean fallbackBlur = !windowBlur && mDepthFallback && !hasOpaqueBg && !mPauseBlurs
                && !GlassPowerSave.isOn(mLauncher);
        int depthBlur = (canBlur || fallbackBlur) && mDepthBlurEnabled
                ? (int) (blurAmount * mMaxBlurRadius) : 0;
        // LC: Keep the home wallpaper blurred. Skip it while an app is behind the launcher, or
        // the app would be blurred too.
        // The launcher's own blurred wallpaper copy replaces it when ready; see HomeBackdrop.
        int homeBlur = canBlur && !mHasContentBehindLauncher && !HomeBackdrop.drawsHomeWallpaper()
                ? mHomeWallpaperBlurRadius : 0;
        // LC: The backdrop fades in its blurred wallpaper with the depth instead of the
        // compositor blurring behind the drawer on every frame. Icons keep their RenderEffect.
        // Same gates as the compositor blur: battery saver, paused blurs and an opaque scrim.
        HomeBackdrop.onDepthBlur((canBlur || fallbackBlur) && mDepthBlurEnabled ? blurAmount : 0f);
        int windowDepthBlur = HomeBackdrop.drawsDepthBlur() ? 0 : depthBlur;
        int newBlur = Math.max(windowDepthBlur, homeBlur);
        int delta = Math.abs(newBlur - previousBlur);
        boolean skipUpdate = skipSimilarBlur && delta < Utilities.dpToPx(1) && newBlur != 0
                && previousBlur != 0 && blurAmount != 1f;

        // Always keep mCurrentBlur and workspace RenderEffects in sync with depth, even when the
        // SurfaceControl is temporarily unavailable. Otherwise setDepth(0) can early-return later
        // (same depth) and leave workspace/hotseat stuck blurred until the activity restarts.
        // LC: The home wallpaper radius can hold the window blur steady while the depth blur
        // changes, so the workspace effect follows the depth blur on its own.
        if (!skipUpdate) {
            mCurrentBlur = newBlur;
        }
        if (!skipUpdate || depthBlur != mCurrentDepthBlur) {
            mCurrentDepthBlur = depthBlur;
            blurWorkspaceDepthTargets();
        }

        if (!BlurUtils.supportsBlursOnWindows()) {
            return;
        }
        if (mBaseSurface == null) {
            Log.d(TAG, "mSurface is null and mCurrentBlur is: " + mCurrentBlur);
            return;
        }
        if (!mBaseSurface.isValid()) {
            Log.d(TAG, "mSurface is not valid");
            mWaitingOnSurfaceValidity = true;
            onInvalidSurface();
            return;
        }
        mWaitingOnSurfaceValidity = false;
        SurfaceControl blurSurface =
                enableOverviewBackgroundWallpaperBlur() && mBlurSurface != null ? mBlurSurface
                        : mBaseSurface;

        if (skipUpdate) {
            Log.d(TAG, "Skipping small blur delta. newBlur: " + newBlur + " previousBlur: "
                    + previousBlur + " delta: " + delta + " surface: " + blurSurface);
            return;
        }

        Log.v(TAG, "Applying blur: " + mCurrentBlur + " to " + blurSurface);

        final SurfaceControl.Transaction finalTransaction =
                transaction == null ? createTransaction() : transaction;

        // LC: Fix blur effect on Android 12.1/12.0
        try (finalTransaction) {
            if (blurSurface == null || !blurSurface.isValid()) {
                return;
            }
            finalTransaction.setBackgroundBlurRadius(blurSurface, mCurrentBlur)
                    .setOpaque(blurSurface, isSurfaceOpaque);

            boolean wantsEarlyWakeUp = blurAmount > 0 && blurAmount < 1;
            if (wantsEarlyWakeUp && !mInEarlyWakeUp) {
                try {
                    setEarlyWakeup(finalTransaction, true);
                } catch (NoSuchMethodError e) {
                    // LC-Ignored: wtf?
                }
            } else if (!wantsEarlyWakeUp && mInEarlyWakeUp) {
                try {
                    setEarlyWakeup(finalTransaction, false);
                } catch (NoSuchMethodError e) {
                    // LC-Ignored: wtf?
                }
            }

            // LC: Always apply immediately.
            finalTransaction.apply();
        }
    }

    /**
     * Sets the early wakeup state.
     *
     * @param inEarlyWakeUp whether SurfaceFlinger's early wakeup timing should be active.
     */
    public void setEarlyWakeup(boolean inEarlyWakeUp) {
        if (mInEarlyWakeUp == inEarlyWakeUp) {
            return;
        }
        try (SurfaceControl.Transaction transaction = createTransaction()) {
            setEarlyWakeup(transaction, inEarlyWakeUp);
            transaction.apply();
        }
    }

    /**
     * Sets the early wakeup state.
     *
     * @param transaction transaction to apply to.
     * @param start whether to start or end the early wakeup.
     */
    protected void setEarlyWakeup(@NonNull SurfaceControl.Transaction transaction, boolean start) {
        if (mInEarlyWakeUp == start) {
            return;
        }
        Log.d(TAG, "setEarlyWakeup: " + start);
        if (start) {
//            Trace.instantForTrack(TRACE_TAG_APP, TAG, "notifyRendererForGpuLoadUp");
//            mLauncher.getRootView().getViewRootImpl().notifyRendererForGpuLoadUp("applyBlur");
//            transaction.setEarlyWakeupStart();
        } else {
//            transaction.setEarlyWakeupEnd();
        }
        mInEarlyWakeUp = start;
    }

    /** @return {@code true} if the workspace should be blurred. */
    @VisibleForTesting
    public boolean blurWorkspaceDepthTargets() {
        // RenderEffect / createBlurEffect require API 31+.
        if (!Utilities.ATLEAST_S) {
            return false;
        }
        StateManager<LauncherState, Launcher> stateManager = mLauncher.getStateManager();
        LauncherState settledState = stateManager.getState();

        // Stuck-blur bug: AllAppsState.shouldBlurWorkspace(NORMAL) is true during close, and a
        // skipped/interrupted apply can leave RenderEffect on workspace/hotseat icons after home
        // is settled. Always clear once we are on NORMAL with no active transition, or depth is 0.
        if (!Flags.allAppsBlur()
                || mDepth <= 0f
                || mCurrentDepthBlur <= 0
                || (settledState == LauncherState.NORMAL && !stateManager.isInTransition())) {
            clearWorkspaceRenderEffects();
            return false;
        }

        LauncherState targetState = stateManager.getTargetState() != null
                ? stateManager.getTargetState() : settledState;
        // Only blur workspace if the current state wants to blur based on the target state.
        if (!stateManager.getCurrentStableState().shouldBlurWorkspace(targetState)) {
            clearWorkspaceRenderEffects();
            return false;
        }

        RenderEffect blurEffect = RenderEffect.createBlurEffect(
                mCurrentDepthBlur, mCurrentDepthBlur, Shader.TileMode.DECAL);
        mLauncher.getDepthBlurTargets().forEach(target -> target.setRenderEffect(blurEffect));
        return true;
    }

    /**
     * Clears {@link RenderEffect} from workspace/hotseat. Public so callers can drop a stuck
     * icon blur without going through SurfaceControl apply.
     */
    public void clearWorkspaceRenderEffects() {
        if (!Utilities.ATLEAST_S) {
            return;
        }
        mLauncher.getDepthBlurTargets().forEach(target -> {
            target.setRenderEffect(null);
            target.invalidate();
        });
    }

    private void setDepth(float depth) {
        depth = Utilities.boundToRange(depth, 0, 1);
        // Depth of the Launcher state we are in or transitioning to.
        float targetStateDepth = mLauncher.getStateManager().getState().getDepth(mLauncher);

        float depthF;
        if (depth == targetStateDepth) {
            // Always apply the target state depth.
            depthF = depth;
        } else {
            // Round out the depth to dedupe frequent, non-perceptable updates
            int depthI = (int) (depth * 256);
            depthF = depthI / 256f;
        }
        if (Float.compare(mDepth, depthF) == 0) {
            // Depth is unchanged, but a previous apply may have returned early (invalid surface)
            // leaving blur stuck. Force a re-apply when clearing.
            if (depthF == 0f && mCurrentDepthBlur != 0) {
                applyDepthAndBlur();
            }
            return;
        }
        mDepth = depthF;
        applyDepthAndBlur();
    }

    /**
     * Sets the lowest surface that should not be blurred.
     * <p>
     * Blur is applied to below {@link #mBaseSurfaceOverride}. When set to {@code null}, blur is
     * applied to below {@link #mBaseSurface}.
     * </p>
     */
    public void setBaseSurfaceOverride(@Nullable SurfaceControl baseSurfaceOverride,
            boolean applyOnDraw) {
        if (mBaseSurfaceOverride != baseSurfaceOverride) {
            boolean applyImmediately = mBaseSurfaceOverride != null && baseSurfaceOverride == null
                    && !applyOnDraw;
            mBaseSurfaceOverride = baseSurfaceOverride;
            Log.d(TAG, "setBaseSurfaceOverride: applying blur behind leash " + baseSurfaceOverride);
            SurfaceControl.Transaction transaction = setupBlurSurface();
            applyDepthAndBlur(transaction, applyImmediately, /* skipSimilarBlur */ false);
        }
    }

    private @Nullable SurfaceControl.Transaction setupBlurSurface() {
        SurfaceControl.Transaction transaction = null;
        if (mBaseSurface != null && mBaseSurfaceOverride != null) {
            transaction = createTransaction().setBackgroundBlurRadius(mBaseSurface, 0)
                    .setOpaque(mBaseSurface, false);
            if (mBlurSurface == null) {
                mBlurSurface = new SurfaceControl.Builder()
                        .setName("Overview Blur")
                        .setHidden(false)
                        .build();
                Log.d(TAG,
                        "setupBlurSurface: creating Overview Blur surface " + mBlurSurface);
                transaction.reparent(mBlurSurface, mBaseSurface);
                Log.d(TAG,
                        "setupBlurSurface: reparenting " + mBlurSurface + " to " + mBaseSurface);
            }
            transaction.setRelativeLayer(mBlurSurface, mBaseSurfaceOverride, -1);
            Log.d(TAG, "setupBlurSurface: relayering to leash " + mBaseSurfaceOverride);
        } else if (mBlurSurface != null) {
            Log.d(TAG, "setupBlurSurface: removing blur surface " + mBlurSurface);
            transaction = createTransaction().remove(mBlurSurface);
            mBlurSurface = null;
        }
        return transaction;
    }

    /**
     * Sets the specified app target surface to apply the blur to.
     */
    protected void setBaseSurface(SurfaceControl baseSurface) {
        if (mBaseSurface != baseSurface || mWaitingOnSurfaceValidity) {
            mBaseSurface = baseSurface;
            Log.d(TAG, "setSurface:\n\tmWaitingOnSurfaceValidity: " + mWaitingOnSurfaceValidity
                    + "\n\tmBaseSurface: " + mBaseSurface);
            SurfaceControl.Transaction transaction = null;
            if (enableOverviewBackgroundWallpaperBlur()) {
                transaction = setupBlurSurface();
            }
            applyDepthAndBlur(transaction, /* applyImmediately */ false,
                    /* skipSimilarBlur */ false);
        }
    }

    /**
     * Maps depth values to blur amounts as a percentage of the max blur.
     * The blur percentage grows linearly with depth, and maxes out at 30% depth.
     */
    private static float mapDepthToBlur(float depth) {
        return Interpolators.clampToProgress(depth, 0, 0.3f);
    }
    private SurfaceControl.Transaction createTransaction() {
        return new SurfaceControl.Transaction();
    }
}
