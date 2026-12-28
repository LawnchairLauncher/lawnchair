package app.lawnchair.gestures

import android.content.Context
import android.view.View
import android.view.ViewConfiguration
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import app.lawnchair.animation.PhysicsAnimator
import app.lawnchair.gestures.type.GestureType
import kotlin.math.abs

abstract class AnimatedDirectionalGestureListener(
    protected val view: View,
    ctx: Context = view.context,
) : DirectionalGestureListener(ctx) {

    protected val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    protected var scrollLock = ScrollLock.NONE
    protected var isAnimating = false

    protected enum class ScrollLock { NONE, HORIZONTAL, VERTICAL }

    override fun onScroll(diffX: Float, diffY: Float) {
        if (scrollLock == ScrollLock.NONE) {
            val absX = abs(diffX)
            val absY = abs(diffY)
            if (absX > touchSlop || absY > touchSlop) {
                if (isAnimating || view.translationX != 0f || view.translationY != 0f) {
                    PhysicsAnimator.getInstance(view).cancel()
                    isAnimating = false
                }
                scrollLock = if (absX > absY) ScrollLock.HORIZONTAL else ScrollLock.VERTICAL
            } else {
                return
            }
        }

        if (scrollLock == ScrollLock.HORIZONTAL) {
            val gestureType = if (diffX > 0) GestureType.SWIPE_RIGHT else GestureType.SWIPE_LEFT
            val apply = shouldTranslate(gestureType, diffX)
            view.translationX = if (apply) diffX * TRANSLATION_FACTOR else 0f
            view.translationY = 0f
        } else {
            val gestureType = if (diffY > 0) GestureType.SWIPE_DOWN else GestureType.SWIPE_UP
            val apply = shouldTranslate(gestureType, diffY)
            view.translationY = if (apply) diffY * TRANSLATION_FACTOR else 0f
            view.translationX = 0f
        }
    }

    override fun onActionUp(handled: Boolean) {
        scrollLock = ScrollLock.NONE
        if (!handled && (view.translationX != 0f || view.translationY != 0f)) {
            springBackToZero()
        }
    }

    protected fun springBackToZero() {
        isAnimating = true
        PhysicsAnimator.getInstance(view)
            .spring(DynamicAnimation.TRANSLATION_X, 0f, 0f, SpringForce.STIFFNESS_HIGH, SpringForce.DAMPING_RATIO_NO_BOUNCY)
            .spring(DynamicAnimation.TRANSLATION_Y, 0f, 0f, SpringForce.STIFFNESS_HIGH, SpringForce.DAMPING_RATIO_NO_BOUNCY)
            .start()
    }

    protected fun animateSwipe(gestureType: GestureType, velocity: Float) {
        // We spring back to 0, but use the swipe velocity to "overshoot" naturally,
        // then dampen the velocity slightly so the icon doesn't fly off-screen
        val (velX, velY) = when (gestureType) {
            GestureType.SWIPE_RIGHT, GestureType.SWIPE_LEFT -> (velocity * VELOCITY_FACTOR) to 0f
            GestureType.SWIPE_UP, GestureType.SWIPE_DOWN -> 0f to (velocity * VELOCITY_FACTOR)
        }

        PhysicsAnimator.getInstance(view)
            .spring(DynamicAnimation.TRANSLATION_X, 0f, velX, SpringForce.STIFFNESS_MEDIUM, SpringForce.DAMPING_RATIO_NO_BOUNCY)
            .spring(DynamicAnimation.TRANSLATION_Y, 0f, velY, SpringForce.STIFFNESS_MEDIUM, SpringForce.DAMPING_RATIO_NO_BOUNCY)
            .start()
    }

    protected open fun shouldTranslate(gestureType: GestureType, diff: Float): Boolean = true
}
