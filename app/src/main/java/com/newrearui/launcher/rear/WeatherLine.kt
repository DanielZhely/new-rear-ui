package com.newrearui.launcher.rear

import com.newrearui.launcher.data.WeatherReading

/**
 * The words and the glyph of the weather line, kept out of the view so they can be
 * tested without a canvas. Layout numbers live here too, beside the clock's, because
 * the line sits under the date and is measured against it.
 */
object WeatherLine {
    /**
     * Under the date text, and stopping short of the unlock slider.
     *
     * At the default size, the card starts at 384 (the baseline less 26 and its padding)
     * and ends at 445 when the place caption is present. The slider's band starts at 476
     * — see markRegion — leaving it clear on the digital face. The analog face positions
     * the reading inside that band instead.
     *
     * That clearance is the READING's alone. Once the place moved onto its own line the
     * card grew down into the slider's band anyway — see PLACE_BASELINE, and the fade in
     * drawWeatherLine that settles it.
     */
    // At the default font scale, its card begins six pixels below the date's padded line.
    const val BASELINE = 416f
    const val ICON_GAP = 8f
    /**
     * The place is a caption under the reading, not a suffix beside it: at 11 px beside
     * the line it could not be read from arm's length. 16 is the notification body size,
     * which is what a caption on this page already is.
     */
    const val PLACE_SIZE = 16f
    /**
     * Under the reading's baseline (416) by one caption line. The glass card then ends at
     * 445, above the unlock slider's band (top 476); the analog face places the block
     * inside that band instead of moving the clock and date: see drawWeatherLine.
     */
    const val PLACE_BASELINE = 439f

    /** Whole degrees, in Fahrenheit when [fahrenheit]; the readings themselves are always Celsius. */
    fun temperature(reading: WeatherReading, fahrenheit: Boolean = false): String {
        val t = if (fahrenheit) reading.temperatureC * 9f / 5f + 32f else reading.temperatureC
        return "${Math.round(t)}°"
    }

    /** The separator and the word, apart from the figure: the line draws them in two inks. */
    fun words(reading: WeatherReading): String = " · ${reading.condition.word}"

    fun text(reading: WeatherReading, fahrenheit: Boolean = false): String = temperature(reading, fahrenheit) + words(reading)

    /** The reading names its icon; the panel owns the objects. Unknown names get a cloud. */
    fun icon(name: String): PanelIcons.Icon = when (name) {
        "SUN" -> PanelIcons.SUN
        "MOON" -> PanelIcons.MOON
        "PARTLY" -> PanelIcons.PARTLY
        "CLOUD" -> PanelIcons.CLOUD
        "FOG" -> PanelIcons.FOG
        "RAIN" -> PanelIcons.RAIN
        "SNOW" -> PanelIcons.SNOW
        "THUNDER" -> PanelIcons.THUNDER
        else -> PanelIcons.CLOUD
    }
}
