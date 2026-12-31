package app.lawnchair.data.iconoverride

import android.content.Context
import android.os.UserHandle
import app.lawnchair.data.AppDatabase
import app.lawnchair.icons.CustomIconStorage
import app.lawnchair.icons.picker.IconPickerItem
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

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

    val overridesMap: Map<ComponentKey, IconPickerItem>
        get() {
            if (!initialLoadCompleted) {
                readBeforeInitialLoad = true
            }
            return _overridesMap
        }

    private val initialLoadDeferred = CompletableDeferred<Unit>()

    init {
        scope.launch {
            dao.observeAll()
                .flowOn(Dispatchers.Main)
                .collect { overrides ->
                    val wasInitialLoad = !initialLoadCompleted
                    val updatedMap = overrides.associateBy(
                        keySelector = { it.target },
                        valueTransform = { it.iconPickerItem },
                    )
                    _overridesMap = updatedMap
                    initialLoadCompleted = true
                    initialLoadDeferred.complete(Unit)
                    if (wasInitialLoad && readBeforeInitialLoad && updatedMap.isNotEmpty()) {
                        val packagesByUser = updatedMap.keys
                            .groupBy({ it.user }, { it.componentName.packageName })
                        val model = LauncherAppState.INSTANCE.get(context).model
                        Executors.MODEL_EXECUTOR.execute {
                            packagesByUser.forEach { (user, packages) ->
                                packages.distinct().forEach { pkg ->
                                    model.onAppIconChanged(pkg, user)
                                }
                            }
                        }
                    }
                }
        }
    }

    suspend fun setOverride(target: ComponentKey, item: IconPickerItem) {
        initialLoadDeferred.await()
        withContext(NonCancellable) {
            CustomIconStorage.withBackupLock {
                val previous = dao.getTarget(target)?.iconPickerItem ?: _overridesMap[target]
                dao.insert(IconOverride(target, item))
                // Keep the in-memory map in sync before any icon reload. The Room Flow update is
                // async and can race with onAppIconChanged / forceReload, leaving stale icons cached.
                _overridesMap = _overridesMap + (target to item)
                deleteCustomImageIfUnusedLocked(previous)
            }
        }
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            updatePackageIcons(target)
        }
    }

    suspend fun deleteOverride(target: ComponentKey) {
        initialLoadDeferred.await()
        withContext(NonCancellable) {
            CustomIconStorage.withBackupLock {
                val previous = dao.getTarget(target)?.iconPickerItem ?: _overridesMap[target]
                dao.delete(target)
                _overridesMap = _overridesMap - target
                deleteCustomImageIfUnusedLocked(previous)
            }
        }
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            updatePackageIcons(target)
        }
    }

    fun observeTarget(target: ComponentKey) = dao.observeTarget(target)

    fun observeCount() = dao.observeCount()

    /**
     * Returns a persistable fingerprint of per-app icon overrides for [packageName]/[user].
     * Used as part of icon-cache freshness so clearing an override invalidates the cache entry.
     */
    fun getPackageOverrideState(packageName: String, user: UserHandle): String {
        return overridesMap.asSequence()
            .filter {
                it.key.componentName.packageName == packageName && it.key.user == user
            }
            .sortedBy { it.key.componentName.className }
            .joinToString(";") { (key, item) ->
                "${key.componentName.className}:${item.packPackageName}/${item.drawableName}/${item.type}"
            }
    }

    suspend fun deleteAll() {
        try {
            withContext(NonCancellable) {
                CustomIconStorage.withBackupLock {
                    val removedCustomIcons = dao.getAll()
                        .asSequence()
                        .map { it.iconPickerItem }
                        .filter { it.type.isCustomImage }
                        .map { it.drawableName }
                        .toSet()
                    dao.deleteAll()
                    _overridesMap = emptyMap()
                    if (removedCustomIcons.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            removedCustomIcons.forEach { fileName ->
                                CustomIconStorage.deleteFile(context, fileName)
                            }
                        }
                    }
                }
            }
        } finally {
            LauncherAppState.getInstance(context).model.reloadIfActive()
        }
    }

    private suspend fun deleteCustomImageIfUnusedLocked(previous: IconPickerItem?) {
        if (previous == null || !previous.type.isCustomImage) return
        val stillReferenced = dao.getAll().any {
            it.iconPickerItem.type.isCustomImage &&
                it.iconPickerItem.drawableName == previous.drawableName
        }
        if (!stillReferenced) {
            withContext(Dispatchers.IO) {
                CustomIconStorage.deleteFile(context, previous.drawableName)
            }
        }
    }

    private fun updatePackageIcons(target: ComponentKey) {
        val model = LauncherAppState.INSTANCE.get(context).model

        model.onPackageIconsUpdated(hashSetOf(target.componentName.packageName), target.user)
    }

    override fun close() {
        TODO("Not yet implemented")
    }

    companion object {
        @JvmField
        val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getIconOverrideRepository)
    }
}
