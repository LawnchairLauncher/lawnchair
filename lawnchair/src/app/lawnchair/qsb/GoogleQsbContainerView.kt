package app.lawnchair.qsb

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.AttributeSet
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.R
import com.android.launcher3.qsb.QsbContainerView

class GoogleQsbContainerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : QsbContainerView(context, attrs, defStyleAttr) {

    init {
        val prefs2 = PreferenceManager2.getInstance(context)
        val themed = prefs2.themedHotseatQsb.firstCached()
        val verticalPadding = resources.getDimensionPixelSize(R.dimen.qsb_widget_vertical_padding)
        val cornerRadius = resources.getDimension(R.dimen.qsb_widget_height) / 2f
        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            setColor(getHotseatBackgroundColor(context, themed))
        }
        background = InsetDrawable(pill, 0, verticalPadding, 0, verticalPadding)
    }

    class QsbFragment : QsbContainerView.QsbFragment() {
        override fun isQsbEnabled(): Boolean = true
    }
}
