package app.lawnchair.blur;

import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;

/** Runs in a privileged process (Shizuku) that can read the wallpaper window. */
interface IWallpaperCapture {
    /** The wallpaper window as shown now, scaled down to at most maxWidth wide, or null. */
    Bitmap capture(int maxWidth) = 1;

    /**
     * The current wallpaper frame from a mirror of its layer, width by height scaled by scale,
     * as a GPU buffer shared with the caller. Null when the device can't (API 30 and lower).
     */
    HardwareBuffer captureFrame(int width, int height, float scale) = 2;

    /** Shizuku calls this to stop the service. */
    void destroy() = 16777114;
}
