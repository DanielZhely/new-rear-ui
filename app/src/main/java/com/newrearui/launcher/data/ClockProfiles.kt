package com.newrearui.launcher.data

import kotlinx.serialization.Serializable

/** Only Clock-tab controls travel with a profile. Fonts, wallpapers and security remain global. */
@Serializable
data class ClockLayout(
    val clockFace: String = PanelConfig.FACE_DIGITAL,
    val aodClockFace: String? = null,
    val infoClock: Boolean? = null,
    val infoClockColor: Int? = null,
    val clockSeconds: Boolean = true,
    val clock12h: Boolean? = null,
    val clockVertical: Boolean = false,
    val verticalClockX: Float = 0.5f,
    val clockDualGlassOpacity: Float = 0.30f,
    val clockScale: Float = 1f,
    val clockOffsetX: Float = 0f,
    val clockOffsetY: Float = 0f,
    val clockRotation: Float = 0f,
    val infoBattery: Boolean? = null,
    val infoBatteryColor: Int? = null,
    val batteryScale: Float = 1f,
    val batteryOffsetX: Float = 0f,
    val batteryOffsetY: Float = 0f,
    val batteryRotation: Float = 0f,
    val batteryPercentExternal: Boolean = false,
    val batteryPctScale: Float = 1f,
    val batteryPctOffsetX: Float = 0f,
    val batteryPctOffsetY: Float = 0f,
    val batteryPctRotation: Float = 0f,
    val infoDate: Boolean? = null,
    val infoDateColor: Int? = null,
    val dateScale: Float = 1f,
    val dateOffsetX: Float = 0f,
    val dateOffsetY: Float = 0f,
    val dateRotation: Float = 0f,
    val showCameraInfo: Boolean = false,
    val cameraInfoColor: Int? = null,
    val cameraScale: Float = 1f,
    val cameraOffsetX: Float = 0f,
    val cameraOffsetY: Float = 0f,
    val cameraRotation: Float = 0f,
) {
    fun applyTo(current: PanelConfig): PanelConfig = current.copy(
        clockFace = clockFace,
        aodClockFace = aodClockFace,
        infoClock = infoClock,
        infoClockColor = infoClockColor,
        clockSeconds = clockSeconds,
        clock12h = clock12h,
        clockVertical = clockVertical,
        verticalClockX = verticalClockX,
        clockDualGlassOpacity = clockDualGlassOpacity,
        clockScale = clockScale,
        clockOffsetX = clockOffsetX,
        clockOffsetY = clockOffsetY,
        clockRotation = clockRotation,
        infoBattery = infoBattery,
        infoBatteryColor = infoBatteryColor,
        batteryScale = batteryScale,
        batteryOffsetX = batteryOffsetX,
        batteryOffsetY = batteryOffsetY,
        batteryRotation = batteryRotation,
        batteryPercentExternal = batteryPercentExternal,
        batteryPctScale = batteryPctScale,
        batteryPctOffsetX = batteryPctOffsetX,
        batteryPctOffsetY = batteryPctOffsetY,
        batteryPctRotation = batteryPctRotation,
        infoDate = infoDate,
        infoDateColor = infoDateColor,
        dateScale = dateScale,
        dateOffsetX = dateOffsetX,
        dateOffsetY = dateOffsetY,
        dateRotation = dateRotation,
        showCameraInfo = showCameraInfo,
        cameraInfoColor = cameraInfoColor,
        cameraScale = cameraScale,
        cameraOffsetX = cameraOffsetX,
        cameraOffsetY = cameraOffsetY,
        cameraRotation = cameraRotation,
    )

    companion object {
        fun from(c: PanelConfig) = ClockLayout(
            clockFace = c.clockFace,
            aodClockFace = c.aodClockFace,
            infoClock = c.infoClock,
            infoClockColor = c.infoClockColor,
            clockSeconds = c.clockSeconds,
            clock12h = c.clock12h,
            clockVertical = c.clockVertical,
            verticalClockX = c.verticalClockX,
            clockDualGlassOpacity = c.clockDualGlassOpacity,
            clockScale = c.clockScale,
            clockOffsetX = c.clockOffsetX,
            clockOffsetY = c.clockOffsetY,
            clockRotation = c.clockRotation,
            infoBattery = c.infoBattery,
            infoBatteryColor = c.infoBatteryColor,
            batteryScale = c.batteryScale,
            batteryOffsetX = c.batteryOffsetX,
            batteryOffsetY = c.batteryOffsetY,
            batteryRotation = c.batteryRotation,
            batteryPercentExternal = c.batteryPercentExternal,
            batteryPctScale = c.batteryPctScale,
            batteryPctOffsetX = c.batteryPctOffsetX,
            batteryPctOffsetY = c.batteryPctOffsetY,
            batteryPctRotation = c.batteryPctRotation,
            infoDate = c.infoDate,
            infoDateColor = c.infoDateColor,
            dateScale = c.dateScale,
            dateOffsetX = c.dateOffsetX,
            dateOffsetY = c.dateOffsetY,
            dateRotation = c.dateRotation,
            showCameraInfo = c.showCameraInfo,
            cameraInfoColor = c.cameraInfoColor,
            cameraScale = c.cameraScale,
            cameraOffsetX = c.cameraOffsetX,
            cameraOffsetY = c.cameraOffsetY,
            cameraRotation = c.cameraRotation,
        )
    }
}

