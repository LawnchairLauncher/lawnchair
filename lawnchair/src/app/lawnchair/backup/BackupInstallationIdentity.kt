package app.lawnchair.backup

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Stays on this installation; neither launcher exports nor Android backup copy this file. */
internal object BackupInstallationIdentity {
    private const val TAG = "BackupInstallationId"
    private const val FILE_NAME = "launcher-backup-installation-id"

    @Synchronized
    fun getOrNull(context: Context): String? = try {
        val dir = context.noBackupFilesDir ?: return null
        val file = AtomicFile(File(dir, FILE_NAME))
        readFrom(file)?.let { return it }
        val identity = UUID.randomUUID().toString()
        val output = file.startWrite()
        try {
            output.write(identity.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        identity
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read or persist backup installation identity", e)
        null
    }

    @Synchronized
    fun readOrNull(context: Context): String? = try {
        val dir = context.noBackupFilesDir ?: return null
        readFrom(AtomicFile(File(dir, FILE_NAME)))
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read backup installation identity", e)
        null
    }

    private fun readFrom(file: AtomicFile): String? = try {
        UUID.fromString(String(file.readFully(), Charsets.UTF_8)).toString()
    } catch (_: FileNotFoundException) {
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Ignoring malformed backup installation identity", e)
        null
    }
}
