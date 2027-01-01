package com.newrearui.launcher.ui

import com.newrearui.launcher.rear.WidgetId
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Relevance-ranked, typo-tolerant, and synonym-aware settings search engine for the front UI.
 */
object SettingsSearch {

    const val TAB_GENERAL = 0
    const val TAB_SCREENS = 1
    const val TAB_GLASS = 2
    const val TAB_CLOCK = 3
    const val TAB_MEDIA = 4
    const val TAB_PORTAL = 5
    const val TAB_AOD = 6
    const val TAB_WIDGETS = 7
    const val TAB_STATUS = 8

    data class Entry(
        val id: String,
        val tab: Int,
        val tabName: String,
        val sectionKey: String,
        val title: String,
        val summary: String,
        val keywords: List<String>,
        val concepts: List<String>,
        val primaryToggle: Boolean = false,
        val perElement: Boolean = false,
        val expandWidget: WidgetId? = null,
        val widgetSectionTab: Int? = null,
        val previewSurface: Int? = null,
    )

    data class Result(
        val entry: Entry,
        val score: Float,
    )

    data class SearchResponse(
        val results: List<Result>,
        val customizationIntent: Boolean,
    )

    private val NON_ALNUM = Regex("""[^a-z0-9\s]+""")
    private val WHITESPACE = Regex("""\s+""")
    private val REPEAT_LETTERS = Regex("""([a-z])\1{2,}""")
    private val CAMEL_SPLIT = Regex("""([a-z])([A-Z])""")

    private val CUSTOMIZATION_TERMS = setOf(
        "color", "colour", "colors", "colours", "white", "black", "blue", "pink", "purple",
        "red", "green", "amber", "orange", "gold", "silver", "swatch", "swatches",
        "tint", "ink", "paint", "recolor", "font", "typeface", "style", "blur", "blurry", "blurriness",
        "curve", "curved", "refract", "refraction", "prism", "dispersion", "rainbow", "chromatic",
        "opaque", "opaqueness", "solidness", "transparent", "transparency", "translucent", "frosted",
        "highlight", "edge", "outline", "rim", "border", "radius", "spacing", "gap", "size", "width",
        "dpi", "offset", "position", "pos", "align", "alignment", "left", "right", "center", "vertical",
        "stacked", "vinyl", "square", "dome", "sphere", "globe", "frame", "backdrop", "wallpaper",
        "shader", "silk", "bend", "metal", "gradient", "preset", "override", "custom",
    )

    private val ENABLE_TERMS = setOf(
        "enable", "disable", "on", "off", "toggle", "turn", "activate", "use", "start", "stop",
        "show", "hide", "allow", "grant", "setup", "open", "skip", "remove", "fix",
    )

