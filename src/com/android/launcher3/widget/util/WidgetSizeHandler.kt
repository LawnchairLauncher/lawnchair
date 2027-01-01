/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.widget.util

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_SIZES
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.util.Executors
import javax.inject.Inject

/** Helper class for handling widget updates */
open class WidgetSizeHandler @Inject constructor(@ApplicationContext private val context: Context) {

    /**
     * Updates the widget size range if it is not currently the same. This makes two binder calls,
     * one for getting the existing options, [AppWidgetManager.getAppWidgetOptions] and if it
     * doesn't match the expected value, another call to update it,
     * [AppWidgetManager.updateAppWidgetOptions].
     *
     * Note that updating the options is a costly call as it wakes up the provider process and
     * causes a full widget update, hence two binder calls are preferable over unnecessarily
     * updating the widget options.
     */
    open fun updateSizeRangesAsync(
        widgetId: Int,
        info: AppWidgetProviderInfo,
        spanX: Int,
        spanY: Int,
    ) {
        Executors.UI_HELPER_EXECUTOR.execute {
            try {
                val widgetManager = AppWidgetManager.getInstance(context)
                val sizeOptions = WidgetSizes.getWidgetSizeOptions(context, info.provider, spanX, spanY) ?: return@execute

                val currentOptions = widgetManager.getAppWidgetOptions(widgetId)

                if (!sizeOptions.hasSameSizes(currentOptions))
                    widgetManager.updateAppWidgetOptions(widgetId, sizeOptions)
            } catch (e: Exception) {
                // LC-Note: Ignore widget options update errors (e.g., invalid or stale widget id)
                Log.w("LC-WidgetSizeHandler", "Ignore widget options update errors", e)
            }
        }
    }

    companion object {

        fun Bundle.getWidgetSizeList() = getParcelableArrayList<SizeF>(OPTION_APPWIDGET_SIZES)

        // LC-Note: below Android 12 the options carry no size list, so comparing only the lists
        // always found them equal and the size was never reported. Compare min/max there.
        private fun Bundle.hasSameSizes(other: Bundle?): Boolean {
            if (other == null) return false
            if (Utilities.ATLEAST_S) return getWidgetSizeList() == other.getWidgetSizeList()
            return MIN_MAX_KEYS.all { getInt(it) == other.getInt(it) }
        }

        private val MIN_MAX_KEYS = listOf(
            OPTION_APPWIDGET_MIN_WIDTH,
            OPTION_APPWIDGET_MIN_HEIGHT,
            OPTION_APPWIDGET_MAX_WIDTH,
            OPTION_APPWIDGET_MAX_HEIGHT,
        )
    }
}
