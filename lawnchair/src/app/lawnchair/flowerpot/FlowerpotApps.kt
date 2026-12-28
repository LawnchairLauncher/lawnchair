package app.lawnchair.flowerpot

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import app.lawnchair.flowerpot.rules.CodeRules
import app.lawnchair.flowerpot.rules.Rules
import com.android.launcher3.model.data.AppInfo

class FlowerpotApps(private val context: Context, private val pot: Flowerpot) {
    private val intentMatches = mutableSetOf<String>()
    private val codeRules = mutableListOf<CodeRules>()
    val categorizedApps = mutableMapOf<String, MutableList<AppInfo>>()

    init {
        populateIntentMatches()
        populateCodeRules()
    }

    fun updateAppList(appList: List<AppInfo?>?) {
        categorizedApps.clear()

        val validAppList = appList?.filterNotNull() ?: emptyList()
        val categoryTitle = pot.displayName

        val appInfoMap = validAppList
            .mapNotNull { it.targetPackage?.let { packageName -> packageName to it } }
            .toMap()

        val validPackages = appInfoMap.keys.filter { packageName ->
            matchesRules(packageName, appInfoMap[packageName]!!)
        }

        validPackages.forEach { packageName ->
            categorizedApps.getOrPut(categoryTitle) { mutableListOf() }
                .add(appInfoMap[packageName]!!)
        }
    }

    private fun matchesRules(packageName: String, appInfo: AppInfo): Boolean = packageName in intentMatches || pot.rules.contains(Rules.Package(packageName)) ||
        // Uses the flags and category loaded with the app; a PackageManager call per app and pot froze the drawer.
        codeRules.any { it.matches(appInfo.appInfoFlags, appInfo.appCategory) }

    private fun populateIntentMatches() {
        intentMatches.clear()

        pot.rules.forEach { rule ->
            val intent = when (rule) {
                is Rules.IntentCategory -> Intent(Intent.ACTION_MAIN).addCategory(rule.category)
                is Rules.IntentAction -> Intent(rule.action)
                else -> return@forEach
            }

            context.packageManager.queryIntentActivities(intent, 0)
                .mapNotNullTo(intentMatches) { it.activityInfo?.packageName }
        }
    }

    private fun populateCodeRules() {
        codeRules.clear()
        pot.rules.filterIsInstance<Rules.CodeRule>()
            .mapNotNull { runCatching { CodeRules.get(it.rule, *it.args) }.getOrNull() }
            .forEach { codeRules.add(it) }
    }
}
