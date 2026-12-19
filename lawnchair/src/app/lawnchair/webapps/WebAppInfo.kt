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

import android.content.ComponentName
import android.content.Context
import android.content.pm.ShortcutInfo
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.shortcuts.ShortcutKey

/**
 * An app drawer entry for a web app (PWA), i.e. a pinned shortcut published by a browser.
 *
 * To All Apps this is an ordinary application entry. Its [componentName] deliberately uses the
 * pseudo package [PACKAGE] instead of the browser's package, so package-level events of the
 * browser (updates, icon cache refreshes, uninstall prompts, …) never touch web apps. The real
 * shortcut is available through [shortcutKey].
 */
class WebAppInfo : AppInfo {

    val shortcutInfo: ShortcutInfo

    constructor(shortcutInfo: ShortcutInfo) : super() {
        this.shortcutInfo = shortcutInfo
        container = CONTAINER_ALL_APPS
        user = shortcutInfo.userHandle
        componentName = ComponentName(PACKAGE, "${shortcutInfo.`package`}/${shortcutInfo.id}")
        intent = ShortcutKey.makeIntent(shortcutInfo)
        title = (shortcutInfo.longLabel?.takeIf { it.isNotBlank() } ?: shortcutInfo.shortLabel)
            ?.toString()?.trim() ?: ""
        contentDescription = title
    }

    private constructor(other: WebAppInfo) : super(other) {
        shortcutInfo = other.shortcutInfo
    }

    val shortcutKey: ShortcutKey get() = ShortcutKey.fromInfo(shortcutInfo)

    /** Dropping a web app on the workspace creates a regular pinned shortcut. */
    override fun makeWorkspaceItem(context: Context): WorkspaceItemInfo = WorkspaceItemInfo(shortcutInfo, context).also {
        it.bitmap = bitmap
        it.title = title
        it.contentDescription = contentDescription
    }

    override fun clone(): WebAppInfo = WebAppInfo(this)

    override fun dumpProperties(): String = "${super.dumpProperties()} webApp=$shortcutKey"

    companion object {
        /** Pseudo package of all web app entries in All Apps. */
        const val PACKAGE = "app.lawnchair.webapps"
    }
}
