package app.lawnchair.compatlib.thirteen;

import android.app.ActivityOptions;
import android.content.Context;
import android.os.Handler;
import android.view.RemoteAnimationAdapter;
import android.window.RemoteTransition;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import app.lawnchair.compatlib.twelve.ActivityOptionsCompatVS;

@RequiresApi(33)
public class ActivityOptionsCompatVT extends ActivityOptionsCompatVS {

    @NonNull
    @Override
    public ActivityOptions makeRemoteAnimation(
            @Nullable RemoteAnimationAdapter remoteAnimationAdapter,
            @Nullable Object remoteTransition,
            @Nullable String debugName) {
        return ActivityOptions.makeRemoteAnimation(
                remoteAnimationAdapter, (RemoteTransition) remoteTransition);
    }

    @NonNull
    @Override
    public ActivityOptions makeCustomAnimation(
            @NonNull Context context,
            int enterResId,
            int exitResId,
            @NonNull Handler callbackHandler,
            Runnable callback,
            Runnable finishedListener) {
        // LC-Note: not makeCustomTaskAnimation. It sets overrideTaskTransition, which needs
        // START_TASKS_FROM_RECENTS (system launchers only), so Android 13 rejects the start; for
        // widget configure activities (sent as a PendingIntent) it fails silently.
        try {
            return ActivityOptions.makeCustomAnimation(
                    context,
                    enterResId,
                    exitResId,
                    0 /* backgroundColor */,
                    callbackHandler,
                    elapsedRealTime -> {
                        if (callback != null) {
                            callbackHandler.post(callback);
                        }
                    },
                    elapsedRealTime -> {
                        if (finishedListener != null) {
                            callbackHandler.post(finishedListener);
                        }
                    });
        } catch (Throwable t) {
            // Hidden overload missing or blocked on this ROM.
            return ActivityOptions.makeCustomAnimation(context, enterResId, exitResId);
        }
    }
}
