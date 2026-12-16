package com.google.android.libraries.launcherclient;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Point;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Handler.Callback;
import android.os.Looper;
import android.os.Message;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;

import androidx.annotation.NonNull;
import androidx.core.os.BundleCompat;

import app.lawnchair.FeedBridge;
import app.lawnchair.FeedBridge.BridgeInfo;
import java.lang.ref.WeakReference;

public class LauncherClient {
    private static int apiVersion = -1;

    private ILauncherOverlay mOverlay;
    public final IScrollCallback mScrollCallback;

    public final BaseClientService mBaseService;
    public final LauncherClientService mLauncherService;

    public final BroadcastReceiver googleInstallListener = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && intent.getData() != null) {
                FeedBridge.refreshSignature(context, intent.getData().getSchemeSpecificPart());
            }
            loadApiVersion(context);
            reconnect();
        }
    };

    private int mActivityState = 0;
    int mServiceState = 0;
    public int mFlags;

    public LayoutParams mLayoutParams;
    public OverlayCallback mOverlayCallback;
    public final Activity mActivity;

    public boolean mDestroyed = false;
    private Bundle mLayoutBundle;

    public static class OverlayCallback extends ILauncherOverlayCallback.Stub implements Callback {
        public LauncherClient mClient;
        private final Handler mUIHandler = new Handler(Looper.getMainLooper(), this);
        public Window mWindow;
        private boolean mWindowHidden = false;
        public WindowManager mWindowManager;
        int mWindowShift;

        public void destroy() {
            mClient = null;
            mWindow = null;
            mWindowManager = null;
            mUIHandler.removeCallbacksAndMessages(null);
        }

        @Override
        public final void overlayScrollChanged(float f) {
            mUIHandler.removeMessages(2);
            Message.obtain(mUIHandler, 2, f).sendToTarget();
            if (f > 0f && mWindowHidden) {
                mWindowHidden = false;
            }
        }

        @Override
        public final void overlayStatusChanged(int i) {
            Message.obtain(mUIHandler, 4, i, 0).sendToTarget();
        }

        /**
         * Handles the {@link FeedRelay} launch-relay extension asked by patched feed providers
         * (Android 17 QPR2). Parsing only: policy lives in the scroll callback's
         * {@link ILaunchIntentRelayCallback} implementation (see OverlayCallbackImpl).
         */
        @Override
        public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == FeedRelay.TRANSACTION_LAUNCH_INTENT_RELAY) {
                data.enforceInterface(ILauncherOverlayCallback.DESCRIPTOR);
                Bundle payload = data.readBundle(getClass().getClassLoader());
                Intent intent = payload != null
                        ? BundleCompat.getParcelable(payload, FeedRelay.KEY_INTENT, Intent.class)
                        : null;
                LauncherClient client = mClient;
                boolean launched = intent != null && client != null
                        && client.mScrollCallback instanceof ILaunchIntentRelayCallback
                        && ((ILaunchIntentRelayCallback) client.mScrollCallback).onLaunchIntentRelay(intent);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(launched ? 1 : 0);
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }

        @Override
        public boolean handleMessage(@NonNull Message message) {
            if (mClient == null) {
                return true;
            }

            switch (message.what) {
                case 2:
                    if ((mClient.mServiceState & 1) != 0) {
                        float floatValue = (float) message.obj;
                        mClient.mScrollCallback.onOverlayScrollChanged(floatValue);
                    }
                    return true;
                case 3:
                    WindowManager.LayoutParams attributes = mWindow.getAttributes();
                    if ((Boolean) message.obj) {
                        attributes.x = mWindowShift;
                        attributes.flags |= 512;
                    } else {
                        attributes.x = 0;
                        attributes.flags &= -513;
                    }
                    mWindowManager.updateViewLayout(mWindow.getDecorView(), attributes);
                    return true;
                case 4:
                    mClient.setServiceState(message.arg1);
                    if (mClient.mScrollCallback instanceof ISerializableScrollCallback) {
                        ((ISerializableScrollCallback) mClient.mScrollCallback).setPersistentFlags(message.arg1);
                    }
                    return true;
                default:
                    return false;
            }
        }
    }

    public LauncherClient(Activity activity, IScrollCallback scrollCallback, StaticInteger flags) {
        mActivity = activity;
        mScrollCallback = scrollCallback;
        mBaseService = new BaseClientService(activity, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT
                | (Build.VERSION.SDK_INT >= 34 ? Context.BIND_ALLOW_ACTIVITY_STARTS : 0));
        mFlags = flags.mData;

        mLauncherService = LauncherClientService.getInstance(activity);
        mLauncherService.mClient = new WeakReference<>(this);
        mOverlay = mLauncherService.mOverlay;

        IntentFilter intentFilter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        intentFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        intentFilter.addDataScheme("package");
        intentFilter.addDataSchemeSpecificPart("com.google.android.googlequicksearchbox", 0);
        intentFilter.addDataSchemeSpecificPart(FeedBridge.REVANCED_GSA_PACKAGE, 0);
        mActivity.registerReceiver(googleInstallListener, intentFilter);
        // The install receiver above is unregistered with the activity, but the signature cache
        // outlives it for as long as this process does. A provider reinstalled with a different
        // signing key in between stays trusted under its old certificate for this client, so
        // re-read the cached hashes before anything consults them.
        FeedBridge.refreshSignatures(activity);

        if (apiVersion <= 0) {
            loadApiVersion(activity);
        }

        connect();
        if (mActivity.getWindow() != null &&
                mActivity.getWindow().peekDecorView() != null &&
                mActivity.getWindow().peekDecorView().isAttachedToWindow()) {
            onAttachedToWindow();
        }
    }

    public void setEnableFeed(boolean enable) {
        if (enable) {
            mFlags |= 1;
        } else {
            mFlags &= ~1;
        }
    }

    public final void onAttachedToWindow() {
        if (!mDestroyed) {
            setLayoutParams(mActivity.getWindow().getAttributes());
        }
    }

    public final void onDetachedFromWindow() {
        if (!mDestroyed) {
            setLayoutParams(null);
        }
    }

    public final void onResume() {
        if (!mDestroyed) {
            mActivityState |= 2;
            if (mOverlay != null && mLayoutParams != null) {
                try {
                    if (apiVersion < 4) {
                        mOverlay.onResume();
                    } else {
                        mOverlay.setActivityState(mActivityState);
                    }
                } catch (RemoteException ignored) {
                }
            }
        }
    }

    public final void onPause() {
        if (!mDestroyed) {
            mActivityState &= -3;
            if (mOverlay != null && mLayoutParams != null) {
                try {
                    if (apiVersion < 4) {
                        mOverlay.onPause();
                    } else {
                        mOverlay.setActivityState(mActivityState);
                    }
                } catch (RemoteException ignored) {
                }
            }
        }
    }

    public final void onStart() {
        Log.i("FEED", "1");
        if (!mDestroyed) {
            Log.i("FEED", "2");
            mLauncherService.setStopped(false);
            connect();
            mActivityState |= 1;
            if (mOverlay != null && mLayoutParams != null) {
                try {
                    mOverlay.setActivityState(mActivityState);
                } catch (RemoteException ignored) {
                }
            }
        }
    }

    public final void onStop() {
        if (!mDestroyed) {
            mLauncherService.setStopped(true);
            mBaseService.disconnect();
            mActivityState &= -2;
            if (!(mOverlay == null || mLayoutParams == null)) {
                try {
                    mOverlay.setActivityState(mActivityState);
                } catch (RemoteException ignored) {
                }
            }
        }
    }

    public void onDestroy() {
        mDestroyed = true;
        try {
            mActivity.unregisterReceiver(googleInstallListener);
        } catch (Exception ignored) {
            // LC-Ignored
        }
        if (mOverlayCallback != null) {
            mOverlayCallback.destroy();
            mOverlayCallback = null;
        }
        if (mLauncherService.mClient != null && mLauncherService.mClient.get() == this) {
            mLauncherService.mClient = null;
        }
        mBaseService.disconnect();
    }

    private void connect() {
        if (!mDestroyed && (!mLauncherService.connect() || !mBaseService.connect())) {
            mActivity.runOnUiThread(() -> setServiceState(0));
        }
    }

    public void reconnect() {
        mBaseService.disconnect();
        mLauncherService.disconnect();
        LauncherClient.loadApiVersion(mActivity);
        if ((mActivityState & 2) != 0) {
            connect();
        }
    }

    public final void setLayoutParams(LayoutParams layoutParams) {
        if (mLayoutParams != layoutParams) {
            mLayoutParams = layoutParams;
            if (mLayoutParams != null) {
                exchangeConfig();
            } else if (mOverlay != null) {
                try {
                    mOverlay.windowDetached(mActivity.isChangingConfigurations());
                } catch (RemoteException ignored) {
                }
                mOverlay = null;
            }
        }
    }

    public final void exchangeConfig() {
        if (mOverlay != null) {
            try {
                if (mOverlayCallback == null) {
                    mOverlayCallback = new OverlayCallback();
                }
                OverlayCallback overlayCallback = mOverlayCallback;
                overlayCallback.mClient = this;
                overlayCallback.mWindowManager = mActivity.getWindowManager();
                Point point = new Point();
                overlayCallback.mWindowManager.getDefaultDisplay().getRealSize(point);
                overlayCallback.mWindowShift = -Math.max(point.x, point.y);
                overlayCallback.mWindow = mActivity.getWindow();
                if (apiVersion < 3) {
                    mOverlay.windowAttached(mLayoutParams, mOverlayCallback, mFlags);
                } else {
                    Bundle bundle = new Bundle();
                    bundle.putParcelable("layout_params", mLayoutParams);
                    bundle.putParcelable("configuration", mActivity.getResources().getConfiguration());
                    bundle.putInt("client_options", mFlags);
                    if (mLayoutBundle != null) {
                        bundle.putAll(mLayoutBundle);
                    }
                    mOverlay.windowAttached2(bundle, mOverlayCallback);
                }
                if (apiVersion >= 4) {
                    mOverlay.setActivityState(mActivityState);
                } else if ((mActivityState & 2) != 0) {
                    mOverlay.onResume();
                } else {
                    mOverlay.onPause();
                }
            } catch (RemoteException ignored) {
            }
        }
    }

    private boolean isConnected() {
        return mOverlay != null;
    }

    public final void startScroll() {
        if (isConnected()) {
            try {
                mOverlay.startScroll();
            } catch (RemoteException ignored) {
            }
        }
    }

    public final void endScroll() {
        if (isConnected()) {
            try {
                mOverlay.endScroll();
            } catch (RemoteException ignored) {
            }
        }
    }

    public final void setScroll(float f) {
        if (isConnected()) {
            try {
                mOverlay.onScroll(f);
            } catch (RemoteException ignored) {
            }
        }
    }

    private int verifyAndGetAnimationFlags(int duration) {
        if ((duration <= 0) || (duration > 2047)) {
            throw new IllegalArgumentException("Invalid duration");
        }
        return 0x1 | duration << 2;
    }

    public final void hideOverlay(boolean feedRunning) {
        if (mOverlay != null) {
            try {
                mOverlay.closeOverlay(feedRunning ? 1 : 0);
            } catch (RemoteException ignored) {
            }
        }
    }

    public final void hideOverlay(int duration) {
        if (mOverlay != null) {
            try {
                mOverlay.closeOverlay(verifyAndGetAnimationFlags(duration));
            } catch (RemoteException ignored) {
            }
        }
    }

    // Only used for accessibility
    public final void showOverlay(boolean feedRunning) {
        if (mOverlay != null) {
            try {
                mOverlay.openOverlay(feedRunning ? 1 : 0);
            } catch (RemoteException ignored) {
            }
        }
    }

    public final boolean startSearch(byte[] bArr, Bundle bundle) {
        if (apiVersion >= 6 && mOverlay != null) {
            try {
                return mOverlay.startSearch(bArr, bundle);
            } catch (Throwable e) {
                Log.e("DrawerOverlayClient", "Error starting session for search", e);
            }
        }
        return false;
    }

    public final void redraw(Bundle layoutBundle) {
        mLayoutBundle = layoutBundle;
        if (mLayoutParams != null && apiVersion >= 7) {
            exchangeConfig();
        }
    }

    public final void redraw() {
        if (mLayoutParams != null && apiVersion >= 7) {
            exchangeConfig();
        }
    }

    final void setOverlay(ILauncherOverlay overlay) {
        mOverlay = overlay;
        if (mOverlay == null) {
            setServiceState(0);
        } else if (mLayoutParams != null) {
            exchangeConfig();
        }
    }

    void setServiceState(int serviceState) {
        if (mServiceState != serviceState) {
            mServiceState = serviceState;
            mScrollCallback.onServiceStateChanged((serviceState & 1) != 0);
        }
    }

    static Intent getIntent(Context context, boolean proxy) {
        BridgeInfo bridgeInfo = proxy ? FeedBridge.Companion.getInstance(context).resolveBridge() : null;
        String pkg = context.getPackageName();
        return new Intent("com.android.launcher3.WINDOW_OVERLAY")
                .setPackage(bridgeInfo != null ? bridgeInfo.getPackageName() : "com.google.android.googlequicksearchbox")
                .setData(Uri.parse("app://" +
                                pkg +
                                ":" +
                                Process.myUid())
                        .buildUpon()
                        .appendQueryParameter("v", Integer.toString(7))
                        .appendQueryParameter("cv", Integer.toString(9))
                        .build());
    }

    private static void loadApiVersion(Context context) {
        boolean useBridge = FeedBridge.useBridge(context);
        int version = readApiVersion(context, getIntent(context, useBridge), 0);
        if (useBridge && version == 0) {
            // Transparent bridges forward overlay transactions to the stock Google overlay but
            // declare no service.api.version of their own, so keep reading the backend's
            // advertised version; otherwise API-gated calls (redraw after a device profile
            // change, surface attachment) silently fall back to the legacy path. Providers that
            // serve the feed themselves, such as ReVanced GSA, declare their own metadata.
            version = readApiVersion(context, getIntent(context, false), 1);
        }
        apiVersion = version == 0 ? 1 : version;
    }

    private static int readApiVersion(Context context, Intent intent, int defaultValue) {
        ResolveInfo resolveService = context.getPackageManager()
                .resolveService(intent, PackageManager.GET_META_DATA);
        if (resolveService == null || resolveService.serviceInfo.metaData == null) {
            return defaultValue;
        }
        return resolveService.serviceInfo.metaData.getInt("service.api.version", defaultValue);
    }
}
