/*
 * Copyright 2026, Lawnchair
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

package app.lawnchair.webapps

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.PinItemRequest
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.view.View
import android.widget.Toast
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.icons.CacheableShortcutInfo
import com.android.launcher3.icons.IconCache
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ItemInstallQueue
import com.android.launcher3.model.ModelTaskController
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER
import com.android.launcher3.pm.UserCache
import com.android.launcher3.shortcuts.ShortcutKey
import com.android.launcher3.shortcuts.ShortcutRequest
import com.android.launcher3.taskbar.TaskbarActivityContext
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.ItemInfoMatcher
import com.android.launcher3.util.RunnableList
import com.android.launcher3.views.ActivityContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Makes web apps (PWAs) available in the app drawer.
 *
 * Most browsers install a PWA as a *pinned shortcut* (`ShortcutManager.requestPinShortcut`).
 * Launcher3 only knows pinned shortcuts as home screen items and unpins them as soon as they are
 * removed from there, which deletes the web app. This helper
 *  1. adds the pinned shortcuts of browsers to All Apps as [WebAppInfo]s,
 *  2. keeps them in sync with the shortcut service, and
 *  3. remembers them, so they stay pinned when they are not (or no longer) on the home screen.
 *
 * Hooks in Launcher3 code (kept as small as possible to ease AOSP merges):
 *  - `LoaderTask#loadAllApps` → [addWebApps]
 *  - `BgDataModel#updateShortcutPinnedState` → [addRetainedShortcuts]
 *  - `TaskbarActivityContext#onTaskbarIconClicked` → [onTaskbarClick]
 *  - `AddItemActivity#onCreate` → [handlePinRequest]
 *  - `SecondaryDropTarget` (uninstall) → [WebAppShortcuts.confirmRemove]
 */
object WebAppsHelper {

    private const val TAG = "WebAppsHelper"
    private const val PREFS_NAME = "lawnchair_web_apps"
    private const val KEY_RETAINED = "retained_shortcuts"
    private const val SEPARATOR = "/"
    private const val INTERACT_ACROSS_USERS = "android.permission.INTERACT_ACROSS_USERS"

