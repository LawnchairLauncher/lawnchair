package com.google.android.libraries.launcherclient;

import android.content.Intent;

/**
 * Optional {@link IScrollCallback} capability: start an activity on a feed provider's behalf with
 * the launcher's uid, which Android 17 QPR2 exempts as the home app while the provider rendering in
 * our overlay holds no focus. Called on a binder thread, so implementations can verify the caller
 * through {@link android.os.Binder#getCallingUid()}.
 */
public interface ILaunchIntentRelayCallback {
    boolean onLaunchIntentRelay(Intent intent);
}
