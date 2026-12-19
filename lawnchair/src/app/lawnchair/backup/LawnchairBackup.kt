package app.lawnchair.backup

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.core.graphics.drawable.toBitmap
import app.lawnchair.LawnchairProto.BackupInfo
import app.lawnchair.data.AppDatabase
import app.lawnchair.util.hasFlag
import app.lawnchair.util.restartLauncher
import app.lawnchair.util.scaleDownTo
import app.lawnchair.util.scaleDownToDisplaySize
import app.lawnchair.wallpaper.WallpaperColorsCompat
import app.lawnchair.wallpaper.WallpaperManagerCompat
import com.android.launcher3.BuildConfig
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherSettings
import com.android.launcher3.R
import com.android.launcher3.model.DeviceGridState
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.provider.RestoreDbTask
import com.google.protobuf.Timestamp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LawnchairBackup(
    private val context: Context,
    private val uri: Uri,
) {
    lateinit var info: BackupInfo
    var screenshot: Bitmap? = null
    var wallpaper: Bitmap? = null

    suspend fun readInfoAndPreview() {
        var tmpScreenshot: Bitmap? = null
        var tmpWallpaper: Bitmap? = null
        readZip(
            mapOf(
                INFO_FILE_NAME to { info = BackupInfo.newBuilder().mergeFrom(it).build() },
                SCREENSHOT_FILE_NAME to { tmpScreenshot = BitmapFactory.decodeStream(it) },
                WALLPAPER_FILE_NAME to { tmpWallpaper = BitmapFactory.decodeStream(it) },
            ),
        )
        val size = max(info.previewWidth, info.previewHeight).coerceAtMost(4000)
        screenshot = tmpScreenshot?.scaleDownTo(size)
        wallpaper = tmpWallpaper?.scaleDownToDisplaySize(context)
    }

    /**
     * Stages layout and settings for [applyPendingRestore] to apply on the next start before the
     * process loads them into memory (SharedPreferences, DataStore, open databases).
     *
     * Extracts and validates into a temporary directory before atomically replacing any previously
     * queued restore so a failed extraction or invalid archive never erases an existing request.
     */
    suspend fun restore(selectedContents: Int) {
        val handlers = mutableMapOf<String, suspend (InputStream) -> Unit>()
        val contents = selectedContents and info.contents
        val stageLayout = contents.hasFlag(INCLUDE_LAYOUT_AND_SETTINGS)
        val stagingDir = pendingRestoreDir(context)
        val tempStagingDir = if (stageLayout) {
            File(context.filesDir, "${PENDING_RESTORE_DIR_NAME}_next_${UUID.randomUUID()}")
        } else {
            null
        }
        try {
            if (tempStagingDir != null) {
                withContext(Dispatchers.IO) {
                    check(tempStagingDir.mkdirs()) {
                        "Couldn't create temporary restore staging directory"
                    }
                }
                getFiles(context, forRestore = true).keys.forEach { name ->
                    handlers[name] = { input ->
                        File(tempStagingDir, name).outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
            if (contents.hasFlag(INCLUDE_WALLPAPER)) {
                handlers[WALLPAPER_FILE_NAME] = {
                    val wallpaperManager = WallpaperManager.getInstance(context)
                    wallpaperManager.setBitmap(BitmapFactory.decodeStream(it))
                }
            }
            readZip(handlers)
            if (tempStagingDir != null) {
                withContext(Dispatchers.IO) {
                    val stagedLauncherDb = File(tempStagingDir, LAUNCHER_DB_FILE_NAME)
                    if (!stagedLauncherDb.isFile || !opensAsLauncherDb(stagedLauncherDb)) {
                        throw IllegalStateException("Backup is missing a readable launcher database")
                    }
                    File(tempStagingDir, INFO_FILE_NAME).outputStream().use { info.writeTo(it) }
                    // Written last before promoting tempStagingDir so only a completely validated
                    // restore is ever applied. The marker holds an ID for this restore, see rollBackSwap.
                    File(tempStagingDir, PENDING_RESTORE_READY_FILE_NAME).writeText(UUID.randomUUID().toString())
                    promoteStagingDir(tempStagingDir, stagingDir)
                    pendingSupersededFile(context).delete()
                }
            }
        } finally {
            if (tempStagingDir != null && tempStagingDir.exists()) {
                withContext(Dispatchers.IO) {
                    tempStagingDir.deleteRecursively()
                }
            }
        }
    }

    private fun promoteStagingDir(tempStagingDir: File, stagingDir: File) {
        if (!stagingDir.exists()) {
            check(tempStagingDir.renameTo(stagingDir)) {
                "Couldn't promote staged restore into place"
            }
            return
        }
        val previousStagingDir = File(context.filesDir, "${PENDING_RESTORE_DIR_NAME}_prev_${UUID.randomUUID()}")
        check(stagingDir.renameTo(previousStagingDir)) {
            "Couldn't move previous staged restore aside"
        }
        if (!tempStagingDir.renameTo(stagingDir)) {
            if (!previousStagingDir.renameTo(stagingDir)) {
                Log.e(TAG, "Couldn't restore previous staged restore after promotion failure")
            }
            throw IllegalStateException("Couldn't promote staged restore into place")
        }
        previousStagingDir.deleteRecursively()
    }

    private suspend fun readZip(handlers: Map<String, suspend (InputStream) -> Unit>) {
        withContext(Dispatchers.IO) {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")!!
            pfd.use {
                FileInputStream(it.fileDescriptor).use { inStream ->
                    ZipInputStream(inStream).use { zipIs ->
                        var entry: ZipEntry?
                        while (true) {
                            entry = zipIs.nextEntry
                            if (entry == null) break
                            handlers[entry.name]?.invoke(zipIs)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val BACKUP_VERSION = 1
        private const val PREFS_FILE_NAME = "${LauncherFiles.SHARED_PREFERENCES_KEY}.xml"
        private const val PREFS_DB_FILE_NAME = "preferences"
        private const val PREFS_DATASTORE_FILE_NAME = "preferences.preferences_pb"

        const val INFO_FILE_NAME = "info.pb"
        const val WALLPAPER_FILE_NAME = "wallpaper.png"
        const val SCREENSHOT_FILE_NAME = "screenshot.png"
        const val LAUNCHER_DB_FILE_NAME = "launcher.db"
        const val RESTORED_DB_FILE_NAME = "restored.db"

        private const val TAG = "LawnchairBackup"
        private const val PENDING_RESTORE_DIR_NAME = "pending_restore"
        private const val PENDING_RESTORE_READY_FILE_NAME = "ready"
        private const val PENDING_RESTORE_FINISH_FILE_NAME = "pending_restore_finish.pb"
        private const val PENDING_RESTORE_SUPERSEDED_FILE_NAME = "pending_restore_superseded"
        private const val RESTORING_SUFFIX = ".restoring"
        private const val STARTED_SUFFIX = ".started"
        private const val FINISH_DONE = "done"
        private const val FINISH_DISCARD_PENDING = "discard"
        private const val SWAP_DIR_NAME = "restore_swap"
        private const val SWAP_MOVED_FILE_NAME = "moved"
        private const val SWAP_COMMITTED_FILE_NAME = "committed"
        private const val SWAP_VERIFIED_FILE_NAME = "verified"
        private const val SWAP_REPLACED_FILE_NAME = "replaced"
        private const val SWAP_STAGING_ID_FILE_NAME = "staging_id"
        private const val SWAP_RETRY_FILE_NAME = "retry"
        private const val SWAP_RETURNED_FILE_NAME = "returned"
        private val SQLITE_SIDE_FILE_SUFFIXES = listOf("-journal", "-wal", "-shm")

        // ModelDbController's record that it created an empty launcher database.
        private const val EMPTY_DATABASE_FLAG = "EMPTY_DATABASE_CREATED"

        const val INCLUDE_LAYOUT_AND_SETTINGS = 1 shl 0
        const val INCLUDE_WALLPAPER = 1 shl 1

        const val MIME_TYPE = "application/zip"
        val EXTRA_MIME_TYPES = arrayOf(MIME_TYPE, "application/x-zip", "application/octet-stream")

        val contentOptions = listOf(
            INCLUDE_LAYOUT_AND_SETTINGS to R.string.backup_content_layout_and_settings,
            INCLUDE_WALLPAPER to R.string.backup_content_wallpaper,
        )

        fun generateBackupFileName(): String {
            val fileName = "Lawnchair_Backup ${SimpleDateFormat.getDateTimeInstance().format(Date())}"
            return "$fileName.lawnchairbackup"
        }

        fun getFiles(context: Context, forRestore: Boolean): Map<String, File> {
            return mapOf(
                LAUNCHER_DB_FILE_NAME to launcherDbFile(context, forRestore),
                PREFS_FILE_NAME to prefsFile(context),
                PREFS_DB_FILE_NAME to prefsDbFile(context),
                PREFS_DATASTORE_FILE_NAME to prefsDataStoreFile(context),
            )
        }

        private enum class SwapState {
            SETTLED,
            SETTLED_PREFS_LOADED,
            PENDING,
        }

        private sealed class ReadyMarkerState {
            data object Absent : ReadyMarkerState()
            data class Present(val id: String) : ReadyMarkerState()
            data class Unreadable(val cause: Throwable?) : ReadyMarkerState()
        }

        private fun readReadyMarker(stagingDir: File): ReadyMarkerState {
            if (!stagingDir.exists()) return ReadyMarkerState.Absent
            val entries = stagingDir.list()
                ?: return ReadyMarkerState.Unreadable(IOException("Cannot list pending restore staging directory"))
            if (PENDING_RESTORE_READY_FILE_NAME !in entries) return ReadyMarkerState.Absent
            val ready = File(stagingDir, PENDING_RESTORE_READY_FILE_NAME)
            return try {
                val id = ready.readText().trim()
                if (id.isEmpty()) {
                    ReadyMarkerState.Unreadable(IOException("Pending restore ready marker is empty"))
                } else {
                    ReadyMarkerState.Present(id)
                }
            } catch (t: Throwable) {
                ReadyMarkerState.Unreadable(t)
            }
        }

        /**
         * Moves a restore staged by [restore] into place before anything reads settings or
         * databases, then [finishPendingRestore] completes and verifies it after app setup.
         * Keeps the original files in `restore_swap` until verification succeeds so failures or
         * interruptions can roll back to the previous installation.
         */
        fun applyPendingRestore(context: Context) {
            val swapState = try {
                rollBackSwap(context)
            } catch (t: Throwable) {
                Log.e(TAG, "Couldn't settle an earlier restore, trying again on the next start", t)
                SwapState.PENDING
            }
            val stagingDir = pendingRestoreDir(context)
            when (swapState) {
                SwapState.PENDING -> return

                SwapState.SETTLED_PREFS_LOADED -> {
                    if (File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).exists()) {
                        Log.i(TAG, "Rollback loaded SharedPreferences, deferring the staged restore to the next start")
                    }
                    return
                }

                SwapState.SETTLED -> Unit
            }
            val supersededFile = pendingSupersededFile(context)
            if (supersededFile.exists()) {
                val supersededId = runCatching { supersededFile.readText().trim() }.getOrNull()
                if (supersededId == null) {
                    Log.e(TAG, "Couldn't read superseded restore marker, trying again on the next start")
                    return
                }
                when (val marker = readReadyMarker(stagingDir)) {
                    ReadyMarkerState.Absent -> Unit

                    is ReadyMarkerState.Unreadable -> {
                        Log.e(TAG, "Couldn't read staged restore marker, trying again on the next start", marker.cause)
                        return
                    }

                    is ReadyMarkerState.Present -> {
                        if (marker.id == supersededId && !retireStaging(stagingDir)) {
                            Log.e(TAG, "Couldn't retire superseded staged restore, trying again on the next start")
                            return
                        }
                    }
                }
                supersededFile.delete()
            }
            if (!stagingDir.exists()) return
            when (val marker = readReadyMarker(stagingDir)) {
                ReadyMarkerState.Absent -> {
                    stagingDir.deleteRecursively()
                    return
                }

                is ReadyMarkerState.Unreadable -> {
                    Log.e(TAG, "Couldn't read staged restore marker, trying again on the next start", marker.cause)
                    return
                }

                is ReadyMarkerState.Present -> Unit
            }
            // This restore replaces whatever an earlier one installed, so that one's finishing
            // records must go first; otherwise they'd act on this one. Wait if they can't — keep
            // this check outside the try/finally below so staging isn't deleted before retrying.
            if (!clearFinishRecords(context)) {
                Log.e(TAG, "Couldn't clear an earlier restore's records, trying again on the next start")
                return
            }
            val replacements = mutableListOf<Pair<File, File>>()
            var keepStaging = false
            try {
                val stagedLauncherDb = File(stagingDir, LAUNCHER_DB_FILE_NAME)
                if (!stagedLauncherDb.isFile || !opensAsLauncherDb(stagedLauncherDb)) {
                    Log.e(TAG, "Not restoring the backup: its launcher database is missing or can't be read")
                    showRestoreFailed(context)
                    return
                }
                getFiles(context, forRestore = true).forEach { (name, destination) ->
                    val staged = File(stagingDir, name)
                    if (!staged.exists()) return@forEach
                    destination.parentFile?.mkdirs()
                    val copy = File(destination.path + RESTORING_SUFFIX)
                    replacements += copy to destination
                    staged.copyTo(copy, overwrite = true)
                }
                // Move aside only databases being replaced (and their side files) plus replaced `.bak`
                // files, leaving omitted databases untouched.
                val databasesDir = databasesDir(context)
                val replacedPaths = replacements.map { it.second }.toSet()
                val replacingLauncherDb = File(databasesDir, RESTORED_DB_FILE_NAME) in replacedPaths
                val replacingPrefsDb = File(databasesDir, PREFS_DB_FILE_NAME) in replacedPaths
                val currentDbs = databasesDir.listFiles { file ->
                    if (file.name.endsWith(RESTORING_SUFFIX)) return@listFiles false
                    when {
                        file.name.startsWith("launcher") || file.name.startsWith(RESTORED_DB_FILE_NAME) -> replacingLauncherDb

                        file.name == PREFS_DB_FILE_NAME ||
                            SQLITE_SIDE_FILE_SUFFIXES.any { file.name == "$PREFS_DB_FILE_NAME$it" } -> replacingPrefsDb

                        else ->
                            file in replacedPaths ||
                                SQLITE_SIDE_FILE_SUFFIXES.any {
                                    file.name.endsWith(it) &&
                                        File(databasesDir, file.name.removeSuffix(it)) in replacedPaths
                                }
                    }
                }.orEmpty().toList()
                val current = currentDbs +
                    replacements.map { it.second }
                        .filter { it.parentFile != databasesDir }
                        .flatMap { listOf(it, File(it.path + ".bak")) }
                        .filter { it.exists() }
                val swapDir = swapDir(context)
                swapDir.mkdirs()
                File(swapDir, SWAP_REPLACED_FILE_NAME).writeText(replacements.joinToString("\n") { it.second.path })
                current.forEach { file ->
                    val aside = File(swapDir, "${file.parentFile!!.name}/${file.name}")
                    aside.parentFile!!.mkdirs()
                    if (!file.renameTo(aside)) throw IOException("Can't move $file aside")
                }
                File(swapDir, SWAP_MOVED_FILE_NAME).createNewFile()
                replacements.forEach { (copy, destination) ->
                    if (!copy.renameTo(destination)) throw IOException("Can't move $copy into place")
                }
                replacements.clear()
                File(stagingDir, INFO_FILE_NAME).copyTo(pendingFinishFile(context), overwrite = true)
                File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).copyTo(File(swapDir, SWAP_STAGING_ID_FILE_NAME), overwrite = true)
                File(swapDir, SWAP_COMMITTED_FILE_NAME).createNewFile()
                // Retire staging so this archive is not re-applied, but keep swapDir until
                // finishPendingRestore verifies the restored layout.
                retireStaging(stagingDir)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to apply the restored backup", t)
                val rollbackState = runCatching { rollBackSwap(context) }
                    .onFailure { Log.e(TAG, "Couldn't roll back the restore", it) }
                    .getOrDefault(SwapState.PENDING)
                keepStaging = rollbackState == SwapState.PENDING
                showRestoreFailed(context)
            } finally {
                replacements.forEach { (copy, _) -> copy.delete() }
                if (!keepStaging) retireStaging(stagingDir)
            }
        }

        /**
         * Finishes cleanup for a verified swap or rolls back an incomplete/failed one. Returns
         * [SwapState.PENDING] to retry next start, or [SwapState.SETTLED_PREFS_LOADED] when a retry
         * cleared flags via SharedPreferences so any staged restore waits for a fresh process.
         */
        private fun rollBackSwap(context: Context): SwapState {
            val swapDir = swapDir(context)
            if (!swapDir.exists()) return SwapState.SETTLED
            // A verified swap's cleanup cut short after its marker went (or a swap that stopped
            // before recording anything) leaves an empty directory: nothing to roll back, and the
            // finish record, if any, belongs to the installed restore.
            val swapEntries = swapDir.list() ?: run {
                runCatching { File(swapDir, SWAP_RETRY_FILE_NAME).createNewFile() }
                Log.e(TAG, "Couldn't list restore swap, trying again on the next start")
                return SwapState.PENDING
            }
            if (swapEntries.isEmpty()) {
                return if (swapDir.delete()) SwapState.SETTLED else SwapState.PENDING
            }
            val pending = pendingFinishFile(context)
            val started = File(pending.path + STARTED_SUFFIX)
            if (File(swapDir, SWAP_VERIFIED_FILE_NAME).exists()) {
                return if (finishVerifiedSwapCleanup(context, swapDir, started)) {
                    SwapState.SETTLED
                } else {
                    SwapState.PENDING
                }
            }
            val committed = File(swapDir, SWAP_COMMITTED_FILE_NAME)
            if (committed.exists()) {
                if (!retireInstalledStaging(context, swapDir)) return SwapState.PENDING
                if (started.exists()) {
                    val marker = runCatching { started.readText().trim() }.getOrNull()
                    if (marker == FINISH_DONE) {
                        // Verification completed earlier; only cleanup was cut short.
                        val verified = File(swapDir, SWAP_VERIFIED_FILE_NAME)
                        verified.createNewFile()
                        if (!verified.exists()) return SwapState.PENDING
                        return if (finishVerifiedSwapCleanup(context, swapDir, started)) {
                            SwapState.SETTLED
                        } else {
                            SwapState.PENDING
                        }
                    }
                    // The last verification attempt crashed or failed; roll back to the originals
                    // before anything reads settings or databases.
                    if (marker != FINISH_DISCARD_PENDING) {
                        Log.e(TAG, "The last attempt to finish the restore didn't complete; rolling back to the previous layout")
                        showRestoreFailed(context)
                    }
                    if (!discardRestoredLayout(context) || !committed.delete()) {
                        return SwapState.PENDING
                    }
                } else if (pending.exists()) {
                    // Swap committed and waiting for finishPendingRestore to verify it.
                    return SwapState.PENDING
                } else {
                    return if (deleteWithMarkerLast(swapDir, SWAP_COMMITTED_FILE_NAME)) {
                        SwapState.SETTLED
                    } else {
                        SwapState.PENDING
                    }
                }
            }
            // Every file was already back; only the cleanup is left. Copying back again would undo
            // changes made since.
            if (File(swapDir, SWAP_RETURNED_FILE_NAME).exists()) {
                return if (deleteWithMarkerLast(swapDir, SWAP_RETURNED_FILE_NAME)) {
                    SwapState.SETTLED
                } else {
                    SwapState.PENDING
                }
            }
            Log.w(TAG, "Rolling back a restore that didn't complete")
            val destinations = getFiles(context, forRestore = true).values
            destinations.forEach { File(it.path + RESTORING_SUFFIX).delete() }
            val retry = File(swapDir, SWAP_RETRY_FILE_NAME)
            // The finish record of the restore being rolled back must go with it, or the next
            // start would "finish" that restore on the original files.
            if (!clearFinishRecords(context)) {
                runCatching { retry.createNewFile() }
                Log.e(TAG, "Couldn't clear the rolled-back restore's records, trying again on the next start")
                return SwapState.PENDING
            }
            val moved = File(swapDir, SWAP_MOVED_FILE_NAME)
            if (moved.exists()) {
                val replacementsRemoved = File(swapDir, SWAP_REPLACED_FILE_NAME).takeIf { it.exists() }?.readLines().orEmpty()
                    .filter { it.isNotBlank() }
                    .map { File(it) }
                    .all { !it.exists() || it.delete() }
                if (!replacementsRemoved) {
                    runCatching { retry.createNewFile() }
                    Log.e(TAG, "Couldn't remove replaced files during rollback, trying again on the next start")
                    return SwapState.PENDING
                }
                // Must be removed before restoring originals so a retry won't delete them again.
                if (!moved.delete()) {
                    runCatching { retry.createNewFile() }
                    Log.e(TAG, "Couldn't continue the rollback, trying again on the next start")
                    return SwapState.PENDING
                }
            }
            val isRetry = retry.exists()
            val swapStarted = File(swapDir, SWAP_REPLACED_FILE_NAME).takeIf { it.exists() }?.lastModified() ?: swapDir.lastModified()
            val originalDirs = (destinations.mapNotNull { it.parentFile } + databasesDir(context)).associateBy { it.name }
            val placed = mutableListOf<File>()
            var allBack = true
            val movedDirs = swapDir.listFiles { file -> file.isDirectory } ?: run {
                allBack = false
                emptyArray()
            }
            movedDirs.forEach { movedDir ->
                val originalDir = originalDirs[movedDir.name] ?: return@forEach
                val movedFiles = movedDir.listFiles() ?: run {
                    allBack = false
                    return@forEach
                }
                val movedNames = movedFiles.map { it.name }.toSet()
                movedFiles.forEach { aside ->
                    val target = File(originalDir, aside.name)
                    val sidecarsRemoved = if (isRetry) {
                        // Drop SQLite side files created while rollback waited.
                        SQLITE_SIDE_FILE_SUFFIXES.map { File(target.path + it) }
                            .filter { it.name !in movedNames && it.exists() && it.lastModified() >= swapStarted }
                            .all { it.delete() || !it.exists() }
                    } else {
                        true
                    }
                    if (!sidecarsRemoved) {
                        allBack = false
                    } else if (copyIntoPlace(aside, target)) {
                        placed += target
                    } else {
                        allBack = false
                    }
                }
            }
            if (!allBack) {
                // Remove partial copies so the launcher doesn't start on a mix of files.
                placed.forEach { it.deleteRecursively() }
                runCatching { retry.createNewFile() }
                Log.e(TAG, "Couldn't move every file back, trying again on the next start")
                return SwapState.PENDING
            }
            // Clear empty-DB flags written while rollback waited so the original layout isn't reset.
            if (isRetry && !clearEmptyDatabaseFlags(context)) {
                Log.e(TAG, "Couldn't clear empty database flags, trying again on the next start")
                return SwapState.PENDING
            }
            val returned = File(swapDir, SWAP_RETURNED_FILE_NAME)
            returned.createNewFile()
            if (!returned.exists()) return SwapState.PENDING
            if (!deleteWithMarkerLast(swapDir, SWAP_RETURNED_FILE_NAME)) return SwapState.PENDING
            // getSharedPreferences cached the returned prefs in this process. Applying a staged
            // restore now would let finishPendingRestore overwrite its XML from that cache.
            return if (isRetry) SwapState.SETTLED_PREFS_LOADED else SwapState.SETTLED
        }

        private fun retireInstalledStaging(context: Context, swapDir: File): Boolean {
            val stagingIdFile = File(swapDir, SWAP_STAGING_ID_FILE_NAME)
            if (!stagingIdFile.exists()) return true
            val installedId = runCatching { stagingIdFile.readText().trim() }.getOrNull() ?: return false
            val stagingDir = pendingRestoreDir(context)
            return when (val marker = readReadyMarker(stagingDir)) {
                ReadyMarkerState.Absent -> true
                is ReadyMarkerState.Unreadable -> false
                is ReadyMarkerState.Present -> if (marker.id == installedId) retireStaging(stagingDir) else true
            }
        }

        private fun retireStartedMarker(started: File): Boolean {
            if (!started.exists()) return true
            if (started.delete() || !started.exists()) return true
            if (runCatching { started.readText().trim() }.getOrNull() == FINISH_DONE) return true
            return runCatching {
                started.writeText(FINISH_DONE)
                started.readText().trim() == FINISH_DONE
            }.getOrDefault(false)
        }

        private fun finishVerifiedSwapCleanup(context: Context, swapDir: File, started: File): Boolean {
            if (!retireInstalledStaging(context, swapDir)) return false
            if (!retireStartedMarker(started)) return false
            return deleteWithMarkerLast(swapDir, SWAP_VERIFIED_FILE_NAME)
        }

        // Copies source over target through a temporary file next to it, so target is either the old
        // file or the complete copy.
        private fun copyIntoPlace(source: File, target: File): Boolean = try {
            val copy = File(target.path + RESTORING_SUFFIX)
            copy.deleteRecursively()
            source.copyRecursively(copy, overwrite = true)
            if (target.isDirectory) target.deleteRecursively()
            copy.renameTo(target)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't copy $source back", e)
            false
        }

        private fun clearEmptyDatabaseFlags(context: Context): Boolean {
            val prefs = context.getSharedPreferences(LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE)
            val flags = prefs.all.keys.filter { it == EMPTY_DATABASE_FLAG || it.startsWith("$EMPTY_DATABASE_FLAG@") }
            return flags.isEmpty() || prefs.edit().apply { flags.forEach { remove(it) } }.commit()
        }

        // Removes a staged restore, its "ready" marker first so a partly deleted one is never applied.
        private fun retireStaging(stagingDir: File): Boolean {
            val ready = File(stagingDir, PENDING_RESTORE_READY_FILE_NAME)
            if (ready.exists() && !ready.delete()) return false
            stagingDir.deleteRecursively()
            return true
        }

        // Keeps the marker until everything else is deleted so retries still see it.
        private fun deleteWithMarkerLast(dir: File, marker: String): Boolean {
            val othersGone = dir.listFiles { file -> file.name != marker }.orEmpty()
                .map { it.deleteRecursively() }
                .all { it }
            return othersGone && dir.deleteRecursively()
        }

        private fun showRestoreFailed(context: Context) {
            runCatching { Toast.makeText(context, R.string.backup_restore_error, Toast.LENGTH_LONG).show() }
        }

        /**
         * Records the backup's grid and runs [RestoreDbTask.performRestore] after app setup.
         * Defers rollback of retained original files to a fresh process if finishing fails, or
         * drops the restored layout if no swap originals remain.
         */
        fun finishPendingRestore(context: Context) {
            val pending = pendingFinishFile(context)
            val started = File(pending.path + STARTED_SUFFIX)
            val swapDir = swapDir(context)
            if (File(swapDir, SWAP_VERIFIED_FILE_NAME).exists()) {
                finishVerifiedSwapCleanup(context, swapDir, started)
                return
            }
            // Only a committed swap leaves something to finish; while one is still being rolled
            // back, the records belong to that and are cleared by it.
            if (!swapDir.list().isNullOrEmpty() && !File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) return
            if (started.exists()) {
                val marker = runCatching { started.readText().trim() }.getOrNull()
                if (marker == FINISH_DONE) {
                    started.delete()
                    return
                }
                if (marker == FINISH_DISCARD_PENDING) {
                    Log.w(TAG, "Retrying recovery of a failed restored layout")
                } else {
                    Log.e(TAG, "The last attempt to finish the restore didn't complete; recovering previous layout")
                    showRestoreFailed(context)
                }
                // applyPendingRestore already attempted this rollback before settings were loaded.
                // If it could not complete, leave the records intact for the next process.
                if (File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) return
                val recovered = discardRestoredLayout(context)
                if (recovered) {
                    pending.delete()
                    if (started.exists() && !started.delete()) runCatching { started.writeText(FINISH_DONE) }
                } else {
                    runCatching { started.writeText(FINISH_DISCARD_PENDING) }
                }
                return
            }
            if (!pending.exists() || !pending.renameTo(started)) return
            var discardPending = false
            var restartForRollback = false
            try {
                val restoredDb = context.getDatabasePath(RESTORED_DB_FILE_NAME)
                if (!restoredDb.isFile) {
                    if (File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) {
                        throw IllegalStateException("Missing $RESTORED_DB_FILE_NAME for committed restore")
                    }
                    Log.e(TAG, "Skipping restore finish: missing $RESTORED_DB_FILE_NAME")
                    return
                }
                val info = started.inputStream().use { BackupInfo.parseFrom(it) }
                DeviceGridState(info.gridState).writeToPrefs(context, true)
                // performRestore reports most failures by returning false rather than throwing.
                check(RestoreDbTask.performRestore(context, ModelDbController(context))) {
                    "The restored launcher database failed verification"
                }
                if (swapDir.exists()) {
                    val verified = File(swapDir, SWAP_VERIFIED_FILE_NAME)
                    verified.createNewFile()
                    if (verified.exists()) {
                        finishVerifiedSwapCleanup(context, swapDir, started)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to finish restoring the backup; rolling back to previous layout", t)
                discardPending = if (File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) {
                    restartForRollback = true
                    true
                } else {
                    !discardRestoredLayout(context)
                }
                showRestoreFailed(context)
            } finally {
                if (discardPending) {
                    if (started.exists()) runCatching { started.writeText(FINISH_DISCARD_PENDING) }
                } else if (started.exists() && !started.delete()) {
                    runCatching { started.writeText(FINISH_DONE) }
                }
            }
            // Don't replace settings files while this process holds their cached values.
            if (restartForRollback) restartLauncher(context)
        }

        internal fun hasUnresolvedRollback(context: Context): Boolean {
            val swapDir = swapDir(context)
            val unresolvedSwap = !swapDir.list().isNullOrEmpty() &&
                !File(swapDir, SWAP_VERIFIED_FILE_NAME).exists() &&
                !File(swapDir, SWAP_RETURNED_FILE_NAME).exists()
            return unresolvedSwap || hasUnresolvedFinishRecord(context)
        }

        private fun hasUnresolvedFinishRecord(context: Context): Boolean {
            val pending = pendingFinishFile(context)
            if (pending.exists()) return true
            val started = File(pending.path + STARTED_SUFFIX)
            if (!started.exists()) return false
            val marker = runCatching { started.readText().trim() }.getOrNull()
            return marker != FINISH_DONE
        }

        internal fun pendingStagingId(context: Context): String? = when (val state = readReadyMarker(pendingRestoreDir(context))) {
            ReadyMarkerState.Absent -> null

            is ReadyMarkerState.Present -> state.id

            is ReadyMarkerState.Unreadable -> throw IOException(
                "Cannot read pending restore ready marker",
                state.cause,
            )
        }

        internal fun retirePendingRestore(context: Context, supersededStagingId: String?): Boolean {
            // Best-effort cleanup of a harmless completed-finish marker if one remained.
            val started = File(pendingFinishFile(context).path + STARTED_SUFFIX)
            if (started.exists() && runCatching { started.readText().trim() }.getOrNull() == FINISH_DONE) {
                started.delete()
            }
            if (supersededStagingId == null) return true
            val stagingDir = pendingRestoreDir(context)
            // Only retire the exact staging instance that was queued before the superseding import.
            // If a newer Lawnchair restore has since been staged, leave it untouched.
            when (val marker = readReadyMarker(stagingDir)) {
                ReadyMarkerState.Absent -> return true

                is ReadyMarkerState.Present -> {
                    if (marker.id != supersededStagingId) return true
                    if (retireStaging(stagingDir)) {
                        pendingSupersededFile(context).delete()
                        return true
                    }
                }

                is ReadyMarkerState.Unreadable -> Unit
            }
            // If stagedReady couldn't be read or couldn't be retired immediately, record supersession
            // so applyPendingRestore resolves it safely on the next start.
            return runCatching {
                pendingSupersededFile(context).writeText(supersededStagingId)
                true
            }.getOrDefault(false)
        }

        private fun clearFinishRecords(context: Context): Boolean {
            val pending = pendingFinishFile(context)
            val started = File(pending.path + STARTED_SUFFIX)
            listOf(pending, started).forEach { it.delete() }
            return !pending.exists() && !started.exists()
        }

        private fun opensAsLauncherDb(file: File): Boolean = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM ${LauncherSettings.Favorites.TABLE_NAME}", null).use { it.moveToFirst() }
            }
        } catch (e: Exception) {
            false
        }

        private fun discardRestoredLayout(context: Context): Boolean {
            val dbDir = databasesDir(context)
            if (!dbDir.exists()) return true
            val layoutFiles = dbDir.listFiles { file ->
                file.name.startsWith("launcher") || file.name.startsWith(RESTORED_DB_FILE_NAME)
            } ?: return false
            return layoutFiles.map { it.deleteRecursively() || !it.exists() }.all { it }
        }

        private fun pendingFinishFile(context: Context) = File(context.filesDir, PENDING_RESTORE_FINISH_FILE_NAME)

        private fun pendingSupersededFile(context: Context) = File(context.filesDir, PENDING_RESTORE_SUPERSEDED_FILE_NAME)

        private fun swapDir(context: Context) = File(context.filesDir, SWAP_DIR_NAME)

        private fun databasesDir(context: Context) = context.getDatabasePath(LAUNCHER_DB_FILE_NAME).parentFile!!

        private fun pendingRestoreDir(context: Context) = File(context.filesDir, PENDING_RESTORE_DIR_NAME)

        /**
         * Creates a consistent point-in-time snapshot of the Room preferences database using
         * SQLite's `VACUUM INTO`, falling back to a write-locked copy after checkpointing on
         * older SQLite builds.
         */
        private suspend fun snapshotPrefsDb(context: Context): File = withContext(Dispatchers.IO) {
            val appDb = AppDatabase.INSTANCE.get(context)
            val snapshotFile = File(context.cacheDir, "prefs_snapshot_${UUID.randomUUID()}.db")
            snapshotFile.delete()
            try {
                appDb.openHelper.writableDatabase.execSQL(
                    "VACUUM INTO ?",
                    arrayOf(snapshotFile.absolutePath),
                )
                return@withContext snapshotFile
            } catch (e: SQLiteException) {
                snapshotFile.delete()
                Log.w(TAG, "VACUUM INTO unavailable; falling back to locked checkpoint copy", e)
            } catch (t: Throwable) {
                snapshotFile.delete()
                throw t
            }
            check(appDb.checkpointWithRetry()) {
                "Couldn't checkpoint preferences database"
            }
            val db = appDb.openHelper.writableDatabase
            db.beginTransaction()
            try {
                prefsDbFile(context).copyTo(snapshotFile, overwrite = true)
            } catch (t: Throwable) {
                snapshotFile.delete()
                throw t
            } finally {
                db.endTransaction()
            }
            snapshotFile
        }

        @SuppressLint("MissingPermission")
        suspend fun create(context: Context, contents: Int, screenshotBitmap: Bitmap, fileUri: Uri) {
            val includeLayoutAndSettings = contents.hasFlag(INCLUDE_LAYOUT_AND_SETTINGS)
            var prefsDbSnapshot: File? = null
            if (includeLayoutAndSettings) {
                check(!hasUnresolvedRollback(context)) {
                    "Cannot create backup while a previous restore rollback is pending"
                }
                if (prefsDbFile(context).exists()) {
                    prefsDbSnapshot = snapshotPrefsDb(context)
                }
            }
            try {
                val idp = LauncherAppState.getIDP(context)
                val createdAt = Timestamp.newBuilder()
                    .setSeconds(System.currentTimeMillis() / 1000)
                val colorHints = WallpaperManagerCompat.INSTANCE.get(context).wallpaperColors?.colorHints ?: 0
                val wallpaperSupportsDarkText = (colorHints and WallpaperColorsCompat.HINT_SUPPORTS_DARK_TEXT) != 0
                val info = BackupInfo.newBuilder()
                    .setLawnchairVersion(BuildConfig.VERSION_CODE)
                    .setBackupVersion(BACKUP_VERSION)
                    .setCreatedAt(createdAt)
                    .setContents(contents)
                    .setGridState(DeviceGridState(idp).toProtoMessage())
                    .setPreviewWidth(screenshotBitmap.width)
                    .setPreviewHeight(screenshotBitmap.height)
                    .setPreviewDarkText(wallpaperSupportsDarkText)
                    .build()

                val pfd = context.contentResolver.openFileDescriptor(fileUri, "w")!!
                withContext(Dispatchers.IO) {
                    pfd.use {
                        ZipOutputStream(FileOutputStream(pfd.fileDescriptor).buffered()).use { out ->
                            out.putNextEntry(ZipEntry(INFO_FILE_NAME))
                            info.writeTo(out)

                            if (contents.hasFlag(INCLUDE_WALLPAPER)) {
                                val wallpaperManager = WallpaperManager.getInstance(context)
                                val wallpaperBitmap = wallpaperManager.drawable?.toBitmap()
                                if (wallpaperBitmap != null) {
                                    out.putNextEntry(ZipEntry(WALLPAPER_FILE_NAME))
                                    wallpaperBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                }
                            }
                            if (includeLayoutAndSettings) {
                                out.putNextEntry(ZipEntry(SCREENSHOT_FILE_NAME))
                                screenshotBitmap.compress(Bitmap.CompressFormat.PNG, 85, out)

                                getFiles(context, forRestore = false).entries.forEach { (name, file) ->
                                    val source = if (name == PREFS_DB_FILE_NAME && prefsDbSnapshot != null) {
                                        prefsDbSnapshot
                                    } else {
                                        file
                                    }
                                    if (!source.exists()) return@forEach
                                    out.putNextEntry(ZipEntry(name))
                                    source.inputStream().use { input -> input.copyTo(out) }
                                }
                            }
                        }
                    }
                }
            } finally {
                prefsDbSnapshot?.delete()
            }
        }

        private fun launcherDbFile(context: Context, forRestore: Boolean): File {
            val dbName = if (forRestore) RESTORED_DB_FILE_NAME else LauncherAppState.getIDP(context).dbFile
            return context.getDatabasePath(dbName)
        }

        private fun prefsFile(context: Context): File {
            val dir = context.cacheDir.parent
            return File(dir, "shared_prefs/$PREFS_FILE_NAME")
        }

        private fun prefsDbFile(context: Context): File {
            return context.getDatabasePath(PREFS_DB_FILE_NAME)
        }

        private fun prefsDataStoreFile(context: Context): File {
            return File(context.filesDir, "datastore/${PREFS_DATASTORE_FILE_NAME}")
        }
    }
}
