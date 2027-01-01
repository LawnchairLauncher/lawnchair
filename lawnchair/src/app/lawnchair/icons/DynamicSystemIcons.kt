package app.lawnchair.icons

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.UserHandle
import android.os.UserManager
import com.android.launcher3.util.SafeCloseable
import java.util.Calendar

/**
 * Live date icons for any app that ships one image per day and declares them
 * with the "<package>.dynamic_icons" manifest entry. Only the app's own artwork
 * is used; every other app keeps its normal icon.
 */
class DynamicSystemIcons(private val context: Context) {

    private val packageManager = context.packageManager

    // Resource id of the app's array of daily icons, or 0 if it has none.
    private fun dailyIcons(packageName: String): Int = try {
        packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
            .metaData?.getInt("$packageName.dynamic_icons", 0) ?: 0
    } catch (e: PackageManager.NameNotFoundException) {
        0
    }

    private fun today() = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)

    fun getIcon(packageName: String): Drawable? {
        val arrayId = dailyIcons(packageName)
        if (arrayId == 0) return null
        return try {
            val resources = packageManager.getResourcesForApplication(packageName)
            val icons = resources.obtainTypedArray(arrayId)
            val iconId = icons.getResourceId(today() - 1, 0)
            icons.recycle()
            if (iconId == 0) null else resources.getDrawable(iconId, null)
        } catch (e: Exception) {
            null
        }
    }

    /** Changes daily so that a cached icon is not reused on a later day. */
    fun state(packageName: String): String =
        if (dailyIcons(packageName) != 0) today().toString() else ""

    fun register(handler: Handler, onChanged: (String, UserHandle) -> Unit): SafeCloseable {
        fun refresh() {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val packages = packageManager.queryIntentActivities(launcherIntent, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { dailyIcons(it) != 0 }
            context.getSystemService(UserManager::class.java).userProfiles.forEach { user ->
                packages.forEach { onChanged(it, user) }
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(receiver, filter, null, handler)
        handler.post { refresh() }

        return object : SafeCloseable {
            override fun close() {
                context.unregisterReceiver(receiver)
            }
        }
    }
}
