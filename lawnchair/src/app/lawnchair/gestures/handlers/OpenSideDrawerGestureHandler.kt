package app.lawnchair.gestures.handlers

import android.content.Context
import app.lawnchair.LawnchairLauncher
import app.lawnchair.sidedrawer.SideDrawer
import com.android.launcher3.Utilities

/**
 * Opens the [SideDrawer] from the start edge. An edge swipe opens it from the edge it started at
 * instead, see [app.lawnchair.gestures.EdgeSwipeTouchController].
 */
class OpenSideDrawerGestureHandler(context: Context) : GestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        SideDrawer.show(launcher, fromLeft = !Utilities.isRtl(launcher.resources))
    }
}
