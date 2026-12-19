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
     * Extracts and validates into a temporary directory before promoting to [pendingRestoreDir]
     * so a failed extraction or invalid archive never touches live files.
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
                    if (stagedLauncherDb.exists() && !opensAsLauncherDb(stagedLauncherDb)) {
                        throw IllegalStateException("Backup launcher database can't be read")
                    }
                    File(tempStagingDir, INFO_FILE_NAME).outputStream().use { info.writeTo(it) }
                    // Written last so only a completely validated restore is ever applied.
                    File(tempStagingDir, PENDING_RESTORE_READY_FILE_NAME).createNewFile()

                    stagingDir.deleteRecursively()
                    check(tempStagingDir.renameTo(stagingDir)) {
                        "Couldn't promote staged restore into place"
                    }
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
        private val SQLITE_SIDE_FILE_SUFFIXES = listOf("-journal", "-wal", "-shm")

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
         * Moves a restore staged by [restore] into place before `super.onCreate()` loads settings
         * or databases, and persists [BackupInfo] for [finishPendingRestore] to complete after app
         * setup (or on the next start if the process stops in between).
         */
        fun applyPendingRestore(context: Context) {
            val stagingDir = pendingRestoreDir(context)
            if (!stagingDir.exists()) return

            val replacements = mutableListOf<Pair<File, File>>()
            try {
                if (!File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).exists()) {
                    return
                }
                val stagedLauncherDb = File(stagingDir, LAUNCHER_DB_FILE_NAME)
                if (stagedLauncherDb.exists() && !opensAsLauncherDb(stagedLauncherDb)) {
                    Log.e(TAG, "Not restoring the backup: its launcher database can't be read")
                    showRestoreFailed(context)
                    return
                }

                // Validate BackupInfo before touching live files.
                val infoFile = File(stagingDir, INFO_FILE_NAME)
                infoFile.inputStream().use { BackupInfo.parseFrom(it) }

                // Copy every staged file next to its destination before touching live files.
                getFiles(context, forRestore = true).forEach { (name, destination) ->
                    val staged = File(stagingDir, name)
                    if (!staged.exists()) return@forEach
                    destination.parentFile?.mkdirs()
                    val copy = File(destination.path + RESTORING_SUFFIX)
                    replacements += copy to destination
                    staged.copyTo(copy, overwrite = true)
                }

                // Drop only the databases being replaced (and their stale SQLite sidecars),
                // preserving live databases omitted from the archive.
                val databasesDir = databasesDir(context)
                val replacedPaths = replacements.map { it.second }.toSet()
                val replacingLauncherDb = File(databasesDir, RESTORED_DB_FILE_NAME) in replacedPaths
                val replacingPrefsDb = File(databasesDir, PREFS_DB_FILE_NAME) in replacedPaths
                databasesDir.listFiles { file ->
                    if (file.name.endsWith(RESTORING_SUFFIX)) return@listFiles false
                    when {
                        file.name.startsWith("launcher") || file.name.startsWith(RESTORED_DB_FILE_NAME) ->
                            replacingLauncherDb

                        file.name == PREFS_DB_FILE_NAME ||
                            SQLITE_SIDE_FILE_SUFFIXES.any { file.name == "$PREFS_DB_FILE_NAME$it" } ->
                            replacingPrefsDb

                        else -> false
                    }
                }?.forEach { it.deleteRecursively() }

                replacements.forEach { (copy, destination) ->
                    // SharedPreferences would restore a leftover .bak file over the new XML.
                    File(destination.path + ".bak").delete()
                    if (!copy.renameTo(destination)) {
                        throw IOException("Can't move $copy into place")
                    }
                }
                replacements.clear()

                // Persist BackupInfo so finishPendingRestore survives a restart before it runs.
                val finishFile = pendingFinishFile(context)
                finishFile.delete()
                if (!infoFile.renameTo(finishFile)) {
                    infoFile.copyTo(finishFile, overwrite = true)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to apply the restored backup", t)
                showRestoreFailed(context)
            } finally {
                replacements.forEach { (copy, _) -> copy.delete() }
                File(stagingDir, PENDING_RESTORE_READY_FILE_NAME).delete()
                stagingDir.deleteRecursively()
            }
        }

        /**
         * Completes a restore applied by [applyPendingRestore] after app setup: records the
         * backup's grid and verifies/migrates the restored launcher database. Drops the restored
         * layout on failure so the launcher falls back to its default layout instead of crashing.
         */
        fun finishPendingRestore(context: Context) {
            val pending = pendingFinishFile(context)
            if (!pending.exists()) return
            try {
                val info = pending.inputStream().use { BackupInfo.parseFrom(it) }
                DeviceGridState(info.gridState).writeToPrefs(context, true)
                if (context.getDatabasePath(RESTORED_DB_FILE_NAME).isFile) {
                    // performRestore reports most failures by returning false rather than throwing.
                    check(RestoreDbTask.performRestore(context, ModelDbController(context))) {
                        "The restored launcher database failed verification"
                    }
                }
                showRestoreSuccess(context)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to finish restoring the backup; dropping the restored layout", t)
                discardRestoredLayout(context)
                showRestoreFailed(context)
            } finally {
                pending.delete()
            }
        }

        /**
         * Clears any staged or pending-finish Lawnchair restore (e.g. when a Nova backup import
         * supersedes it).
         */
        internal fun clearPendingRestore(context: Context) {
            val finishFile = pendingFinishFile(context)
            check(!finishFile.exists() || finishFile.delete()) {
                "Couldn't clear pending restore finish record"
            }
            val stagingDir = pendingRestoreDir(context)
            val readyFile = File(stagingDir, PENDING_RESTORE_READY_FILE_NAME)
            check(!readyFile.exists() || readyFile.delete()) {
                "Couldn't clear pending restore ready marker"
            }
            stagingDir.deleteRecursively()
        }

        private fun opensAsLauncherDb(file: File): Boolean = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery(
                    "SELECT COUNT(*) FROM ${LauncherSettings.Favorites.TABLE_NAME}",
                    null,
                ).use { it.moveToFirst() }
            }
        } catch (e: Exception) {
            false
        }

        // Without a launcher database, the launcher creates one with its default layout.
        private fun discardRestoredLayout(context: Context) {
            databasesDir(context)
                .listFiles { file ->
                    file.name.startsWith("launcher") || file.name.startsWith(RESTORED_DB_FILE_NAME)
                }
                ?.forEach { it.deleteRecursively() }
        }

        private fun showRestoreSuccess(context: Context) {
            runCatching {
                Toast.makeText(context, R.string.backup_restore_success, Toast.LENGTH_SHORT).show()
            }
        }

        private fun showRestoreFailed(context: Context) {
            runCatching {
                Toast.makeText(context, R.string.backup_restore_error, Toast.LENGTH_LONG).show()
            }
        }

        private fun databasesDir(context: Context) = context.getDatabasePath(LAUNCHER_DB_FILE_NAME).parentFile!!

        private fun pendingFinishFile(context: Context) = File(context.filesDir, PENDING_RESTORE_FINISH_FILE_NAME)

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
            val prefsDbSnapshot = if (includeLayoutAndSettings && prefsDbFile(context).exists()) {
                snapshotPrefsDb(context)
            } else {
                null
            }

            try {
                val idp = LauncherAppState.getIDP(context)
                val createdAt = Timestamp.newBuilder()
                    .setSeconds(System.currentTimeMillis() / 1000)
                val colorHints = WallpaperManagerCompat.INSTANCE.get(context)
                    .wallpaperColors?.colorHints ?: 0
                val wallpaperSupportsDarkText =
                    (colorHints and WallpaperColorsCompat.HINT_SUPPORTS_DARK_TEXT) != 0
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
            return File(context.filesDir, "datastore/$PREFS_DATASTORE_FILE_NAME")
        }
    }
}
