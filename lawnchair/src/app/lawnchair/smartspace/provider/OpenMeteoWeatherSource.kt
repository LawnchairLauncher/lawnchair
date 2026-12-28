package app.lawnchair.smartspace.provider

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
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

private fun saveCity(c: Context, name: String): Boolean {
    val json = getJson(
        "https://geocoding-api.open-meteo.com/v1/search?count=1&name=${Uri.encode(name)}",
    )
    val place = json.optJSONArray("results")?.optJSONObject(0) ?: return false
    weatherPrefs(c).edit()
        .putString("city", place.getString("name"))
        .putString("latitude", place.getDouble("latitude").toString())
        .putString("longitude", place.getDouble("longitude").toString())
        .remove("location_key")
        .apply()
    return true
}

private data class Reading(val celsius: Double, val icon: String)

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
                icon = Icon.createWithBitmap(
                    WeatherIcons.get(
                        context,
                        prefs.getString("icon_pack", null) ?: WeatherIcons.DEFAULT,
                        reading.icon,
                    ),
                ),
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
        val night = if (now.getInt("is_day") == 1) "" else "n"
        val icon = when (now.getInt("weather_code")) {
            0, 1 -> "01"
            2 -> "02"
            3 -> "04"
            45, 48 -> "50"
            in 51..57, in 80..82 -> "09"
            in 61..67 -> "10"
            in 71..77, 85, 86 -> "13"
            in 95..99 -> "11"
            else -> "03"
        }
        return Reading(now.getDouble("temperature_2m"), icon + night)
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
        val number = now.getInt("WeatherIcon")
        val icon = when (number) {
            1, 2, 33, 34 -> "01"
            3, 4, 5, 35, 36, 37 -> "02"
            6, 7, 8, 38 -> "04"
            11 -> "50"
            12, 13, 14, 39, 40 -> "10"
            18 -> "09"
            15, 16, 17, 41, 42 -> "11"
            in 19..29, 43, 44 -> "13"
            else -> "03"
        }
        val night = if (number >= 33) "n" else ""
        val celsius = now.getJSONObject("Temperature").getJSONObject("Metric").getDouble("Value")
        return Reading(celsius, icon + night)
    }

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
    var pack by remember {
        mutableStateOf(prefs.getString("icon_pack", null) ?: WeatherIcons.DEFAULT)
    }
    var hasKey by remember { mutableStateOf(prefs.contains("accuweather_key")) }
    var askCity by remember { mutableStateOf(false) }
    var askKey by remember { mutableStateOf(false) }
    val sources = remember {
        listOf(
            ListPreferenceEntry(OPEN_METEO) { "Open-Meteo" },
            ListPreferenceEntry(ACCUWEATHER) { "AccuWeather" },
        )
    }
    // Read again each time so newly installed packs show up.
    val installed = WeatherIcons.installed(context)
    val packs = listOf(ListPreferenceEntry(WeatherIcons.DEFAULT) { "Lawnchair 2.0 (default)" }) +
        installed.map { (name, label) ->
            ListPreferenceEntry(name) { label }
        }
    val shownPack = if (installed.any { it.first == pack }) pack else WeatherIcons.DEFAULT

    PreferenceGroup(heading = "Weather") {
        ListPreference(
            adapter = customPreferenceAdapter(chosen) {
                chosen = it
                prefs.edit().putString("source", it).apply()
                source.restart()
            },
            entries = sources,
            label = "Weather source",
        )
        ClickablePreference(
            label = "City: ${city ?: "not set"}",
            onClick = { askCity = true },
        )
        ExpandAndShrink(visible = chosen == ACCUWEATHER) {
            ClickablePreference(
                label = if (hasKey) "Change AccuWeather API key" else "Add AccuWeather API key",
                onClick = { askKey = true },
            )
        }
        ListPreference(
            adapter = customPreferenceAdapter(shownPack) {
                pack = it
                prefs.edit().putString("icon_pack", it).apply()
                source.restart()
            },
            entries = packs,
            label = "Weather icons",
        )
        ClickablePreference(
            label = "Get more icon packs",
            onClick = {
                val store = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/search?q=chronus%20icons&c=apps"),
                )
                runCatching { context.startActivity(store) }
            },
        )
    }

    if (askCity) {
        TextInputDialog(
            title = "Weather city",
            hint = "City search by Open-Meteo.com",
            onDismiss = { askCity = false },
        ) { name ->
            askCity = false
            if (name.isNotEmpty()) {
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching { saveCity(context, name) }.getOrDefault(false)
                    }
                    if (saved) {
                        city = prefs.getString("city", null)
                        source.restart()
                    } else {
                        Toast.makeText(context, "City not found", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    if (askKey) {
        TextInputDialog(
            title = "AccuWeather API key",
            hint = "From developer.accuweather.com. The free trial lasts 14 days.",
            onDismiss = { askKey = false },
        ) { key ->
            askKey = false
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
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    hint: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                supportingText = { Text(hint) },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
