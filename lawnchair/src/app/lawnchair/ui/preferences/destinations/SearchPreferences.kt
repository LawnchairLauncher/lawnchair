package app.lawnchair.ui.preferences.destinations

import androidx.annotation.Keep
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.hotseat.DisabledHotseat
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.TwoTabBar
import app.lawnchair.ui.preferences.components.layout.TwoTabPager
import app.lawnchair.ui.preferences.components.search.DockSearchPreference
import app.lawnchair.ui.preferences.components.search.DrawerSearchPreference
import app.lawnchair.ui.preferences.components.search.UnifiedSearchPreference
import app.lawnchair.ui.preferences.navigation.Search
import com.android.launcher3.R
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken

@Keep // This is refed by a Kotlin serializer, we must keep it's fully qualified name.
enum class SearchRoute {
    DOCK_SEARCH,
    DRAWER_SEARCH,
}

@Composable
fun SearchBarPreference(
    id: SearchRoute,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
) {
    val mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(LocalContext.current)
    val navController = LocalNavController.current
    val preference = remember {
        movableContentOf {
            ClickablePreference(
                label = stringResource(R.string.search_bar_settings),
                modifier = modifier,
                hapticToken = null,
            ) {
                mMSDLPlayerWrapper.playToken(MSDLToken.TAP_HIGH_EMPHASIS)
                navController.navigate(route = Search(id))
            }
        }
    }

    if (showLabel) {
        PreferenceGroup(
            heading = stringResource(id = R.string.search_bar_label),
        ) {
            preference()
        }
    } else {
        preference()
    }
}

@Composable
fun SearchPreferences(
    modifier: Modifier = Modifier,
    currentTab: SearchRoute = SearchRoute.DOCK_SEARCH,
) {
    val prefs2 = preferenceManager2()
    val isHotseatEnabled = prefs2.isHotseatEnabled.getAdapter()
    val hotseatMode = prefs2.hotseatMode.getAdapter()
    val useSameQsb = prefs2.useSameQsb.getAdapter()
    val hideAppDrawerSearchBar = prefs2.hideAppDrawerSearchBar.getAdapter()

    val isDockSearchEnabled =
        isHotseatEnabled.state.value && hotseatMode.state.value != DisabledHotseat
    val showUnifiedMenu = isDockSearchEnabled && useSameQsb.state.value
    val pagerState = rememberPagerState(
        initialPage = currentTab.ordinal,
        pageCount = { 2 },
    )

    PreferenceLayout(
        label = stringResource(id = R.string.search_bar_label),
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        AnimatedVisibility(
            visible = !showUnifiedMenu,
            enter = expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) + fadeIn(animationSpec = tween(durationMillis = 250, delayMillis = 50)),
            exit = shrinkVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) + fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
            TwoTabBar(
                firstPageLabel = stringResource(id = R.string.dock_label),
                secondPageLabel = stringResource(id = R.string.app_drawer_label),
                pagerState = pagerState,
            )
        }

        ExpandAndShrink(visible = isDockSearchEnabled) {
            PreferenceGroup {
                SwitchPreference(
                    checked = useSameQsb.state.value,
                    onCheckedChange = { enabled ->
                        useSameQsb.onChange(enabled)
                        if (enabled && hideAppDrawerSearchBar.state.value) {
                            hideAppDrawerSearchBar.onChange(false)
                        }
                    },
                    label = stringResource(R.string.use_same_qsb_label),
                )
            }
        }

        AnimatedContent(
            targetState = showUnifiedMenu,
            transitionSpec = {
                val slideFraction = 16
                val enter = fadeIn(
                    animationSpec = tween(
                        durationMillis = 260,
                        delayMillis = 50,
                        easing = FastOutSlowInEasing,
                    ),
                ) + slideInVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    initialOffsetY = { fullHeight ->
                        if (targetState) fullHeight / slideFraction else -fullHeight / slideFraction
                    },
                ) + scaleIn(
                    initialScale = 0.96f,
                    animationSpec = tween(
                        durationMillis = 280,
                        delayMillis = 40,
                        easing = FastOutSlowInEasing,
                    ),
                )
                val exit = fadeOut(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                ) + slideOutVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight ->
                        if (targetState) -fullHeight / slideFraction else fullHeight / slideFraction
                    },
                ) + scaleOut(
                    targetScale = 0.96f,
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                )
                (enter togetherWith exit).using(
                    SizeTransform(
                        clip = true,
                        sizeAnimationSpec = { _, _ ->
                            spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            )
                        },
                    ),
                )
            },
            label = "search_mode_cards",
        ) { unified ->
            if (unified) {
                UnifiedSearchPreference()
            } else {
                TwoTabPager(
                    pagerState = pagerState,
                    firstPageContent = {
                        DockSearchPreference()
                    },
                    secondPageContent = {
                        Spacer(Modifier.height(8.dp))
                        DrawerSearchPreference()
                    },
                )
            }
        }
    }
}
