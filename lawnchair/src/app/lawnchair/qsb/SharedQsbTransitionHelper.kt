package app.lawnchair.qsb

import android.content.Context
import android.view.View
import android.view.ViewGroup
import app.lawnchair.hotseat.DisabledHotseat
import app.lawnchair.hotseat.GoogleSearchHotseat
import app.lawnchair.hotseat.HotseatMode
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.qsb.providers.AppSearch
import app.lawnchair.qsb.providers.Google
import app.lawnchair.qsb.providers.QsbSearchProvider
import com.android.launcher3.Hotseat
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.allapps.ActivityAllAppsContainerView

/**
 * Axis-aligned untransformed view bounds relative to a common ancestor (e.g. DragLayer).
 */
data class QsbRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

/**
 * Computed per-frame render properties for the dock QSB and app drawer search bar
 * during a shared QSB transition.
 */
data class SharedQsbTransform(
    val drawerPivotX: Float,
    val drawerPivotY: Float,
    val drawerTranslationX: Float,
    val drawerTranslationY: Float,
    val drawerScaleX: Float,
    val drawerScaleY: Float,
    val drawerAlpha: Float,
    val dockTranslationX: Float,
    val dockTranslationY: Float,
    val dockAlpha: Float,
)

/**
 * Pure geometry and interpolation helpers for the shared dock-to-drawer QSB transition.
 */
object SharedQsbTransitionMath {
    const val DEFAULT_CROSSFADE_END_PROGRESS = 0.16f
    private const val MIN_HANDOFF_PROGRESS = 0.05f
    private const val MAX_HANDOFF_PROGRESS = 0.45f

    private fun lerp(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

    /**
     * Computes transform properties for both the dock QSB and drawer QSB given vertical
     * All Apps transition [progress] (`1f` = Home, `0f` = All Apps).
     *
     * In bottom-sheet mode ([isSheetMode] = true), ownership hands off immediately to the drawer
     * QSB as soon as the swipe begins (`openProgress > 0f`) with no dock crossfade, staying at the
     * dock position while the rising sheet meets it and then riding aligned inside its sheet slot
     * all the way to the top of All Apps.
     */
    fun computeTransform(
        progress: Float,
        appsProgressTranslationY: Float,
        shiftRange: Float,
        dockPill: QsbRect,
        drawerPill: QsbRect,
        drawerContainerLeft: Float,
        drawerContainerTop: Float,
        isSheetMode: Boolean,
        appsViewAlpha: Float,
    ): SharedQsbTransform {
        val openProgress = (1f - progress).coerceIn(0f, 1f)
        val dockCenterX = dockPill.centerX
        val dockCenterY = dockPill.centerY
        val drawerCenterX = drawerPill.centerX
        val drawerCenterY = drawerPill.centerY

        val startScaleX = if (drawerPill.width > 0f) dockPill.width / drawerPill.width else 1f
        val startScaleY = if (drawerPill.height > 0f) dockPill.height / drawerPill.height else 1f

        val naturalDrawerScreenCenterY = drawerCenterY + appsProgressTranslationY

        val targetCenterX: Float
        val targetCenterY: Float
        val drawerScaleX: Float
        val drawerScaleY: Float
        val drawerAlpha: Float
        val dockAlpha: Float

        if (isSheetMode) {
            val handoffOpenProgress = if (shiftRange > 0f) {
                (1f - (dockCenterY - drawerCenterY) / shiftRange)
                    .coerceIn(MIN_HANDOFF_PROGRESS, MAX_HANDOFF_PROGRESS)
            } else {
                DEFAULT_CROSSFADE_END_PROGRESS
            }

            val glideProgress = ((openProgress - handoffOpenProgress) / (1f - handoffOpenProgress))
                .coerceIn(0f, 1f)
            val isTransitioning = openProgress > 0f

            targetCenterX = lerp(dockCenterX, drawerCenterX, glideProgress)
            targetCenterY = minOf(dockCenterY, naturalDrawerScreenCenterY)
            drawerScaleX = lerp(startScaleX, 1f, glideProgress)
            drawerScaleY = lerp(startScaleY, 1f, glideProgress)
            drawerAlpha = if (isTransitioning) 1f else 0f
            dockAlpha = if (isTransitioning) 0f else 1f
        } else {
            targetCenterX = lerp(dockCenterX, drawerCenterX, openProgress)
            targetCenterY = lerp(dockCenterY, drawerCenterY, openProgress)
            drawerScaleX = lerp(startScaleX, 1f, openProgress)
            drawerScaleY = lerp(startScaleY, 1f, openProgress)
            drawerAlpha = 1f
            dockAlpha = (1f - appsViewAlpha).coerceIn(0f, 1f)
        }

        val drawerTranslationX = targetCenterX - drawerCenterX
        val drawerTranslationY = targetCenterY - naturalDrawerScreenCenterY

        val dockTranslationX = if (!isSheetMode && dockAlpha > 0f && openProgress > 0f) {
            targetCenterX - dockCenterX
        } else {
            0f
        }
        val dockTranslationY = if (!isSheetMode && dockAlpha > 0f && openProgress > 0f) {
            targetCenterY - dockCenterY
        } else {
            0f
        }

        return SharedQsbTransform(
            drawerPivotX = drawerCenterX - drawerContainerLeft,
            drawerPivotY = drawerCenterY - drawerContainerTop,
            drawerTranslationX = drawerTranslationX,
            drawerTranslationY = drawerTranslationY,
            drawerScaleX = drawerScaleX,
            drawerScaleY = drawerScaleY,
            drawerAlpha = drawerAlpha,
            dockTranslationX = dockTranslationX,
            dockTranslationY = dockTranslationY,
            dockAlpha = dockAlpha,
        )
    }
}

/**
 * Coordinates the Android 11 Pixel-style shared QSB transition between [Hotseat.getQsb] and
 * [ActivityAllAppsContainerView.getSearchView] when transitioning between Home and All Apps.
 */
class SharedQsbTransitionHelper(
    private val launcher: Launcher,
    private val appsView: ActivityAllAppsContainerView<Launcher>,
) {
    private var isTransitionActive = false
    private var lastProgress = 1f
    private var lastAppsProgressTranslationY = 0f
    private var lastShiftRange = 0f
    private var lastIsSheetMode = false

    private val searchLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (isTransitionActive) {
            applyProgress(lastProgress, lastAppsProgressTranslationY, lastShiftRange, lastIsSheetMode)
        }
    }

