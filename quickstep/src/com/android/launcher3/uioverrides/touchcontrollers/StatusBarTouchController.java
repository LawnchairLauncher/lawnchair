/*
 * Copyright (C) 2018 The Android Open Source Project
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
 *
 * Modifications copyright 2025, Lawnchair
 */
package com.android.launcher3.uioverrides.touchcontrollers;

import static android.view.MotionEvent.ACTION_CANCEL;
import static android.view.MotionEvent.ACTION_DOWN;
import static android.view.MotionEvent.ACTION_MOVE;
import static android.view.MotionEvent.ACTION_UP;
import static android.view.WindowManager.LayoutParams.FLAG_SLIPPERY;

import static com.android.launcher3.MotionEventsUtils.isTrackpadScroll;
import static com.android.launcher3.Utilities.shouldEnableMouseInteractionChanges;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_SWIPE_DOWN_WORKSPACE_NOTISHADE_OPEN;

import android.annotation.SuppressLint;
import android.graphics.PointF;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowManager;

import com.android.launcher3.AbstractFloatingView;
import com.android.launcher3.BaseActivity;
import com.android.launcher3.DeviceProfile;
import com.android.launcher3.Launcher;
import com.android.launcher3.Utilities;
import com.android.launcher3.util.MSDLPlayerWrapper;
import com.android.launcher3.util.TouchController;
import com.android.launcher3.util.VibratorWrapper;
import com.android.quickstep.SystemUiProxy;
import com.android.quickstep.util.CachedEventDispatcher;

import com.android.systemui.Flags;
import com.google.android.msdl.data.model.MSDLToken;
import java.util.function.Supplier;
import java.lang.reflect.InvocationTargetException;

import app.lawnchair.LawnchairAppKt;
import app.lawnchair.LawnchairLauncher;
import app.lawnchair.gestures.config.GestureHandlerConfig;
import app.lawnchair.util.CompatibilityKt;
import app.lawnchair.gestures.type.GestureType;

/**
 * TouchController for handling touch events that get sent to the StatusBar. Once the
 * Once the event delta mDownY passes the touch slop, the events start getting forwarded.
 * All events are offset by initial Y value of the pointer.
 */
public class StatusBarTouchController implements TouchController {

    private static final String TAG = "StatusBarController";

    private final BaseActivity mLauncher;
    private final SystemUiProxy mSystemUiProxy;
    private final float mTouchSlop;
    private int mLastAction;
    private final SparseArray<PointF> mDownEvents;
    private final Supplier<Boolean> mIsEnabledCheck;
    // LC-Note: Android 17 (API 37) forwards the full touch stream to SystemUI instead of FLAG_SLIPPERY.
    private final CachedEventDispatcher mEventDispatcher;

    /* If {@code false}, this controller should not handle the input {@link MotionEvent}.*/
    private boolean mCanIntercept;

    // LC-Note: For pulling down on notification panel (default gesture config)
    private boolean mExpanded;
    private boolean mVibrated;

    public StatusBarTouchController(BaseActivity l, Supplier<Boolean> isEnabledCheck) {
        mLauncher = l;
        mSystemUiProxy = SystemUiProxy.INSTANCE.get(mLauncher);
        // Guard against TAPs by increasing the touch slop.
        mTouchSlop = 2 * ViewConfiguration.get(l).getScaledTouchSlop();
        mDownEvents = new SparseArray<>();
        mIsEnabledCheck = isEnabledCheck;
        mEventDispatcher = new CachedEventDispatcher();
    }

    private void clearEventDispatcher() {
        mEventDispatcher.setConsumer(ev -> { });
        mEventDispatcher.clearConsumer();
    }

    @Override
    public String dump() {
        return "mCanIntercept:" + mCanIntercept
                + " , mLastAction:" + MotionEvent.actionToString(mLastAction)
                + " , mSysUiProxy available:" + SystemUiProxy.INSTANCE.get(mLauncher).isActive();
    }

