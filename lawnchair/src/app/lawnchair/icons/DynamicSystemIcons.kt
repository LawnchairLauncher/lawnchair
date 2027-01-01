package app.lawnchair.icons

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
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
import android.provider.AlarmClock
import com.android.launcher3.util.SafeCloseable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Draws live icons for built-in clock and calendar apps other than Google's. */
class DynamicSystemIcons(private val context: Context) {

    // Google's apps are already handled by Launcher3.
    private val google = setOf("com.google.android.calendar", "com.google.android.deskclock")

    private val calendars by lazy {
        systemPackages(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR))
    }
    private val clocks by lazy { systemPackages(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }

    private fun systemPackages(intent: Intent): Set<String> =
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { it.activityInfo }
            .filter { it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
            .map { it.packageName }
            .toSet() - google

    fun getIcon(packageName: String): Drawable? = when (packageName) {
        in calendars -> drawCalendar()
        in clocks -> drawClock()
        else -> null
    }

    /** Changes daily so that a cached calendar icon is not reused on a later day. */
    fun state(packageName: String): String = if (packageName in calendars) {
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    } else {
        ""
    }

    private fun icon(background: Int, draw: Canvas.() -> Unit): Drawable {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).draw()
        return AdaptiveIconDrawable(
            ColorDrawable(background),
            BitmapDrawable(context.resources, bitmap),
        )
    }

    private fun drawCalendar() = icon(Color.WHITE) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val now = Date()
        paint.color = Color.rgb(217, 48, 37)
        paint.textSize = 56f
        drawText(SimpleDateFormat("EEE", Locale.getDefault()).format(now), CENTER, 162f, paint)
        paint.color = Color.rgb(32, 33, 36)
        paint.textSize = 150f
        drawText(SimpleDateFormat("d", Locale.getDefault()).format(now), CENTER, 305f, paint)
    }

    private fun drawClock() = icon(Color.rgb(32, 33, 36)) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        paint.color = Color.WHITE
        drawCircle(CENTER, CENTER, 120f, paint)

        fun hand(degrees: Float, length: Float, width: Float) {
            save()
            rotate(degrees, CENTER, CENTER)
            paint.strokeWidth = width
            drawLine(CENTER, CENTER, CENTER, CENTER - length, paint)
            restore()
        }

        val now = Calendar.getInstance()
        val minute = now.get(Calendar.MINUTE)
        paint.color = Color.rgb(32, 33, 36)
        hand((now.get(Calendar.HOUR) + minute / 60f) * 30f, 62f, 18f)
        hand(minute * 6f, 94f, 12f)
        drawCircle(CENTER, CENTER, 12f, paint)
    }

    fun register(handler: Handler, onChanged: (String, UserHandle) -> Unit): SafeCloseable {
        fun refresh(packages: Set<String>) {
            context.getSystemService(UserManager::class.java).userProfiles.forEach { user ->
                packages.forEach { onChanged(it, user) }
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_TIME_TICK) {
                    refresh(clocks)
                } else {
                    refresh(clocks + calendars)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_TIME_TICK).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        context.registerReceiver(receiver, filter, null, handler)
        handler.post { refresh(clocks + calendars) }

        return object : SafeCloseable {
            override fun close() {
                context.unregisterReceiver(receiver)
            }
        }
    }

    private companion object {
        const val SIZE = 432
        const val CENTER = SIZE / 2f
    }
}