    init {
        appsView.searchView?.addOnLayoutChangeListener(searchLayoutListener)
    }

    fun isEnabled(): Boolean {
        val dp = launcher.deviceProfile
        if (dp.isVerticalBarLayout) return false
        if (appsView.searchUiDelegate.isSearchBarFloating) return false
        if (appsView.searchView == null) return false

        val hotseat = launcher.hotseat ?: return false
        if (hotseat.qsb == null) return false

        val prefs2 = PreferenceManager2.getInstance(launcher)
        if (!prefs2.useSameQsb.firstCached()) return false
        if (prefs2.hideAppDrawerSearchBar.firstCached()) return false
        if (!prefs2.isHotseatEnabled.firstCached()) return false
        if (prefs2.hotseatMode.firstCached() == DisabledHotseat) return false

        return true
    }

    fun onStateTransitionStart(fromState: LauncherState, toState: LauncherState) {
        val validStates =
            (fromState == LauncherState.NORMAL || fromState == LauncherState.ALL_APPS) &&
                (toState == LauncherState.NORMAL || toState == LauncherState.ALL_APPS)
        val isNormalAllAppsTransition = validStates &&
            (fromState == LauncherState.ALL_APPS || toState == LauncherState.ALL_APPS || isTransitionActive)
        isTransitionActive = isNormalAllAppsTransition && isEnabled()
        if (!isTransitionActive) {
            resetTransforms(hideDockQsb = toState == LauncherState.ALL_APPS && isEnabled())
        }
    }

    fun updateProgress(
        progress: Float,
        appsProgressTranslationY: Float,
        shiftRange: Float,
        isSheetMode: Boolean,
    ) {
        lastProgress = progress
        lastAppsProgressTranslationY = appsProgressTranslationY
        lastShiftRange = shiftRange
        lastIsSheetMode = isSheetMode
        if (!isTransitionActive) return
        applyProgress(progress, appsProgressTranslationY, shiftRange, isSheetMode)
    }

    fun applyStableState(state: LauncherState) {
        isTransitionActive = false
        resetTransforms(hideDockQsb = state == LauncherState.ALL_APPS && isEnabled())
    }

