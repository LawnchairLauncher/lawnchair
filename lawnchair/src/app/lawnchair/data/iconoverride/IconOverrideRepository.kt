package app.lawnchair.data.iconoverride

import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import app.lawnchair.data.AppDatabase
import app.lawnchair.icons.picker.IconPickerItem
import app.lawnchair.util.requireSystemService
import com.android.launcher3.LauncherAppState
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.Executors
import com.android.launcher3.util.SafeCloseable
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@LauncherAppSingleton
class IconOverrideRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : SafeCloseable {

    private val scope = MainScope() + CoroutineName("IconOverrideRepository")
    private val dao = AppDatabase.INSTANCE.get(context).iconOverrideDao()

    @Volatile
    private var _overridesMap = mapOf<ComponentKey, IconPickerItem>()

    @Volatile
    private var initialLoadCompleted = false

    @Volatile
    private var readBeforeInitialLoad = false

    private val writeLock = Any()

    // Local writes not yet reflected by a Room emission. A null value marks a deletion.
    private val pendingWrites = mutableMapOf<ComponentKey, IconPickerItem?>()
    private var pendingClearAll = false

    private val initialLoadDeferred = CompletableDeferred<Unit>()

    val overridesMap: Map<ComponentKey, IconPickerItem>
        get() {
            // Remember whether icons were resolved before the database was loaded, so they can
            // be refreshed once the initial Room emission arrives.
            if (!initialLoadCompleted) {
                readBeforeInitialLoad = true
            }
            return _overridesMap
        }

    init {
        scope.launch {
            dao.observeAll()
                .flowOn(Dispatchers.Main)
                // Retry a failed query so the initial-load barrier stays recoverable.
                .retryWhen { _, _ ->
                    delay(INITIAL_LOAD_RETRY_DELAY_MS)
                    true
                }
                .collect { overrides ->
                    val emitted = overrides.associateBy(
                        keySelector = { it.target },
                        valueTransform = { it.iconPickerItem },
                    )
                    val targetsToRefresh = synchronized(writeLock) {
                        // A pre-write snapshot can arrive after a load timeout or a direct write.
                        // Drop pending entries only once Room reflects them.
                        if (pendingClearAll && emitted.all { (key, item) ->
                                pendingWrites.containsKey(key) && pendingWrites[key] == item
                            }
                        ) {
                            pendingClearAll = false
                        }
                        val iterator = pendingWrites.entries.iterator()
                        while (iterator.hasNext()) {
                            val (key, item) = iterator.next()
                            if (emitted[key] == item) iterator.remove()
                        }
                        val effective = buildMap {
                            if (!pendingClearAll) putAll(emitted)
                            pendingWrites.forEach { (key, item) ->
                                if (item == null) remove(key) else put(key, item)
                            }
                        }
                        val previous = _overridesMap
                        _overridesMap = effective

                        val isInitialLoad = !initialLoadCompleted
                        if (isInitialLoad) {
                            initialLoadCompleted = true
                            initialLoadDeferred.complete(Unit)
                        }

                        if (isInitialLoad) {
                            if (readBeforeInitialLoad && effective.isNotEmpty()) {
                                // The launcher may have resolved and cached icons before Room
                                // delivered the persisted overrides. Regenerate those icons so
                                // the overrides apply.
                                effective.keys.toList()
                            } else {
                                emptyList()
                            }
                        } else {
                            // A delayed snapshot can differ from the map updated by a write.
                            // Refresh the affected packages so the displayed icon matches the
                            // latest state.
                            (effective.keys + previous.keys)
                                .filter { effective[it] != previous[it] }
                        }
                    }
                    refreshTargets(targetsToRefresh)
                }
        }
    }

