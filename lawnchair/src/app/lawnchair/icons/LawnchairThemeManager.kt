package app.lawnchair.icons

import android.content.Context
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import app.lawnchair.data.iconoverride.IconOverrideRepository
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.icons.picker.IconPickerItem
import app.lawnchair.icons.picker.IconType
import app.lawnchair.icons.shape.IconShape
import app.lawnchair.icons.shape.PathShapeDelegate
import app.lawnchair.preferences.PreferenceChangeListener
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.theme.ThemeProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.concurrent.annotations.Ui
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.IconThemeController
import com.android.launcher3.icons.SourceHint
import com.android.launcher3.icons.ThemedBitmap
import com.android.launcher3.icons.mono.MonoIconThemeController
import com.android.launcher3.icons.mono.ThemedIconDrawable
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.DaggerSingletonTracker
import com.android.launcher3.util.DisplayController
import com.android.launcher3.util.LooperExecutor
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus

@LauncherAppSingleton
class LawnchairThemeManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    @Ui private val uiExecutor: LooperExecutor,
    private val prefs: LauncherPrefs,
    private val iconControllerFactory: IconControllerFactory,
    private val lifecycle: DaggerSingletonTracker,
    private val prefs2: PreferenceManager2,
    private val prefs1: PreferenceManager,
    private val themeProvider: ThemeProvider,
) : ThemeManager(
    context,
    uiExecutor,
    prefs,
    iconControllerFactory,
    lifecycle,
) {
    private val statePrefs1 = listOf(
        prefs1.wrapAdaptiveIcons,
        prefs1.transparentIconBackground,
        prefs1.shadowBGIcons,
        prefs1.coloredBackgroundLightness,
        prefs1.forceIconMonochrome,
        prefs1.prioritizeThemedIconSource,
        prefs1.launcherTheme,
    )

    private val prefListener = PreferenceChangeListener {
        uiExecutor.execute { verifyIconState() }
    }

    private val overrideRepo = IconOverrideRepository.INSTANCE.get(context)

    private val monoThemeController = OverrideAwareIconThemeController(
        delegate = MonoIconThemeController(),
        isOverrideKey = ::isOverrideKey,
    )

    private val forcedMonoThemeController = OverrideAwareIconThemeController(
        delegate = MonoIconThemeController(shouldForceThemeIcon = true),
        isOverrideKey = ::isOverrideKey,
    )

    override var iconState = parseIconStateV2(null)

    init {
        val scope = MainScope() + CoroutineName("LawnchairThemeManager")
        merge(
            prefs2.iconShape.get(),
            prefs2.customIconShape.get(),
            prefs2.folderShape.get(),
            prefs2.customFolderShape.get(),
        ).onEach { verifyIconState() }
            .launchIn(scope)

        val colorSchemeChangeListener = object : ThemeProvider.ColorSchemeChangeListener {
            @Volatile
            private var isDestroyed = false

            override fun onColorSchemeChanged() {
                synchronized(this) {
                    if (isDestroyed) return
                    uiExecutor.execute {
                        synchronized(this) {
                            if (isDestroyed) return@execute
                            verifyIconState()
                        }
                    }
                }
            }

            fun destroy() {
                synchronized(this) {
                    isDestroyed = true
                    themeProvider.removeListener(this)
                }
            }
        }
        themeProvider.addListener(colorSchemeChangeListener)

        val displayController = DisplayController.INSTANCE.get(context)
        val displayInfoChangeListener = DisplayController.DisplayInfoChangeListener { _, _, flags ->
            if (flags and DisplayController.CHANGE_NIGHT_MODE != 0) {
                uiExecutor.execute { verifyIconState() }
            }
        }
        displayController.addChangeListener(displayInfoChangeListener)

        statePrefs1.forEach { it.addListener(prefListener) }

        lifecycle.addCloseable {
            colorSchemeChangeListener.destroy()
            scope.cancel()
            displayController.removeChangeListener(displayInfoChangeListener)
            statePrefs1.forEach { it.removeListener(prefListener) }
        }
    }

    override fun verifyIconState() {
        val newState = parseIconStateV2(iconState)
        if (newState == iconState) return
        iconState = newState

        listeners.forEach { it.onThemeChanged() }
    }

    private fun prefs1State(): String = statePrefs1.joinToString(",") { it.get().toString() }

    private fun parseIconStateV2(oldState: IconState?): IconState {
        val currentAppShape: IconShape = try {
            prefs2.iconShape.firstCached()
        } catch (e: Exception) {
            Log.d(TAG, "Error getting icon shape", e)
            IconShape.Circle
        }

        val currentFolderShape: IconShape = try {
            prefs2.folderShape.firstCached()
        } catch (e: Exception) {
            Log.d(TAG, "Error getting folder shape", e)
            IconShape.Circle
        }

        val currentPrefs1State = prefs1State()
        val appShapeKey = currentAppShape.getHashString() + currentPrefs1State
        val folderShapeKey = currentFolderShape.getHashString() + currentPrefs1State
        val themeController = iconControllerFactory.createThemeController()?.let {
            if (prefs1.forceIconMonochrome.get()) {
                forcedMonoThemeController
            } else {
                monoThemeController
            }
        }
        val themedColorsKey =
            if (themeController != null) {
                ThemedIconDrawable.getColors(context).joinToString(",")
            } else {
                ""
            }
        val combinedKey = "$appShapeKey:$folderShapeKey:$themedColorsKey"

        val appShape =
            if (oldState != null && (oldState.iconShape as? PathShapeDelegate)?.iconShape == currentAppShape) {
                oldState.iconShape
            } else {
                PathShapeDelegate(currentAppShape)
            }

        val folderShape =
            if (oldState != null && (oldState.folderShape as? PathShapeDelegate)?.iconShape == currentFolderShape) {
                oldState.folderShape
            } else {
                PathShapeDelegate(currentFolderShape)
            }

        return IconState(
            iconMask = combinedKey,
            folderRadius = 1f,
            shapeRadius = 1f,
            themeController = themeController,
            iconShape = appShape,
            folderShape = folderShape,
        )
    }

    private fun isOverrideKey(sourceHint: SourceHint?): Boolean {
        val key = sourceHint?.key ?: return false
        val item = overrideRepo.overridesMap[key] ?: return false
        // If the selected override drawable is unavailable, the provider shows a styled system
        // fallback instead. Do not suppress styling for that fallback. The provider records this
        // while resolving icons; after a restart, check availability before suppressing cached
        // themed data.
        OverrideIconMarker.getOverrideDrawableAvailability(key)?.let { return it }
        val available = isOverrideDrawableAvailable(key, item)
        OverrideIconMarker.setOverrideDrawableAvailability(key, available)
        return available
    }

    private fun isOverrideDrawableAvailable(key: ComponentKey, item: IconPickerItem): Boolean {
        val iconEntry = item.toIconEntry().let { entry ->
            if (entry.type == IconType.Calendar) {
                val day = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH) - 1
                entry.resolveDynamicCalendar(day)
            } else {
                entry
            }
        }
        val iconDpi = context.resources.configuration.densityDpi
        return try {
            IconPackProvider.INSTANCE.get(context).getDrawable(iconEntry, iconDpi, key.user) != null
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to resolve override drawable for $key", t)
            false
        }
    }
}

