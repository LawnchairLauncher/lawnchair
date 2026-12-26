package app.lawnchair.smartspace.provider

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri
import android.widget.EditText
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.lawnchair.smartspace.model.SmartspaceAction
import app.lawnchair.smartspace.model.SmartspaceScores
import app.lawnchair.smartspace.model.SmartspaceTarget
import app.lawnchair.preferences.customPreferenceAdapter
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.util.Temperature
import com.android.launcher3.R
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val PREFS = "open_meteo_weather"
private const val OPEN_METEO = "openmeteo"
private const val ACCUWEATHER = "accuweather"
private const val REFRESH_MILLIS = 30 * 60_000L

/** A card with no weather still shows the date. */
private val dateOnly = SmartspaceTarget(
    id = "openMeteoDate",
    featureType = SmartspaceTarget.FeatureType.FEATURE_WEATHER,
)

private fun weatherPrefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

private fun getText(url: String, key: String? = null): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 10_000
    if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
    return try {
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
}

private fun getJson(url: String, key: String? = null) = JSONObject(getText(url, key))

private data class Reading(val celsius: Double, val emoji: String)

/** At a Glance weather from Open-Meteo or AccuWeather. No Google app needed. */
class OpenMeteoWeatherSource(context: Context) :
    SmartspaceDataSource(
        context,
        R.string.smartspace_weather,
        { smartspaceAagWidget },
    ) {

    override val disabledTargets = listOf(dateOnly)

    private var cached: SmartspaceTarget? = null
    private var cachedFor = ""
    private var cachedAt = 0L

    override val internalTargets: Flow<List<SmartspaceTarget>> = flow {
        while (true) {
            val target = runCatching { load() }.getOrNull()
            emit(listOf(target ?: dateOnly))
            // Try again sooner after a failure, such as having no connection.
            delay(if (target == null) 5 * 60_000L else REFRESH_MILLIS)
        }
    }.flowOn(Dispatchers.IO)

    /** Reuses a recent reading so that returning home doesn't use up API calls. */
    private fun load(): SmartspaceTarget? {
        val settings = weatherPrefs(context).all.toString()
        val now = System.currentTimeMillis()
        if (settings == cachedFor && now - cachedAt < REFRESH_MILLIS) return cached
        val fresh = fetch() ?: return null
        cached = fresh
        cachedFor = weatherPrefs(context).all.toString()
        cachedAt = now
        return fresh
    }

    // Never opens the city dialog by itself. The city is added from the settings row.
    override suspend fun requiresSetup() = false

    override suspend fun startSetup(activity: Activity) {
        val name = askCity(activity) ?: return
        val saved = withContext(Dispatchers.IO) { runCatching { saveCity(name) }.getOrDefault(false) }
        if (!saved) {
            Toast.makeText(activity, "City not found. Check your connection.", Toast.LENGTH_LONG)
                .show()
        }
    }

    private suspend fun askCity(activity: Activity): String? = suspendCancellableCoroutine { result ->
        val input = EditText(activity).apply {
            hint = "City name, e.g. Ropar"
            setSingleLine()
        }
        var name: String? = null
        AlertDialog.Builder(activity)
            .setTitle("Weather city")
            .setMessage("City search by Open-Meteo.com")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                name = input.text.toString().trim().ifEmpty { null }
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { if (result.isActive) result.resume(name) }
            .show()
    }

    private fun saveCity(name: String): Boolean {
        val json = getJson(
            "https://geocoding-api.open-meteo.com/v1/search?count=1&name=${Uri.encode(name)}",
        )
        val place = json.optJSONArray("results")?.optJSONObject(0) ?: return false
        weatherPrefs(context).edit()
            .putString("city", place.getString("name"))
            .putString("latitude", place.getDouble("latitude").toString())
            .putString("longitude", place.getDouble("longitude").toString())
            .remove("location_key")
            .apply()
        return true
    }

    private fun fetch(): SmartspaceTarget? {
        val prefs = weatherPrefs(context)
        val city = prefs.getString("city", null) ?: return null
        val latitude = prefs.getString("latitude", null) ?: return null
        val longitude = prefs.getString("longitude", null) ?: return null
        val reading = if (prefs.getString("source", OPEN_METEO) == ACCUWEATHER) {
            fromAccuWeather(latitude, longitude)
        } else {
            fromOpenMeteo(latitude, longitude)
        } ?: return null

        val celsius = Temperature(reading.celsius.roundToInt(), Temperature.Unit.Celsius)
        val unit = Temperature.preferredUnit() ?: Temperature.Unit.Celsius
        val browse = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://duckduckgo.com/?q=${Uri.encode("weather $city")}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return SmartspaceTarget(
            id = "openMeteoWeather",
            headerAction = SmartspaceAction(
                id = "openMeteoWeatherAction",
                icon = Icon.createWithBitmap(draw(reading.emoji)),
                title = "",
                subtitle = "${celsius.inUnit(unit)}${unit.suffix}",
                intent = browse,
            ),
            score = SmartspaceScores.SCORE_WEATHER,
            featureType = SmartspaceTarget.FeatureType.FEATURE_WEATHER,
        )
    }

    private fun fromOpenMeteo(latitude: String, longitude: String): Reading {
        val now = getJson(
            "https://api.open-meteo.com/v1/forecast?latitude=$latitude&longitude=$longitude" +
                "&current=temperature_2m,weather_code,is_day",
        ).getJSONObject("current")
        val day = now.getInt("is_day") == 1
        val emoji = when (now.getInt("weather_code")) {
            0, 1 -> if (day) "☀️" else "🌙"
            2 -> if (day) "⛅" else "☁️"
            45, 48 -> "🌫️"
            in 51..67, in 80..82 -> "🌧️"
            in 71..77, 85, 86 -> "🌨️"
            in 95..99 -> "⛈️"
            else -> "☁️"
        }
        return Reading(now.getDouble("temperature_2m"), emoji)
    }

    private fun fromAccuWeather(latitude: String, longitude: String): Reading? {
        val prefs = weatherPrefs(context)
        val key = prefs.getString("accuweather_key", null) ?: return null
        val base = "https://dataservice.accuweather.com"
        val location = prefs.getString("location_key", null) ?: getJson(
            "$base/locations/v1/cities/geoposition/search?q=$latitude,$longitude",
            key,
        ).getString("Key").also { prefs.edit().putString("location_key", it).apply() }

        val now = JSONArray(getText("$base/currentconditions/v1/$location", key)).getJSONObject(0)
        val emoji = when (now.getInt("WeatherIcon")) {
            1, 2 -> "☀️"
            3, 4, 5 -> "⛅"
            11 -> "🌫️"
            12, 13, 14, 18, 39, 40 -> "🌧️"
            15, 16, 17, 41, 42 -> "⛈️"
            in 19..29, 43, 44 -> "🌨️"
            33, 34 -> "🌙"
            else -> "☁️"
        }
        val celsius = now.getJSONObject("Temperature").getJSONObject("Metric").getDouble("Value")
        return Reading(celsius, emoji)
    }

    private fun draw(emoji: String): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 72f
            textAlign = Paint.Align.CENTER
        }
        val baseline = 48f - (paint.ascent() + paint.descent()) / 2
        Canvas(bitmap).drawText(emoji, 48f, baseline, paint)
        return bitmap
    }
}

