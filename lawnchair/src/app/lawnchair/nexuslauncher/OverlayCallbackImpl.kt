package app.lawnchair.nexuslauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Bundle
import android.util.Log
import app.lawnchair.FeedBridge
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlay
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks
import com.google.android.libraries.launcherclient.ILaunchIntentRelayCallback
import com.google.android.libraries.launcherclient.ISerializableScrollCallback
import com.google.android.libraries.launcherclient.LauncherClient
import com.google.android.libraries.launcherclient.LauncherClientCallbacks
import com.google.android.libraries.launcherclient.LauncherClientService
import com.google.android.libraries.launcherclient.StaticInteger

/**
 * Implements [LauncherOverlay] and passes all the corresponding events to [LauncherClient],
 * see [LauncherClientService.setClient].
 *
 * Implements [LauncherClientCallbacks] and sends all the corresponding callbacks to [Launcher].
 */
class OverlayCallbackImpl(private val mLauncher: LawnchairLauncher) :
    LauncherOverlay,
    LauncherClientCallbacks,
    LauncherOverlayManager,
    ISerializableScrollCallback,
    ILaunchIntentRelayCallback {
    private val mClient: LauncherClient
    private var mFlagsChanged = false
    private var mLauncherOverlayCallbacks: LauncherOverlayCallbacks? = null
    private var mWasOverlayAttached = false
    private var mFlags = 0

    init {
        val prefs = PreferenceManager2.getInstance(mLauncher)
        val enableFeed = prefs.enableFeed.firstCached()
        mClient = LauncherClient(
            mLauncher,
            this,
            StaticInteger((if (enableFeed) 1 else 0) or 2 or 4 or 8),
        )
    }

    fun reconnect() {
        mClient.reconnect()
    }

    fun setEnableFeed(enable: Boolean) {
        mClient.setEnableFeed(enable)
        reconnect()
    }

    override fun onDeviceProvideChanged() {
        mClient.redraw()
    }

    override fun onAttachedToWindow() {
        mClient.onAttachedToWindow()
    }

    override fun onDetachedFromWindow() {
        mClient.onDetachedFromWindow()
    }

    override fun openOverlay() {
        mClient.showOverlay(true)
    }

    override fun hideOverlay(animate: Boolean) {
        mClient.hideOverlay(animate)
    }

    override fun hideOverlay(duration: Int) {
        mClient.hideOverlay(duration)
    }

    fun onActivityCreated(activity: Activity, bundle: Bundle?) = Unit

    override fun onActivityStarted() {
        mClient.onStart()
    }

    override fun onActivityResumed() {
        mClient.onResume()
    }

    override fun onActivityPaused() {
        mClient.onPause()
    }

    override fun onActivityStopped() {
        mClient.onStop()
    }

    fun onActivitySaveInstanceState(activity: Activity, bundle: Bundle) = Unit

    override fun onActivityDestroyed() {
        mClient.onDestroy()
    }

    override fun onOverlayScrollChanged(progress: Float) {
        mLauncherOverlayCallbacks?.onOverlayScrollChanged(progress)
    }

    override fun onServiceStateChanged(overlayAttached: Boolean, hotwordActive: Boolean) {
        onServiceStateChanged(overlayAttached)
    }

    override fun onServiceStateChanged(overlayAttached: Boolean) {
        if (overlayAttached != mWasOverlayAttached) {
            mWasOverlayAttached = overlayAttached
            mLauncher.setLauncherOverlay(if (overlayAttached) this else null)
        }
    }

    override fun onScrollInteractionBegin() {
        mClient.startScroll()
    }

    override fun onScrollInteractionEnd() {
        mClient.endScroll()
    }

    override fun onScrollChange(progress: Float, rtl: Boolean) {
        mClient.setScroll(progress)
    }

    override fun setOverlayCallbacks(callbacks: LauncherOverlayCallbacks?) {
        mLauncherOverlayCallbacks = callbacks
    }

    /**
     * Starts [intent] with the launcher's uid, which Android 17 QPR2's DifferentDisplayLaunchCheck
     * exempts as the home app (the provider's own uid is never focused on the display).
     * Honored only for the currently selected feed provider. Called on a binder thread, so
     * [Binder.getCallingUid] is the caller's. Provider launch options are ignored on purpose;
     * see [com.google.android.libraries.launcherclient.FeedRelay.KEY_OPTIONS].
     */
    override fun onLaunchIntentRelay(intent: Intent): Boolean {
        // Only links need our uid. A provider's own activity is usually unexported, so we could
        // never start it for them; declining lets the provider launch it itself, which keeps its
        // same-uid launch available instead of trading it for a permission denial.
        if (!isRelayableLink(intent)) return false
        // Never let a provider use us to reach our own internals: a relayed intent runs with our
        // uid, so unexported activities would otherwise be reachable by whoever holds the feed.
        if (intent.component?.packageName == mLauncher.packageName || intent.`package` == mLauncher.packageName) {
            Log.w(TAG, "Rejected launch relay targeting the launcher itself")
            return false
        }
        val providerPackage = FeedBridge.getInstance(mLauncher).resolveBridge()?.packageName ?: return false
        val providerUid = runCatching { mLauncher.packageManager.getPackageUid(providerPackage, 0) }
            .getOrNull() ?: return false
        if (Binder.getCallingUid() != providerUid) {
            Log.w(TAG, "Rejected launch relay from uid ${Binder.getCallingUid()}, expected $providerUid")
            return false
        }
        return runCatching {
            intent.selector = null
            intent.removeFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            mLauncher.startActivity(intent)
        }.isSuccess
    }

    override fun setPersistentFlags(flags: Int) {
        val newFlags = flags and (8 or 16)
        if (newFlags != mFlags) {
            mFlagsChanged = true
            mFlags = newFlags
            LauncherPrefs.getDevicePrefs(mLauncher).edit().putInt(PREF_PERSIST_FLAGS, newFlags).apply()
        }
    }

    companion object {
        private const val TAG = "OverlayCallbackImpl"

        private const val PREF_PERSIST_FLAGS = "pref_persistent_flags"

        /**
         * Whether launching [intent] ourselves is both useful and possible: a browsable web link
         * resolves to another app, which is the case where the provider's own launch is the one
         * that gets restricted.
         */
        private fun isRelayableLink(intent: Intent): Boolean {
            val scheme = intent.data?.scheme?.lowercase() ?: return false
            return intent.action == Intent.ACTION_VIEW && (scheme == "http" || scheme == "https")
        }

        fun minusOneAvailable(context: Context): Boolean {
            return FeedBridge.useBridge(context) ||
                context.applicationInfo.flags and
                (ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_SYSTEM) != 0
        }
    }
}
