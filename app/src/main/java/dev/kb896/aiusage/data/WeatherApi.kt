package dev.kb896.aiusage.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Open-Meteo, for one current reading and for turning a typed place into coordinates.
 *
 * Free, no key, and the terms ask only for attribution, which the settings row gives.
 * Same shape as LyricsApi: a parsed value or null, and nothing thrown across the
 * boundary — a dead network on a screen nobody is looking at is not news.
 */
class WeatherApi(
    client: OkHttpClient,
    private val forecastUrl: HttpUrl = "https://api.open-meteo.com/".toHttpUrl(),
    private val geocodeUrl: HttpUrl = "https://geocoding-api.open-meteo.com/".toHttpUrl(),
) {
    /** Ten seconds all in: a slow answer is worth exactly as much as none. */
    private val client = client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    data class Place(val label: String, val latitude: Double, val longitude: Double)

    /**
     * A coordinate as it leaves the phone: two decimals, about a kilometre (1.1 km of
     * latitude, less of longitude away from the equator). The weather is the same a street
     * away, and the device's own location, sent every few minutes, says no more than the
     * neighbourhood. The owner's call, 2026-10-30.
     */
    private fun nearKm(degrees: Double): String =
        java.math.BigDecimal(degrees).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private var cachedReverseKey: String = ""
    private var cachedReverseCity: String = ""
    private var cachedIpPlace: Place? = null
    private var cachedIpAtMs: Long = 0L

    /** Zero-permission coarse city lookup by IP so fresh installs get the right city before GPS is granted. */
    fun ipLocation(): Place? {
        val now = System.currentTimeMillis()
        cachedIpPlace?.let { if (now - cachedIpAtMs < 10 * 60_000L && it.label.isNotBlank()) return it }
        if (forecastUrl.host != "api.open-meteo.com") return null

        // 1. Primary: ipwho.is (HTTPS, city-accurate for regional ISPs instead of capital HQ nodes).
        val whoBody = get("https://ipwho.is/".toHttpUrl())
        val whoPlace = whoBody?.let { body ->
            runCatching {
                val obj = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
                val ok = (obj["success"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
                if (!ok) return@runCatching null
                val lat = (obj["latitude"] as? JsonPrimitive)?.doubleOrNull ?: return@runCatching null
                val lon = (obj["longitude"] as? JsonPrimitive)?.doubleOrNull ?: return@runCatching null
                val city = (obj["city"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                    .ifBlank { (obj["region"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim() }
                if (city.isBlank()) return@runCatching null
                Place(city, lat, lon)
            }.getOrNull()
        }
        if (whoPlace != null) {
            cachedIpPlace = whoPlace
            cachedIpAtMs = now
            return whoPlace
        }

        // 2. Secondary: ipapi.co (HTTPS, accurate regional city).
        val apiCoBody = get("https://ipapi.co/json/".toHttpUrl())
        val apiCoPlace = apiCoBody?.let { body ->
            runCatching {
                val obj = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
                val lat = (obj["latitude"] as? JsonPrimitive)?.doubleOrNull ?: return@runCatching null
                val lon = (obj["longitude"] as? JsonPrimitive)?.doubleOrNull ?: return@runCatching null
                val city = (obj["city"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                    .ifBlank { (obj["region"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim() }
                if (city.isBlank()) return@runCatching null
                Place(city, lat, lon)
            }.getOrNull()
        }
        if (apiCoPlace != null) {
            cachedIpPlace = apiCoPlace
            cachedIpAtMs = now
            return apiCoPlace
        }

        // 3. Fallback: GeoJS.
        val body = get("https://get.geojs.io/v1/ip/geo.json".toHttpUrl()) ?: return null
        return runCatching {
            val obj = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
            val lat = (obj["latitude"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return@runCatching null
            val lon = (obj["longitude"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return@runCatching null
            val city = (obj["city"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                .ifBlank { (obj["region"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim() }
            Place(city, lat, lon).also {
                cachedIpPlace = it
                cachedIpAtMs = now
            }
        }.getOrNull()
    }

    private fun reverseGeocodeCity(latitude: Double, longitude: Double): String {
        if (forecastUrl.host != "api.open-meteo.com") return ""
        val key = "${nearKm(latitude)},${nearKm(longitude)}"
        if (key == cachedReverseKey && cachedReverseCity.isNotBlank()) return cachedReverseCity
        val url = "https://api.bigdatacloud.net/data/reverse-geocode-client".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", nearKm(latitude))
            .addQueryParameter("longitude", nearKm(longitude))
            .addQueryParameter("localityLanguage", "en")
            .build()
        val body = get(url) ?: return ""
        val city = runCatching {
            val obj = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching ""
            val loc = (obj["locality"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val c = (obj["city"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val sub = (obj["principalSubdivision"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            c.ifBlank { loc }.ifBlank { sub }
        }.getOrDefault("")
        if (city.isNotBlank()) {
            cachedReverseKey = key
            cachedReverseCity = city
        }
        return city
    }

    fun current(latitude: Double, longitude: Double, place: String, nowMs: Long): WeatherReading? {
        val url = forecastUrl.newBuilder()
            .addPathSegments("v1/forecast")
            .addQueryParameter("latitude", nearKm(latitude))
            .addQueryParameter("longitude", nearKm(longitude))
            .addQueryParameter("current", "temperature_2m,apparent_temperature,relative_humidity_2m,wind_speed_10m,surface_pressure,weather_code,is_day")
            .addQueryParameter("hourly", "temperature_2m,weather_code,is_day")
            .addQueryParameter("daily", "temperature_2m_max,temperature_2m_min")
            .addQueryParameter("forecast_days", "2")
            .addQueryParameter("timezone", "auto")
            .build()
        val body = get(url) ?: return null
        return try {
            val root = Json.parseToJsonElement(body) as? JsonObject ?: return null
            val cur = root["current"] as? JsonObject ?: return null
            val t = (cur["temperature_2m"] as? JsonPrimitive)?.floatOrNull ?: return null
            val code = (cur["weather_code"] as? JsonPrimitive)?.intOrNull ?: return null
            val day = ((cur["is_day"] as? JsonPrimitive)?.intOrNull ?: 1) != 0
            val curTime = (cur["time"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val feelsLike = (cur["apparent_temperature"] as? JsonPrimitive)?.floatOrNull
            val humidity = (cur["relative_humidity_2m"] as? JsonPrimitive)?.intOrNull
            val wind = (cur["wind_speed_10m"] as? JsonPrimitive)?.floatOrNull
            val pressure = (cur["surface_pressure"] as? JsonPrimitive)?.floatOrNull?.toInt()
            val daily = root["daily"] as? JsonObject
            val high = ((daily?.get("temperature_2m_max") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.floatOrNull
            val low = ((daily?.get("temperature_2m_min") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.floatOrNull
            val hourlyObj = root["hourly"] as? JsonObject
            val hTimes = hourlyObj?.get("time") as? JsonArray
            val hTemps = hourlyObj?.get("temperature_2m") as? JsonArray
            val hCodes = hourlyObj?.get("weather_code") as? JsonArray
            val hDays = hourlyObj?.get("is_day") as? JsonArray
            val hourly = buildList {
                if (hTimes != null && hTemps != null && hCodes != null) {
                    val count = minOf(hTimes.size, hTemps.size, hCodes.size)
                    for (i in 0 until count) {
                        val ts = (hTimes[i] as? JsonPrimitive)?.contentOrNull ?: continue
                        if (curTime.isNotEmpty() && ts <= curTime) continue
                        val ht = (hTemps[i] as? JsonPrimitive)?.floatOrNull ?: continue
                        val hc = (hCodes[i] as? JsonPrimitive)?.intOrNull ?: code
                        val hd = ((hDays?.getOrNull(i) as? JsonPrimitive)?.intOrNull ?: if (day) 1 else 0) != 0
                        val hhmm = ts.substringAfter('T', ts).take(5)
                        add(HourlyForecast(hhmm, ht, hc, hd))
                        if (size >= 4) break
                    }
                }
            }
            val resolvedPlace = if (place.isBlank() || place.equals("Here", ignoreCase = true) || place.equals("Local", ignoreCase = true)) {
                reverseGeocodeCity(latitude, longitude).ifBlank { place }
            } else {
                place
            }
            WeatherReading(
                temperatureC = t,
                code = code,
                isDay = day,
                place = resolvedPlace,
                fetchedAt = nowMs,
                highC = high,
                lowC = low,
                feelsLikeC = feelsLike,
                humidityPct = humidity,
                windKmh = wind,
                pressureHpa = pressure,
                hourly = hourly,
            )
        } catch (e: Exception) {
            null
        }
    }

    fun geocode(query: String): Place? {
        if (query.isBlank()) return null
        val url = geocodeUrl.newBuilder()
            .addPathSegments("v1/search")
            .addQueryParameter("name", query.trim())
            .addQueryParameter("count", "1")
            .addQueryParameter("language", "en")
            .addQueryParameter("format", "json")
            .build()
        val body = get(url) ?: return null
        return try {
            val first = ((Json.parseToJsonElement(body) as? JsonObject)?.get("results") as? JsonArray)
                ?.firstOrNull() as? JsonObject ?: return null
            val name = (first["name"] as? JsonPrimitive)?.contentOrNull ?: return null
            val country = (first["country"] as? JsonPrimitive)?.contentOrNull
            val lat = (first["latitude"] as? JsonPrimitive)?.doubleOrNull ?: return null
            val lon = (first["longitude"] as? JsonPrimitive)?.doubleOrNull ?: return null
            Place(if (country.isNullOrBlank()) name else "$name, $country", lat, lon)
        } catch (e: Exception) {
            null
        }
    }

    private fun get(url: HttpUrl): String? {
        val req = Request.Builder().url(url)
            .header("User-Agent", Agent.saying("rear panel weather"))
            .get().build()
        return try {
            client.newCall(req).execute().use { res -> if (!res.isSuccessful) null else res.body?.string() }
        } catch (e: IOException) { null } catch (e: IllegalStateException) { null }
    }
}
