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

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.view.View
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.views.ActivityContext

/** Popup (long press) menu entries for web apps in the app drawer. */
object WebAppShortcuts {

    /** "Remove web app": removes the PWA from the drawer and the home screen and unpins it. */
    @JvmField
    val REMOVE_WEB_APP = SystemShortcut.Factory { activity: ActivityContext, itemInfo: ItemInfo, view: View ->
        val info = itemInfo as? WebAppInfo ?: return@Factory null
        val prefs2 = PreferenceManager2.INSTANCE.get(activity.asContext())
        if (prefs2.lockHomeScreen.firstCached()) return@Factory null
        RemoveWebApp(activity, info, view)
    }

    /**
     * Wraps [factory] so that it does not produce a shortcut for web apps. Most app actions
     * (app info, uninstall, pause, open in store, widgets, …) would otherwise target the browser
     * that created the web app.
     */
    @JvmStatic
    @Suppress("UNCHECKED_CAST")
    fun hiddenForWebApps(factory: SystemShortcut.Factory<*>): SystemShortcut.Factory<*> {
        val f = factory as SystemShortcut.Factory<ActivityContext>
        return SystemShortcut.Factory { activity: ActivityContext, itemInfo: ItemInfo, view: View ->
            if (itemInfo is WebAppInfo) null else f.getShortcut(activity, itemInfo, view)
        }
    }

    class RemoveWebApp(
        target: ActivityContext,
        private val webApp: WebAppInfo,
        originalView: View,
    ) : SystemShortcut<ActivityContext>(
        R.drawable.ic_remove_no_shadow,
        R.string.webapps_remove_action,
        target,
        webApp,
        originalView,
    ) {
        override fun onClick(view: View) {
            AbstractFloatingView.closeAllOpenViews(mTarget)
            confirmRemove(view.context, webApp)
        }
    }

    /**
     * Asks whether [webApp] should be removed and removes it everywhere if confirmed. Also used
     * by the "Uninstall" drop target, which would otherwise uninstall the browser.
     *
     * Always returns null (the drop target's "nothing was uninstalled").
     */
    @JvmStatic
    fun confirmRemove(context: Context, webApp: WebAppInfo): ComponentName? {
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.webapps_remove_dialog_title, webApp.title))
            .setMessage(R.string.webapps_remove_dialog_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remove_drop_target_label) { _, _ ->
                WebAppsHelper.removeWebApp(context, webApp.shortcutKey)
            }
            .show()
        return null
    }
}
