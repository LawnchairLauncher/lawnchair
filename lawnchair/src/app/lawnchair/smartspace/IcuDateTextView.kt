package app.lawnchair.smartspace

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.icu.text.DateFormat
import android.icu.text.DateFormatSymbols
import android.icu.text.DateTimePatternGenerator
import android.icu.text.DisplayContext
import android.icu.text.SimpleDateFormat
import android.icu.util.ULocale
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat.is24HourFormat
import android.util.AttributeSet
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.smartspace.model.SmartspaceCalendar
import app.lawnchair.smartspace.model.SmartspaceJewishLanguage
import app.lawnchair.smartspace.model.SmartspaceTimeFormat
import app.lawnchair.util.broadcastReceiverFlow
import app.lawnchair.util.repeatOnAttached
import app.lawnchair.util.subscribeBlocking
import com.android.launcher3.R
import java.util.Locale
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

typealias FormatterFunction = (Long) -> String

// Thursday and Sunday omit the ZWNJ character in ICU,
// and AM/PM includes a trailing period.
// Override for better rendering.
private val PERSIAN_WEEKDAYS = arrayOf(
    "",
    "یک\u200Cشنبه",
    "دوشنبه",
    "سه\u200Cشنبه",
    "چهارشنبه",
    "پنج\u200Cشنبه",
    "جمعه",
    "شنبه",
)
private val PERSIAN_AM_PM = arrayOf("ق.ظ", "ب.ظ")

// Older Android versions use the former code "iw" for Hebrew.
private val HEBREW_LANGUAGE_CODES = setOf("he", "iw")

class IcuDateTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : DoubleShadowTextView(context, attrs) {

    private val prefs = PreferenceManager2.getInstance(context)
    private var calendar: SmartspaceCalendar? = null
    private lateinit var dateTimeOptions: DateTimeOptions
    private var formatterFunction: FormatterFunction? = null
    private val ticker = this::onTimeTick

