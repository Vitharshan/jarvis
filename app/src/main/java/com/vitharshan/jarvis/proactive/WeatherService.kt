package com.vitharshan.jarvis.proactive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.vitharshan.jarvis.ai.getJson
import com.vitharshan.jarvis.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class Hour(val time: Long, val tempC: Double, val prob: Int, val precip: Double, val code: Int)
data class Day(val time: Long, val code: Int, val maxC: Double, val minC: Double, val prob: Int, val sumMm: Double, val uv: Double)

data class WeatherSnapshot(
    val place: String,
    val fetchedAt: Long,
    val tempC: Double,
    val feelsC: Double,
    val humidity: Int,
    val code: Int,
    val windKmh: Double,
    val precipNow: Double,
    val hourly: List<Hour>,
    val daily: List<Day>,
    val minutely: List<Pair<Long, Double>>,
)

/** Free weather from Open-Meteo (no key needed). */
class WeatherService(private val ctx: Context, private val http: OkHttpClient, private val prefs: Prefs) {

    @Volatile var last: WeatherSnapshot? = null
        private set

    /** Weather for where the phone is (or the home city), cached for [maxAgeMin] minutes. */
    suspend fun current(maxAgeMin: Int = 20): WeatherSnapshot? {
        val cached = last
        if (cached != null && System.currentTimeMillis() - cached.fetchedAt < maxAgeMin * 60_000L) return cached
        return try {
            val loc = lastLocation()
            val snap = if (loc != null) fetch(loc.latitude, loc.longitude, placeName(loc) ?: prefs.homeCity)
            else fetch(prefs.homeLat.toDouble(), prefs.homeLon.toDouble(), prefs.homeCity)
            last = snap
            snap
        } catch (e: Exception) {
            cached
        }
    }

    suspend fun forPlace(name: String): WeatherSnapshot? {
        val g = geocode(name) ?: return null
        return fetch(g.second, g.third, g.first)
    }

    suspend fun fetch(lat: Double, lon: Double, place: String): WeatherSnapshot {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m" +
            "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code" +
            "&minutely_15=precipitation" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,uv_index_max" +
            "&timezone=auto&timeformat=unixtime&forecast_days=3"
        val j = http.getJson(url)
        val cur = j.getJSONObject("current")
        val h = j.optJSONObject("hourly")
        val hourly = mutableListOf<Hour>()
        if (h != null) {
            val t = h.getJSONArray("time")
            for (i in 0 until t.length()) {
                hourly += Hour(
                    t.getLong(i), num(h, "temperature_2m", i), num(h, "precipitation_probability", i).roundToInt(),
                    num(h, "precipitation", i), num(h, "weather_code", i).toInt()
                )
            }
        }
        val m = j.optJSONObject("minutely_15")
        val minutely = mutableListOf<Pair<Long, Double>>()
        if (m != null) {
            val t = m.getJSONArray("time")
            for (i in 0 until t.length()) minutely += t.getLong(i) to num(m, "precipitation", i)
        }
        val d = j.optJSONObject("daily")
        val daily = mutableListOf<Day>()
        if (d != null) {
            val t = d.getJSONArray("time")
            for (i in 0 until t.length()) {
                daily += Day(
                    t.getLong(i), num(d, "weather_code", i).toInt(), num(d, "temperature_2m_max", i),
                    num(d, "temperature_2m_min", i), num(d, "precipitation_probability_max", i).roundToInt(),
                    num(d, "precipitation_sum", i), num(d, "uv_index_max", i)
                )
            }
        }
        return WeatherSnapshot(
            place, System.currentTimeMillis(),
            cur.optDouble("temperature_2m", 0.0), cur.optDouble("apparent_temperature", 0.0),
            cur.optDouble("relative_humidity_2m", 0.0).roundToInt(), cur.optInt("weather_code", 0),
            cur.optDouble("wind_speed_10m", 0.0), cur.optDouble("precipitation", 0.0),
            hourly, daily, minutely
        )
    }

    private fun num(o: JSONObject, key: String, i: Int): Double {
        val a: JSONArray = o.optJSONArray(key) ?: return 0.0
        return if (a.isNull(i)) 0.0 else a.optDouble(i, 0.0)
    }

