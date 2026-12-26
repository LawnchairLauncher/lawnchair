package app.lawnchair.search.algorithms

import android.content.Context
import app.lawnchair.allapps.views.SearchResultView
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.search.adapter.HISTORY
import app.lawnchair.search.adapter.SearchLinksTarget
import app.lawnchair.search.adapter.SearchTargetCompat
import app.lawnchair.search.adapter.SearchTargetFactory
import app.lawnchair.search.algorithms.engine.ActionsSectionBuilder
import app.lawnchair.search.algorithms.engine.AppsAndShortcutsSectionBuilder
import app.lawnchair.search.algorithms.engine.CalculationSectionBuilder
import app.lawnchair.search.algorithms.engine.ContactsSectionBuilder
import app.lawnchair.search.algorithms.engine.EmptyStateSectionBuilder
import app.lawnchair.search.algorithms.engine.FilesSectionBuilder
import app.lawnchair.search.algorithms.engine.HistorySectionBuilder
import app.lawnchair.search.algorithms.engine.SearchProvider
import app.lawnchair.search.algorithms.engine.SearchResult
import app.lawnchair.search.algorithms.engine.SearchSettingsSectionBuilder
import app.lawnchair.search.algorithms.engine.SectionBuilder
import app.lawnchair.search.algorithms.engine.SettingsSectionBuilder
import app.lawnchair.search.algorithms.engine.WebSuggestionsSectionBuilder
import app.lawnchair.search.algorithms.engine.provider.CalculatorSearchProvider
import app.lawnchair.search.algorithms.engine.provider.ContactsSearchProvider
import app.lawnchair.search.algorithms.engine.provider.FileSearchProvider
import app.lawnchair.search.algorithms.engine.provider.HistorySearchProvider
import app.lawnchair.search.algorithms.engine.provider.SettingsSearchProvider
import app.lawnchair.search.algorithms.engine.provider.ShortcutSearchProvider
import app.lawnchair.search.algorithms.engine.provider.apps.AppSearchProvider
import app.lawnchair.search.algorithms.engine.provider.web.CustomWebSearchProvider
import app.lawnchair.search.algorithms.engine.provider.web.WebSuggestionProvider
import com.android.launcher3.LauncherAppState
import com.android.launcher3.R
import com.android.launcher3.allapps.BaseAllAppsAdapter
import com.android.launcher3.search.SearchCallback
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LawnchairLocalSearchAlgorithm(context: Context) : LawnchairSearchAlgorithm(context) {

    private val appState = LauncherAppState.getInstance(context)

    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var currentJob: Job? = null
    private var modelRetryJob: Job? = null
    private val cacheLock = Any()
    private val lastProviderResults = HashMap<String, CachedProviderResults>()
    private val searchGeneration = AtomicLong(0L)

    private data class CachedProviderResults(
        val query: String,
        val results: List<SearchResult>,
    )

    private data class ProviderEmission(
        val results: List<SearchResult>,
        val isCarriedOver: Boolean,
    )

    private val appSearchProvider = AppSearchProvider
    private val shortcutSearchProvider = ShortcutSearchProvider
    private val historySearchProvider = HistorySearchProvider

    private val searchProviders: List<SearchProvider> = listOf(
        SettingsSearchProvider,
        FileSearchProvider,
        ContactsSearchProvider,
        WebSuggestionProvider,
    )

    override fun doSearch(query: String, callback: SearchCallback<BaseAllAppsAdapter.AdapterItem>) {
        val generation = synchronized(cacheLock) {
            val nextGeneration = searchGeneration.incrementAndGet()
            lastProviderResults.entries.removeAll { (_, cached) ->
                !isProgressiveQuery(cached.query, query)
            }
            nextGeneration
        }
        modelRetryJob?.cancel()
        modelRetryJob = appState.model.runWhenModelLoaded(coroutineScope) { apps ->
            if (searchGeneration.get() != generation) return@runWhenModelLoaded
            val appResults = appSearchProvider.search(context, query, apps)
            val shortcutResults = shortcutSearchProvider.search(context, appResults)

            currentJob?.cancel()
            currentJob = coroutineScope.launch {
                // Seed each async provider with its last emitted results only when the new query
                // is a progressive continuation of the cached query, so combine() delivers updated
                // app/shortcut matches immediately without wiping web suggestions or other async
                // sections on every keystroke and causing bottom action rows to jump up and flash
                // back down. Carried-over seeds are marked stale/non-actionable until the provider
                // emits fresh results for the current query.
                // See issue #7325 (symptom 1: results gated behind the slowest provider).
                val nonAppProvidersFlow = combine(
                    searchProviders.map { provider ->
                        val initial = synchronized(cacheLock) {
                            val cached = lastProviderResults[provider.id]
                            if (cached != null && isProgressiveQuery(cached.query, query)) {
                                cached.results
                            } else {
                                lastProviderResults.remove(provider.id)
                                emptyList()
                            }
                        }
                        provider.search(context, query)
                            .onEach { results ->
                                synchronized(cacheLock) {
                                    if (searchGeneration.get() == generation) {
                                        lastProviderResults[provider.id] = CachedProviderResults(query, results)
                                    }
                                }
                            }
                            .map { results -> ProviderEmission(results = results, isCarriedOver = false) }
                            .onStart {
                                emit(ProviderEmission(results = initial, isCarriedOver = initial.isNotEmpty()))
                            }
                    },
                ) { emissions ->
                    emissions.toList()
                }.distinctUntilChanged()

                val calcResult = CalculatorSearchProvider.search(context, query)
                    .firstOrNull()
                    ?: emptyList()
                val actionResults = generateActionResults(query)

                nonAppProvidersFlow.collect { providerEmissions ->
                    if (searchGeneration.get() != generation) return@collect
                    val freshNonAppResults = providerEmissions
                        .filterNot { it.isCarriedOver }
                        .flatMap { it.results }
                    val carriedOverNonAppResults = providerEmissions
                        .filter { it.isCarriedOver }
                        .flatMap { it.results }
                    val freshResults = appResults + shortcutResults + calcResult + freshNonAppResults + actionResults

                    val searchTargets = translateToSearchTargets(
                        results = freshResults,
                        carriedOverResults = carriedOverNonAppResults,
                    )
                    setFirstItemQuickLaunch(searchTargets)
                    val adapterItems = transformSearchResults(searchTargets)
                    withContext(Dispatchers.Main) {
                        if (searchGeneration.get() == generation) {
                            callback.onSearchResult(query, ArrayList(adapterItems))
                        }
                    }
                }
            }
        }
    }

    override fun doZeroStateSearch(callback: SearchCallback<BaseAllAppsAdapter.AdapterItem>) {
        synchronized(cacheLock) {
            searchGeneration.incrementAndGet()
            lastProviderResults.clear()
        }
        modelRetryJob?.cancel()
        currentJob?.cancel()

        val prefs = PreferenceManager.getInstance(context)
        val historyEnabled = prefs.searchResulRecentSuggestion.get()

        if (!historyEnabled) {
            callback.clearSearchResult()
        } else {
            currentJob = coroutineScope.launch {
                val prefs2 = PreferenceManager2.getInstance(context)
                val maxHistory = prefs2.maxRecentResultCount.firstCached()

                val historyResults = historySearchProvider.getRecentKeywords(context, maxHistory)

                val resultsToTranslate = if (historyResults.isNotEmpty()) {
                    historyResults + listOf(SearchResult.Action.SearchSettings)
                } else {
                    listOf(
                        SearchResult.Action.EmptyState(
                            titleRes = R.string.search_empty_state_title,
                            subtitleRes = R.string.search_empty_state_no_history_subtitle,
                        ),
                        SearchResult.Action.SearchSettings,
                    )
                }

                val searchTargets = translateToSearchTargets(resultsToTranslate)
                val adapterItems = transformSearchResults(searchTargets)
                withContext(Dispatchers.Main) {
                    callback.onSearchResult("", ArrayList(adapterItems))
                }
            }
        }
    }

    override fun cancel(interruptActiveRequests: Boolean) {
        modelRetryJob?.cancel()
        currentJob?.cancel()
        if (interruptActiveRequests) {
            synchronized(cacheLock) {
                searchGeneration.incrementAndGet()
                lastProviderResults.clear()
            }
        }
    }

    private fun generateActionResults(query: String): List<SearchResult.Action> {
        val actions = mutableListOf<SearchResult.Action>()
        val prefs = PreferenceManager.getInstance(context)
        val prefs2 = PreferenceManager2.getInstance(context)

        if (prefs.searchResultStartPageSuggestion.get()) {
            val provider = prefs2.webSuggestionProvider.firstCached()
            val webProvider = provider.configure(context)

            val providerName = if (webProvider is CustomWebSearchProvider) {
                webProvider.getDisplayName()
            } else {
                context.getString(webProvider.label)
            }

            actions.add(
                SearchResult.Action.WebSearch(
                    query = query,
                    providerName = providerName,
                    searchUrl = webProvider.getSearchUrl(query),
                    providerIconRes = webProvider.iconRes,
                    tintIcon = webProvider is CustomWebSearchProvider,
                ),
            )
        }

        if (SearchLinksTarget.resolveMarketSearchActivity(context) != null) {
            actions.add(SearchResult.Action.MarketSearch(query = query))
        }

        actions.add(SearchResult.Action.SearchSettings)

        return actions
    }

    private val sectionBuilders: List<SectionBuilder> = listOf(
        AppsAndShortcutsSectionBuilder,
        CalculationSectionBuilder,
        WebSuggestionsSectionBuilder,
        ContactsSectionBuilder,
        FilesSectionBuilder,
        SettingsSectionBuilder,
        HistorySectionBuilder,
        ActionsSectionBuilder,
        EmptyStateSectionBuilder,
        SearchSettingsSectionBuilder,
    )

    private fun translateToSearchTargets(
        results: List<SearchResult>,
        carriedOverResults: List<SearchResult> = emptyList(),
    ): List<SearchTargetCompat> {
        val factory = SearchTargetFactory(context)
        val allResults = if (carriedOverResults.isEmpty()) results else results + carriedOverResults
        val carriedOverTargetTypes = carriedOverResults.mapNotNullTo(HashSet()) { result ->
            when (result) {
                is SearchResult.Contact -> SearchTargetCompat.RESULT_TYPE_CONTACT_TILE
                is SearchResult.File -> SearchTargetCompat.RESULT_TYPE_FILE_TILE
                is SearchResult.Setting -> SearchTargetCompat.RESULT_TYPE_SETTING_TILE
                is SearchResult.WebSuggestion -> SearchTargetCompat.RESULT_TYPE_SUGGESTIONS
                else -> null
            }
        }

        // The new function is just a flatMap. It's declarative and beautiful.
        return sectionBuilders.flatMap { builder ->
            builder.build(context, factory, allResults).onEach { target ->
                if (target.resultType in carriedOverTargetTypes && target.packageName != HISTORY) {
                    target.extras.putBoolean(SearchResultView.EXTRA_STALE_RESULT, true)
                }
            }
        }
    }

    private fun isProgressiveQuery(previousQuery: String, currentQuery: String): Boolean {
        val previous = previousQuery.trim()
        val current = currentQuery.trim()
        if (previous.isEmpty() || current.isEmpty()) return false
        return current.startsWith(previous, ignoreCase = true) ||
            previous.startsWith(current, ignoreCase = true)
    }
}