    init {
        repeatOnAttached {
            val calendarFlow = prefs.smartspaceCalendar.get()
            val optionsFlow = DateTimeOptions.fromPrefs(prefs)
            combine(calendarFlow, optionsFlow) { calendar, options -> calendar to options }
                .subscribeBlocking(this) {
                    calendar = it.first
                    dateTimeOptions = it.second
                    onTimeChanged(true)
                }

            val intentFilter = IntentFilter()
            intentFilter.addAction(Intent.ACTION_TIME_CHANGED)
            intentFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED)
            broadcastReceiverFlow(context, intentFilter)
                .onEach { onTimeChanged(it.action != Intent.ACTION_TIME_TICK) }
                .launchIn(this)
        }
    }

    private fun onTimeChanged(updateFormatter: Boolean) {
        if (isShown) {
            val timeText = getTimeText(updateFormatter)
            if (text != timeText) {
                textAlignment = if (shouldAlignToTextEnd()) TEXT_ALIGNMENT_TEXT_END else TEXT_ALIGNMENT_TEXT_START
                text = timeText
                contentDescription = timeText
            }
        } else if (updateFormatter) {
            formatterFunction = null
        }
    }

    private fun shouldAlignToTextEnd(): Boolean {
        if (calendar == SmartspaceCalendar.Jewish) {
            // The date can be in another language than the launcher. Keep it at the start of the line.
            val textDirection = TextUtils.getLayoutDirectionFromLocale(dateTimeOptions.jewishLanguage.locale)
            return dateTimeOptions.showDate && textDirection != resources.configuration.layoutDirection
        }
        val is24HourFormatManual = dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat
        val is24HourFormatOnSystem = dateTimeOptions.timeFormat is SmartspaceTimeFormat.FollowSystem && is24HourFormat(context)
        val is24HourFormat = is24HourFormatManual || is24HourFormatOnSystem
        val shouldNotAlignToEnd = dateTimeOptions.showTime && is24HourFormat && !dateTimeOptions.showDate
        return calendar == SmartspaceCalendar.Persian && !shouldNotAlignToEnd
    }

    private fun getTimeText(updateFormatter: Boolean): String {
        val formatter = getFormatterFunction(updateFormatter)
        return formatter(System.currentTimeMillis())
    }

    private fun getFormatterFunction(updateFormatter: Boolean): FormatterFunction {
        if (formatterFunction != null && !updateFormatter) {
            return formatterFunction!!
        }
        val formatter = when (calendar) {
            SmartspaceCalendar.Persian -> createPersianFormatter()
            SmartspaceCalendar.Lunar -> createLunarFormatter()
            SmartspaceCalendar.Jewish -> createJewishFormatter()
            else -> createGregorianFormatter()
        }
        formatterFunction = formatter
        return formatter
    }

    private fun createLunarFormatter(): FormatterFunction {
        var format: String
        if (dateTimeOptions.showTime) {
            format = context.getString(
                when {
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwelveHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time
                    is24HourFormat(context) -> R.string.smartspace_icu_date_pattern_gregorian_time
                    else -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                },
            )
            if (dateTimeOptions.showDate) format += context.getString(R.string.smartspace_icu_date_pattern_gregorian_date)
        } else {
            format = context.getString(R.string.smartspace_icu_date_pattern_gregorian_wday_month_day_no_year)
        }

        val chineseLocale = Locale.Builder()
            .setLocale(Locale.CHINESE)
            .setUnicodeLocaleKeyword("ca", "chinese")
            .build()

        val formatter = DateFormat.getInstanceForSkeleton(format, chineseLocale)
        formatter.setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE)
        return { formatter.format(it) }
    }

    private fun createPersianFormatter(): FormatterFunction {
        var format: String
        if (dateTimeOptions.showTime) {
            format = context.getString(
                when {
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwelveHourFormat -> R.string.smartspace_icu_date_pattern_persian_time_12h
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat -> R.string.smartspace_icu_date_pattern_persian_time
                    is24HourFormat(context) -> R.string.smartspace_icu_date_pattern_persian_time
                    else -> R.string.smartspace_icu_date_pattern_persian_time_12h
                },
            )
            if (dateTimeOptions.showDate) format = context.getString(R.string.smartspace_icu_date_pattern_persian_date) + format
        } else {
            format = context.getString(R.string.smartspace_icu_date_pattern_persian_wday_month_day_no_year)
        }
        val persianLocale = Locale.Builder()
            .setLanguage("fa") // Mimic old Solar Hijri behaviour using Farsi script
            .setExtension('u', "ca-persian")
            .build()

        val symbols = DateFormatSymbols.getInstance(persianLocale)
        symbols.setWeekdays(PERSIAN_WEEKDAYS, DateFormatSymbols.FORMAT, DateFormatSymbols.WIDE)
        symbols.setWeekdays(PERSIAN_WEEKDAYS, DateFormatSymbols.FORMAT, DateFormatSymbols.ABBREVIATED)
        symbols.amPmStrings = PERSIAN_AM_PM
        val formatter = SimpleDateFormat(format, persianLocale)
        formatter.dateFormatSymbols = symbols
        return { formatter.format(it) }
    }

    private fun createJewishFormatter(): FormatterFunction {
        var format: String
        if (dateTimeOptions.showTime) {
            format = context.getString(
                when {
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwelveHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time
                    is24HourFormat(context) -> R.string.smartspace_icu_date_pattern_gregorian_time
                    else -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                },
            )
            if (dateTimeOptions.showDate) format += context.getString(R.string.smartspace_icu_date_pattern_jewish_date)
        } else {
            format = context.getString(R.string.smartspace_icu_date_pattern_gregorian_wday_month_day_no_year)
        }

        val jewishLocale = Locale.Builder()
            .setLocale(dateTimeOptions.jewishLanguage.locale)
            .setUnicodeLocaleKeyword("ca", "hebrew")
            .build()
        var pattern = DateTimePatternGenerator.getInstance(jewishLocale).getBestPattern(format)
        var numberOverride: String? = null
        if (jewishLocale.language in HEBREW_LANGUAGE_CODES) {
            // The day of the month is written in letters, but the time is not.
            numberOverride = "d=hebr"
            // A left-to-right mark keeps "3:11 PM" in order inside the Hebrew text.
            pattern = pattern.replace("h:mm", "\u200Eh:mm")
        }

        val formatter = SimpleDateFormat(pattern, numberOverride, ULocale.forLocale(jewishLocale))
        formatter.setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE)
        return { formatter.format(it) }
    }

    private fun createGregorianFormatter(): FormatterFunction {
        var format: String
        if (dateTimeOptions.showTime) {
            format = context.getString(
                when {
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwelveHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                    dateTimeOptions.timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time
                    is24HourFormat(context) -> R.string.smartspace_icu_date_pattern_gregorian_time
                    else -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                },
            )
            if (dateTimeOptions.showDate) format += context.getString(R.string.smartspace_icu_date_pattern_gregorian_date)
        } else {
            format = context.getString(R.string.smartspace_icu_date_pattern_gregorian_wday_month_day_no_year)
        }
        val formatter = DateFormat.getInstanceForSkeleton(format, Locale.getDefault())
        formatter.setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE)
        return { formatter.format(it) }
    }

    private fun onTimeTick() {
        onTimeChanged(false)
        val uptimeMillis: Long = SystemClock.uptimeMillis()
        handler?.postAtTime(ticker, uptimeMillis + (1000 - uptimeMillis % 1000))
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        handler?.removeCallbacks(ticker)
        if (isVisible) {
            ticker()
        }
    }
}

data class DateTimeOptions(
    val showDate: Boolean,
    val showTime: Boolean,
    val timeFormat: SmartspaceTimeFormat,
    val jewishLanguage: SmartspaceJewishLanguage,
) {
    companion object {
        fun fromPrefs(prefs: PreferenceManager2) = combine(
            prefs.smartspaceShowDate.get(),
            prefs.smartspaceShowTime.get(),
            prefs.smartspaceTimeFormat.get(),
            prefs.smartspaceJewishLanguage.get(),
        ) { showDate, showTime, timeFormat, jewishLanguage ->
            DateTimeOptions(showDate, showTime, timeFormat, jewishLanguage)
        }
    }
}