    /** Returns (name, lat, lon) for a city name. */
    suspend fun geocode(name: String): Triple<String, Double, Double>? = try {
        val q = URLEncoder.encode(name.trim(), "UTF-8")
        val j = http.getJson("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=en&format=json")
        val r = j.optJSONArray("results")?.optJSONObject(0)
        if (r == null) null else Triple(
            listOf(r.optString("name"), r.optString("country")).filter { it.isNotBlank() }.joinToString(", "),
            r.getDouble("latitude"), r.getDouble("longitude")
        )
    } catch (e: Exception) {
        null
    }

    @SuppressLint("MissingPermission")
    fun lastLocation(): Location? {
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try {
            lm.getProviders(true).mapNotNull {
                try { lm.getLastKnownLocation(it) } catch (e: Exception) { null }
            }.maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun placeName(loc: Location): String? = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val a = Geocoder(ctx, Locale.ENGLISH).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
            a?.locality ?: a?.subAdminArea ?: a?.adminArea
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private val RAIN_CODES = setOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99)

        fun isRaining(s: WeatherSnapshot) = s.precipNow >= 0.1 || s.code in RAIN_CODES

        /** Minutes until rain is likely to start in the next ~2.5 hours, or null. */
        fun minutesUntilRain(s: WeatherSnapshot): Int? {
            if (isRaining(s)) return null
            val now = System.currentTimeMillis() / 1000
            for ((t, p) in s.minutely) {
                if (t > now && t <= now + 150 * 60 && p >= 0.2) {
                    val hourProb = s.hourly.firstOrNull { t >= it.time && t < it.time + 3600 }?.prob ?: 100
                    if (hourProb >= 40) return ((t - now) / 60).toInt()
                }
            }
            for (h in s.hourly) {
                if (h.time > now - 1800 && h.time <= now + 2 * 3600 && h.prob >= 65 && h.precip >= 0.3) {
                    return maxOf(0, ((h.time - now) / 60).toInt())
                }
            }
            return null
        }

        fun describe(code: Int): String = when (code) {
            0 -> "clear sky"
            1 -> "mainly clear"
            2 -> "partly cloudy"
            3 -> "overcast"
            45, 48 -> "foggy"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing drizzle"
            61 -> "light rain"
            63 -> "rain"
            65 -> "heavy rain"
            66, 67 -> "freezing rain"
            71, 73, 75, 77 -> "snow"
            80 -> "light showers"
            81 -> "showers"
            82 -> "violent showers"
            85, 86 -> "snow showers"
            95 -> "thunderstorms"
            96, 99 -> "thunderstorms with hail"
            else -> "mixed conditions"
        }

        fun rainChanceNextHours(s: WeatherSnapshot, hours: Int): Int {
            val now = System.currentTimeMillis() / 1000
            return s.hourly.filter { it.time >= now - 3600 && it.time <= now + hours * 3600 }.maxOfOrNull { it.prob } ?: 0
        }

        fun summary(s: WeatherSnapshot): String =
            "${s.place}: ${s.tempC.roundToInt()}°C (feels ${s.feelsC.roundToInt()}°C), ${describe(s.code)}, " +
                "humidity ${s.humidity}%, rain chance next 3h ${rainChanceNextHours(s, 3)}%"

        fun toJson(s: WeatherSnapshot): JSONObject {
            val now = System.currentTimeMillis() / 1000
            val hf = SimpleDateFormat("HH:mm", Locale.ENGLISH)
            val df = SimpleDateFormat("EEEE d MMM", Locale.ENGLISH)
            val hours = JSONArray()
            s.hourly.filter { it.time >= now - 1800 }.take(12).forEach {
                hours.put(JSONObject().put("time", hf.format(Date(it.time * 1000))).put("temp_c", it.tempC.roundToInt())
                    .put("rain_chance", it.prob).put("rain_mm", it.precip).put("sky", describe(it.code)))
            }
            val days = JSONArray()
            s.daily.forEach {
                days.put(JSONObject().put("day", df.format(Date(it.time * 1000))).put("sky", describe(it.code))
                    .put("max_c", it.maxC.roundToInt()).put("min_c", it.minC.roundToInt())
                    .put("rain_chance", it.prob).put("rain_mm", it.sumMm).put("uv_max", it.uv))
            }
            return JSONObject()
                .put("place", s.place)
                .put("now", JSONObject().put("temp_c", s.tempC).put("feels_like_c", s.feelsC).put("humidity", s.humidity)
                    .put("sky", describe(s.code)).put("wind_kmh", s.windKmh).put("raining", isRaining(s)))
                .put("rain_starts_in_minutes", minutesUntilRain(s) ?: JSONObject.NULL)
                .put("next_hours", hours)
                .put("days", days)
        }
    }
}
