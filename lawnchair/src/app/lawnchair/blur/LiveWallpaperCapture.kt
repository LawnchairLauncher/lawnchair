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

package app.lawnchair.blur

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import android.view.Display
import app.lawnchair.LawnchairApp
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.BuildConfig
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt
import rikka.shizuku.Shizuku

/**
 * Copies a live wallpaper through Shizuku so glass can blur it on devices whose compositor
 * can't. A live wallpaper animates in its own window, which the launcher can't read; the shell
 * user that Shizuku runs as can, see [WallpaperCaptureService].
 *
 * Opt-in: the user turns it on in Glass & blur, which asks for the Shizuku permission.
 */
object LiveWallpaperCapture {

    private const val TAG = "LiveWallpaperCapture"
    private const val PERMISSION_REQUEST = 7809

    @Volatile
    private var service: IWallpaperCapture? = null
    private var binding = false
    private var initialized = false

    /** Called on the main thread when [canCapture] or [isConnected] may have changed. */
    private val listeners = CopyOnWriteArraySet<Runnable>()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, WallpaperCaptureService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("glass_capture")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            binding = false
            if (binder == null || !binder.pingBinder()) return
            service = IWallpaperCapture.Stub.asInterface(binder)
            notifyChanged()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            binding = false
            service = null
            notifyChanged()
        }
    }

    private fun init() {
        if (initialized) return
        initialized = true
        Shizuku.addBinderReceivedListenerSticky { notifyChanged() }
        Shizuku.addBinderDeadListener {
            binding = false
            service = null
            notifyChanged()
        }
        Shizuku.addRequestPermissionResultListener { requestCode, result ->
            if (requestCode != PERMISSION_REQUEST) return@addRequestPermissionResultListener
            val prefs = PreferenceManager.getInstance(LawnchairApp.instance)
            prefs.glassLiveWallpaperCapture.set(result == PackageManager.PERMISSION_GRANTED)
            notifyChanged()
        }
    }

    /** Whether the Shizuku service is running, so it can be asked for permission. */
    fun isShizukuRunning(): Boolean {
        init()
        return try {
            Shizuku.pingBinder() && !Shizuku.isPreV11()
        } catch (t: Throwable) {
            false
        }
    }

    /** Frame rates to offer for the capture: 30 and each refresh rate the display supports. */
    fun frameRateChoices(context: Context): List<Int> {
        val display = displayOf(context) ?: return listOf(30, 60)
        val supported = display.supportedModes.map { it.refreshRate.roundToInt() }
        return (supported + 30).filter { it >= 30 }.distinct().sorted()
    }

    /**
     * Frames per second to capture: the chosen rate, but never faster than the display shows
     * frames right now. 0, the default, follows the display.
     */
    fun frameRate(context: Context): Float {
        val display = displayOf(context)?.refreshRate?.takeIf { it > 1f } ?: 60f
        val chosen = PreferenceManager.getInstance(context).glassLiveWallpaperFps.get()
        return if (chosen > 0) minOf(chosen.toFloat(), display) else display
    }

    private fun displayOf(context: Context): Display? = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)

    /** Whether Lawnchair holds the Shizuku permission. */
    fun hasPermission(): Boolean = isShizukuRunning() &&
        try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }

    /** Whether the user turned capture on and Shizuku allows it, so glass can count on it. */
    fun canCapture(context: Context): Boolean = PreferenceManager.getInstance(context).glassLiveWallpaperCapture.get() && hasPermission()

    /** Whether the capture service is connected and [capture] can return frames. */
    val isConnected: Boolean get() = service != null

    /** Asks Shizuku for permission; the result turns the setting on or off. Main thread. */
    fun requestPermission() {
        if (!isShizukuRunning()) return
        try {
            Shizuku.requestPermission(PERMISSION_REQUEST)
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku permission request failed", t)
        }
    }

    /** Starts the capture service if capture is allowed and it isn't running. Main thread. */
    fun connect(context: Context) {
        if (service != null || binding || !canCapture(context)) return
        binding = true
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (t: Throwable) {
            binding = false
            Log.w(TAG, "Couldn't start the wallpaper capture service", t)
        }
    }

    /** Stops the capture service, when the setting is turned off. Main thread. */
    fun disconnect() {
        binding = false
        if (service == null) return
        service = null
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (t: Throwable) {
            Log.w(TAG, "Couldn't stop the wallpaper capture service", t)
        }
        notifyChanged()
    }

    /** The wallpaper as shown now, at most [maxWidth] wide, or null. Blocks; not the main thread. */
    fun capture(maxWidth: Int): Bitmap? {
        val s = service ?: return null
        return try {
            s.capture(maxWidth)
        } catch (e: RemoteException) {
            Log.w(TAG, "Wallpaper capture failed", e)
            null
        }
    }

    /**
     * The current wallpaper frame, [width] by [height] scaled by [scale], as a GPU buffer the
     * caller closes. Null when the device can't capture frames. Blocks; not the main thread.
     */
    fun captureFrame(width: Int, height: Int, scale: Float): HardwareBuffer? {
        val s = service ?: return null
        return try {
            s.captureFrame(width, height, scale)
        } catch (e: RemoteException) {
            Log.w(TAG, "Wallpaper frame capture failed", e)
            null
        }
    }

    fun addListener(listener: Runnable) {
        listeners.add(listener)
    }

    fun removeListener(listener: Runnable) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        com.android.launcher3.util.Executors.MAIN_EXECUTOR.execute {
            listeners.forEach { it.run() }
        }
    }
}
