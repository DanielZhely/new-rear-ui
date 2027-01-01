package com.newrearui.launcher.data

import kotlinx.serialization.json.*

/** One-way upgrade inputs. New components and newly written settings use the current names. */
object UpgradeIdentity {
    const val PREVIOUS_DENSITY_MARKER = "aiusage_rear_density"
    private val PREVIOUS_DEFAULT_TITLES = setOf("CLAUDE USAGE", "NEW REAR UI", "LUMINABACK")

    fun title(value: String): String =
        if (value in PREVIOUS_DEFAULT_TITLES) "TERGOUI" else value

    /** Retain the ambient artwork colour while removing the obsolete account schema. */
    fun config(raw: String): String {
        if ("\"ambientBodyColor\"" in raw || "\"accounts\"" !in raw) return raw
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return raw
        if ("ambientBodyColor" in root) return raw
        val styles = root["accounts"] as? JsonArray ?: return raw
        val order = root["accountOrder"] as? JsonArray
        val index = order?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            ?.firstOrNull { it in styles.indices } ?: 0
        val color = (styles.getOrNull(index) as? JsonObject)?.get("mascotBody")
            as? JsonPrimitive ?: return raw
        if (color.intOrNull == null) return raw
        return JsonObject(root - "accounts" - "accountOrder" + ("ambientBodyColor" to color)).toString()
    }

    /** Only access already granted to this app's own listener may be transferred. */
    fun previousListener(granted: String, packageName: String, current: String): String? {
        val components = granted.trim().split(':').map { it.trim() }.filter { it.isNotBlank() }
        val normalizedCurrent = normalizeComponent(packageName, current)
        if (components.any { normalizeComponent(packageName, it) == normalizedCurrent }) return null
        return components.firstOrNull {
            it.substringBefore('/') == packageName && it.substringAfter('/', "").endsWith(".NotificationRelay")
        }
    }

    private fun normalizeComponent(packageName: String, component: String): String {
        val pkg = component.substringBefore('/')
        val cls = component.substringAfter('/', "")
        return if (pkg == packageName && cls.startsWith(".")) "$pkg/$packageName$cls" else component
    }

    /** Keep an already-added tile in the same position after a component rename. */
    fun tiles(value: String, packageName: String, current: String): String =
        value.trim().split(',').joinToString(",") { raw ->
            val tile = raw.trim()
            val component = tile.removePrefix("custom(").removeSuffix(")")
            if (tile.startsWith("custom(") && tile.endsWith(")") &&
                component.substringBefore('/') == packageName &&
                component.substringAfter('/', "").endsWith(".PortalTileService")) {
                "custom($current)"
            } else tile
        }
}
