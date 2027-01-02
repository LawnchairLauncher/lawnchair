package app.lawnchair.qsb.providers

import app.lawnchair.qsb.ThemingMethod
import com.android.launcher3.R

data object Titanium : QsbSearchProvider(
    id = "titanium",
    name = R.string.search_provider_titanium,
    icon = R.drawable.ic_titanium,
    themedIcon = R.drawable.ic_titanium_tinted,
    themingMethod = ThemingMethod.TINT,
    packageName = "io.github.jqssun.helium",
    action = "android.intent.action.WEB_SEARCH",
    className = "org.chromium.chrome.browser.searchwidget.SearchActivity",
    website = "https://github.com/jqssun/android-titanium-browser/releases/latest",
    type = QsbSearchProviderType.APP,
    supportVoiceIntent = false,
)
