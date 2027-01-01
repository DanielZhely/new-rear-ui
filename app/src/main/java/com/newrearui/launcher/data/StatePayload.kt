package com.newrearui.launcher.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Broadcast wire format. Carries the local refresh time, the weather reading, and —
 * inside config — the coordinates and place the user typed. Never a token.
 *
 * kotlinx.serialization, not org.json: org.json is a stub in local JVM unit tests
 * and throws "not mocked". See Global Constraints.
 */
/**
 * Everything the rear process needs, in one object.
 *
 * State and config travel together because they ARRIVE together — the panel is
 * relaunched constantly and gets both in its launch intent. Two channels would let a
 * respawned panel draw one poll's numbers with another edit's colours.
 */
data class PanelPayload(
    val state: PanelState,
    val config: PanelConfig = PanelConfig.DEFAULT,
    /** The last weather reading, or null when there has been none. Crosses as a fact. */
    val weather: WeatherReading? = null,
)

object StatePayload {

    fun encode(
        state: PanelState,
        config: PanelConfig = PanelConfig.DEFAULT,
        weather: WeatherReading? = null,
    ): String = buildJsonObject {
        put("fetchedAt", state.fetchedAt)
        // "auto" degrees are settled here, in the app, whose locale is the user's; the back's
        // shell process may not share it.
        // The rear receives the active clock fields only. Names, descriptions and saved
        // layouts are editor data and would otherwise cross Binder on every slider tick.
        val crossing = config.copy(
            temperatureUnit = TemperatureUnit.resolve(config.temperatureUnit),
            clockProfiles = ClockProfiles.DEFAULT,
        ).sanitized()
        put("config", Json.parseToJsonElement(PanelConfig.encode(crossing)))
        if (weather != null && weather.temperatureC.isFinite()) {
            putJsonObject("weather") {
                put("temperatureC", weather.temperatureC)
                put("code", weather.code)
                put("isDay", weather.isDay)
                put("place", weather.place)
                put("fetchedAt", weather.fetchedAt)
                weather.highC?.takeIf { it.isFinite() }?.let { put("highC", it) }
                weather.lowC?.takeIf { it.isFinite() }?.let { put("lowC", it) }
                weather.feelsLikeC?.takeIf { it.isFinite() }?.let { put("feelsLikeC", it) }
                weather.humidityPct?.let { put("humidityPct", it.coerceIn(0, 100)) }
                weather.windKmh?.takeIf { it.isFinite() }?.let { put("windKmh", it.coerceAtLeast(0f)) }
                weather.pressureHpa?.takeIf { it > 0 }?.let { put("pressureHpa", it) }
                val finiteHourly = weather.hourly.filter { it.temperatureC.isFinite() }
                if (finiteHourly.isNotEmpty()) {
                    putJsonArray("hourly") {
                        for (h in finiteHourly) {
                            addJsonObject {
                                put("t", h.hourLabel)
                                put("c", h.temperatureC)
                                put("w", h.code)
                                put("d", h.isDay)
                            }
                        }
                    }
                }
            }
        }
    }.toString()

    /** True when [json] is an object carrying its own config, not a state-only stub. */
    fun carriesConfig(json: String): Boolean = try {
        (Json.parseToJsonElement(json) as? JsonObject)?.containsKey("config") == true
    } catch (_: Exception) {
        false
    }

    fun decode(json: String): PanelPayload = try {
        val root = Json.parseToJsonElement(json) as? JsonObject ?: return PanelPayload(PanelState.EMPTY)
        val weather = (root["weather"] as? JsonObject)?.let { w ->
            val t = w.finiteFloat("temperatureC")
            val code = (w["code"] as? JsonPrimitive)?.intOrNull
            if (t == null || code == null) null
            else WeatherReading(
                t, code,
                (w["isDay"] as? JsonPrimitive)?.booleanOrNull ?: true,
                w.str("place").orEmpty(),
                (w["fetchedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
                highC = w.finiteFloat("highC"),
                lowC = w.finiteFloat("lowC"),
                feelsLikeC = w.finiteFloat("feelsLikeC"),
                humidityPct = (w["humidityPct"] as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100),
                windKmh = w.finiteFloat("windKmh")?.coerceAtLeast(0f),
                pressureHpa = (w["pressureHpa"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
                hourly = (w["hourly"] as? JsonArray)?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val hl = o.str("t") ?: return@mapNotNull null
                    val ht = o.finiteFloat("c") ?: return@mapNotNull null
                    val hc = (o["w"] as? JsonPrimitive)?.intOrNull ?: code
                    val hd = (o["d"] as? JsonPrimitive)?.booleanOrNull ?: true
                    HourlyForecast(hl, ht, hc, hd)
                } ?: emptyList(),
            )
        }
        PanelPayload(
            PanelState((root["fetchedAt"] as? JsonPrimitive)?.longOrNull ?: 0L),
            PanelConfig.decode(root["config"]?.toString()),
            weather,
        )
    } catch (_: Exception) {
        PanelPayload(PanelState.EMPTY)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.finiteFloat(key: String): Float? =
        (this[key] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }
}
