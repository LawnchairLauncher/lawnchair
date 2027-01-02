package app.lawnchair.nexuslauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import app.lawnchair.FeedBridge
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlay
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks
import com.google.android.libraries.launcherclient.ILaunchIntentRelayCallback
import com.google.android.libraries.launcherclient.ISerializableScrollCallback
import com.google.android.libraries.launcherclient.LauncherClient
import com.google.android.libraries.launcherclient.LauncherClientCallbacks
import com.google.android.libraries.launcherclient.LauncherClientService
import com.google.android.libraries.launcherclient.StaticInteger
import java.util.concurrent.Callable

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
     * Starts a sanitized [intent] with our uid, which Android 17 QPR2's DifferentDisplayLaunchCheck
     * exempts as the home app. UID verification must run on the incoming Binder thread.
     */
    override fun onLaunchIntentRelay(intent: Intent): Boolean {
        val providerPackage = FeedBridge.getInstance(mLauncher).resolveBridge()?.packageName ?: return false
        val safeIntent = runCatching {
            sanitizeRelayIntent(intent, mLauncher.packageName, providerPackage)
        }.getOrNull() ?: return false
        val providerUid = runCatching { mLauncher.packageManager.getPackageUid(providerPackage, 0) }
            .getOrNull() ?: return false
        if (Binder.getCallingUid() != providerUid) {
            Log.w(TAG, "Rejected launch relay from uid ${Binder.getCallingUid()}, expected $providerUid")
            return false
        }
        return runCatching {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mLauncher.startActivity(safeIntent)
            } else {
                MAIN_EXECUTOR.submit(Callable { mLauncher.startActivity(safeIntent) }).get()
            }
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

        private val SAFE_VIEW_SCHEMES = setOf("http", "https", "market", "mailto", "tel", "sms", "smsto", "geo")
        private val BLOCKED_VIEW_SCHEMES = setOf("file", "content", "android.resource", "intent", "javascript", "data")

        /**
         * Returns a launch-safe intent for external targets (links, plain-text shares, and provider
         * notification settings), or null to let the provider run its own same-uid launch.
         */
        private fun sanitizeRelayIntent(
            intent: Intent,
            launcherPackage: String,
            providerPackage: String,
        ): Intent? = when (intent.action) {
            Intent.ACTION_VIEW -> sanitizeViewIntent(intent, launcherPackage, providerPackage)

            Intent.ACTION_CHOOSER -> sanitizeShareChooser(intent)

            Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
            -> sanitizeNotificationSettings(intent, providerPackage)

            else -> null
        }

        private fun sanitizeViewIntent(
            intent: Intent,
            launcherPackage: String,
            providerPackage: String,
        ): Intent? {
            val scheme = intent.data?.scheme?.lowercase() ?: return null
            if (scheme in BLOCKED_VIEW_SCHEMES) return null
            if (targetsPackage(intent, launcherPackage) || targetsPackage(intent, providerPackage)) return null
            val isWebLink = scheme == "http" || scheme == "https"
            if (!isWebLink) {
                // Non-web URIs (market://, intent:// app links, etc.) must rely on intent resolution.
                if (intent.component != null) return null
                if (scheme !in SAFE_VIEW_SCHEMES && !intent.hasCategory(Intent.CATEGORY_BROWSABLE)) return null
            }
            return Intent(intent).apply {
                selector = null
                removeFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        private fun sanitizeShareChooser(intent: Intent): Intent? {
            if (intent.component != null || intent.`package` != null || intent.data != null || intent.clipData != null) {
                return null
            }
            if (intent.hasExtra(Intent.EXTRA_STREAM)) return null
            val target = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                ?: return null
            if (target.action != Intent.ACTION_SEND || target.type != "text/plain") return null
            if (target.data != null || target.clipData != null || target.selector != null) return null
            if (target.component != null || target.`package` != null || target.hasExtra(Intent.EXTRA_STREAM)) {
                return null
            }
            val text = target.getStringExtra(Intent.EXTRA_TEXT)
            val subject = target.getStringExtra(Intent.EXTRA_SUBJECT)
            val title = target.getStringExtra(Intent.EXTRA_TITLE)
            if (text == null && subject == null && title == null) return null
            val cleanTarget = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                text?.let { putExtra(Intent.EXTRA_TEXT, it) }
                subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                title?.let { putExtra(Intent.EXTRA_TITLE, it) }
            }
            val chooserTitle = intent.getStringExtra(Intent.EXTRA_TITLE)
            return Intent.createChooser(cleanTarget, chooserTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        private fun targetsPackage(intent: Intent, pkg: String): Boolean = intent.component?.packageName == pkg || intent.`package` == pkg

        private fun sanitizeNotificationSettings(intent: Intent, providerPackage: String): Intent? {
            if (intent.component != null || intent.`package` != null) return null
            if (intent.getStringExtra(Settings.EXTRA_APP_PACKAGE) != providerPackage) return null
            return Intent(intent.action).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, providerPackage)
                if (intent.action == Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS) {
                    intent.getStringExtra(Settings.EXTRA_CHANNEL_ID)?.let {
                        putExtra(Settings.EXTRA_CHANNEL_ID, it)
                    }
                    intent.getStringArrayListExtra(Settings.EXTRA_CHANNEL_FILTER_LIST)?.let {
                        putStringArrayListExtra(Settings.EXTRA_CHANNEL_FILTER_LIST, ArrayList(it))
                    }
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun minusOneAvailable(context: Context): Boolean {
            return FeedBridge.useBridge(context) ||
                context.applicationInfo.flags and
                (ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_SYSTEM) != 0
        }
    }
}
