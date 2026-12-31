package com.watchface.merrysky

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.coroutines.resume

class NoaaWeatherRepository(private val context: Context) {

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }

    suspend fun refresh(): Result<WeatherSnapshot> = withContext(Dispatchers.IO) {
        if (!hasLocationPermission()) {
            val msg = "Location permission needed"
            WeatherStorage.saveError(context, msg)
            return@withContext Result.failure(IllegalStateException(msg))
        }

        val location = getBestLocation()
        if (location == null) {
            val msg = "Waiting for GPS fix"
            WeatherStorage.saveError(context, msg)
            return@withContext Result.failure(IllegalStateException(msg))
        }

        return@withContext try {
            val lat = String.format(Locale.US, "%.4f", location.latitude).toDouble()
            val lon = String.format(Locale.US, "%.4f", location.longitude).toDouble()

            val cachedGrid = WeatherStorage.loadCachedGrid(context, lat, lon)
            val (hourlyUrl, cityLabel) = if (cachedGrid != null) {
                cachedGrid
            } else {
                val pointsJson = httpGetJson("https://api.weather.gov/points/$lat,$lon")
                val props = pointsJson.getJSONObject("properties")
                val url = props.getString("forecastHourly")
                val rel = props.optJSONObject("relativeLocation")?.optJSONObject("properties")
                val city = rel?.optString("city", "") ?: ""
                val state = rel?.optString("state", "") ?: ""
                val label = listOf(city, state).filter { it.isNotBlank() }.joinToString(", ")
                WeatherStorage.saveGridCache(context, lat, lon, url, label)
                url to label
            }

            val hourlyJson = httpGetJson(hourlyUrl)
            val periods = hourlyJson.getJSONObject("properties").getJSONArray("periods")
            val parsedHours = buildList {
                val count = minOf(periods.length(), 30)
                for (i in 0 until count) {
                    val p = periods.getJSONObject(i)
                    val startIso = p.getString("startTime")
                    val epochMs = OffsetDateTime.parse(startIso).toInstant().toEpochMilli()
                    val temp = p.getInt("temperature")
                    val unit = p.optString("temperatureUnit", "F")
                    val tempF = if (unit == "C") ((temp * 9.0 / 5.0) + 32).toInt() else temp
                    val probObj = p.optJSONObject("probabilityOfPrecipitation")
                    val precipPct = if (probObj != null && !probObj.isNull("value")) {
                        probObj.optInt("value", 0).coerceIn(0, 100)
                    } else 0
                    val shortFc = p.optString("shortForecast", "Clear")
                    add(
                        HourlyForecast(
                            epochMillis = epochMs,
                            tempF = tempF,
                            precipPct = precipPct,
                            condition = SkyCondition.fromForecast(shortFc),
                            shortForecast = shortFc
                        )
                    )
                }
            }

            if (parsedHours.isEmpty()) {
                error("Empty NOAA hourly forecast")
            }

            val next24 = parsedHours.take(24)
            val current = next24.first()
            val highF = next24.maxOf { it.tempF }
            val lowF = next24.minOf { it.tempF }

            val snapshot = WeatherSnapshot(
                fetchedAtMillis = System.currentTimeMillis(),
                locationLabel = cityLabel,
                currentTempF = current.tempF,
                currentCondition = shortenCondition(current.shortForecast),
                currentSky = current.condition,
                highF = highF,
                lowF = lowF,
                hours = parsedHours
            )
            WeatherStorage.saveSnapshot(context, snapshot)
            Result.success(snapshot)
        } catch (e: Exception) {
            val msg = e.message ?: "NOAA fetch failed"
            WeatherStorage.saveError(context, msg)
            Result.failure(e)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun getBestLocation(): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        val lastKnown = providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }

        val thirtyMinutesMs = 30 * 60 * 1000L
        if (lastKnown != null && (System.currentTimeMillis() - lastKnown.time) < thirtyMinutesMs) {
            return lastKnown
        }

        val activeProvider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return lastKnown
        }

        val fresh = withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                try {
                    lm.getCurrentLocation(
                        activeProvider,
                        signal,
                        context.mainExecutor
                    ) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        return fresh ?: lastKnown
    }

    private fun httpGetJson(urlString: String): JSONObject {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "MerrySkyWearOS/1.0 (https://weather.gov)")
            setRequestProperty("Accept", "application/geo+json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                error("HTTP $code from NOAA")
            }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun shortenCondition(raw: String): String {
        val s = raw.trim()
        return when {
            s.contains("Thunderstorm", ignoreCase = true) -> "T-Storms"
            s.contains("Partly Cloudy", ignoreCase = true) -> "Ptly Cloudy"
            s.contains("Mostly Cloudy", ignoreCase = true) -> "Mstly Cloudy"
            s.contains("Mostly Clear", ignoreCase = true) -> "Mstly Clear"
            s.contains("Mostly Sunny", ignoreCase = true) -> "Mstly Sunny"
            s.contains("Light Rain", ignoreCase = true) -> "Light Rain"
            s.contains("Light Snow", ignoreCase = true) -> "Light Snow"
            s.length > 13 -> s.take(12) + "…"
            else -> s
        }
    }
}
