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

package app.lawnchair.blur;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.IBinder;
import android.view.Display;
import android.view.SurfaceControl;
import android.util.Log;
import java.lang.reflect.Method;

/**
 * Captures the wallpaper window for the launcher's glass when the compositor can't blur behind
 * it and the wallpaper is live. Shizuku runs it as the shell user, which holds READ_FRAME_BUFFER,
 * the permission IWindowManager.screenshotWallpaper() needs. That call returns the wallpaper
 * layer alone, without the launcher drawn over it.
 *
 * It runs outside the app, so it uses only the framework and reflection.
 */
public class WallpaperCaptureService extends IWallpaperCapture.Stub {

    private static final String TAG = "WallpaperCapture";

    /** Empty captures in a row before the mirror is made again. */
    private static final int MAX_EMPTY_FRAMES = 10;

    private Object mWindowManager;
    private Method mScreenshotWallpaper;

    private Method mCaptureLayers;
    private SurfaceControl mMirror;
    private HardwareBuffer mLastFrame;
    private boolean mFramesUnsupported;
    private int mEmptyFrames;
    private final Rect mCrop = new Rect();

    public WallpaperCaptureService() {
    }

    private void ensureWindowManager() throws ReflectiveOperationException {
        if (mWindowManager != null) return;
        Class<?> serviceManager = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) serviceManager.getMethod("getService", String.class)
                .invoke(null, "window");
        Class<?> stub = Class.forName("android.view.IWindowManager$Stub");
        mWindowManager = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        try {
            mScreenshotWallpaper = mWindowManager.getClass().getMethod("screenshotWallpaper");
        } catch (NoSuchMethodException e) {
            // Only the slow path needs it; frames use the mirror.
            Log.w(TAG, "screenshotWallpaper unavailable", e);
        }
    }

    @Override
    public Bitmap capture(int maxWidth) {
        try {
            ensureWindowManager();
            if (mScreenshotWallpaper == null) return null;
            Bitmap shot = (Bitmap) mScreenshotWallpaper.invoke(mWindowManager);
            if (shot == null) return null;
            // A hardware bitmap can't be scaled or sent as pixels.
            if (shot.getConfig() == Bitmap.Config.HARDWARE) {
                Bitmap copy = shot.copy(Bitmap.Config.ARGB_8888, false);
                shot.recycle();
                shot = copy;
                if (shot == null) return null;
            }
            // Small enough to cross the binder as plain bytes; the launcher blurs it anyway.
            if (maxWidth > 0 && shot.getWidth() > maxWidth) {
                int height = Math.max(1, Math.round(shot.getHeight() * maxWidth / (float) shot.getWidth()));
                Bitmap scaled = Bitmap.createScaledBitmap(shot, maxWidth, height, true);
                if (scaled != shot) shot.recycle();
                shot = scaled;
            }
            return shot;
        } catch (Throwable t) {
            Log.w(TAG, "Wallpaper capture failed", t);
            return null;
        }
    }

    @Override
    public HardwareBuffer captureFrame(int width, int height, float scale) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || mFramesUnsupported) return null;
        try {
            ensureWindowManager();
            if (mCaptureLayers == null) mCaptureLayers = findCaptureLayers();
            if (mMirror == null) {
                // A copy of the wallpaper layer that SurfaceFlinger keeps up to date. It isn't on
                // any display, so the capture needs an explicit crop.
                mMirror = (SurfaceControl) mWindowManager.getClass()
                        .getMethod("mirrorWallpaperSurface", int.class)
                        .invoke(mWindowManager, Display.DEFAULT_DISPLAY);
                if (mMirror == null) return null;
            }
            mCrop.set(0, 0, width, height);
            Object shot = mCaptureLayers.invoke(null, mMirror, mCrop, scale);
            if (shot == null) {
                // A new mirror stays empty until the wallpaper draws again, so keep it a while.
                // Still empty after that, the wallpaper probably changed: make a new one.
                if (++mEmptyFrames >= MAX_EMPTY_FRAMES) releaseMirror();
                return null;
            }
            mEmptyFrames = 0;
            HardwareBuffer buffer = (HardwareBuffer) shot.getClass().getMethod("getHardwareBuffer").invoke(shot);
            // The previous frame was sent by now; the caller holds its own reference.
            if (mLastFrame != null) mLastFrame.close();
            mLastFrame = buffer;
            return buffer;
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "Wallpaper frames unavailable", e);
            mFramesUnsupported = true;
            releaseMirror();
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "Wallpaper frame capture failed", t);
            releaseMirror();
            return null;
        }
    }

    /** captureLayers(SurfaceControl, Rect, float), which moved between classes over releases. */
    private static Method findCaptureLayers() throws NoSuchMethodException {
        String[] owners = {
            "android.window.ScreenCaptureInternal", // API 37
            "android.window.ScreenCapture", // API 34 to 36
            "android.view.SurfaceControl", // API 31 to 33
        };
        for (String owner : owners) {
            try {
                return Class.forName(owner).getMethod("captureLayers", SurfaceControl.class, Rect.class, float.class);
            } catch (ReflectiveOperationException ignored) {
            }
        }
        throw new NoSuchMethodException("captureLayers");
    }

    private void releaseMirror() {
        mEmptyFrames = 0;
        if (mMirror != null) {
            mMirror.release();
            mMirror = null;
        }
    }

    @Override
    public void destroy() {
        releaseMirror();
        System.exit(0);
    }
}
