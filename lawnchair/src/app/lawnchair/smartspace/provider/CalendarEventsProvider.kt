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
 * The event in progress, or else the next one, from the calendars shown in the device's calendar
 * apps that are chosen in settings, with its title and time. It reads Android's calendar provider,
 * which Google Calendar, Samsung Calendar and other calendar apps sync into, so it works with
 * whichever of them holds the events. Tapping the event opens it in the calendar app chosen in
 * settings, or in the one Android picks.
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
        .combine(PreferenceManager2.getInstance(context).smartspaceCalendarExcluded.get()) { openWith, excluded ->
            openWith to excluded
        }
        .map { (openWith, excluded) -> loadTargets(openWith, excluded) }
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

    private fun loadTargets(openWith: String, excludedCalendars: Set<String>): List<SmartspaceTarget> {
        val now = System.currentTimeMillis()
        val excludedIds = if (excludedCalendars.isEmpty()) {
            emptyList()
        } else {
            calendars(context).filter { it.key in excludedCalendars }.map { it.id }
        }
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now)
            ContentUris.appendId(it, now + LOOKAHEAD_MILLIS)
        }.build()
        val selection = "${CalendarContract.Instances.VISIBLE} = 1" +
            " AND ${CalendarContract.Instances.ALL_DAY} = 0" +
            " AND ${CalendarContract.Instances.END} > ?" +
            " AND IFNULL(${CalendarContract.Instances.STATUS}, 0) != ${CalendarContract.Events.STATUS_CANCELED}" +
            " AND IFNULL(${CalendarContract.Instances.SELF_ATTENDEE_STATUS}, 0) != " +
            "${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}" +
            excludedIds.takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = " AND ${CalendarContract.Instances.CALENDAR_ID} NOT IN (", postfix = ")")
                .orEmpty()
        val event = try {
            val candidates = context.contentResolver.query(
                uri,
                PROJECTION,
                selection,
                arrayOf(now.toString()),
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            Event(
                                id = cursor.getLong(0),
                                title = cursor.getString(1),
                                begin = cursor.getLong(2),
                                end = cursor.getLong(3),
                                calendarId = cursor.getLong(4),
                            ),
                        )
                    }
                }
            }.orEmpty()
            // A sync can give a hidden calendar a new ID after excludedIds was read, so with
            // calendars hidden, only events whose calendar is shown in a list read now are kept.
            val shownIds = if (excludedCalendars.isEmpty()) {
                null
            } else {
                calendars(context).filter { it.key !in excludedCalendars }.mapTo(mutableSetOf()) { it.id }
            }
            // The first is the event in progress, or else the next one to start.
            candidates.firstOrNull { shownIds == null || it.calendarId in shownIds }
        } catch (e: SecurityException) {
            // Calendar access was taken away; requiresSetup asks for it again.
            Log.w(TAG, "No calendar access", e)
            null
        }
        return listOfNotNull(event?.let { toTarget(it, now, openWith) })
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
        val intent = openEventIntent(event, openWith)
        val id = "calendarEvent-${event.id}-${event.begin}"
        return SmartspaceTarget(
            id = id,
            headerAction = SmartspaceAction(
                id = "${id}Action",
                icon = icon,
                title = event.title?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.smartspace_calendar_event_untitled),
                subtitle = time,
                intent = intent,
            ),
            score = SmartspaceScores.SCORE_CALENDAR,
            featureType = SmartspaceTarget.FeatureType.FEATURE_CALENDAR,
        )
    }

    /**
     * Opens [event] in the app chosen in settings ([openWith], a package name). When that's empty,
     * Android picks the app as usual; when the chosen app can't open it (e.g. it was uninstalled),
     * the user picks one, rather than Android passing the event to an app quietly.
     */
    private fun openEventIntent(event: Event, openWith: String): Intent {
        val intent = eventIntent(event.id)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (openWith.isEmpty()) return intent
        val chosen = Intent(intent).setPackage(openWith)
        if (context.packageManager.resolveActivity(chosen, 0) != null) return chosen
        return Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    override suspend fun requiresSetup(): Boolean = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED

    override suspend fun startSetup(activity: Activity) {
        BlankActivity.requestPermission(activity, Manifest.permission.READ_CALENDAR)
    }

    /** A calendar, identified in settings by [key], which survives a fresh sync of its account. */
    data class Calendar(
        val id: Long,
        val key: String,
        val name: String,
        val accountName: String,
    )

    private data class Event(
        val id: Long,
        val title: String?,
        val begin: Long,
        val end: Long,
        val calendarId: Long,
    )

    companion object {
        private const val TAG = "CalendarEventsProvider"

        // The event in progress, or else the next one starting in the next 12 hours.
        private const val LOOKAHEAD_MILLIS = 12 * DateUtils.HOUR_IN_MILLIS

        private const val EVENT_MIME_TYPE = "vnd.android.cursor.item/event"

        /**
         * The calendars shown in the device's calendar apps, by account and then name, for settings;
         * empty without calendar access.
         */
        fun calendars(context: Context): List<Calendar> = try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                CALENDAR_PROJECTION,
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                null,
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val accountType = cursor.getString(1).orEmpty()
                        val accountName = cursor.getString(2).orEmpty()
                        val name = cursor.getString(3).orEmpty()
                        val syncId = cursor.getString(4)
                        val owner = cursor.getString(5).orEmpty()
                        add(
                            Calendar(
                                id = cursor.getLong(0),
                                // Calendar IDs change when an account is synced again; synced calendars
                                // keep their sync ID, local ones their owner and name.
                                key = listOf(accountType, accountName, syncId ?: "$owner/$name").joinToString("/"),
                                name = name,
                                accountName = accountName,
                            ),
                        )
                    }
                }
            }.orEmpty().sortedWith(compareBy({ it.accountName.lowercase() }, { it.name.lowercase() }))
        } catch (e: SecurityException) {
            Log.w(TAG, "No calendar access", e)
            emptyList()
        }

        /** Apps that can show a calendar event, as package name to label, for settings. */
        fun calendarApps(context: Context): List<Pair<String, CharSequence>> {
            val packageManager = context.packageManager
            return packageManager.queryIntentActivities(eventIntent(1L), 0)
                .map { it.activityInfo.packageName to it.loadLabel(packageManager) }
                .filter { (packageName, _) -> packageName != context.packageName }
                .distinctBy { (packageName, _) -> packageName }
                .sortedBy { (_, label) -> label.toString().lowercase() }
        }

        // The standard "view event" request, which Google Calendar, Samsung Calendar and other
        // calendar apps answer.
        private fun eventIntent(eventId: Long): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
            EVENT_MIME_TYPE,
        )

        private val CALENDAR_PROJECTION = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars._SYNC_ID,
            CalendarContract.Calendars.OWNER_ACCOUNT,
        )

        private val PROJECTION = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.CALENDAR_ID,
        )
    }
}