    /** Bidirectional concept/slang/symptom expansion clusters mapped to canonical concept tags. */
    private val CONCEPT_TRIGGERS: Map<String, List<String>> = mapOf(
        "timeout" to listOf("screen off", "turn off", "turns off", "go dark", "goes dark", "black out", "shut off", "shut down", "dim fast", "sleep time", "stay on", "stay lit", "awake", "never sleep", "duration", "5s", "10s", "15s", "30s", "10m", "power save"),
        "aod" to listOf("always on", "alwayson", "aon", "flex mode", "idle screen", "standby", "ambient", "black screen clock", "always show"),
        "unlock_slider" to listOf("swipe to unlock", "unlock bar", "lock slider", "drag unlock", "skip lock", "skip slider", "bypass slider", "wake slider", "slide bar"),
        "pocket" to listOf("pocket", "bag", "trousers", "jeans", "pants", "proximity", "sensor covered", "blocked", "accidental touch", "cloth"),
        "flip" to listOf("flip", "face down", "upside down", "turn over", "table peek", "proximity"),
        "glass_material" to listOf("glass", "liquid", "frosted", "blur", "blurry", "blurriness", "transparent", "transparency", "translucent", "see through", "see thru", "clear", "crystal", "matte", "opaque", "opaqueness", "solidness", "curve", "refract", "refraction", "lens", "distortion", "prism", "chromatic", "rainbow", "dispersion", "edge", "outline", "rim", "highlight", "tint", "preset"),
        "design_theme" to listOf("theme", "design", "style", "look", "appearance", "skin", "aesthetic", "hyperos", "miuix", "material you", "monet", "dynamic color", "glass mode", "enable glass", "turn on glass"),
        "font" to listOf("font", "typeface", "typography", "lettering", "text style", "mono", "monospace", "departure", "outfit", "handwriting"),
        "wallpaper" to listOf("wallpaper", "background", "bg", "backdrop", "picture", "photo", "image", "crop", "pan", "zoom", "video", "mp4", "clip", "movie", "gif", "animation", "loop", "yoyo", "ping pong", "shader", "silk", "waves", "flow", "bends", "color bends", "liquid metal", "chrome", "silver", "gold", "stock", "gradient", "moving background", "live wallpaper"),
        "parallax" to listOf("parallax", "depth", "3d", "tilt", "gyro", "accelerometer", "motion", "scroll depth", "leaning"),
        "weather" to listOf("weather", "forecast", "temp", "temperature", "hot", "cold", "celsius", "fahrenheit", "degrees", "rain", "rainy", "snow", "storm", "thunder", "thunderstorm", "cloud", "sun", "city", "place", "location", "gps", "auto detect", "humidity", "wind", "pressure", "feels like", "sky"),
        "notifications" to listOf("notification", "notifications", "notif", "notifs", "alert", "alerts", "message", "messages", "msg", "txt", "popup", "pop up", "banner", "heads up", "toast", "mute", "silence app", "block app", "filter app", "sync", "dismiss", "privacy", "secret", "censor", "sensitive", "locked", "pull side", "swap pull"),
        "clock" to listOf("clock", "time", "watch", "hour", "hours", "minute", "seconds", "digital", "dial", "hands", "vertical", "stacked", "dual", "overlap", "horizontal", "position", "left right", "alignment", "12h", "24h", "am pm", "military"),
        "details" to listOf("date", "day", "calendar", "battery", "percent", "percentage", "inside battery", "outside battery", "quick camera"),
        "media" to listOf("media", "music", "audio", "song", "track", "spotify", "yt music", "player", "playback", "play", "pause", "skip", "volume", "vinyl", "record", "disc", "cd", "album", "cover", "art", "artwork", "auto switch", "lyrics", "karaoke", "words", "singing", "lrclib", "ring", "rings"),
        "apps_portal" to listOf("app drawer", "apps", "portal", "launcher", "drawer", "pin app", "pinned", "favorite apps", "grid", "dome", "3d ball", "sphere", "globe", "circle", "spacing", "icon size", "labels", "app names", "send to back", "qs tile", "quick settings tile"),
        "quick_settings" to listOf("control center", "qs", "quick settings", "tile", "tiles", "brightness", "flashlight", "torch", "dnd", "do not disturb", "silent", "ringer", "bluetooth", "wifi", "mobile data", "screenshot", "record", "recording"),
        "moments" to listOf("rear moments", "three finger", "3 finger", "screenshot swipe", "crop share", "send image"),
        "main_screens" to listOf("main screen", "screens", "home screen", "switcher", "carousel", "hold clock", "mi fitness", "fitness", "steps", "step counter", "pedometer", "walking", "exercise", "health", "goal", "bar chart"),
        "widgets" to listOf("widget", "widgets", "cards", "dock", "charging widget", "watt", "amp", "volt", "ma", "mv", "battery health", "cycles", "eta", "ram", "memory", "storage", "disk", "cpu", "uptime", "os version", "system monitor", "timer", "focus timer", "pomodoro", "countdown", "alarm", "note", "notes", "memo", "todo", "reminder", "counter", "tap counter", "date countdown"),
        "schedule_power" to listOf("schedule", "quiet hours", "night mode", "bedtime", "sleep window", "low battery", "battery saver", "cutoff", "dnd pause"),
        "system_repair" to listOf("shizuku", "adb", "command", "broken", "not working", "blank", "doesnt work", "xiaomi", "subscreencenter", "permission", "setup", "battery optimization", "autostart", "backup", "export", "import", "json", "save", "restore", "reset", "factory", "wipe", "update", "version", "changelog", "github", "download", "apk", "credits", "tiktok", "daniel"),
        "colors" to listOf("color", "colour", "colors", "colours", "amber", "green", "purple", "blue", "white", "pink", "ink", "paint", "tint", "recolor", "white text"),
    )

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for",
        "from", "get", "how", "i", "in", "into", "is", "it", "make", "me", "my", "no",
        "not", "of", "on", "or", "put", "set", "so", "that", "the", "this", "to", "turn",
        "up", "way", "what", "when", "where", "why", "with", "would",
    )

    /** Every searchable option across all tabs and expandable widget sections. */
    val ENTRIES: List<Entry> = listOf(
        // ─── General -> Control & Status ───
        Entry("show_hide", TAB_GENERAL, "General", "general_control", "Show / Hide rear display", "Turn the rear screen display on or off", listOf("enable", "disable", "toggle rear", "start", "stop", "turn on rear", "rear display"), listOf("system_repair"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_AUTO),
        Entry("rear_face", TAB_GENERAL, "General", "general_security", "Rear face unlock", "Set up or remove your face for the rear lock", listOf("face recognition", "face id", "face unlock", "security", "biometrics", "camera unlock", "pin", "keypad"), emptyList()),
        Entry("recovery_status", TAB_GENERAL, "General", "card_recovery", "Rear display & Shizuku recovery", "Fix Shizuku disconnected, hide Xiaomi subscreencenter, or copy ADB recovery commands", listOf("shizuku", "xiaomi", "subscreencenter", "adb", "recover", "broken", "blank screen", "not showing", "setup"), listOf("system_repair")),
        Entry("status_health", TAB_STATUS, "Status", "status_overview", "Status & health checks", "Check everything is okay and heal Shizuku, rear panel, permissions and settings issues", listOf("status", "health", "check", "heal", "fix", "okay", "working", "diagnose", "everything good"), listOf("system_repair")),
        Entry("status_backup", TAB_STATUS, "Status", "status_backup", "Backup & restore settings JSON", "Back up your settings to a JSON file or clipboard, or restore settings from a backup", listOf("backup", "export", "restore", "import", "json", "settings file", "save settings", "load settings"), listOf("system_repair")),
        Entry("setup_perms", TAB_STATUS, "Status", "status_tools", "Setup & permissions checklist", "Review Shizuku, notification access, battery optimization and autostart steps", listOf("setup", "checklist", "permissions", "battery optimization", "autostart", "wizard"), listOf("system_repair")),
        Entry("reset_troubleshoot", TAB_STATUS, "Status", "status_tools", "Troubleshooting & reset settings", "Copy rear diagnostics report or reset all TergoUI settings to defaults", listOf("troubleshoot", "report", "diagnostics", "debug", "reset", "factory reset", "wipe", "defaults"), listOf("system_repair")),
        Entry("updates", TAB_GENERAL, "General", "card_updates", "App updates & changelog", "Check GitHub Releases for new builds, release notes, and APK downloads", listOf("update", "version", "new build", "apk", "release", "changelog", "github"), listOf("system_repair")),
        Entry("credits", TAB_GENERAL, "General", "card_credits", "Developer credits", "Made with ♥ by DanielZhely (GitHub) and @xiaomi17promax_hype (TikTok)", listOf("about", "author", "danielzhely", "github", "tiktok", "creator"), listOf("system_repair")),

        // ─── General -> Design & Appearance ───
        Entry("design_theme", TAB_GENERAL, "General", "general_look", "Design theme (Liquid Glass / Material)", "Enable Liquid Glass or switch between Liquid Glass and Material You", listOf("design", "enable glass", "turn on glass", "glass", "liquid glass", "material", "monet", "theme", "customize glass"), listOf("design_theme", "glass_material"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("font_color", TAB_GENERAL, "General", "general_look", "Font color", "Choose any shared rear clock and text color or reset individual colors", listOf("font color", "text color", "font colour", "text colour", "letter color"), listOf("font", "colors"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("panel_font", TAB_GENERAL, "General", "general_look", "Panel font", "Change typography / typeface used on the rear clock and labels", listOf("font", "typeface", "outfit", "departure mono", "text font"), listOf("font"), previewSurface = MainActivity.PREVIEW_CLOCK),

        // ─── General -> Background ───
        Entry("backdrop_kind", TAB_GENERAL, "General", "general_backdrop", "Wallpaper & background source", "Choose Solid Color, Photo Image, Video clip, or Animated Shader wallpaper", listOf("background", "wallpaper", "solid color", "image", "photo", "video", "shader", "solid", "crop"), listOf("wallpaper"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("backdrop_video_ease", TAB_GENERAL, "General", "general_backdrop", "Video loop mode & Ease in / Ease out fade", "Set loop/yoyo/ping-pong playback and fade-in / fade-out duration for video wallpapers", listOf("ease in", "ease out", "video loop", "yoyo", "ping pong", "fade"), listOf("wallpaper"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("backdrop_effects", TAB_GENERAL, "General", "general_backdrop", "Background weather effects (Rain / Storm / Snow)", "Overlay animated rain, thunder storm, or falling snow across your wallpaper", listOf("background effects", "rain", "storm", "snow", "weather effects", "glass weather"), listOf("weather", "wallpaper"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("shader_type", TAB_GENERAL, "General", "general_backdrop", "Shader wallpapers (Silk / Color Bends / Liquid Metal / Flowing)", "Switch Silk waves, Color Bends, Chrome/Gold Liquid Metal, or Flowing stock shader and adjust scale/rotation", listOf("silk", "bends", "color bends", "metal", "liquid metal", "stock", "flowing", "scale", "rotation", "frequency", "band width", "repetition", "angle", "distortion"), listOf("wallpaper"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("shader_colors", TAB_GENERAL, "General", "general_backdrop", "Shader colors, Chrome/Tinted finish & Match clock", "Pick primary and second shader colors, Chrome/Tinted Metal finish, or match Color Bends to clock & date", listOf("shader color", "second color", "match clock", "metal tint", "chrome", "tinted finish", "liquid color"), listOf("wallpaper", "colors"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("parallax", TAB_GENERAL, "General", "general_backdrop", "Wallpaper parallax depth (Tilt)", "Move rear wallpaper smoothly with phone tilt", listOf("parallax", "tilt parallax", "tilt", "3d", "motion", "gyro"), listOf("parallax", "wallpaper"), previewSurface = MainActivity.PREVIEW_CLOCK),

        // ─── General -> Weather ───
        Entry("weather_setup", TAB_GENERAL, "General", "general_weather", "Weather location, GPS & °C / °F unit", "Enable GPS auto-location, enter city/place, and switch Celsius / Fahrenheit", listOf("weather", "location", "city", "place", "gps", "auto detect", "celsius", "fahrenheit"), listOf("weather"), previewSurface = MainActivity.PREVIEW_CLOCK),

        // ─── General -> Notifications ───
        Entry("notif_enable", TAB_GENERAL, "General", "general_notifications", "Notification access & pop-up banners", "Grant notification access, enable arrival pop-up banners, and set banner duration", listOf("allow notification access", "notifications", "enable notifications", "pop up banners", "popup", "heads up", "banner duration", "seconds"), listOf("notifications"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_NOTIF),
        Entry("notif_privacy", TAB_GENERAL, "General", "general_notifications", "Notification privacy, locked preview & muted apps", "Toggle Include message text, Show details when locked, Muted apps, and Hide text for apps", listOf("include message text", "show details when locked", "muted apps", "hide text for apps", "block app", "private apps", "censor", "privacy"), listOf("notifications"), previewSurface = MainActivity.PREVIEW_NOTIF),
        Entry("notif_sync", TAB_GENERAL, "General", "general_notifications", "Sync with front notifications", "Dismissing notifications on one screen clears the other", listOf("sync with front", "dismiss sync"), listOf("notifications"), previewSurface = MainActivity.PREVIEW_NOTIF),
        Entry("notif_colors", TAB_GENERAL, "General", "general_notifications", "Notification title & message text colors", "Customize notification headline color and message body ink color (default white)", listOf("notification color", "title color", "message text color", "body color", "white text", "notif ink"), listOf("notifications", "colors"), previewSurface = MainActivity.PREVIEW_NOTIF),

        // ─── General -> Gestures & Control Center ───
        Entry("primary_tile", TAB_GENERAL, "General", "general_behavior", "Primary quick tile (Silent / DND / Flashlight)", "Pick the action toggled by the first Control Center quick settings tile", listOf("primary quick tile", "silent ringer", "do not disturb", "dnd", "flashlight", "torch", "control center"), listOf("quick_settings"), previewSurface = MainActivity.PREVIEW_QS),
        Entry("swap_top_pulls", TAB_GENERAL, "General", "general_behavior", "Swap top pull sides", "Swap top-left Notification vs top-right Control Center pull-down sides", listOf("swap top pull sides", "top left", "top right", "pull down", "notification side", "control center side"), listOf("quick_settings", "notifications"), previewSurface = MainActivity.PREVIEW_QS),
        Entry("rear_moments", TAB_GENERAL, "General", "general_behavior", "Rear Moments (three-finger crop)", "Swipe up with three fingers on the front screen to crop and send an image to the back", listOf("rear moments", "three finger", "3 fingers", "screenshot", "crop"), listOf("moments")),

        // ─── General -> System & About ───

        // ─── Screens Tab ───
        Entry("active_main_screen", TAB_SCREENS, "Screens", "screens_active", "Active Main Screen (Clock / Mi Fitness / Weather)", "Choose your main rear screen, or hold the clock for 0.4s to switch screens", listOf("active main screen", "main screen", "clock", "mi fitness", "weather", "hold clock", "switcher", "carousel"), listOf("main_screens", "weather"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("screens_steps", TAB_SCREENS, "Screens", "screens_switcher", "Selected Screen Behaviour", "Configure settings for whichever main screen is currently selected", listOf("selected screen behaviour", "clock shortcut", "screen settings", "weather screen"), listOf("main_screens"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("fitness_colors", TAB_SCREENS, "Screens", "screens_switcher", "Mi Fitness colors, font & step goal (Amber, Green, Purple, Blue)", "Pick the 4 Mi Fitness color themes (Amber, Green, Purple, Blue), Mi Fitness font, sync phone steps, and set daily step goal", listOf("mi fitness color", "mi fitness colors", "fitness color", "fitness colors", "4 colors", "four colors", "amber", "green", "purple", "blue", "color preset", "color theme", "swatches", "step goal", "step source", "mi fitness permission", "mi fitness font"), listOf("main_screens", "colors", "font"), previewSurface = MainActivity.PREVIEW_CLOCK),

        // ─── Glass Tab ───
        Entry("glass_style", TAB_GLASS, "Glass", "glass_style", "Liquid Glass sliders & presets (Blur, Curve, Prism, Opacity, Highlight)", "Tune blur radius, curved edge refraction, prism dispersion, solid opaqueness, edge highlight, backdrop reactivity, and presets", listOf("blur", "curve", "refraction", "prism", "dispersion", "opaqueness", "edge highlight", "outline", "presets", "clear", "frost", "smoked", "bubble", "backdrop reactivity"), listOf("glass_material"), previewSurface = MainActivity.PREVIEW_QS),
        Entry("glass_colors", TAB_GLASS, "Glass", "glass_style", "Liquid Glass colors (Tint, Opaque & Edge highlight color)", "Pick the Glass tint color, solid opaque color, and edge highlight border color", listOf("glass color", "tint color", "opaque color", "edge highlight color", "glass tint"), listOf("glass_material", "colors"), previewSurface = MainActivity.PREVIEW_QS),
        Entry("glass_see_through", TAB_GLASS, "Glass", "glass_style", "See-through over blur", "Control whether glass cards stay transparent over blurred shades or soften behind them", listOf("see through over blur", "sharp backdrop", "frosted shade"), listOf("glass_material"), previewSurface = MainActivity.PREVIEW_QS),
        Entry("glass_per_clock", TAB_GLASS, "Glass", "glass_per_clock_info", "Per-element glass · Clock, Date, Battery, Weather line", "Override blur, curve, prism, tint, or disable glass individually for Clock/Info elements", listOf("per element", "clock override", "date override", "battery override", "weather line override"), listOf("glass_material", "clock"), perElement = true, previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("glass_hyperos_cc", TAB_GLASS, "Glass", "glass_per_cc", "HyperOS control center style", "Show the classic HyperOS Control Center tiles and colored icons instead of glass, or glass tiles with HyperOS-style enabled buttons", listOf("hyperos control center", "control center style", "control center look", "colored tiles", "classic control center", "miuix"), listOf("glass_material", "quick_settings"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_QS),
        Entry("glass_per_cc", TAB_GLASS, "Glass", "glass_per_cc", "Per-element glass · Control Center tiles & Brightness", "Override glass individually for Brightness bar, Auto tile, Bluetooth, Data, Wi-Fi, Screenshot, and Record tiles", listOf("per element", "brightness slider", "auto brightness", "bluetooth", "mobile data", "wifi", "screenshot", "screen record"), listOf("glass_material", "quick_settings"), perElement = true, previewSurface = MainActivity.PREVIEW_QS),
        Entry("glass_per_notifs", TAB_GLASS, "Glass", "glass_per_notifs", "Per-element glass · Notification slots #1–#4 & Clear button", "Override glass individually for Notification slots #1–#4, Clear all button, and Pop-up banner", listOf("per element", "notification #1", "clear all", "pop up banner"), listOf("glass_material", "notifications"), perElement = true, previewSurface = MainActivity.PREVIEW_NOTIF),
        Entry("glass_per_portal", TAB_GLASS, "Glass", "glass_per_portal", "Per-element glass · App Drawer buttons & sliders", "Override glass individually for Panel/Resume, Front, Close buttons, and DPI/Width sliders", listOf("per element", "panel button", "resume", "front button", "close button", "dpi slider", "width slider"), listOf("glass_material", "apps_portal"), perElement = true, previewSurface = MainActivity.PREVIEW_APPS),
        Entry("glass_per_other", TAB_GLASS, "Glass", "glass_per_other", "Per-element glass · Widgets, Media, Lock Slider & Recording pill", "Override glass individually for Widgets, Media rings, Lock slider, and Recording pill", listOf("per element", "widgets", "media rings", "lock slider", "recording pill", "reset overrides"), listOf("glass_material", "unlock_slider", "widgets", "media"), perElement = true, previewSurface = MainActivity.PREVIEW_AOD),

        // ─── Clock Tab ───
        Entry("clock_enable", TAB_CLOCK, "Clock", "clock_page", "Show Clock on rear screen", "Turn the rear clock on or off", listOf("clock", "enable clock", "show clock", "hide clock", "time", "turn on clock"), listOf("clock"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_profiles", TAB_CLOCK, "Clock", "clock_profiles", "Clock profiles", "Save and switch clock presets with a name and description", listOf("clock presets", "clock profile", "saved clocks", "clock layouts", "rename clock", "clock subtitle", "duplicate clock"), listOf("profiles", "presets"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_face", TAB_CLOCK, "Clock", "clock_page", "Clock styles (9 HyperOS designs), Size, Offset & Rotation", "Pick time color, switch between 9 HyperOS rear clock styles including Dual, adjust clock size up to 200%, horizontal/vertical dp offset, rotation in degrees, 12h/24h, or seconds", listOf("time color", "clock color", "digital", "magazine", "minimal dial", "bold stack", "condensed", "eastern", "split", "corner", "dual", "overlap", "minutes overlap opacity", "dual color", "hyperos clock", "clock style", "clock size", "scale", "offset", "placement", "dp", "tilt", "rotation", "degrees", "angle", "24 hour", "12 hour", "am pm", "seconds", "layout"), listOf("clock", "colors"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_vertical", TAB_CLOCK, "Clock", "clock_page", "Vertical stacked clock & horizontal position", "Stand digital clock vertically and slide its horizontal Left / Center / Right alignment", listOf("vertical", "stacked", "vertical clock position", "left", "center", "right", "horizontal"), listOf("clock"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_battery", TAB_CLOCK, "Clock", "clock_battery", "Battery icon · Show, Color, Size, Offset & Rotation", "Toggle the lock-screen battery icon, pick its color, or adjust its size, edge-to-edge dp offsets, and rotation", listOf("battery", "battery icon", "battery color", "battery size", "battery offset", "battery rotation"), listOf("details", "clock", "colors"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_battery_percent", TAB_CLOCK, "Clock", "clock_battery_percent", "Battery percentage · Outside icon, Size, Offset & Rotation", "Choose inside vs outside battery percentage, or adjust percentage size, dp offsets, and rotation", listOf("percentage", "battery percentage", "percentage outside", "percentage size", "percentage offset", "percentage rotation"), listOf("details", "clock"), previewSurface = MainActivity.PREVIEW_CLOCK),
        Entry("clock_date", TAB_CLOCK, "Clock", "clock_date", "Date · Show, Color, Size, Offset & Rotation", "Toggle the lock-screen date, pick its color, or adjust its size, edge-to-edge dp offsets, and rotation", listOf("date", "show date", "date color", "date size", "date offset", "date rotation"), listOf("details", "clock", "colors"), previewSurface = MainActivity.PREVIEW_CLOCK),

        // ─── Media Tab ───
        Entry("media_enable", TAB_MEDIA, "Media", "media_page", "Enable Media player & controls", "Turn rear playback controls on/off, auto-switch to Media on playback, or view setup help", listOf("media controls", "enable media", "turn on music", "music player", "playback", "auto switch", "spotify", "yt music"), listOf("media"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_MEDIA),
        Entry("media_controls", TAB_MEDIA, "Media", "media_page", "Vinyl / Square cover art & synced lyrics", "Switch album art between Square and rotating Vinyl record, or enable synced lyrics & color", listOf("square", "vinyl", "cover", "album art", "lyrics", "lyrics color", "lrclib", "karaoke"), listOf("media", "colors"), previewSurface = MainActivity.PREVIEW_MEDIA),
        Entry("media_icon", TAB_MEDIA, "Media", "media_page", "Icon shape and radius", "Choose Square to use the stock icon, adjust its corner radius", listOf("music icon", "stock icon", "soft corners", "corner radius", "album cover shape"), listOf("media"), previewSurface = MainActivity.PREVIEW_MEDIA),
        Entry("media_background", TAB_MEDIA, "Media", "media_page", "Artwork color background", "Use the dominant cover color for the background during playback", listOf("music background", "album art background", "artwork color", "dominant color", "music gradient"), listOf("media", "colors"), previewSurface = MainActivity.PREVIEW_MEDIA),
        Entry("media_colors", TAB_MEDIA, "Media", "media_colors", "Media colors (Playback ring, Volume, Buttons, Title, Artist)", "Customize every color on the rear media player page", listOf("media color", "playback ring", "volume ring", "buttons color", "title color", "artist color", "lyrics color"), listOf("media", "colors"), previewSurface = MainActivity.PREVIEW_MEDIA),

        // ─── Apps Tab ───
        Entry("portal_pinned", TAB_PORTAL, "Apps", "portal_settings", "Apps shown, Pinned / Selected apps & “Send to back” tile", "Show all apps or only specific selected apps in the rear App Drawer, reorder pins, and add the Send-to-back tile", listOf("app drawer", "pinned apps", "selected apps", "only selected", "specific apps", "filter apps", "hide apps", "show all apps", "choose apps", "enable apps", "app order", "send to back", "qs tile"), listOf("apps_portal"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_APPS),
        Entry("portal_rotation", TAB_PORTAL, "Apps", "portal_settings", "App rotation, DPI and width", "Open an app’s settings or swipe up again in its rear drawer to rotate it", listOf("rotate app", "app rotation", "orientation", "90 degrees", "180 degrees", "270 degrees", "app dpi"), listOf("apps_portal"), previewSurface = MainActivity.PREVIEW_APPS),
        Entry("portal_style", TAB_PORTAL, "Apps", "portal_settings", "App Drawer Style (Grid / 3D Dome), Dome spacing, App names & Text color", "Switch Grid vs 3D Dome, adjust dome spacing, show/hide app names, or change drawer text color", listOf("grid", "dome", "dome spacing", "show app names", "text color", "white text", "labels"), listOf("apps_portal", "colors"), previewSurface = MainActivity.PREVIEW_APPS),

        // ─── AOD Tab ───
        Entry("aod_toggle", TAB_AOD, "AOD", "aod_power", "Always-on display (AOD)", "Turn Always-On Display on or off when the rear screen goes idle", listOf("always on display", "enable aod", "aod", "idle", "ambient"), listOf("aod", "timeout"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_AOD),
        Entry("aod_flex_mode", TAB_AOD, "AOD", "aod_power", "Flex Mode (AON)", "Keep rear screen in AOD whether locked or unlocked; only turns off in a pocket", listOf("flex mode", "aon", "always on unlocked", "stay on", "unlocked aod", "pocket"), listOf("aod", "pocket"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_AOD),
        Entry("flip_to_peek", TAB_AOD, "AOD", "aod_power", "Flip-to-peek & duration (5–30s)", "When AOD is off, flipping face-down wakes AOD for 5–30s and turns off immediately when flipped back", listOf("flip to peek", "face down", "turn over", "table", "5s", "10s", "15s", "20s", "25s", "30s", "proximity", "duration"), listOf("flip", "aod", "timeout"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_AOD),
        Entry("rear_timeout", TAB_AOD, "AOD", "aod_power", "Rear screen timeout", "Choose how long the rear screen stays lit before sleeping (5s to 10min or Never)", listOf("timeout", "5s", "10s", "15s", "30s", "1 min", "10 min", "never", "sleep timer", "turn off"), listOf("timeout")),
        Entry("unlock_slider", TAB_AOD, "AOD", "aod_power", "Show unlock slider", "Toggle the slide-to-unlock bar on or off when waking the rear screen", listOf("show unlock slider", "unlock slider", "enable unlock slider", "disable unlock slider", "skip wake slider", "swipe to unlock"), listOf("unlock_slider", "aod"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_AOD),
        Entry("unlock_slider_colors", TAB_AOD, "AOD", "aod_power", "Unlock slider & text colors", "Customize the unlock slider highlight/knob color and white/custom hint text color", listOf("unlock slider color", "unlock text color", "knob color", "hint color", "white text"), listOf("unlock_slider", "colors"), previewSurface = MainActivity.PREVIEW_AOD),
        Entry("aod_items", TAB_AOD, "AOD", "aod_items", "Always-on badges, size, offset & edge notification glow", "Toggle AOD Notification badges, icon placement, size, horizontal/vertical offset, and margin glow", listOf("badges", "notification icon position", "icon size", "move left", "move right", "move up", "move down", "offset", "margin glow", "edge glow"), listOf("aod", "notifications"), previewSurface = MainActivity.PREVIEW_AOD),
        Entry("aod_schedule", TAB_AOD, "AOD", "aod_automation", "Battery care, DND pause & Quiet hours schedule", "Automatically pause AOD at low battery, during Do Not Disturb, or during quiet hours", listOf("low battery cutoff", "dnd", "do not disturb", "quiet hours", "schedule", "quiet start", "quiet end", "overnight"), listOf("schedule_power", "aod"), previewSurface = MainActivity.PREVIEW_AOD),

        // ─── Widgets Tab ───
        Entry("widgets_overview", TAB_WIDGETS, "Widgets", "widgets_rear_overview", "Widgets setup, layout mode & Enable/Disable all", "View active widgets (1–7), switch Swipe pages vs All together, or enable/disable all widgets", listOf("widgets", "enable widgets", "widget display", "layout mode", "swipe pages", "all together", "dock", "enable all", "disable all"), listOf("widgets"), primaryToggle = true, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widgets_order", TAB_WIDGETS, "Widgets", "widgets_order", "Widget order (Move widgets up / down)", "Reorder all 7 rear widgets for Swipe pages and All together", listOf("widget order", "reorder", "reorder widgets", "move up", "move down", "move widget", "sort widgets", "order"), listOf("widgets"), previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widgets_style", TAB_WIDGETS, "Widgets", "widgets_rear_overview", "Widgets font & page background", "Customize widget font or pick page background color", listOf("widget font", "page background color", "borders", "font"), listOf("widgets", "font", "colors"), previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widgets_frame_layout", TAB_WIDGETS, "Widgets", "widget_3_charging", "Widget content scale & keep visible in Always-On", "Adjust widget content scale and keep individual widgets visible in Always-On Display", listOf("content scale", "widget size", "widget zoom", "keep visible in always on display", "aod widget", "corner radius", "border", "card"), listOf("widgets", "aod"), expandWidget = WidgetId.CHARGING, widgetSectionTab = 1, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_fitness", TAB_WIDGETS, "Widgets", "widget_1_fitness", "1 · Mi Fitness widget (Enable & live steps)", "Turn on the Mi Fitness widget with today's phone steps and 24h dot-matrix bar chart", listOf("enable fitness", "mi fitness widget", "steps", "bar chart", "today steps"), listOf("widgets", "main_screens"), expandWidget = WidgetId.FITNESS, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_fitness_colors", TAB_WIDGETS, "Widgets", "widget_1_fitness", "Mi Fitness widget · 4 Colors & Step goal (Amber, Green, Purple, Blue)", "Pick between the 4 Mi Fitness color swatches (Amber, Green, Purple, Blue) and adjust Daily step goal", listOf("mi fitness color", "mi fitness colors", "fitness color", "fitness colors", "4 colors", "four colors", "amber", "green", "purple", "blue", "color preset", "swatches", "daily step goal", "step goal"), listOf("widgets", "main_screens", "colors"), expandWidget = WidgetId.FITNESS, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_weather", TAB_WIDGETS, "Widgets", "widget_2_weather", "2 · Weather widget (Enable, Font, Layout & Units)", "Turn on the Weather widget, pick a custom font, and choose Forecast/Standard/Compact/Large°, Icon style & °C/°F", listOf("enable weather", "weather widget", "xiaomi style", "forecast layout", "weather icon style", "weather font", "refresh weather"), listOf("widgets", "weather", "font"), expandWidget = WidgetId.WEATHER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_weather_fields", TAB_WIDGETS, "Widgets", "widget_2_weather", "Weather widget · Metrics & text colors", "Toggle and color Weather icon, Temperature & decimals, Condition, Place, Freshness, High/Low, Feels like, Humidity, Wind & Pressure", listOf("weather color", "humidity color", "wind speed", "wind unit", "pressure", "high low", "feels like", "decimal temperature", "freshness"), listOf("widgets", "weather", "colors"), expandWidget = WidgetId.WEATHER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_charging", TAB_WIDGETS, "Widgets", "widget_3_charging", "3 · Charging data widget (Enable, Layout & Unplug hide)", "Turn on the Charging widget, set Only show while charging, and choose Grid / Stack / Compact layout", listOf("enable charging", "charging", "only show while charging", "charging layout"), listOf("widgets"), expandWidget = WidgetId.CHARGING, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_charging_fields", TAB_WIDGETS, "Widgets", "widget_3_charging", "Charging widget · Visible telemetry & field colors", "Toggle and color Header title, Status, Percentage, Watts, Progress bar, Current mA/A, Volts V/mV, Temp, Tier, mAh, ETA & Cycles", listOf("charging color", "wattage color", "current unit", "voltage unit", "temp unit", "eta", "cycles", "health", "bar track color", "capacity"), listOf("widgets", "colors"), expandWidget = WidgetId.CHARGING, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widgets_upcoming_alarm", TAB_WIDGETS, "Widgets", "widgets_alarms", "Upcoming & ringing alarm display (5–120 min)", "Automatically show upcoming alarms within 5m–2h and ringing Xiaomi alarm Snooze/Dismiss card", listOf("alarm", "upcoming alarm", "ringing alarm", "snooze", "alarm lead time"), listOf("widgets"), previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_clock_timer", TAB_WIDGETS, "Widgets", "widget_4_clock_timer", "4 · Timer widget (Set & start from rear)", "Customizable timer widget where you set minutes directly on the back screen to run the Xiaomi ripple timer", listOf("timer widget", "rear timer", "set timer", "countdown"), listOf("widgets"), expandWidget = WidgetId.CLOCK_TIMER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_clock_timer_fields", TAB_WIDGETS, "Widgets", "widget_4_clock_timer", "Timer widget · Layout, controls & colors", "Customize Detailed/Compact/Minimal layout, Left/Center align, default duration, +/- & preset chips & colors", listOf("timer layout", "default duration", "preset chips", "button tint", "hourglass"), listOf("widgets", "colors"), expandWidget = WidgetId.CLOCK_TIMER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_system", TAB_WIDGETS, "Widgets", "widget_5_system", "5 · System monitor widget", "Turn on the live RAM, internal storage, CPU, uptime & Android OS widget", listOf("enable system", "system monitor", "ram", "storage"), listOf("widgets"), expandWidget = WidgetId.SYSTEM, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_system_fields", TAB_WIDGETS, "Widgets", "widget_5_system", "System monitor · Meters, bars & colors", "Toggle and color RAM %/GB, Storage Free/Used%, Progress bars & track, Uptime, Battery health, Free RAM, CPU, Refresh rate & OS", listOf("system color", "ram color", "storage color", "bar track color", "cpu color", "uptime", "battery health", "display hz", "os version"), listOf("widgets", "colors"), expandWidget = WidgetId.SYSTEM, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_note", TAB_WIDGETS, "Widgets", "widget_6_note", "6 · Custom note & countdown widget", "Turn on the Custom Note widget and choose Left or Center alignment", listOf("enable note", "custom note", "memo", "text alignment"), listOf("widgets"), expandWidget = WidgetId.NOTE, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_note_fields", TAB_WIDGETS, "Widgets", "widget_6_note", "Custom note · Text, glyph, tap counter & countdown colors", "Customize Headline, Subtitle, Glyph shape & color, Side strip, Target date countdown, Date badge, Footer line & Tap counter", listOf("note color", "headline color", "subtext", "glyph shape", "accent strip", "date countdown", "target date", "tap counter", "counter label"), listOf("widgets", "colors"), expandWidget = WidgetId.NOTE, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_timer", TAB_WIDGETS, "Widgets", "widget_7_timer", "7 · Focus timer & Pomodoro widget", "Turn on the Focus Timer widget and set duration (1–180 min)", listOf("enable timer", "focus timer", "pomodoro", "countdown", "timer duration"), listOf("widgets"), expandWidget = WidgetId.TIMER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
        Entry("widget_timer_fields", TAB_WIDGETS, "Widgets", "widget_7_timer", "Focus timer · Bar/Ring style, controls & colors", "Customize Timer title, Countdown MM:SS, Bar/Ring progress & track color, Play/Pause controls, Tap-to-toggle, State, End time, % & Sessions", listOf("timer color", "progress ring", "track color", "controls color", "tap to toggle", "end time", "sessions", "goal badge"), listOf("widgets", "colors"), expandWidget = WidgetId.TIMER, widgetSectionTab = 0, previewSurface = MainActivity.PREVIEW_WIDGETS),
    )

    private data class IndexedEntry(
        val entry: Entry,
        val titleTokens: List<String>,
        val summaryTokens: List<String>,
        val keywordTokens: List<String>,
        val allTokens: List<String>,
        val skeletons: List<String>,
        val titleSkeletons: List<String>,
        val summarySkeletons: List<String>,
        val keywordSkeletons: List<String>,
        val normKeywords: List<String>,
        val normTitle: String,
        val stemmedTitle: String,
        val normTabName: String,
        val stemmedTabName: String,
    )

    private val INDEX: List<IndexedEntry> by lazy {
        ENTRIES.map { e ->
            val titleTokens = tokenize(e.title)
            val summaryTokens = tokenize(e.summary)
            val keywordTokens = e.keywords.flatMap(::tokenize)
            val conceptTokens = e.concepts.flatMap { CONCEPT_TRIGGERS[it].orEmpty() }.flatMap(::tokenize)
            val allTokens = (titleTokens + summaryTokens + keywordTokens + conceptTokens).distinct()
            val skeletons = allTokens.map(::skeleton).filter { it.length >= 3 }.distinct()
            IndexedEntry(
                entry = e,
                titleTokens = titleTokens,
                summaryTokens = summaryTokens,
                keywordTokens = keywordTokens,
                allTokens = allTokens,
                skeletons = skeletons,
                titleSkeletons = titleTokens.map(::skeleton),
                summarySkeletons = summaryTokens.map(::skeleton),
                keywordSkeletons = keywordTokens.map(::skeleton),
                normKeywords = e.keywords.map(::normalize),
                normTitle = normalize(e.title),
                stemmedTitle = titleTokens.joinToString(" "),
                normTabName = normalize(e.tabName),
                stemmedTabName = tokenize(e.tabName).joinToString(" "),
            )
        }
    }

    private class ConceptPhrase(val norm: String, val tokens: List<String>)

    private val CONCEPT_PHRASES: List<Pair<String, List<ConceptPhrase>>> by lazy {
        CONCEPT_TRIGGERS.map { (concept, phrases) ->
            concept to phrases.map { phrase -> ConceptPhrase(normalize(phrase), tokenize(phrase)) }
        }
    }

    /** Convenience wrapper returning scored results ordered by relevance. */
    fun search(rawQuery: String, limit: Int = 10): List<Result> =
        searchDetailed(rawQuery, limit).results

    /** Score and rank directly matching settings without synthetic Step-0 barriers. */
    fun searchDetailed(rawQuery: String, limit: Int = 10): SearchResponse {
        val normQ = normalize(rawQuery)
        if (normQ.isBlank()) return SearchResponse(emptyList(), customizationIntent = false)
        val rawTokens = tokenize(rawQuery)
        val meaningful = rawTokens.filter { it !in STOP_WORDS && it.length >= 2 }.ifEmpty { rawTokens }
        if (meaningful.isEmpty()) return SearchResponse(emptyList(), customizationIntent = false)

        val wantsCustomization = meaningful.any { qt ->
            qt in CUSTOMIZATION_TERMS || CUSTOMIZATION_TERMS.any { ct -> tokenSimilarity(qt, ct) >= 0.80f }
        }
        val wantsToggle = meaningful.any { it in ENABLE_TERMS }
        val wantsPerElement = normQ.contains("per element") || normQ.contains("override") ||
            normQ.contains("slot") || normQ.contains("#") || normQ.contains("pill") ||
            normQ.contains("auto brightness") || normQ.contains("close button")

        // Expand query concepts (requiring high similarity so unrelated triggers don't pollute).
        val expandedConcepts = LinkedHashSet<String>()
        for ((concept, phrases) in CONCEPT_PHRASES) {
            for (phrase in phrases) {
                if (normQ.contains(phrase.norm) || (normQ.length >= 5 && phrase.norm.contains(normQ))) {
                    expandedConcepts += concept
                    break
                }
                if (meaningful.any { qt -> phrase.tokens.any { pt -> tokenSimilarity(qt, pt) >= 0.82f } }) {
                    expandedConcepts += concept
                    break
                }
            }
        }

        val stemmedQ = meaningful.joinToString(" ")
        val qSkeletons = meaningful.map(::skeleton)
        val candidates = ArrayList<Result>(INDEX.size)
        for (item in INDEX) {
            var relevance = 0f
            var hitCount = 0
            var strongTokenHit = false

            if (item.normTitle.contains(normQ) || (stemmedQ.isNotEmpty() && item.stemmedTitle.contains(stemmedQ))) {
                relevance += 20f
                strongTokenHit = true
            } else if (normQ.length >= 5 && item.normKeywords.any { it.contains(normQ) }) {
                relevance += 14f
                strongTokenHit = true
            }
            if (item.normTabName == normQ || item.stemmedTabName == stemmedQ || item.titleTokens.take(2).any { it == stemmedQ }) {
                relevance += 5f
            }
            if (item.titleTokens.firstOrNull() == stemmedQ) {
                relevance += 3f
            }

            val conceptOverlap = item.entry.concepts.count { it in expandedConcepts }
            if (conceptOverlap > 0) {
                relevance += conceptOverlap * 7.5f
            }

            for (qi in meaningful.indices) {
                val qt = meaningful[qi]
                val qSkel = qSkeletons[qi]
                var tokenBest = 0f

                for (ti in item.titleTokens.indices) {
                    val sim = tokenScore(qt, qSkel, item.titleTokens[ti], item.titleSkeletons[ti])
                    if (sim * 11f > tokenBest) tokenBest = sim * 11f
                }
                for (ki in item.keywordTokens.indices) {
                    val sim = tokenScore(qt, qSkel, item.keywordTokens[ki], item.keywordSkeletons[ki])
                    if (sim * 9.5f > tokenBest) tokenBest = sim * 9.5f
                }
                for (si in item.summaryTokens.indices) {
                    val sim = tokenScore(qt, qSkel, item.summaryTokens[si], item.summarySkeletons[si])
                    if (sim * 5.0f > tokenBest) tokenBest = sim * 5.0f
                }
                if (tokenBest < 4.5f && qSkel.length >= 3) {
                    for (sk in item.skeletons) {
                        if (qSkel == sk || (sk.length >= 4 && qSkel.length >= 4 && damerauLevenshtein(qSkel, sk) <= 1)) {
                            tokenBest = max(tokenBest, 5.2f)
                            break
                        }
                    }
                }
                if (tokenBest >= 4.2f) {
                    relevance += tokenBest
                    hitCount++
                    if (tokenBest >= 7.5f) strongTokenHit = true
                }
            }

            if (meaningful.size > 1 && hitCount == meaningful.size) {
                relevance += 9f
            } else if (meaningful.size > 1 && hitCount == 0 && conceptOverlap == 0) {
                relevance = 0f
            }

            if (relevance < 6.5f || (!strongTokenHit && conceptOverlap == 0 && hitCount == 0)) continue

            val coverage = (hitCount.toFloat() / meaningful.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            val tieBreaker = when {
                item.entry.perElement && !wantsPerElement -> -7f
                item.entry.primaryToggle && wantsToggle -> 5.0f
                item.entry.primaryToggle && !wantsCustomization && hitCount > 0 -> 4.0f * coverage
                else -> 0f
            }

            val finalScore = relevance + tieBreaker
            if (finalScore >= 6.0f) {
                candidates += Result(entry = item.entry, score = finalScore)
            }
        }

        if (candidates.isEmpty()) return SearchResponse(emptyList(), customizationIntent = wantsCustomization)

        val sorted = candidates.sortedWith(
            compareByDescending<Result> { it.score }
                .thenBy { it.entry.tab }
                .thenBy { ENTRIES.indexOf(it.entry) },
        )

        val topScore = sorted.first().score
        val cutoff = max(6.5f, topScore * 0.44f)
        val filtered = sorted
            .filter { it.score >= cutoff }
            .take(limit)

        return SearchResponse(
            results = filtered,
            customizationIntent = wantsCustomization,
        )
    }

    internal fun normalize(input: String): String {
        val nfd = Normalizer.normalize(input, Normalizer.Form.NFD)
        val decomposed = buildString(nfd.length) {
            for (ch in nfd) {
                if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) append(ch)
            }
        }
        val splitCamel = CAMEL_SPLIT.replace(decomposed, "$1 $2")
            .lowercase(Locale.ROOT)
        val cleaned = NON_ALNUM.replace(splitCamel, " ")
        return REPEAT_LETTERS.replace(cleaned, "$1$1")
            .replace(WHITESPACE, " ")
            .trim()
    }

    private fun tokenize(input: String): List<String> =
        normalize(input).split(' ').filter { it.isNotBlank() }.map { tok ->
            when {
                tok.length > 4 && tok.endsWith("ies") -> tok.dropLast(3) + "y"
                tok.length > 4 && tok.endsWith("ing") -> tok.dropLast(3)
                tok.length > 4 && tok.endsWith("ed") -> tok.dropLast(2)
                tok.length > 3 && tok.endsWith("s") && !tok.endsWith("ss") -> tok.dropLast(1)
                else -> tok
            }
        }

    private fun skeleton(token: String): String {
        val phonetic = token
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("qu", "kw")
            .replace("tion", "shn")
            .replace('z', 's')
            .replace('q', 'k')
        val sb = StringBuilder(phonetic.length)
        for (i in phonetic.indices) {
            val c = phonetic[i]
            val keep = i == 0 || c !in "aeiouy"
            if (keep && (sb.isEmpty() || sb[sb.length - 1] != c)) sb.append(c)
        }
        return sb.toString()
    }

    private fun tokenScore(qt: String, qSkel: String, target: String, tSkel: String): Float {
        if (qt == target) return 1.0f
        if (target.startsWith(qt) && qt.length >= 3) {
            return 0.86f + 0.10f * (qt.length.toFloat() / target.length.coerceAtLeast(1))
        }
        if (qt.startsWith(target) && target.length >= 3) return 0.84f
        val fuzz = tokenSimilarity(qt, target)
        if (fuzz >= 0.70f) return fuzz
        if (qSkel.length >= 3 && qSkel == tSkel && abs(qt.length - target.length) <= 3) return 0.74f
        return 0f
    }

    private fun tokenSimilarity(a: String, b: String): Float {
        val maxLen = max(a.length, b.length)
        if (maxLen < 3) return if (a == b) 1f else 0f
        val maxAllowed = when {
            maxLen <= 4 -> 1
            maxLen <= 7 -> 2
            else -> 3
        }
        if (abs(a.length - b.length) > maxAllowed) return 0f
        val dist = damerauLevenshtein(a, b)
        if (dist > maxAllowed) return 0f
        return (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 1f)
    }

    internal fun damerauLevenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, d[i - 2][j - 2] + 1)
                }
                d[i][j] = best
            }
        }
        return d[n][m]
    }
}