    /** Any http(s) URL: only activities without a host restriction match it. */
    private val BROWSER_PROBES = listOf("http", "https").map {
        Intent(Intent.ACTION_VIEW, Uri.parse("$it://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    private val callbackRegistered = AtomicBoolean(false)

    fun isEnabled(context: Context): Boolean = PreferenceManager.getInstance(context).drawerWebApps.get()

    /**
     * Packages of the web browsers installed for [user]: apps that open any http and https link.
     * This is how Android itself tells browsers apart from apps that only handle links of certain
     * hosts (`IntentFilter#handleAllWebDataURI`, which qualifies apps for the browser role).
     *
     * Returns null if the browsers can't be determined, so callers don't mistake a failed query
     * for "no browsers installed".
     */
    fun getBrowserPackages(context: Context, user: UserHandle): Set<String>? = try {
        val packageManager = packageManagerForUser(context, user)
        BROWSER_PROBES
            .map { probe ->
                packageManager.queryIntentActivities(probe, PackageManager.MATCH_ALL)
                    .mapNotNullTo(mutableSetOf()) { it.activityInfo?.packageName }
            }
            .reduce { browsers, packages -> browsers.apply { retainAll(packages) } }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Unable to query browsers", e)
        null
    }

    /**
     * Querying the apps of another profile (e.g. work profile) needs INTERACT_ACROSS_USERS, which
     * is only granted when Lawnchair is installed as a system app. Otherwise the browsers of the
     * launcher's own profile are used, as profiles usually share them.
     */
    private fun packageManagerForUser(context: Context, user: UserHandle): PackageManager {
        if (user == Process.myUserHandle() || !Utilities.ATLEAST_R ||
            context.checkSelfPermission(INTERACT_ACROSS_USERS) != PackageManager.PERMISSION_GRANTED
        ) {
            return context.packageManager
        }
        return context.createContextAsUser(user, 0).packageManager
    }

    // -----------------------------------------------------------------------------------------
    // All Apps
    // -----------------------------------------------------------------------------------------

    /** Loader hook: adds the web apps of all profiles to [apps]. Runs on the model thread. */
    @JvmStatic
    fun addWebApps(context: Context, apps: AllAppsList, iconCache: IconCache) {
        try {
            UserCache.INSTANCE.get(context).userProfiles.forEach { user ->
                updateWebApps(context, apps, iconCache, user, packageName = null)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Unable to load web apps", e)
        }
    }

    /**
     * Replaces the web apps of [user] (only those of [packageName], if set) in [apps] with the
     * current state of the shortcut service. Returns whether anything changed.
     */
    private fun updateWebApps(
        context: Context,
        apps: AllAppsList,
        iconCache: IconCache,
        user: UserHandle,
        packageName: String?,
    ): Boolean {
        val isAffected = { info: AppInfo ->
            info is WebAppInfo && info.user == user &&
                (packageName == null || info.shortcutInfo.`package` == packageName)
        }
        val quiet = context.getSystemService(UserManager::class.java)?.isQuietModeEnabled(user) == true
        // Keep the current entries if the query failed
        val current = queryWebApps(context, user, packageName)?.map { si ->
            WebAppInfo(si).also { if (quiet) it.runtimeStatusFlags = it.runtimeStatusFlags or FLAG_DISABLED_QUIET_USER }
        } ?: return false
        val previous = apps.data.filter(isAffected).map { (it as WebAppInfo).state }
        if (previous.toSet() == current.map { it.state }.toSet()) return false

        current.forEach { info ->
            iconCache.getShortcutIcon(info, CacheableShortcutInfo(info.shortcutInfo, context))
            apps.updateSectionName(info)
        }
        apps.data.removeAll(isAffected)
        apps.data.addAll(current)
        return true
    }

    /** Everything shown in All Apps; the timestamp changes whenever the shortcut (icon) changes. */
    private val WebAppInfo.state
        get() = listOf(shortcutKey, title, shortcutInfo.lastChangedTimestamp, runtimeStatusFlags)

    /** Returns null if the web apps can't be determined right now. */
    private fun queryWebApps(context: Context, user: UserHandle, packageName: String?): List<ShortcutInfo>? {
        if (!isEnabled(context)) return emptyList()
        val browsers = getBrowserPackages(context, user) ?: return null
        if (packageName != null && packageName !in browsers) return emptyList()
        val request = ShortcutRequest(context, user)
        if (packageName != null) request.forPackage(packageName)
        val result = request.query(ShortcutRequest.PINNED)
        if (!result.wasSuccess()) return null
        return result.filter { it.`package` in browsers && it.isEnabled }
    }

    /** Refreshes web apps of one package in the model and rebinds All Apps if needed. */
    private class UpdateWebAppsTask(
        private val packageName: String,
        private val user: UserHandle,
    ) : ModelUpdateTask {
        override fun execute(taskController: ModelTaskController, dataModel: BgDataModel, apps: AllAppsList) {
            if (updateWebApps(taskController.context, apps, taskController.iconCache, user, packageName)) {
                taskController.bindAllApps(apps)
            }
        }
    }

    private fun enqueueUpdate(context: Context, packageName: String, user: UserHandle) {
        LauncherAppState.INSTANCE.get(context).model
            .enqueueModelUpdateTask(UpdateWebAppsTask(packageName, user))
    }

    /** Listens for shortcut and package changes so All Apps stays in sync. Idempotent. */
    fun registerCallback(context: Context) {
        if (!callbackRegistered.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val callback = object : LauncherApps.Callback() {
            override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) = enqueueUpdate(appContext, packageName, user)

            override fun onPackageRemoved(packageName: String, user: UserHandle) = enqueueUpdate(appContext, packageName, user)

            override fun onPackageAdded(packageName: String, user: UserHandle) = Unit
            override fun onPackageChanged(packageName: String, user: UserHandle) = Unit
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = Unit
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = Unit
        }
        appContext.getSystemService(LauncherApps::class.java)
            ?.registerCallback(callback, MODEL_EXECUTOR.handler)
    }

    /** Removes a web app everywhere: All Apps, home screen and its pin. */
    fun removeWebApp(context: Context, key: ShortcutKey) {
        val model = LauncherAppState.INSTANCE.get(context).model
        model.enqueueModelUpdateTask { taskController, _, apps ->
            // A pending home screen install would pin it again and add it back to the home screen.
            // The queue only holds items for a short time, others of the browser stay in All Apps.
            ItemInstallQueue.INSTANCE.get(taskController.context)
                .removeFromInstallQueue(hashSetOf(key.packageName), key.user)
            // Removes home screen icons from the model in a separate model task
            taskController.deleteAndBindComponentsRemoved(
                ItemInfoMatcher.ofShortcutKeys(setOf(key)),
                "web app removed by user",
            )
            if (apps.data.removeAll { it is WebAppInfo && it.shortcutKey == key }) {
                taskController.bindAllApps(apps)
            }
            // Only forget the web app once its icons are gone, otherwise the pinned state sync
            // would remember it again while they are still on the home screen.
            model.enqueueModelUpdateTask { controller, dataModel, _ ->
                forget(controller.context, key)
                dataModel.updateShortcutPinnedState(controller.context, key.user)
            }
        }
    }

    private fun ModelTaskController.bindAllApps(apps: AllAppsList) {
        val data = apps.immutableData
        scheduleCallbackTask {
            it.bindAllApplications(data.apps, data.flags, data.packageUserKeyToUidMap)
        }
    }

    // -----------------------------------------------------------------------------------------
    // Installing
    // -----------------------------------------------------------------------------------------

    /**
     * Pin request hook: installs web apps right away, like a regular app install, instead of
     * showing the "add to home screen" confirmation sheet. The web app goes to the app drawer and,
     * if "Add new apps to home screen" is enabled, to the home screen as well.
     *
     * Returns false if the request is not a web app; the confirmation sheet is shown then.
     * Otherwise [activity] (the confirmation sheet) is finished.
     */
    @JvmStatic
    fun handlePinRequest(activity: Activity, request: PinItemRequest): Boolean {
        if (!acceptWebAppPinRequest(activity, request)) return false
        activity.finish()
        return true
    }

    private fun acceptWebAppPinRequest(context: Context, request: PinItemRequest): Boolean {
        if (request.requestType != PinItemRequest.REQUEST_TYPE_SHORTCUT || !isEnabled(context)) return false
        val si = request.shortcutInfo ?: return false
        if (si.`package` !in getBrowserPackages(context, si.userHandle).orEmpty()) return false

        // Retain before accepting, so a concurrent pin state sync can't unpin it again
        val key = ShortcutKey.fromInfo(si)
        updateRetained(context) { add(key.serialize(context)) }
        val accepted = try {
            request.accept()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Failed to accept web app pin request", e)
            false
        }
        if (!accepted) {
            forget(context, key)
            return false
        }

        val prefs2 = PreferenceManager2.getInstance(context)
        if (PreferenceManager.getInstance(context).addIconToHome.get() && !prefs2.lockHomeScreen.firstCached()) {
            ItemInstallQueue.INSTANCE.get(context).queueItem(si)
        }
        enqueueUpdate(context.applicationContext, si.`package`, si.userHandle)
        val label = si.longLabel?.takeIf { it.isNotBlank() } ?: si.shortLabel
        Toast.makeText(context, context.getString(R.string.webapps_added, label), Toast.LENGTH_SHORT).show()
        return true
    }

    // -----------------------------------------------------------------------------------------
    // Launching
    // -----------------------------------------------------------------------------------------

    /** Launches a web app via the shortcut service. */
    @JvmStatic
    fun startWebApp(activity: ActivityContext, view: View?, info: WebAppInfo): RunnableList? {
        val context = activity.asContext()
        val options = if (view != null) {
            activity.getActivityLaunchOptions(view, info)
        } else {
            // -1 = SPLASH_SCREEN_STYLE_UNDEFINED
            activity.makeDefaultActivityOptions(-1)
        }
        return try {
            context.getSystemService(LauncherApps::class.java)!!.startShortcut(
                info.shortcutInfo.`package`,
                info.shortcutInfo.id,
                view?.let { Utilities.getViewBounds(it) },
                options.toBundle(),
                info.user,
            )
            options.onEndCallback
        } catch (e: RuntimeException) {
            Toast.makeText(context, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            Log.e(TAG, "Unable to launch web app $info", e)
            null
        }
    }

    /**
     * Taskbar All Apps click hook: launches the web app like the taskbar launches apps. Web apps
     * can't be selected for split screen, so they are ignored while a split app is being selected.
     */
    @JvmStatic
    fun onTaskbarClick(taskbar: TaskbarActivityContext, view: View, info: WebAppInfo) {
        val controllers = taskbar.controllers
        if (controllers.uiController.recentsView?.isSplitSelectionActive == true) return
        startWebApp(taskbar, view, info) ?: return
        controllers.uiController.onTaskbarIconLaunched(info)
        controllers.taskbarStashController.updateAndAnimateTransientTaskbar(true)
    }

    // -----------------------------------------------------------------------------------------
    // Keeping web apps pinned
    // -----------------------------------------------------------------------------------------

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ShortcutKey.serialize(context: Context): String {
        val serial = UserCache.INSTANCE.get(context).getSerialNumberForUser(user)
        return listOf(serial, packageName, id).joinToString(SEPARATOR)
    }

    private fun deserialize(context: Context, value: String): ShortcutKey? {
        // Shortcut ids may contain the separator, so only split off the first two parts
        val (serial, packageName, id) = value.split(SEPARATOR, limit = 3)
            .takeIf { it.size == 3 } ?: return null
        val user = serial.toLongOrNull()
            ?.let { UserCache.INSTANCE.get(context).getUserForSerialNumber(it) } ?: return null
        return ShortcutKey(packageName, user, id)
    }

    @Synchronized
    private fun updateRetained(context: Context, update: MutableSet<String>.() -> Boolean) {
        val retained = prefs(context).getStringSet(KEY_RETAINED, null).orEmpty().toMutableSet()
        if (retained.update()) prefs(context).edit().putStringSet(KEY_RETAINED, retained).apply()
    }

    @Synchronized
    private fun getRetained(context: Context, user: UserHandle): List<ShortcutKey> = prefs(context).getStringSet(KEY_RETAINED, null).orEmpty()
        .mapNotNull { deserialize(context, it) }
        .filter { it.user == user }

    /** Stops keeping a web app pinned (it is unpinned once it's not on the home screen anymore). */
    private fun forget(context: Context, key: ShortcutKey) = updateRetained(context) { remove(key.serialize(context)) }

    /**
     * Pinned shortcuts hook: remembers browser shortcuts on the home screen and adds all remembered
     * web apps to [modelShortcuts], the list of shortcuts the launcher keeps pinned.
     *
     * Retention ignores the drawer setting, so turning it off only hides web apps. If the browsers
     * can't be determined, all remembered web apps are kept pinned rather than unpinned.
     */
    @JvmStatic
    fun addRetainedShortcuts(context: Context, user: UserHandle, modelShortcuts: MutableList<ShortcutKey>) {
        val browsers = getBrowserPackages(context, user)
        val onHomeScreen = modelShortcuts.filter { browsers != null && it.packageName in browsers }
        if (onHomeScreen.isNotEmpty()) {
            updateRetained(context) { addAll(onHomeScreen.map { it.serialize(context) }) }
        }
        val known = modelShortcuts.toHashSet()
        getRetained(context, user)
            .filter { (browsers == null || it.packageName in browsers) && it !in known }
            .forEach { modelShortcuts.add(it) }
    }
}