    private void dispatchTouchEvent(MotionEvent ev) {
        if (mSystemUiProxy.isActive()) {
            // LC-Note: If a proxy is active, pass the motion over to the proxy
            mLastAction = ev.getActionMasked();
            mSystemUiProxy.onStatusBarTouchEvent(ev);
        } else if (!mExpanded) {
            // LC-Note: If not, call the notification panel via reflection (no animations)
            mExpanded = true;
            expand();
        }
        if (!mVibrated) {
            mVibrated = true;
            vibrate();
        }
    }

    @SuppressLint({"WrongConstant", "PrivateApi"})
    private void expand() {
        // LC-Note: For pulling down on notification panel
        if (mLauncher instanceof LawnchairLauncher launcher) {
            launcher.getGestureController().handle(GestureHandlerConfig.OpenNotifications.INSTANCE);
        } else {
            // LC-Note: Fallback using older style for expanding the notifications panel
            try {
                Class.forName("android.app.StatusBarManager")
                    .getMethod("expandNotificationsPanel")
                    .invoke(mLauncher.getSystemService("statusbar"));
            } catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException | ClassNotFoundException e) {
                e.printStackTrace();
            }
        }
    }

    private void vibrate() {
        // LC-Note: For pulling down on notification panel (default gesture config)
        if (!LawnchairAppKt.getLawnchairApp(mLauncher).isVibrateOnIconAnimation()) {
            if (Flags.msdlFeedback()) {
                MSDLPlayerWrapper.INSTANCE.get(mLauncher).playToken(MSDLToken.SWIPE_THRESHOLD_INDICATOR);
            } else {
                VibratorWrapper.INSTANCE.get(mLauncher).vibrate(VibratorWrapper.OVERVIEW_HAPTIC);
            }
        }
    }

    @Override
    public final boolean onControllerInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int pid = ev.getPointerId(idx);
        if (action == ACTION_DOWN) {
            mCanIntercept = canInterceptTouch(ev);
            if (!mCanIntercept) {
                if (Utilities.ATLEAST_CINNAMON_BUN) {
                    clearEventDispatcher();
                }
                return false;
            }
            mDownEvents.clear();
            mExpanded = false;
            mVibrated = false;
            mDownEvents.put(pid, new PointF(ev.getX(), ev.getY()));
            if (Utilities.ATLEAST_CINNAMON_BUN) {
                clearEventDispatcher();
            }
        } else if (ev.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            // Check!! should only set it only when threshold is not entered.
            mDownEvents.put(pid, new PointF(ev.getX(idx), ev.getY(idx)));
        }
        if (!mCanIntercept) {
            if (Utilities.ATLEAST_CINNAMON_BUN) {
                clearEventDispatcher();
            }
            return false;
        }
        if (!Utilities.ATLEAST_R) {
            return false;
        }
        if (Utilities.ATLEAST_CINNAMON_BUN) {
            if (action == ACTION_UP || action == ACTION_CANCEL) {
                clearEventDispatcher();
                return false;
            }
            // LC-Note: Cache the full pre-intercept touch stream (including pointer transitions).
            mEventDispatcher.dispatchEvent(ev);
        }
        if (action == ACTION_MOVE && mDownEvents.contains(pid)) {
            float dy = ev.getY(idx) - mDownEvents.get(pid).y;
            float dx = ev.getX(idx) - mDownEvents.get(pid).x;
            // Currently input dispatcher will not do touch transfer if there are more than
            // one touch pointer. Hence, even if slope passed, only set the slippery flag
            // when there is single touch event. (context: InputDispatcher.cpp line 1445)
            if (dy > mTouchSlop && dy > Math.abs(dx) && ev.getPointerCount() == 1) {
                if (Utilities.ATLEAST_CINNAMON_BUN) {
                    // LC-Note: Android 17 (API 37) forwards the full touch stream instead of using FLAG_SLIPPERY.
                    if (!mEventDispatcher.hasConsumer()) {
                        mEventDispatcher.setConsumer(this::dispatchTouchEvent);
                    }
                    return true;
                }
                ev.setAction(ACTION_DOWN);
                dispatchTouchEvent(ev);
                setWindowSlippery(true);
                return true;
            }
            if (Math.abs(dx) > mTouchSlop) {
                mCanIntercept = false;
                if (Utilities.ATLEAST_CINNAMON_BUN) {
                    clearEventDispatcher();
                }
            }
        }
        return false;
    }

    @Override
    public final boolean onControllerTouchEvent(MotionEvent ev) {
        int action = ev.getAction();
        if (Utilities.ATLEAST_CINNAMON_BUN) {
            // LC-Note: Forward every event (including ACTION_MOVE) to SystemUI on Android 17.
            mEventDispatcher.dispatchEvent(ev);
            if (action == ACTION_UP || action == ACTION_CANCEL) {
                mLauncher.getStatsLogManager().logger()
                        .log(LAUNCHER_SWIPE_DOWN_WORKSPACE_NOTISHADE_OPEN);
                clearEventDispatcher();
            }
            return true;
        }
        if (action == ACTION_UP || action == ACTION_CANCEL) {
            dispatchTouchEvent(ev);
            mLauncher.getStatsLogManager().logger()
                    .log(LAUNCHER_SWIPE_DOWN_WORKSPACE_NOTISHADE_OPEN);
            setWindowSlippery(false);
            return true;
        } else if (CompatibilityKt.isOnePlusStock() && action == ACTION_MOVE) {
            dispatchTouchEvent(ev);
        }
        return true;
    }

    /**
     * FLAG_SLIPPERY enables touches to slide out of a window into neighboring
     * windows in mid-gesture instead of being captured for the duration of
     * the gesture.
     *
     * This flag changes the behavior of touch focus for this window only.
     * Touches can slide out of the window but they cannot necessarily slide
     * back in (unless the other window with touch focus permits it).
     */
    private void setWindowSlippery(boolean enable) {
        Window w = mLauncher.getWindow();
        WindowManager.LayoutParams wlp = w.getAttributes();
        if (enable) {
            wlp.flags |= FLAG_SLIPPERY;
        } else {
            wlp.flags &= ~FLAG_SLIPPERY;
        }
        w.setAttributes(wlp);
    }

    private boolean canInterceptTouch(MotionEvent ev) {
        // Lawnchair: Icon Swipe Gestures (For vertical down gestures)
        if (mLauncher instanceof Launcher launcher) {
            if (launcher.getWorkspace() != null && launcher.getDragLayer() != null) {
                float[] coord = new float[]{ev.getX(), ev.getY()};
                launcher.getDragLayer().mapCoordInSelfToDescendant(launcher.getWorkspace(), coord);
                if (launcher.getWorkspace()
                        .isTouchOnIconWithSwipeGesture(coord[0], coord[1], GestureType.SWIPE_DOWN)) {
                    return false;
                }
            }
            // Same for an icon docked in the hotseat (e.g. a cover-mode folder with a swipe down).
            if (launcher.getHotseat() != null
                    && launcher.getHotseat().isTouchOnIconWithSwipeGesture(ev.getX(), ev.getY(), GestureType.SWIPE_DOWN)) {
                return false;
            }
        }
        if (isTrackpadScroll(ev) || !mIsEnabledCheck.get()
                || AbstractFloatingView.getTopOpenViewWithType(mLauncher,
                AbstractFloatingView.TYPE_STATUS_BAR_SWIPE_DOWN_DISALLOW) != null || (
                shouldEnableMouseInteractionChanges(mLauncher.asContext())
                        && ev.getSource() == InputDevice.SOURCE_MOUSE)) {
            return false;
        } else {
            // For NORMAL state, only listen if the event originated above the navbar height
            DeviceProfile dp = mLauncher.getDeviceProfile();
            if (ev.getY() > (mLauncher.getDragLayer().getHeight() - dp.getInsets().bottom)) {
                return false;
            }
        }
        return true;
        // LC-Ignored: Always intercept downward swipes on all devices regardless if a proxy is active or not.
        // return SystemUiProxy.INSTANCE.get(mLauncher).isActive();
    }
}
