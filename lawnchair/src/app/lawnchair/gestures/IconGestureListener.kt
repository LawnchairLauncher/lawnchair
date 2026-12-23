package app.lawnchair.gestures

import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.lifecycleScope
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.gestures.type.GestureType
import app.lawnchair.launcher
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.BubbleTextView
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken
import kotlinx.coroutines.launch

class IconGestureListener(
    private val bubbleTextView: BubbleTextView,
    private val prefs: PreferenceManager2,
    private val componentKey: ComponentKey?,
) : AnimatedDirectionalGestureListener(bubbleTextView) {

    private val context get() = bubbleTextView.context

    private var cachedPreferences: Preferences? = null
    private var configuredGestures = emptySet<GestureType>()
    private var mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(context)

    override fun onSwipeRight(velocity: Float) = handleGesture(GestureType.SWIPE_RIGHT, velocity)
    override fun onSwipeLeft(velocity: Float) = handleGesture(GestureType.SWIPE_LEFT, velocity)
    override fun onSwipeTop(velocity: Float) = handleGesture(GestureType.SWIPE_UP, velocity)
    override fun onSwipeDown(velocity: Float) = handleGesture(GestureType.SWIPE_DOWN, velocity)

    override fun shouldTranslate(gestureType: GestureType, diff: Float): Boolean {
        return hasGestureConfigured(gestureType)
    }

    /** Check if there's any gesture configured for this entry */
    fun hasAnyGestureConfigured(): Boolean {
        return getConfiguredGestures().isNotEmpty()
    }

    /** Check if there's a horizontal gesture configured for this entry. (Swipe left/right) */
    fun hasHorizontalGestureConfigured(): Boolean {
        return hasGestureConfigured(GestureType.SWIPE_LEFT) ||
            hasGestureConfigured(GestureType.SWIPE_RIGHT)
    }

    /** Check if there's a vertical gesture configured for this entry. (Swipe up/down) */
    fun hasVerticalGestureConfigured(): Boolean {
        return hasGestureConfigured(GestureType.SWIPE_UP) ||
            hasGestureConfigured(GestureType.SWIPE_DOWN)
    }

    /** Check if there's a specific gesture configured for this entry
     * @param gestureType The type of gesture to check */
    private fun hasGestureConfigured(gestureType: GestureType): Boolean {
        return gestureType in getConfiguredGestures()
    }

    /**
     * Refreshes this listener's gesture cache whenever DataStore publishes a new preferences
     * snapshot. This keeps an existing icon in sync without parsing its JSON configuration on
     * every scroll event.
     */
    private fun getConfiguredGestures(): Set<GestureType> {
        val preferences = prefs.getCachedPreferences()
        if (preferences !== cachedPreferences) {
            cachedPreferences = preferences
            configuredGestures = GestureType.entries.filter { resolveGesture(it) != null }.toSet()
        }
        return configuredGestures
    }

    /** Launch gesture configured operation for a specific gesture type
     * @param gestureType The type of gesture that triggered the event */
    private fun handleGesture(gestureType: GestureType, velocity: Float): Boolean {
        val gesture = resolveGesture(gestureType) ?: return false

        Log.d("GESTURE_HANDLER", "Handling gesture: ${gestureType.name}")

        animateSwipe(gestureType, velocity)

        context.launcher.lifecycleScope.launch {
            Log.d("GESTURE_HANDLER", "Triggering gesture: ${gestureType.name}")
            mMSDLPlayerWrapper.playToken(MSDLToken.SWIPE_THRESHOLD_INDICATOR)
            gesture.createHandler(context).onTrigger(context.launcher)
        }

        return true
    }

    /** Get gesture handler for that app's component
     * @param gestureType The type of gesture to resolve for the current component */
    private fun resolveGesture(gestureType: GestureType): GestureHandlerConfig? {
        val currentComponentKey = componentKey ?: return null
        val gesture = prefs.getGestureForAppCached(currentComponentKey, gestureType)
        return gesture.takeUnless { it is GestureHandlerConfig.NoOp }
    }
}
