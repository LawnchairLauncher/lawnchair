package app.lawnchair.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Device-local settings deliberately excluded from launcher exports (URI grants are not portable). */
internal class AutomaticBackupSettings(context: Context) {
    val preferences: SharedPreferences = context.getSharedPreferences("automatic_backups", Context.MODE_PRIVATE)
    val enabled get() = preferences.getBoolean("enabled", false)
    val treeUri get() = preferences.getString("tree", null)?.let(Uri::parse)
    val retention get() = preferences.getInt("retention", 14).coerceIn(1, 100)
    val intervalDays get() = preferences.getInt("interval_days", 1).coerceIn(1, 7)
    val revision get() = preferences.getString("revision", "")!!
    val lastSuccess get() = preferences.getLong("last_success", 0)
    val lastError get() = preferences.getString("last_error", null)

    fun owner(): String = synchronized(AutomaticBackupSettings::class.java) {
        preferences.getString("owner", null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString("owner", it).commit())
        }
    }

    data class Snapshot(
        val revision: String,
        val treeUri: Uri?,
        val enabled: Boolean,
    )

    fun snapshot(): Snapshot = synchronized(stateLock) {
        Snapshot(revision = revision, treeUri = treeUri, enabled = enabled)
    }

    fun update(change: SharedPreferences.Editor.() -> Unit) {
        synchronized(stateLock) {
            check(preferences.edit().apply(change).putString("revision", UUID.randomUUID().toString()).commit())
        }
    }

    fun commitIfRevisionMatches(expectedRevision: String, change: SharedPreferences.Editor.() -> Unit): Boolean = synchronized(stateLock) {
        if (revision != expectedRevision) return false
        check(preferences.edit().apply(change).commit())
        true
    }

    companion object {
        private const val PERIODIC_WORK = "automatic-launcher-backup"
        private const val MANUAL_WORK = "manual-launcher-backup"
        private val scheduleLock = Any()
        private val stateLock = Any()

        fun schedule(context: Context) {
            synchronized(scheduleLock) {
                val settings = AutomaticBackupSettings(context)
                val manager = WorkManager.getInstance(context)
                if (!settings.enabled || settings.treeUri == null) {
                    manager.cancelUniqueWork(PERIODIC_WORK)
                    return
                }
                val request = PeriodicWorkRequestBuilder<AutomaticBackupWorker>(settings.intervalDays.toLong(), TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
                    .build()
                manager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
            }
        }

        fun cancelManualWork(context: Context) {
            synchronized(scheduleLock) {
                WorkManager.getInstance(context).cancelUniqueWork(MANUAL_WORK)
            }
        }

        fun backUpNow(context: Context, force: Boolean = true, expectedTree: Uri? = null) {
            synchronized(scheduleLock) {
                val data = if (expectedTree != null) {
                    workDataOf("manual" to true, "expected_tree" to expectedTree.toString())
                } else {
                    workDataOf("manual" to true)
                }
                WorkManager.getInstance(context).enqueueUniqueWork(
                    MANUAL_WORK,
                    if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<AutomaticBackupWorker>().setInputData(data).build(),
                )
            }
        }
    }
}
