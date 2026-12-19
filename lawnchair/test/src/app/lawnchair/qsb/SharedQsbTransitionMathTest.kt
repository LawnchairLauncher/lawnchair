package app.lawnchair.qsb

import app.lawnchair.hotseat.DisabledHotseat
import app.lawnchair.hotseat.GoogleSearchHotseat
import app.lawnchair.hotseat.LawnchairHotseat
import app.lawnchair.qsb.providers.AppSearch
import app.lawnchair.qsb.providers.Google
import app.lawnchair.qsb.providers.Kagi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedQsbTransitionMathTest {

    private val dockPill = QsbRect(
        left = 80f,
        top = 1400f,
        width = 560f,
        height = 100f,
    )

    private val drawerPill = QsbRect(
        left = 60f,
        top = 120f,
        width = 600f,
        height = 100f,
    )

    private val drawerContainerLeft = 40f
    private val drawerContainerTop = 100f
    private val shiftRange = 1560f

    @Test
    fun homeState_placesDrawerPillOverDockPillAndKeepsDockVisible() {
        val transform = SharedQsbTransitionMath.computeTransform(
            progress = 1f,
            appsProgressTranslationY = shiftRange,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerLeft,
            drawerContainerTop = drawerContainerTop,
            isSheetMode = true,
            appsViewAlpha = 1f,
        )

        assertEquals(0f, transform.drawerAlpha, 0.0001f)
        assertEquals(1f, transform.dockAlpha, 0.0001f)
        assertEquals(0f, transform.dockTranslationX, 0.0001f)
        assertEquals(0f, transform.dockTranslationY, 0.0001f)

        val actualDrawerCenterY = drawerPill.centerY + shiftRange + transform.drawerTranslationY
        assertEquals(dockPill.centerY, actualDrawerCenterY, 0.001f)
        assertEquals(dockPill.width / drawerPill.width, transform.drawerScaleX, 0.0001f)
        assertEquals(1f, transform.drawerScaleY, 0.0001f)
    }

    @Test
    fun allAppsState_resetsDrawerTransformsAndHidesDock() {
        val transform = SharedQsbTransitionMath.computeTransform(
            progress = 0f,
            appsProgressTranslationY = 0f,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerLeft,
            drawerContainerTop = drawerContainerTop,
            isSheetMode = true,
            appsViewAlpha = 1f,
        )

        assertEquals(1f, transform.drawerAlpha, 0.0001f)
        assertEquals(0f, transform.dockAlpha, 0.0001f)
        assertEquals(0f, transform.drawerTranslationX, 0.0001f)
        assertEquals(0f, transform.drawerTranslationY, 0.0001f)
        assertEquals(1f, transform.drawerScaleX, 0.0001f)
        assertEquals(1f, transform.drawerScaleY, 0.0001f)
        assertEquals(0f, transform.dockTranslationX, 0.0001f)
        assertEquals(0f, transform.dockTranslationY, 0.0001f)
    }

    @Test
    fun sheetMode_handsOffImmediatelyWithoutCrossfadeAndRidesInsideSheet() {
        val handoffOpenProgress = 1f - (dockPill.centerY - drawerPill.centerY) / shiftRange
        val preHandoffProgress = 1f - handoffOpenProgress / 2f
        val preHandoffTranslationY = preHandoffProgress * shiftRange

        val preHandoffTransform = SharedQsbTransitionMath.computeTransform(
            progress = preHandoffProgress,
            appsProgressTranslationY = preHandoffTranslationY,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerLeft,
            drawerContainerTop = drawerContainerTop,
            isSheetMode = true,
            appsViewAlpha = 1f,
        )

        assertEquals(1f, preHandoffTransform.drawerAlpha, 0.0001f)
        assertEquals(0f, preHandoffTransform.dockAlpha, 0.0001f)
        val drawerScreenY = drawerPill.centerY + preHandoffTranslationY + preHandoffTransform.drawerTranslationY
        assertEquals(dockPill.centerY, drawerScreenY, 0.001f)
        assertEquals(0f, preHandoffTransform.dockTranslationY, 0.0001f)

        // After handoff, drawer QSB stays locked inside the sheet (translationY == 0)
        val postHandoffProgress = 0.5f
        val postHandoffTranslationY = postHandoffProgress * shiftRange
        val postTransform = SharedQsbTransitionMath.computeTransform(
            progress = postHandoffProgress,
            appsProgressTranslationY = postHandoffTranslationY,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerLeft,
            drawerContainerTop = drawerContainerTop,
            isSheetMode = true,
            appsViewAlpha = 1f,
        )

        assertEquals(1f, postTransform.drawerAlpha, 0.0001f)
        assertEquals(0f, postTransform.dockAlpha, 0.0001f)
        assertEquals(0f, postTransform.drawerTranslationY, 0.0001f)
    }

    @Test
    fun nonSheetMode_glidesSmoothlyAndComplementsAppsViewAlpha() {
        val progress = 0.5f
        val nonSheetShift = 600f
        val appsTranslationY = progress * nonSheetShift
        val transform = SharedQsbTransitionMath.computeTransform(
            progress = progress,
            appsProgressTranslationY = appsTranslationY,
            shiftRange = nonSheetShift,
            dockPill = dockPill,
            drawerPill = drawerPill,
            drawerContainerLeft = drawerContainerLeft,
            drawerContainerTop = drawerContainerTop,
            isSheetMode = false,
            appsViewAlpha = 0.35f,
        )

        assertEquals(1f, transform.drawerAlpha, 0.0001f)
        assertEquals(0.65f, transform.dockAlpha, 0.0001f)
        val expectedCenterY = (dockPill.centerY + drawerPill.centerY) / 2f
        val actualDrawerCenterY = drawerPill.centerY + appsTranslationY + transform.drawerTranslationY
        assertEquals(expectedCenterY, actualDrawerCenterY, 0.001f)
        val dockScreenCenterY = dockPill.centerY + transform.dockTranslationY
        assertEquals(expectedCenterY, dockScreenCenterY, 0.001f)
    }

    @Test
    fun outOfRangeProgressAndZeroSizedDrawerPill_areSafe() {
        val transform = SharedQsbTransitionMath.computeTransform(
            progress = 1.4f,
            appsProgressTranslationY = 1.4f * shiftRange,
            shiftRange = shiftRange,
            dockPill = dockPill,
            drawerPill = QsbRect(0f, 0f, 0f, 0f),
            drawerContainerLeft = 0f,
            drawerContainerTop = 0f,
            isSheetMode = true,
            appsViewAlpha = 1f,
        )

        assertEquals(1f, transform.drawerScaleX, 0.0001f)
        assertEquals(1f, transform.drawerScaleY, 0.0001f)
        assertEquals(0f, transform.drawerAlpha, 0.0001f)
        assertEquals(1f, transform.dockAlpha, 0.0001f)
    }

    @Test
    fun sharedQsbPolicy_resolvesProviderAndExternalMode() {
        assertEquals(
            Kagi,
            SharedQsbPolicy.resolveProvider(LawnchairHotseat, Kagi) { true },
        )
        assertEquals(
            AppSearch,
            SharedQsbPolicy.resolveProvider(LawnchairHotseat, Kagi) { false },
        )
        assertEquals(
            Google,
            SharedQsbPolicy.resolveProvider(GoogleSearchHotseat, Kagi) { false },
        )
        assertEquals(
            AppSearch,
            SharedQsbPolicy.resolveProvider(DisabledHotseat, Kagi) { true },
        )

        assertTrue(
            SharedQsbPolicy.isExternalSharedQsb(
                useSameQsb = true,
                isHotseatEnabled = true,
                hotseatMode = LawnchairHotseat,
                effectiveProvider = Kagi,
            ),
        )
        assertFalse(
            SharedQsbPolicy.isExternalSharedQsb(
                useSameQsb = true,
                isHotseatEnabled = true,
                hotseatMode = LawnchairHotseat,
                effectiveProvider = AppSearch,
            ),
        )
        assertFalse(
            SharedQsbPolicy.isExternalSharedQsb(
                useSameQsb = false,
                isHotseatEnabled = true,
                hotseatMode = LawnchairHotseat,
                effectiveProvider = Kagi,
            ),
        )
        assertFalse(
            SharedQsbPolicy.isExternalSharedQsb(
                useSameQsb = true,
                isHotseatEnabled = false,
                hotseatMode = LawnchairHotseat,
                effectiveProvider = Kagi,
            ),
        )
    }
}