private fun askKey(activity: Activity, onSaved: (String) -> Unit) {
    val input = EditText(activity).apply {
        hint = "API key"
        setSingleLine()
    }
    AlertDialog.Builder(activity)
        .setTitle("AccuWeather API key")
        .setMessage("Get a key at developer.accuweather.com. The free trial lasts 14 days.")
        .setView(input)
        .setPositiveButton("Save") { _, _ -> onSaved(input.text.toString().trim()) }
        .setNegativeButton("Cancel", null)
        .show()
}

/** Weather settings shown on the At a Glance page. */
@Composable
fun WeatherCityPreference() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = remember {
        SmartspaceProvider.INSTANCE.get(context).dataSources
            .filterIsInstance<OpenMeteoWeatherSource>()
            .first()
    }
    val prefs = remember { weatherPrefs(context) }
    var city by remember { mutableStateOf(prefs.getString("city", null)) }
    var chosen by remember { mutableStateOf(prefs.getString("source", OPEN_METEO) ?: OPEN_METEO) }
    var hasKey by remember { mutableStateOf(prefs.contains("accuweather_key")) }
    val entries = remember {
        listOf(
            ListPreferenceEntry(OPEN_METEO) { "Open-Meteo" },
            ListPreferenceEntry(ACCUWEATHER) { "AccuWeather" },
        )
    }

    PreferenceGroup(heading = "Weather") {
        ListPreference(
            adapter = customPreferenceAdapter(chosen) {
                chosen = it
                prefs.edit().putString("source", it).apply()
                source.restart()
            },
            entries = entries,
            label = "Weather source",
        )
        ClickablePreference(
            label = "City: ${city ?: "not set"}",
            onClick = {
                scope.launch {
                    source.startSetup(context as Activity)
                    city = prefs.getString("city", null)
                    source.restart()
                }
            },
        )
        ExpandAndShrink(visible = chosen == ACCUWEATHER) {
            ClickablePreference(
                label = if (hasKey) "Change AccuWeather API key" else "Add AccuWeather API key",
                onClick = {
                    askKey(context as Activity) { key ->
                        val edit = prefs.edit()
                        if (key.isEmpty()) {
                            edit.remove("accuweather_key")
                        } else {
                            edit.putString("accuweather_key", key)
                        }
                        edit.apply()
                        hasKey = key.isNotEmpty()
                        source.restart()
                    }
                },
            )
        }
    }
}
