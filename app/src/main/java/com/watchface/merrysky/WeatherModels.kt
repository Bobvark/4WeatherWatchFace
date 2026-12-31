package com.watchface.merrysky

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class SkyCondition(val colorHex: Int) {
    SUNNY(0xFFFACC15.toInt()),        // Yellow
    CLEAR(0xFFF8FAFC.toInt()),        // White
    PARTLY_CLOUDY(0xFFCBD5E1.toInt()),// Grayish white
    CLOUDY(0xFF64748B.toInt()),       // Darker gray
    LIGHT_RAIN(0xFF60A5FA.toInt()),   // Light blue
    RAIN(0xFF1D4ED8.toInt()),         // Dark blue
    STORM(0xFF1E3A8A.toInt()),        // Deep dark blue
    LIGHT_SNOW(0xFFC084FC.toInt()),   // Light purple
    SNOW(0xFF7E22CE.toInt());         // Dark purple

    companion object {
        fun fromForecast(shortForecast: String): SkyCondition {
            val s = shortForecast.lowercase()
            return when {
                "flurr" in s || "light snow" in s || ("chance" in s && "snow" in s) -> LIGHT_SNOW
                "snow" in s || "sleet" in s || "blizzard" in s || "freezing" in s || "ice" in s -> SNOW
                "thunder" in s || "t-storm" in s || "storm" in s || "heavy rain" in s -> STORM
                "light rain" in s || "drizzle" in s || ("chance" in s && ("rain" in s || "shower" in s)) -> LIGHT_RAIN
                "rain" in s || "shower" in s -> RAIN
                "partly" in s || "mostly sunny" in s || "mostly clear" in s || "isolated" in s -> PARTLY_CLOUDY
                "cloudy" in s || "overcast" in s || "fog" in s || "haze" in s -> CLOUDY
                "sunny" in s -> SUNNY
                else -> CLEAR
            }
        }
    }
}

data class HourlyForecast(
    val epochMillis: Long,
    val tempF: Int,
    val precipPct: Int,
    val condition: SkyCondition,
    val shortForecast: String
)

data class WeatherSnapshot(
    val fetchedAtMillis: Long,
    val locationLabel: String,
    val currentTempF: Int,
    val currentCondition: String,
    val currentSky: SkyCondition,
    val highF: Int,
    val lowF: Int,
    val hours: List<HourlyForecast>
) {
    /**
     * Returns up to 24 hourly entries starting from the current hour so the bar
     * rolls forward locally between 30-minute network refreshes.
     */
    fun active24Hours(nowMillis: Long): List<HourlyForecast> {
        val oneHourMs = 3_600_000L
        val upcoming = hours.filter { it.epochMillis + oneHourMs > nowMillis }
        val base = if (upcoming.isNotEmpty()) upcoming else hours
        return base.take(24)
    }
}

object WeatherStorage {
    private const val PREFS = "merrysky_noaa_prefs"
    private const val KEY_JSON = "weather_snapshot_json"
    private const val KEY_ERROR = "weather_last_error"
    private const val KEY_GRID_LAT = "grid_lat"
    private const val KEY_GRID_LON = "grid_lon"
    private const val KEY_HOURLY_URL = "grid_hourly_url"
    private const val KEY_CITY_LABEL = "grid_city_label"

    fun saveSnapshot(context: Context, snapshot: WeatherSnapshot) {
        val root = JSONObject().apply {
            put("fetchedAtMillis", snapshot.fetchedAtMillis)
            put("locationLabel", snapshot.locationLabel)
            put("currentTempF", snapshot.currentTempF)
            put("currentCondition", snapshot.currentCondition)
            put("currentSky", snapshot.currentSky.name)
            put("highF", snapshot.highF)
            put("lowF", snapshot.lowF)
            val arr = JSONArray()
            snapshot.hours.forEach { h ->
                arr.put(JSONObject().apply {
                    put("epochMillis", h.epochMillis)
                    put("tempF", h.tempF)
                    put("precipPct", h.precipPct)
                    put("condition", h.condition.name)
                    put("shortForecast", h.shortForecast)
                })
            }
            put("hours", arr)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JSON, root.toString())
            .remove(KEY_ERROR)
            .apply()
    }

    fun loadSnapshot(context: Context): WeatherSnapshot? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_JSON, null) ?: return null
        return try {
            val root = JSONObject(raw)
            val arr = root.getJSONArray("hours")
            val hours = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        HourlyForecast(
                            epochMillis = o.getLong("epochMillis"),
                            tempF = o.getInt("tempF"),
                            precipPct = o.getInt("precipPct"),
                            condition = SkyCondition.valueOf(o.getString("condition")),
                            shortForecast = o.getString("shortForecast")
                        )
                    )
                }
            }
            WeatherSnapshot(
                fetchedAtMillis = root.getLong("fetchedAtMillis"),
                locationLabel = root.optString("locationLabel", ""),
                currentTempF = root.getInt("currentTempF"),
                currentCondition = root.getString("currentCondition"),
                currentSky = SkyCondition.valueOf(root.getString("currentSky")),
                highF = root.getInt("highF"),
                lowF = root.getInt("lowF"),
                hours = hours
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveError(context: Context, message: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ERROR, message)
            .apply()
    }

    fun loadError(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ERROR, null)

    fun saveGridCache(context: Context, lat: Double, lon: Double, hourlyUrl: String, cityLabel: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_GRID_LAT, lat.toFloat())
            .putFloat(KEY_GRID_LON, lon.toFloat())
            .putString(KEY_HOURLY_URL, hourlyUrl)
            .putString(KEY_CITY_LABEL, cityLabel)
            .apply()
    }

    fun loadCachedGrid(context: Context, lat: Double, lon: Double): Pair<String, String>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_HOURLY_URL, null) ?: return null
        val cachedLat = prefs.getFloat(KEY_GRID_LAT, Float.NaN)
        val cachedLon = prefs.getFloat(KEY_GRID_LON, Float.NaN)
        if (cachedLat.isNaN() || cachedLon.isNaN()) return null
        // Reuse grid URL if within ~0.025 degrees (~2.5 km)
        if (kotlin.math.abs(cachedLat - lat) < 0.025 && kotlin.math.abs(cachedLon - lon) < 0.025) {
            return url to (prefs.getString(KEY_CITY_LABEL, "") ?: "")
        }
        return null
    }
}
