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

package com.android.launcher3.taskbar

import android.content.Context
import android.os.Build
import android.util.Log
import android.util.SparseArray
import android.view.View
import android.window.DesktopExperienceFlags
import androidx.annotation.VisibleForTesting
import com.android.launcher3.DeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.views.ActivityContext

/**
 * A single menu item shortcut to allow users to pin an item to the taskbar and unpin an item from
 * the taskbar.
 */
class PinToTaskbarShortcut<T>(
    target: T,
    itemInfo: ItemInfo?,
    originalView: View,
    @get:VisibleForTesting val mIsPin: Boolean,
    private val mPinnedInfoList: SparseArray<ItemInfo?>,
) :
    SystemShortcut<T>(
        if (mIsPin) R.drawable.ic_pin else R.drawable.ic_unpin,
        if (mIsPin) R.string.pin_to_taskbar else R.string.unpin_from_taskbar,
        target,
        itemInfo,
        originalView,
    ) where T : Context?, T : ActivityContext? {

    override fun onClick(v: View?) {
        dismissTaskMenuView()
        // Create a placeholder callbacks for the writer to notify other launcher model callbacks
        // after update.
        val callbacks: BgDataModel.Callbacks = object : BgDataModel.Callbacks {}

        val writer =
            LauncherAppState.getInstance(mOriginalView.context)
                .model
                .getWriter(true, mTarget!!.cellPosMapper, callbacks)

        if (!mIsPin) {
            var infoToUnpin = mItemInfo
            if (mItemInfo.container == CONTAINER_ALL_APPS) {
                for (i in 0..<mPinnedInfoList.size()) {
                    if (
                        mPinnedInfoList.valueAt(i)?.getComponentKey() == mItemInfo.getComponentKey()
                    ) {
                        infoToUnpin = mPinnedInfoList.valueAt(i)
                        break
                    }
                }
            }
            writer.deleteItemFromDatabase(infoToUnpin, "item unpinned through long-press menu")
            return
        }

        val newInfo =
            if (mItemInfo is com.android.launcher3.model.data.AppInfo) {
                mItemInfo.makeWorkspaceItem(mOriginalView.context)
            } else if (mItemInfo is WorkspaceItemInfo) {
                mItemInfo.clone()
            } else {
                return
            }

        val dp: DeviceProfile = mTarget.deviceProfile
        var targetIdx = -1

        val totalSlots = dp.numShownHotseatIcons * dp.numHotseatRows
        for (i in 0 until totalSlots) {
            if (mPinnedInfoList[i] == null) {
                targetIdx = i
                break
            }
        }

        val cellX = if (dp.isVerticalBarLayout()) 0 else targetIdx % dp.numShownHotseatIcons
        val cellY = if (dp.isVerticalBarLayout()) (dp.numShownHotseatIcons - (targetIdx + 1)) else targetIdx / dp.numShownHotseatIcons

        writer.addItemToDatabase(newInfo, CONTAINER_HOTSEAT, mItemInfo.screenId, cellX, cellY)
    }

    companion object {
        fun isPinningAppWithContextMenuEnabled(context: TaskbarActivityContext): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && try {
                DesktopExperienceFlags.ENABLE_PINNING_APP_WITH_CONTEXT_MENU.isTrue
            } catch (e: NoSuchFieldError) {
                // LC-Note: Requires Android 16 QPR1, only.
                Log.w("LC-PinToTaskbarShortcut", "DesktopExperienceFlag for ENABLE_PINNING_APP_WITH_CONTEXT_MENU isn't available", e)
                false
            } && context.isTaskbarShowingDesktopTasks
    }
}
