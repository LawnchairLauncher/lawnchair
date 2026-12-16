package com.google.android.libraries.launcherclient;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.IBinder;

import java.lang.ref.WeakReference;

public class LauncherClientService extends BaseClientService {
    @SuppressLint("StaticFieldLeak")
    public static LauncherClientService sInstance;
    public ILauncherOverlay mOverlay;
    public WeakReference<LauncherClient> mClient;
    private boolean mStopped;

    static LauncherClientService getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new LauncherClientService(context.getApplicationContext());
        }
        return sInstance;
    }

    private LauncherClientService(Context context) {
        // BIND_ALLOW_ACTIVITY_STARTS (Android 14+) registers this launcher's uid as a
        // BAL-opt-in client of the feed service, letting the feed provider launch link
        // intents while rendering into our window (BAL_ALLOW_BOUND_BY_FOREGROUND).
        super(context, Context.BIND_AUTO_CREATE | Context.BIND_WAIVE_PRIORITY
                | (Build.VERSION.SDK_INT >= 34 ? Context.BIND_ALLOW_ACTIVITY_STARTS : 0));
    }

    public final void setStopped(boolean stopped) {
        mStopped = stopped;
        cleanUp();
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder service) {
        setClient(ILauncherOverlay.Stub.asInterface(service));
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        setClient(null);
        cleanUp();
    }

    private void cleanUp() {
        if (mStopped && mOverlay == null) {
            disconnect();
        }
    }

    private void setClient(ILauncherOverlay overlay) {
        mOverlay = overlay;
        LauncherClient client = getClient();
        if (client != null) {
            client.setOverlay(mOverlay);
        }
    }

    public final LauncherClient getClient() {
        return mClient != null ? mClient.get() : null;
    }
}
