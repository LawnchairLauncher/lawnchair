package app.lawnchair.icons

import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.mono.MonoIconThemeController
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemedPackOnlyTest {
    private val background = ColorDrawable(Color.BLUE)
    private val foreground = ColorDrawable(Color.RED)
    private val appLayer = ColorDrawable(Color.WHITE)
    private val packLayer = ColorDrawable(Color.BLACK)

    private fun render(icon: Drawable) = object : BaseIconFactory(
        InstrumentationRegistry.getInstrumentation().targetContext,
        DisplayMetrics.DENSITY_XHIGH,
        96,
    ) {
        init {
            mThemeController = MonoIconThemeController()
        }
    }.createBadgedIconBitmap(icon)

    @Test
    fun missingPackIconKeepsColourLayersAndRemovesEmbeddedMonochrome() {
        val icon = CustomAdaptiveIconDrawable(background, foreground, appLayer)
        assertNotNull(render(icon).themedBitmap)
        val result = icon.withThemedPackOnly(null) as AdaptiveIconDrawable
        assertSame(icon.background, result.background)
        assertSame(icon.foreground, result.foreground)
        assertNull(render(result).themedBitmap)
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun missingPackIconSuppressesFrameworkMonochrome() {
        val icon = AdaptiveIconDrawable(background, foreground, appLayer)
        assertNotNull(render(icon).themedBitmap)
        assertNull(render(icon.withThemedPackOnly(null)).themedBitmap)
    }

    @Test
    fun packLayerReplacesAppLayer() {
        val icon = CustomAdaptiveIconDrawable(background, foreground, appLayer)
        val result = icon.withThemedPackOnly(packLayer)
        assertSame(packLayer, ExtendedBitmapDrawable.getMonochromeLayer(result))
        assertNotNull(render(result).themedBitmap)
    }

    @Test
    fun missingThemedIconKeepsRegularIconPackOrigin() {
        val icon = IconPackAdaptiveIconDrawable(background, foreground, appLayer)
        val result = icon.withThemedPackOnly(null)
        assertTrue((result as IconPackDrawable).isFromIconPack)
        assertNull(ExtendedBitmapDrawable.getMonochromeLayer(result))
    }

    @Test
    fun plainIconsAreUnchangedUnlessThePackHasArtwork() {
        val icon = ColorDrawable(Color.GREEN)
        assertSame(icon, icon.withThemedPackOnly(null))
        assertSame(packLayer, ExtendedBitmapDrawable.getMonochromeLayer(icon.withThemedPackOnly(packLayer)))
    }
}
