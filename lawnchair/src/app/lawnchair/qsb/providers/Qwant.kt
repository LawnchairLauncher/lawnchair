package app.lawnchair.qsb.providers

import app.lawnchair.qsb.ThemingMethod
import com.android.launcher3.R

data object Qwant : QsbSearchProvider(
    id = "qwant",
    name = R.string.search_provider_qwant,
    icon = R.drawable.ic_qwant,
    themingMethod = ThemingMethod.TINT,
    packageName = "com.qwant.liberty",
    action = "com.qwant.android.intent.action.WIDGET",
    className = "com.qwant.android.qwantbrowser.widget.WidgetActivity",
    website = "https://www.qwant.com/",
    type = QsbSearchProviderType.APP_AND_WEBSITE,
)

