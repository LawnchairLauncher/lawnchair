/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.theme.blur;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewRootImpl;
import android.view.ViewTreeObserver;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.launcher3.views.BaseDragLayer;

import java.util.ArrayList;

import app.lawnchair.blur.GlassBlurConfig;
import app.lawnchair.blur.GlassBlurKt;
import app.lawnchair.blur.GlassNoise;
import app.lawnchair.blur.GlassPowerSave;

/**
 * A {@link GradientDrawable} that is frosted glass: it blurs whatever is behind the launcher
 * window (the wallpaper or the app below) inside its own shape, like the iOS dock or HyperOS.
 *
 * <p>It is a drop-in replacement for the flat background drawables resolved from
 * {@code DrawableTokens}. Code that sets its color, corner radius or bounds, including folder
 * animations, keeps working: the color becomes the glass tint and the shape becomes the blur
 * region.
 *
 * <p>The blur is done by SurfaceFlinger through {@link BackgroundBlurDrawable}, the mechanism
 * SystemUI uses for its panels. Nothing is captured or blurred in the app. The compositor only
 * blurs rounded rectangles, so custom shapes use several regions inside the shape (see
 * {@link GlassShapeFit}); it blurs the window once for all of them.
 */
public class GlassDrawable extends GradientDrawable {
    private static final String TAG = "GlassDrawable";

    private static volatile boolean sLiquidActive;

    /** Whether the glass made last is liquid glass. */
    public static boolean isLiquidActive() {
        return LiquidGlass.isOn();
    }

    private final GlassBlurConfig mConfig;
    private final int mBlurRadiusPx;

    private final ArrayList<BackgroundBlurDrawable> mBlurs = new ArrayList<>();
    @Nullable private ViewRootImpl mBlurRoot;
    @Nullable private View mBlurHost;
    private boolean mBlurFailed;

    private int mTintColor = Color.WHITE;
    private int mAlpha = 255;
    /** Fade of the whole surface, see {@link #setFade}. */
    private float mFade = 1f;
    /** Where the canvas origin sits in the host, for hosts that translate before drawing. */
    private float mHostOffsetX;
    private float mHostOffsetY;

    private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    @Nullable private final Paint mGrainPaint;
    // Liquid glass layers, null for standard blur.
    @Nullable private final Paint mLumaPaint;
    @Nullable private final Paint mGlossPaint;
    @Nullable private final Paint mGlowPaint;
    @Nullable private final Paint mRimPaint;
    @Nullable private final Paint mSpecPaint;
    private final float mDensity;
    private final RectF mBoundsF = new RectF();
    private float mGlowWidth = -1f;
    private final Path mPath = new Path();
    private final RectF mRectF = new RectF();
    private final Rect mClip = new Rect();
    private final Rect mRegion = new Rect();
    private final Rect mSubRegion = new Rect();
    private final Rect mShaderRegion = new Rect();
    private final float[] mRadii = new float[8];

    /** Optional exact shape for the tint, grain and rim, in drawable coordinates. */
    @Nullable private Path mShapePath;
    /** Optional shape in a 1 x 1 box, scaled to the bounds when drawn. */
    @Nullable private Path mUnitShape;
    private final Path mScaledShape = new Path();
    private final Rect mScaledFor = new Rect();
    private final Matrix mMatrix = new Matrix();
    /** Optional blur regions in fractions of the bounds, {@link GlassShapeFit#STRIDE} values each. */
    @Nullable private float[] mRegions;

    /** Whether to also blur the launcher's own content behind this surface (icons, widgets). */
    private boolean mBlurWindowContent;
    /** Whether to draw a slice of the launcher's blurred wallpaper when it is ready. */
    private boolean mUseHomeBackdrop;
    @Nullable private RenderNode mBackdrop;
    @Nullable private RenderEffect mBackdropEffect;
    private boolean mBackdropFailed;
    private final Matrix mSourceMatrix = new Matrix();
    private final ArrayList<View> mSources = new ArrayList<>();
    private final java.util.Set<View> mGlassTree =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Views that draw a compositor blur region. Their display lists must not be replayed inside
     * another glass surface: the region's position would be reported in the wrong coordinates and
     * the blur would jump around the screen.
     */
    private static final java.util.Map<View, Integer> sGlassHosts = new java.util.WeakHashMap<>();

