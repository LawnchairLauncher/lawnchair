package app.lawnchair.theme.blur

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator

/** Press motion for liquid glass menus, after the Liquidum project. */
object LiquidMenu {
    @JvmStatic
    fun apply(popup: ViewGroup) {
        popup.post {
            if (GlassTextColor.isLiquid(popup)) {
                decorate(popup)
            }
        }
    }

    private fun decorate(v: View) {
        if (v.isClickable && v.stateListAnimator == null) {
            v.stateListAnimator = swell()
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) decorate(v.getChildAt(i))
        }
    }

    /** A row swells under the finger and springs back. */
    private fun swell() = StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed), scaleTo(1.06f))
        addState(intArrayOf(), scaleTo(1f))
    }

    private fun scaleTo(value: Float) = ObjectAnimator().apply {
        setValues(
            PropertyValuesHolder.ofFloat(View.SCALE_X, value),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, value),
        )
        duration = 220
        interpolator = OvershootInterpolator(3f)
    }
}
