package app.lawnchair.backup

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.Xml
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
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer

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
     * Restores the selected contents; the caller then restarts the app.
     *
     * The layout and settings are only staged here. [applyPendingRestore] moves them into place
     * when the app next starts, before anything has read them, like Launcher3's own restore: this
     * process holds them in memory (SharedPreferences, DataStore, open databases) and would write
     * that state back over files restored underneath it, losing e.g. the backup's grid size.
     */
    suspend fun restore(selectedContents: Int) {
        val handlers = mutableMapOf<String, suspend (InputStream) -> Unit>()
        val contents = selectedContents and info.contents
        val stageLayout = contents.hasFlag(INCLUDE_LAYOUT_AND_SETTINGS)
        val stagingDir = pendingRestoreDir(context)
        if (stageLayout) {
            withContext(Dispatchers.IO) {
                stagingDir.deleteRecursively()
                stagingDir.mkdirs()
            }
            getFiles(context, forRestore = true).keys.forEach { name ->
                handlers[name] = { input ->
                    File(stagingDir, name).outputStream().use { out -> input.copyTo(out) }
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
        if (stageLayout) {
            withContext(Dispatchers.IO) {
                File(stagingDir, INFO_FILE_NAME).outputStream().use { info.writeTo(it) }
                // Written last, so only a completely staged restore is ever applied.
                // The marker holds an ID for this restore, see rollBackSwap.
                File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).writeText(UUID.randomUUID().toString())
            }
        }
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
        private const val RESTORING_SUFFIX = ".restoring"
        private const val STARTED_SUFFIX = ".started"
        private const val FINISH_DONE = "done"
        private const val SWAP_DIR_NAME = "restore_swap"
        private const val SWAP_MOVED_FILE_NAME = "moved"
        private const val SWAP_COMMITTED_FILE_NAME = "committed"
        private const val SWAP_REPLACED_FILE_NAME = "replaced"
        private const val SWAP_STAGING_ID_FILE_NAME = "staging_id"
        private const val SWAP_RETRY_FILE_NAME = "retry"
        private const val SWAP_FAILED_FILE_NAME = "failed"
        private const val SWAP_VERIFIED_FILE_NAME = "verified"
        private const val SWAP_RETURNED_FILE_NAME = "returned"
        private val SQLITE_SIDE_FILE_SUFFIXES = listOf("-journal", "-wal", "-shm")

        // ModelDbController's record that it created an empty launcher database.
        private const val EMPTY_DATABASE_FLAG = "EMPTY_DATABASE_CREATED"
        private const val WORKSPACE_COLUMNS_PREF = "pref_workspaceColumns"
        private const val WORKSPACE_ROWS_PREF = "pref_workspaceRows"
        private const val HOTSEAT_COLUMNS_PREF = "pref_hotseatColumns"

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

        /**
         * Moves a restore staged by [restore] into place. Call it when the app starts, before
         * anything reads the launcher's settings or databases, then call [finishPendingRestore]
         * once the app is set up.
         *
         * It's all or nothing. Nothing is replaced unless the staged layout database opens and
         * every staged file was first copied next to its destination. The current files are then
         * moved aside and the copies renamed into place. The moved files are kept until
         * [finishPendingRestore] has verified the restored layout, so a restore that fails there
         * puts them back. A failure puts the current files back; so does the next start after a
         * process that ended part way (see [rollBackSwap]), which then applies the staged files
         * again.
         */
        fun applyPendingRestore(context: Context) {
            // Leave a staged restore for later while files from an earlier swap aren't all back.
            val swapSettled = try {
                rollBackSwap(context)
            } catch (t: Throwable) {
                Log.e(TAG, "Couldn't settle an earlier restore; trying again on the next start", t)
                false
            }
            if (!swapSettled) return
            val stagingDir = pendingRestoreDir(context)
            if (!stagingDir.exists()) return
            val replacements = mutableListOf<Pair<File, File>>()
            try {
                // Without the marker, the restore was interrupted while staging.
                if (!File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).exists()) return
                // This restore replaces whatever an earlier one installed, so that one's finishing
                // records must go first; otherwise they'd act on this one. Wait if they can't.
                if (!clearFinishRecords(context)) {
                    Log.e(TAG, "Couldn't clear an earlier restore's records; trying again on the next start")
                    return
                }
                val stagedLauncherDb = File(stagingDir, LAUNCHER_DB_FILE_NAME)
                if (stagedLauncherDb.exists() && !opensAsLauncherDb(stagedLauncherDb)) {
                    Log.e(TAG, "Not restoring the backup: its launcher database can't be read")
                    showRestoreFailed(context)
                    return
                }
                val infoFile = File(stagingDir, INFO_FILE_NAME)
                val gridPrefs = gridPreferences(infoFile)
                getFiles(context, forRestore = true).forEach { (name, destination) ->
                    val staged = File(stagingDir, name)
                    val updateGrid = name == PREFS_FILE_NAME && gridPrefs.isNotEmpty()
                    if (!staged.exists() && !updateGrid) return@forEach
                    destination.parentFile?.mkdirs()
                    val copy = File(destination.path + RESTORING_SUFFIX)
                    replacements += copy to destination
                    if (updateGrid) {
                        // With no preferences in the archive, retain the current settings.
                        val source = staged.takeIf { it.exists() } ?: readablePrefsFile(destination)
                        rewritePreferences(source, copy, { it in gridPrefs.keys }) {
                            gridPrefs.forEach { (key, value) ->
                                startTag(null, "int")
                                attribute(null, "name", key)
                                attribute(null, "value", value.toString())
                                endTag(null, "int")
                            }
                        }
                    } else {
                        staged.copyTo(copy, overwrite = true)
                    }
                }
                // Move the current files aside: every database, as the restore has always started
                // from clean databases (this also drops stale -wal/-shm/-journal files that SQLite
                // would otherwise apply to the restored ones), and the other files being replaced,
                // with the backup file SharedPreferences would otherwise restore over the new one.
                val databasesDir = databasesDir(context)
                val current = databasesDir.listFiles { file -> !file.name.endsWith(RESTORING_SUFFIX) }.orEmpty().toList() +
                    replacements.map { it.second }
                        .filter { it.parentFile != databasesDir }
                        .flatMap { listOf(it, File(it.path + ".bak")) }
                        .filter { it.exists() }
                val swapDir = swapDir(context)
                swapDir.mkdirs()
                // Record what's being replaced first, so a rollback removes exactly those files.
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
                infoFile.copyTo(pendingFinishFile(context), overwrite = true)
                // Which restore this swap installed, so it's never applied again (see rollBackSwap).
                File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).copyTo(File(swapDir, SWAP_STAGING_ID_FILE_NAME), overwrite = true)
                File(swapDir, SWAP_COMMITTED_FILE_NAME).createNewFile()
                // Retire this restore, so it can't be applied a second time; if that fails, the
                // next start does it (see rollBackSwap). The moved files stay until
                // finishPendingRestore has verified the restored layout.
                retireStaging(stagingDir)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to apply the restored backup", t)
                runCatching { rollBackSwap(context) }.onFailure { Log.e(TAG, "Couldn't roll back the restore", it) }
                showRestoreFailed(context)
            } finally {
                replacements.forEach { (copy, _) -> copy.delete() }
                // Without its marker, a staging directory that's only partly deleted is never applied.
                File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).delete()
                stagingDir.deleteRecursively()
            }
        }

        /**
         * Settles a swap that [applyPendingRestore] didn't get to the end of. Once it was committed,
         * only the moved-aside files are left to delete, once [finishPendingRestore] has verified
         * the restored layout; until then they're kept. Otherwise (also after a failed
         * verification) the files the swap put in place are removed and the moved files go back
         * where they were. Returns false, keeping what isn't back yet for the next start, if a file
         * can't be moved back or the restored layout isn't verified yet. Safe to run again if it's
         * cut short itself.
         */
        private fun rollBackSwap(context: Context): Boolean {
            val swapDir = swapDir(context)
            if (!swapDir.exists()) return true
            // A committed swap's cleanup cut short after its marker went (or a swap that stopped
            // before recording anything) leaves an empty directory: nothing to roll back, and the
            // finish record, if any, belongs to the installed restore.
            if (swapDir.list().isNullOrEmpty()) return swapDir.delete()
            if (File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) {
                // The restore this swap installed is done: retire it if it's still staged (the
                // process ended before its staging was deleted), even if the old files can't be
                // deleted yet, so it can't be applied a second time.
                // Its ID is only deleted once that's done, so a staged restore without a match is a
                // different one, which waits for the cleanup.
                if (!retireInstalledStaging(context)) return false
                // Until the restored layout is verified, the moved files are what a failed
                // verification puts back: keep them, and let a newly staged restore wait.
                if (awaitingVerification(context)) return false
                // Verified, but its finish record may still be there: clear it first, so the
                // `verified` marker only goes once nothing can take this for an unfinished attempt.
                if (File(swapDir, SWAP_VERIFIED_FILE_NAME).exists() && !clearFinishedRecord(context)) return false
                // Until it's gone, a new swap can't use the directory; try again on the next start.
                return deleteWithMarkerLast(swapDir, SWAP_COMMITTED_FILE_NAME)
            }
            // Every file was already back; only the cleanup is left. Copying back again would undo
            // changes made since.
            if (File(swapDir, SWAP_RETURNED_FILE_NAME).exists()) {
                return deleteWithMarkerLast(swapDir, SWAP_RETURNED_FILE_NAME)
            }
            Log.w(TAG, "Rolling back a restore that didn't complete")
            // A restore that failed verification must not be applied again after the rollback:
            // retire its staging if it's still there (see SWAP_STAGING_ID_FILE_NAME), or wait.
            val failedRestore = File(swapDir, SWAP_FAILED_FILE_NAME).exists()
            if (failedRestore && !retireInstalledStaging(context)) {
                Log.e(TAG, "Couldn't retire the failed restore; trying again on the next start")
                return false
            }
            val destinations = getFiles(context, forRestore = true).values
            destinations.forEach { File(it.path + RESTORING_SUFFIX).delete() }
            // The finish record of the restore being rolled back must go with it, or the next
            // start would "finish" that restore on the original files.
            if (!clearFinishRecords(context)) {
                Log.e(TAG, "Couldn't clear the rolled-back restore's records; trying again on the next start")
                return false
            }
            val moved = File(swapDir, SWAP_MOVED_FILE_NAME)
            if (moved.exists()) {
                // Every file being replaced had been moved aside, so these can only be restored ones.
                File(swapDir, SWAP_REPLACED_FILE_NAME).takeIf { it.exists() }?.readLines().orEmpty()
                    .filter { it.isNotBlank() }
                    .forEach { File(it).delete() }
                // With the marker still there, the next attempt would delete these paths again,
                // after the moved files went back to them.
                if (!moved.delete()) {
                    Log.e(TAG, "Couldn't continue the rollback; trying again on the next start")
                    return false
                }
            }
            // A failed restore ran on its files, and the launcher may have renamed the restored
            // database to the live one's name: every database file that isn't one of the moved
            // originals is the restore's (or a later start's), on every attempt.
            if (failedRestore) {
                val databasesDir = databasesDir(context)
                val originalNames = File(swapDir, databasesDir.name).list().orEmpty().toSet()
                val rejected = databasesDir.listFiles { file -> file.name !in originalNames }.orEmpty()
                if (!rejected.map { it.deleteRecursively() }.all { it }) {
                    // Left there, the launcher could adopt or open one of them over the originals.
                    Log.e(TAG, "Couldn't remove the failed restore's databases; trying again on the next start")
                    return false
                }
                // SharedPreferences loads a leftover `.bak` instead of its file, and a write cut short
                // while the failed restore ran (e.g. by the restart) leaves one with the rejected
                // settings. An original `.bak`, if there was one, is copied back below.
                val replacedBackups = File(swapDir, SWAP_REPLACED_FILE_NAME).takeIf { it.exists() }?.readLines().orEmpty()
                    .filter { it.isNotBlank() }
                    .map { File("$it.bak") }
                if (!replacedBackups.all { !it.exists() || it.delete() }) {
                    Log.e(TAG, "Couldn't remove the failed restore's settings backup; trying again on the next start")
                    return false
                }
            }
            val retry = File(swapDir, SWAP_RETRY_FILE_NAME)
            // A restore that failed verification ran on its files for a while, like a start that ran
            // while a rollback waited (see finishPendingRestore).
            val isRetry = retry.exists() || failedRestore
            // When the swap began; anything SQLite wrote after that isn't the original's.
            val swapStarted = File(swapDir, SWAP_REPLACED_FILE_NAME).takeIf { it.exists() }?.lastModified() ?: swapDir.lastModified()
            val originalDirs = (destinations.mapNotNull { it.parentFile } + databasesDir(context)).associateBy { it.name }
            val placed = mutableListOf<File>()
            var allBack = true
            swapDir.listFiles { file -> file.isDirectory }.orEmpty().forEach { movedDir ->
                val originalDir = originalDirs[movedDir.name] ?: return@forEach
                val movedNames = movedDir.list().orEmpty().toSet()
                movedDir.listFiles().orEmpty().forEach { aside ->
                    val target = File(originalDir, aside.name)
                    if (isRetry) {
                        // A start that ran while this waited may have made new SQLite files for this
                        // database, which SQLite would otherwise apply to the original.
                        SQLITE_SIDE_FILE_SUFFIXES.map { File(target.path + it) }
                            .filter { it.name !in movedNames && it.exists() && it.lastModified() >= swapStarted }
                            .forEach { it.delete() }
                    }
                    // Copied, not moved: the saved original stays untouched until every file is back.
                    if (copyIntoPlace(aside, target)) placed += target else allBack = false
                }
            }
            if (!allBack) {
                // Don't start on a mix of returned and missing files: remove the copies that did go
                // back. The originals are all still saved for the next attempt.
                placed.forEach { it.deleteRecursively() }
                retry.createNewFile()
                Log.e(TAG, "Couldn't move every file back; trying again on the next start")
                return false
            }
            // A start that ran while this waited and found no launcher database made an empty one
            // and recorded that, which would reset the original layout when it's loaded.
            if (isRetry) clearEmptyDatabaseFlags(context)
            val returned = File(swapDir, SWAP_RETURNED_FILE_NAME)
            returned.createNewFile()
            if (!returned.exists()) return false
            if (failedRestore) showRestoreFailed(context)
            return deleteWithMarkerLast(swapDir, SWAP_RETURNED_FILE_NAME)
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

        private fun clearEmptyDatabaseFlags(context: Context) {
            val source = readablePrefsFile(prefsFile(context)) ?: return
            val copy = File(source.path + RESTORING_SUFFIX)
            try {
                rewritePreferences(source, copy, { it == EMPTY_DATABASE_FLAG || it.startsWith("$EMPTY_DATABASE_FLAG@") })
                if (!copy.renameTo(source)) throw IOException("Can't replace $source")
            } finally {
                copy.delete()
            }
        }

        private fun readablePrefsFile(file: File): File? = File(file.path + ".bak").takeIf { it.exists() } ?: file.takeIf { it.exists() }

        // Removes a staged restore, its "ready" marker first so a partly deleted one is never applied.
        private fun retireStaging(stagingDir: File): Boolean {
            val ready = File(stagingDir, PENDING_RESTORE_READY_FILE_NAME)
            if (ready.exists() && !ready.delete()) return false
            stagingDir.deleteRecursively()
            return true
        }

        /**
         * Deletes a directory with its marker file last, and only once everything else in it is
         * gone, so a deletion that fails or is cut short still has the marker. Returns whether the
         * directory is gone.
         */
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
         * Completes a restore applied by [applyPendingRestore], once the app is set up: records
         * the backup's grid so it isn't migrated, and prepares the restored launcher database.
         * Runs again on the next start if the process ended before it was done. Once the restored
         * layout is verified, the files the restore replaced are deleted. If it fails, or the
         * previous attempt never finished, the previous layout and settings are put back (see
         * [failRestore]) instead of failing on every start.
         */
        fun finishPendingRestore(context: Context) {
            val pending = pendingFinishFile(context)
            val started = File(pending.path + STARTED_SUFFIX)
            // Only a committed swap leaves something to finish; while one is still being rolled
            // back, the records belong to that and are cleared by it.
            val swapDir = swapDir(context)
            if (!swapDir.list().isNullOrEmpty() && !File(swapDir, SWAP_COMMITTED_FILE_NAME).exists()) return
            if (started.exists()) {
                if (runCatching { started.readText().trim() }.getOrNull() == FINISH_DONE ||
                    File(swapDir, SWAP_VERIFIED_FILE_NAME).exists()
                ) {
                    // Finished before; only the marker couldn't be deleted then.
                    if (clearFinishedRecord(context) && retireInstalledStaging(context)) {
                        deleteWithMarkerLast(swapDir, SWAP_COMMITTED_FILE_NAME)
                    }
                    return
                }
                Log.e(TAG, "The last attempt to finish the restore didn't complete; putting the previous layout back")
                failRestore(context)
                return
            }
            if (!pending.exists() || !pending.renameTo(started)) return
            val verified = try {
                val info = started.inputStream().use { BackupInfo.parseFrom(it) }
                DeviceGridState(info.gridState).writeToPrefs(context, true)
                // performRestore reports most failures by returning false rather than throwing.
                check(RestoreDbTask.performRestore(context, ModelDbController(context))) {
                    "The restored launcher database failed verification"
                }
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to finish restoring the backup; putting the previous layout back", t)
                false
            }
            if (!verified) {
                failRestore(context)
                return
            }
            // Done. Recorded in the swap first, so a start that finds the finish record still there
            // (it couldn't be deleted or marked done) doesn't take this for an unfinished attempt.
            // The files the restore replaced (and with them that marker) only go once the finish
            // record is cleared; otherwise the next start clears it and then deletes them.
            runCatching { File(swapDir, SWAP_VERIFIED_FILE_NAME).createNewFile() }
            // The swap also holds the installed restore's ID, which keeps it from being applied
            // again while its staging is still there.
            if (clearFinishedRecord(context) && retireInstalledStaging(context)) {
                deleteWithMarkerLast(swapDir, SWAP_COMMITTED_FILE_NAME)
            }
        }

        /**
         * Retires the staged restore this swap installed, if it's still staged (its `ready` marker
         * matches the swap's [SWAP_STAGING_ID_FILE_NAME]); returns false if it's there and can't be.
         * A staged restore without a match is a different one, which waits for the swap to go.
         */
        private fun retireInstalledStaging(context: Context): Boolean {
            val idFile = File(swapDir(context), SWAP_STAGING_ID_FILE_NAME)
            if (!idFile.exists()) return true
            // A marker that can't be read can't be matched either: leave the cleanup for later.
            val installedId = runCatching { idFile.readText() }.getOrNull() ?: return false
            val stagingDir = pendingRestoreDir(context)
            val stagedReady = File(stagingDir, PENDING_RESTORE_READY_FILE_NAME)
            if (!stagedReady.isFile) return true
            val stagedId = runCatching { stagedReady.readText() }.getOrNull() ?: return false
            return stagedId != installedId || retireStaging(stagingDir)
        }

        // Removes a finished restore's record, or marks it done; returns whether it no longer counts
        // as an unfinished attempt.
        private fun clearFinishedRecord(context: Context): Boolean {
            val started = File(pendingFinishFile(context).path + STARTED_SUFFIX)
            if (started.delete() || !started.exists()) return true
            runCatching { started.writeText(FINISH_DONE) }
            return runCatching { started.readText().trim() }.getOrNull() == FINISH_DONE
        }

        // A committed swap's restore hasn't passed finishPendingRestore yet.
        private fun awaitingVerification(context: Context): Boolean {
            if (File(swapDir(context), SWAP_VERIFIED_FILE_NAME).exists()) return false
            val pending = pendingFinishFile(context)
            val started = File(pending.path + STARTED_SUFFIX)
            if (pending.exists()) return true
            return started.exists() && runCatching { started.readText().trim() }.getOrNull() != FINISH_DONE
        }

        /**
         * Undoes a restore whose layout failed verification. While the swap still holds the files
         * it replaced, it's marked failed and the app restarts, and on that start [rollBackSwap]
         * puts the previous layout and settings back. If the swap can't be marked, its files and the
         * finishing records stay, so the next start tries again; until then the launcher runs on its
         * default layout. Without saved files (a restore applied before they were kept) only the
         * restored layout is dropped, so the launcher starts from its default layout.
         */
        private fun failRestore(context: Context) {
            val swapDir = swapDir(context)
            val committed = File(swapDir, SWAP_COMMITTED_FILE_NAME)
            val failed = File(swapDir, SWAP_FAILED_FILE_NAME)
            if (committed.exists() && File(swapDir, SWAP_MOVED_FILE_NAME).exists()) {
                // Without the committed marker, the next start rolls the swap back. This runs while the
                // app starts, so a file error here must not escape.
                val marked = runCatching { failed.exists() || failed.createNewFile() }.getOrDefault(false)
                if (marked && committed.delete()) {
                    // If the restart can't be started, the next start of the app rolls back anyway.
                    runCatching { restartLauncher(context) }.onFailure { Log.e(TAG, "Couldn't restart for the rollback", it) }
                    return
                }
                Log.e(TAG, "Couldn't mark the failed restore for rollback; trying again on the next start")
                discardRestoredLayout(context)
                showRestoreFailed(context)
                return
            }
            discardRestoredLayout(context)
            showRestoreFailed(context)
            val started = File(pendingFinishFile(context).path + STARTED_SUFFIX)
            if (!clearFinishRecords(context)) runCatching { started.writeText(FINISH_DONE) }
        }

        // Deletes the finishing records; returns whether none is left.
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

        // Without a launcher database, the launcher creates one with its default layout.
        private fun discardRestoredLayout(context: Context) {
            context.getDatabasePath(LAUNCHER_DB_FILE_NAME).parentFile
                ?.listFiles { file -> file.name.startsWith("launcher") || file.name.startsWith(RESTORED_DB_FILE_NAME) }
                ?.forEach { it.delete() }
        }

        private fun pendingFinishFile(context: Context) = File(context.filesDir, PENDING_RESTORE_FINISH_FILE_NAME)

        /**
         * IMPORTANT!!!
         *
         * Apply this instead of relying on Lawnchair pref value.
         *
         * Backups may have the grid only in info.pb, without the corresponding Lawnchair pref
         * values in the preferences file. This keep the visible grid in sync with the dimensions
         * that will be used to restore the launcher database.
         *
         * This can happen when we are trying to restore a backup of older Lawnchair version whose
         * default value of the grid spec differs from current version of Lawnchair so the pref
         * value will not be produced inside preferences file as it assumed the default value hasn't
         * changed.
         */
        private fun gridPreferences(infoFile: File): Map<String, Int> {
            val info = infoFile.inputStream().use { BackupInfo.parseFrom(it) }
            val dimensions = info.gridState.gridSize.split(',')
            val columns = dimensions.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 } ?: return emptyMap()
            val rows = dimensions.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 } ?: return emptyMap()
            return buildMap {
                put(WORKSPACE_COLUMNS_PREF, columns)
                put(WORKSPACE_ROWS_PREF, rows)
                info.gridState.hotseatCount.takeIf { it > 0 }?.let { put(HOTSEAT_COLUMNS_PREF, it) }
            }
        }

        // Edit the on-disk copy without populating Android's live SharedPreferences cache.
        private fun rewritePreferences(
            source: File?,
            destination: File,
            removeKey: (String) -> Boolean,
            append: XmlSerializer.() -> Unit = {},
        ) {
            destination.outputStream().use { output ->
                val writer = Xml.newSerializer()
                writer.setOutput(output, Charsets.UTF_8.name())
                writer.startDocument(Charsets.UTF_8.name(), true)
                writer.startTag(null, "map")
                source?.inputStream()?.use { input ->
                    val reader = Xml.newPullParser()
                    reader.setInput(input, null)
                    reader.nextTag()
                    reader.require(XmlPullParser.START_TAG, null, "map")
                    while (reader.next() != XmlPullParser.END_DOCUMENT) {
                        if (reader.eventType == XmlPullParser.END_TAG && reader.depth == 1) break
                        when (reader.eventType) {
                            XmlPullParser.START_TAG -> {
                                val key = reader.getAttributeValue(null, "name")
                                if (reader.depth == 2 && key != null && removeKey(key)) {
                                    while (reader.next() != XmlPullParser.END_DOCUMENT &&
                                        (reader.eventType != XmlPullParser.END_TAG || reader.depth != 2)
                                    ) {
                                        // Skip the entire old value, including any nested entries.
                                    }
                                } else {
                                    writer.startTag(null, reader.name)
                                    for (index in 0 until reader.attributeCount) {
                                        writer.attribute(null, reader.getAttributeName(index), reader.getAttributeValue(index))
                                    }
                                }
                            }

                            XmlPullParser.END_TAG -> writer.endTag(null, reader.name)

                            XmlPullParser.TEXT -> writer.text(reader.text)
                        }
                    }
                    reader.require(XmlPullParser.END_TAG, null, "map")
                    if (reader.next() != XmlPullParser.END_DOCUMENT) throw IOException("Invalid preferences XML")
                }
                writer.append()
                writer.endTag(null, "map")
                writer.endDocument()
            }
        }

        private fun swapDir(context: Context) = File(context.filesDir, SWAP_DIR_NAME)

        private fun databasesDir(context: Context) = context.getDatabasePath(LAUNCHER_DB_FILE_NAME).parentFile!!

        private fun pendingRestoreDir(context: Context) = File(context.filesDir, PENDING_RESTORE_DIR_NAME)

        @SuppressLint("MissingPermission")
        suspend fun create(context: Context, contents: Int, screenshotBitmap: Bitmap, fileUri: Uri) {
            // Room keeps recent changes (e.g. app drawer folders, icon overrides) in its
            // write-ahead log until a checkpoint; write them into the database file it backs up.
            AppDatabase.INSTANCE.get(context).checkpoint()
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
                        if (contents.hasFlag(INCLUDE_LAYOUT_AND_SETTINGS)) {
                            out.putNextEntry(ZipEntry(SCREENSHOT_FILE_NAME))
                            screenshotBitmap.compress(Bitmap.CompressFormat.PNG, 85, out)
                        }

                        getFiles(context, forRestore = false).entries.forEach {
                            if (!it.value.exists()) return@forEach
                            out.putNextEntry(ZipEntry(it.key))
                            it.value.inputStream().use { input -> input.copyTo(out) }
                        }
                    }
                }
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
