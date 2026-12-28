package app.lawnchair.icons.shape

import android.content.Context
import android.graphics.drawable.AdaptiveIconDrawable
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.SafeCloseable
import javax.inject.Inject

@LauncherAppSingleton
class IconShapeManager @Inject constructor(
    @ApplicationContext private val context: Context,
) : SafeCloseable {

    private val systemIconShape = getSystemShape()

    private fun getSystemShape(): IconShape.SystemBased {
        if (!Utilities.ATLEAST_O) throw RuntimeException("not supported on < oreo")

        val iconMask = AdaptiveIconDrawable(null, null).iconMask
        return IconShape.SystemBased(iconMask, context)
    }

    override fun close() {
        TODO("Not yet implemented")
    }

    companion object {
        @JvmField
        val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getIconShapeManager)

        fun getSystemIconShape(context: Context) = INSTANCE.get(context).systemIconShape

        @JvmStatic
        fun getWindowTransitionRadius(context: Context): Float {
            val prefs = PreferenceManager2.getInstance(context)
            return prefs.iconShape.firstCached().windowTransitionRadius
        }
    }
}
