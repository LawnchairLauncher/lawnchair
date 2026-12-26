package app.lawnchair.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.UserManager
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.DatabaseHelper
import java.io.File

/** Validates a staged launcher database on a disposable copy before committing a restore swap. */
internal object BackupLayoutDatabase {
    private const val MIN_SUPPORTED_SCHEMA_VERSION = 12

    fun validate(context: Context, databaseFile: File) {
        SQLiteDatabase.openDatabase(
            databaseFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { db ->
            check(db.isDatabaseIntegrityOk) { "Invalid launcher database" }
            check(db.version in MIN_SUPPORTED_SCHEMA_VERSION..DatabaseHelper.SCHEMA_VERSION) {
                "Unsupported launcher database version: ${db.version}"
            }
            db.rawQuery("SELECT ${Favorites._ID} FROM ${Favorites.TABLE_NAME} LIMIT 0", null).use { }
        }
        // Discard the trial upgrade. The installed original must migrate with the restored
        // preferences, and only that real upgrade may pin legacy Android shortcuts.
        val validationFile = File.createTempFile("layout-validation-", ".db", databaseFile.parentFile)
        try {
            databaseFile.copyTo(validationFile, overwrite = true)
            // DatabaseHelper normally recovers failed upgrades by creating an empty database. Reject
            // that recovery for a backup, and avoid its onOpen writes to the live downgrade schema.
            val helper = object : DatabaseHelper(
                context,
                validationFile.absolutePath,
                { user -> context.getSystemService(UserManager::class.java)?.getSerialNumberForUser(user) ?: 0L },
                { error("Backup has no launcher layout") },
            ) {
                override fun onCreate(db: SQLiteDatabase) {
                    error("Unable to migrate launcher backup")
                }

                override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    error("Unsupported launcher database version: $oldVersion")
                }

                override fun onOpen(db: SQLiteDatabase) = Unit

                override fun shouldMigrateWorkspaceItems() = false
            }
            try {
                val db = helper.writableDatabase
                db.rawQuery("SELECT ${Favorites.getColumns(0)} FROM ${Favorites.TABLE_NAME} LIMIT 0", null).use { }
                db.rawQuery("PRAGMA table_info(${Favorites.TABLE_NAME})", null).use { columns ->
                    var hasProfileDefault = false
                    var hasPrimaryKey = false
                    var primaryKeyColumnCount = 0
                    while (columns.moveToNext()) {
                        val name = columns.getString(columns.getColumnIndexOrThrow("name"))
                        val pk = columns.getInt(columns.getColumnIndexOrThrow("pk"))
                        if (pk > 0) {
                            primaryKeyColumnCount++
                        }
                        if (name == Favorites._ID) {
                            hasPrimaryKey = pk == 1 &&
                                columns.getString(columns.getColumnIndexOrThrow("type")).equals("INTEGER", ignoreCase = true)
                        }
                        if (name == Favorites.PROFILE_ID) {
                            hasProfileDefault = columns.getString(columns.getColumnIndexOrThrow("dflt_value"))?.toLongOrNull() != null
                        }
                    }
                    check(hasPrimaryKey && primaryKeyColumnCount == 1 && hasProfileDefault) {
                        "Invalid launcher identity columns"
                    }
                }
                check(db.isDatabaseIntegrityOk) { "Invalid launcher database" }
            } finally {
                helper.close()
            }
        } finally {
            SQLiteDatabase.deleteDatabase(validationFile)
        }
    }
}
