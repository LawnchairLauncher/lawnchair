package com.google.android.libraries.launcherclient;

import android.content.Intent;

/**
 * Optional capability of an {@link IScrollCallback}: start an activity on a feed provider's
 * behalf using the launcher's (home app) uid.
 *
 * <p>Android 17 QPR2's DifferentDisplayLaunchCheck rejects launches that carry an explicit
 * launch display id unless the launching uid was recently focused on the target display or is
 * exempt; the home app is exempt. Feed providers render into the launcher's overlay window but
 * never hold focus, so patched providers ask the launcher to perform the launch instead (see
 * {@link FeedRelay}).
 *
 * <p>Invoked synchronously on a binder thread with the provider's calling identity set, so
 * implementations can verify the caller via {@link android.os.Binder#getCallingUid()}.
 */
public interface ILaunchIntentRelayCallback {
    boolean onLaunchIntentRelay(Intent intent);
}
