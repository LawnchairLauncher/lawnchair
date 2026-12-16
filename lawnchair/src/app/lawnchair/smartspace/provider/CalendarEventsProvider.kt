package app.lawnchair.smartspace.provider

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.format.DateUtils
import android.util.Log
import app.lawnchair.BlankActivity
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.smartspace.model.SmartspaceAction
import app.lawnchair.smartspace.model.SmartspaceScores
import app.lawnchair.smartspace.model.SmartspaceTarget
import app.lawnchair.util.broadcastReceiverFlow
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Upcoming events from the calendars shown in the device's calendar apps. It reads Android's
 * calendar provider, which Google Calendar, Samsung Calendar and other calendar apps sync into, so
 * it works with whichever of them holds the events. Tapping an event opens it in the calendar app
 * chosen in settings, or offers every app that can show it.
 */
class CalendarEventsProvider(context: Context) :
    SmartspaceDataSource(
        context,
        R.string.smartspace_calendar_events,
        { smartspaceCalendarEvents },
    ) {

    private val icon = Icon.createWithResource(context, R.drawable.ic_smartspace_calendar_event)

    override val internalTargets: Flow<List<SmartspaceTarget>> = merge(
        flowOf(Unit),
        calendarChanges(),
        // Every minute, for "In 5 minutes" and to drop events that have ended.
        broadcastReceiverFlow(
            context,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
        ).map { },
    )
        .combine(PreferenceManager2.getInstance(context).smartspaceCalendarApp.get()) { _, openWith -> openWith }
        .map { loadTargets(it) }
        .flowOn(Dispatchers.IO)
        .distinctUntilChanged()

    private fun calendarChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }

    private fun loadTargets(openWith: String): List<SmartspaceTarget> {
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now)
            ContentUris.appendId(it, now + LOOKAHEAD_MILLIS)
        }.build()
        val selection = "${CalendarContract.Instances.VISIBLE} = 1" +
            " AND ${CalendarContract.Instances.ALL_DAY} = 0" +
            " AND ${CalendarContract.Instances.END} > ?" +
            " AND IFNULL(${CalendarContract.Instances.STATUS}, 0) != ${CalendarContract.Events.STATUS_CANCELED}" +
            " AND IFNULL(${CalendarContract.Instances.SELF_ATTENDEE_STATUS}, 0) != " +
            "${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}"
        val events = try {
            context.contentResolver.query(
                uri,
                PROJECTION,
                selection,
                arrayOf(now.toString()),
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext() && size < MAX_EVENTS) {
                        add(
                            Event(
                                id = cursor.getLong(0),
                                title = cursor.getString(1),
                                begin = cursor.getLong(2),
                                end = cursor.getLong(3),
                                location = cursor.getString(4),
                            ),
                        )
                    }
                }
            }.orEmpty()
        } catch (e: SecurityException) {
            // Calendar access was taken away; requiresSetup asks for it again.
            Log.w(TAG, "No calendar access", e)
            emptyList()
        }
        return events.map { toTarget(it, now, openWith) }
    }

    private fun toTarget(event: Event, now: Long, openWith: String): SmartspaceTarget {
        val time = when {
            event.begin <= now -> context.getString(
                R.string.smartspace_calendar_event_now,
                DateUtils.formatDateTime(context, event.end, DateUtils.FORMAT_SHOW_TIME),
            )

            event.begin - now < DateUtils.HOUR_IN_MILLIS -> DateUtils.getRelativeTimeSpanString(
                event.begin,
                now,
                DateUtils.MINUTE_IN_MILLIS,
            )

            else -> {
                var flags = DateUtils.FORMAT_SHOW_TIME
                if (!DateUtils.isToday(event.begin)) flags = flags or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
                DateUtils.formatDateRange(context, event.begin, event.end, flags)
            }
        }
        val subtitle = event.location?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.smartspace_calendar_event_details, time, it) }
            ?: time
        val intent = openEventIntent(event, openWith)
        val id = "calendarEvent-${event.id}-${event.begin}"
        return SmartspaceTarget(
            id = id,
            headerAction = SmartspaceAction(
                id = "${id}Action",
                icon = icon,
                title = event.title?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.smartspace_calendar_event_untitled),
                subtitle = subtitle,
                intent = intent,
            ),
            score = SmartspaceScores.SCORE_CALENDAR,
            featureType = SmartspaceTarget.FeatureType.FEATURE_CALENDAR,
        )
    }

    /**
     * Opens [event] in the app chosen in settings ([openWith], a package name), or, when that's
     * empty or the app is gone, offers every app that can show it.
     */
    private fun openEventIntent(event: Event, openWith: String): Intent {
        val packageManager = context.packageManager
        val intents = eventIntents(event.id).map {
            it.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (openWith.isNotEmpty()) {
            intents.map { Intent(it).setPackage(openWith) }
                .firstOrNull { packageManager.resolveActivity(it, 0) != null }
                ?.let { return it }
        }
        // One entry per app, in the form that app accepts.
        val perApp = intents
            .flatMap { intent -> packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName to intent } }
            .filter { (packageName, _) -> packageName != context.packageName }
            .distinctBy { (packageName, _) -> packageName }
            .map { (packageName, intent) -> Intent(intent).setPackage(packageName) }
        return when (perApp.size) {
            0 -> intents.last()

            1 -> perApp.single()

            else -> Intent.createChooser(perApp.first(), null)
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, perApp.drop(1).toTypedArray())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    override suspend fun requiresSetup(): Boolean = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED

    override suspend fun startSetup(activity: Activity) {
        BlankActivity.requestPermission(activity, Manifest.permission.READ_CALENDAR)
    }

    private data class Event(
        val id: Long,
        val title: String?,
        val begin: Long,
        val end: Long,
        val location: String?,
    )

    companion object {
        private const val TAG = "CalendarEventsProvider"

        // Events in progress, and those starting in the next 12 hours, up to three of them.
        private const val LOOKAHEAD_MILLIS = 12 * DateUtils.HOUR_IN_MILLIS
        private const val MAX_EVENTS = 3

        private const val EVENT_MIME_TYPE = "vnd.android.cursor.item/event"

        /** Apps that can show a calendar event, as package name to label, for settings. */
        fun calendarApps(context: Context): List<Pair<String, CharSequence>> {
            val packageManager = context.packageManager
            return eventIntents(1L)
                .flatMap { packageManager.queryIntentActivities(it, 0) }
                .map { it.activityInfo.packageName to it.loadLabel(packageManager) }
                .filter { (packageName, _) -> packageName != context.packageName }
                .distinctBy { (packageName, _) -> packageName }
                .sortedBy { (_, label) -> label.toString().lowercase() }
        }

        // Calendar apps answer different forms of the same request: some (like Google Calendar)
        // want the event's type, others (like Samsung Calendar) only the bare event link.
        private fun eventIntents(eventId: Long): List<Intent> {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            return listOf(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, EVENT_MIME_TYPE),
                Intent(Intent.ACTION_VIEW, uri),
            )
        }

        private val PROJECTION = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
        )
    }
}
