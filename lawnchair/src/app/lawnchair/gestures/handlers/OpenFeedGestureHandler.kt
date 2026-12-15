package app.lawnchair.gestures.handlers

import android.content.Context
import app.lawnchair.LawnchairLauncher

/** Opens the feed (the -1 screen), the same as swiping right on the first home screen page. */
class OpenFeedGestureHandler(context: Context) : GestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        launcher.overlayManager.openOverlay()
    }
}
