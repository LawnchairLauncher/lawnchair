package app.lawnchair.icons

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_DATE_CHANGED
import android.content.Intent.ACTION_PACKAGE_ADDED
import android.content.Intent.ACTION_PACKAGE_CHANGED
import android.content.Intent.ACTION_PACKAGE_REMOVED
import android.content.Intent.ACTION_TIMEZONE_CHANGED
import android.content.Intent.ACTION_TIME_CHANGED
import android.content.Intent.ACTION_TIME_TICK
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.UserHandle
import android.os.UserManager
import android.util.ArrayMap
import android.util.Log
import androidx.core.content.getSystemService
import androidx.core.content.res.use
import app.lawnchair.data.iconoverride.IconOverrideRepository
import app.lawnchair.icons.iconpack.IconPack
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.icons.picker.IconEntry
import app.lawnchair.icons.picker.IconType
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.util.MultiSafeCloseable
import app.lawnchair.util.isPackageInstalled
import app.lawnchair.util.requireSystemService
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.ClockDrawableWrapper
import com.android.launcher3.icons.IconProvider
import com.android.launcher3.icons.LauncherIconProvider
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.SafeCloseable
import javax.inject.Inject
import org.xmlpull.v1.XmlPullParser

@LauncherAppSingleton
class LawnchairIconProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    val themeManager: ThemeManager,
) : LauncherIconProvider(
    context,
    themeManager,
) {
    private val prefs = PreferenceManager.getInstance(context)
    private val themedIconsEnabled get() = prefs.themedIcons.get()

    private val iconPackPref = prefs.iconPackPackage
    private val themedIconSourcePref = prefs.themedIconPackPackage

    private val prioritizeThemedIconSource get() = prefs.prioritizeThemedIconSource.get()

    private val iconPackProvider = IconPackProvider.INSTANCE.get(context)
    private val overrideRepo = IconOverrideRepository.INSTANCE.get(context)

    private val iconPack
        get() = iconPackProvider.getIconPack(iconPackPref.get())?.apply { loadBlocking() }
    private val themedIconSource
        get() = iconPackProvider.getIconPack(themedIconSourcePref.get())?.apply { loadBlocking() }

    private val themeMapLock = Any()
    private var themeMapName: String = ""
    private var themeMapEnabled: Boolean? = null
    private var _themeMap: Map<String, ThemeData>? = null

    val themeMap: Map<String, ThemeData>
        get() = synchronized(themeMapLock) {
            val sourceName = themedIconSource?.packPackageName.orEmpty()
            val enabled = themedIconsEnabled
            if (
                _themeMap == null ||
                themeMapName != sourceName ||
                themeMapEnabled != enabled
            ) {
                themeMapName = sourceName
                themeMapEnabled = enabled
                _themeMap = if (enabled) getThemedIconMap() else DISABLED_MAP
            }
            _themeMap!!
        }

    private fun resolveIconEntry(componentName: ComponentName, user: UserHandle): IconEntry? {
        val componentKey = ComponentKey(componentName, user)
        // first look for user-overridden icon
        val overrideItem = overrideRepo.overridesMap[componentKey]
        if (overrideItem != null) {
            return overrideItem.toIconEntry()
        }

        val iconPack = iconPack ?: return null
        // then look for dynamic calendar
        val calendarEntry = iconPack.getCalendar(componentName)
        if (calendarEntry != null) {
            return calendarEntry
        }
        // finally, look for normal icon
        return iconPack.getIcon(componentName)
    }

    /**
     * Resolves launch component and icon entry.
     * This function tries to resolve the real component so that it works for non-default
     * users (like work / private profiles)
     */
    private fun resolveComponentName(
        info: PackageItemInfo,
        appInfo: ApplicationInfo,
        user: UserHandle,
    ): ComponentName? {
        if (info is ComponentInfo && !info.name.isNullOrEmpty()) {
            return ComponentName(info.packageName ?: appInfo.packageName, info.name)
        }
        return resolveLaunchComponent(appInfo.packageName, user)
    }

    private fun resolveLaunchComponent(packageName: String, user: UserHandle): ComponentName? {
        return try {
            val launcherApps: LauncherApps = context.requireSystemService()
            launcherApps.getActivityList(packageName, user).firstOrNull()?.componentName
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to resolve launch component for $packageName user=$user", t)
            null
        }
    }

    override fun getIcon(
        info: PackageItemInfo,
        appInfo: ApplicationInfo,
        iconDpi: Int,
    ): Drawable {
        val packageName = appInfo.packageName
        val user = UserHandle.getUserHandleForUid(appInfo.uid)
        val componentName = resolveComponentName(info, appInfo, user)

        var iconEntry: IconEntry? = null
        if (componentName != null) {
            iconEntry = resolveIconEntry(componentName, user)
        }

        var iconPackEntry = iconEntry
        if (iconEntry?.type == IconType.Calendar) {
            iconPackEntry = iconEntry.resolveDynamicCalendar(getDay())
        }

        val iconPackIcon = iconPackEntry?.let { iconPackProvider.getDrawable(it, iconDpi, user) }
        val systemIcon = super.getIcon(info, appInfo, iconDpi)
        val baseIcon = iconPackIcon ?: systemIcon

        if (prefs.forceIconMonochrome.get() && baseIcon !is ClockDrawableWrapper) {
            return iconPackIcon?.let {
                ExtendedBitmapDrawable.withMonochromeSource(
                    baseIcon,
                    systemIcon,
                    isFromIconPack = true,
                )
            } ?: baseIcon
        }

        if (
            themedIconsEnabled && !prefs.useAppThemedIcons.get() &&
            themedIconSourcePref.get().isNotEmpty() && !prefs.forceIconMonochrome.get()
        ) {
            val data = getThemeDataForPackage(packageName)
            val layer = if (data is CalendarThemeData) data.loadDay(getDay()) else data?.loadPaddedDrawable()
            if (layer == null && baseIcon is ClockDrawableWrapper && baseIcon.monochrome != null) {
                val metadata = iconPackEntry?.takeIf { iconPackIcon != null }?.let(iconPackProvider::getClockMetadata)
                return baseIcon.withoutAppClockTheme(metadata) {
                    context.requireSystemService<LauncherApps>()
                        .getApplicationInfo(packageName, PackageManager.GET_META_DATA, user)?.metaData
                }
            }
            return baseIcon.withThemedPackOnly(layer)
        }

        // check if clock exists first to not waste resources
        val monochromeDrawable = (baseIcon as? ClockDrawableWrapper)?.monochrome
            ?: resolveMonochromeDrawable(
                packageName,
                componentName,
                iconEntry,
                iconDpi,
            ) ?: return baseIcon

        return ExtendedBitmapDrawable.withMonochrome(
            baseIcon,
            monochromeDrawable,
            isFromIconPack = (baseIcon as? IconPackDrawable)?.isFromIconPack == true,
        )
    }

    private fun resolveMonochromeDrawable(
        packageName: String,
        componentName: ComponentName?,
        iconEntry: IconEntry?,
        iconDpi: Int,
    ): Drawable? {
        val clock = iconEntry?.let { iconPackProvider.getClockMetadata(it) }

        return when {
            clock != null -> {
                // the icon supports dynamic clock, use the system clock to keep its own hand layers
                ClockDrawableWrapper.forPackage(mContext, mClock.packageName, iconDpi)
                    ?.takeIf { it.monochrome != null }
                    ?: ThemeData(context.resources, R.drawable.themed_icon_static_clock).loadPaddedDrawable()
            }

            packageName == mClock.packageName -> {
                // is clock app but icon might not be adaptive, fallback to static themed clock monochrome
                val clockThemedData = ThemeData(context.resources, R.drawable.themed_icon_static_clock)
                clockThemedData.loadPaddedDrawable()
            }

            packageName == mCalendar.packageName -> {
                // calendar app, apply the dynamic calendar icon's monochrome layer
                val calendarThemeData = getThemeDataForPackage(packageName)
                (loadCalendarDrawable(iconDpi, calendarThemeData) as? AdaptiveIconDrawable)?.monochromeCompat
            }

            else -> {
                // regular icon
                val systemThemedIcon = componentName?.let { ThemedIconCompat.getThemedIcon(context, it) }
                val themedIconSourceThemedIcon = getThemeDataForPackage(packageName)?.loadPaddedDrawable()

                if (prioritizeThemedIconSource) {
                    themedIconSourceThemedIcon ?: systemThemedIcon
                } else {
                    systemThemedIcon ?: themedIconSourceThemedIcon
                }
            }
        }
    }

    override fun getStateForApp(info: ApplicationInfo?): String {
        val base = super.getStateForApp(info)
        val overrideState = if (info != null) {
            val user = UserHandle.getUserHandleForUid(info.uid)
            overrideRepo.getPackageOverrideState(info.packageName, user)
        } else {
            ""
        }
        return "$base|lc:" +
            "ip=${iconPackPref.get()}," +
            "tip=${themedIconSourcePref.get()}," +
            "ti=${prefs.themedIcons.get()}," +
            "dti=${prefs.drawerThemedIcons.get()}," +
            "fm=${prefs.forceIconMonochrome.get()}," +
            "ptis=$prioritizeThemedIconSource," +
            "appThemed=${prefs.useAppThemedIcons.get()}," +
            "ov=$overrideState"
    }

    override fun getThemeDataForPackage(packageName: String?): ThemeData? {
        if (prefs.forceIconMonochrome.get()) {
            return null
        }
        return themeMap[packageName]
    }

    override fun getThemedIconMap(): MutableMap<String, ThemeData> {
        val themedIconMap = ArrayMap<String, ThemeData>()

        fun ArrayMap<String, ThemeData>.updateFromResources(
            resources: Resources,
            packageName: String,
        ) {
            try {
                @SuppressLint("DiscouragedApi")
                val xmlId = resources.getIdentifier("grayscale_icon_map", "xml", packageName)
                if (xmlId != 0) {
                    val parser = resources.getXml(xmlId)
                    val depth = parser.depth
                    var type: Int
                    while (
                        (
                            parser.next()
                                .also { type = it } != XmlPullParser.END_TAG || parser.depth > depth
                            ) &&
                        type != XmlPullParser.END_DOCUMENT
                    ) {
                        if (type != XmlPullParser.START_TAG) continue
                        if (TAG_ICON == parser.name) {
                            val pkg = parser.getAttributeValue(null, ATTR_PACKAGE)
                            val iconId = parser.getAttributeResourceValue(null, ATTR_DRAWABLE, 0)
                            if (iconId != 0 && pkg.isNotEmpty()) {
                                this[pkg] = if (pkg == mCalendar?.packageName && resources.getResourceTypeName(iconId) == "array") {
                                    CalendarThemeData(resources, iconId)
                                } else {
                                    ThemeData(resources, iconId)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unable to parse icon map.", e)
            }
        }

        // first, get Lawnchair's internal grayscale icon map
        themedIconMap.updateFromResources(
            resources = context.resources,
            packageName = context.packageName,
        )

        if (context.packageManager.isPackageInstalled(packageName = themeMapName)) {
            // get the grayscale icon map of the supported icon pack
            themedIconMap.updateFromResources(
                resources = context.packageManager.getResourcesForApplication(themeMapName),
                packageName = themeMapName,
            )
        }

        return themedIconMap
    }

    override fun registerIconChangeListener(
        callback: IconChangeListener,
        handler: Handler,
    ): SafeCloseable {
        return MultiSafeCloseable().apply {
            add(super.registerIconChangeListener(callback, handler))
            add(IconPackChangeReceiver(context, handler, callback))
            add(LawniconsChangeReceiver(context, handler))
        }
    }

    private inner class IconPackChangeReceiver(
        private val context: Context,
        private val handler: Handler,
        private val callback: IconChangeListener,
    ) : SafeCloseable {

        private var calendarAndClockChangeReceiver: CalendarAndClockChangeReceiver? = null
            set(value) {
                field?.close()
                field = value
            }
        private var iconState = themeManager.iconState
        private val iconPackPref = PreferenceManager.getInstance(context).iconPackPackage
        private val themedIconPackPref = PreferenceManager.getInstance(context).themedIconPackPackage

        private val subscription = iconPackPref.subscribeChanges {
            updateIconStateIfNeeded()
            recreateCalendarAndClockChangeReceiver()
        }
        private val themedIconSubscription = themedIconPackPref.subscribeChanges {
            updateIconStateIfNeeded()
        }

        private fun updateIconStateIfNeeded() {
            val newState = themeManager.iconState
            if (iconState != newState) {
                iconState = newState
                updateSystemState()
            }
        }

        init {
            recreateCalendarAndClockChangeReceiver()
        }

        private fun recreateCalendarAndClockChangeReceiver() {
            val iconPack = IconPackProvider.INSTANCE.get(context).getIconPack(iconPackPref.get())
            calendarAndClockChangeReceiver = if (iconPack != null) {
                CalendarAndClockChangeReceiver(context, handler, iconPack, callback)
            } else {
                null
            }
        }

        override fun close() {
            calendarAndClockChangeReceiver = null
            subscription.close()
            themedIconSubscription.close()
        }
    }

    private class CalendarAndClockChangeReceiver(
        private val context: Context,
        handler: Handler,
        private val iconPack: IconPack,
        private val callback: IconChangeListener,
    ) : BroadcastReceiver(),
        SafeCloseable {

        init {
            val filter = IntentFilter(ACTION_TIMEZONE_CHANGED)
            filter.addAction(ACTION_TIME_TICK)
            filter.addAction(ACTION_TIME_CHANGED)
            filter.addAction(ACTION_DATE_CHANGED)
            context.registerReceiver(this, filter, null, handler)
        }

        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_TIMEZONE_CHANGED, ACTION_TIME_CHANGED, ACTION_TIME_TICK -> {
                    context.getSystemService<UserManager>()?.userProfiles?.forEach { user ->
                        iconPack.getClocks().forEach { componentName ->
                            callback.onAppIconChanged(
                                componentName.packageName,
                                user,
                            )
                        }
                    }
                }

                ACTION_DATE_CHANGED -> {
                    context.getSystemService<UserManager>()?.userProfiles?.forEach { user ->
                        iconPack.getCalendars().forEach { componentName ->
                            callback.onAppIconChanged(componentName.packageName, user)
                        }
                    }
                }
            }
        }

        override fun close() {
            context.unregisterReceiver(this)
        }
    }

    private inner class LawniconsChangeReceiver(
        private val context: Context,
        handler: Handler,
    ) : BroadcastReceiver(),
        SafeCloseable {

        init {
            val filter = IntentFilter(ACTION_PACKAGE_ADDED)
            filter.addAction(ACTION_PACKAGE_CHANGED)
            filter.addAction(ACTION_PACKAGE_REMOVED)
            filter.addDataScheme("package")
            context.registerReceiver(this, filter, null, handler)
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (intent.data?.schemeSpecificPart != themedIconSourcePref.get()) return
            synchronized(themeMapLock) {
                _themeMap = null
            }
            updateSystemState()
        }

        override fun close() {
            context.unregisterReceiver(this)
        }
    }

    companion object {
        const val TAG = "LawnchairIconProvider"
    }
}

private val AdaptiveIconDrawable.monochromeCompat: Drawable?
    get() = (this as? CustomAdaptiveIconDrawable)?.monochrome
        ?: if (Utilities.ATLEAST_T) monochrome else null

// Keep the array in the cached map. Resolve the day on each load, without consulting the app layer.
internal class CalendarThemeData(
    private val resources: Resources,
    private val arrayId: Int,
) : IconProvider.ThemeData(resources, arrayId) {
    fun loadDay(index: Int): Drawable? {
        val id = resources.obtainTypedArray(arrayId).use {
            if (index in 0 until it.length()) it.getResourceId(index, 0) else 0
        }
        return if (id == 0) null else IconProvider.ThemeData(resources, id).loadPaddedDrawable()
    }
}

// ClockDrawableWrapper has no API to clear its theme. Rebuild its live hands from the original metadata.
internal fun ClockDrawableWrapper.withoutAppClockTheme(
    metadata: ClockMetadata?,
    loadExtras: () -> Bundle?,
): Drawable {
    val regular = CustomAdaptiveIconDrawable(background, foreground)
    if (metadata != null) return ClockDrawableWrapper.forMeta(Build.VERSION.SDK_INT, metadata) { regular }
    val extras = try {
        loadExtras()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        // Profile access can change while the icon is being loaded.
        null
    }
    return ClockDrawableWrapper.forExtras(extras) { regular } ?: regular
}

internal fun Drawable.withThemedPackOnly(layer: Drawable?): Drawable {
    val fromPack = (this as? IconPackDrawable)?.isFromIconPack == true
    if (layer != null) return ExtendedBitmapDrawable.withMonochrome(this, layer, fromPack)

    // BaseIconFactory also reads embedded monochrome layers directly.
    return when {
        this is AdaptiveIconDrawable && monochromeCompat != null -> {
            if (fromPack) {
                IconPackAdaptiveIconDrawable(background, foreground)
            } else {
                CustomAdaptiveIconDrawable(background, foreground)
            }
        }

        this is ExtendedBitmapDrawable -> apply { monochrome = null }

        this is MonochromeDrawableWrapper -> drawable?.let { MonochromeDrawableWrapper(it, null, fromPack) } ?: this

        else -> this
    }
}