    suspend fun setOverride(target: ComponentKey, item: IconPickerItem) {
        withContext(NonCancellable) {
            // Wait briefly for the initial database load so a late emission cannot overwrite this
            // override. Do not block forever if the full-table read keeps failing.
            awaitInitialLoadOrTimeout()
            synchronized(writeLock) { pendingWrites[target] = item }
            dao.insert(IconOverride(target, item))
            // Keep the in-memory map in sync before any icon reload. The Room Flow update is
            // async and can race with onAppIconChanged / forceReload, leaving stale icons cached.
            synchronized(writeLock) { _overridesMap = _overridesMap + (target to item) }
            // Schedule cache regeneration here, not in the picker, so it also runs when the
            // picker scope is cancelled right after the commit.
            refreshTargets(listOf(target))
        }
    }

    suspend fun deleteOverride(target: ComponentKey) {
        withContext(NonCancellable) {
            // Wait briefly for the initial database load so a late emission cannot restore this
            // override. Do not block forever if the full-table read keeps failing.
            awaitInitialLoadOrTimeout()
            synchronized(writeLock) { pendingWrites[target] = null }
            dao.delete(target)
            synchronized(writeLock) { _overridesMap = _overridesMap - target }
            refreshTargets(listOf(target))
        }
    }

    fun observeTarget(target: ComponentKey) = dao.observeTarget(target)

    fun observeCount() = dao.observeCount()

    /**
     * Returns a persistable fingerprint of per-app icon overrides for [packageName]/[user].
     * Used as part of icon-cache freshness so clearing an override invalidates the cache entry.
     */
    fun getPackageOverrideState(packageName: String, user: UserHandle): String {
        val entries = overridesMap.asSequence()
            .filter {
                it.key.componentName.packageName == packageName && it.key.user == user
            }
            .sortedBy { it.key.componentName.className }
            .joinToString(";") { (key, item) ->
                "${key.componentName.className}:${item.packPackageName}/${item.drawableName}/${item.type}"
            }
        if (entries.isEmpty()) return ""
        // Bump the version when override rendering changes so cached themed bitmaps from older
        // builds no longer match and are regenerated with the current policy.
        return "$OVERRIDE_STATE_VERSION|$entries"
    }

    suspend fun deleteAll() {
        // Do not wait for the initial snapshot: reset must also work when the initial query never
        // emits. The delete writes directly to the DAO and does not need the decoded rows.
        withContext(NonCancellable) {
            synchronized(writeLock) {
                pendingClearAll = true
                pendingWrites.clear()
            }
            dao.deleteAll()
            synchronized(writeLock) { _overridesMap = emptyMap() }
        }
        LauncherAppState.getInstance(context).model.reloadIfActive()
    }

    private suspend fun awaitInitialLoadOrTimeout() {
        withTimeoutOrNull(INITIAL_LOAD_TIMEOUT_MS) { initialLoadDeferred.await() }
    }

    private fun refreshTargets(targets: Collection<ComponentKey>) {
        if (targets.isEmpty()) return
        val packagesByUser = targets
            .groupBy({ it.user }, { it.componentName.packageName })
        Executors.MODEL_EXECUTOR.execute {
            val launcherApps: LauncherApps = context.requireSystemService()
            val model = LauncherAppState.INSTANCE.get(context).model
            packagesByUser.forEach { (user, packages) ->
                packages.distinct().forEach { packageName ->
                    // PackageUpdatedTask deletes workspace items for packages that are not
                    // enabled for the user. Skip temporarily unavailable packages; their icons
                    // are refreshed by package events once they become available again.
                    if (!launcherApps.isPackageEnabled(packageName, user)) return@forEach
                    // Regenerate the cached icon first; onPackageIconsUpdated assumes freshness.
                    model.onAppIconChanged(packageName, user)
                    model.onPackageIconsUpdated(hashSetOf(packageName), user)
                }
            }
        }
    }

    override fun close() {
        TODO("Not yet implemented")
    }

    companion object {
        private const val INITIAL_LOAD_RETRY_DELAY_MS = 1_000L
        private const val INITIAL_LOAD_TIMEOUT_MS = 2_000L
        private const val OVERRIDE_STATE_VERSION = "override-v2"

        @JvmField
        val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getIconOverrideRepository)
    }
}