@Serializable
data class ClockProfile(
    val name: String,
    val description: String = "",
    // The active layout lives in PanelConfig itself so every existing editor saves to it.
    val layout: ClockLayout? = null,
)

@Serializable
data class ClockProfiles(
    val active: Int = 0,
    val entries: List<ClockProfile> = listOf(ClockProfile("Default")),
) {
    fun sanitized(): ClockProfiles {
        if (this === DEFAULT || entries.isEmpty()) return DEFAULT
        val selected = active.coerceIn(0, minOf(entries.size, LIMIT) - 1)
        val clean = entries.take(LIMIT).mapIndexed { index, profile ->
            profile.copy(
                name = profile.name.clean(NAME_LIMIT).ifBlank { "Clock ${index + 1}" },
                description = profile.description.clean(DESCRIPTION_LIMIT),
                layout = if (index == selected) null else profile.layout ?: ClockLayout(),
            )
        }
        return if (active == selected && entries == clean) this else ClockProfiles(selected, clean)
    }

    private fun String.clean(limit: Int) = trim().replace('\n', ' ').replace('\r', ' ')
        .take(limit).dropLastWhile { it.isHighSurrogate() }.trimEnd()

    fun nameAvailable(name: String, except: Int = -1): Boolean {
        val clean = name.clean(NAME_LIMIT)
        return clean.isNotBlank() && entries.indices.none { it != except && entries[it].name.equals(clean, true) }
    }

    companion object {
        const val NAME_LIMIT = 40
        const val DESCRIPTION_LIMIT = 140
        const val LIMIT = 64
        val DEFAULT = ClockProfiles()
    }
}

/** Save the outgoing layout and activate the incoming layout in one ConfigStore update. */
fun PanelConfig.selectClockProfile(index: Int): PanelConfig {
    val profiles = clockProfiles
    if (index !in profiles.entries.indices || index == profiles.active) return this
    val target = profiles.entries[index].layout ?: return this
    val updated = profiles.entries.toMutableList()
    updated[profiles.active] = updated[profiles.active].copy(layout = ClockLayout.from(this))
    updated[index] = updated[index].copy(layout = null)
    return target.applyTo(this).copy(clockProfiles = ClockProfiles(index, updated)).sanitized()
}

fun PanelConfig.addClockProfile(name: String, description: String): PanelConfig {
    val profiles = clockProfiles
    if (profiles.entries.size >= ClockProfiles.LIMIT || !profiles.nameAvailable(name)) return this
    val updated = profiles.entries.toMutableList()
    updated[profiles.active] = updated[profiles.active].copy(layout = ClockLayout.from(this))
    updated.add(ClockProfile(name, description))
    return copy(clockProfiles = ClockProfiles(updated.lastIndex, updated).sanitized())
}

fun PanelConfig.editClockProfile(index: Int, name: String, description: String): PanelConfig {
    val profiles = clockProfiles
    if (index !in profiles.entries.indices || !profiles.nameAvailable(name, index)) return this
    val updated = profiles.entries.toMutableList()
    updated[index] = updated[index].copy(name = name, description = description)
    return copy(clockProfiles = profiles.copy(entries = updated).sanitized())
}

fun PanelConfig.removeClockProfile(index: Int): PanelConfig {
    val profiles = clockProfiles
    if (profiles.entries.size <= 1 || index !in profiles.entries.indices) return this
    val updated = profiles.entries.toMutableList()
    updated.removeAt(index)
    val next = when {
        profiles.active > index -> profiles.active - 1
        profiles.active < index -> profiles.active
        else -> index.coerceAtMost(updated.lastIndex)
    }
    val config = if (index == profiles.active) updated[next].layout?.applyTo(this) ?: return this else this
    updated[next] = updated[next].copy(layout = null)
    return config.copy(clockProfiles = ClockProfiles(next, updated)).sanitized()
}
