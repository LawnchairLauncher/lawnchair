package app.lawnchair.icons

import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.util.DisplayMetrics
import androidx.core.graphics.drawable.toBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.LauncherAppState
import com.android.launcher3.R
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.ClockDrawableWrapper
import com.android.launcher3.icons.IconProvider
import com.android.launcher3.icons.mono.MonoIconThemeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
    @SdkSuppress(minSdkVersion = 33)
    fun switchingSourcesRefreshesTheProviderAndPreservesPriority() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = PreferenceManager.getInstance(context)
        val provider = LauncherAppState.getInstance(context).iconProvider
        val app = ApplicationInfo(context.applicationInfo).apply { icon = R.drawable.ic_launcher_home }
        fun renderedIcon() = render(provider.getIcon(app, DisplayMetrics.DENSITY_XHIGH))

        val priority = prefs.prioritizeThemedIconSource.get()
        withThemedPack(prefs, context.packageName) {
            assertTrue(prefs.useAppThemedIcons.defaultValue)
            prefs.useAppThemedIcons.set(true)
            val state = provider.getStateForApp(app)
            assertNotNull(renderedIcon().themedBitmap)

            prefs.useAppThemedIcons.set(false)
            assertNotEquals(state, provider.getStateForApp(app))
            assertNull(renderedIcon().themedBitmap)

            prefs.themedIconPackPackage.set("")
            assertNotNull(renderedIcon().themedBitmap)
            prefs.themedIconPackPackage.set(context.packageName)
            assertNull(renderedIcon().themedBitmap)

            prefs.forceIconMonochrome.set(true)
            assertNotNull(renderedIcon().themedBitmap)
            prefs.forceIconMonochrome.set(false)
            prefs.useAppThemedIcons.set(true)
            assertNotNull(renderedIcon().themedBitmap)
            assertEquals(priority, prefs.prioritizeThemedIconSource.get())
        }
    }

    private fun withThemedPack(prefs: PreferenceManager, pack: String, block: () -> Unit) {
        val previousPack = prefs.themedIconPackPackage.get()
        val previousTheming = prefs.themedIcons.get()
        val previousAppIcons = prefs.useAppThemedIcons.get()
        val previousEnforce = prefs.forceIconMonochrome.get()
        try {
            prefs.themedIcons.set(true)
            prefs.forceIconMonochrome.set(false)
            prefs.themedIconPackPackage.set(pack)
            block()
        } finally {
            prefs.useAppThemedIcons.set(previousAppIcons)
            prefs.forceIconMonochrome.set(previousEnforce)
            prefs.themedIconPackPackage.set(previousPack)
            prefs.themedIcons.set(previousTheming)
            // Wait for pending SharedPreferences.apply() writes before instrumentation exits.
            assertTrue(prefs.sp.edit().commit())
        }
    }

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

    @Test
    fun calendarPackUsesTheRequestedDayWithoutReusingTheAppLayer() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val calendar = CalendarThemeData(resources, R.array.grayscale_calendar_icons)
        val icon = CustomAdaptiveIconDrawable(background, foreground, appLayer)
        for ((index, id) in listOf(0 to R.drawable.themed_icon_calendar_1, 30 to R.drawable.themed_icon_calendar_31)) {
            val result = icon.withThemedPackOnly(calendar.loadDay(index))
            val actual = requireNotNull(ExtendedBitmapDrawable.getMonochromeLayer(result))
            val expected = IconProvider.ThemeData(resources, id).loadPaddedDrawable()
            assertTrue(expected.toBitmap(96, 96).sameAs(actual.toBitmap(96, 96)))
        }
        assertNull(calendar.loadDay(31))
    }

    @Test
    fun missingClockArtworkKeepsLiveHandsWithoutTheAppTheme() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val extras = Bundle().apply {
            putInt("com.android.launcher3.LEVEL_PER_TICK_ICON_ROUND", 1)
            putInt("com.android.launcher3.HOUR_LAYER_INDEX", 0)
        }
        val clock = ClockDrawableWrapper.forExtras(extras) {
            CustomAdaptiveIconDrawable(background, LayerDrawable(arrayOf(foreground)), LayerDrawable(arrayOf(appLayer)))
        }
        assertNotNull(clock.monochrome)
        for (metadata in listOf(null, ClockMetadata(0, -1, -1, 0, 0, 0))) {
            val result = clock.withoutAppClockTheme(metadata) { extras }
            assertNull(ExtendedBitmapDrawable.getMonochromeLayer(result))
            val drawable = render(result).newIcon(context, BitmapInfo.FLAG_THEMED)
            assertTrue(drawable is Runnable)
            assertTrue(!drawable.isThemed())
        }
    }

    @Test
    fun losingProfileAccessDoesNotRestoreTheAppTheme() {
        val clock = ClockDrawableWrapper.forMeta(0, ClockMetadata(0, -1, -1, 0, 0, 0)) {
            CustomAdaptiveIconDrawable(background, LayerDrawable(arrayOf(foreground)), LayerDrawable(arrayOf(appLayer)))
        }
        assertNotNull(clock.monochrome)
        for (failure in listOf(PackageManager.NameNotFoundException(), SecurityException())) {
            val result = clock.withoutAppClockTheme(null) { throw failure }
            assertNull(ExtendedBitmapDrawable.getMonochromeLayer(result))
            assertNull(render(result).themedBitmap)
        }
    }

    // Run with -e workClockOnly true on a device with Clock installed only in a managed profile.
    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun workProfileOnlyClockKeepsLiveHandsWithoutTheAppTheme() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("workClockOnly") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = requireNotNull(context.getSystemService(LauncherApps::class.java))
        val clock = context.getString(R.string.clock_component_name)
        val pkg = requireNotNull(ComponentName.unflattenFromString(clock)).packageName
        val user = apps.profiles.single { it != Process.myUserHandle() && apps.getActivityList(pkg, it).isNotEmpty() }
        assertTrue(apps.getActivityList(pkg, Process.myUserHandle()).isEmpty())
        val app = requireNotNull(apps.getApplicationInfo(pkg, 0, user))
        assertEquals(user, UserHandle.getUserHandleForUid(app.uid))
        val provider = LauncherAppState.getInstance(context).iconProvider
        val prefs = PreferenceManager.getInstance(context)
        withThemedPack(prefs, context.packageName) {
            prefs.useAppThemedIcons.set(false)
            val result = provider.getIcon(app, DisplayMetrics.DENSITY_XHIGH)
            assertTrue(result is ClockDrawableWrapper)
            assertNull(ExtendedBitmapDrawable.getMonochromeLayer(result))
            val drawable = render(result).newIcon(context, BitmapInfo.FLAG_THEMED)
            assertTrue(drawable is Runnable)
            assertTrue(!drawable.isThemed())
        }
    }
}
