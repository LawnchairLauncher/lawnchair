package app.lawnchair.icons

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.UserHandle
import android.os.UserManager
import com.android.launcher3.util.SafeCloseable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Draws live Xiaomi Clock and Calendar icons, and shows the daily artwork of any
 * app that declares it with the "<package>.dynamic_icons" manifest entry.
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

    private val xiaomiClock = "com.android.deskclock"
    private val xiaomiCalendars = setOf("com.xiaomi.calendar", "com.android.calendar")

    private fun draw(background: Int, block: Canvas.(Paint) -> Unit): Drawable {
        val bitmap = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).block(Paint(Paint.ANTI_ALIAS_FLAG))
        return AdaptiveIconDrawable(
            ColorDrawable(background),
            BitmapDrawable(context.resources, bitmap),
        )
    }

    // Matches the still icon shipped in Xiaomi's Clock: dark dial, white and red hands.
    private fun xiaomiClockIcon() = draw(Color.rgb(236, 236, 236)) { paint ->
        paint.color = Color.rgb(35, 35, 35)
        drawCircle(216f, 216f, 108f, paint)
        paint.color = Color.rgb(53, 53, 53)
        drawCircle(216f, 216f, 97f, paint)
        paint.strokeCap = Paint.Cap.ROUND

        fun hand(degrees: Float, length: Float, width: Float, color: Int) {
            save()
            rotate(degrees, 216f, 216f)
            paint.color = color
            paint.strokeWidth = width
            drawLine(216f, 216f, 216f, 216f - length, paint)
            restore()
        }

        val now = Calendar.getInstance()
        val minute = now.get(Calendar.MINUTE)
        hand((now.get(Calendar.HOUR) + minute / 60f) * 30f, 58f, 8f, Color.WHITE)
        hand(minute * 6f, 78f, 4f, Color.rgb(240, 70, 70))
    }

    private fun xiaomiCalendarIcon(packageName: String) = draw(Color.WHITE) { paint ->
        // Calendar 18 and later uses a new design; earlier versions keep the old one.
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        val major = Regex("\\d+").find(version)?.value?.toIntOrNull() ?: 0
        val modern = major >= 18
        val now = Date()
        paint.textAlign = Paint.Align.CENTER

        paint.typeface = Typeface.create(if (modern) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        paint.color = if (modern) Color.rgb(52, 130, 246) else Color.rgb(51, 51, 51)
        paint.textSize = if (modern) 62f else 48f
        val weekday = SimpleDateFormat("EEE", Locale.getDefault()).format(now)
        drawText(if (modern) weekday.uppercase() else weekday, 216f, 152f, paint)

        paint.typeface = Typeface.create(if (modern) "sans-serif-medium" else "sans-serif-light", Typeface.NORMAL)
        paint.color = if (modern) Color.rgb(28, 28, 30) else Color.rgb(13, 140, 240)
        paint.textSize = 172f
        drawText(SimpleDateFormat("d", Locale.getDefault()).format(now), 216f, 305f, paint)
    }

    fun getIcon(packageName: String): Drawable? {
        if (packageName == xiaomiClock) return xiaomiClockIcon()
        if (packageName in xiaomiCalendars) return xiaomiCalendarIcon(packageName)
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
    fun state(packageName: String): String = if (packageName in xiaomiCalendars || dailyIcons(packageName) != 0) {
        today().toString()
    } else {
        ""
    }

    fun register(handler: Handler, onChanged: (String, UserHandle) -> Unit): SafeCloseable {
        fun refresh() {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val packages = packageManager.queryIntentActivities(launcherIntent, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it == xiaomiClock || it in xiaomiCalendars || dailyIcons(it) != 0 }
            context.getSystemService(UserManager::class.java).userProfiles.forEach { user ->
                packages.forEach { onChanged(it, user) }
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_TIME_TICK) {
                    refresh()
                    return
                }
                context.getSystemService(UserManager::class.java).userProfiles.forEach {
                    onChanged(xiaomiClock, it)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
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
