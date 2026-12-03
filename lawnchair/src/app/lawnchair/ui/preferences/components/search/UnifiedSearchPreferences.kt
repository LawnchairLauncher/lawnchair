package app.lawnchair.ui.preferences.components.search

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.hotseat.DisabledHotseat
import app.lawnchair.hotseat.LawnchairHotseat
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.qsb.SharedQsbPolicy
import app.lawnchair.qsb.providers.AppSearch
import app.lawnchair.qsb.providers.QsbSearchProvider
import app.lawnchair.ui.preferences.components.HiddenAppsInSearchPreference
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.navigation.DockSearchProvider
import com.android.launcher3.R

@Composable
fun UnifiedSearchPreference(
    modifier: Modifier = Modifier,
) {
    val prefs = preferenceManager()
    val prefs2 = preferenceManager2()
    val context = LocalContext.current

    val hotseatModeAdapter = prefs2.hotseatMode.getAdapter()
    val themeQsbAdapter = prefs2.themedHotseatQsb.getAdapter()
    val qsbCornerAdapter = prefs.hotseatQsbCornerRadius.getAdapter()
    val qsbAlphaAdapter = prefs.hotseatQsbAlpha.getAdapter()
    val qsbHotseatStrokeWidth = prefs.hotseatQsbStrokeWidth.getAdapter()
    val strokeColorStyleAdapter = prefs2.strokeColorStyle.getAdapter()
    val hotseatQsbProviderAdapter by prefs2.hotseatQsbProvider.getAdapter()
    val forceWebsiteAdapter = prefs2.hotseatQsbForceWebsite.getAdapter()
    val hiddenApps = prefs2.hiddenApps.getAdapter().state.value
    val isLawnchairHotseat = hotseatModeAdapter.state.value == LawnchairHotseat
    val effectiveProvider = SharedQsbPolicy.resolveProvider(
        context = context,
        hotseatMode = hotseatModeAdapter.state.value,
        configuredProvider = hotseatQsbProviderAdapter,
        forceWebsite = forceWebsiteAdapter.state.value,
    )
    val isAppSearch = isLawnchairHotseat && effectiveProvider == AppSearch

    Column(modifier = modifier) {
        ExpandAndShrink(visible = hotseatModeAdapter.state.value != DisabledHotseat) {
            DockSearchBarPreview(
                provider = effectiveProvider,
                themed = themeQsbAdapter.state.value,
                cornerRadiusFactor = qsbCornerAdapter.state.value,
                transparency = qsbAlphaAdapter.state.value,
                strokeWidth = qsbHotseatStrokeWidth.state.value,
                strokeColor = strokeColorStyleAdapter.state.value,
            )
        }

        PreferenceGroup {
            HotseatModePreference(
                adapter = hotseatModeAdapter,
            )
        }

        ExpandAndShrink(visible = isLawnchairHotseat) {
            Column {
                PreferenceGroup(
                    heading = stringResource(R.string.search_bar_settings),
                ) {
                    NavigationActionPreference(
                        label = stringResource(R.string.search_provider),
                        destination = DockSearchProvider,
                        subtitle = stringResource(
                            id = QsbSearchProvider.values()
                                .first { it == hotseatQsbProviderAdapter }
                                .name,
                        ),
                    )
                }

                DockQsbStylePreferences(
                    prefs2 = prefs2,
                    themeQsbAdapter = themeQsbAdapter,
                    qsbCornerAdapter = qsbCornerAdapter,
                    qsbAlphaAdapter = qsbAlphaAdapter,
                    qsbHotseatStrokeWidth = qsbHotseatStrokeWidth,
                )
            }
        }

        ExpandAndShrink(visible = isAppSearch) {
            Column {
                PreferenceGroup(
                    heading = stringResource(R.string.general_label),
                ) {
                    if (hiddenApps.isNotEmpty()) {
                        HiddenAppsInSearchPreference()
                    }
                    SwitchPreference(
                        adapter = prefs2.autoShowKeyboardInDrawer.getAdapter(),
                        label = stringResource(id = R.string.pref_search_auto_show_keyboard),
                    )
                    DrawerSearchAlgorithmPreference(
                        context = context,
                    )
                }

                DrawerSearchResultTypesPreference(
                    prefs = prefs,
                    prefs2 = prefs2,
                    context = context,
                )
            }
        }
    }
}