    private fun applyProgress(
        progress: Float,
        appsProgressTranslationY: Float,
        shiftRange: Float,
        isSheetMode: Boolean,
    ) {
        val dragLayer = launcher.dragLayer ?: return
        val hotseat = launcher.hotseat ?: return
        val hotseatQsb = hotseat.qsb ?: return
        val searchContainer = appsView.searchView ?: return

        val dockOrigin = computeOriginInAncestor(hotseatQsb, dragLayer) ?: return
        val dockWidth = (hotseatQsb.width - hotseatQsb.paddingLeft - hotseatQsb.paddingRight).toFloat()
        val dockHeight = (hotseatQsb.height - hotseatQsb.paddingTop - hotseatQsb.paddingBottom).toFloat()
        if (dockWidth <= 0f || dockHeight <= 0f) {
            return
        }
        val dockPill = QsbRect(
            left = dockOrigin.first + hotseatQsb.paddingLeft,
            top = dockOrigin.second + hotseatQsb.paddingTop,
            width = dockWidth,
            height = dockHeight,
        )

        val drawerContainerOrigin = computeOriginInAncestor(searchContainer, dragLayer) ?: return
        if (searchContainer.width <= 0 || searchContainer.height <= 0) {
            // Defer visual display until the first layout pass populates searchContainer bounds.
            searchContainer.alpha = 0f
            return
        }

        val pillView = searchContainer.findViewById<View>(R.id.qsb_shell)
            ?.takeIf { it.width > 0 && it.height > 0 }
            ?: searchContainer
        val pillOrigin = computeOriginInAncestor(pillView, dragLayer) ?: return
        val drawerPill = QsbRect(
            left = pillOrigin.first,
            top = pillOrigin.second,
            width = pillView.width.toFloat(),
            height = pillView.height.toFloat(),
        )

        val transform = SharedQsbTransitionMath.computeTransform(
            progress = progress,
            appsProgressTranslationY = appsProgressTranslationY,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerOrigin.first,
            drawerContainerTop = drawerContainerOrigin.second,
            isSheetMode = isSheetMode,
            appsViewAlpha = appsView.alpha,
        )

        searchContainer.pivotX = transform.drawerPivotX
        searchContainer.pivotY = transform.drawerPivotY
        searchContainer.translationX = transform.drawerTranslationX
        searchContainer.translationY = transform.drawerTranslationY
        searchContainer.scaleX = transform.drawerScaleX
        searchContainer.scaleY = transform.drawerScaleY
        searchContainer.alpha = transform.drawerAlpha

        val hotseatScaleX = if (hotseat.scaleX != 0f) hotseat.scaleX else 1f
        val hotseatScaleY = if (hotseat.scaleY != 0f) hotseat.scaleY else 1f
        hotseatQsb.translationX = transform.dockTranslationX / hotseatScaleX
        hotseatQsb.translationY = transform.dockTranslationY / hotseatScaleY
        hotseat.setQsbAlpha(transform.dockAlpha, Hotseat.ALPHA_CHANNEL_ALL_APPS_TRANSITION)
    }

    private fun resetTransforms(hideDockQsb: Boolean) {
        appsView.searchView?.apply {
            translationX = 0f
            translationY = 0f
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
        }
        launcher.hotseat?.let { hotseat ->
            hotseat.qsb?.apply {
                translationX = 0f
                translationY = 0f
            }
            hotseat.setQsbAlpha(
                if (hideDockQsb) 0f else 1f,
                Hotseat.ALPHA_CHANNEL_ALL_APPS_TRANSITION,
            )
        }
    }

    private fun computeOriginInAncestor(view: View, ancestor: ViewGroup): Pair<Float, Float>? {
        var left = 0f
        var top = 0f
        var current: View? = view
        while (current != null && current !== ancestor) {
            left += current.left.toFloat()
            top += current.top.toFloat()
            current = current.parent as? View
        }
        return if (current === ancestor) left to top else null
    }
}

/**
 * Resolves the effective shared QSB provider and whether an external search provider
 * replaces in-drawer app search.
 */
object SharedQsbPolicy {
    fun resolveProvider(
        hotseatMode: HotseatMode,
        configuredProvider: QsbSearchProvider,
        isProviderAvailable: (QsbSearchProvider) -> Boolean,
    ): QsbSearchProvider = when (hotseatMode) {
        GoogleSearchHotseat -> Google

        DisabledHotseat -> AppSearch

        else -> if (configuredProvider == AppSearch || isProviderAvailable(configuredProvider)) {
            configuredProvider
        } else {
            AppSearch
        }
    }

    fun resolveProvider(
        context: Context,
        hotseatMode: HotseatMode,
        configuredProvider: QsbSearchProvider,
        forceWebsite: Boolean = PreferenceManager2.getInstance(context).hotseatQsbForceWebsite.firstCached(),
    ): QsbSearchProvider = resolveProvider(hotseatMode, configuredProvider) { provider ->
        provider.createLaunchIntent(context, forceWebsite) != null
    }

    fun isExternalSharedQsb(
        useSameQsb: Boolean,
        isHotseatEnabled: Boolean,
        hotseatMode: HotseatMode,
        effectiveProvider: QsbSearchProvider,
    ): Boolean = useSameQsb &&
        isHotseatEnabled &&
        hotseatMode != DisabledHotseat &&
        effectiveProvider != AppSearch

    @JvmStatic
    fun isExternalSharedQsb(context: Context, prefs2: PreferenceManager2): Boolean {
        val useSameQsb = prefs2.useSameQsb.firstCached()
        val isHotseatEnabled = prefs2.isHotseatEnabled.firstCached()
        val hotseatMode = prefs2.hotseatMode.firstCached()
        if (!useSameQsb || !isHotseatEnabled || hotseatMode == DisabledHotseat) {
            return false
        }
        val effectiveProvider = resolveProvider(
            context = context,
            hotseatMode = hotseatMode,
            configuredProvider = prefs2.hotseatQsbProvider.firstCached(),
            forceWebsite = prefs2.hotseatQsbForceWebsite.firstCached(),
        )
        return isExternalSharedQsb(
            useSameQsb = useSameQsb,
            isHotseatEnabled = isHotseatEnabled,
            hotseatMode = hotseatMode,
            effectiveProvider = effectiveProvider,
        )
    }
}
