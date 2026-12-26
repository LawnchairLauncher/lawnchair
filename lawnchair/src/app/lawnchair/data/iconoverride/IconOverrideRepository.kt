package app.lawnchair.data.iconoverride

import android.content.Context
import android.os.UserHandle
import android.util.Log
import app.lawnchair.data.AppDatabase
import app.lawnchair.icons.iconpack.LocalIconPack
import app.lawnchair.icons.picker.IconPickerItem
import com.android.launcher3.LauncherAppState
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.SafeCloseable
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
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
    val overridesMap get() = _overridesMap

    private val updatePackageQueue = ConcurrentLinkedQueue<ComponentKey>()

    init {
        scope.launch {
            dao.observeAll()
                .flowOn(Dispatchers.Main)
                .collect { overrides ->
                    _overridesMap = overrides.associateBy(
                        keySelector = { it.target },
                        valueTransform = { it.iconPickerItem },
                    )
                    while (updatePackageQueue.isNotEmpty()) {
                        val target = updatePackageQueue.poll() ?: continue
                        updatePackageIcons(target)
                    }
                    cleanupOrphanedFiles(overrides)
                }
        }
    }

    private fun cleanupOrphanedFiles(overrides: List<IconOverride>) {
        val referenced = buildSet {
            overrides.forEach { override ->
                val item = override.iconPickerItem
                if (item.packPackageName == LocalIconPack.PACKAGE_NAME) {
                    add(item.drawableName)
                    add("${LocalIconPack.SOURCE_PREFIX}${item.drawableName}")
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                val customIconsDir = File(context.filesDir, LocalIconPack.CUSTOM_ICONS_DIR)
                if (!customIconsDir.isDirectory) return@launch
                val cutoffMs = System.currentTimeMillis() - ORPHAN_CLEANUP_GRACE_MS
                customIconsDir.listFiles().orEmpty().forEach { file ->
                    if (file.isFile && file.name !in referenced && file.lastModified() < cutoffMs) {
                        if (!file.delete()) {
                            Log.w(TAG, "Failed to delete orphaned icon file ${file.name}")
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to clean up orphaned custom icons", t)
            }
        }
    }

    suspend fun setOverride(target: ComponentKey, item: IconPickerItem) {
        val existing = _overridesMap[target]
        dao.insert(IconOverride(target, item))
        // Keep the in-memory map in sync before any icon reload. The Room Flow update is
        // async and can race with onAppIconChanged / forceReload, leaving stale icons cached.
        _overridesMap = _overridesMap + (target to item)
        updatePackageQueue.offer(target)
        if (existing?.packPackageName == LocalIconPack.PACKAGE_NAME && existing.drawableName != item.drawableName) {
            withContext(Dispatchers.IO) {
                if (!LocalIconPack.deleteIconFiles(context, existing.drawableName)) {
                    Log.w(TAG, "Could not delete replaced icon files for ${existing.drawableName}; cleanup will retry")
                }
            }
        }
    }

    suspend fun deleteOverride(target: ComponentKey) {
        val existing = _overridesMap[target]
        dao.delete(target)
        _overridesMap = _overridesMap - target
        updatePackageQueue.offer(target)
        if (existing?.packPackageName == LocalIconPack.PACKAGE_NAME) {
            withContext(Dispatchers.IO) {
                if (!LocalIconPack.deleteIconFiles(context, existing.drawableName)) {
                    Log.w(TAG, "Could not delete icon files for ${existing.drawableName}; cleanup will retry")
                }
            }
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
        dao.deleteAll()
        withContext(Dispatchers.IO) {
            runCatching {
                val customIconsDir = File(context.filesDir, LocalIconPack.CUSTOM_ICONS_DIR)
                if (customIconsDir.exists() && !customIconsDir.deleteRecursively()) {
                    Log.w(TAG, "Could not fully clear custom_icons directory; cleanup will retry")
                }
            }.onFailure {
                Log.w(TAG, "Failed to clear custom_icons directory", it)
            }
        }
        _overridesMap = emptyMap()
        LauncherAppState.getInstance(context).model.reloadIfActive()
    }

    private fun updatePackageIcons(target: ComponentKey) {
        val model = LauncherAppState.INSTANCE.get(context).model

        model.onPackageIconsUpdated(hashSetOf(target.componentName.packageName), target.user)
    }

    override fun close() {
        TODO("Not yet implemented")
    }

    companion object {
        private const val TAG = "IconOverrideRepository"
        private const val ORPHAN_CLEANUP_GRACE_MS = 60_000L

        @JvmField
        val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getIconOverrideRepository)
    }
}
