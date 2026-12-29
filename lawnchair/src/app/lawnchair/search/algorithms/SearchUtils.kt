package app.lawnchair.search.algorithms

import android.content.Context
import android.content.pm.ShortcutInfo
import app.lawnchair.launcher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.search.algorithms.engine.provider.apps.MatchType
import app.lawnchair.search.algorithms.engine.provider.apps.PinyinMatcher
import app.lawnchair.ui.preferences.components.HiddenAppsInSearch
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.popup.PopupPopulator
import com.android.launcher3.search.StringMatcherUtility
import com.android.launcher3.shortcuts.ShortcutRequest
import java.util.Locale
import me.xdrop.fuzzywuzzy.FuzzySearch
import me.xdrop.fuzzywuzzy.algorithms.WeightedRatio

object SearchUtils {
    fun normalSearch(
        apps: List<AppInfo>,
        query: String,
        maxResultsCount: Int,
        hiddenApps: Set<String>,
        hiddenAppsInSearch: String,
    ): List<AppInfo> {
        val queryTextLower = query.lowercase(Locale.getDefault())
        return apps.normalSearchWithPinyin(
            query = queryTextLower,
            maxResultsCount = maxResultsCount,
            hiddenApps = hiddenApps,
            hiddenAppsInSearch = hiddenAppsInSearch,
        )
    }

    fun fuzzySearch(
        apps: List<AppInfo>,
        query: String,
        maxResultsCount: Int,
        hiddenApps: Set<String>,
        hiddenAppsInSearch: String,
    ): List<AppInfo> {
        val queryTextLower = query.lowercase(Locale.getDefault())
        val filteredApps = apps.asSequence()
            .filterHiddenApps(queryTextLower, hiddenApps, hiddenAppsInSearch)
            .toList()
        val matches = FuzzySearch.extractSorted(
            queryTextLower,
            filteredApps,
            { it.sectionName + it.title },
            WeightedRatio(),
            65,
        )

        val pinyinScores = LinkedHashMap<AppInfo, Int>()
        for (app in filteredApps) {
            val title = app.title?.toString() ?: continue
            val result = PinyinMatcher.match(title, queryTextLower)
            if (result.type != MatchType.NO_MATCH) {
                pinyinScores[app] = PinyinMatcher.toLegacyFuzzyScore(result)
            }
        }

        if (pinyinScores.isEmpty()) {
            return matches.take(maxResultsCount)
                .map { it.referent }
        }

        val combined = LinkedHashMap<AppInfo, Int>(matches.size + pinyinScores.size)
        for (match in matches) {
            combined[match.referent] = match.score
        }
        for ((app, score) in pinyinScores) {
            val prev = combined[app]
            if (prev == null || score > prev) {
                combined[app] = score
            }
        }

        return combined.entries
            .sortedByDescending { it.value }
            .take(maxResultsCount)
            .map { it.key }
    }

    fun getShortcuts(app: AppInfo, context: Context): List<ShortcutInfo> {
        val shortcuts = ShortcutRequest(context.launcher, app.user)
            .withContainer(app.targetComponent)
            .query(ShortcutRequest.PUBLISHED)
        return PopupPopulator.sortAndFilterShortcuts(shortcuts)
    }
}

/**
 * Runs Launcher3's word-start matcher first (preserving native order and short-circuiting when
 * direct matches fill [maxResultsCount]), then appends ranked Mandarin Pinyin matches for
 * remaining CJK app titles.
 */
internal fun List<AppInfo>.normalSearchWithPinyin(
    query: String,
    maxResultsCount: Int,
    hiddenApps: Set<String>,
    hiddenAppsInSearch: String,
    titleTransform: (String) -> String = { it },
): List<AppInfo> {
    if (maxResultsCount <= 0) return emptyList()

    val matcher = StringMatcherUtility.StringMatcher.getInstance()
    val directMatches = asSequence()
        .filter { StringMatcherUtility.matches(query, titleTransform(it.title?.toString().orEmpty()), matcher) }
        .filterHiddenApps(query, hiddenApps, hiddenAppsInSearch)
        .take(maxResultsCount)
        .toList()

    if (directMatches.size >= maxResultsCount) {
        return directMatches
    }

    val matchedSet = directMatches.toHashSet()
    val pinyinMatches = asSequence()
        .filter { it !in matchedSet }
        .filterHiddenApps(query, hiddenApps, hiddenAppsInSearch)
        .mapNotNull { app ->
            val title = app.title?.toString() ?: return@mapNotNull null
            val matchResult = PinyinMatcher.match(title, query)
            if (matchResult.type == MatchType.NO_MATCH) null else Pair(app, matchResult)
        }
        .sortedWith(
            compareBy(
                { it.second.type.priority },
                { -it.second.score },
            ),
        )
        .map { it.first }
        .take(maxResultsCount - directMatches.size)
        .toList()

    return directMatches + pinyinMatches
}

/** Leaves out the apps of the private space if the user has hidden them in the search. */
fun List<AppInfo>.filterPrivateSpace(context: Context): List<AppInfo> {
    val prefs = PreferenceManager2.getInstance(context)
    if (!prefs.hidePrivateSpaceInSearch.firstCached()) return this
    val userCache = UserCache.INSTANCE.get(context)
    return filterNot { userCache.getUserInfo(it.user).isPrivate }
}

fun Sequence<AppInfo>.filterHiddenApps(
    query: String,
    hiddenApps: Set<String>,
    hiddenAppsInSearch: String,
): Sequence<AppInfo> {
    if (hiddenApps.isEmpty()) return this

    return when (hiddenAppsInSearch) {
        HiddenAppsInSearch.ALWAYS -> {
            this
        }

        HiddenAppsInSearch.IF_NAME_TYPED -> {
            filter {
                val title = it.title?.toString().orEmpty()
                it.toComponentKey().toString() !in hiddenApps ||
                    title.lowercase(Locale.getDefault()) == query ||
                    PinyinMatcher.isExactMatch(title, query)
            }
        }

        else -> {
            filter { it.toComponentKey().toString() !in hiddenApps }
        }
    }
}
