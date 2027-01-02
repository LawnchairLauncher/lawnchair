package app.lawnchair.qsb.providers

import android.app.SearchManager
import app.lawnchair.qsb.ThemingMethod
import com.android.launcher3.R

data object QuickSearch : QsbSearchProvider(
    id = "quick_search",
    name = R.string.search_provider_quick_search,
    icon = R.drawable.ic_quick_search,
    themedIcon = R.drawable.ic_quick_search_tinted,
    themingMethod = ThemingMethod.TINT,
    packageName = "com.tk.quicksearch",
    action = SearchManager.INTENT_ACTION_GLOBAL_SEARCH,
    website = "https://play.google.com/store/apps/details?id=com.tk.quicksearch",
    type = QsbSearchProviderType.APP,
)