    /**
     * Views that glass never blurs into itself, such as a sheet's scrim: it's there to tint what
     * is around the sheet, and inside a translucent sheet it would show up as a haze.
     */
    private static final java.util.Set<View> sBackdropExcluded =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** Leaves {@code view} out of the content that glass surfaces above it blur. */
    public static void excludeFromBackdrop(@NonNull View view) {
        sBackdropExcluded.add(view);
    }

    /** Whether {@code view} was left out with {@link #excludeFromBackdrop}. */
    public static boolean isExcludedFromBackdrop(@NonNull View view) {
        return sBackdropExcluded.contains(view);
    }

    /**
     * Every view that has drawn compositor glass, whether or not blur was available, for
     * {@link #invalidateGlassHosts}. Separate from {@link #sGlassHosts}, which only holds views
     * with live blur regions. Weak, so dropped views are forgotten.
     */
    private static final java.util.Set<View> sAvailabilityHosts =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    public GlassDrawable(@NonNull GlassBlurConfig config, float density) {
        mConfig = config;
        sLiquidActive = config.getLiquidGlass();
        mDensity = density;
        mBlurRadiusPx = Math.round(config.getRadiusDp() * density);
        if (config.getTextureIntensity() > 0f) {
            mGrainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mGrainPaint.setShader(new BitmapShader(GlassNoise.INSTANCE.getBitmap(),
                    Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            mGrainPaint.setAlpha(Math.round(Math.min(1f, config.getTextureIntensity()) * 255));
        } else {
            mGrainPaint = null;
        }
        if (config.getLiquidGlass()) {
            // A light frosted fill, so the glass reads bright over any wallpaper.
            mLumaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mLumaPaint.setColor(Color.argb(36, 255, 255, 255));
            mGlossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mGlowPaint.setStyle(Paint.Style.STROKE);
            // A faint edge line, not a border; the corners get a specular highlight on top.
            mRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mRimPaint.setStyle(Paint.Style.STROKE);
            mRimPaint.setColor(Color.argb(34, 255, 255, 255));
            mSpecPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mSpecPaint.setStyle(Paint.Style.STROKE);
        } else {
            mLumaPaint = null;
            mGlossPaint = null;
            mGlowPaint = null;
            mRimPaint = null;
            mSpecPaint = null;
        }
        // The parent's own fill is never drawn; this class draws the tint itself.
        super.setColor(Color.TRANSPARENT);
    }

    /**
     * {@link GradientDrawable#getCornerRadii()}, or null when only a single corner radius is
     * set. Up to API 29 the platform method throws instead of returning null in that case.
     */
    @Nullable
    private static float[] cornerRadiiOf(@NonNull GradientDrawable drawable) {
        try {
            return drawable.getCornerRadii();
        } catch (NullPointerException e) {
            return null;
        }
    }

    /** Copies the shape of a resolved token drawable, so the glass keeps its corners. */
    public void copyShapeFrom(@NonNull GradientDrawable source) {
        setShape(source.getShape());
        float[] radii = cornerRadiiOf(source);
        if (radii != null) {
            setCornerRadii(radii);
        } else {
            setCornerRadius(source.getCornerRadius());
        }
        ColorStateList color = source.getColor();
        if (color != null) setColor(color.getDefaultColor());
    }

    /**
     * Uses {@code path}, in drawable coordinates, for the tint, grain and rim instead of the
     * rounded rectangle. The blur still follows the corner radius or {@link #setBlurRegions}.
     */
    public void setShapePath(@Nullable Path path) {
        mShapePath = path;
        invalidateSelf();
    }

    /** Like {@link #setShapePath} for a path in a 1 x 1 box, scaled to the bounds when drawn. */
    public void setUnitShapePath(@Nullable Path path) {
        mUnitShape = path;
        mScaledFor.setEmpty();
        invalidateSelf();
    }

    /**
     * Blur regions inside the shape, {@link GlassShapeFit#STRIDE} values each, as fractions of
     * the bounds. Null blurs the rounded rectangle from the bounds and corner radius.
     */
    public void setBlurRegions(@Nullable float[] regions) {
        mRegions = regions;
        invalidateSelf();
    }

    /**
     * The compositor blur only sees what is behind the launcher window: the wallpaper. With this
     * on, the launcher views drawn before this surface (workspace icons, widgets, the drawer) are
     * blurred into it too, for surfaces that float over them such as popups and folders.
     */
    public void setBlurWindowContent(boolean blur) {
        mBlurWindowContent = blur;
        invalidateSelf();
    }

    @Override
    public void setColor(int argb) {
        // The surface's own color and opacity are the tint, so glass follows each component's
        // defaults and settings. The opacity is capped when blurring so the blur shows through.
        mTintColor = argb;
        invalidateSelf();
    }

    @Override
    public void setColor(@Nullable ColorStateList colors) {
        if (colors != null) setColor(colors.getDefaultColor());
    }

    /** The tint set through {@link #setColor}; the parent's own fill stays transparent. */
    @Nullable
    @Override
    public ColorStateList getColor() {
        return ColorStateList.valueOf(mTintColor);
    }

    /**
     * Fades the whole glass surface (blur, tint, grain and Liquid layers) without touching the
     * host view's content, for backgrounds that hide while their view stays visible.
     */
    public void setFade(float fade) {
        fade = Math.max(0f, Math.min(1f, fade));
        if (mFade == fade) return;
        mFade = fade;
        syncBlurAlpha();
        invalidateSelf();
    }

    /** Removes the compositor blur regions now, for a drawable that is replaced or reparented. */
    public void release() {
        releaseBlur();
    }

    /** Scales the tint only, like a background opacity setting. The blur follows the view. */
    @Override
    public void setAlpha(int alpha) {
        mAlpha = alpha;
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return mAlpha;
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    /**
     * Redraws every view with compositor glass, for when the system turns window blur off or on
     * (battery saver). Each draw then picks the blur or the plain tint again.
     */
    public static void invalidateGlassHosts() {
        java.util.Set<View> hosts = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        hosts.addAll(sGlassHosts.keySet());
        hosts.addAll(sAvailabilityHosts);
        for (View host : hosts) {
            if (host != null) host.invalidate();
        }
    }

    /** The view this drawable is drawn into, found through the callback chain. */
    @Nullable
    private View findHost() {
        Callback cb = getCallback();
        while (cb instanceof Drawable) {
            cb = ((Drawable) cb).getCallback();
        }
        return cb instanceof View ? (View) cb : null;
    }

    /** Makes sure there are {@code count} blur regions for {@code host}'s window, or returns false. */
    private boolean ensureBlurs(@Nullable View host, int count) {
        if (mBlurFailed || host == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return false;
        }
        ViewRootImpl root = host.getViewRootImpl();
        if (root == null) return false;
        if (mBlurRoot != root || mBlurHost != host) {
            releaseBlur();
            mBlurRoot = root;
            mBlurHost = host;
            sGlassHosts.merge(host, 1, Integer::sum);
            host.addOnAttachStateChangeListener(mAttachListener);
            host.getViewTreeObserver().addOnPreDrawListener(mPreDrawListener);
        }
        try {
            while (mBlurs.size() < count) {
                BackgroundBlurDrawable blur = root.createBackgroundBlurDrawable();
                blur.setBlurRadius(mBlurRadiusPx);
                blur.setColor(Color.TRANSPARENT);
                mBlurs.add(blur);
            }
        } catch (Throwable t) {
            // Hidden API missing or blocked on this ROM. Use the tint only, and stop trying.
            Log.w(TAG, "System blur unavailable", t);
            mBlurFailed = true;
            releaseBlur();
            return false;
        }
        while (mBlurs.size() > count) {
            hide(mBlurs.remove(mBlurs.size() - 1));
        }
        return true;
    }

    /**
     * The blur region lives in the compositor and doesn't see view alpha. Alpha animations don't
     * redraw this drawable, so the regions' alpha is updated before every frame instead.
     */
    private final ViewTreeObserver.OnPreDrawListener mPreDrawListener = () -> {
        syncBlurAlpha();
        return true;
    };

    private final View.OnAttachStateChangeListener mAttachListener =
            new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(@NonNull View v) { }

                @Override
                public void onViewDetachedFromWindow(@NonNull View v) {
                    releaseBlur();
                }
            };

    private void syncBlurAlpha() {
        if (mBlurs.isEmpty() || mBlurHost == null) return;
        int alpha = Math.round(255 * visibleAlpha(mBlurHost) * mFade);
        for (int i = 0; i < mBlurs.size(); i++) mBlurs.get(i).setAlpha(alpha);
    }

    private static void hide(@NonNull BackgroundBlurDrawable blur) {
        blur.setAlpha(0);
        blur.setVisible(false, false);
    }

    /**
     * Removes the blur regions from the compositor. Regions only leave the window's list when
     * their alpha is 0 or they are hidden, so a dropped drawable would otherwise blur forever.
     */
    private void releaseBlur() {
        for (int i = 0; i < mBlurs.size(); i++) hide(mBlurs.get(i));
        mBlurs.clear();
        if (mBackdrop != null) mBackdrop.discardDisplayList();
        if (mBlurHost != null) {
            sGlassHosts.computeIfPresent(mBlurHost, (v, n) -> n > 1 ? n - 1 : null);
            mBlurHost.removeOnAttachStateChangeListener(mAttachListener);
            ViewTreeObserver vto = mBlurHost.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnPreDrawListener(mPreDrawListener);
        }
        mBlurRoot = null;
        mBlurHost = null;
    }

    /** Hidden views and replaced backgrounds call this; drop the blur regions with them. */
    @Override
    public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (!visible) releaseBlur();
        return changed;
    }

    /**
     * The compositor blur doesn't know about view alpha. Multiply the alpha of the host and its
     * parents so the blur fades with popups, sheets and folders.
     */
    private static float visibleAlpha(@NonNull View host) {
        float alpha = 1f;
        View view = host;
        while (view != null && alpha > 0f) {
            alpha *= view.getAlpha();
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return alpha;
    }

    private static boolean isWindowBlurEnabled(@NonNull View host) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false;
        WindowManager wm = host.getContext().getSystemService(WindowManager.class);
        return wm != null && wm.isCrossWindowBlurEnabled();
    }

    private float[] resolveRadii(float maxRadius) {
        float[] radii = cornerRadiiOf(this);
        if (radii != null) {
            for (int i = 0; i < 8; i++) mRadii[i] = Math.min(radii[i], maxRadius);
        } else {
            float r = Math.min(getCornerRadius(), maxRadius);
            for (int i = 0; i < 8; i++) mRadii[i] = r;
        }
        return mRadii;
    }

    /**
     * The canvas origin's position in the host view, for hosts that translate the canvas before
     * drawing this, such as a CellLayout drawing a delegated folder preview in its cell. The
     * wallpaper slice is shifted back so it lines up with the wallpaper behind.
     */
    public void setHostOffset(float x, float y) {
        mHostOffsetX = x;
        mHostOffsetY = y;
    }

    /**
     * For surfaces over the home wallpaper: blurs the wallpaper by drawing a slice of the
     * {@link HomeBackdrop}, so the compositor doesn't have to. See {@link #setUseHomeBackdrop}.
     */
    public void setUseHomeBackdrop(boolean use) {
        mUseHomeBackdrop = use;
        invalidateSelf();
    }

    /** {@link #drawHomeBackdrop} results. */
    private static final int HOME_NONE = 0;
    private static final int HOME_DRAWN = 1;
    private static final int HOME_WAITING = 2;

    /**
     * Draws the backdrop slice. Returns {@link #HOME_DRAWN} when it drew, {@link #HOME_WAITING}
     * when the surface should show its plain tint until the backdrop loads, or
     * {@link #HOME_NONE} when the compositor blur should be used instead.
     */
    private int drawHomeBackdrop(@NonNull Canvas canvas, @NonNull Path shape) {
        if (!mUseHomeBackdrop || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !isVisible()) {
            return HOME_NONE;
        }
        HomeBackdrop backdrop = HomeBackdrop.current();
        View host = findHost();
        if (backdrop == null || host == null) return HOME_NONE;
        if (GlassPowerSave.isOn(host.getContext())) {
            // Battery saver: the plain tint, like the compositor path. Redrawn when it ends.
            // Without compositor blur, the copy is drawn anyway; it is the only blur there is.
            backdrop.awaitLoad(host);
            return HOME_NONE;
        }
        if (backdrop.isLoading() && !backdrop.isReady()) {
            // Wait for the first load (about a second) with the tint only. A compositor region
            // made now and dropped later keeps the window's blur machinery busy every frame.
            backdrop.awaitLoad(host);
            if (!canvas.isHardwareAccelerated()) return HOME_NONE;
            // Regions from before (a delegated folder preview, say) would blur under the tint.
            if (mBlurHost != null || !mBlurs.isEmpty()) releaseBlur();
            return HOME_WAITING;
        }
        if (!backdrop.drawSlice(canvas, host, shape, mFade, mHostOffsetX, mHostOffsetY)) {
            return HOME_NONE;
        }
        // Compositor regions from before the backdrop was ready would still blur.
        if (mBlurHost != null || !mBlurs.isEmpty()) releaseBlur();
        return HOME_DRAWN;
    }

    /**
     * Without compositor blur (API 29 and 30, window blur unsupported or turned off, or the hidden
     * API blocked), blurs with the launcher's own copy of the wallpaper ({@link HomeBackdrop}) and,
     * for surfaces over launcher content, a blur of that content: RenderEffect on API 31+,
     * blur-engine's backend on 29 and 30 ({@link ContentBackdrop}). Returns false when that isn't
     * possible either (battery saver, no wallpaper access, a live wallpaper); the surface then
     * shows its plain tint.
     */
    private boolean drawFallback(@NonNull Canvas canvas, @NonNull Path shape) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !isVisible()
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        View host = findHost();
        if (host == null) return false;
        Context context = host.getContext();
        boolean fallback = GlassBlurKt.useGlassFallback(context)
                || (mBlurFailed && !GlassPowerSave.isOn(context));
        if (!fallback) return false;
        HomeBackdrop backdrop = HomeBackdrop.current();
        if (backdrop == null) return false;
        if (!backdrop.isReady()) {
            // Redrawn when it loads.
            backdrop.awaitLoad(host);
            return false;
        }
        if (!backdrop.drawSlice(canvas, host, shape, mFade, mHostOffsetX, mHostOffsetY)) {
            return false;
        }
        if (mBlurWindowContent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                drawBackdrop(canvas, shape);
            } else {
                View top = findFloatingTop(host);
                ContentBackdrop content = top == null ? null
                        : ContentBackdrop.get(context, mBlurRadiusPx);
                if (content != null) {
                    content.drawSlice(canvas, host, top, shape, mFade, mHostOffsetX,
                            mHostOffsetY);
                }
            }
        }
        return true;
    }

    /** The drag layer child that holds {@code host}, such as a popup or folder, or null. */
    @Nullable
    private static View findFloatingTop(@NonNull View host) {
        View top = host;
        ViewParent parent = host.getParent();
        while (parent instanceof View && !(parent instanceof BaseDragLayer)) {
            top = (View) parent;
            parent = parent.getParent();
        }
        return parent instanceof BaseDragLayer ? top : null;
    }

    /** Draws the compositor blur. Returns false when it isn't available on this canvas. */
    private boolean drawBlur(@NonNull Canvas canvas, @NonNull Rect bounds, float[] radii) {
        View host = findHost();
        // Registered before the availability check, so a surface first drawn while window blur
        // is off (battery saver) still redraws with blur when it comes back.
        if (host != null && canvas.isHardwareAccelerated()) sAvailabilityHosts.add(host);
        // Drag previews, widget previews and screenshots draw into bitmaps. The compositor blur
        // only exists on the window's hardware canvas, so those get the tint only.
        if (!isVisible() || !canvas.isHardwareAccelerated() || host == null
                || !isWindowBlurEnabled(host)) {
            return false;
        }
        float[] regions = mRegions;
        int count = regions == null ? 1 : regions.length / GlassShapeFit.STRIDE;
        if (!ensureBlurs(host, count)) return false;
        syncBlurAlpha();

        if (regions == null) {
            BackgroundBlurDrawable blur = mBlurs.get(0);
            blur.setBounds(mRegion);
            // GradientDrawable radii run TL, TR, BR, BL; the blur takes TL, TR, BL, BR.
            blur.setCornerRadius(radii[0], radii[2], radii[6], radii[4]);
            blur.draw(canvas);
            return true;
        }

        float w = bounds.width();
        float h = bounds.height();
        float scale = Math.min(w, h);
        for (int i = 0; i < count; i++) {
            int o = i * GlassShapeFit.STRIDE;
            mSubRegion.set(
                    bounds.left + Math.round(regions[o] * w),
                    bounds.top + Math.round(regions[o + 1] * h),
                    bounds.left + Math.round(regions[o + 2] * w),
                    bounds.top + Math.round(regions[o + 3] * h));
            BackgroundBlurDrawable blur = mBlurs.get(i);
            // Regions outside the visible clip are not drawn, which removes them for this frame.
            if (!mSubRegion.intersect(mRegion)) continue;
            float max = Math.min(mSubRegion.width(), mSubRegion.height()) / 2f;
            blur.setBounds(mSubRegion);
            blur.setCornerRadius(
                    Math.min(regions[o + 4] * scale, max),
                    Math.min(regions[o + 5] * scale, max),
                    Math.min(regions[o + 6] * scale, max),
                    Math.min(regions[o + 7] * scale, max));
            blur.draw(canvas);
        }
        return true;
    }

    /**
     * Draws a blurred copy of the launcher views that are drawn before this surface. The blur
     * region above cut a hole in the window, so without this those views would vanish behind
     * the glass and only the wallpaper would show. The views' display lists are referenced, not
     * re-recorded, like {@code GhostView} does, so the copy stays live and cheap to record.
     */
    private void drawBackdrop(@NonNull Canvas canvas, @NonNull Path shape) {
        if (mBackdropFailed || !(canvas instanceof RecordingCanvas)
                || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        // The fallback draws this without compositor regions, so without a registered host.
        View host = mBlurHost != null ? mBlurHost : findHost();
        if (host == null) return;
        try {
            collectSources(host);
            if (mSources.isEmpty()) return;
            if (mBackdrop == null) {
                mBackdrop = new RenderNode("GlassBackdrop");
                mBackdropEffect = RenderEffect.createBlurEffect(
                        mBlurRadiusPx, mBlurRadiusPx, Shader.TileMode.CLAMP);
                mBackdrop.setRenderEffect(mBackdropEffect);
            }
            // Record a margin around the glass so the blur has real content at its edges.
            int pad = mBlurRadiusPx * 2;
            int left = mRegion.left - pad;
            int top = mRegion.top - pad;
            mBackdrop.setPosition(left, top, mRegion.right + pad, mRegion.bottom + pad);
            collectGlassTree();
            RecordingCanvas rc = mBackdrop.beginRecording();
            try {
                rc.translate(-left, -top);
                for (int i = 0; i < mSources.size(); i++) {
                    drawSource(rc, host, mSources.get(i));
                }
            } finally {
                mBackdrop.endRecording();
            }
            int save = canvas.save();
            canvas.clipPath(shape);
            ((RecordingCanvas) canvas).drawRenderNode(mBackdrop);
            canvas.restoreToCount(save);
        } catch (Throwable t) {
            // Hidden API missing on this ROM: keep the wallpaper blur only.
            Log.w(TAG, "Window content blur unavailable", t);
            mBackdropFailed = true;
        }
    }

    /** Every glass host and its ancestors, so drawing can step around them. */
    private void collectGlassTree() {
        mGlassTree.clear();
        for (View glassHost : sGlassHosts.keySet()) {
            if (glassHost == null || !glassHost.isAttachedToWindow()) continue;
            View v = glassHost;
            while (v != null && mGlassTree.add(v)) {
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
        }
    }

    /**
     * Draws {@code v} into the backdrop. Subtrees without glass are drawn whole from their display
     * list. Subtrees with glass are drawn child by child, and glass hosts that aren't groups are
     * left out, because their blur region can't be separated from the rest of their drawing.
     */
    private void drawSource(@NonNull RecordingCanvas rc, @NonNull View host, @NonNull View v) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0f) return;
        if (!mGlassTree.contains(v)) {
            // Map the view's parent space into this host's local space; drawing the view's
            // node then applies the view's own position and transform.
            mSourceMatrix.reset();
            View parent = (View) v.getParent();
            parent.transformMatrixToGlobal(mSourceMatrix);
            // The parent draws its children scrolled (workspace pages); the global transform
            // above leaves the parent's own scroll out.
            mSourceMatrix.preTranslate(-parent.getScrollX(), -parent.getScrollY());
            host.transformMatrixToLocal(mSourceMatrix);
            rc.save();
            rc.concat(mSourceMatrix);
            rc.drawRenderNode(v.updateDisplayListIfDirty());
            rc.restore();
            return;
        }
        if (v instanceof GlassBackdropContent) {
            // The view's own canvas content, which isn't part of any child.
            mSourceMatrix.reset();
            v.transformMatrixToGlobal(mSourceMatrix);
            // A view's own content is drawn after its scroll, which the transform leaves out.
            mSourceMatrix.preTranslate(-v.getScrollX(), -v.getScrollY());
            host.transformMatrixToLocal(mSourceMatrix);
            rc.save();
            rc.concat(mSourceMatrix);
            ((GlassBackdropContent) v).drawGlassBackdropContent(rc);
            rc.restore();
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                drawSource(rc, host, group.getChildAt(i));
            }
        }
    }

    /**
     * The visible siblings drawn before this surface's top-level view in the drag layer, which
     * is where popups, folders and sheets live. Never includes an ancestor of the host, so a
     * surface can't draw itself.
     */
    private void collectSources(@NonNull View host) {
        mSources.clear();
        View top = host;
        ViewParent parent = host.getParent();
        while (parent instanceof View && !(parent instanceof BaseDragLayer)) {
            top = (View) parent;
            parent = parent.getParent();
        }
        if (!(parent instanceof BaseDragLayer)) return;
        ViewGroup layer = (ViewGroup) parent;
        int index = layer.indexOfChild(top);
        for (int i = 0; i < index; i++) {
            View child = layer.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getAlpha() > 0f
                    && child.getWidth() > 0 && child.getHeight() > 0
                    && !sBackdropExcluded.contains(child)) {
                mSources.add(child);
            }
        }
    }

    @NonNull
    private Path resolveShape(@NonNull Rect bounds, float[] radii) {
        if (mShapePath != null) return mShapePath;
        if (mUnitShape != null) {
            if (!bounds.equals(mScaledFor)) {
                mScaledFor.set(bounds);
                mMatrix.setScale(bounds.width(), bounds.height());
                mMatrix.postTranslate(bounds.left, bounds.top);
                mUnitShape.transform(mMatrix, mScaledShape);
            }
            return mScaledShape;
        }
        mPath.reset();
        mPath.addRoundRect(mRectF, radii, Path.Direction.CW);
        return mPath;
    }

    /** Brightness of this glass over a background of brightness {@code behind}. */
    float backgroundLuminance(float behind) {
        float own = (0.299f * Color.red(mTintColor) + 0.587f * Color.green(mTintColor)
                + 0.114f * Color.blue(mTintColor)) / 255f;
        float tint = Math.min(Color.alpha(mTintColor) / 255f * (mAlpha / 255f),
                mConfig.getMaxOpacity());
        float result = behind + (own - behind) * tint;
        return mConfig.getLiquidGlass() ? result + (1f - result) * 0.17f : result;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;
        if (mFade <= 0f) {
            // Faded out: the regions' alpha is 0, so the compositor drops them.
            syncBlurAlpha();
            return;
        }

        // The compositor blur ignores canvas clips. Follow the clip by hand so reveal
        // animations (folders) don't show a blurred rectangle outside the visible shape.
        mRegion.set(bounds);
        if (canvas.getClipBounds(mClip) && !mRegion.intersect(mClip)) return;
        float maxRadius = Math.min(mRegion.width(), mRegion.height()) / 2f;
        float[] radii = resolveRadii(maxRadius);

        mRectF.set(mRegion);
        Path shape = resolveShape(bounds, radii);
        // The launcher's own blurred wallpaper is far cheaper than a compositor blur region.
        // While it loads, the surface shows its plain tint and no glass layers.
        int home = drawHomeBackdrop(canvas, shape);
        boolean blurring;
        if (home == HOME_DRAWN) {
            blurring = true;
        } else if (home == HOME_WAITING) {
            blurring = false;
        } else if (drawBlur(canvas, bounds, radii)) {
            blurring = true;
            if (mBlurWindowContent) drawBackdrop(canvas, shape);
        } else {
            // No compositor blur: the launcher's own copies, or the plain tint.
            blurring = drawFallback(canvas, shape);
        }

        // Without blur (bitmap canvas, window blurs off) the surface looks exactly like its default.
        float tint = Color.alpha(mTintColor) / 255f * (mAlpha / 255f);
        if (blurring) tint = Math.min(tint, mConfig.getMaxOpacity());
        mTintPaint.setColor(mTintColor);
        // View alpha is applied by the view's RenderNode; it must not be baked in here, because
        // alpha animations don't redraw this drawable.
        mTintPaint.setAlpha(Math.round(tint * mFade * 255));
        canvas.drawPath(shape, mTintPaint);

        // Grain and Liquid layers belong to the glass; without blur the default look stays.
        boolean layers = blurring && (mGrainPaint != null || mRimPaint != null);
        if (!layers) return;
        int save = mFade < 1f
                ? canvas.saveLayerAlpha(mRectF, Math.round(mFade * 255))
                : canvas.save();
        if (mGrainPaint != null) {
            canvas.drawPath(shape, mGrainPaint);
        }
        if (mRimPaint != null) {
            drawLiquid(canvas, shape, bounds);
        }
        canvas.restoreToCount(save);
    }

    /**
     * Liquid glass on top of the blur, like iOS and HyperOS glass tiles: a light frosted fill, a
     * soft gloss at the top, a luminous band along the inside of the edge as if light bends
     * through a thick lens, and a crisp rim that is brightest at the top-left and bottom-right.
     * The compositor only blurs, so refraction and saturation are suggested by these layers.
     */
    private void drawLiquid(@NonNull Canvas canvas, @NonNull Path shape, @NonNull Rect bounds) {
        if (mLumaPaint == null || mGlossPaint == null || mGlowPaint == null || mRimPaint == null
                || mSpecPaint == null) {
            return;
        }
        mBoundsF.set(bounds);
        float min = Math.min(mBoundsF.width(), mBoundsF.height());
        float glow = Math.min(6f * mDensity, min * 0.12f);
        float rim = Math.max(0.6f * mDensity, Math.min(1f * mDensity, min * 0.03f));

        // Shaders follow the drawable's bounds, which only change on layout or animation.
        if (!bounds.equals(mShaderRegion)) {
            mShaderRegion.set(bounds);
            float l = mBoundsF.left;
            float t = mBoundsF.top;
            float r = mBoundsF.right;
            float b = mBoundsF.bottom;
            mGlossPaint.setShader(new LinearGradient(l, t, l, t + mBoundsF.height() * 0.4f,
                    Color.argb(34, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            // The inner glow is a little brighter at the top, where light enters.
            mGlowPaint.setShader(new LinearGradient(l, t, l, b,
                    Color.argb(64, 255, 255, 255), Color.argb(30, 255, 255, 255),
                    Shader.TileMode.CLAMP));
            // Speculars sit on the top-left and bottom-right corners and fade out along the edge,
            // sized by the short side so long pills don't turn into a white frame.
            float spec = min * 0.9f;
            mSpecPaint.setShader(new ComposeShader(
                    new RadialGradient(l, t, spec, Color.argb(170, 255, 255, 255),
                            Color.TRANSPARENT, Shader.TileMode.CLAMP),
                    new RadialGradient(r, b, spec, Color.argb(110, 255, 255, 255),
                            Color.TRANSPARENT, Shader.TileMode.CLAMP),
                    PorterDuff.Mode.ADD));
        }

        canvas.drawPath(shape, mLumaPaint);
        canvas.drawPath(shape, mGlossPaint);

        // Strokes are centred on the outline, so clip them to the inside of the shape.
        int save = canvas.save();
        canvas.clipPath(shape);
        // One blurred stroke: bright at the edge, fading smoothly inward.
        if (mGlowWidth != glow) {
            mGlowWidth = glow;
            mGlowPaint.setStrokeWidth(glow * 1.2f);
            mGlowPaint.setMaskFilter(new BlurMaskFilter(glow * 0.8f, BlurMaskFilter.Blur.NORMAL));
        }
        canvas.drawPath(shape, mGlowPaint);
        mRimPaint.setStrokeWidth(rim * 2f);
        canvas.drawPath(shape, mRimPaint);
        mSpecPaint.setStrokeWidth(rim * 2f);
        canvas.drawPath(shape, mSpecPaint);
        canvas.restoreToCount(save);
    }
}
