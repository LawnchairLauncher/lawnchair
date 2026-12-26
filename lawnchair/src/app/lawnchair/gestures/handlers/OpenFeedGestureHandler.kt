package app.lawnchair.gestures.handlers

import android.content.Context
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached

/** Opens the feed (the -1 screen), the same as swiping right on the first home screen page. */
class OpenFeedGestureHandler(context: Context) : GestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        // Like the feed swipe: nothing while the feed is turned off in settings, or before the
        // feed app has attached.
        if (!PreferenceManager2.getInstance(launcher).enableFeed.firstCached()) return
        if (!launcher.workspace.hasOverlay()) return
        launcher.overlayManager.openOverlay()
    }
}