/** Tracks drawables that show a user-selected per-app icon override. */
object OverrideIconMarker {
    private val markedIcons = WeakHashMap<Drawable, Unit>()
    private val overrideAvailability = ConcurrentHashMap<ComponentKey, Boolean>()

    fun mark(drawable: Drawable) {
        synchronized(markedIcons) {
            markedIcons[drawable] = Unit
        }
    }

    fun isMarked(drawable: Drawable?): Boolean {
        if (drawable == null) return false
        return synchronized(markedIcons) {
            markedIcons.containsKey(drawable)
        }
    }

    fun setOverrideDrawableAvailability(key: ComponentKey, available: Boolean) {
        overrideAvailability[key] = available
    }

    fun getOverrideDrawableAvailability(key: ComponentKey): Boolean? = overrideAvailability[key]
}

/**
 * Returns null from the mono theme controller for per-app icon overrides so the bitmap factory
 * does not replace the user-selected icon with a themed or forced monochrome variant.
 */
private class OverrideAwareIconThemeController(
    private val delegate: IconThemeController,
    private val isOverrideKey: (SourceHint?) -> Boolean,
) : IconThemeController {

    override val themeID: String
        get() = delegate.themeID

    override fun createThemedBitmap(
        icon: AdaptiveIconDrawable,
        info: BitmapInfo,
        factory: BaseIconFactory,
        sourceHint: SourceHint?,
    ): ThemedBitmap? {
        if (isOverrideIcon(icon) || isOverrideKey(sourceHint)) return null
        return delegate.createThemedBitmap(icon, info, factory, sourceHint)
    }

    override fun createThemedBitmap(
        monochrome: Drawable,
        shapePath: Path,
        info: BitmapInfo,
        factory: BaseIconFactory,
        sourceHint: SourceHint?,
    ): ThemedBitmap? {
        if (isOverrideIcon(monochrome) || isOverrideKey(sourceHint)) return null
        return delegate.createThemedBitmap(monochrome, shapePath, info, factory, sourceHint)
    }

    override fun decode(
        data: ByteArray,
        info: BitmapInfo,
        factory: BaseIconFactory,
        sourceHint: SourceHint,
    ): ThemedBitmap {
        // Cached rows may contain themed data for an app that now has a per-app override.
        if (isOverrideKey(sourceHint)) return ThemedBitmap.NOT_SUPPORTED
        return delegate.decode(data, info, factory, sourceHint)
    }

    override fun createThemedAdaptiveIcon(
        context: Context,
        originalIcon: AdaptiveIconDrawable,
        info: BitmapInfo?,
    ): AdaptiveIconDrawable? {
        if (isOverrideIcon(originalIcon)) return originalIcon
        return delegate.createThemedAdaptiveIcon(context, originalIcon, info)
    }

    private fun isOverrideIcon(drawable: Drawable?): Boolean = OverrideIconMarker.isMarked(drawable) ||
        OverrideIconMarker.isMarked(ExtendedBitmapDrawable.getMonochromeLayer(drawable))
}

private const val TAG = "LawnchairThemeManager"
