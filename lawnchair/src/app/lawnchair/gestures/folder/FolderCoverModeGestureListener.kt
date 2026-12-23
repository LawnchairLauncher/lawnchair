package app.lawnchair.gestures.folder

import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.lifecycleScope
import app.lawnchair.gestures.AnimatedDirectionalGestureListener
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.gestures.type.GestureType
import app.lawnchair.launcher
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken
import kotlinx.coroutines.launch

/**
 * Runs a cover-mode folder icon's swipe gestures. Each direction performs the action configured
 * for this folder (see [PreferenceManager2.getGestureForFolder]); by default swipe up opens the
 * folder and the other directions do nothing. The icon follows the finger in the directions that
 * have an action. Taps (which launch the cover app, see [FolderCoverMode]) and unconfigured
 * directions are left untouched, so reordering and workspace-wide swipes keep working as usual.
 */
class FolderCoverModeGestureListener(
    private val folderIcon: FolderIcon,
    private val prefs: PreferenceManager2,
) : AnimatedDirectionalGestureListener(folderIcon) {

    private val context get() = folderIcon.context
    private var cachedPreferences: Preferences? = null
    private var configuredGestures = emptySet<GestureType>()

    override fun onSwipeTop(velocity: Float) = handleGesture(GestureType.SWIPE_UP, velocity)
    override fun onSwipeDown(velocity: Float) = handleGesture(GestureType.SWIPE_DOWN, velocity)
    override fun onSwipeLeft(velocity: Float) = handleGesture(GestureType.SWIPE_LEFT, velocity)
    override fun onSwipeRight(velocity: Float) = handleGesture(GestureType.SWIPE_RIGHT, velocity)

    // Only the directions with an action move the icon; the others belong to the home screen.
    override fun shouldTranslate(gestureType: GestureType, diff: Float): Boolean = folderIcon.isCoverSwipeGestureEnabled() && isConfigured(gestureType)

    /** Runs the action for swiping [direction], as if the folder had been swiped that way. */
    fun runGesture(direction: GestureType): Boolean = handleGesture(direction, 0f)

    /** Whether swiping [direction] does something on this folder. */
    fun isConfigured(direction: GestureType): Boolean = direction in getConfiguredGestures()

    /** Whether swipe up or swipe down does something on this folder. */
    fun hasVerticalGestureConfigured(): Boolean = getConfiguredGestures().any {
        it == GestureType.SWIPE_UP || it == GestureType.SWIPE_DOWN
    }

    /** Whether swipe left or swipe right does something on this folder. */
    fun hasHorizontalGestureConfigured(): Boolean = getConfiguredGestures().any {
        it == GestureType.SWIPE_LEFT || it == GestureType.SWIPE_RIGHT
    }

    /**
     * Directions with an action, recomputed only when DataStore publishes a new preferences
     * snapshot: the workspace and the touch controllers ask on every touch down.
     */
    private fun getConfiguredGestures(): Set<GestureType> {
        val preferences = prefs.getCachedPreferences()
        if (preferences !== cachedPreferences) {
            cachedPreferences = preferences
            configuredGestures = GestureType.entries.filter { resolveGesture(it) != null }.toSet()
        }
        return configuredGestures
    }

    private fun resolveGesture(gestureType: GestureType): GestureHandlerConfig? = prefs.getGestureForFolderCached(folderIcon.mInfo.id, gestureType)
        .takeUnless { it is GestureHandlerConfig.NoOp }

    private fun handleGesture(gestureType: GestureType, velocity: Float): Boolean {
        // Off in edit mode, like app icon swipe gestures.
        if (!folderIcon.isCoverSwipeGestureEnabled()) return false
        val gesture = resolveGesture(gestureType) ?: return false
        folderIcon.cancelLongPress()
        animateSwipe(gestureType, velocity)
        val handled = when (gesture) {
            GestureHandlerConfig.OpenFolder -> openFolder()

            GestureHandlerConfig.LaunchCoverApp -> FolderCoverMode.launchCoverApp(folderIcon, folderIcon)

            else -> {
                context.launcher.lifecycleScope.launch {
                    gesture.createHandler(context).onTrigger(context.launcher)
                }
                true
            }
        }
        if (handled) {
            MSDLPlayerWrapper.INSTANCE.get(context).playToken(MSDLToken.SWIPE_THRESHOLD_INDICATOR)
        }
        return handled
    }

    private fun openFolder(): Boolean {
        val folder = folderIcon.folder ?: return false
        if (folder.isOpen || folder.isDestroyed) return false
        folder.animateOpen()
        return true
    }
}
