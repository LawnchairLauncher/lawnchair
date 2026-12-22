/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.quickstep

import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.util.Log
import android.view.InsetsState
import android.view.WindowInsets
import com.android.launcher3.Utilities
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.util.Executors
import com.android.wm.shell.shared.IHomeTransitionListener
import com.android.wm.shell.shared.IHomeTransitionListener.Stub
import com.android.wm.shell.shared.IShellTransitions

/** Class to track visibility state of Launcher */
class HomeVisibilityState {

    var isHomeVisible = true
        private set

    @Volatile var navbarInsetPosition = 0

    private var listeners = mutableSetOf<VisibilityChangeListener>()

    fun addListener(l: VisibilityChangeListener) = listeners.add(l)

    fun removeListener(l: VisibilityChangeListener) = listeners.remove(l)

    fun init(transitions: IShellTransitions?) {
        if (!FeatureFlags.enableHomeTransitionListener()) return
        try {
            val listener =
                object : Stub() {
                    override fun onTransact(
                        code: Int,
                        data: Parcel,
                        reply: Parcel?,
                        flags: Int,
                    ): Boolean {
                        if (Utilities.ATLEAST_CINNAMON_BUN && code == IBinder.FIRST_CALL_TRANSACTION) {
                            // LC-Note: Android 17.0 passes 3 booleans and Android 17.2+ passes 4 booleans to onHomeVisibilityChanged.
                            data.enforceInterface(IHomeTransitionListener.DESCRIPTOR)
                            val isVisible = data.readBoolean()
                            data.readBoolean()
                            data.readBoolean()
                            if (data.dataAvail() >= 4) {
                                data.readBoolean()
                            }
                            data.enforceNoDataAvail()
                            onHomeVisibilityChanged(isVisible)
                            return true
                        }
                        return super.onTransact(code, data, reply, flags)
                    }

                    override fun onHomeVisibilityChanged(isVisible: Boolean) {
                        Utilities.postAsyncCallback(Executors.MAIN_EXECUTOR.handler) {
                            isHomeVisible = isVisible
                            val copiedListeners = listeners.toSet()
                            copiedListeners.forEach { it.onHomeVisibilityChanged(isVisible) }
                        }
                    }

                    override fun onDisplayInsetsChanged(insetsState: InsetsState) {
                        val displayFrame = insetsState.displayFrame
                        val bottomInset =
                            if (Utilities.ATLEAST_BAKLAVA_1) {
                                insetsState
                                    .calculateInsets(
                                        displayFrame,
                                        displayFrame,
                                        WindowInsets.Type.navigationBars(),
                                        false,
                                    )
                                    .bottom
                            } else {
                                // pE-TODO(QuickSwitch-Baklava): Investigate
                                val method = InsetsState::class.java.getMethod(
                                    "calculateInsets",
                                    android.graphics.Rect::class.java,
                                    Integer.TYPE,
                                    java.lang.Boolean.TYPE
                                )
                                val insets = method.invoke(insetsState, displayFrame, WindowInsets.Type.navigationBars(), false) as android.graphics.Insets
                                insets.bottom
                            }
                        navbarInsetPosition = displayFrame.bottom - bottomInset
                    }
                }
            if (Utilities.ATLEAST_CINNAMON_BUN && transitions != null) {
                // LC-Note: Android 17 (API 37) IShellTransitions.setHomeTransitionListener takes (listener, userId).
                val data = Parcel.obtain(transitions.asBinder())
                try {
                    data.writeInterfaceToken(IShellTransitions.DESCRIPTOR)
                    data.writeStrongInterface(listener)
                    data.writeInt(Process.myUserHandle().identifier)
                    transitions.asBinder().transact(
                        IBinder.FIRST_CALL_TRANSACTION + 4,
                        data,
                        null,
                        IBinder.FLAG_ONEWAY,
                    )
                } finally {
                    data.recycle()
                }
            } else {
                transitions?.setHomeTransitionListener(listener)
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed call setHomeTransitionListener", e)
        }
    }

    interface VisibilityChangeListener {
        fun onHomeVisibilityChanged(isVisible: Boolean)
    }

    override fun toString() = "{HomeVisibilityState isHomeVisible=$isHomeVisible}"

    companion object {

        private const val TAG = "HomeVisibilityState"
    }
}
