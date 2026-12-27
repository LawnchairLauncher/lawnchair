package app.lawnchair.backup

import android.content.Context
import com.android.launcher3.LauncherFiles
import java.io.File

object LauncherDbMigration {
    @JvmStatic
    fun prepareDatabase(context: Context, gridDbName: String, openDbName: String) {
        migrateLegacyDatabase(context, gridDbName)

        // A restore can change the grid. Install the backup into the file about to be opened,
        // after migration so a restored launcher.db cannot be mistaken for a legacy database.
        val restored = context.getDatabasePath(LawnchairBackup.RESTORED_DB_FILE_NAME)
        if (restored.exists()) restored.renameTo(context.getDatabasePath(openDbName))
    }

    private fun migrateLegacyDatabase(context: Context, gridDbName: String) {
        val db = context.getDatabasePath(gridDbName)
        if (db.exists()) return
        val prefs = context.getSharedPreferences(LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE)
        val oldSlot = prefs.getString("pref_currentDbSlot", "a")
        val oldDb = context.getDatabasePath(if (oldSlot == "a") "launcher.db" else "launcher.db_b")
        if (!oldDb.exists()) return

        val oldJournal = File("${oldDb.path}-journal")
        oldDb.copyTo(db)
        if (oldJournal.exists()) oldJournal.copyTo(File("${db.path}-journal"))
        oldDb.delete()
        oldJournal.delete()
    }
}
