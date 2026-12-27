package app.lawnchair.deck

import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import android.util.Log
import app.lawnchair.LawnchairLauncher
import app.lawnchair.flowerpot.Flowerpot
import app.lawnchair.launcher
import app.lawnchair.launcherNullable
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.DESKTOP_ICON_FLAG
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ItemInstallQueue
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.ModelTaskController
import com.android.launcher3.model.WorkspaceItemSpaceFinder
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.ApplicationInfoWrapper
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.IntArray
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LawndeckManager(private val context: Context) {

    // Pending package installs can outlive the launcher used for initial layout setup.
    private val launcher by lazy { context.launcherNullable ?: LawnchairLauncher.instance?.launcher }

    suspend fun enableLawndeck(
        onProgress: ((String) -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        val completionDeferred = CompletableDeferred<Unit>()

        if (!backupExists("bk")) createBackup("bk")
        if (backupExists("lawndeck")) {
            onProgress?.invoke("Restoring previous layout...")
            restoreBackup("lawndeck")
            completionDeferred.complete(Unit)
        } else {
            onProgress?.invoke("Categorizing apps...")
            addAllAppsToWorkspace(onProgress) {
                completionDeferred.complete(Unit)
            }
        }

        completionDeferred.await()
    }

    suspend fun disableLawndeck() = withContext(Dispatchers.IO) {
        if (backupExists("bk")) {
            createBackup("lawndeck")
            restoreBackup("bk")
        }
    }

    private fun createBackup(suffix: String) = runCatching {
        getDatabaseFiles(suffix).apply {
            db.copyTo(backupDb, overwrite = true)
            if (journal.exists()) journal.copyTo(backupJournal, overwrite = true)
        }
    }.onFailure { Log.e("LawndeckManager", "Failed to create backup: $suffix", it) }

    private fun restoreBackup(suffix: String) = runCatching {
        getDatabaseFiles(suffix).apply {
            backupDb.copyTo(db, overwrite = true)
            if (backupJournal.exists()) backupJournal.copyTo(journal, overwrite = true)
        }
        postRestoreActions()
    }.onFailure { Log.e("LawndeckManager", "Failed to restore backup: $suffix", it) }

    private fun getDatabaseFiles(suffix: String): DatabaseFiles {
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        val dbFile = context.getDatabasePath(idp.dbFile)
        return DatabaseFiles(
            db = dbFile,
            backupDb = File(dbFile.parent, "${suffix}_${idp.dbFile}"),
            journal = File(dbFile.parent, "${idp.dbFile}-journal"),
            backupJournal = File(dbFile.parent, "${suffix}_${idp.dbFile}-journal"),
        )
    }

    private fun backupExists(suffix: String): Boolean = getDatabaseFiles(suffix).backupDb.exists()

    private fun postRestoreActions() {
        ModelDbController(context).let { RestoreDbTask.performRestore(context, it) }
        MainScope().launch(Dispatchers.Main) {
            LauncherAppState.getInstance(context).model.forceReload()
        }
    }

    private fun addAllAppsToWorkspace(
        onProgress: ((String) -> Unit)?,
        onComplete: (() -> Unit)?,
    ) {
        val apps = launcher?.mAppsView?.appsStore?.apps ?: return
        if (apps.isEmpty()) {
            onComplete?.invoke()
            return
        }

        onProgress?.invoke("Categorizing apps...")

        val validApps = apps.mapNotNull { it as? AppInfo }
        val finalCategorizedApps = categorizeAppsWithSystemAndGoogle(validApps, context)

        onProgress?.invoke("Adding apps to workspace...")

        val launcher = this.launcher ?: return
        val model = launcher.model

        // Collect folders to add and count single apps
        val foldersToAdd = mutableListOf<FolderInfo>()
        var singleAppCount = 0

        // Process each category
        finalCategorizedApps.forEach { (category, categoryApps) ->
            if (categoryApps.isEmpty()) return@forEach

            if (categoryApps.size == 1) {
                // Single app - add directly to workspace
                val app = categoryApps.first()
                ItemInstallQueue.INSTANCE.get(context).queueItem(app.targetPackage, app.user)
                singleAppCount++
            } else {
                // Multiple apps - create folder
                onProgress?.invoke("Creating folder: $category...")
                val folderInfo = createFolderInfo(category, categoryApps)
                if (folderInfo != null) {
                    foldersToAdd.add(folderInfo)
                }
            }
        }

        // Add all folders with their items to workspace using custom task
        if (foldersToAdd.isNotEmpty()) {
            // Wait for folder task to complete
            model.enqueueModelUpdateTask(
                AddFoldersWithItemsTask(foldersToAdd) {
                    // Callback runs on UI thread from model task
                    // Also wait for ItemInstallQueue to finish for single apps
                    // ItemInstallQueue processes asynchronously, so we need to wait a bit
                    if (singleAppCount > 0) {
                        // Post to handler to give ItemInstallQueue time to process
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            onComplete?.invoke()
                        }, 800) // Wait for queue to process
                    } else {
                        onComplete?.invoke()
                    }
                },
            )
        } else {
            // No folders, but may have single apps
            if (singleAppCount > 0) {
                // Give ItemInstallQueue time to process
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    onComplete?.invoke()
                }, 800) // Wait for queue to process
            } else {
                onComplete?.invoke()
            }
        }
    }

    /**
     * Adds a newly installed app to the workspace with proper categorization.
     * This is called when a new app is installed and deck layout is enabled.
     *
     * @param packageName The package name of the newly installed app
     * @param user The user handle for the app
     * @param taskController The model task handling the package addition
     */
    fun addNewlyInstalledApp(
        packageName: String,
        user: UserHandle,
        taskController: ModelTaskController,
    ) {
        // Get app info from LauncherApps directly (app might not be in all apps list yet)
        val launcherApps = context.getSystemService(LauncherApps::class.java)
            ?: return
        val activities = launcherApps.getActivityList(packageName, user)
        if (activities.isEmpty()) return

        val activityInfo = activities[0]
        val appInfo = AppInfo(context, activityInfo, user)

        val intent = appInfo.intent

        // Determine category: Google Apps > System Apps > Flowerpot categories
        val category = when {
            packageName.startsWith("com.google.") -> "Google Apps"

            intent != null && ApplicationInfoWrapper(context, intent).isSystem() -> "System Apps"

            else -> {
                // Use flowerpot to categorize the app
                val potsManager = Flowerpot.Manager.getInstance(context)
                val categorizedApps = potsManager.categorizeApps(listOf(appInfo))

                if (categorizedApps.isEmpty()) {
                    // No category found, add directly to workspace
                    ItemInstallQueue.INSTANCE.get(context).queueItem(packageName, user)
                    return
                }

                // Get the category from flowerpot
                categorizedApps.entries.firstOrNull()?.key ?: run {
                    ItemInstallQueue.INSTANCE.get(context).queueItem(packageName, user)
                    return
                }
            }
        }

        // Check if there's already a folder for this category on workspace
        val existingFolder = findFolderByCategory(category, taskController.dataModel)

        if (existingFolder != null) {
            val workspaceItem = appInfo.makeWorkspaceItem(context) ?: return
            taskController.iconCache.getTitleAndIcon(workspaceItem, activityInfo, DESKTOP_ICON_FLAG)
            addToFolder(existingFolder, workspaceItem, launcherApps, taskController)
        } else {
            // Single app in category, add directly to workspace
            // The app will be categorized properly when added
            ItemInstallQueue.INSTANCE.get(context).queueItem(packageName, user)
        }
    }

    private fun addToFolder(
        info: FolderInfo,
        item: WorkspaceItemInfo,
        launcherApps: LauncherApps,
        taskController: ModelTaskController,
    ) {
        val dataModel = taskController.dataModel
        MAIN_EXECUTOR.execute {
            val inModel = synchronized(dataModel) { dataModel.itemsIdMap[info.id] === info }
            val launcher = LawnchairLauncher.instance
            val folder = if (inModel) launcher?.findFolderIcon(info.id)?.folder else null
            val accepted = inModel && folder?.isDestroyed != true &&
                (launcher?.isWorkspaceLoading != false || folder?.info === info)
            if (accepted) {
                item.rank = info.getContents().size
                info.add(item)
            }

            taskController.model.enqueueInstallWhenLoaded {
                val current = synchronized(dataModel) { dataModel.itemsIdMap[info.id] }
                val enabled = launcherApps.isActivityEnabled(item.targetComponent, item.user)
                if (accepted && (!enabled || current !== info)) {
                    MAIN_EXECUTOR.execute { info.getContents().remove(item) }
                }
                if (!enabled) return@enqueueInstallWhenLoaded

                when {
                    accepted && current === info ->
                        taskController.getModelWriter().addOrMoveItemInDatabase(item, info.id, 0, item.rank % 4, item.rank / 4)

                    current is FolderInfo && current !== info && current.title?.toString() == info.title?.toString() ->
                        addToFolder(current, item, launcherApps, taskController)

                    else -> addToDesktop(item, taskController)
                }
            }
        }
    }

    // The generic queue commits pending Undo actions and filters out system apps.
    private fun addToDesktop(item: WorkspaceItemInfo, taskController: ModelTaskController) {
        val dataModel = taskController.dataModel
        val screens = synchronized(dataModel) {
            val key = item.componentKey
            if (dataModel.itemsIdMap.any { it.itemType == item.itemType && it.componentKey == key }) return
            dataModel.itemsIdMap.collectWorkspaceScreens(context)
        }
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        val finder = WorkspaceItemSpaceFinder(dataModel, idp, taskController.model)
        val (screen, x, y) = finder.findSpaceForItem(screens, IntArray(), arrayListOf(), item.spanX, item.spanY, context)
        item.rank = 0
        taskController.getModelWriter().addItemToDatabase(item, CONTAINER_DESKTOP, screen, x, y)
        taskController.scheduleCallbackTask { it.bindItemsAdded(listOf(item)) }
    }

    private fun findFolderByCategory(category: String, dataModel: BgDataModel): FolderInfo? {
        // Search through workspace items to find folder with matching category name
        synchronized(dataModel) {
            dataModel.itemsIdMap.forEach { item ->
                if (item is FolderInfo && item.title?.toString() == category) {
                    return item
                }
            }
        }
        return null
    }

    private fun createFolderInfo(categoryName: String, apps: List<AppInfo>): FolderInfo? {
        if (apps.isEmpty()) return null

        val folderInfo = FolderInfo().apply {
            title = categoryName
        }

        // Create workspace items for each app and add to folder
        apps.forEach { app ->
            val workspaceItem = app.makeWorkspaceItem(context) ?: return@forEach
            folderInfo.add(workspaceItem)
        }

        // Only return folder if it has items
        return if (folderInfo.getContents().isNotEmpty()) folderInfo else null
    }

    private data class DatabaseFiles(
        val db: File,
        val backupDb: File,
        val journal: File,
        val backupJournal: File,
    )
}
