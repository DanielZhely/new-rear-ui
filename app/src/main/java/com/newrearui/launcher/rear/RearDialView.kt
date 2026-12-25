package com.newrearui.launcher.rear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import com.newrearui.launcher.BuildConfig
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.MascotMood
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.MediaArt
import com.newrearui.launcher.data.PanelConfig

/**
 * Draws only — no parsing, no networking, no placement logic. Task 14 adds bars, the
 * footer and the ACRNM mark to this same view; [onDraw] and [drawRing] are kept
 * separate so that work lands as additions here, not a rewrite.
 */
class RearDialView(context: Context) : View(context) {

    var state: PanelState = PanelState.EMPTY
        set(value) { field = value; invalidate() }

    /** Everything the user can change. Arrives in the same payload as [state]. */
    /**
     * Whether this view answers touches at all.
     *
     * False for the preview on the front screen, and that is a bug fix rather than a
     * tidy-up: the preview is a live RearDialView sitting inside the settings page's
     * scroll view, so every drag past it was handed to the pager. Scrolling the app
     * silently scrolled the preview onto the media page, which then showed a record
     * player where the panel was supposed to be previewed.
     *
     * A preview is a picture of the panel. Nothing on it is meant to be operated, and the
     * buttons it draws point at hardware this process does not have.
     */
    var interactive: Boolean = true

    var config: PanelConfig = PanelConfig.DEFAULT
        set(value) {
            val old = field
            field = value
            val mainScreenChanged = old.activeMainScreen != value.activeMainScreen
            if (mainScreenChanged && !renderingStaticClockPreview && !previewForceClock) {
                val targetClock = clockPage
                if (pager.page != targetClock) {
                    if (aod || !interactive) pager.jumpTo(targetClock)
                    else pager.settleTo(targetClock, SystemClock.uptimeMillis())
                }
                if (aod) aodReturnPage = targetClock
            }
            // Changing the selected card needs no wallpaper, video or sensor reconfiguration.
            if (mainScreenChanged &&
                old.copy(activeMainScreen = value.activeMainScreen) == value
            ) {
                invalidate()
                return
            }
            val animatingCurrentShader =
                old.shader == value.shader &&
                    old.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.SHADER &&
                    value.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.SHADER
            clearWallpaperTweensExcept(value.shader.takeIf { animatingCurrentShader })
            applyTheme(value.theme, value.font)
            // A new clip, the video just chosen, or Loop switched: it starts over, so the
            // change is seen; otherwise the player only follows the panel's state.
            val changed = value.video.clipPath != old.video.clipPath ||
                value.effectiveBackdrop != old.effectiveBackdrop || value.video.playable != old.video.playable ||
                value.video.easeInWallMs != old.video.easeInWallMs || value.video.easeOutWallMs != old.video.easeOutWallMs
            syncVideo(fresh = changed, changed = changed)
            syncTilt()
            // Switching the feature OFF has to act now, not at the next thing the player
            // says. The row and the record are only ever created by a broadcast, so
            // without this they sat there — correctly drawn, from a config that no longer
            // wanted them — until the next track change, which on a paused player is
            // never. Turning it back ON is the other half, and lives on the front screen:
            // MainActivity asks the watcher to re-publish (see MEDIA_SYNC).
            if (!value.showMedia && media != null) {
                showMedia(active = false, title = "", artist = "", playing = false)
            }
            invalidate()
        }

    /** The last weather reading, or null. Set with the payload; the line draws it if fresh. */
    var weather: com.newrearui.launcher.data.WeatherReading? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    /** What the glass draws now: the setting, or for Auto, the sky outside. */
    private fun weatherMode(): String =
        Weather.effective(config.weather, shownWeather(), System.currentTimeMillis())

    /** The reading the page shows: the demo's in demo mode, else the real one if fresh. */
    private fun shownWeather(): com.newrearui.launcher.data.WeatherReading? =
        demoWeather() ?: weather?.takeIf { it.isFresh(System.currentTimeMillis()) }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Panel.Palette.TRACK; strokeCap = Paint.Cap.BUTT
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val scratch = RectF()

    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Panel.Palette.DIM; textSize = 18f
        typeface = resources.getFont(R.font.departure_mono)
    }
    private val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 22.5f; typeface = label.typeface
    }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 21f; typeface = label.typeface; textAlign = Paint.Align.RIGHT
    }
    private val barTrack = Paint().apply { color = Panel.Palette.TRACK }
    private val barFill = Paint()
    private val ray = resources.getDrawable(R.drawable.acrnm_ray, null)
    private val widgetsRenderer = RearWidgetsRenderer(context)
    private val mainScreensRenderer = MainScreensRenderer()
    var onMainScreenSelected: ((String) -> Unit)? = null
    private var selectorOpen = false
    private var selectorOpenFrom = 0f
    private var selectorOpenTo = 0f
    private var selectorOpenAt = 0L
    private var selectorFirstFramePending = false
    private var selectorFloat = 0f
    private var selectorTarget = 0
    private var selectorFrom = 0f
    private var selectorAt = 0L
    private var selectorMs = ControlCenter.SETTLE_MAX_MS
    private var selectorVel = 0f
    private var selectorDragging = false
    private var selectorDragStartFloat = 0f
    private var selectorWaitForLift = false
    private var selectorDownX = 0f
    private var selectorDownY = 0f
    private var selectorLongPressArmed = false
    private val selectorLongPress = Runnable {
        if (!selectorLongPressArmed || aod || locked || ambient || controlCenterProgress() > 0.05f ||
            snap.open || !pager.restingAt(clockPage)
        ) {
            selectorLongPressArmed = false
            return@Runnable
        }
        selectorLongPressArmed = false
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        openMainScreenSelector(SystemClock.uptimeMillis())
        selectorWaitForLift = true
        drag = Drag.UNDECIDED
        pager.onUp(SystemClock.uptimeMillis())
    }

    private fun selectorScreens(): List<String> {
        val list = config.enabledMainScreens
        return if (list.isNotEmpty()) list else PanelConfig.DEFAULT_MAIN_SCREENS
    }

    private fun selectorOpenProgress(nowMs: Long): Float {
        if (selectorOpenAt == 0L) return selectorOpenTo
        val elapsed = (nowMs - selectorOpenAt).coerceAtLeast(0L)
        val dur = ControlCenter.SETTLE_MAX_MS
        if (elapsed >= dur) {
            selectorOpenAt = 0L
            if (!selectorOpen) mainScreensRenderer.invalidateSelectorCache()
            return selectorOpenTo
        }
        animating = true
        return carouselPosition(selectorOpenFrom, selectorOpenTo, 0f, elapsed, dur).coerceIn(0f, 1f)
    }

    private fun currentSelectorFloat(nowMs: Long): Float {
        val maxIdx = (selectorScreens().size - 1).coerceAtLeast(0)
        if (selectorTarget > maxIdx) selectorTarget = maxIdx
        if (selectorDragging) return selectorFloat
        // Touch-down pauses a spring at its fractional position until drag or release.
        if (selectorAt == 0L) return selectorFloat.coerceIn(-0.35f, maxIdx + 0.35f)
        val elapsed = (nowMs - selectorAt).coerceAtLeast(0L)
        if (elapsed >= selectorMs) {
            selectorFloat = selectorTarget.toFloat()
            selectorAt = 0L
            return selectorFloat
        }
        selectorFloat = carouselPosition(selectorFrom, selectorTarget.toFloat(), selectorVel, elapsed, selectorMs)
        animating = true
        return selectorFloat
    }

    private fun openMainScreenSelector(nowMs: Long) {
        val screens = selectorScreens()
        val idx = screens.indexOf(config.activeMainScreen).coerceAtLeast(0)
        selectorOpenFrom = selectorOpenProgress(nowMs)
        selectorOpenTo = 1f
        selectorOpenAt = nowMs
        selectorFirstFramePending = selectorOpenFrom == 0f
        selectorOpen = true
        selectorTarget = idx
        selectorFloat = idx.toFloat()
        selectorFrom = idx.toFloat()
        selectorAt = 0L
        selectorDragging = false
        invalidate()
    }

    private fun closeMainScreenSelector(nowMs: Long) {
        selectorOpenFrom = selectorOpenProgress(nowMs)
        selectorOpenTo = 0f
        selectorOpenAt = nowMs
        selectorOpen = false
        selectorFirstFramePending = false
        selectorDragging = false
        selectorWaitForLift = false
        invalidate()
    }

    private fun closeMainScreenSelectorNow() {
        removeCallbacks(selectorLongPress)
        selectorLongPressArmed = false
        selectorOpen = false
        selectorFirstFramePending = false
        selectorOpenFrom = 0f
        selectorOpenTo = 0f
        mainScreensRenderer.invalidateSelectorCache()
        selectorOpenAt = 0L
        selectorDragging = false
        selectorWaitForLift = false
    }

    /** Preview helper for the front-screen Settings UI to toggle the hold-to-switch selector carousel. */
    fun setSelectorPreview(open: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (open) {
            val screens = selectorScreens()
            val idx = screens.indexOf(config.activeMainScreen).coerceAtLeast(0)
            if (!selectorOpen) {
                openMainScreenSelector(now)
            } else if (!selectorDragging && idx != selectorTarget) {
                selectorFrom = currentSelectorFloat(now)
                selectorTarget = idx
                selectorVel = 0f
                selectorMs = ControlCenter.settleMs(Math.abs(idx - selectorFrom) * MainScreensRenderer.EDIT_STRIDE, 0f)
                selectorAt = now
                invalidate()
            }
        } else if (selectorOpen || selectorOpenTo > 0f) {
            closeMainScreenSelector(now)
        }
    }

    private fun selectorTouch(event: android.view.MotionEvent): Boolean {
        if (!selectorOpen) return false
        val now = SystemClock.uptimeMillis()
        val screens = selectorScreens()
        val maxIdx = (screens.size - 1).coerceAtLeast(0)
        val stride = MainScreensRenderer.EDIT_STRIDE
        // If the selector just opened from a long-press, don't immediately close when that
        // opening finger lifts; let the user release cleanly (or keep dragging if they swipe!).
        if (selectorWaitForLift) {
            return when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    // A fresh down means the opening finger already lifted (e.g. system cancelled).
                    selectorWaitForLift = false
                    selectorDownX = event.x
                    selectorDownY = event.y
                    selectorDragStartFloat = currentSelectorFloat(now)
                    selectorFloat = selectorDragStartFloat
                    selectorAt = 0L
                    selectorDragging = false
                    gestureVx = 0f; gestureVy = 0f
                    gestureLastX = event.x; gestureLastY = event.y; gestureLastAt = event.eventTime
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(event.x - downX) >= DRAG_SLOP * 1.6f) {
                        selectorWaitForLift = false
                        selectorDownX = event.x
                        selectorDownY = event.y
                        selectorDragStartFloat = currentSelectorFloat(now)
                        selectorAt = 0L
                        selectorDragging = true
                        gestureVx = 0f; gestureVy = 0f
                        gestureLastX = event.x; gestureLastY = event.y; gestureLastAt = event.eventTime
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    selectorWaitForLift = false
                    true
                }
                else -> true
            }
        }
        return when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                selectorDownX = event.x
                selectorDownY = event.y
                selectorDragStartFloat = currentSelectorFloat(now)
                selectorFloat = selectorDragStartFloat
                selectorAt = 0L
                selectorDragging = false
                gestureVx = 0f; gestureVy = 0f
                gestureLastX = event.x; gestureLastY = event.y; gestureLastAt = event.eventTime
                true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                trackGesture(event.x, event.y, event.eventTime)
                if (!selectorDragging && Math.abs(event.x - selectorDownX) >= DRAG_SLOP) {
                    selectorDragging = true
                }
                if (selectorDragging) {
                    val raw = selectorDragStartFloat + (selectorDownX - event.x) / stride
                    // Soft rubber-band resistance past ends so it never feels hard-clamped.
                    selectorFloat = when {
                        raw < 0f -> raw * 0.35f
                        raw > maxIdx -> maxIdx + (raw - maxIdx) * 0.35f
                        else -> raw
                    }
                    invalidate()
                }
                true
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (selectorDragging) {
                    val velocityX = if (event.eventTime - gestureLastAt > 80L) 0f else gestureVx
                    val nextTarget = carouselDestination(selectorDragStartFloat, selectorFloat, velocityX, maxIdx, 0.5f)
                    val towardPx = if (nextTarget > selectorFloat) -velocityX else velocityX
                    val cappedPx = minOf(towardPx.coerceAtLeast(0f), ControlCenter.SPEED_MAX)
                    val dir = if (nextTarget > selectorFloat) 1f else -1f
                    selectorFrom = selectorFloat
                    selectorTarget = nextTarget
                    selectorVel = dir * (cappedPx / stride)
                    selectorMs = ControlCenter.settleMs(Math.abs(nextTarget - selectorFrom) * stride, cappedPx)
                    selectorAt = now
                    selectorDragging = false
                    invalidate()
                } else {
                    selectorTarget = Math.round(selectorFloat).coerceIn(0, maxIdx)
                    val cardL = MainScreensRenderer.EDIT_CARD_LEFT
                    val cardR = cardL + MainScreensRenderer.EDIT_CARD_W
                    when {
                        event.x < cardL - 8f && selectorTarget > 0 -> {
                            selectorFrom = currentSelectorFloat(now)
                            selectorTarget = (selectorTarget - 1).coerceAtLeast(0)
                            selectorVel = 0f
                            selectorMs = ControlCenter.settleMs(stride, 0f)
                            selectorAt = now
                            invalidate()
                        }
                        event.x > cardR + 8f && selectorTarget < maxIdx -> {
                            selectorFrom = currentSelectorFloat(now)
                            selectorTarget = (selectorTarget + 1).coerceAtMost(maxIdx)
                            selectorVel = 0f
                            selectorMs = ControlCenter.settleMs(stride, 0f)
                            selectorAt = now
                            invalidate()
                        }
                        else -> {
                            val picked = screens[selectorTarget.coerceIn(0, maxIdx)]
                            if (picked != config.activeMainScreen) {
                                config = config.copy(activeMainScreen = picked)
                                onMainScreenSelected?.invoke(picked)
                            }
                            selectorFrom = selectorFloat
                            selectorVel = 0f
                            selectorMs = ControlCenter.settleMs(Math.abs(selectorTarget - selectorFrom) * stride, 0f)
                            selectorAt = now
                            closeMainScreenSelector(now)
                        }
                    }
                }
                true
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                selectorDragging = false
                selectorFrom = selectorFloat
                selectorVel = 0f
                selectorMs = ControlCenter.settleMs(Math.abs(selectorTarget - selectorFrom) * stride, 0f)
                selectorAt = now
                invalidate()
                true
            }
            else -> true
        }
    }

    private val rearDisplayGeometry: RearGeometry by lazy { RearGeometry.of(context) }

    private fun betweenCamerasLockBox(): PortalSheet.Box {
        val aspect = if (fitY > 0f && lab == null) fitY / fitX else (rearDisplayGeometry.fitY / rearDisplayGeometry.fitX)
        return PortalSheet.lockCloseButton(rearDisplayGeometry.cutoutUnits, aspect)
    }

    private var cachedWeatherOnlySrc: PanelConfig? = null
    private var cachedWeatherOnlyVal: PanelConfig? = null

    private fun weatherMainOnlyConfig(): PanelConfig {
        cachedWeatherOnlyVal?.takeIf { cachedWeatherOnlySrc === config }?.let { return it }
        val built = config.copy(
            // This renders the main screen itself, rather than its duplicate drawer card.
            activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK,
            widgets = config.effectiveWidgets.copy(
                fullscreen = true,
                fullscreenCarousel = true,
                upcomingAlarmEnabled = false,
                weather = config.effectiveWidgets.weather.copy(frame = config.effectiveWidgets.weather.frame.copy(enabled = true)),
                clockTimer = config.effectiveWidgets.clockTimer.copy(frame = config.effectiveWidgets.clockTimer.frame.copy(enabled = false)),
                charging = config.effectiveWidgets.charging.copy(frame = config.effectiveWidgets.charging.frame.copy(enabled = false)),
                system = config.effectiveWidgets.system.copy(frame = config.effectiveWidgets.system.frame.copy(enabled = false)),
                timer = config.effectiveWidgets.timer.copy(frame = config.effectiveWidgets.timer.frame.copy(enabled = false)),
                note = config.effectiveWidgets.note.copy(frame = config.effectiveWidgets.note.frame.copy(enabled = false)),
                fitness = config.effectiveWidgets.fitness.copy(frame = config.effectiveWidgets.fitness.frame.copy(enabled = false)),
            ),
        )
        cachedWeatherOnlySrc = config
        cachedWeatherOnlyVal = built
        return built
    }

    private fun drawWeatherMainScreenBackdrop(
        canvas: Canvas,
        fadeToBlack: Float = 0f,
        cornerRadius: Float = cornerRadius(),
    ) {
        widgetsRenderer.drawFullscreenPageBackdrop(
            canvas = canvas,
            config = weatherMainOnlyConfig(),
            reading = shownWeather(),
            topOffset = 0f,
            panelW = Panel.WIDTH.toFloat(),
            panelH = Panel.HEIGHT.toFloat(),
            fadeToBlack = fadeToBlack,
            nowMs = frameNowMs,
            carouselFloat = 0f,
            screenCornerRadius = cornerRadius,
            allowExternalOverrides = false,
            drawWeatherSky = true,
        )
    }

    private fun drawWeatherMainScreen(
        canvas: Canvas,
        fadeToBlack: Float = 0f,
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        recordTouchBounds: Boolean = true,
        betweenCamBox: PortalSheet.Box = betweenCamerasLockBox(),
        drawBackground: Boolean = true,
        contentAlpha: Float = 1f,
    ) {
        val weatherOnlyConfig = weatherMainOnlyConfig()
        if (drawBackground) {
            widgetsRenderer.drawFullscreenPageBackdrop(
                canvas = canvas,
                config = weatherOnlyConfig,
                reading = shownWeather(),
                topOffset = 0f,
                panelW = Panel.WIDTH.toFloat(),
                panelH = Panel.HEIGHT.toFloat(),
                fadeToBlack = fadeToBlack,
                nowMs = frameNowMs,
                carouselFloat = 0f,
                screenCornerRadius = cornerRadius(),
                allowExternalOverrides = false,
                drawWeatherSky = true,
            )
        }
        val effAlpha = contentAlpha.coerceIn(0f, 1f)
        if (effAlpha <= 0.004f) return
        val widgetsFace = resolveWidgetFaceFor(config.effectiveWidgets.weather.frame.font)
        widgetsRenderer.draw(
            canvas = canvas,
            config = weatherOnlyConfig,
            typeface = widgetsFace.typeface(PanelType.BODY),
            weather = shownWeather(),
            pageAlpha = effAlpha,
            aodBlend = fadeToBlack,
            nowMs = frameNowMs,
            fullscreen = true,
            carouselFloat = 0f,
            face = widgetsFace,
            topClearance = 0f,
            screenCornerRadius = cornerRadius(),
            leftInset = leftInset,
            topInset = topInset,
            bottomInset = bottomInset,
            allowExternalOverrides = false,
            faceResolver = ::resolveWidgetFaceFor,
            recordTouchBounds = recordTouchBounds,
        ) { _, _, _, _, _ -> false }
        if (config.weatherMainShowCamera) {
            val camAlpha = ((1f - fadeToBlack.coerceIn(0f, 1f)) * effAlpha).coerceIn(0f, 1f)
            if (camAlpha > 0.004f) {
                drawWeatherPillCameraButton(canvas, betweenCamBox, alpha = camAlpha)
            }
        }
    }

    private fun drawWeatherPillCameraButton(
        canvas: Canvas,
        box: PortalSheet.Box,
        alpha: Float,
    ) {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.004f) return
        drawBetweenCamerasShortcut(
            canvas = canvas,
            box = box,
            theme = config.theme,
            fillColor = android.graphics.Color.argb((0.22f * 255f * a).toInt().coerceIn(0, 255), 255, 255, 255),
            strokeColor = 0,
            strokeWidth = 0f,
            iconColor = android.graphics.Color.argb((245f * a).toInt().coerceIn(0, 255), 255, 255, 255),
            fillPaint = barFill,
            strokePaint = null,
            iconPaint = iconPaint,
            ovalRect = discRect,
        )
    }

    private fun drawMainScreenContent(
        canvas: Canvas,
        screenId: String,
        fadeToBlack: Float = 0f,
        recordTouchBounds: Boolean = true,
        hitOffsetX: Float = 0f,
        hitOffsetY: Float = 0f,
        drawBackground: Boolean = true,
        contentAlpha: Float = 1f,
    ) {
        val tf = extrasDate.typeface ?: label.typeface
        val is24h = !config.twelveHour(isPhone24h())
        val (contentLeft, topEdge, bottomEdge) = resolvedAodEdges()
        val leftInset = (contentLeft - WidgetLayout.SAFE_LEFT).coerceAtLeast(0f)
        val topBase = if (screenId == PanelConfig.MAIN_SCREEN_MI_FITNESS) 24f else WidgetLayout.SAFE_TOP
        val topInset = (topEdge - topBase).coerceAtLeast(0f)
        val bottomBase = if (screenId == PanelConfig.MAIN_SCREEN_MI_FITNESS) 548f else WidgetLayout.SAFE_BOTTOM
        val bottomInset = (bottomEdge - (Panel.HEIGHT - bottomBase)).coerceAtLeast(0f)
        val betweenCamBox = betweenCamerasLockBox()
        if (!renderingStaticClockPreview && screenId == PanelConfig.MAIN_SCREEN_WEATHER &&
            config.effectiveWidgets.fullscreenWeatherBg && fadeToBlack < 0.99f
        ) {
            animating = true
        }
        when {
            screenId == PanelConfig.MAIN_SCREEN_MI_FITNESS -> {
                val fitnessFont = config.fitnessMainScreenFont ?: config.font
                val fitnessTf = if (fitnessFont != null) {
                    resolveWidgetFaceFor(fitnessFont).typeface(PanelType.BODY)
                } else tf
                mainScreensRenderer.drawMiFitnessScreen(
                    canvas = canvas,
                    config = config,
                    typeface = fitnessTf,
                    cornerRadius = cornerRadius(),
                    is24h = is24h,
                    fadeToBlack = fadeToBlack,
                    leftInset = leftInset,
                    topInset = topInset,
                    bottomInset = bottomInset,
                    betweenCamerasBox = betweenCamBox,
                    drawBackground = drawBackground,
                    contentAlpha = contentAlpha,
                )
                if (recordTouchBounds) {
                    val camVisible = contentAlpha > 0.5f && config.fitnessMainShowCamera && !ambient && backdropFade(frameNowMs) < 0.9f
                    weatherCameraButton = if (camVisible) {
                        android.graphics.RectF(
                            betweenCamBox.left + hitOffsetX,
                            betweenCamBox.top + hitOffsetY,
                            betweenCamBox.right + hitOffsetX,
                            betweenCamBox.bottom + hitOffsetY,
                        )
                    } else null
                }
            }
            screenId == PanelConfig.MAIN_SCREEN_WEATHER -> {
                drawWeatherMainScreen(
                    canvas = canvas,
                    fadeToBlack = fadeToBlack,
                    leftInset = leftInset,
                    topInset = topInset,
                    bottomInset = bottomInset,
                    recordTouchBounds = recordTouchBounds,
                    betweenCamBox = betweenCamBox,
                    drawBackground = drawBackground,
                    contentAlpha = contentAlpha,
                )
                if (recordTouchBounds) {
                    val camVisible = contentAlpha > 0.5f && config.weatherMainShowCamera && !ambient && backdropFade(frameNowMs) < 0.9f
                    weatherCameraButton = if (camVisible) {
                        android.graphics.RectF(
                            betweenCamBox.left + hitOffsetX,
                            betweenCamBox.top + hitOffsetY,
                            betweenCamBox.right + hitOffsetX,
                            betweenCamBox.bottom + hitOffsetY,
                        )
                    } else null
                }
            }
            else -> {
                // Static hardware GPU snapshot of the user's ACTUAL Clock screen
                // (real Silk/ColorBends/Metal/Image/Video wallpaper + real Glass/Analog/Digital clock).
                renderingStaticClockPreview = true
                try {
                    drawPanelPicture(canvas)
                } finally {
                    renderingStaticClockPreview = false
                }
            }
        }
    }

    private var renderingStaticClockPreview = false

    private fun drawMainScreenSelector(canvas: Canvas, openP: Float) {
        val screens = selectorScreens()
        val scroll = currentSelectorFloat(frameNowMs)
        // The rear selector owns its snapshots until close. Settings previews remain live.
        val cacheTag = if (interactive) "rear" else {
            val minuteBucket = System.currentTimeMillis() / 60_000L
            "$minuteBucket|${config.hashCode()}|${shownWeather()?.hashCode()}"
        }
        mainScreensRenderer.drawSelectorOverlay(
            canvas = canvas,
            screens = screens,
            scrollFloat = scroll,
            openProgress = openP,
            cacheTag = cacheTag,
            cardWidthPx = width.coerceAtLeast(1),
            cardHeightPx = height.coerceAtLeast(1),
            typeface = extrasDate.typeface ?: label.typeface,
            cornerRadius = cornerRadius(),
        ) { c, id ->
            drawMainScreenContent(c, id, recordTouchBounds = false)
        }
    }
    private var widgetsNoticing = 0f
    private var widgetsDx = 0f
    private var widgetsDy = 0f
    private var widgetsFullscreenPresence = 0f
    private var widgetsFullscreenDy = 0f
    private var widgetsMainTextKeepNow = 1f
    private var widgetsBlurNow = 0f
    private val widgetsMotionSpring = PhysicsSpring(stiffness = 380f, dampingRatio = 0.80f, restEpsilon = 0.0008f)
    private val widgetsBackdropSpring = PhysicsSpring(stiffness = 310f, dampingRatio = 0.96f, restEpsilon = 0.0008f)
    private var widgetsSpringsPrimed = false
    private var widgetsWasDragging = false
    private var last24hCheckMs = Long.MIN_VALUE
    private var cachedPhone24h = true
    private fun isPhone24h(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - last24hCheckMs > 5_000L || last24hCheckMs == Long.MIN_VALUE) {
            last24hCheckMs = now
            cachedPhone24h = android.text.format.DateFormat.is24HourFormat(context)
        }
        return cachedPhone24h
    }
    private val widgetsBgNode = android.graphics.RenderNode("widgets-bg")
    private val widgetsBgBlurEffects = arrayOfNulls<android.graphics.RenderEffect>(WIDGETS_BG_BLUR_STEPS + 1)
    private val widgetsBgDimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var widgetsBgCacheKey: Long = Long.MIN_VALUE
    private var widgetsBgCachedScale = 1f

    private fun isActiveMainBackgroundAnimated(): Boolean = when {
        !renderingStaticClockPreview && !previewForceClock && config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER -> true
        !renderingStaticClockPreview && !previewForceClock && config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS -> false
        else -> config.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.SHADER ||
            config.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.VIDEO ||
            weatherReady ||
            config.parallaxTilt
    }

    /** Draw ONLY the active main screen's background (Clock wallpaper, Weather sky, or Mi Fitness gradient) without text/UI. */
    private fun drawActiveMainScreenBackground(canvas: Canvas, fadeToBlack: Float) {
        when {
            !renderingStaticClockPreview && !previewForceClock && config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER -> {
                drawWeatherMainScreenBackdrop(canvas, fadeToBlack = fadeToBlack, cornerRadius = 0f)
            }
            !renderingStaticClockPreview && !previewForceClock && config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS -> {
                mainScreensRenderer.drawMiFitnessScreen(
                    canvas = canvas,
                    config = config,
                    typeface = null,
                    cornerRadius = 0f,
                    fadeToBlack = fadeToBlack,
                    drawBackground = true,
                    contentAlpha = 0f,
                )
            }
            else -> {
                drawWeatheredGround(canvas)
            }
        }
    }

    /**
     * Live GPU Gaussian-blurred + slightly darkened backdrop for the fullscreen Widgets page.
     * Downscales the offscreen blur target (1/4 res for >=8px blur, 1/2 res below) and pre-caches
     * discrete RenderEffects by 0.5px steps so pulls & widget swipes stay locked at 60/120fps.
     */
    private fun drawWidgetsBlurredBackground(canvas: Canvas, progress: Float, fadeToBlack: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (fadeToBlack >= 0.996f) {
            canvas.drawColor(0xFF000000.toInt())
            return
        }
        val eased = Tween.easeInOut(p)
        val blurRadius = WIDGETS_BG_BLUR * eased
        val blurStep = if (blurRadius > 0.5f) Math.round(blurRadius * 2f).coerceIn(1, WIDGETS_BG_BLUR_STEPS) else 0
        val dimAlpha = (WIDGETS_BG_DIM * eased * (1f - fadeToBlack) * 255f).toInt().coerceIn(0, 255)
        val recorder = canvas as? android.graphics.RecordingCanvas
        if (recorder != null && blurStep > 0) {
            val downScale = if (blurRadius >= 8f) 0.25f else 0.5f
            val bw = Math.ceil((Panel.WIDTH * downScale).toDouble()).toInt().coerceAtLeast(1)
            val bh = Math.ceil((Panel.HEIGHT * downScale).toDouble()).toInt().coerceAtLeast(1)
            val cacheKey = (config.hashCode().toLong() shl 24) xor
                (blurStep.toLong() shl 12) xor
                Math.round(fadeToBlack * 255f).toLong()
            val mustRecord = isActiveMainBackgroundAnimated() ||
                !widgetsBgNode.hasDisplayList() ||
                widgetsBgCacheKey != cacheKey ||
                widgetsBgCachedScale != downScale
            if (mustRecord) {
                widgetsBgNode.setPosition(0, 0, bw, bh)
                val bgInto = widgetsBgNode.beginRecording(bw, bh)
                try {
                    bgInto.scale(downScale, downScale)
                    drawActiveMainScreenBackground(bgInto, fadeToBlack)
                } finally {
                    widgetsBgNode.endRecording()
                }
                val effect = widgetsBgBlurEffects[blurStep] ?: run {
                    val r = (blurStep * 0.5f) * downScale
                    android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                        .also { widgetsBgBlurEffects[blurStep] = it }
                }
                widgetsBgNode.setRenderEffect(effect)
                widgetsBgCacheKey = cacheKey
                widgetsBgCachedScale = downScale
            }
            val inv = 1f / downScale
            recorder.save()
            recorder.scale(inv, inv)
            recorder.drawRenderNode(widgetsBgNode)
            recorder.restore()
        } else {
            drawActiveMainScreenBackground(canvas, fadeToBlack)
        }
        if (dimAlpha > 0) {
            widgetsBgDimPaint.color = dimAlpha shl 24
            canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), widgetsBgDimPaint)
        }
    }
    private var widgetsPageWasWanted = false
    private val widgetsSolidBgPaint = Paint()
    private var widgetCarouselTarget = 0
    private var widgetCarouselFloat = 0f
    private var widgetCarouselFrom = 0f
    private var widgetCarouselAt = 0L
    private var widgetCarouselMs = ControlCenter.SETTLE_MAX_MS
    private var widgetCarouselVel = 0f
    private var widgetCarouselDragging = false
    private var volumeDragArmed = false
    private var scrubDragArmed = false
    private var widgetTapAction = 0

    private fun isOnEmptyTimerSetter(): Boolean {
        if (!wantsFullscreenWidgetsPage() || pager.page != fullscreenWidgetsPage()) return false
        if (widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime()).active) return false
        val slots = widgetsRenderer.carouselSlotKeys(config, SystemClock.elapsedRealtime())
        return if (config.effectiveWidgets.fullscreenCarousel) {
            val idx = widgetCarouselTarget.coerceIn(0, (slots.size - 1).coerceAtLeast(0))
            slots.getOrNull(idx) == WidgetId.CLOCK_TIMER.name
        } else {
            slots == listOf(WidgetId.CLOCK_TIMER.name)
        }
    }

    /** Swipe up to the active main screen simultaneously when dimming to sleep from an unstarted Timer setter. */
    fun scrollUpFromEmptyTimerIfNeeded() {
        if (!aod && !selectorOpen && isOnEmptyTimerSetter()) {
            pager.goTo(clockPage, SystemClock.uptimeMillis(), AOD_FADE_MS.toFloat())
            invalidate()
        }
    }

    var onExternalTimerCommand: ((ExternalClockTimer, String) -> Unit)? = null
    var onExternalAlarmCommand: ((ExternalClockAlarm, String) -> Unit)? = null
    var onLocalTimerRinging: ((Boolean) -> Unit)? = null

    private var lastResolvedAlarmActive = false
    private var lastResolvedTimerActive = false

    private fun focusActiveWidgetSlot(slotKey: String) {
        val nowEl = SystemClock.elapsedRealtime()
        val slots = widgetsRenderer.carouselSlotKeys(config, nowEl)
        val targetIdx = slots.indexOf(slotKey).coerceAtLeast(0)
        carouselIds = slots
        widgetCarouselTarget = targetIdx
        widgetCarouselFloat = targetIdx.toFloat()
        widgetCarouselFrom = targetIdx.toFloat()
        widgetCarouselAt = 0L
        widgetCarouselDragging = false
        if (wantsFullscreenWidgetsPage()) {
            val wPage = (if (mediaPageAvailable()) 1 else 0) + 1
            pager.pages = maxOf(pager.pages, wPage + 1)
            pager.jumpTo(wPage)
            if (aod) aodReturnPage = wPage
        }
    }

    private fun checkActiveAlarmOrTimerFocus(skipSlotJump: Boolean = false) {
        val nowEl = SystemClock.elapsedRealtime()
        val alarmNow = widgetsRenderer.resolvedAlarm(config).active
        val timerNow = widgetsRenderer.resolvedTimer(nowEl).active
        val alarmAppeared = alarmNow && !lastResolvedAlarmActive
        val timerAppeared = timerNow && !lastResolvedTimerActive
        lastResolvedAlarmActive = alarmNow
        lastResolvedTimerActive = timerNow
        if (!skipSlotJump) {
            when {
                alarmAppeared -> focusActiveWidgetSlot(RearWidgetsRenderer.ALARM_SLOT_KEY)
                timerAppeared -> focusActiveWidgetSlot(WidgetId.CLOCK_TIMER.name)
            }
        }
    }

    fun hasActiveAlarmOrTimer(): Boolean =
        widgetsRenderer.resolvedAlarm(config).active ||
            widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime()).active

    fun refreshClockAlarmsAndTimersNow() {
        widgetsRenderer.clearAlarmPollCache()
        checkActiveAlarmOrTimerFocus()
        invalidate()
    }

    private fun focusAndWakeRingingWidget(wasRinging: Boolean, slotKey: String) {
        if (wasRinging) return
        focusActiveWidgetSlot(slotKey)
        onUrgent?.invoke(aod || !displayAwake)
    }

    fun setExternalClockTimer(state: ExternalClockTimer) {
        val prev = widgetsRenderer.externalClockTimer
        val wasRinging = prev.ringing
        widgetsRenderer.setExternalClockTimer(state)
        checkActiveAlarmOrTimerFocus()
        if (state.ringing) {
            focusAndWakeRingingWidget(wasRinging, WidgetId.CLOCK_TIMER.name)
        }
        invalidate()
    }

    fun setExternalClockAlarm(state: ExternalClockAlarm) {
        val prev = widgetsRenderer.externalClockAlarm
        val wasRinging = prev.ringing
        widgetsRenderer.setExternalClockAlarm(state)
        checkActiveAlarmOrTimerFocus()
        if (state.ringing) {
            focusAndWakeRingingWidget(wasRinging, RearWidgetsRenderer.ALARM_SLOT_KEY)
        }
        invalidate()
    }

    private var carouselIds = emptyList<String>()

    private fun widgetCarouselCount(nowMs: Long): Int {
        val ids = widgetsRenderer.carouselSlotKeys(config, nowMs)
        if (ids != carouselIds) {
            val selected = carouselIds.getOrNull(widgetCarouselTarget)
            val index = if (selected == null) -1 else ids.indexOf(selected)
            if (index >= 0) {
                val shift = index - widgetCarouselTarget
                widgetCarouselFrom += shift
                widgetCarouselFloat += shift
                widgetCarouselTarget = index
            } else {
                widgetCarouselTarget = widgetCarouselTarget.coerceAtMost((ids.size - 1).coerceAtLeast(0))
                widgetCarouselFloat = widgetCarouselTarget.toFloat()
                widgetCarouselFrom = widgetCarouselFloat
                widgetCarouselAt = 0L
            }
            carouselIds = ids
        }
        return ids.size
    }

    fun setWidgetCarouselIndex(index: Int) {
        val now = SystemClock.uptimeMillis()
        val count = widgetCarouselCount(now)
        val target = index.coerceIn(0, (count - 1).coerceAtLeast(0))
        if (target == widgetCarouselTarget && !widgetCarouselDragging) return
        widgetCarouselFrom = currentWidgetCarousel(now)
        widgetCarouselTarget = target
        widgetCarouselVel = 0f
        widgetCarouselMs = ControlCenter.settleMs(kotlin.math.abs(target - widgetCarouselFrom) * (Panel.WIDTH + RearWidgetsRenderer.CAROUSEL_GAP), 0f)
        widgetCarouselAt = now
        widgetCarouselDragging = false
        invalidate()
    }

    private fun currentWidgetCarousel(nowMs: Long): Float {
        val maxIdx = (widgetCarouselCount(nowMs) - 1).coerceAtLeast(0)
        if (widgetCarouselTarget > maxIdx) widgetCarouselTarget = maxIdx
        if (widgetCarouselDragging) return widgetCarouselFloat
        if (widgetCarouselAt == 0L) {
            widgetCarouselFloat = widgetCarouselTarget.toFloat()
            return widgetCarouselFloat
        }
        val elapsed = (nowMs - widgetCarouselAt).coerceAtLeast(0L)
        if (elapsed >= widgetCarouselMs) {
            widgetCarouselFloat = widgetCarouselTarget.toFloat()
            widgetCarouselAt = 0L
            return widgetCarouselFloat
        }
        widgetCarouselFloat = carouselPosition(
            widgetCarouselFrom,
            widgetCarouselTarget.toFloat(),
            widgetCarouselVel,
            elapsed,
            widgetCarouselMs,
        )
        animating = true
        return widgetCarouselFloat
    }

    private fun wantsFullscreenWidgetsPage(): Boolean =
        config.effectiveWidgets.fullscreen

    fun fullscreenWidgetsPage(): Int = clockPage + 1

    private fun isShowingFullscreenWidgets(): Boolean =
        wantsFullscreenWidgetsPage() && (pager.page == fullscreenWidgetsPage() || widgetsFullscreenPresence > 0.5f)

    /**
     * The record, decoded once.
     *
     * Not scaled on the way in: inScaled would resample it for the device's density, and
     * this is drawn to a radius the panel works out for itself rather than to anything
     * measured in dp. The file is cropped to the disc, so the bitmap's edge IS the
     * record's edge and it can be drawn straight into the disc's own square.
     */
    private val recordArt: android.graphics.Bitmap? by lazy {
        runCatching {
            android.graphics.BitmapFactory.decodeResource(
                resources, R.drawable.vinyl_record,
                android.graphics.BitmapFactory.Options().apply { inScaled = false },
            )
        }.getOrNull()
    }

    private val recordRect = android.graphics.RectF()

    /**
     * The shake of a running deck, in degrees.
     *
     * A record on a turntable is never quite still and never quite regular: the platter
     * has play in it, the stylus drags, and the whole thing trembles a fraction of a degree
     * either way. This panel's disc does not spin — its highlight is fixed, and turning it
     * would turn the lamp with it — so a small shake is the only thing left that can say
     * the deck is running rather than parked.
     *
     * Every step reverses: the disc travels back through where it started and past it, by
     * a fresh amount each time. That is what keeps it from reading as a pendulum. A fixed
     * magnitude, or a magnitude that did not alternate, gives a rocking motion the eye
     * locks onto within a second and then cannot stop watching.
     */
    private fun vinylWobble(m: Media): Float {
        val now = frameNowMs
        if (wobbleAt == 0L) {
            wobbleAt = now
            wobbleTo = nextWobble(-1f)
        }
        var t = (now - wobbleAt).toFloat() / VINYL_WOBBLE_MS
        if (t >= 1f) {
            wobbleFrom = wobbleTo
            // Stopped, it comes to rest square rather than stopping wherever it was.
            wobbleTo = if (m.playing) nextWobble(wobbleFrom) else 0f
            wobbleAt = now
            t = 0f
        }
        val moving = m.playing ||
            Math.abs(wobbleFrom) > 0.01f || Math.abs(wobbleTo) > 0.01f
        if (moving) animating = true
        return wobbleFrom + (wobbleTo - wobbleFrom) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }

    /** The other way from [from], by a fresh amount. See vinylWobble. */
    private fun nextWobble(from: Float): Float {
        val mag = VINYL_WOBBLE_MIN +
            Math.random().toFloat() * (VINYL_WOBBLE_MAX - VINYL_WOBBLE_MIN)
        return if (from > 0f) -mag else mag
    }

    private var wobbleAt = 0L
    private var wobbleFrom = 0f
    private var wobbleTo = 0f

    /**
     * How bright the panel's own backdrop is, in twenty-five cells. See GlassLuminance.
     *
     * Rebuilt when the backdrop or its eased colors change. The reference reads its backdrop
     * back from a layer every frame; this panel avoids that GPU readback except while a
     * color is actively transitioning.
     */
    private val lumCells = FloatArray(GlassLuminance.SIDE * GlassLuminance.SIDE)
    private var lumKey: String? = null

    private fun refreshLuminance() {
        when (config.effectiveBackdrop) {
            com.newrearui.launcher.data.BackdropKind.SHADER -> {
                when {
                    metalOn -> {
                        val look = animatedMetalPreset()
                        val key = "shader|${silkLook()}|$look"
                        if (lumKey == key) return
                        lumKey = key
                        com.newrearui.launcher.ui.glass.LiquidMetal.cells(GlassLuminance.SIDE, config.metal, look).copyInto(lumCells)
                    }
                    bendsOn -> {
                        val look = animatedBendsLook()
                        val key = "shader|${silkLook()}|$look"
                        if (lumKey == key) return
                        lumKey = key
                        com.newrearui.launcher.ui.glass.ColorBends.cells(
                            GlassLuminance.SIDE, Panel.WIDTH, Panel.HEIGHT, look,
                        ).copyInto(lumCells)
                    }
                    stockOn -> {
                        val tint = animatedStockTint()
                        val light = animatedStockLight()
                        val key = "shader|${silkLook()}|$tint|$light"
                        if (lumKey == key) return
                        lumKey = key
                        LiveGround.cells(
                            GlassLuminance.SIDE, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
                            tint, LIVE_GROUND_SEED, light = light,
                        ).copyInto(lumCells)
                    }
                    else -> {
                        val color = animatedSilkColor()
                        val color2 = animatedSilkColor2()
                        val key = "shader|${silkLook()}|$color|$color2"
                        if (lumKey == key) return
                        lumKey = key
                        com.newrearui.launcher.ui.glass.Silk.cells(
                            GlassLuminance.SIDE, color, color2, config.shaderScale, config.shaderRotation,
                        ).copyInto(lumCells)
                    }
                }
                return
            }
            com.newrearui.launcher.data.BackdropKind.VIDEO -> {
                val v = config.video
                val background = colorFor("bg", config.background or (0xFF shl 24))
                val key = "video|" + v.clipPath + "|" + v.opacity + "|" + background
                if (lumKey == key) return
                lumKey = key
                // The clip at its opacity over the colour behind, as the panes see it.
                if (v.luminance.size == lumCells.size) VideoLuminance.blend(v.luminance, v.opacity, background).copyInto(lumCells)
                else lumCells.fill(GlassLuminance.of(background))
                return
            }
            else -> Unit
        }
        val background = colorFor("bg", config.background or (0xFF shl 24))
        // The picture only while it is the background: switching to a colour keeps it stored.
        val path = config.backdrop.imagePath.takeIf { config.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.IMAGE }
        val key = (path ?: "-") + "|" + background + "|" +
            config.backdrop.panX + "," + config.backdrop.panY + "," + config.backdrop.zoom +
            "|" + config.backdrop.opacity
        if (key == lumKey) return
        lumKey = key

        // THE PANEL'S BACKDROP, not the file's contents. The image is panned and zoomed
        // into place, so averaging the bitmap would describe a picture nobody is looking
        // at. Drawing it the way the panel draws it, into a five-by-five, gives the same
        // answer the reference gets from reading its own layer back.
        val small = android.graphics.Bitmap.createBitmap(
            GlassLuminance.SIDE, GlassLuminance.SIDE,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        val into = Canvas(small)
        into.drawColor(background)
        val bmp = if (path != null) backdropCache.of(path) else null
        if (bmp != null) {
            into.scale(
                GlassLuminance.SIDE / Panel.WIDTH.toFloat(),
                GlassLuminance.SIDE / Panel.HEIGHT.toFloat(),
            )
            panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
            artPaint.alpha = (255 * config.backdrop.opacity.coerceIn(0f, 1f)).toInt()
            into.drawBitmap(
                bmp, null,
                ArtPlacement.destination(
                    panelRect, bmp.width, bmp.height,
                    config.backdrop.panX, config.backdrop.panY, config.backdrop.zoom,
                ),
                artPaint,
            )
            artPaint.alpha = 255
        }
        for (y in 0 until GlassLuminance.SIDE) {
            for (x in 0 until GlassLuminance.SIDE) {
                lumCells[y * GlassLuminance.SIDE + x] =
                    GlassLuminance.of(small.getPixel(x, y))
            }
        }
        small.recycle()
    }

    /**
     * The tint for a CLEAR pane at [rect] — one with no colour of its own.
     *
     * Distinct from [reactive], which adjusts a tint a pane already has. These have none
     * on purpose, so there is nothing to adjust; what they get instead is a tint only
     * where clear glass stops working, which is at the two ends and not in the middle.
     */
    private fun clearReactive(rect: android.graphics.RectF): Int {
        if (!config.theme.isGlass) return Glass.DISC_TINT
        refreshLuminance()
        return GlassLuminance.clearTint(
            GlassLuminance.average(
                lumCells, rect.left, rect.top, rect.right, rect.bottom,
                Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
            ),
        )
    }

    /**
     * A piece of glass at [rect] under the chosen [style]: its tint, reacting to the
     * brightness behind it or behind the whole panel. See GlassTint.
     */
    private fun styledTint(style: com.newrearui.launcher.data.GlassStyle, rect: android.graphics.RectF): Int {
        labLuminance?.let { return GlassTint.of(style, it(rect), it(null)) }
        refreshLuminance()
        val local = GlassLuminance.average(
            lumCells, rect.left, rect.top, rect.right, rect.bottom,
            Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
        )
        return GlassTint.of(style, local, lumCells.average().toFloat())
    }

    /** Optional per-element [GlassStyle] key + override active during the current element's draw pass. */
    private var activeGlassKey: String? = null
    private var activeGlassStyleOverride: com.newrearui.launcher.data.GlassStyle? = null
    private val glassStyleTweens = HashMap<String, GlassStyleTween>(8)

    private class GlassStyleTween {
        private var seeded = false
        private var from = com.newrearui.launcher.data.GlassStyle.DEFAULT
        private var to = com.newrearui.launcher.data.GlassStyle.DEFAULT
        private var startMs = 0L
        private var durationMs = GLASS_EFFECT_MS
        private val colorTween = ColorTween()
        private val opaqueColorTween = ColorTween()
        private val outlineColorTween = ColorTween()

        fun advance(target: com.newrearui.launcher.data.GlassStyle, nowMs: Long): Pair<com.newrearui.launcher.data.GlassStyle, Boolean> {
            if (!seeded) {
                seeded = true
                from = target
                to = target
                startMs = nowMs
                colorTween.advance(target.color, nowMs, GLASS_COLOR_MS)
                opaqueColorTween.advance(target.opaqueColor, nowMs, GLASS_COLOR_MS)
                outlineColorTween.advance(target.outlineColor, nowMs, GLASS_COLOR_MS)
                return target to false
            }
            val current = evaluateFloats(nowMs)
            val significantJump =
                kotlin.math.abs(target.blur - to.blur) > 2.5f ||
                    kotlin.math.abs(target.refraction - to.refraction) > 0.22f ||
                    kotlin.math.abs(target.dispersion - to.dispersion) > 0.22f ||
                    kotlin.math.abs(target.opaqueness - to.opaqueness) > 0.06f ||
                    kotlin.math.abs(target.outline - to.outline) > 0.20f ||
                    kotlin.math.abs(target.intensity - to.intensity) > 0.12f
            if (target != to) {
                from = current
                to = target
                startMs = nowMs
                durationMs = if (significantJump) GLASS_EFFECT_MS else 0f
            }
            val nextFloats = evaluateFloats(nowMs)
            val nextColor = colorTween.advance(target.color, nowMs, GLASS_COLOR_MS)
            val nextOpaque = opaqueColorTween.advance(target.opaqueColor, nowMs, GLASS_COLOR_MS)
            val nextOutline = outlineColorTween.advance(target.outlineColor, nowMs, GLASS_COLOR_MS)
            val active = (durationMs > 0f && nowMs - startMs < durationMs && from != to) ||
                !colorTween.settled(nowMs, GLASS_COLOR_MS) ||
                !opaqueColorTween.settled(nowMs, GLASS_COLOR_MS) ||
                !outlineColorTween.settled(nowMs, GLASS_COLOR_MS)
            return nextFloats.copy(
                color = nextColor,
                opaqueColor = nextOpaque,
                outlineColor = nextOutline,
                reactivity = target.reactivity,
            ) to active
        }

        private fun evaluateFloats(nowMs: Long): com.newrearui.launcher.data.GlassStyle {
            if (durationMs <= 0f || from == to) return to
            val t = ((nowMs - startMs).toFloat() / durationMs).coerceIn(0f, 1f)
            if (t >= 1f) return to
            val e = Tween.easeInOut(t)
            fun lerpF(a: Float, b: Float) = a + (b - a) * e
            return to.copy(
                blur = lerpF(from.blur, to.blur),
                refraction = lerpF(from.refraction, to.refraction),
                dispersion = lerpF(from.dispersion, to.dispersion),
                outline = lerpF(from.outline, to.outline),
                opaqueness = lerpF(from.opaqueness, to.opaqueness),
                intensity = lerpF(from.intensity, to.intensity),
            )
        }
    }

    private fun animatedGlassStyle(key: String, raw: com.newrearui.launcher.data.GlassStyle?): com.newrearui.launcher.data.GlassStyle? {
        if (raw == null) return null
        val (resolved, active) = glassStyleTweens.getOrPut(key) { GlassStyleTween() }.advance(raw, frameNowMs)
        if (active) animating = true
        return resolved
    }

    private fun glassColorKey(prefix: String): String =
        activeGlassKey?.let { "$prefix:$it" } ?: prefix

    private fun currentGlassStyle(): com.newrearui.launcher.data.GlassStyle? =
        activeGlassStyleOverride ?: animatedGlassStyle("_global", config.glassStyle)

    private inline fun <T> withGlassOverride(key: String, block: () -> T): T {
        val prevKey = activeGlassKey
        val prev = activeGlassStyleOverride
        val next = animatedGlassStyle(key, config.glassStyleFor(key))
        activeGlassKey = key
        activeGlassStyleOverride = next
        glassPainter.configure(next)
        return try {
            block()
        } finally {
            activeGlassKey = prevKey
            activeGlassStyleOverride = prev
            glassPainter.configure(prev ?: currentGlassStyle())
        }
    }

    /** Glass surface tint for Control Center tiles & vessel over the sharp panel backdrop. */
    private fun ccSurfaceTint(rect: android.graphics.RectF): Int {
        if (!config.theme.isGlass) return Glass.TINT
        refreshLuminance()
        val localLum = GlassLuminance.average(
            lumCells, rect.left, rect.top, rect.right, rect.bottom,
            Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
        ).coerceIn(0f, 1f)
        val meanLum = lumCells.average().toFloat().coerceIn(0f, 1f)
        return SheetTint.surfaceOf(true, currentGlassStyle(), localLum, meanLum)
    }

    /** [base], adjusted for how bright the panel is behind [rect]. */
    private fun reactive(base: Int, rect: android.graphics.RectF): Int {
        if (!config.theme.isGlass) return base
        refreshLuminance()
        return GlassLuminance.reactive(
            base,
            GlassLuminance.average(
                lumCells, rect.left, rect.top, rect.right, rect.bottom,
                Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
            ),
        )
    }

    /**
     * The charge figure, as a piece of glass.
     *
     * Draws [text] with its right edge at [rightAt] and its middle on [centreY], bending
     * the panel through the letterforms themselves. Returns false when there is nothing to
     * bend — a software canvas, or mid-scene — and the caller should just draw the type.
     *
     * The field is measured on the CPU (see SdfText) and cached against the string, so a
     * figure counting from nothing to sixty-two measures sixty-two fields over three
     * seconds and none at all once it settles. It is the one thing here that costs real
     * work per value rather than per frame, which is why it is worth saying that a
     * percentage only has a hundred values.
     */
    private fun drawSdfText(
        canvas: Canvas,
        text: String,
        paint: Paint,
        rightAt: Float,
        centreY: Float,
    ): Boolean {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
        val source = paneBackdrop
        if (!source.hasDisplayList() || (source === sceneNode && recordingScene)) return false

        val entry = sdfFor(text, paint) ?: return false
        val pad = entry.pad
        val w = entry.logicalW
        val h = entry.logicalH
        val left = rightAt - w + pad
        val top = centreY - h / 2f
        sdfRect.set(left, top, left + w, top + h)

        // THE LIQUID'S COLOUR, because the figure is the liquid's number and the two
        // should read as one instrument rather than as a reading beside a picture.
        //
        // It is the glass that is tinted, not the type. The first attempt mixed the
        // refracted colour toward the hue and it stopped looking like glass — see the
        // shader, which multiplies instead, the way a coloured pane actually treats the
        // light going through it.
        val activeStyle = currentGlassStyle()
        val gs = activeStyle ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val styleTint = gs.color
        val customTint = activeStyle != null && (styleTint and 0x00FFFFFF) != 0x00FFFFFF
        val baseRgb = (config.fontColor ?: if (customTint) colorFor(glassColorKey("glass:tint"), styleTint) else paint.color) and 0x00FFFFFF
        val tint = baseRgb or ((sdfTintAmount.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255) shl 24)
        val sizeScale = (paint.textSize / 56f).coerceIn(0.32f, 1f)

        val node = sdfGlass(canvas, source, entry.bitmap, sdfKey + "|" + tint, tint, sizeScale)
        val alphaFrac = (paint.alpha / 255f).coerceIn(0f, 1f)
        node.alpha = alphaFrac
        if (sdfLamp) sdfHalo(canvas, text, paint, left + pad, top + pad - paint.fontMetrics.ascent)
        recorder.drawRenderNode(node)
        if (sdfLamp) sdfGlow(canvas, text, paint, left + pad, top + pad - paint.fontMetrics.ascent)
        return true
    }

    private fun drawDualGlassPaths(
        canvas: Canvas,
        chars: CharArray,
        xOffsets: FloatArray,
        paths: Array<android.graphics.Path>,
        w: Float,
        h: Float,
        ink: Int,
        overlapOpaqueness: Float,
    ): Boolean {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
        val baseSource = paneBackdrop
        if (!baseSource.hasDisplayList() || (baseSource === sceneNode && recordingScene)) return false

        val activeStyle = currentGlassStyle()
        val gs = activeStyle ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val customTint = activeStyle != null && (gs.color and 0x00FFFFFF) != 0x00FFFFFF
        val opacity = DualClockOpacity.resolve(gs.opaqueness, overlapOpaqueness)
        val minuteOpacity = opacity.minutes
        val minuteTint = if (customTint || config.fontColor != null) 1f else (0.28f + minuteOpacity * 0.55f).coerceIn(0.28f, 0.85f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = (ink and 0x00FFFFFF) or (0xFF shl 24)
        }
        // Independent, separated digits sample only the wallpaper. Sampling previously drawn
        // digits reintroduced their silhouettes through the neighboring glass bevels.
        for (i in 0..3) {
            val saved = canvas.save()
            try {
                canvas.translate(xOffsets[i], 0f)
                val node = buildSdfPathNode(
                    canvas, baseSource, "dual2:${chars[i]}", paths[i], w, h, paint,
                    opaquenessOverride = if (i < 2) opacity.hours else minuteOpacity,
                    tintScale = if (i < 2) { if (config.fontColor != null) 1f else if (customTint) 0.35f else 0f } else minuteTint,
                ) ?: return false
                recorder.drawRenderNode(node)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        return true
    }

    private fun buildSdfPathNode(
        canvas: Canvas,
        source: android.graphics.RenderNode,
        pathKey: String,
        path: android.graphics.Path,
        w: Float,
        h: Float,
        paint: Paint,
        opaquenessOverride: Float? = null,
        tintScale: Float = 1f,
    ): android.graphics.RenderNode? {
        val logicalPad = 24f
        val cacheKey = "path:$pathKey|${Math.round(w)}x${Math.round(h)}|${logicalPad.toInt()}"
        sdfKey = cacheKey
        val entry = sdfFields[cacheKey] ?: run {
            val ss = 1.5f
            val logicalW = w + logicalPad * 2f
            val logicalH = h + logicalPad * 2f
            val texW = Math.ceil((logicalW * ss).toDouble()).toInt()
            val texH = Math.ceil((logicalH * ss).toDouble()).toInt()
            if (texW <= 0 || texH <= 0) return null

            val inkBmp = android.graphics.Bitmap.createBitmap(
                texW, texH, android.graphics.Bitmap.Config.ARGB_8888,
            )
            val stamp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = android.graphics.Color.WHITE
            }
            val c = Canvas(inkBmp)
            c.scale(ss, ss)
            c.translate(logicalPad, logicalPad)
            c.drawPath(path, stamp)

            val pixels = IntArray(texW * texH)
            inkBmp.getPixels(pixels, 0, texW, 0, 0, texW, texH)
            inkBmp.recycle()
            val coverage = FloatArray(texW * texH) { (pixels[it] ushr 24) / 255f }
            val packed = SdfText.pack(coverage, texW, texH, spread = logicalPad * ss)
            val out = android.graphics.Bitmap.createBitmap(
                packed, texW, texH, android.graphics.Bitmap.Config.ARGB_8888,
            )
            if (sdfFields.size >= SDF_CACHE_MAX) {
                sdfFields.clear()
                sdfEffects.clear()
                sdfGlowPaths.clear()
            }
            SdfField(out, logicalW, logicalH, logicalPad).also { sdfFields[cacheKey] = it }
        }

        sdfRect.set(-entry.pad, -entry.pad, -entry.pad + entry.logicalW, -entry.pad + entry.logicalH)
        val activeStyle = currentGlassStyle()
        val gs = activeStyle ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val styleTint = gs.color
        val customTint = activeStyle != null && (styleTint and 0x00FFFFFF) != 0x00FFFFFF
        val baseRgb = (config.fontColor ?: if (customTint) colorFor(glassColorKey("glass:tint"), styleTint) else paint.color) and 0x00FFFFFF
        val tintAlpha = (sdfTintAmount * tintScale).coerceIn(0f, 1f)
        val tint = baseRgb or ((tintAlpha * 255f).toInt().coerceIn(0, 255) shl 24)

        val node = sdfGlass(canvas, source, entry.bitmap, "$cacheKey|$tint", tint, sizeScale = 1f, opaquenessOverride = opaquenessOverride)
        node.alpha = (paint.alpha / 255f).coerceIn(0f, 1f)
        return node
    }

    private fun drawSdfPath(
        canvas: Canvas,
        pathKey: String,
        path: android.graphics.Path,
        w: Float,
        h: Float,
        paint: Paint,
    ): Boolean {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
        val source = paneBackdrop
        if (!source.hasDisplayList() || (source === sceneNode && recordingScene)) return false
        val node = buildSdfPathNode(canvas, source, pathKey, path, w, h, paint) ?: return false
        recorder.drawRenderNode(node)
        return true
    }

    /**
     * [field] as glass over [source], standing at [sdfRect] under [canvas]: the node to draw.
     * [effectKey] names the field and its tint — what the node's effect is kept by.
     */
    private fun sdfGlass(
        canvas: Canvas,
        source: android.graphics.RenderNode,
        field: android.graphics.Bitmap,
        effectKey: String,
        tint: Int,
        sizeScale: Float = 1f,
        opaquenessOverride: Float? = null,
    ): android.graphics.RenderNode {
        val w = sdfRect.width()
        val h = sdfRect.height()
        val texW = field.width.toFloat()
        val texH = field.height.toFloat()
        val node = glassPainter.nextNode()
        node.setPosition(
            Math.round(sdfRect.left), Math.round(sdfRect.top),
            Math.round(sdfRect.right), Math.round(sdfRect.bottom),
        )
        val into = node.beginRecording()
        try {
            if (glassPainter.rootSpace(source)) {
                canvas.getMatrix(sdfMatrix)
                val scaledCanvas = canvas.width != Panel.WIDTH || canvas.height != Panel.HEIGHT
                val sy = if (lab != null) fitX else fitY
                if (scaledCanvas && (fitX != 1f || sy != 1f)) {
                    sdfMatrix.postScale(1f / fitX, 1f / sy)
                }
                sdfNode.set(
                    Math.round(sdfRect.left).toFloat(), Math.round(sdfRect.top).toFloat(),
                    Math.round(sdfRect.right).toFloat(), Math.round(sdfRect.bottom).toFloat(),
                )
                if (GlassPainter.sourceToPane(sdfMatrix, sdfNode, sdfSource)) {
                    into.concat(sdfSource)
                } else {
                    sdfMatrix.mapRect(sdfAbs, sdfRect)
                    into.translate(-sdfAbs.left, -sdfAbs.top)
                }
            } else {
                into.translate(-sdfRect.left, -sdfRect.top)
            }
            into.drawRenderNode(source)
        } finally {
            node.endRecording()
        }

        // KEYED ON THE FIELD AND THE HUE — the number and the colour it is drawn in.
        // Neither moves between frames, and building a RenderEffect per frame is precisely
        // the churn that filled the native heap the last time: a small Java object in
        // front of a large native allocation is the one shape the collector will not
        // hurry over.
        val gs = currentGlassStyle() ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val curveScale = gs.refraction.coerceIn(0f, 3f)
        val blurPx = gs.blur.coerceIn(0f, 64f)
        val dispScale = gs.dispersion.coerceIn(0f, 3f)
        val outScale = gs.outline.coerceIn(0f, 2f)
        val outCol = gs.outlineColor
        val opq = (opaquenessOverride ?: gs.opaqueness).coerceIn(0f, 1f)
        val opqCol = ((config.fontColor ?: colorFor(glassColorKey("glass:opaque"), gs.opaqueColor)) and 0x00FFFFFF) or (0xFF shl 24)
        val refractionPx = Glass.SDF_REFRACTION * curveScale * sizeScale
        val key = "$effectKey|${Math.round(refractionPx * 10f)}|${Math.round(blurPx)}|${Math.round(dispScale * 10f)}|${Math.round(outScale * 10f)}|$outCol|${Math.round(opq * 100f)}|$opqCol"
        var effect = sdfEffects[key]
        if (effect == null) {
            val shader = Glass.sdf
            val bmpShader = android.graphics.BitmapShader(
                field,
                android.graphics.Shader.TileMode.CLAMP,
                android.graphics.Shader.TileMode.CLAMP,
            )
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                bmpShader.filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR
            }
            shader.setInputBuffer("sdfTex", bmpShader)
            shader.setFloatUniform("size", w, h)
            shader.setFloatUniform("sdfTexSize", texW, texH)
            shader.setFloatUniform("refractionHeight", refractionPx)
            shader.setFloatUniform("lightAngle", Glass.SDF_LIGHT_ANGLE)
            shader.setFloatUniform("chromaticAberration", dispScale)
            shader.setFloatUniform("outlineStrength", outScale)
            shader.setColorUniform("outlineColor", outCol)
            shader.setColorUniform("tint", tint)
            shader.setFloatUniform("opaqueness", opq)
            shader.setColorUniform("opaqueColor", opqCol)
            val runtime = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
            effect = if (blurPx > 0.5f) {
                android.graphics.RenderEffect.createChainEffect(
                    runtime,
                    android.graphics.RenderEffect.createBlurEffect(blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP),
                )
            } else {
                runtime
            }
            // BOUNDED, or this is the native-heap churn again by another route. A clock
            // needs eleven of these and a charge figure a hundred, and both are small,
            // fixed sets — but a cache with no ceiling is one bad key away from being a
            // leak, and the last one cost 158MB a minute before it was found.
            if (sdfEffects.size >= SDF_CACHE_MAX) sdfEffects.clear()
            sdfEffects[key] = effect
        }
        node.setRenderEffect(effect)
        return node
    }

    /**
     * Whether glass type carries the pill clock's lamp — its light at the edge, its halo: the
     * digital clock's, while the clock draws, and off after (as [sdfTintAmount] is the clock's).
     */
    private var sdfLamp = false
    private val sdfHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var sdfHaloBlur: android.graphics.BlurMaskFilter? = null
    private var sdfHaloRadius = -1f
    private val sdfGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    /** Each glyph's outline, at the origin, kept with the fields. */
    private val sdfGlowPaths = HashMap<String, android.graphics.Path>()
    /** What [sdfGlowPaint]'s light was last built for: the type's size and its colour. */
    private var sdfGlowSize = -1f
    private var sdfGlowInk = 0
    private var sdfGlowHot = 0

    /** The lamp's halo behind a glass glyph: the glyph itself, blurred, in its colour, swelling as the hour hand's does. */
    private fun sdfHalo(canvas: Canvas, text: String, paint: Paint, x: Float, baseline: Float) {
        val p = sdfHaloPaint
        p.set(paint)
        p.textAlign = Paint.Align.LEFT
        val radius = paint.textSize * SDF_HALO_BLUR
        if (radius != sdfHaloRadius) {
            sdfHaloRadius = radius
            sdfHaloBlur = android.graphics.BlurMaskFilter(radius.coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        p.maskFilter = sdfHaloBlur
        p.shader = null
        val swell = 0.82f + 0.12f * Math.sin(lampSeconds * 0.9).toFloat() + 0.06f * Math.sin(lampSeconds * 0.37 + 1.3).toFloat()
        p.color = (paint.color and 0x00FFFFFF) or ((255 * SDF_HALO_ALPHA * swell).toInt().coerceIn(0, 255) shl 24)
        canvas.drawText(text, x, baseline, p)
    }

    /**
     * The lamp's light on the glass glyph just drawn: a soft line of it just inside the letter's
     * edge, as the hour hand's rim is lit — and as its is, not all the way round: dark bands
     * cross the type slantwise and drift, so stretches of every outline go dark and come back,
     * and the whole light swells and eases. Locked where it stands while the lamp's clock is held
     * (always-on).
     *
     * THE OUTLINE ITSELF, STROKED AND BLURRED, clipped to the letter. It was first read out of
     * the glyph's measured field in a shader, and came out as a dotted line along the edge and
     * next to nothing inside it (the owner, 2026-11-10: "artifacted") — the field is measured
     * to bend light by, on a grid, and its edge cells are not a clean outline.
     */
    private fun sdfGlow(canvas: Canvas, text: String, paint: Paint, x: Float, baseline: Float) {
        val key = sdfKey ?: return
        val outline = sdfGlowPaths.getOrPut(key) {
            android.graphics.Path().also { paint.getTextPath(text, 0, text.length, 0f, 0f, it) }
        }
        val size = paint.textSize
        val ink = paint.color or (0xFF shl 24)
        val p = sdfGlowPaint
        if (size != sdfGlowSize || ink != sdfGlowInk) {
            sdfGlowSize = size
            sdfGlowInk = ink
            // The light: the colour drawn towards white, as the hands' rims are.
            val hot = android.graphics.Color.rgb(
                (android.graphics.Color.red(ink) * 0.45f + 255 * 0.55f).toInt(),
                (android.graphics.Color.green(ink) * 0.45f + 255 * 0.55f).toInt(),
                (android.graphics.Color.blue(ink) * 0.45f + 255 * 0.55f).toInt(),
            )
            // ALL THE WAY ROUND, ALWAYS (the owner, 2026-11-16). It had the hour hand's dark bands
            // crossing the type and drifting, so stretches of every figure went dark — and in
            // always-on, where the lamp's clock is held, they stayed dark: a clock half lit, or
            // four fifths. That is the analog hand's look; the figures are lit whole.
            sdfGlowHot = hot
            p.shader = null
            p.strokeWidth = size * SDF_GLOW_WIDTH
            p.maskFilter = android.graphics.BlurMaskFilter((size * SDF_GLOW_SOFT).coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        // Still breathing, a little: never far enough down to read as dimmed where it is held.
        val swell = 0.92f + 0.06f * Math.sin(lampSeconds * 0.9).toFloat() + 0.02f * Math.sin(lampSeconds * 0.37 + 1.3).toFloat()
        p.color = sdfGlowHot
        p.alpha = (255 * SDF_GLOW_ALPHA * swell).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.translate(x, baseline)
        canvas.clipPath(outline)
        canvas.drawPath(outline, p)
        canvas.restore()
    }

    /**
     * Measured fields and their effects, by glyph rather than by string.
     *
     * ONE ENTRY WAS ENOUGH FOR A CHARGE FIGURE and is not enough for a clock. A
     * percentage changes about a hundred times in a charge and holds still between; a
     * clock changes every second, forever. Keyed on the whole string, the seconds column
     * would remeasure the entire time every second — which is the field rebuild that made
     * this unusable the first time it was tried.
     *
     * Per GLYPH it is the opposite: there are ten digits and a colon, every one of them
     * is measured once in the panel's life, and the clock then costs nothing per tick but
     * a lookup.
     */
    private class SdfField(
        val bitmap: android.graphics.Bitmap,
        val logicalW: Float,
        val logicalH: Float,
        val pad: Float,
    )

    private val sdfFields = HashMap<String, SdfField>()
    private val sdfEffects = HashMap<String, android.graphics.RenderEffect>()

    private val sdfRect = android.graphics.RectF()
    /** [sdfRect] mapped to root space, when the backdrop is root-space. */
    private val sdfAbs = android.graphics.RectF()
    private val sdfNode = android.graphics.RectF()
    /**
     * How much of its colour a glass figure takes (Glass.SDF_TINT); the clock's own while the clock
     * draws (PanelConfig.clockGlassTint × [CLOCK_SDF_TINT]), and back after.
     */
    private var sdfTintAmount = Glass.SDF_TINT
    private val sdfMatrix = android.graphics.Matrix()
    private val sdfSource = android.graphics.Matrix()

    /**
     * Supersampled signed-distance field for [text] at [paint]'s size and weight.
     * Small text (date, battery %) is rasterized at 3× with a stroke-proportional bevel spread
     * so thin letterforms keep razor-smooth anti-aliased edges and curved 3D glass profiles.
     */
    private fun sdfFor(text: String, paint: Paint): SdfField? {
        val tfKey = paint.typeface?.hashCode() ?: 0
        val key = "$text|${paint.textSize}|${paint.letterSpacing}|${paint.fontVariationSettings}|$tfKey"
        sdfKey = key
        sdfFields[key]?.let { return it }

        val ss = when {
            paint.textSize < 48f -> 3f
            paint.textSize < 100f -> 2f
            else -> 1.5f
        }
        val logicalPad = (paint.textSize * 0.15f).coerceIn(3.5f, SdfText.SPREAD)
        val m = paint.fontMetrics
        val logicalW = paint.measureText(text) + logicalPad * 2f
        val logicalH = (m.descent - m.ascent) + logicalPad * 2f
        val texW = Math.ceil((logicalW * ss).toDouble()).toInt()
        val texH = Math.ceil((logicalH * ss).toDouble()).toInt()
        if (texW <= 0 || texH <= 0) return null

        val ink = android.graphics.Bitmap.createBitmap(
            texW, texH, android.graphics.Bitmap.Config.ARGB_8888,
        )
        val stamp = Paint(paint)
        stamp.isAntiAlias = true
        stamp.isSubpixelText = true
        stamp.color = android.graphics.Color.WHITE
        stamp.textAlign = Paint.Align.LEFT
        val c = Canvas(ink)
        c.scale(ss, ss)
        c.drawText(text, logicalPad, logicalPad - m.ascent, stamp)

        val pixels = IntArray(texW * texH)
        ink.getPixels(pixels, 0, texW, 0, 0, texW, texH)
        ink.recycle()
        val coverage = FloatArray(texW * texH) { (pixels[it] ushr 24) / 255f }

        val packed = SdfText.pack(coverage, texW, texH, spread = logicalPad * ss)
        val out = android.graphics.Bitmap.createBitmap(
            packed, texW, texH, android.graphics.Bitmap.Config.ARGB_8888,
        )
        if (sdfFields.size >= SDF_CACHE_MAX) {
            // Clear map references without immediately calling bitmap.recycle() mid-frame,
            // since RenderThread may still hold an async display list referencing evicted entries.
            sdfFields.clear()
            sdfEffects.clear()
            sdfGlowPaths.clear()
        }
        val entry = SdfField(out, logicalW, logicalH, logicalPad)
        sdfFields[key] = entry
        return entry
    }

    private var sdfKey: String? = null

    /** Reusable geometry/paint for the HyperOS 3/4 horizontal battery icon. */
    private val batteryPath = android.graphics.Path()
    private val batteryBounds = android.graphics.RectF()
    private val batteryNubRect = android.graphics.RectF()
    private val batteryBoltPath = android.graphics.Path()
    private val batteryTextBounds = android.graphics.Rect()
    private val batteryMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
    }
    private val batterySrcInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
    }
    private val batteryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = run {
            val condensed = java.io.File("/system/fonts/MiSansCondensed2T.ttf")
            val latin = java.io.File("/system/fonts/MiSansLatinVF.ttf")
            when {
                condensed.canRead() -> android.graphics.Typeface.createFromFile(condensed)
                latin.canRead() -> android.graphics.Typeface.createFromFile(latin)
                else -> android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            }
        }
        fontVariationSettings = "'wght' 650"
        letterSpacing = -0.04f
        textAlign = Paint.Align.LEFT
    }

    /** Masthead type. Green rather than accent-coloured — see drawTitle. */
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 40f; typeface = label.typeface; color = Panel.Palette.WORK
        // Centred: the masthead now sits on the bar column's axis and carries no mark
        // beside it, so it is measured from its middle rather than a left edge.
        textAlign = Paint.Align.CENTER
    }

    /**
     * Time-to-reset column, in the palette's foreground white.
     *
     * It was DIM (#555555), which is the palette's "this is disabled" tone and was
     * barely legible against #1D1F21 on the physical panel — the hierarchy was being
     * carried entirely by colour, and it overshot into invisible. The separation the
     * dimming was after is still there, just done with SIZE instead: 18f against the
     * percentage's 21f. Both readings stay legible, the percentage still leads.
     *
     * Palette.FG rather than pure #FFFFFF, so the panel keeps to the Tomorrow Night set
     * it is drawn from — every other bright element on the display is a palette colour.
     */
    private val timeTag = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f; typeface = label.typeface
        textAlign = Paint.Align.RIGHT; color = Panel.Palette.FG
    }

    /** Filtered, unlike the mascot: a user's photo is not pixel art and nearest-neighbour
     *  scaling of one looks like a mistake rather than a style. */
    private val artPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** No anti-aliasing: the mascot is pixel art, and crisp edges are the look. */
    private val mascotPaint = Paint()

    /** Same again for the traced glyphs, and for a second reason — see drawIcon. */
    private val iconPaint = Paint()

    /** The notification strip's ground and its edge. */
    private val noticePaint = Paint()

    /** The second card's type, smaller than the headline's. */
    private val cascadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = CASCADE_TEXT
        typeface = label.typeface
    }

    /** One relayed notification, as much of it as the panel shows. */
    /**
     * The last ten notifications, newest first.
     *
     * WRITTEN DOWN, because this process does not live long enough to remember anything.
     *
     * The first version of this kept the ten in memory on the grounds that the panel
     * outlives the notification listener. It does not outlive much: the :rear process is
     * destroyed and recreated on every recovery, every re-placement and every time
     * HyperOS feels like it — the class comment says so — and it holds no other state for
     * exactly that reason. A history that emptied itself several times a day is not a
     * history, and it took an install to notice, because an install is just one more of
     * the many ways this process dies.
     *
     * So it goes to the panel's own preferences, next to the page you were on, which is
     * the one other thing here that has to survive the process that draws it.
     */
    private val history: ArrayDeque<Notice> by lazy {
        val out = ArrayDeque<Notice>()
        panelPrefs.getString(KEY_HISTORY, "").orEmpty()
            .split(RECORD_SEP)
            .filter { it.isNotEmpty() }
            .forEach { row ->
                val f = row.split(FIELD_SEP)
                if (f.size >= 6) out.addLast(Notice(f[0], f[1], f[2], f[3], f[4], f[5], f.getOrElse(6) { "" }))
            }
        out
    }

    /** The ten, flattened. Two separators no notification text will contain. */
    private fun saveHistory() {
        // ONLY THE PANEL ITSELF KEEPS THE LIST. The settings' preview is this same view in the
        // app's own process, fed every notification for as long as the settings screen exists
        // (in the background too) — without their keys, and never told when one leaves. It
        // wrote its own copy over the panel's saved list each time: cards with no key, which
        // nothing on the front can ever take away, and cards long dismissed. The panel's
        // process is restarted often and read that back — 34 WhatsApp cards for one real
        // notification, on the owner's phone (2026-11-19).
        if (!interactive) return
        publishNotices()
        panelPrefs.edit().putString(
            KEY_HISTORY,
            history.joinToString(RECORD_SEP) {
                listOf(it.app, it.pkg, it.title, it.text, it.moreTitle, it.moreText, it.key)
                    .joinToString(FIELD_SEP) { f -> f.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ") }
            },
        ).apply()
    }

    /** The list as it now stands, for the shell's over any page: one list, this one. */
    var onNoticesChanged: ((keys: Array<String>, pkgs: Array<String>, apps: Array<String>, titles: Array<String>, texts: Array<String>) -> Unit)? = null

    fun publishNotices() {
        val cb = onNoticesChanged ?: return
        val list = history.toList()
        cb(
            list.map(::listKey).toTypedArray(), list.map { it.pkg }.toTypedArray(), list.map { it.app }.toTypedArray(),
            list.map { it.title }.toTypedArray(), list.map { it.text }.toTypedArray(),
        )
    }

    /** A card from before keys were kept has none: one that is the same for the same card, to dismiss it by. */
    private fun listKey(n: Notice): String = n.key.ifEmpty { "$KEYLESS${(n.pkg + n.title + n.text).hashCode()}" }

    private data class Notice(
        val app: String,
        val pkg: String,
        val title: String,
        val text: String,
        /** The next notification in the same group — see NotificationRelay.cascade. */
        val moreTitle: String = "",
        val moreText: String = "",
        /** The front's notification this came from (StatusBarNotification.key); empty if unknown. */
        val key: String = "",
    ) {
        val hasMore get() = moreTitle.isNotBlank() || moreText.isNotBlank()
    }

    private var notice: Notice? = null

    /**
     * The back's lock is on (BackLock, the shell's word through the app): notifications show their
     * app and "New notification" unless the owner asked for their words ([PanelConfig.lockedNoticeText]),
     * and the control centre's switches and brightness are held.
     */
    var backLocked = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Something the back's lock holds was asked for: the shell's keypad, please. */
    var onAskCode: (() -> Unit)? = null

    /** The screenshot tile, or the recording's ([record]): the shell captures the back. */
    var onCapture: ((record: Boolean) -> Unit)? = null

    /** The back is being recorded (the shell's word): the recording tile lit. */
    var recording = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** [n] as the back may show it now: its words hidden while locked. */
    private fun shown(n: Notice): Notice =
        if (backLocked && !config.lockedNoticeText) n.copy(title = LOCKED_NOTICE, text = "", moreTitle = "", moreText = "")
        else if (!com.newrearui.launcher.data.NoticePrivacy.allowsBody(config, n.pkg)) n.copy(text = "", moreText = "")
        else n
    private var leaving: Notice? = null

    /** The notice that has expired and is riding the strip off the panel. */
    private var outgoing: Notice? = null
    private var outgoingAt = 0L

    /** Notices waiting their turn. See showNotification and [promoteNotices]. */
    private val pending = ArrayDeque<Notice>()

    /**
     * Whether two notices say the same thing.
     *
     * A repeat is not news, and the system delivers one twice on every ranking change —
     * so without this a single message could occupy two slots in the queue and be read
     * out twice in a row.
     */
    private fun sameAs(a: Notice?, b: Notice): Boolean =
        a != null && a.app == b.app && a.title == b.title && a.text == b.text

    /** When the CURRENT notice arrived, for its five seconds. */
    private var noticeAt = 0L

    /** When the current item started its turn of the wheel. */
    private var wheelAt = 0L

    /** The strip's own slide: where it was, where it is going, and when that changed. */
    private var slideFrom = 0f
    private var slideTo = 0f
    private var slideAt = 0L

    /** The mini card's, which lives inside the headline's window rather than beside it. */
    private var miniFrom = 0f
    private var miniTo = 0f
    private var miniAt = 0L

    /** App icons, kept bounded so long-running sessions never pin every installed app's Drawable forever. */
    private val icons = mutableMapOf<String, android.graphics.drawable.Drawable?>()

    private fun iconFor(pkg: String): android.graphics.drawable.Drawable? = icons[pkg] ?: run {
        if (icons.size >= 48) icons.clear()
        runCatching {
            if ('/' in pkg) context.packageManager.getActivityIcon(android.content.ComponentName.unflattenFromString(pkg)!!)
            else context.packageManager.getApplicationIcon(pkg)
        }.getOrNull().also { icons[pkg] = it }
    }

    /** The close button's ring and cross. Anti-aliased: it is the one curve here. */
    private val closePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * The X over a dead mascot's eye. Anti-aliased, unlike the body — these are the one
     * diagonal on an otherwise strictly axis-aligned figure, and unsmoothed diagonals at
     * this size read as a stray staircase rather than a cross.
     */
    private val deadEye = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        color = Panel.Palette.BG
    }

    /** Clock and battery. Colour comes from the config on every frame. */
    private val extrasBody = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f; typeface = label.typeface
    }

    /**
     * The same paint at the track title's lighter weight.
     *
     * A SECOND PAINT RATHER THAN A SECOND SETTING, and the difference is the whole point.
     * A weight lives on the PAINT, not on the typeface: Paint.fontVariationSettings builds
     * the varied font and keeps it there, and reading the typeface back afterwards hands
     * you the plain one. Measured, after trying exactly that — the same string came out at
     * 1310 lit pixels through the "prepared" typeface and 3955 through a paint that had
     * been told directly. So a weight cannot be prepared and swapped in; the only thing
     * that carries one is a paint that has been told.
     *
     * The row used to tell `extras` 400 and then tell it 600 again on the way out, every
     * frame, and each of those rebuilt the font out of the variable font's tables — 11ms a
     * frame, with every measureText behind it paying to re-resolve as well. Told once each
     * and swapped by reference, it costs nothing.
     */
    private val extrasMedia = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f; typeface = label.typeface
    }

    /**
     * The notification page's date, which is heavier than the panel's body.
     *
     * ITS OWN PAINT, and it has to be. A weight lives on the Paint and setting it builds a
     * Typeface — see the note on fontVariationSettings — so asking for a heavier date at
     * the point of drawing would rebuild one every frame, which is the exact churn that
     * once had this panel rendering at a fifth of its speed. Every weight on this panel is
     * told to a paint once, at theme time, and this is one more of them.
     */
    private val extrasDate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f; typeface = label.typeface
    }

    /** Whichever of the two is drawing. See extrasMedia. */
    private var extras = extrasBody

    /**
     * The charging figure, at the heaviest weight Outfit has.
     *
     * Its own paint for the same reason the media row has one — a weight lives on the
     * paint, and telling a shared paint about 900 and back again every frame is what cost
     * eleven milliseconds the last time. Nine hundred because this is one number the size
     * of a fist, and glass needs something to be made OF: a light weight leaves too little
     * ink for the field to bevel and the letters come out as wire.
     */
    private val chargeFigure = Paint(Paint.ANTI_ALIAS_FLAG)

    private val planTag = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f; typeface = label.typeface
        textAlign = Paint.Align.RIGHT
    }

    // -- type ------------------------------------------------------------------------

    /**
     * A size in ORIGINAL's terms, corrected for whichever face is actually set.
     *
     * EVERY SIZE ON THIS PANEL IS STATED ONCE, in the theme the panel was measured in,
     * and the other theme is a correction to it. The alternative — a second set of forty
     * numbers — is two layouts that drift apart the moment either is adjusted, and only
     * one of them is ever in front of you to notice.
     *
     * Not applied to sizes that were MEASURED rather than chosen. The lyric fitter and
     * the charging figure both compute a size from the room available, using the face
     * that is actually set; correcting those again would be correcting twice.
     */
    private fun typed(size: Float): Float = size * typeScale

    private var typeScale = 1f
    private var themeApplied: com.newrearui.launcher.data.PanelTheme? = null
    private var fontApplied: com.newrearui.launcher.data.PanelFont? = null

    /**
     * Point every paint at the theme's face.
     *
     * Done on the config setter rather than per frame, because a typeface is a heavy
     * object to hand to eight paints sixty times a second, and it only ever changes when
     * somebody chooses a different theme.
     *
     * The base sizes are re-applied here as well as the face. They were set in the field
     * initialisers, which run before any config exists, so ORIGINAL's numbers are already
     * in place and would otherwise stay there under a face that needs different ones.
     */

    private fun applyTheme(theme: com.newrearui.launcher.data.PanelTheme, font: com.newrearui.launcher.data.PanelFont?) {
        if (theme == themeApplied && font == fontApplied) return
        themeApplied = theme
        fontApplied = font
        sdfFields.clear()
        sdfEffects.clear()
        sdfGlowPaths.clear()
        // The theme's face, or the one chosen in General — see PanelType.face.
        val face = PanelType.face(resources, theme, font)
        typeScale = face.scale
        for (p in listOf(label, heading, value, timeTag, cascadePaint, extrasBody, planTag)) {
            face.set(p, PanelType.BODY)
        }
        // Each weight told once, here, and never again — see extrasMedia.
        face.set(extrasMedia, PanelType.MEDIA)
        face.set(chargeFigure, PanelType.HEAVIEST)
        // The control centre's painter weighs its own paints the same way.
        ccPainter?.face = face
        // The date on the notification page, at the masthead's weight. That page is read
        // from further away than the readout is — it is a clock and a date, the things you
        // glance at across a desk — and the body weight over a record was not enough.
        face.set(extrasDate, PanelType.TITLE)
        // The masthead is heavier than the body: under glass it is a lens shaped like the
        // letters, and a lens needs a stroke wide enough to have an inside.
        face.set(title, PanelType.TITLE)
        label.textSize = typed(18f)
        heading.textSize = typed(22.5f)
        value.textSize = typed(21f)
        title.textSize = typed(40f)
        timeTag.textSize = typed(18f)
        cascadePaint.textSize = typed(CASCADE_TEXT)
        extras.textSize = typed(18f)
        planTag.textSize = typed(18f)
        invalidate()
    }

    /**
     * A value that eases to its target over a chosen duration, keyed by name.
     *
     * Separate from [animateTo], which runs on Tween's 1800ms — right for a bar settling
     * to a fresh poll and hopeless for something moving under a finger. A volume ring on
     * Tween's clock would still be catching up two seconds after the drag ended.
     *
     * Retargets from wherever it currently is, so a value changed repeatedly — which is
     * exactly what a volume drag is — follows smoothly instead of restarting on every
     * step.
     */
    /** [ease], linear — or, with [held], exactly there: a change a finger is carrying. */
    private fun scrubbed(key: String, target: Float, durationMs: Float, held: Float?): Float {
        if (held == null) return ease(key, target, durationMs, linear = true)
        legs[key] = Leg(held, held, frameNowMs)
        return held
    }

    private fun ease(
        key: String,
        target: Float,
        durationMs: Float,
        linear: Boolean = false,
        /** Overshoot and settle, for things that change SIZE rather than move. */
        back: Boolean = false,
        /**
         * How big a change has to be to count as a new movement.
         *
         * Without this, a target that creeps every frame restarts the leg every frame —
         * and an ease-in-out begins each leg at zero velocity, so the follower never
         * accumulates any. Measured: the playback dial sat at one degree while its track
         * ran sixteen seconds, because each frame it was told to start moving and then
         * asked again before it had. Below the threshold the destination is simply
         * updated and the clock left alone, so a finished leg tracks its target exactly.
         *
         * The volume does not need it: it moves in discrete steps and follows linearly,
         * where every restart begins at full speed.
         */
        epsilon: Float = 0f,
    ): Float {
        val leg = legs[key]
        if (leg == null) {
            if (legs.size > 96) {
                legs.entries.removeIf {
                    frameNowMs - it.value.startMs > 30_000L &&
                        (it.key.startsWith("live:") || it.key.startsWith("aod-badge:"))
                }
            }
            legs[key] = Leg(target, target, frameNowMs)
            return target
        }
        // The clock is kept as a LONG. It was a Float, packed into the same array as the
        // two values, and that quietly broke the whole thing: uptime on this device is
        // 310 million milliseconds, where a Float can only step 32 at a time. Two frames
        // 16ms apart rounded to the same number, the elapsed time came out as zero, and
        // the eased value simply stopped following — measured sitting at 0.015 while its
        // target moved from 0.166 to 0.02. The animation was never wrong; it was being
        // told no time had passed.
        val t = ((frameNowMs - leg.startMs).toFloat() / durationMs).coerceIn(0f, 1f)
        val curve = when {
            linear -> t
            back -> Tween.easeOutBack(t)
            else -> Tween.easeInOut(t)
        }
        val value = leg.from + (leg.to - leg.from) * curve
        if (Math.abs(target - leg.to) > epsilon) {
            leg.from = value
            leg.to = target
            leg.startMs = frameNowMs
            animating = true
        } else {
            // A drift rather than a movement: follow it without restarting the clock.
            leg.to = target
        }
        if (t < 1f) animating = true
        return value
    }

    /**
     * A string held back until the box around it has finished growing.
     *
     * THE BOX MOVES FIRST, THEN THE WORDS. A card and the name on it are one object, and
     * changing both at once makes them two: the sheet resizing while the letters roll over
     * reads as the panel redrawing rather than as a record changing. Worse, a longer title
     * arriving before its card has opened is a title hanging outside its own box for the
     * length of the roll.
     *
     * So the card is given the NEW text's width immediately and springs to it, while the
     * wheel keeps turning the old one until it has. The two become a sequence, which is
     * what it looks like anyway when it is done properly.
     */
    private class HeldText(
        var target: String,
        var shown: String,
        var at: Long,
        var growing: Boolean,
        var holdWidth: Float,
    )

    private val heldTexts = HashMap<String, HeldText>()

    /** The width the card should be at right now, set by [sequenced]. */
    private var sequencedWidth = 0f

    /**
     * The name to draw, and — through [sequencedWidth] — the width to draw its card at.
     *
     * WHICHEVER IS BIGGER GOES FIRST, and that is the whole rule. The box has to be large
     * enough for whatever text is in it at every instant, so the order depends on which
     * way it is going:
     *
     *   growing — the new name is longer, so the box opens first and the wheel turns into
     *             the room it has made.
     *   shrinking — the OLD name is longer, so the wheel turns first and the box closes
     *             behind it, once there is nothing left needing the space.
     *
     * Doing it one way for both looked right in one direction and wrong in the other: a
     * box that shrinks before the words have gone clips the very text it is holding.
     */
    private fun sequenced(key: String, text: String, width: (String) -> Float): String {
        val h = heldTexts.getOrPut(key) { HeldText(text, text, 0L, false, width(text)) }
        if (text != h.target) {
            val old = width(h.shown)
            h.growing = width(text) > old
            h.target = text
            h.at = frameNowMs
            if (!h.growing) {
                // The words leave now; the box keeps their room until they have.
                h.shown = text
                h.holdWidth = old
            }
        }
        if (h.at != 0L) {
            val wait = if (h.growing) CARD_GROW_MS else WHEEL_MS
            if (frameNowMs - h.at >= wait) {
                h.shown = h.target
                h.at = 0L
            } else {
                animating = true
            }
        }
        sequencedWidth = when {
            h.at == 0L -> width(h.shown)
            h.growing -> width(h.target)
            else -> h.holdWidth
        }
        return h.shown
    }

    /** One eased value: where it came from, where it is going, and when it set off. */
    private class Leg(var from: Float, var to: Float, var startMs: Long)

    /** Put an eased value exactly on its target, so it continues from there later. */
    private fun snapEase(key: String, value: Float): Float {
        legs[key] = Leg(value, value, frameNowMs)
        return value
    }

    private val legs = mutableMapOf<String, Leg>()

    /** One eased tween per animated quantity, keyed by what it drives. See Tween. */
    private val tweens = mutableMapOf<String, Tween>()
    private val colorTweens = mutableMapOf<String, ColorTween>()
    private var frameNowMs = 0L
    private var animating = false

    /**
     * ALWAYS-ON. The page freezes: after a one-second fade of the backdrop to black no
     * frame is scheduled unless the lock is up (the slider has to slide and be dragged),
     * and the animators that run on a clock — the walk, the ambient walk — read a clock
     * that stopped when the mode began, so they hold their pose even while the slider
     * moves in front of them. Everything else is a tween that has already settled.
     */
    var aod: Boolean = false
        set(value) {
            if (value && urgentShowing) return
            if (field == value) return
            field = value
            val now = SystemClock.uptimeMillis()
            if (value) {
                aodSliderShown = false
                sleepSliderAlpha = 1f // AOD must not inherit the double-tap fade's hidden slider.
                clearWakeBlackoutImmediately()
                sleepBackdropFade = 0f
                closeControlCenterNow() // nothing stays open into always-on
                closeMainScreenSelectorNow()
                aodSince = now; aodWallAt = System.currentTimeMillis(); aodRealAt = SystemClock.elapsedRealtime()
                // Always-on's notification icons come out of the camera afresh each time: what was
                // kept of the last time is from frames long gone (nothing draws them once always-on
                // has left), and with it they were simply there at once (the owner, 2026-11-11).
                badgeBorn.clear(); badgePlace.clear(); badgeLeaving.clear(); lastCameraBadgeSlots.clear()
                // The live activities' panel is not shown over always-on (liveIn), but it is left
                // where it was, on the card it was on: waking, the back comes back to it, as it
                // comes back to the page it was on (the owner, 2026-11-11).
                val activeSlot = when {
                    widgetsRenderer.resolvedAlarm(config).active -> RearWidgetsRenderer.ALARM_SLOT_KEY
                    widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime()).active -> WidgetId.CLOCK_TIMER.name
                    else -> null
                }
                val stayOnWidgets = wantsFullscreenWidgetsPage() &&
                    (pager.page == fullscreenWidgetsPage() || activeSlot != null) &&
                    !isOnEmptyTimerSetter()
                if (activeSlot != null && wantsFullscreenWidgetsPage()) {
                    focusActiveWidgetSlot(activeSlot)
                }
                aodReturnPage = if (stayOnWidgets) fullscreenWidgetsPage() else clockPage
                if (!stayOnWidgets) {
                    pager.goTo(clockPage, now, AOD_FADE_MS.toFloat()) // the clock page is the always-on page, reached with the fade
                }
            } else {
                aodUntil = now
                aodPeek = false
                aodSliderShown = false
                removeCallbacks(minuteTick)
                val targetPage = aodReturnPage.coerceIn(0, (pager.pages - 1).coerceAtLeast(0))
                pager.goTo(targetPage, now, AOD_FADE_MS.toFloat()) // and the swipe returns where you were, with the fade
            }
            syncAodTransitionLegs(now)
            invalidate()
            syncVideo(fresh = !value)
            syncTilt()
        }
    private var aodReturnPage = PAGE_READOUT
    /** Until when a clock figure is rolling over; the always-on freeze waits for it. */
    private var clockRollUntil = 0L
    private var aodSince = 0L
    private var aodUntil = 0L
    private var aodWallAt = 0L
    private var aodRealAt = 0L
    private var wakeBlackoutSince = 0L

    /**
     * A non-AOD wake can still be guarded by the unlock slider. Keep the clock page
     * selected beneath it, then reveal its wallpaper when the slider is released.
     */
    var wakeBlackout: Boolean = false
        set(value) {
            if (field == value) return
            removeCallbacks(finishWakeBlackout)
            field = value
            wakeBlackoutSince = if (value) 0L else SystemClock.uptimeMillis()
            if (value && !(wantsFullscreenWidgetsPage() && pager.page == fullscreenWidgetsPage())) {
                pager.jumpTo(clockPage)
            }
            syncVideo(fresh = !value)
            invalidate()
            if (!value) postDelayed(finishWakeBlackout, AOD_FADE_MS)
        }

    private val finishWakeBlackout = Runnable {
        if (wakeBlackout) return@Runnable
        wakeBlackoutSince = 0L
        invalidate()
    }

    fun clearWakeBlackoutImmediately() {
        removeCallbacks(finishWakeBlackout)
        val wasBlackened = wakeBlackout
        wakeBlackout = false
        removeCallbacks(finishWakeBlackout)
        wakeBlackoutSince = 0L
        if (wasBlackened) syncVideo(fresh = true)
        invalidate()
    }

    private fun wakeBlackoutAlpha(now: Long): Float {
        if (wakeBlackout) return 1f
        if (wakeBlackoutSince == 0L) return 0f
        return Tween.easeInOut((1f - (now - wakeBlackoutSince) / AOD_FADE_MS.toFloat()).coerceIn(0f, 1f))
    }

    private fun backdropFade(now: Long): Float =
        backdropFadeAmount(aodFade(now), sleepBackdropFade, wakeBlackoutAlpha(now))

    /** Fades only the configured wallpaper/ground to black during double-tap sleep. */
    var sleepBackdropFade: Float = 0f
        set(value) {
            val fade = value.coerceIn(0f, 1f)
            if (field == fade) return
            field = fade
            invalidate()
        }

    /**
     * A notification lifting the dim while always-on stays on: the veil, the backdrop,
     * the seconds and the freeze come back for a moment, the slider and the guard do not
     * move. Set and cleared by the activity around a card's time.
     */
    var aodPeek: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            val now = SystemClock.uptimeMillis()
            if (value) aodUntil = now else aodSince = now
            syncAodTransitionLegs(now)
            invalidate()
        }

    /** 0 = backdrop fully there, 1 = faded to black; eased on the same curve as AOD expand/contract. */
    private fun aodFade(now: Long): Float {
        val dimmed = aod && !aodPeek
        val f = if (dimmed) (now - aodSince) / AOD_FADE_MS.toFloat() else 1f - (now - aodUntil) / AOD_FADE_MS.toFloat()
        return Tween.easeInOut(f.coerceIn(0f, 1f))
    }

    /** Always-on draws the clock once a minute, on the minute, and otherwise not at all. */
    private val minuteTick = Runnable { if (aod && displayAwake) invalidate() }
    private fun armMinuteTick() {
        removeCallbacks(minuteTick)
        val wall = System.currentTimeMillis()
        postDelayed(minuteTick, 60_000L - wall % 60_000L + 30L)
    }

    /**
     * A page that has settled into always-on wants no more frames than the slider needs —
     * or the charge cell, which plays through when the charger lands and was crawling
     * along on the minute tick before this. Or the notification strip: cards still up or
     * queued when the peek ended stood frozen mid-strip until the minute tick.
     */
    private fun frozen(now: Long): Boolean =
        aod && !aodPeek && aodFade(now) >= 1f && !lockBusy(now) && chargeAt == 0L && !badgesBusy(now) && !pager.animating() && now >= clockRollUntil &&
            !faceMorphing && !verticalMoving && noticesIdle(SystemClock.elapsedRealtime())

    /**
     * The face the clock page shows now (past halfway through a change, the one it is going to)
     * and whether it is changing — always-on keeps drawing until the morph is done, or it would
     * freeze half-way between the two faces. Set as the page draws.
     */
    private var analogShown = false
    private var faceMorphing = false
    /** The same for the digital clock on end (ClockStack), and the band round it. */
    private var verticalShown = false
    private var verticalMoving = false
    private val verticalBox = RectF()

    /** The slider is sliding in or out, held by a finger, or springing back. */
    private fun lockBusy(now: Long): Boolean =
        (lockAt != 0L && now - lockAt < lockTransitionMs()) || lockGrabbed || lockSpringAt != 0L

    private fun lockTransitionMs(): Float =
        if (!locked && aod) AOD_LOCK_RETRACT_MS else MEDIA_MS

    /** Where the slider takes touches, in panel pixels: the band, with its slop. */
    fun lockBand(): android.graphics.RectF {
        val r = markRegion()
        return android.graphics.RectF(0f, r.top - LOCK_BAND_SLOP, Panel.WIDTH.toFloat(), r.bottom + LOCK_BAND_SLOP)
    }

    /**
     * Always-on dims everything under the slider: a veil the view draws, so the slider
     * itself stays bright — and the clock, with the battery line above it, is cut out of
     * the veil and stays as it is. The slider gets its own lighter veil after it is drawn.
     */
    private fun usingCustomMainScreenAod(): Boolean =
        !previewForceClock &&
            config.activeMainScreen != PanelConfig.MAIN_SCREEN_CLOCK &&
            !(liveSwitched && side.position(frameNowMs) > 0.001f) &&
            snap.position(frameNowMs) <= 0.001f &&
            (pager.page == clockPage || (aod && pager.animating()))

    private fun drawAodVeil(canvas: Canvas) {
        val veilKeep = (1f - widgetsFullscreenPresence).coerceIn(0f, 1f)
        if (veilKeep <= 0.004f) return
        if (usingCustomMainScreenAod()) return
        // Non-AOD wake dimming is handled uniformly behind the unlock slider in drawPictureInPanelUnits
        // (blur + dim veil over everything except the bright slider itself).
        if (wakeBlackout && !aod) return
        if (!aod && aodUntil == 0L) return
        val a = (255 * AOD_VEIL_ALPHA * aodFade(frameNowMs) * veilKeep).toInt()
        if (a <= 0) return
        canvas.save()
        if (aodBandOut() && !usingCustomMainScreenAod()) {
            canvas.clipOutRect(aodClockBand())
            analogBatteryBand()?.let { canvas.clipOutRect(it) }
            if (!dateBand.isEmpty) canvas.clipOutRect(dateBand)
        }
        canvas.drawColor(a shl 24)
        canvas.restore()
    }

    /**
     * The clock and battery line's band, left out of the veil so the figures stay
     * bright. Only as wide as the clock, with a little air: the rings round the lenses
     * share these rows, and a band the full width of the panel left their arcs bright.
     */
    /**
     * The battery figure's baseline over the clock: [AOD_BATTERY_GAP] above the clock's
     * FIGURES, measured in the face they are set in, not above the clock's whole em. The
     * figures stop well short of the em's top, so measuring from it left an empty strip
     * between the battery and the time and pushed the battery up into the notifications.
     */
    private fun clockBatteryBaseline(): Float {
        val keep = extras.textSize
        extras.textSize = typed(CLOCK_SIZE)
        extras.getTextBounds("0", 0, 1, digitBounds)
        extras.textSize = keep
        return CLOCK_BASELINE + digitBounds.top - AOD_BATTERY_GAP
    }
    private val digitBounds = android.graphics.Rect()

    private val pillClock = PillClockPainter()
    private val hyperOsClockFaces = HyperOsClockFaces()
    private val customClockBandBox = RectF()
    private val customClockBandFromBox = RectF()
    private val customClockBandToBox = RectF()
    private var clockMorphFrom: String = PanelConfig.FACE_DIGITAL
    private var clockMorphTo: String = PanelConfig.FACE_DIGITAL
    private var clockMorphReady = false
    private var customBandFromWeight = 0f
    private var customBandToWeight = 0f
    private var clockUserScale = 1f
    private var clockUserDx = 0f
    private var clockUserDy = 0f
    private var clockUserRotDeg = 0f
    private var clockUserPivotX = Panel.WIDTH / 2f
    private var clockUserPivotY = CLOCK_BASELINE - CLOCK_SIZE * 0.42f
    /** The pill clock's lamp: its own time, in seconds, and the frame it was last advanced on. */
    private var lampSeconds = 0f
    private var lampAt = 0L

    /**
     * Where the battery card stands, set as drawClockLines draws it: always-on keeps it out of
     * the veil across both digital and analog/custom faces (important when battery is offset).
     */
    private fun analogBatteryBand(): RectF? = analogBattery.takeIf { !it.isEmpty }
    private val analogBattery = RectF()
    private val dateBand = RectF()
    private val dateInkBounds = android.graphics.Rect()
    private val clockGoo = ClockGoo()

    /** The analog face's dial, centred on [cx]: under the date's row, above the slider's band. */
    private fun pillDial(cx: Float, left: Float = aodContentLeft): PillClock.Dial =
        PillClock.dial(
            cx, left, Panel.WIDTH.toFloat(),
            ANALOG_ROW_BASELINE + ROW_CARD_PAD_Y + DIAL_GAP, markRegion().top - DIAL_CLEARANCE,
        )

    /** The date as the clock page spells it: Sunday, Nov 9, 2026. */
    private fun longDate(now: java.util.Calendar): String =
        java.text.SimpleDateFormat("EEEE, MMM d", java.util.Locale.getDefault()).format(now.time) +
            ", " + now.get(java.util.Calendar.YEAR)

    /**
     * Clock date and battery for both faces.
     */
    private fun drawClockLines(
        canvas: Canvas, cx: Float, contentLeft: Float, now: java.util.Calendar, m: Float,
        battery: Float, date: Float, aodNow: Float,
    ) {
        fun lerp(a: Float, b: Float) = a + (b - a) * m
        extras = extrasDate
        val baseIh = typed(DATE_SIZE)
        extras.textSize = baseIh
        extras.textAlign = Paint.Align.LEFT
        val pct = batteryPercent()
        analogBattery.setEmpty()
        val dateText = if (config.infoDateOn || config.aodDate) longDate(now) else null
        val noReadout = readoutGone
        val insideBattery = !config.batteryPercentExternal
        val rawIconW = if (pct >= 0) batteryGlyphWidth(baseIh, insideBattery) else 0f
        val figure = if (pct >= 0 && !insideBattery) "$pct%" else ""
        val rawFigW = if (figure.isNotEmpty()) extras.measureText(figure) else 0f
        val rawFigGap = if (figure.isNotEmpty()) AOD_BATTERY_GAP / 2f else 0f
        val rawBatteryTotalW = if (pct >= 0) rawFigW + rawFigGap + rawIconW else 0f
        extras.textSize = typed(CLOCK_DATE_SIZE)
        val rawDateW = dateText?.let { extras.measureText(it) } ?: 0f
        val dateAlpha = date * ClockStack.dateVisibility(m)
        val showDate = dateText != null && dateAlpha > 0.004f
        val showBattery = pct >= 0 && battery > 0.004f
        val dpToPanel = PanelConfig.PANEL_DP
        val dScale = ease("date:user-scale", config.dateScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX), 150f, linear = true)
        val dDx = ease("date:user-ox", config.dateOffsetX.coerceIn(PanelConfig.DATE_OFFSET_X_MIN, PanelConfig.DATE_OFFSET_X_MAX) * dpToPanel, 150f, linear = true)
        val dDy = ease("date:user-oy", config.dateOffsetY.coerceIn(PanelConfig.DATE_OFFSET_Y_MIN, PanelConfig.DATE_OFFSET_Y_MAX) * dpToPanel, 150f, linear = true)
        val dRot = ease("date:user-rot", config.dateRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX), 150f, linear = true)
        val bScale = ease("battery:user-scale", config.batteryScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX), 150f, linear = true)
        val bDx = ease("battery:user-ox", config.batteryOffsetX.coerceIn(PanelConfig.BATTERY_OFFSET_X_MIN, PanelConfig.BATTERY_OFFSET_X_MAX) * dpToPanel, 150f, linear = true)
        val bDy = ease("battery:user-oy", config.batteryOffsetY.coerceIn(PanelConfig.BATTERY_OFFSET_Y_MIN, PanelConfig.BATTERY_OFFSET_Y_MAX) * dpToPanel, 150f, linear = true)
        val bRot = ease("battery:user-rot", config.batteryRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX), 150f, linear = true)
        val pScale = ease("batpct:user-scale", config.batteryPctScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX), 150f, linear = true)
        val pDx = ease("batpct:user-ox", (config.batteryPctOffsetX.coerceIn(PanelConfig.BATTERY_PCT_OFFSET_X_MIN, PanelConfig.BATTERY_PCT_OFFSET_X_MAX) + PanelConfig.BATTERY_PCT_DEFAULT_BIAS_X_DP) * dpToPanel, 150f, linear = true)
        val pDy = ease("batpct:user-oy", (config.batteryPctOffsetY.coerceIn(PanelConfig.BATTERY_PCT_OFFSET_Y_MIN, PanelConfig.BATTERY_PCT_OFFSET_Y_MAX) + PanelConfig.BATTERY_PCT_DEFAULT_BIAS_Y_DP) * dpToPanel, 150f, linear = true)
        val pRot = ease("batpct:user-rot", config.batteryPctRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX), 150f, linear = true)

        val maxRowW = (Panel.WIDTH - CLOCK_FIT_MARGIN - (contentLeft + CLOCK_FIT_MARGIN)).coerceAtLeast(120f)
        val rawCombinedW = (if (showDate) rawDateW else 0f) +
            (if (showDate && showBattery) ANALOG_CARD_GAP else 0f) +
            (if (showBattery) rawBatteryTotalW else 0f)
        val digitalFit = if (showDate && rawDateW > maxRowW) maxRowW / rawDateW else 1f
        val analogFit = if (rawCombinedW > maxRowW) maxRowW / rawCombinedW else 1f
        val rowFit = digitalFit + (analogFit - digitalFit) * m

        val ih = baseIh * rowFit
        val dateFontSz = typed(CLOCK_DATE_SIZE) * rowFit
        val iconW = rawIconW * rowFit
        val figW = rawFigW * rowFit
        val figGap = rawFigGap * rowFit
        val batteryTotalW = rawBatteryTotalW * rowFit
        val dateW = rawDateW * rowFit

        extras.textSize = ih
        // Only reserve room for what is actually visible in the current mode, and keep both
        // date and battery bare (no glass box around the battery) and cleanly centred on cx.
        val dateRoom = if (showDate) dateW else 0f
        val batteryRoom = if (showBattery) batteryTotalW else 0f
        val gap = if (dateRoom > 0f && batteryRoom > 0f) ANALOG_CARD_GAP * rowFit else 0f
        val rowLeft = cx - (dateRoom + gap + batteryRoom) / 2f

        val dateGlass = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.DATE, config.glassOnDateBattery)
        val batteryGlass = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.BATTERY, config.glassOnDateBattery)
        dateBand.setEmpty()
        if (showDate && dateText != null) {
            val x = lerp(cx - dateW / 2f, rowLeft)
            val base = lerp(DATE_BASELINE, ANALOG_ROW_BASELINE)
            extras.textSize = dateFontSz
            extras.getTextBounds(dateText, 0, dateText.length, dateInkBounds)
            val datePivotX = x + dateW * 0.5f
            val datePivotY = base + (dateInkBounds.top + dateInkBounds.bottom) * 0.5f
            dateBand.set(
                x + dateInkBounds.left - ROW_CARD_PAD_X,
                base + dateInkBounds.top - ROW_CARD_PAD_Y,
                x + dateInkBounds.right + ROW_CARD_PAD_X,
                base + dateInkBounds.bottom + ROW_CARD_PAD_Y,
            )
            applyElementTransformToBand(dateBand, datePivotX, datePivotY, dDx, dDy, dScale, dRot)
            applyAodClockSquashToBand(dateBand, cx)
            val ink = colorFor("date:info", config.infoDateTint)
            val dateGlassDrawn = dateGlass && deferOver(canvas) { c ->
                val savedPaint = extras
                val savedTint = sdfTintAmount
                val savedLamp = sdfLamp
                extras = extrasDate
                extras.textAlign = Paint.Align.LEFT
                extras.textSize = dateFontSz
                extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
                sdfTintAmount = CLOCK_SDF_TINT * config.glassTintFor(com.newrearui.launcher.data.GlassElementKey.DATE)
                sdfLamp = false
                val layer = if (dateAlpha < 0.996f) {
                    c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * dateAlpha).toInt().coerceIn(0, 255))
                } else -1
                val uSaved = saveAndApplyElementTransform(c, datePivotX, datePivotY, dDx, dDy, dScale, dRot)
                try {
                    withGlassOverride(com.newrearui.launcher.data.GlassElementKey.DATE) {
                        val midY = base + (extras.ascent() + extras.descent()) / 2f
                        if (!drawSdfText(c, dateText, extras, x + dateW, midY)) {
                            c.drawText(dateText, x, base, extras)
                        }
                    }
                } finally {
                    if (uSaved >= 0) c.restoreToCount(uSaved)
                    if (layer >= 0) c.restoreToCount(layer)
                    sdfTintAmount = savedTint
                    sdfLamp = savedLamp
                    extras = savedPaint
                }
            }
            if (!dateGlassDrawn) {
                val uSaved = saveAndApplyElementTransform(canvas, datePivotX, datePivotY, dDx, dDy, dScale, dRot)
                extras.color = (ink and 0x00FFFFFF) or ((0xFF * dateAlpha).toInt().coerceIn(0, 255) shl 24)
                canvas.drawText(dateText, x, base, extras)
                if (uSaved >= 0) canvas.restoreToCount(uSaved)
            }
            extras.textSize = ih
        }
        if (showBattery) {
            val x = lerp(cx - batteryTotalW / 2f, rowLeft + dateRoom + gap)
            val base = lerp(clockBatteryBaseline(), ANALOG_ROW_BASELINE)
            val targetBatteryInk = if (config.theme == com.newrearui.launcher.data.PanelTheme.MATERIAL_YOU && config.infoBatteryColor == null) {
                config.materialYouColors.primary
            } else {
                config.infoBatteryTint
            }
            val ink = colorFor("battery:info", targetBatteryInk)
            val fm = extras.fontMetrics
            val glyphMidOffset = if (showDate && dateText != null) {
                val dateMidOffset = (dateInkBounds.top + dateInkBounds.bottom) * 0.5f
                lerp((fm.ascent + fm.descent) * 0.36f, dateMidOffset)
            } else {
                (fm.ascent + fm.descent) * 0.36f
            }
            val glyphY = base + glyphMidOffset - ih * 0.5f
            val batPivotX = x + batteryTotalW * 0.5f
            val batPivotY = glyphY + ih * 0.5f
            val pctPivotX = x + figW * 0.5f
            val pctPivotY = base + (fm.ascent + fm.descent) * 0.5f
            // Keep tight bounds matching actual drawn battery + optional shifted external percentage for AOD veil cutout.
            val iconLeft = x + figW + figGap
            analogBattery.set(iconLeft - ROW_CARD_PAD_X, glyphY - ROW_CARD_PAD_Y, x + batteryTotalW + ROW_CARD_PAD_X, glyphY + ih + ROW_CARD_PAD_Y)
            if (figure.isNotEmpty()) {
                val pctBand = RectF(x - ROW_CARD_PAD_X, glyphY - ROW_CARD_PAD_Y, x + figW + ROW_CARD_PAD_X, glyphY + ih + ROW_CARD_PAD_Y)
                applyElementTransformToBand(pctBand, pctPivotX, pctPivotY, pDx, pDy, pScale, pRot)
                analogBattery.union(pctBand)
            }
            applyElementTransformToBand(analogBattery, batPivotX, batPivotY, bDx, bDy, bScale, bRot)
            applyAodClockSquashToBand(analogBattery, cx)
            val batteryGlassDrawn = batteryGlass && deferOver(canvas) { c ->
                val savedPaint = extras
                val savedTint = sdfTintAmount
                val savedLamp = sdfLamp
                extras = extrasDate
                extras.textAlign = Paint.Align.LEFT
                extras.textSize = ih
                extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
                sdfTintAmount = CLOCK_SDF_TINT * config.glassTintFor(com.newrearui.launcher.data.GlassElementKey.BATTERY)
                sdfLamp = false
                val layer = if (battery < 0.996f) {
                    c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * battery).toInt().coerceIn(0, 255))
                } else -1
                val uSaved = saveAndApplyElementTransform(c, batPivotX, batPivotY, bDx, bDy, bScale, bRot)
                try {
                    withGlassOverride(com.newrearui.launcher.data.GlassElementKey.BATTERY) {
                        if (figure.isNotEmpty()) {
                            val pctSaved = saveAndApplyElementTransform(c, pctPivotX, pctPivotY, pDx, pDy, pScale, pRot)
                            val midY = base + (extras.ascent() + extras.descent()) / 2f
                            if (!drawSdfText(c, figure, extras, x + figW, midY)) {
                                c.drawText(figure, x, base, extras)
                            }
                            if (pctSaved >= 0) c.restoreToCount(pctSaved)
                        }
                        drawBatteryGlyph(c, x + figW + figGap, glyphY, ih, pct, glass = true)
                    }
                } finally {
                    if (uSaved >= 0) c.restoreToCount(uSaved)
                    if (layer >= 0) c.restoreToCount(layer)
                    sdfTintAmount = savedTint
                    sdfLamp = savedLamp
                    extras = savedPaint
                }
            }
            if (!batteryGlassDrawn) {
                val uSaved = saveAndApplyElementTransform(canvas, batPivotX, batPivotY, bDx, bDy, bScale, bRot)
                extras.color = (ink and 0x00FFFFFF) or ((0xFF * battery).toInt().coerceIn(0, 255) shl 24)
                if (figure.isNotEmpty()) {
                    val pctSaved = saveAndApplyElementTransform(canvas, pctPivotX, pctPivotY, pDx, pDy, pScale, pRot)
                    canvas.drawText(figure, x, base, extras)
                    if (pctSaved >= 0) canvas.restoreToCount(pctSaved)
                }
                drawBatteryGlyph(canvas, x + figW + figGap, glyphY, ih, pct)
                if (uSaved >= 0) canvas.restoreToCount(uSaved)
            }
        }

        extras = extrasDate
    }

    /**
     * The digital face's figures flat, for the change of face (ClockGoo): each glyph ON THE SAME
     * PIXELS as the figures it stands in for, so the goo takes over from them without a jump —
     * laid out by slot, the seconds at [secondsScale], filled with [paint]'s colour.
     *
     * Under GLASS the figures are distance fields (drawSdfText): each field's right edge from
     * [slotRight], its middle on the clock's centre line, its glyph [SdfText.SPREAD] inside it, at
     * whole pixels — which lands the glyph about a spread to the right of the slot's middle and
     * higher than CLOCK_BASELINE. Set slot-centred on the baseline instead, the goo's first frames
     * stood down and to the left of the figures (the owner, 2026-11-09). ORIGINAL draws them
     * slot-centred on the baseline, and so does this there.
     */
    private fun drawFiguresFlat(
        canvas: Canvas, paint: Paint, figures: String, cx: Float, span: Float, slot: Float, colon: Float, secondsScale: Float,
    ) {
        val colour = paint.color
        paint.set(extrasBody)
        paint.color = colour
        paint.style = Paint.Style.FILL
        paint.textSize = typed(CLOCK_SIZE)
        paint.textAlign = Paint.Align.LEFT
        var x = cx - span / 2f
        for ((i, ch) in figures.withIndex()) {
            val full = when (ch) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot }
            val seconds = i >= 5
            if (seconds && secondsScale <= 0.01f) break
            val w = if (seconds) full * secondsScale else full
            if (ch == ClockFigures.BLANK) { x += w; continue }
            val placed = figureAt(canvas, i, ch, x, w)
            canvas.save()
            if (seconds) {
                // As the figures do: scaled about the middle of the shrunken slot, the full-width glyph pulled into it.
                canvas.scale(secondsScale, secondsScale, x + w / 2f, CLOCK_BASELINE - CLOCK_SIZE * 0.35f)
                canvas.translate(-(full - w) / 2f, 0f)
            }
            val glyph = ch.toString()
            val adv = paint.measureText(glyph)
            canvas.drawText(glyph, x + (full - adv) / 2f, CLOCK_BASELINE, paint)
            canvas.restore()
            canvas.restoreToCount(placed)
            x += w
        }
    }

    /**
     * DEBUG BUILDS ONLY: `adb shell setprop debug.newrearui.clocktime 10:10:30` holds the clock at
     * that time, to look at a face without waiting for it; empty, the real time. Read at most once
     * a second.
     */
    private fun clockOverride(): IntArray? {
        if (!com.newrearui.launcher.BuildConfig.DEBUG) return null
        val now = SystemClock.uptimeMillis()
        if (now - clockOverrideReadAt > 1_000L) {
            clockOverrideReadAt = now
            val raw = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                    .invoke(null, "debug.newrearui.clocktime") as? String
            }.getOrNull().orEmpty()
            clockOverrideValue = Regex("""(\d{1,2}):(\d{2}):(\d{2})""").matchEntire(raw.trim())
                ?.destructured?.let { (h, m, s) -> intArrayOf(h.toInt(), m.toInt(), s.toInt()) }
        }
        return clockOverrideValue
    }
    private var clockOverrideReadAt = 0L
    private var clockOverrideValue: IntArray? = null

    private fun aodClockBand(): RectF {
        // Once a frame: the backdrop's share of the veil and the veil's own cut-out are drawn at
        // either end of it, and must be the same band while it is moving.
        if (bandFrameMs != frameNowMs) { bandFrame.set(clockBandNow()); bandFrameMs = frameNowMs }
        return bandFrame
    }
    private val bandFrame = RectF()
    private var bandFrameMs = -1L

    private fun unSquashedClockBandTop(): Float {
        val smallT = (clockBatteryBaseline() - typed(DATE_SIZE) - 8f).coerceAtLeast(48f)
        val tallT = ANALOG_ROW_BASELINE - typed(DATE_SIZE) - ROW_CARD_PAD_Y
        val mix = maxOf(faceAmount, verticalAmount, customClockAmount).coerceIn(0f, 1f)
        return smallT + (tallT - smallT) * mix
    }

    private fun applyAodClockSquashToBand(rect: RectF, cx: Float = aodClockCx) {
        if (rect.isEmpty || (aodSquashDy == 0f && aodSquashScale >= 0.999f)) return
        val s = aodSquashScale
        rect.set(
            cx + (rect.left - cx) * s,
            aodSquashPivotY + (rect.top - aodSquashPivotY) * s + aodSquashDy,
            cx + (rect.right - cx) * s,
            aodSquashPivotY + (rect.bottom - aodSquashPivotY) * s + aodSquashDy,
        )
    }

    private fun clockBandNow(): RectF {
        val half = if (aodClockSpan > 0f) aodClockSpan / 2f + AOD_BAND_AIR else Panel.WIDTH.toFloat()
        val band = RectF(
            aodClockCx - half, clockBatteryBaseline() - typed(DATE_SIZE) - 8f,
            // Stops just under the baseline: the figures have no descenders, and the old
            // fifth of the clock's height below it reached into the top of the date's
            // line, leaving the date brighter than the rest of the display.
            aodClockCx + half, minOf(CLOCK_BASELINE + AOD_BAND_BELOW, DATE_BASELINE - typed(DATE_SIZE) - ROW_CARD_PAD_Y - 1f),
        )
        // On end: round the stack.
        if (verticalAmount > 0.001f && !verticalBox.isEmpty) bandToward(band, verticalBox, verticalAmount)
        // The analog face: the dial alone. The battery's card is its own band beside it
        // (analogBatteryBand); the date stays under the veil, as the digital face's date line
        // does. A band of the dial's width over the row lit half the date (2026-11-09).
        if (faceAmount > 0.001f) {
            val d = pillDial(aodClockCx)
            // With air above and below too: a hand pointing straight up or down ends in a round cap
            // and a rim of glass a little past the dial's edge, and that end stood under the
            // veil, dimmer than the rest of the hand (the owner, 2026-11-15). Less than the room
            // the dial keeps from the date's row and the slider's band.
            bandToward(band, RectF(d.left - AOD_BAND_AIR, d.top - DIAL_BAND_AIR, d.right + AOD_BAND_AIR, d.bottom + DIAL_BAND_AIR), faceAmount)
        }
        if (customBandFromWeight > 0.001f && !customClockBandFromBox.isEmpty) {
            bandToward(band, customClockBandFromBox, customBandFromWeight)
        }
        if (customBandToWeight > 0.001f && !customClockBandToBox.isEmpty) {
            bandToward(band, customClockBandToBox, customBandToWeight)
        }
        applyClockUserTransformToBand(band, clockUserPivotX, clockUserPivotY)
        applyAodClockSquashToBand(band, aodClockCx)
        return band
    }

    private fun saveAndApplyClockUserTransform(canvas: Canvas, cx: Float, pivotY: Float): Int =
        saveAndApplyElementTransform(canvas, cx, pivotY, clockUserDx, clockUserDy, clockUserScale, clockUserRotDeg)

    private fun applyClockUserTransformToBand(rect: RectF, cx: Float, pivotY: Float) =
        applyElementTransformToBand(rect, cx, pivotY, clockUserDx, clockUserDy, clockUserScale, clockUserRotDeg)

    private fun saveAndApplyElementTransform(
        canvas: Canvas, cx: Float, pivotY: Float, dx: Float, dy: Float, scale: Float, rotDeg: Float,
    ): Int {
        val hasTx = dx != 0f || dy != 0f
        val hasScale = kotlin.math.abs(scale - 1f) > 0.001f
        val hasRot = kotlin.math.abs(rotDeg) > 0.05f
        if (!hasTx && !hasScale && !hasRot) return -1
        val saved = canvas.save()
        if (hasTx) canvas.translate(dx, dy)
        if (hasScale) canvas.scale(scale, scale, cx, pivotY)
        if (hasRot) canvas.rotate(rotDeg, cx, pivotY)
        return saved
    }

    private fun applyElementTransformToBand(
        rect: RectF, cx: Float, pivotY: Float, dxPx: Float, dyPx: Float, scale: Float, rotDeg: Float,
    ) {
        if (rect.isEmpty) return
        var l = cx + (rect.left - cx) * scale
        var t = pivotY + (rect.top - pivotY) * scale
        var r = cx + (rect.right - cx) * scale
        var b = pivotY + (rect.bottom - pivotY) * scale
        if (kotlin.math.abs(rotDeg) > 0.05f) {
            val rad = Math.toRadians(rotDeg.toDouble())
            val cosA = kotlin.math.abs(kotlin.math.cos(rad)).toFloat()
            val sinA = kotlin.math.abs(kotlin.math.sin(rad)).toFloat()
            val hw = (r - l) * 0.5f
            val hh = (b - t) * 0.5f
            val rcx = (l + r) * 0.5f
            val rcy = (t + b) * 0.5f
            val nHw = hw * cosA + hh * sinA
            val nHh = hw * sinA + hh * cosA
            val dx = rcx - cx
            val dy = rcy - pivotY
            val rawCos = kotlin.math.cos(rad).toFloat()
            val rawSin = kotlin.math.sin(rad).toFloat()
            val rotCx = cx + dx * rawCos - dy * rawSin
            val rotCy = pivotY + dx * rawSin + dy * rawCos
            l = rotCx - nHw; t = rotCy - nHh; r = rotCx + nHw; b = rotCy + nHh
        }
        rect.set(l + dxPx, t + dyPx, r + dxPx, b + dyPx)
    }

    /**
     * [band] on its way to [to], [t] of the way — ROUND BOTH WHILE THE CLOCK IS BETWEEN THEM. The
     * band used to change from the one face's to the other's in one step, half-way through the
     * morph: for those frames part of the clock stood outside it, under the veil, dimmer than the
     * rest (the owner, 2026-11-15: "part of it is not brightened like the rest"). Each edge goes
     * out to the wider of the two at the start of the change and comes in to the new face's at
     * its end, so the band holds the whole clock all the way, and never jumps.
     */
    private fun bandToward(band: RectF, to: RectF, t: Float) {
        fun edge(a: Float, b: Float, outer: Float): Float = when {
            t >= 0.999f -> b
            t < BAND_EDGE -> a + (outer - a) * (t / BAND_EDGE)
            t > 1f - BAND_EDGE -> outer + (b - outer) * ((t - (1f - BAND_EDGE)) / BAND_EDGE)
            else -> outer
        }
        band.set(
            edge(band.left, to.left, minOf(band.left, to.left)),
            edge(band.top, to.top, minOf(band.top, to.top)),
            edge(band.right, to.right, maxOf(band.right, to.right)),
            edge(band.bottom, to.bottom, maxOf(band.bottom, to.bottom)),
        )
    }
    /** How far the clock is toward the analog face, standing on end, or a custom HyperOS face: 0 to 1. */
    private var faceAmount = 0f
    private var verticalAmount = 0f
    private var customClockAmount = 0f
    /** Where the clock page last drew its clock: centre, left bound, vertical squash, and full width. */
    private var aodClockCx = Panel.WIDTH / 2f
    private var aodContentLeft = Panel.CUTOUT_RIGHT.toFloat()
    private var aodClockSpan = 0f
    private var aodSquashDy = 0f
    private var aodSquashScale = 1f
    private var aodSquashPivotY = 0f

    /** Whether the band is left out: always on the way into always-on, at rest on the clock page otherwise. */
    private fun aodBandOut(): Boolean = aod || pager.restingAt(clockPage)

    /**
     * The band's share of the veil, laid on the backdrop itself, under the clock. The veil
     * above clips the band out so the figures stay bright, and without this the backdrop
     * behind them stayed brighter than above and below for as long as the fade ran.
     */
    private fun drawAodBandVeil(canvas: Canvas) {
        if (usingCustomMainScreenAod()) return
        if (!aod && aodUntil == 0L) return
        if (!aodBandOut()) return
        val a = (255 * AOD_VEIL_ALPHA * aodFade(frameNowMs)).toInt()
        if (a <= 0) return
        veilPaint.color = a shl 24
        canvas.drawRect(aodClockBand(), veilPaint)
        analogBatteryBand()?.let { canvas.drawRect(it, veilPaint) }
        if (!dateBand.isEmpty) canvas.drawRect(dateBand, veilPaint)
    }

    /** The slider's own, lighter veil in always-on: dimmed a little, never as much as the page. */
    private fun drawAodSliderVeil(canvas: Canvas) {
        if (isShowingFullscreenWidgets()) return
        if (wakeBlackout) return
        if (!aod && aodUntil == 0L) return
        if (!locked) return
        val a = (255 * AOD_SLIDER_VEIL_ALPHA * aodFade(frameNowMs)).toInt()
        if (a <= 0) return
        val b = lockBand()
        veilPaint.color = a shl 24
        // NOT OVER THE CLOCK. The band is the slider's touch band, a good deal taller than the
        // slider, and its top lay over the foot of the analog dial: a hand pointing down had its
        // end under this veil, dimmer than the rest of it (the owner, 2026-11-15).
        canvas.save()
        if (aodBandOut() && !usingCustomMainScreenAod()) {
            canvas.clipOutRect(aodClockBand())
            analogBatteryBand()?.let { canvas.clipOutRect(it) }
            if (!dateBand.isEmpty) canvas.clipOutRect(dateBand)
        }
        canvas.drawRect(b.left, b.top, b.right, b.bottom, veilPaint)
        canvas.restore()
    }
    private val veilPaint = android.graphics.Paint()

    /**
     * Going to sleep — the double tap's dim, or always-on — the rings close to zero over a
     * second, and open again the same way when the panel is back. Its own clock, so it
     * works for the dim too, which the view otherwise knows nothing about.
     */
    private var ringsDurationMs = AOD_FADE_MS

    fun setRingsClosed(closed: Boolean, durationMs: Long = AOD_FADE_MS) {
        val dur = durationMs.coerceAtLeast(1L)
        if (ringsClosed == closed && ringsDurationMs == dur) return
        ringsDurationMs = dur
        ringsClosed = closed
    }

    var ringsClosed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            ringsAt = SystemClock.uptimeMillis()
            invalidate()
        }
    private var ringsAt = 0L
    private fun ringsFade(now: Long): Float {
        if (ringsAt == 0L) return if (ringsClosed) 1f else 0f
        val t = ((now - ringsAt) / ringsDurationMs.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (t < 1f) animating = true
        val eased = Tween.easeInOut(t)
        return if (ringsClosed) eased else 1f - eased
    }

    /** Table perimeter glow is disabled; kept false for mirror state compatibility. */
    var tableGlow: Boolean = false

    // ---- always-on's notification icons, and the margins' glow as one lands (AodBadges) -----

    /** When each app's icon arrived (uptime), for its coming in; 0 for one that was there as always-on began. */
    private val badgeBorn = HashMap<String, Long>()
    private val badgeAccents = HashMap<String, Int>()
    /** Where each icon stood last frame (its place on the rim), and the ones on their way back into the camera: from where, since when. */
    private val badgePlace = HashMap<String, Float>()
    private val badgeLeaving = HashMap<String, Pair<Float, Long>>()
    /** When the last notification landed in always-on (uptime), 0 for none glowing; and its app's colour. */
    private var noticeGlowAt = 0L
    /** When the glow now going began (uptime): the first notification of its run. */
    private var noticeGlowFrom = 0L
    private var noticeGlowColor = 0xFFFFFFFF.toInt()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeBox = RectF()
    private val livePillGlow = android.graphics.BlurMaskFilter(7f, android.graphics.BlurMaskFilter.Blur.NORMAL)

    /** The colour [pkg]'s icon is mostly of (AodBadges.accent), found once. */
    private fun accentOf(pkg: String): Int = badgeAccents[pkg] ?: run {
        // NOT KEPT WHERE THE ICON COULD NOT BE HAD: white was kept for the app from then on, and a
        // call's card was grey whenever its first try had failed (the owner, 2026-11-16).
        val icon = iconFor(pkg) ?: return 0xFFFFFFFF.toInt()
        if (badgeAccents.size >= 48) badgeAccents.clear()
        runCatching {
            val bmp = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                icon.setBounds(0, 0, 32, 32)
                icon.draw(Canvas(bmp))
                val px = IntArray(32 * 32)
                bmp.getPixels(px, 0, 32, 0, 0, 32, 32)
                AodBadges.accent(px)
            } finally {
                bmp.recycle()
            }
        }.getOrDefault(0xFFFFFFFF.toInt()).also { badgeAccents[pkg] = it }
    }

    /** A notification from [pkg] has landed while the back is in always-on: the margins glow in its colour. */
    private fun glowForNotice(pkg: String) {
        val now = SystemClock.uptimeMillis()
        // Only a glow still going runs from its colour to the new app's. One that has ended
        // leaves nothing to run from: starting from its colour, a notification minutes later
        // glowed in the last app's colour for half a second first (the owner, 2026-11-11).
        if (noticeGlowAt == 0L || now - noticeGlowAt >= NoticeGlow.MS) {
            colorTweens.remove("notice-glow")
            noticeGlowFrom = now
        }
        // Landing in a glow still going, it carries that glow on: its colour runs to this app's,
        // and it lasts as long from now as it would have from its start (NoticeGlow.strength).
        noticeGlowColor = accentOf(pkg)
        noticeGlowAt = now
    }

    /** An icon still arriving, or the margins still glowing: always-on's frozen page draws on for it. */
    private fun badgesBusy(now: Long): Boolean =
        (noticeGlowAt != 0L && now - noticeGlowAt < NoticeGlow.MS) ||
            badgeBorn.values.any { it != 0L && now - it < AodBadges.SPAWN_MS } ||
            badgeLeaving.values.any { now - it.second < AodBadges.LEAVE_MS } ||
            legs["aod:cam-squeeze"]?.let { frameNowMs - it.startMs < AOD_FADE_MS } == true ||
            legs["aod:edge-left"]?.let { frameNowMs - it.startMs < AOD_EDGE_ANIM_MS.toLong() } == true ||
            legs["aod:edge-top"]?.let { frameNowMs - it.startMs < AOD_EDGE_ANIM_MS.toLong() } == true ||
            legs["aod:edge-bottom"]?.let { frameNowMs - it.startMs < AOD_EDGE_ANIM_MS.toLong() } == true ||
            legs["aod:bottom-slider-hide"]?.let { frameNowMs - it.startMs < BOTTOM_SLIDER_HIDE_MS.toLong() } == true

    internal fun hasCameraAodBadges(): Boolean {
        if (!config.aodNotices || config.aodNoticePlacement != "cameras") return false
        return history.isNotEmpty() || (liveSwitched && lives.isNotEmpty())
    }

    internal fun hasAodBadges(): Boolean {
        if (!config.aodNotices) return false
        return history.isNotEmpty() || (liveSwitched && lives.isNotEmpty())
    }

    internal fun aodCameraBadgeRightEdge(): Float {
        val ring = config.effectiveRingLayout
        val scaleX = if (width > 0) width.toFloat() / Panel.WIDTH else 1f
        val twoDp = 2f * resources.displayMetrics.density / scaleX.coerceAtLeast(0.01f)
        return ring.cx + AodBadges.RADIUS + AodBadges.ICON * 0.5f + 18f + twoDp
    }

    private var lastBadgeEdgeLeft = Panel.CUTOUT_RIGHT.toFloat()
    private var lastBadgeEdgeTop = 0f
    private var lastBadgeEdgeBottom = 0f

    private fun updateAodBadgeEdges(): Triple<Float, Float, Float> {
        val baseLeft = Panel.CUTOUT_RIGHT.toFloat()
        val liveCount = if (liveSwitched) lives.take(LIVE_BADGES).size else 0
        val count = history.distinctBy { it.pkg }.take(AodBadges.MAX).size + liveCount
        if (count <= 0 || !config.aodNotices || bottomBadgesHiddenBySlider(frameNowMs)) {
            return Triple(lastBadgeEdgeLeft, lastBadgeEdgeTop, lastBadgeEdgeBottom)
        }
        val scaleX = if (width > 0) width.toFloat() / Panel.WIDTH else 1f
        val scaleY = if (height > 0) height.toFloat() / Panel.HEIGHT else 1f
        val density = resources.displayMetrics.density
        val pad = 12f + 2f * density / scaleX.coerceAtLeast(0.01f)
        if (config.aodNoticePlacement == "cameras") {
            lastBadgeEdgeLeft = maxOf(baseLeft, aodCameraBadgeRightEdge())
            lastBadgeEdgeTop = 0f
            lastBadgeEdgeBottom = 0f
        } else {
            val cells = AodBadgePlacement.cells(
                config.aodNoticePlacement,
                count,
                WidgetLayout.SAFE_LEFT,
                unSquashedClockBandTop(),
                config.aodNoticeSize,
                config.aodNoticeOffsetX * density / scaleX.coerceAtLeast(0.01f),
                config.aodNoticeOffsetY * density / scaleY.coerceAtLeast(0.01f),
            )
            val minTop = cells.minOfOrNull { it.top } ?: 0f
            val maxBottom = cells.maxOfOrNull { it.bottom } ?: 0f
            val midY = (minTop + maxBottom) * 0.5f
            val visualHalf = AodBadgePlacement.iconSize(config.aodNoticeSize) * 0.5f
            val visualBottom = (cells.maxOfOrNull { it.y } ?: 0f) + visualHalf
            val visualTop = (cells.minOfOrNull { it.y } ?: 0f) - visualHalf
            val tightPad = 6f + 2f * density / scaleY.coerceAtLeast(0.01f)
            lastBadgeEdgeLeft = baseLeft
            if (midY <= Panel.HEIGHT * 0.5f) {
                lastBadgeEdgeTop = (visualBottom + tightPad).coerceAtMost(Panel.HEIGHT - 180f)
                lastBadgeEdgeBottom = 0f
            } else {
                lastBadgeEdgeTop = 0f
                lastBadgeEdgeBottom = (Panel.HEIGHT - (visualTop - tightPad - 6f)).coerceIn(0f, Panel.HEIGHT - 180f)
            }
        }
        return Triple(lastBadgeEdgeLeft, lastBadgeEdgeTop, lastBadgeEdgeBottom)
    }

    private fun wantCameraSqueezeAt(atMs: Long = frameNowMs): Boolean =
        aod && !aodPeek && !wakeBlackout && hasAodBadges() && !bottomBadgesHiddenBySlider(atMs)

    private fun wantCameraSqueeze(): Boolean = wantCameraSqueezeAt(frameNowMs)

    private fun evalLegAt(key: String, defaultVal: Float, durationMs: Float, atMs: Long): Float {
        val leg = legs[key] ?: return defaultVal
        val t = ((atMs - leg.startMs).toFloat() / durationMs).coerceIn(0f, 1f)
        return leg.from + (leg.to - leg.from) * Tween.easeInOut(t)
    }

    private fun syncAodTransitionLegs(now: Long) {
        val want = wantCameraSqueezeAt(now)
        val sqTarget = if (want) 1f else 0f
        val curSq = evalLegAt("aod:cam-squeeze", sqTarget, AOD_FADE_MS.toFloat(), now)
        legs["aod:cam-squeeze"] = Leg(curSq, sqTarget, now)

        val baseLeft = Panel.CUTOUT_RIGHT.toFloat()
        val raw = if (want) updateAodBadgeEdges() else null
        val tLeft = if (want) {
            if (config.aodNoticePlacement == "cameras") maxOf(baseLeft, aodCameraBadgeRightEdge()) else maxOf(baseLeft, raw!!.first)
        } else baseLeft
        val tTop = if (want && config.aodNoticePlacement != "cameras") raw!!.second else 0f
        val tBottom = if (want && config.aodNoticePlacement != "cameras") raw!!.third else 0f
        legs["aod:edge-left"] = Leg(evalLegAt("aod:edge-left", baseLeft, AOD_EDGE_ANIM_MS, now), tLeft, now)
        legs["aod:edge-top"] = Leg(evalLegAt("aod:edge-top", 0f, AOD_EDGE_ANIM_MS, now), tTop, now)
        legs["aod:edge-bottom"] = Leg(evalLegAt("aod:edge-bottom", 0f, AOD_EDGE_ANIM_MS, now), tBottom, now)
    }

    private fun aodBadgeSqueezeAmount(): Float =
        ease("aod:cam-squeeze", if (wantCameraSqueeze()) 1f else 0f, AOD_FADE_MS.toFloat())

    internal fun cameraContentLeft(squeeze: Float = aodBadgeSqueezeAmount()): Float {
        val base = Panel.CUTOUT_RIGHT.toFloat()
        val target = if (config.aodNoticePlacement == "cameras") maxOf(base, aodCameraBadgeRightEdge())
        else updateAodBadgeEdges().first
        return base + (target - base) * squeeze.coerceIn(0f, 1f)
    }

    internal fun cameraWidgetLeftInset(squeeze: Float = aodBadgeSqueezeAmount()): Float {
        val target = if (config.aodNoticePlacement == "cameras") aodCameraBadgeRightEdge()
        else updateAodBadgeEdges().first
        return (target - WidgetLayout.SAFE_LEFT).coerceAtLeast(0f) * squeeze.coerceIn(0f, 1f)
    }

    internal fun aodPanelEdgeTop(squeeze: Float = aodBadgeSqueezeAmount()): Float =
        updateAodBadgeEdges().second * squeeze.coerceIn(0f, 1f)

    internal fun aodPanelEdgeBottom(squeeze: Float = aodBadgeSqueezeAmount()): Float =
        updateAodBadgeEdges().third * squeeze.coerceIn(0f, 1f)

    internal fun aodWidgetTopInset(baseTop: Float = WidgetLayout.SAFE_TOP, squeeze: Float = aodBadgeSqueezeAmount()): Float =
        (updateAodBadgeEdges().second - baseTop).coerceAtLeast(0f) * squeeze.coerceIn(0f, 1f)

    internal fun aodWidgetBottomInset(baseBottom: Float = WidgetLayout.SAFE_BOTTOM, squeeze: Float = aodBadgeSqueezeAmount()): Float =
        (updateAodBadgeEdges().third - (Panel.HEIGHT - baseBottom)).coerceAtLeast(0f) * squeeze.coerceIn(0f, 1f)

    /** Smoothly animated AOD safe insets (left, top, bottom) so badge appearance, count, size, and placement transitions scale text cleanly at display refresh rate. */
    private fun resolvedAodEdges(): Triple<Float, Float, Float> {
        val baseLeft = Panel.CUTOUT_RIGHT.toFloat()
        if (renderingStaticClockPreview) return Triple(baseLeft, 0f, 0f)
        val want = wantCameraSqueeze()
        val raw = if (want) updateAodBadgeEdges() else null
        val targetLeft = if (want) {
            if (config.aodNoticePlacement == "cameras") maxOf(baseLeft, aodCameraBadgeRightEdge()) else maxOf(baseLeft, raw!!.first)
        } else baseLeft
        val targetTop = if (want && config.aodNoticePlacement != "cameras") raw!!.second else 0f
        val targetBottom = if (want && config.aodNoticePlacement != "cameras") raw!!.third else 0f
        val left = ease("aod:edge-left", targetLeft, AOD_EDGE_ANIM_MS, epsilon = 0.25f)
        val top = ease("aod:edge-top", targetTop, AOD_EDGE_ANIM_MS, epsilon = 0.25f)
        val bottom = ease("aod:edge-bottom", targetBottom, AOD_EDGE_ANIM_MS, epsilon = 0.25f)
        return Triple(left, top, bottom)
    }

    /** The margins' glow for the notification that last landed: hard, soft, hard, soft, off (NoticeGlow). */
    private fun drawNoticeGlow(canvas: Canvas) {
        if (noticeGlowAt == 0L) return
        val ms = frameNowMs - noticeGlowAt
        if (ms >= NoticeGlow.MS || !aod) { noticeGlowAt = 0L; return }
        animating = true
        // From the last app's colour to this one's, if that one was still glowing.
        val color = colorFor("notice-glow", noticeGlowColor)
        val paint = NoticeGlow.frame(
            Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), color,
            NoticeGlow.strength(frameNowMs - noticeGlowFrom, ms) * aodFade(frameNowMs), cornerRadius(),
            seconds = (frameNowMs - noticeGlowFrom) / 1000f, seed = (noticeGlowFrom % 6283L) / 1000f,
        ) ?: return
        canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), paint)
    }

    /**
     * Always-on's notification icons: the apps with something waiting, round the bottom camera
     * to its right, each turned as the rim is where it stands, with how many at its bottom
     * right when there is more than one — the number rolling over as the clock's figures do.
     * Over the veil, so they are as bright as the clock.
     */
    private var aodBadgeCells = emptyList<AodBadgePlacement.Cell>()
    private var aodNotificationCount = 0
    private var aodCameraBadgeCount = 0
    private val lastCameraBadgeSlots = HashMap<String, AodBadges.Slot>()

    private fun placedBadgeSlot(index: Float, count: Int, live: Boolean, cy: Float, out: Float): AodBadges.Slot {
        if (config.aodNoticePlacement == "cameras") {
            val global = (index + (count - 1) / 2f).toInt().coerceIn(0, (count - 1).coerceAtLeast(0)) + if (live) aodNotificationCount else 0
            val total = aodCameraBadgeCount
            val upper = global % 2 == 0
            val cameraCount = if (upper) (total + 1) / 2 else total / 2
            val ring = config.effectiveRingLayout
            return AodBadges.slot(AodBadges.place(global / 2, cameraCount), ring.cx.toFloat(), (if (upper) ring.cyFirst else ring.cySecond).toFloat(), out)
        }
        if (aodBadgeCells.isEmpty()) return AodBadges.slot(index, config.effectiveRingLayout.cx.toFloat(), cy, out)
        val offset = if (live) aodNotificationCount else 0
        val i = (index + (count - 1) / 2f).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))
        val cell = aodBadgeCells[(offset + i).coerceIn(0, aodBadgeCells.lastIndex)]
        return AodBadges.Slot(cell.x, cell.y, 0f)
    }

    var aodSliderShown: Boolean = false

    internal fun bottomBadgesHiddenBySlider(nowMs: Long): Boolean {
        if (config.aodNoticePlacement != "bottom" || suppressInlineLock || sleepSliderAlpha <= 0.001f) return false
        return if (aod && !aodPeek) {
            aodSliderShown && (locked || lockSwap(nowMs) > 0.001f)
        } else {
            locked || lockSwap(nowMs) > 0.001f
        }
    }

    private fun drawAodBadges(canvas: Canvas) {
        // IN AND OUT OF ALWAYS-ON THEY COME OUT OF THE CAMERA AND GO BACK INTO IT (the owner,
        // 2026-11-11), one after another — not faded with the page: out as always-on comes in,
        // back in over its going (AOD_FADE_MS, while this group is still drawn).
        val leavingAod = !aod
        if (!config.aodNotices || aodPeek || (leavingAod && (aodUntil == 0L || frameNowMs - aodUntil >= AOD_FADE_MS))) {
            badgeBorn.clear(); badgePlace.clear(); badgeLeaving.clear(); lastCameraBadgeSlots.clear()
            return
        }
        val bottomHideT = if (config.aodNoticePlacement == "bottom") {
            ease("aod:bottom-slider-hide", if (bottomBadgesHiddenBySlider(frameNowMs)) 1f else 0f, BOTTOM_SLIDER_HIDE_MS)
        } else 0f
        if (config.aodNoticePlacement == "bottom" && bottomHideT >= 0.996f) return
        val lay = config.effectiveRingLayout
        val notifications = AodBadges.of(history.map { it.pkg })
        val live = if (liveSwitched) AodBadges.of(lives.map { it.pkg }).take(LIVE_BADGES).map { it.copy(count = 1) } else emptyList()
        aodNotificationCount = notifications.size
        aodCameraBadgeCount = notifications.size + live.size
        aodBadgeCells = if (config.aodNoticePlacement == "cameras") emptyList() else
            AodBadgePlacement.cells(config.aodNoticePlacement, notifications.size + live.size, WidgetLayout.SAFE_LEFT, unSquashedClockBandTop(), config.aodNoticeSize, config.aodNoticeOffsetX * resources.displayMetrics.density / (width.toFloat() / Panel.WIDTH).coerceAtLeast(0.01f), config.aodNoticeOffsetY * resources.displayMetrics.density / (height.toFloat() / Panel.HEIGHT).coerceAtLeast(0.01f))
        val sliderShown = (1f - bottomHideT).coerceIn(0f, 1f)
        val sliderScale = 1f - 0.30f * bottomHideT
        val sliderDy = 14f * bottomHideT
        drawBadgeRun(canvas, "n:", notifications, lay.cySecond.toFloat(), leavingAod, live = false, shown = sliderShown, extraScale = sliderScale, extraDy = sliderDy)
        drawBadgeRun(canvas, "l:", live, lay.cyFirst.toFloat(), leavingAod, live = true, shown = sliderShown, extraScale = sliderScale, extraDy = sliderDy)
    }

    /**
     * One run of always-on's icons, [badges], round the camera at [cy]. [tag] keeps its icons'
     * comings and goings apart from the other run's (an app may be in both).
     */
    private fun drawBadgeRun(
        canvas: Canvas,
        tag: String,
        badges: List<AodBadges.Badge>,
        cy: Float,
        leavingAod: Boolean,
        live: Boolean,
        shown: Float = 1f,
        extraScale: Float = 1f,
        extraDy: Float = 0f,
    ) {
        val showing = badges.mapTo(HashSet()) { tag + it.pkg }
        // One no longer among them goes back into the camera from where it stood.
        val gone = badgeBorn.keys.filter { it.startsWith(tag) && it !in showing }
        for (k in gone) {
            badgeBorn.remove(k)
            badgePlace.remove(k)?.let { badgeLeaving[k] = it to frameNowMs }
            legs.remove("aod-badge:$k")
        }
        val lay = config.effectiveRingLayout
        val half = (if (config.aodNoticePlacement == "cameras") AodBadges.ICON else AodBadgePlacement.iconSize(config.aodNoticeSize)) / 2f
        if (config.aodNoticePlacement != "cameras") badgeLeaving.keys.removeAll { it.startsWith(tag) }
        val leaving = badgeLeaving.entries.iterator()
        while (leaving.hasNext()) {
            val (k, was) = leaving.next()
            if (!k.startsWith(tag)) continue
            val ms = frameNowMs - was.second
            val icon = icons[k.removePrefix(tag)]
            if (ms >= AodBadges.LEAVE_MS || k in showing || icon == null) { leaving.remove(); lastCameraBadgeSlots.remove(k); continue }
            animating = true
            val m = AodBadges.leave(ms)
            val previous = lastCameraBadgeSlots[k]
            val slot = if (previous != null && config.aodNoticePlacement == "cameras") {
                val originY = if (kotlin.math.abs(previous.y - lay.cyFirst) < kotlin.math.abs(previous.y - lay.cySecond)) lay.cyFirst.toFloat() else lay.cySecond.toFloat()
                AodBadges.Slot(lay.cx + (previous.x - lay.cx) * m.out, originY + (previous.y - originY) * m.out, previous.turn)
            } else placedBadgeSlot(was.first, (if (live) LIVE_BADGES else AodBadges.MAX), live, cy, m.out)
            canvas.save()
            canvas.translate(slot.x, slot.y + extraDy)
            canvas.rotate(slot.turn)
            canvas.scale(m.scale * extraScale, m.scale * extraScale)
            icon.setBounds(-half.toInt(), -half.toInt(), half.toInt(), half.toInt())
            icon.alpha = (255 * m.alpha * shown).toInt().coerceIn(0, 255)
            icon.draw(canvas)
            icon.alpha = 255
            canvas.restore()
        }
        if (badges.isEmpty()) return
        val size = extras.textSize
        val align = extras.textAlign
        val ink = extras.color
        for ((i, b) in badges.withIndex()) {
            val k = tag + b.pkg
            val icon = iconFor(b.pkg) ?: continue
            // Out of the camera's middle to its place on the rim: as it lands, or — the ones
            // waiting as always-on comes in — one after another from when it began.
            val born = badgeBorn.getOrPut(k) {
                // A first sight has no move to make: it comes out where it belongs.
                legs.remove("aod-badge:$k")
                if (frameNowMs - aodSince < AOD_FADE_MS) aodSince + i * BADGE_STAGGER_MS else frameNowMs
            }
            // And back into it as always-on goes, the last first.
            val m = if (leavingAod) AodBadges.leave(frameNowMs - aodUntil - (badges.size - 1 - i) * BADGE_STAGGER_MS)
            else AodBadges.spawn(frameNowMs - born)
            if (leavingAod || frameNowMs - born < AodBadges.SPAWN_MS) animating = true
            // The run is centred, the latest at its top: each moves over as one comes or goes.
            val place = AodBadges.place(i, badges.size)
            badgePlace[k] = place
            val slot = placedBadgeSlot(place, badges.size, live, cy, m.out)
            if (config.aodNoticePlacement == "cameras") lastCameraBadgeSlots[k] = placedBadgeSlot(place, badges.size, live, cy, 1f)
            val a = (255 * m.alpha * shown).toInt().coerceIn(0, 255)
            canvas.save()
            canvas.translate(slot.x, slot.y + extraDy)
            canvas.rotate(slot.turn)
            canvas.scale(m.scale * extraScale, m.scale * extraScale)
            icon.setBounds(-half.toInt(), -half.toInt(), half.toInt(), half.toInt())
            icon.alpha = a
            icon.draw(canvas)
            icon.alpha = 255
            if (live) {
                // LIVE: where the others carry their number, a little pill of green glass, glowing
                // (the owner, 2026-11-11: "to signalize they are live"). Still, as always-on is.
                val h = LIVE_PILL_H
                val w = LIVE_PILL_W
                val cx = half * 0.82f
                val cy = half * 0.82f
                badgeBox.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                badgePaint.style = Paint.Style.FILL
                badgePaint.maskFilter = livePillGlow
                badgePaint.color = (LIVE_GREEN and 0x00FFFFFF) or ((0xE0 * a / 255) shl 24)
                canvas.drawRoundRect(badgeBox, h / 2f, h / 2f, badgePaint)
                badgePaint.maskFilter = null
                badgePaint.color = (LIVE_GREEN and 0x00FFFFFF) or ((0xD9 * a / 255) shl 24)
                canvas.drawRoundRect(badgeBox, h / 2f, h / 2f, badgePaint)
                // The glass's lit edge, and a glint along its top.
                badgePaint.style = Paint.Style.STROKE
                badgePaint.strokeWidth = 1.2f
                badgePaint.color = 0xFFFFFF or ((0xB0 * a / 255) shl 24)
                canvas.drawRoundRect(badgeBox, h / 2f, h / 2f, badgePaint)
                badgePaint.style = Paint.Style.FILL
                badgePaint.color = 0xFFFFFF or ((0x70 * a / 255) shl 24)
                canvas.drawRoundRect(badgeBox.left + 3f, badgeBox.top + 2f, badgeBox.right - 3f, badgeBox.top + h * 0.45f, h / 4f, h / 4f, badgePaint)
            }
            AodBadges.label(b.count)?.let { label ->
                extras.textSize = BADGE_TEXT
                extras.textAlign = Paint.Align.CENTER
                val h = BADGE_PILL_H
                val w = maxOf(h, extras.measureText(label) + BADGE_PILL_PAD * 2f)
                // At the icon's bottom right, a little over its corner.
                val cx = half * 0.82f
                val cy = half * 0.82f
                badgeBox.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                badgePaint.style = Paint.Style.FILL
                badgePaint.color = (BADGE_PILL and 0x00FFFFFF) or ((BADGE_PILL ushr 24) * a / 255 shl 24)
                canvas.drawRoundRect(badgeBox, h / 2f, h / 2f, badgePaint)
                extras.color = (0xFFFFFF) or (a shl 24)
                val fm = extras.fontMetrics
                rolling(canvas, "aod-badge-n:$k", label, cx, cy - (fm.ascent + fm.descent) / 2f, badgeBox)
            }
            canvas.restore()
        }
        extras.textSize = size
        extras.textAlign = align
        extras.color = ink
    }

    // ---- live activities: the panel of them, in from the right (LiveActivities) -------------

    private var lives: List<LiveActivities.Live> = emptyList()
    private val side = SideSlide(Panel.WIDTH.toFloat())
    private val livePager = PanelPager(Panel.HEIGHT.toFloat(), PAGE_SETTLE_MS)
    private val liveGrounds = HashMap<String, android.graphics.Shader>()
    private val livePictures = object : LinkedHashMap<String, Pair<Long, android.graphics.Bitmap?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, android.graphics.Bitmap?>>): Boolean = size > 16
    }
    private val livePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liveBox = RectF()
    private var liveGesture = false
    private var liveAxis = 0
    private var liveDownX = 0f
    private var liveDownY = 0f

    /** A button pressed on a live activity's card: its notification's key, and which action. */
    var onLiveAction: ((key: String, action: Int) -> Unit)? = null
    /** The buttons of the card that is the page now, where they were last drawn, and whose they are. */
    private val liveButtons = ArrayList<Pair<RectF, Int>>()
    private var liveButtonsKey = ""
    /** The button last pressed, and when: it is lit for a moment. */
    private var livePressed = -1
    private var livePressedAt = 0L

    // An alarm's slider (LiveActivities.Live.slides): where its track was last drawn, how far
    // the knob is from the middle (-1 the left end, 1 the right), and what holds or returns it.
    private val liveSlideTrack = RectF()
    private val liveTrackBox = RectF()
    private val liveBox2 = RectF()
    private val liveMark = android.graphics.Path()
    private val hourglass = HourglassPainter()
    private var liveSlideKey = ""
    private var liveSlideSig = ""
    // The button beside the slider: whose it is, how far in it is (0 gone, 1 there) and from where
    // it is going, and what it last showed, to show as it leaves.
    private var liveSideKey = ""
    private var liveSideFrom = 0f
    private var liveSideTo = 0f
    private var liveSideAt = 0L
    private var liveSideKind = LiveActivities.SIDE_SPEAKER
    // How far the button beside the slider is lit (a call on its speaker), 0 to 1, easing both ways.
    private var liveOnKey = ""
    private var liveOnFrom = 0f
    private var liveOnTo = 0f
    private var liveOnAt = 0L
    private fun liveOnNow(nowMs: Long): Float {
        if (liveOnAt == 0L) return liveOnTo
        val t = (nowMs - liveOnAt) / LIVE_SIDE_MS
        if (t >= 1f) { liveOnAt = 0L; return liveOnTo }
        animating = true
        return liveOnFrom + (liveOnTo - liveOnFrom) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }
    private fun liveSideNow(nowMs: Long): Float {
        if (liveSideAt == 0L) return liveSideTo
        val t = (nowMs - liveSideAt) / LIVE_SIDE_MS
        if (t >= 1f) { liveSideAt = 0L; return liveSideTo }
        animating = true
        return liveSideFrom + (liveSideTo - liveSideFrom) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }
    /** When the card's slider last became another (uptime), 0 for not lately: [liveMorph] runs from it. */
    private var liveMorphAt = 0L
    /** How far the change is through, 0 to 1 eased; 1 with none going. */
    private fun liveMorph(nowMs: Long): Float {
        if (liveMorphAt == 0L) return 1f
        val t = (nowMs - liveMorphAt) / LIVE_MORPH_MS
        if (t >= 1f) { liveMorphAt = 0L; return 1f }
        animating = true
        return Tween.easeInOut(t.coerceIn(0f, 1f))
    }
    private var liveSlide = 0f
    private var liveSlideHeld = false
    private var liveSlideGrabX = 0f
    private var liveSlideGrabFrom = 0f
    private var liveSlideBackFrom = 0f
    private var liveSlideBackAt = 0L
    private var liveSlideSent = 0L
    /** Where the knob rests: the middle (0) with an action either side, the left end (-1) with one. */
    private var liveSlideRest = 0f

    // How far its knob has swollen, 0 to 1, easing both ways: the lock's own (lockPress).
    private var livePressFrom = 0f
    private var livePressTo = 0f
    private var livePressAt = 0L
    private fun livePress(nowMs: Long): Float {
        if (livePressAt == 0L) return livePressTo
        val t = (nowMs - livePressAt).toFloat() / LockSlider.PRESS_MS
        if (t >= 1f) return livePressTo
        animating = true
        return livePressFrom + (livePressTo - livePressFrom) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }

    private fun liveSlideThumbW() = (liveSlideTrack.height() - 2f * LockSlider.PAD) * LockSlider.THUMB_ASPECT
    private fun liveSlideTravel() = (liveSlideTrack.width() - 2f * LockSlider.PAD - liveSlideThumbW()) / 2f

    /** Where the knob is now: under the finger, at the end it was carried to, or on its way back to the middle. */
    private fun liveSlideNow(nowMs: Long): Float {
        if (liveSlideHeld || liveSlideSent > 0L) return liveSlide
        if (liveSlideBackAt <= 0L) return liveSlideRest
        val t = ((nowMs - liveSlideBackAt) / LIVE_SLIDE_BACK_MS).coerceIn(0f, 1f)
        if (t >= 1f) { liveSlideBackAt = 0L; return liveSlideRest }
        animating = true
        return liveSlideRest + (liveSlideBackFrom - liveSlideRest) * (1f - t) * (1f - t)
    }

    /** A finger down on the knob of the card's slider takes hold of it. */
    private fun liveSlideGrab(x: Float, y: Float, now: Long): Boolean {
        if (liveSlideTrack.isEmpty || liveSlideSent > 0L || side.settling || livePager.animating()) return false
        if (y < liveSlideTrack.top - LockSlider.GRAB_SLOP || y > liveSlideTrack.bottom + LockSlider.GRAB_SLOP) return false
        val at = liveSlideNow(now)
        val cx = liveSlideTrack.centerX() + at * liveSlideTravel()
        if (Math.abs(x - cx) > liveSlideThumbW() / 2f + LockSlider.GRAB_SLOP) return false
        liveSlide = at; liveSlideHeld = true; liveSlideGrabX = x; liveSlideGrabFrom = at; liveSlideBackAt = 0L
        return true
    }

    /** Let go: at an end, that end's action; anywhere else, back to the middle. */
    private fun liveSlideRelease(now: Long) {
        liveSlideHeld = false
        val live = lives.firstOrNull { it.key == liveSlideKey }
        val end = if (live != null && live.slides) LiveActivities.slideEnd(liveSlide, live.oneWay) else 0
        if (live != null && end != 0) {
            liveSlide = end.toFloat()
            liveSlideSent = now
            if (live.key == urgentKey) urgentActed = true
            onLiveAction?.invoke(live.key, if (end < 0) live.slideLeft else live.slideRight)
        } else {
            liveSlideBackFrom = liveSlide; liveSlideBackAt = now
        }
    }

    // ---- a picture shared to the back (SharedPhotos): its card is the picture -----------------
    /** Just shared: the back is to be lit and past its slider. */
    var onShowNow: (() -> Unit)? = null
    /** Its card closed here, and how it was left to be looked at: the list on disk keeps up. */
    var onPhotoClosed: ((key: String) -> Unit)? = null
    var onPhotoView: ((key: String, view: SharedPhotos.View) -> Unit)? = null
    /** How each picture is looked at, by its card's key. */
    private val photoViews = HashMap<String, SharedPhotos.View>()
    /** The card whose picture is free to be moved and zoomed (its lock open), or empty. */
    private var photoFree = ""
    /** The room the picture has: right of the cameras, the panel's whole height. */
    private val photoRoom = RectF()
    // The fingers on a free picture: the first's last place, and how far apart two were.
    private var photoLastX = 0f
    private var photoLastY = 0f
    private var photoSpan = 0f
    private var photoMoved = false

    fun photoView(key: String, view: SharedPhotos.View) { photoViews[key] = view; snap.view(key, view) }

    /** MAGIC SNAP: what is shared to the back, on a panel of its own above the clock page (SnapPanel). */
    private val snap: SnapPanel by lazy {
        SnapPanel(object : SnapPanel.Host {
            override fun picture(path: String) = pictureOf(path)
            override fun icon(pkg: String) = iconFor(pkg)
            override fun typed(size: Float) = this@RearDialView.typed(size)
            override val face: Paint get() = extras
            override fun ink(light: Float) = liveInk(light)
            override val glass: Boolean get() = config.theme.isGlass
            override fun pane(canvas: Canvas, rect: RectF, radius: Float, held: Boolean, source: android.graphics.RenderNode) =
                drawGlassPane(canvas, rect, radius, if (held) Glass.THUMB_TINT else Glass.TINT, source = source, held = held)
            override fun landing(canvas: Canvas) = shareLanding(canvas)
            override fun arrival(canvas: Canvas) = drawShareArrival(canvas)
            override fun redraw() = invalidate()
            override var textSize: Float
                get() = panelPrefs.getFloat(KEY_SNAP_TEXT, 0f)
                set(value) { panelPrefs.edit().putFloat(KEY_SNAP_TEXT, value).apply() }
            override fun closed(key: String) { onPhotoClosed?.invoke(key) }
            override fun viewed(key: String, view: SharedPhotos.View) { onPhotoView?.invoke(key, view) }
            override fun on() = snapOn()
            // INTO ALWAYS-ON AND OUT OF IT, PUT ASIDE AND BROUGHT BACK, as the live activities' panel
            // is (liveIn): eased with the page's own fade, and held in while the clock page is
            // still a page away, so it leaves as that page arrives and nothing jumps.
            override fun may(): Float {
                val may = ease("snap:may", if (snapOn()) 1f else 0f, AOD_FADE_MS.toFloat())
                if (may > 0.001f && may < 0.999f) animating = true
                val held = if (aod && pager.animating()) (clockPageAway / Panel.HEIGHT).coerceIn(0f, 1f) else 0f
                return maxOf(may, held)
            }
            override fun clock(): String {
                val twelve = config.twelveHour(android.text.format.DateFormat.is24HourFormat(context))
                return java.text.SimpleDateFormat(if (twelve) "h:mm" else "HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            }
        })
    }
    /** Two quick touches on a picture of Rear Moments: its to look closer with, not the back's sleep. */
    fun snapDoubleTap(x: Float, y: Float): Boolean = snap.doubleTap(x, y, SystemClock.uptimeMillis())
    private fun snapOn(): Boolean = !aod && !locked && !ambient && snap.hasItems

    private fun photoHere(): LiveActivities.Live? = lives.getOrNull(livePager.page)?.takeIf { it.photo.isNotEmpty() }

    /** The free picture under the fingers: one drags it, two pinch it. True while it has them. */
    private fun photoTouch(event: android.view.MotionEvent): Boolean {
        val live = photoHere()?.takeIf { it.key == photoFree } ?: return false
        val bmp = pictureOf(live.photo) ?: return false
        val a = photoRoom
        var v = SharedPhotos.held(photoViews[live.key] ?: SharedPhotos.View(), bmp.width, bmp.height, a.width(), a.height())
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { photoLastX = event.x; photoLastY = event.y; photoSpan = 0f; photoMoved = false }
            android.view.MotionEvent.ACTION_POINTER_DOWN, android.view.MotionEvent.ACTION_POINTER_UP -> {
                // Another finger down, or one up: measured afresh, so nothing jumps.
                photoSpan = 0f
                val keep = if (event.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
                photoLastX = event.getX(keep.coerceAtMost(event.pointerCount - 1)); photoLastY = event.getY(keep.coerceAtMost(event.pointerCount - 1))
                photoMoved = true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val mx = (event.getX(0) + event.getX(1)) / 2f; val my = (event.getY(0) + event.getY(1)) / 2f
                    val span = Math.hypot((event.getX(0) - event.getX(1)).toDouble(), (event.getY(0) - event.getY(1)).toDouble()).toFloat()
                    if (photoSpan > 0f && span > 0f) {
                        // About the point between the fingers: what is under them stays under them.
                        val px = v.cx * bmp.width + (mx - a.centerX()) / v.scale
                        val py = v.cy * bmp.height + (my - a.centerY()) / v.scale
                        val s = v.scale * span / photoSpan
                        val held = SharedPhotos.held(v.copy(scale = s), bmp.width, bmp.height, a.width(), a.height()).scale
                        v = SharedPhotos.View(held, (px - (mx - a.centerX()) / held) / bmp.width, (py - (my - a.centerY()) / held) / bmp.height)
                    }
                    photoSpan = span
                    photoLastX = event.getX(0); photoLastY = event.getY(0)
                    photoMoved = true
                } else {
                    val dx = event.x - photoLastX; val dy = event.y - photoLastY
                    if (Math.abs(event.x - liveDownX) + Math.abs(event.y - liveDownY) > DRAG_SLOP) photoMoved = true
                    v = v.copy(cx = v.cx - dx / v.scale / bmp.width, cy = v.cy - dy / v.scale / bmp.height)
                    photoLastX = event.x; photoLastY = event.y
                }
                photoViews[live.key] = SharedPhotos.held(v, bmp.width, bmp.height, a.width(), a.height())
                invalidate()
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                photoViews[live.key]?.let { onPhotoView?.invoke(live.key, it) }
                // A touch that went nowhere is a tap: on the lock or the cross, they answer.
                if (!photoMoved && event.actionMasked == android.view.MotionEvent.ACTION_UP) liveTap(event.x, event.y, SystemClock.uptimeMillis())
                liveGesture = false
                invalidate()
            }
        }
        return true
    }

    /** When something shared last arrived (uptime), 0 for not lately: [drawShareArrival] runs from it. */
    private var shareArriveAt = 0L
    private val shareBlur = android.graphics.BlurMaskFilter(18f, android.graphics.BlurMaskFilter.Blur.NORMAL)

    /**
     * SOMETHING SHARED ARRIVES AS IT DOES ON THE 18 PRO, IN OUR OWN COLOURS (the owner, 2026-11-19:
     * the movement of Xiaomi's, "our colors and styling"): a wash of the app's accent over the
     * whole back that clears to what was shared, and a lit edge round the screen that comes up and
     * goes. Over the cards, the panel's own space.
     */
    private val shareCamera = android.graphics.Camera()
    private val shareMatrix = android.graphics.Matrix()

    /**
     * WHAT WAS SHARED COMES OVER THE TOP EDGE, THE END OF THE TURN BEGUN ON THE FRONT (the owner,
     * 2026-11-19: "on the back it should continue that animation ... as if it's coming from the
     * front"). The front's card tips over the phone's top and leaves; here, a moment later, the
     * card comes down from the top still turning — edge-on, then flat — and settles as jelly, on
     * black. Sets the canvas for the cards and gives what to restore to; -1 for nothing to do,
     * -2 for "not here yet": the cards are not drawn.
     */
    private fun shareLanding(canvas: Canvas): Int {
        if (shareArriveAt == 0L) return -1
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val s = (frameNowMs - shareArriveAt - SHARE_DELAY_MS) / 1000f
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        livePaint.color = 0xFF000000.toInt()
        if (s < 0f) { canvas.drawRect(0f, 0f, w, h, livePaint); animating = true; return -2 }
        if (s > 1.05f) { shareTilt = 0f; return -1 }
        animating = true
        val spring = 1f - Math.exp(-6.5 * s).toFloat() * Math.cos(9.0 * s).toFloat()
        livePaint.alpha = (255 * (1f - ((s - 0.3f) / 0.5f).coerceIn(0f, 1f))).toInt()
        canvas.drawRect(0f, 0f, w, h, livePaint)
        livePaint.alpha = 255
        val saved = canvas.save()
        shareCamera.save()
        shareCamera.setLocation(0f, 0f, -18f)
        shareTilt = 105f * (1f - spring)
        shareCamera.rotateX(shareTilt)
        shareCamera.getMatrix(shareMatrix)
        shareCamera.restore()
        // Out of the glass, not down from the edge: from small and deep to its size, where it stands.
        val k = 0.94f + 0.06f * spring
        shareMatrix.preScale(k, k)
        shareMatrix.preTranslate(-w / 2f, -h / 2f)
        shareMatrix.postTranslate(w / 2f, h / 2f)
        canvas.concat(shareMatrix)
        return saved
    }

    private var shareTilt = 0f
    /** The next thing shared was shared on the back itself (RearActivity.EXTRA_LIVE_SHARE_DIRECT). */
    var shareDirect = false
    private var shareMetal: android.graphics.RuntimeShader? = null
    private var shareChrome: android.graphics.RuntimeShader? = null
    private var shareSheet: android.graphics.RuntimeShader? = null
    private var shareShadersFailed = false
    private val shareGlow = android.graphics.BlurMaskFilter(34f, android.graphics.BlurMaskFilter.Blur.NORMAL)

    /**
     * THE SAME SHOW AS ON THE FRONT, CARRIED ON HERE AND THEN LET GO (the owner, 2026-11-19): the
     * card that comes out of the glass wears the front card's rim of liquid metal with the beam
     * running round it — its back, while it is still seen from behind, the one sheet of metal —
     * and once it has settled, rim and beam fade away and leave what was shared. The shaders are
     * the front's own (ui.ShareFlyView).
     */
    private fun drawShareArrival(canvas: Canvas) {
        if (shareArriveAt == 0L) return
        val ms = frameNowMs - shareArriveAt - SHARE_DELAY_MS
        if (ms < 0) return
        val t = ms / SHARE_ARRIVE_MS
        if (t >= 1f) { shareArriveAt = 0L; return }
        animating = true
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val u = ((t - 0.6f) / 0.4f).coerceIn(0f, 1f)
        val strength = 1f - u * u * (3f - 2f * u)
        val secs = ms / 1000f
        if (!shareShadersFailed && shareMetal == null) {
            try {
                shareMetal = android.graphics.RuntimeShader(com.newrearui.launcher.ui.ShareFlyView.METAL)
                shareChrome = android.graphics.RuntimeShader(com.newrearui.launcher.ui.ShareFlyView.CHROME)
            } catch (e: IllegalArgumentException) { shareShadersFailed = true }
        }
        val rim = 26f
        livePaint.maskFilter = null
        // Seen from behind (the first of its turn): the one sheet of metal.
        if (shareTilt > 90f) {
            // The back's own liquid metal ground, as on the front card's back face.
            val sheet = shareSheet ?: runCatching {
                com.newrearui.launcher.ui.glass.LiquidMetal.create().also { it.setFloatUniform("resolution", w, h); shareSheet = it }
            }.getOrNull()
            if (sheet != null) {
                com.newrearui.launcher.ui.glass.LiquidMetal.look(sheet, com.newrearui.launcher.ui.ShareFlyView.SHEET_LOOK)
                sheet.setFloatUniform("time", secs * 10f + 27f)
                livePaint.style = Paint.Style.FILL
                livePaint.shader = sheet
                livePaint.alpha = 255
                canvas.drawRoundRect(0f, 0f, w, h, SHARE_CORNER, SHARE_CORNER, livePaint)
                livePaint.shader = null
                return
            }
        }
        val metal = shareMetal
        if (metal != null) {
            metal.setFloatUniform("size", w - rim, h - rim)
            metal.setFloatUniform("radius", SHARE_CORNER - rim / 2f)
            metal.setFloatUniform("rim", rim)
            metal.setFloatUniform("time", secs + 2f)
            metal.setFloatUniform("lit", 1f)
            metal.setFloatUniform("lensA", -1e5f, 0f)
            metal.setFloatUniform("lensB", -1e5f, 0f)
            metal.setFloatUniform("lensR", 1f)
            canvas.save()
            canvas.translate(rim / 2f, rim / 2f)
            livePaint.style = Paint.Style.FILL
            livePaint.shader = metal
            livePaint.alpha = (255 * strength).toInt()
            canvas.drawRect(-rim, -rim, w, h, livePaint)
            livePaint.shader = null
            canvas.restore()
        }
        // The beam, round the same rim, going on from where the front's left off.
        liveBox.set(rim / 2f, rim / 2f, w - rim / 2f, h - rim / 2f)
        val sweep = android.graphics.SweepGradient(w / 2f, h / 2f, com.newrearui.launcher.ui.ShareFlyView.BEAM, com.newrearui.launcher.ui.ShareFlyView.BEAM_AT)
        shareMatrix.setRotate(120f + secs * 430f, w / 2f, h / 2f)
        sweep.setLocalMatrix(shareMatrix)
        livePaint.shader = sweep
        livePaint.style = Paint.Style.STROKE
        livePaint.strokeCap = Paint.Cap.BUTT
        val corner = SHARE_CORNER - rim / 2f
        livePaint.maskFilter = shareGlow
        livePaint.strokeWidth = rim * 3.2f
        livePaint.alpha = (235 * strength).toInt()
        canvas.drawRoundRect(liveBox, corner, corner, livePaint)
        livePaint.maskFilter = shareBlur
        livePaint.strokeWidth = rim * 1.5f
        livePaint.alpha = (255 * strength).toInt()
        canvas.drawRoundRect(liveBox, corner, corner, livePaint)
        livePaint.maskFilter = null
        livePaint.strokeWidth = rim * 0.55f
        canvas.drawRoundRect(liveBox, corner, corner, livePaint)
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        livePaint.strokeCap = Paint.Cap.ROUND
        livePaint.alpha = 255
    }

    /** Words shared to the back: "Pinned" and its mark, then the words as large as they fit. */
    private fun drawPinnedCard(canvas: Canvas, live: LiveActivities.Live, top: Float, here: Boolean) {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val left = Panel.CUTOUT_RIGHT + LIVE_PAD
        val right = w - LIVE_PAD - 14f
        if (here) { liveButtons.clear(); liveButtonsKey = live.key; liveSlideTrack.setEmpty(); liveSlideKey = "" }
        livePaint.shader = null
        // OURS, NOT THE 18 PRO'S (the owner, 2026-11-19: its amber bookmark and "Pinned" were a copy):
        // the heading is the icon's own star, twice, and "Shared", in the ink the ground asks for —
        // the ground being the app's violet, as every card's is its app's colour.
        val my = LIVE_TOP + LIVE_ICON / 2f
        val ink = liveInkAt(left, right, h / 2f) or (0xFF shl 24)
        livePaint.style = Paint.Style.FILL
        livePaint.color = ink
        // ITS HEAD IS AN APP'S, AS EVERY LIVE CARD'S (the owner, 2026-11-19, in place of the stars):
        // the icon and name of the app the words were shared out of; this app's own when none is known.
        val iconOf = live.iconPkg.ifEmpty { live.pkg }
        iconFor(iconOf)?.let { icon ->
            icon.setBounds(left.toInt(), LIVE_TOP.toInt(), (left + LIVE_ICON).toInt(), (LIVE_TOP + LIVE_ICON).toInt())
            icon.alpha = 255
            icon.draw(canvas)
        }
        val nameLeft = left + LIVE_ICON + 16f
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(LIVE_NAME)
        extras.color = ink
        extras.alpha = 0xE6
        canvas.drawText(noticeClip(live.app.ifEmpty { "New Rear UI" }, extras, right - nameLeft - 210f), nameLeft, my + LIVE_NAME * 0.34f, extras)
        extras.alpha = 0xFF
        // The words: the largest size at which all of them stand in the room, down to a floor; past
        // that, as many lines as there is room for and the last cut short.
        val bodyTop = LIVE_TOP + LIVE_ICON + 22f
        val bodyBottom = h - 34f
        val room = right - left
        var size = PINNED_TEXT_MAX
        var lines: List<String>
        while (true) {
            extras.textSize = typed(size)
            val fit = ((bodyBottom - bodyTop) / (size * PINNED_LINE)).toInt().coerceAtLeast(1)
            lines = pinnedLines(live.text, room, if (size <= PINNED_TEXT_MIN) fit else 99)
            if (lines.size <= fit || size <= PINNED_TEXT_MIN) { lines = lines.take(fit); break }
            size = (size - 4f).coerceAtLeast(PINNED_TEXT_MIN)
        }
        val step = size * PINNED_LINE
        var y = bodyTop + ((bodyBottom - bodyTop - lines.size * step) / 2f).coerceAtLeast(0f)
        extras.textSize = typed(size)
        extras.color = ink
        for (line in lines) { y += step; canvas.drawText(line, left, y - step * 0.24f, extras) }
        // Its cross, as a picture's.
        val d = PHOTO_BUTTON
        liveBox.set(w - 30f - d, h - 26f - d, w - 30f, h - 26f)
        val pane = config.theme.isGlass && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList() &&
            drawGlassPane(canvas, liveBox, d / 2f, Glass.TINT, source = liveGroundNode)
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        if (!pane) {
            livePaint.color = 0x99000000.toInt()
            canvas.drawOval(liveBox, livePaint)
        }
        if (here) liveButtons.add(RectF(liveBox.left - 8f, liveBox.top - 8f, liveBox.right + 8f, liveBox.bottom + 8f) to PHOTO_CLOSE)
        livePaint.color = 0xFFFFFFFF.toInt()
        livePaint.style = Paint.Style.STROKE
        livePaint.strokeWidth = 4f
        livePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(liveBox.centerX() - 9f, liveBox.centerY() - 9f, liveBox.centerX() + 9f, liveBox.centerY() + 9f, livePaint)
        canvas.drawLine(liveBox.centerX() + 9f, liveBox.centerY() - 9f, liveBox.centerX() - 9f, liveBox.centerY() + 9f, livePaint)
        livePaint.style = Paint.Style.FILL
    }

    /** [text] in lines [room] wide in [extras] as it is set: its own line breaks kept, long lines broken at spaces; no more than [max], the last cut short. */
    private fun pinnedLines(text: String, room: Float, max: Int): List<String> {
        val out = ArrayList<String>()
        for (para in text.trim().split('\n')) {
            var rest = para.trim()
            if (rest.isEmpty()) continue
            while (rest.isNotEmpty()) {
                if (out.size == max - 1) { out += noticeClip(rest, extras, room); return out }
                val n = extras.breakText(rest, true, room, null)
                if (n >= rest.length) { out += rest; break }
                val cut = rest.lastIndexOf(' ', n).takeIf { it > n / 2 } ?: n
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            if (out.size >= max) return out
        }
        return out
    }

    /** A picture's card: the picture in its room, and over it a lock and a cross. */
    private fun drawPhotoCard(canvas: Canvas, live: LiveActivities.Live, here: Boolean) {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val a = photoRoom
        a.set(Panel.CUTOUT_RIGHT.toFloat(), 0f, w, h)
        if (here) { liveButtons.clear(); liveButtonsKey = live.key; liveSlideTrack.setEmpty(); liveSlideKey = "" }
        val bmp = pictureOf(live.photo)
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        // BLACK ALL THE WAY TO THE CAMERAS (the owner, 2026-11-19): the picture's bars and the room
        // beside the lenses are one black, not black bars by the panel's grey ground.
        livePaint.color = 0xFF000000.toInt()
        canvas.drawRect(0f, 0f, w, h, livePaint)
        fun picture(c: Canvas) {
            if (bmp == null) return
            val v = SharedPhotos.held(photoViews[live.key] ?: SharedPhotos.View(), bmp.width, bmp.height, a.width(), a.height())
            c.save()
            c.clipRect(a)
            // Black where the picture does not reach (the whole of it shown, it stands in the middle).
            livePaint.shader = null
            livePaint.style = Paint.Style.FILL
            livePaint.color = 0xFF000000.toInt()
            c.drawRect(a, livePaint)
            c.translate(a.centerX(), a.centerY())
            c.scale(v.scale, v.scale)
            c.translate(-v.cx * bmp.width, -v.cy * bmp.height)
            c.drawBitmap(bmp, 0f, 0f, livePhotoPaint)
            c.restore()
        }
        picture(canvas)
        // IN GLASS ITS BUTTONS ARE THE APP'S GLASS BUTTONS (the owner, 2026-11-19): panes that bend
        // what is behind them — which here is the picture, so the ground they bend has it on it.
        val glassy = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.LIVE_ACTIVITIES, config.glassOnSliders) && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList()
        val behind = if (glassy) litGround(canvas, liveGroundNode) { into -> picture(into) } else null
        // The lock at the bottom right, the cross beside it: on discs dark enough to stand on any
        // picture. Shut, the picture is as it is and the card turns and slides as any other; open,
        // one finger moves the picture and two zoom it, until it is shut again.
        // ITS BUTTONS COME AND GO AT A TOUCH OF THE PICTURE, fading, as a gallery's do.
        val chrome = if (here) photoChromeNow(frameNowMs) else if (photoChromeTo > 0.5f) 1f else 0f
        if (chrome <= 0.02f) return
        val chromeLayer = if (chrome < 0.99f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * chrome).toInt()) else -1
        val free = live.key == photoFree
        val d = PHOTO_BUTTON
        val by = h - 26f - d
        var paned = false
        fun disc(x: Float, id: Int, lit: Boolean): RectF {
            liveBox.set(x, by, x + d, by + d)
            paned = glassy && drawGlassPane(canvas, liveBox, d / 2f, if (lit) Glass.THUMB_TINT else Glass.TINT, source = behind ?: liveGroundNode, held = lit)
            livePaint.shader = null
            if (!paned) {
                livePaint.style = Paint.Style.FILL
                livePaint.color = if (lit) 0xF2FFFFFF.toInt() else 0x99000000.toInt()
                canvas.drawOval(liveBox, livePaint)
            }
            if (here) liveButtons.add(RectF(liveBox.left - 8f, liveBox.top - 8f, liveBox.right + 8f, liveBox.bottom + 8f) to id)
            return liveBox
        }
        val lock = disc(w - 30f - d, PHOTO_LOCK, free)
        // On glass its mark is white either way (the pane says whether it is held); flat, dark on the lit disc.
        val ink = if (free && !paned) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
        val cx = lock.centerX(); val cy = lock.centerY()
        livePaint.color = ink
        livePaint.style = Paint.Style.FILL
        liveBox2.set(cx - 11f, cy - 2f, cx + 11f, cy + 14f)
        canvas.drawRoundRect(liveBox2, 4f, 4f, livePaint)
        livePaint.style = Paint.Style.STROKE
        livePaint.strokeWidth = 3.5f
        livePaint.strokeCap = Paint.Cap.ROUND
        // The shackle: over both sides shut, lifted off one side open.
        liveBox2.set(cx - 7f, cy - 15f, cx + 7f, cy + 3f)
        if (free) { canvas.save(); canvas.rotate(-32f, cx - 7f, cy - 2f) }
        canvas.drawArc(liveBox2, 180f, 180f, false, livePaint)
        if (free) canvas.restore() else { canvas.drawLine(cx - 7f, cy - 6f, cx - 7f, cy - 2f, livePaint); canvas.drawLine(cx + 7f, cy - 6f, cx + 7f, cy - 2f, livePaint) }
        val close = disc(w - 30f - d - 14f - d, PHOTO_CLOSE, false)
        livePaint.color = 0xFFFFFFFF.toInt()
        livePaint.style = Paint.Style.STROKE
        livePaint.strokeWidth = 4f
        canvas.drawLine(close.centerX() - 9f, close.centerY() - 9f, close.centerX() + 9f, close.centerY() + 9f, livePaint)
        canvas.drawLine(close.centerX() + 9f, close.centerY() - 9f, close.centerX() - 9f, close.centerY() + 9f, livePaint)
        livePaint.style = Paint.Style.FILL
        if (chromeLayer != -1) canvas.restoreToCount(chromeLayer)
        // Not to be pressed while they are all but gone.
        if (here && chrome < 0.5f) liveButtons.clear()
    }

    /** A picture's buttons: shown (1) or put away (0), and the fade between. */
    private var photoChromeFrom = 1f
    private var photoChromeTo = 1f
    private var photoChromeAt = 0L
    private fun photoChromeNow(nowMs: Long): Float {
        if (photoChromeAt == 0L) return photoChromeTo
        val t = (nowMs - photoChromeAt) / PHOTO_CHROME_MS
        if (t >= 1f) { photoChromeAt = 0L; return photoChromeTo }
        animating = true
        return photoChromeFrom + (photoChromeTo - photoChromeFrom) * t.coerceIn(0f, 1f)
    }
    private fun photoChrome(show: Boolean, nowMs: Long) {
        val to = if (show) 1f else 0f
        if (to == photoChromeTo) return
        photoChromeFrom = photoChromeNow(nowMs); photoChromeTo = to; photoChromeAt = nowMs
        invalidate()
    }

    /** A tap on the live panel at rest: on a button, it is pressed. */
    private fun liveTap(x: Float, y: Float, now: Long): Boolean {
        if (side.settling || livePager.animating()) return false
        val hit = liveButtons.firstOrNull { it.first.contains(x, y) }
        if (hit == null) {
            // On a picture and not on a button: its buttons go, or come back.
            if (photoHere() == null) return false
            photoChrome(photoChromeTo < 0.5f, now)
            return true
        }
        // Not the same button again before the app has had time to answer the last press: pressed
        // over and over, a call's speaker button ran ahead of its own notification and stuck.
        if (hit.second == PHOTO_LOCK) {
            photoFree = if (photoFree == liveButtonsKey) "" else liveButtonsKey
            invalidate()
            return true
        }
        if (hit.second == PHOTO_CLOSE) {
            val key = liveButtonsKey
            if (photoFree == key) photoFree = ""
            photoViews.remove(key)
            onPhotoClosed?.invoke(key)
            removeLive(key)
            // Closed on purpose: no waiting to see whether it comes back (reapLeaving).
            liveWaiting[key]?.let { liveWaiting[key] = Leaving(0L, it.out, it.backKey) }
            return true
        }
        if (hit.second == livePressed && now - livePressedAt < LIVE_PRESS_AGAIN_MS) return true
        livePressed = hit.second; livePressedAt = now
        if (liveButtonsKey == urgentKey) urgentActed = true
        onLiveAction?.invoke(liveButtonsKey, hit.second)
        return true
    }

    /** The live activities are on: switched on, or shown made-up in the settings' preview ([demoLive]). */
    private val liveSwitched: Boolean get() = config.liveActivities || liveDemo
    private var liveDemo = false
    private var liveDemoLeaving = false
    private var liveDemoTurnAt = 0L

    /**
     * THE SETTINGS' PREVIEW ONLY: the live activities' panel in, with made-up cards on it — a
     * ride, a timer, a download — whatever the switch says, so what the switch is for is seen
     * beside it (the owner, 2026-11-16). Off: the panel out again, and the cards gone with it.
     */
    fun demoLive(on: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (on) {
            liveDemoLeaving = false
            if (liveDemo && side.heading) return
            liveDemo = true
            if (lives.none { it.key.startsWith(DEMO_LIVE) }) {
                // Apps that are not there, with icons drawn for them (DemoIcon).
                val ride = 0xFF2F6FEB.toInt(); val timer = 0xFFE8590C.toInt(); val files = 0xFF2F9E44.toInt()
                icons["${DEMO_LIVE}ride"] = DemoIcon(ride, DemoIcon.Kind.RIDE)
                icons["${DEMO_LIVE}timer"] = DemoIcon(timer, DemoIcon.Kind.TIMER)
                icons["${DEMO_LIVE}files"] = DemoIcon(files, DemoIcon.Kind.DOWNLOAD)
                lives = listOf(
                    LiveActivities.Live("${DEMO_LIVE}ride", "${DEMO_LIVE}ride", "Ride", "Pick up in 4 min", "B 123 ABC · White Toyota Corolla", progress = 0.35f, color = ride),
                    LiveActivities.Live("${DEMO_LIVE}timer", "${DEMO_LIVE}timer", "Timer", "Pasta", "Ends at 19:42", timerBase = System.currentTimeMillis() + 9 * 60_000L, countDown = true,
                        color = timer, actions = listOf("Pause", "Stop"), actionIds = listOf(0, 1), slideLeft = 0, slideRight = 1),
                    LiveActivities.Live("${DEMO_LIVE}download", "${DEMO_LIVE}files", "Files", "Downloading", "holiday-photos.zip", progress = 0.62f,
                        color = files, actions = listOf("Cancel"), actionIds = listOf(0), slideRight = 0),
                ) + lives
            }
            livePager.pages = lives.size
            livePager.jumpTo(0)
            liveDemoTurnAt = 0L
            side.show(true, now)
        } else if (liveDemo && !liveDemoLeaving) {
            liveDemoLeaving = true
            side.show(false, now)
        }
        invalidate()
    }

    /**
     * XIAOMI'S BACK, FROM ITS STRIP DOWN THE RIGHT EDGE, IS THE LIVE PANEL'S WAY IN AND OUT (the
     * owner, 2026-11-16: "I need to go a bit to the left in order to open that panel"). That
     * strip is Xiaomi's window, over ours: a finger landing on it never reaches this view, and
     * nothing of ours can switch it off (its own launcher, guide and games only). What does reach
     * us is the Back it sends at the lift — so a swipe in from the very edge brings the panel in,
     * and one more takes it out. False where the live panel may not come.
     */
    fun edgeBack(): Boolean {
        if (snap.open) { snap.close(SystemClock.uptimeMillis()); return true }
        if (!liveOn()) return false
        side.show(!side.heading, SystemClock.uptimeMillis())
        invalidate()
        return true
    }

    /** A live activity as its notification has it now: its card comes, or changes. */
    fun showLive(live: LiveActivities.Live) {
        if (live.key.isEmpty()) return
        // What is shared to the back is not a live activity: it goes to its own panel (SnapPanel).
        if (live.photo.isNotEmpty() || live.pinned) {
            val now = SystemClock.uptimeMillis()
            if (live.showNow) {
                // From the front, the card comes out after the front's has gone in; shared on the
                // back itself, there is no front card to wait for.
                shareArriveAt = now - if (shareDirect) SHARE_DELAY_MS else 0L
                onShowNow?.invoke()
                // Under it, the clock page: where it is put away to.
                if (!aod && pager.page != clockPage) pager.goTo(clockPage, now)
            }
            shareDirect = false
            snap.show(live, live.showNow, now)
            invalidate()
            return
        }
        // BACK WHILE IT WAS LEAVING: its notification was taken down and put up again as another
        // (an alarm snoozed: the clock's ringing one goes, "Snoozed until 21:36" comes under the
        // same key). The panel was already moving off it — it turns back, and the card is what it
        // has become, in place (the owner, 2026-11-16).
        val returning = liveLeaving.remove(live.key)
        // Back before the panel had moved: nothing to turn back from.
        val moved = returning && liveWaiting.remove(live.key) == null
        val came = live.urgent && lives.none { it.key == live.key && it.urgent }
        if (came && urgentKey.isEmpty()) {
            // What the panel was showing, to go back to when it is over with nobody answering.
            urgentKey = live.key
            urgentActed = false
            urgentSideIn = side.heading
            urgentPageKey = lives.getOrNull(livePager.page)?.key.orEmpty()
        }
        lives = LiveActivities.with(lives, live)
        if (came && urgentKey == live.key) {
            onUrgent?.invoke(live.wasDark)
            toUrgent()
        }
        if ((live.photo.isNotEmpty() || live.pinned) && live.showNow && config.liveActivities) {
            // From the front, the card comes out after the front's has gone in; shared on the back
            // itself, there is no front card to wait for.
            shareArriveAt = SystemClock.uptimeMillis() - if (shareDirect) SHARE_DELAY_MS else 0L
            shareDirect = false
            photoChromeFrom = 1f; photoChromeTo = 1f; photoChromeAt = 0L
            onShowNow?.invoke()
            val now = SystemClock.uptimeMillis()
            livePager.pages = lives.size
            lives.indexOfFirst { it.key == live.key }.takeIf { it >= 0 }?.let { livePager.goTo(it, now) }
            if (!side.heading) side.show(true, now)
        }
        if (moved && liveOn()) {
            val now = SystemClock.uptimeMillis()
            livePager.pages = lives.size
            lives.indexOfFirst { it.key == live.key }.takeIf { it >= 0 }?.let { livePager.goTo(it, now) }
            if (!side.heading) side.show(true, now)
        }
        invalidate()
    }

    // An alarm ringing or a call coming in has the back (LiveActivities.Live.urgent): whose it
    // is, whether its slider or a button was used here, and what the panel showed before.
    private var urgentKey = ""
    private var urgentActed = false
    private var urgentSideIn = false
    private var urgentPageKey = ""
    /** One has come: the back is to be lit and past its slider. Whether it was dark. */
    var onUrgent: ((wasDark: Boolean) -> Unit)? = null
    /** It is over. [answered]: by its slider or a button here; else it ran out, or was answered elsewhere. */
    var onUrgentGone: ((answered: Boolean) -> Unit)? = null
    val urgentShowing: Boolean get() = urgentKey.isNotEmpty() || widgetsRenderer.isAnyRinging(config)

    /** The live activities' panel in, on the card of the alarm or call that has the back. */
    private fun toUrgent() {
        val i = lives.indexOfFirst { it.key == urgentKey }
        if (i < 0 || !liveSwitched) return
        val now = SystemClock.uptimeMillis()
        // MAGIC SNAP IS OVER THE LIVE PANEL, and takes its touches: left down, a call rang under a
        // shared picture with nothing to answer it by (the owner, 2026-11-22). It is put away.
        if (snap.open) snap.close(now)
        livePager.pages = lives.size
        livePager.goTo(i, now)
        if (!side.heading) side.show(true, now)
    }

    /** Its notification has gone: so has its card. */
    fun removeLive(key: String) {
        if (snap.has(key)) { snap.remove(key); return }
        val i = lives.indexOfFirst { it.key == key }
        if (i < 0 || key in liveLeaving) return
        val now = SystemClock.uptimeMillis()
        val urgent = key == urgentKey
        val asWas = urgent && !urgentActed
        if (urgent) urgentKey = ""
        // IT GOES NICELY (the owner, 2026-11-16), where its card is the one being looked at: to
        // the card after it, or before; with no other, the panel slides back out to the page it
        // was pulled in over — and only then is the card taken away. An alarm or call that
        // nobody answered here goes back to what the panel showed before it.
        val shown = liveOn() && side.heading && livePager.page == i
        if (!shown) {
            dropLive(key)
        } else {
            // NOT YET. The clock takes an alarm's notification down and puts "Snoozed until" up in
            // its place a moment later, and the panel had set off for the page behind and come
            // back — half a second of the clock page in the middle of a snooze (the owner,
            // 2026-11-16). It waits [LIVE_LEAVE_WAIT_MS] to see whether the card comes back
            // (showLive), and only then goes (reapLeaving).
            liveLeaving.add(key)
            liveWaiting[key] = Leaving(now, asWas && !urgentSideIn, if (asWas) urgentPageKey else "")
        }
        if (urgent) onUrgentGone?.invoke(urgentActed)
        invalidate()
    }

    /** The cards whose notifications have gone, still drawn while the panel moves off them. */
    private val liveLeaving = HashSet<String>()
    /** Those of them still standing where they were, to see whether they come back: since when, and where the panel goes when they have not. */
    private class Leaving(val at: Long, val out: Boolean, val backKey: String)
    private val liveWaiting = HashMap<String, Leaving>()

    /** The wait is over for [key]'s card: the panel moves off it. */
    private fun leaveLive(key: String, how: Leaving, now: Long) {
        val i = lives.indexOfFirst { it.key == key }
        if (i < 0) return
        val back = if (how.backKey.isNotEmpty()) lives.indexOfFirst { it.key == how.backKey && it.key != key } else -1
        val others = lives.count { it.key !in liveLeaving }
        when {
            how.out || others == 0 -> side.show(false, now)
            back >= 0 -> livePager.goTo(back, now)
            i + 1 < lives.size -> livePager.goTo(i + 1, now)
            else -> livePager.goTo(i - 1, now)
        }
    }

    /** [key]'s card out of the list, the page that is showing left the one it is. */
    private fun dropLive(key: String) {
        liveLeaving.remove(key)
        liveWaiting.remove(key)
        val i = lives.indexOfFirst { it.key == key }
        if (i < 0) return
        val page = livePager.page
        lives = lives.filterNot { it.key == key }
        livePager.pages = maxOf(1, lives.size)
        if (i < page) livePager.jumpTo(page - 1)
    }

    /** The cards that were leaving and have been left: the panel out, or at rest on another. */
    private fun reapLeaving() {
        if (liveLeaving.isEmpty()) return
        val out = !liveOn() || (!side.heading && !side.settling && !side.dragging)
        for (key in liveLeaving.toList()) {
            val i = lives.indexOfFirst { it.key == key }
            val waiting = liveWaiting[key]
            if (waiting != null && i >= 0 && !out) {
                // Still to see whether it comes back; then on its way.
                if (frameNowMs - waiting.at < LIVE_LEAVE_WAIT_MS) continue
                liveWaiting.remove(key)
                leaveLive(key, waiting, frameNowMs)
                continue
            }
            if (i < 0 || out || (!livePager.animating() && livePager.page != i)) dropLive(key)
        }
        animating = true
    }

    /** Whether the live activities' panel may be brought in: switched on, the page awake and whole. */
    /** The live activities' panel is the one showing: in, or most of the way, with something on it. */
    val liveShowing: Boolean
        get() = liveOn() && lives.isNotEmpty() && side.position(SystemClock.uptimeMillis()) > 0.5f

    private fun liveOn(): Boolean = liveSwitched && !aod && !locked && !ambient

    /**
     * A finger on the live activities' panel while it is in: across takes it out again, up and
     * down turns its pages. False when it is not in, and the page under it has the finger.
     */
    private fun liveTouch(event: android.view.MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        if (liveGesture && liveAxis == 4 && event.actionMasked != android.view.MotionEvent.ACTION_DOWN) return photoTouch(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                liveGesture = liveOn() && side.position(now) > 0.5f && !side.dragging
                if (!liveGesture) return false
                liveAxis = 0
                liveDownX = event.x; liveDownY = event.y
                // A picture whose lock is open has them, and the panel neither turns nor slides.
                if (photoFree.isNotEmpty() && photoHere()?.key != photoFree) photoFree = ""
                if (photoFree.isNotEmpty() && !side.settling && !livePager.animating()) { liveAxis = 4; return photoTouch(event) }
                if (liveSlideGrab(event.x, event.y, now)) { liveAxis = 3; invalidate(); return true }
                livePager.onDown(event.y, now)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!liveGesture) return false
                if (liveAxis == 3) {
                    val t = liveSlideTravel()
                    if (t > 0f) liveSlide = (liveSlideGrabFrom + (event.x - liveSlideGrabX) / t).coerceIn(-1f, 1f)
                    invalidate()
                    return true
                }
                val dx = Math.abs(event.x - liveDownX)
                val dy = Math.abs(event.y - liveDownY)
                if (liveAxis == 0 && maxOf(dx, dy) >= DRAG_SLOP) {
                    liveAxis = if (dx > dy) 1 else 2
                    if (liveAxis == 1) side.grab(liveDownX, now)
                }
                if (liveAxis == 1) side.drag(event.x, now)
                else if (liveAxis == 2 && livePager.enabled()) livePager.onMove(event.y, now)
                invalidate()
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (!liveGesture) return false
                if (liveAxis == 3) { liveSlideRelease(now); liveGesture = false; invalidate(); return true }
                if (liveAxis == 1) side.release(event.x, now)
                livePager.onUp(now)
                if (liveAxis == 0 && event.actionMasked == android.view.MotionEvent.ACTION_UP) liveTap(event.x, event.y, now)
                liveGesture = false
                invalidate()
                return true
            }
        }
        return liveGesture
    }

    /**
     * The live activities' panel, as far in from the right as it is: one card a page, up and
     * down. With something live and the panel out, a small bar at the right edge says so.
     */
    private enum class LivePart { ALL, GROUND, CARDS }

    /**
     * The colour the panel's ground is made of now: the card's app's, run to the next one's as the
     * cards turn — and with nothing live, none: the same flowing ground in white, grey and black
     * (the owner, 2026-11-12: not a black panel).
     */
    private fun liveGroundNow(off: Float, h: Float): Int {
        if (lives.isEmpty()) return LIVE_GROUND_PLAIN
        val at = (off / h).coerceIn(0f, (lives.size - 1).toFloat())
        val first = at.toInt().coerceIn(0, lives.size - 1)
        val next = (first + 1).coerceAtMost(lives.size - 1)
        return blended(liveColour(lives[first]), liveColour(lives[next]), at - first)
    }

    private fun drawLivePanel(canvas: Canvas, part: LivePart = LivePart.ALL) {
        if (!liveSwitched) return
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        side.at(frameNowMs)
        livePager.advance(frameNowMs)
        reapLeaving()
        // The preview's made-up cards turn by themselves, one every [DEMO_LIVE_TURN_MS], round
        // and round (the owner, 2026-11-16).
        if (liveDemo && !liveDemoLeaving && lives.size > 1) {
            animating = true
            if (liveDemoTurnAt == 0L) liveDemoTurnAt = frameNowMs
            if (frameNowMs - liveDemoTurnAt >= DEMO_LIVE_TURN_MS && !livePager.animating() && !side.settling) {
                liveDemoTurnAt = frameNowMs
                livePager.goTo((livePager.page + 1) % lives.size, frameNowMs, if (livePager.page == lives.size - 1) PAGE_SETTLE_MS * 1.4f else 0f)
            }
        }
        // The preview's made-up cards, once the panel has slid out with them on it.
        if (liveDemoLeaving && !side.heading && !side.settling) {
            liveDemoLeaving = false
            liveDemo = false
            lives = lives.filterNot { it.key.startsWith(DEMO_LIVE) }
        }
        val p = liveIn()
        if (side.settling || side.dragging) animating = true
        if (part == LivePart.GROUND) {
            // Over the whole panel where it is, as much of it as the panel is in.
            if (p <= 0.001f) return
            val layer = canvas.saveLayerAlpha(0f, 0f, w, h, (255 * p).toInt().coerceIn(0, 255))
            livePaint.shader = null
            livePaint.style = Paint.Style.FILL
            livePaint.color = 0xFF000000.toInt()
            canvas.drawRect(0f, 0f, w, h, livePaint)
            run {
                val colour = liveGroundNow(livePager.advance(frameNowMs), h)
                val seconds = (frameNowMs % 3_600_000L) / 1000f
                val ground = LiveGround.frame(w, h, colour, seconds, LIVE_GROUND_SEED)
                if (ground != null) canvas.drawRect(0f, 0f, w, h, ground)
                else { livePaint.color = scaled(colour, 0.22f); canvas.drawRect(0f, 0f, w, h, livePaint) }
            }
            canvas.restoreToCount(layer)
            return
        }
        val bare = part == LivePart.CARDS
        if (p <= 0.001f) {
            // Something is live: a bar at the right edge, where the swipe starts.
            if (lives.isNotEmpty() && liveOn()) {
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                livePaint.color = (accentOf(lives.first().pkg) and 0x00FFFFFF) or (0xCC shl 24)
                canvas.drawRoundRect(w - LIVE_MARK_W - 4f, h / 2f - LIVE_MARK_H / 2f, w - 4f, h / 2f + LIVE_MARK_H / 2f, LIVE_MARK_W / 2f, LIVE_MARK_W / 2f, livePaint)
            }
            return
        }
        livePager.pages = maxOf(1, lives.size)
        val off = livePager.advance(frameNowMs)
        if (livePager.animating()) animating = true
        // WHAT IS GLASS ON THE CARDS BENDS THE CARDS TOO, not only the ground (the owner,
        // 2026-11-12: "i can't see the text behind, thru these glass arrows"). So the cards are
        // drawn into a picture of their own, the arrows held back; that picture on the ground is
        // what the arrows bend, drawn after it and over it.
        if (bare && config.theme.isGlass && canvas is android.graphics.RecordingCanvas) {
            pendingArrows.clear()
            liveCardsNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val cards = liveCardsNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            arrowDefer = true
            try { drawLiveCards(cards, p, off, bare) } finally { arrowDefer = false; liveCardsNode.endRecording() }
            liveBackNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val back = liveBackNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            try {
                if (liveGroundNode.hasDisplayList()) back.drawRenderNode(liveGroundNode)
                back.drawRenderNode(liveCardsNode)
            } finally {
                liveBackNode.endRecording()
            }
            canvas.drawRenderNode(liveCardsNode)
            for (a in pendingArrows) {
                canvas.save()
                canvas.concat(a.matrix)
                drawLiveArrow(canvas, a.key, a.picture, a.box, a.ink, liveBackNode)
                canvas.restore()
            }
            pendingArrows.clear()
        } else {
            drawLiveCards(canvas, p, off, bare)
        }
    }

    private class PendingArrow(
        val matrix: android.graphics.Matrix, val box: android.graphics.RectF,
        val key: String, val picture: android.graphics.Bitmap, val ink: Int,
    )
    private val pendingArrows = ArrayList<PendingArrow>(2)
    private var arrowDefer = false
    private val liveCardsNode = android.graphics.RenderNode("live-cards")
    private val liveBackNode = android.graphics.RenderNode("live-ground-and-cards")

    /** The live panel's cards, as far in as [p], turned to [off]: with their ground under them unless [bare]. */
    private fun drawLiveCards(canvas: Canvas, p: Float, off: Float, bare: Boolean) {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        canvas.save()
        canvas.translate((1f - p) * w, 0f)
        canvas.clipRect(0f, 0f, w, h)
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        livePaint.color = 0xFF000000.toInt()
        if (!bare) canvas.drawRect(0f, 0f, w, h, livePaint)
        val keepSize = extras.textSize; val keepAlign = extras.textAlign; val keepColor = extras.color
        run {
            // ONE GROUND FOR THE PANEL, NOT ONE A CARD (the owner, 2026-11-11): from one card to the
            // next the ground stays where it is and its colour runs from the one app's to the
            // other's; only what the cards say slides. With nothing live it is the same ground
            // with no colour in it (liveGroundNow).
            val colour = liveGroundNow(off, h)
            liveGroundColour = colour
            liveGroundSeconds = (frameNowMs % 3_600_000L) / 1000f
            val ground = LiveGround.frame(w, h, colour, liveGroundSeconds, LIVE_GROUND_SEED)
            ground?.let { liveProbe.ask(it, frameNowMs) }
            // The ground by itself, for what is glass on the cards to bend (drawLiveArrow).
            if (config.theme.isGlass && canvas is android.graphics.RecordingCanvas) {
                liveGroundNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val g = liveGroundNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    if (ground != null) g.drawRect(0f, 0f, w, h, ground) else g.drawColor(scaled(colour, 0.22f))
                } finally {
                    liveGroundNode.endRecording()
                }
            }
            if (ground != null) {
                if (!bare) canvas.drawRect(0f, 0f, w, h, ground)
                animating = true
            } else if (!bare) {
                livePaint.color = scaled(colour, 0.22f)
                canvas.drawRect(0f, 0f, w, h, livePaint)
            }
            if (lives.isEmpty()) {
                val cx = (Panel.CUTOUT_RIGHT + w) / 2f
                extras.textSize = typed(24f)
                extras.textAlign = Paint.Align.CENTER
                extras.color = liveInkAt(cx - 130f, cx + 130f, h / 2f) or (0xFF shl 24)
                extras.alpha = 0xB0
                canvas.drawText("No live activities", cx, h / 2f + 8f, extras)
                extras.alpha = 0xFF
            }
            // (What is shared arrives on its own panel now: SnapPanel.)
            val landing = -1
            if (landing != -2) {
                for ((i, live) in lives.withIndex()) {
                    val top = i * h - off
                    if (top <= -h || top >= h) continue
                    canvas.save()
                    canvas.translate(0f, top)
                    drawLiveCard(canvas, live, top, here = i == livePager.page)
                    canvas.restore()
                }
            }

            // Which page of how many, down the right edge.
            if (lives.size > 1) {
                val at = off / h
                for (i in lives.indices) {
                    val near = (1f - Math.abs(i - at)).coerceIn(0f, 1f)
                    livePaint.color = liveInkAt(w - 30f, w - 6f, h / 2f) or ((70 + (185 * near).toInt()) shl 24)
                    canvas.drawCircle(w - 18f, h / 2f + (i - (lives.size - 1) / 2f) * 16f, 3.5f, livePaint)
                }
            }
        }
        extras.textSize = keepSize; extras.textAlign = keepAlign; extras.color = keepColor
        canvas.restore()
    }

    /**
     * One live activity's card, a page of the panel, at the canvas's origin.
     *
     * THREE BANDS. Across the top, who it is: the app's icon and name, and the time.
     * In the middle, what it says, large: the title on up to two lines and a line or two under
     * it, the block standing in the middle of the room it has. Along the bottom, how far along:
     * a timer's figures, a progress with a bead at its head, and the notification's own
     * picture (a turn's arrow) at the right — big, in the middle, when there is no progress to
     * stand beside. The ground under it is the panel's (drawLivePanel), not the card's.
     */
    private fun drawLiveCard(canvas: Canvas, live: LiveActivities.Live, top: Float, here: Boolean = false) {
        if (live.photo.isNotEmpty()) { drawPhotoCard(canvas, live, here); return }
        if (live.pinned) { drawPinnedCard(canvas, live, top, here); return }
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val accent = liveColour(live)
        // WHAT IS WRITTEN AND DRAWN ON IT GOES BY HOW LIGHT THE GROUND IS (the owner, 2026-11-11):
        // white on a dark ground, black on a light one, crossing over between.
        // EACH PIECE BY THE GROUND IT STANDS ON, not one ink for the card (the owner, 2026-11-11):
        // the ground is lighter in some places than others and moves, so the name, the title,
        // the lines under it and the bottom band each ask how light it is under them. [ink] is
        // the piece's being drawn now.
        var ink = 0xFFFFFF
        fun inked(alpha: Int) = ink or (alpha shl 24)
        fun inkFor(l: Float, r: Float, y: Float) { ink = liveInkAt(l, r, y + top) }
        livePaint.shader = null
        livePaint.style = Paint.Style.FILL
        val left = Panel.CUTOUT_RIGHT + LIVE_PAD
        val right = w - LIVE_PAD - 14f

        // ---- who: the app, the time ----
        val iconOf = live.iconPkg.ifEmpty { live.pkg }
        iconFor(iconOf)?.let { icon ->
            icon.setBounds(left.toInt(), LIVE_TOP.toInt(), (left + LIVE_ICON).toInt(), (LIVE_TOP + LIVE_ICON).toInt())
            icon.alpha = 255
            icon.draw(canvas)
        }
        val nameLeft = left + LIVE_ICON + 16f
        extras.textAlign = Paint.Align.LEFT
        // As tall as the icon it stands beside (the owner, 2026-11-11: it was small).
        extras.textSize = typed(LIVE_NAME)
        inkFor(nameLeft, nameLeft + 260f, LIVE_TOP + LIVE_ICON / 2f)
        extras.color = inked(0xE6)
        // Beside the icon, level with its middle. No "LIVE" mark here (the owner, 2026-11-11): the
        // card being on this panel says it.
        canvas.drawText(noticeClip(live.app, extras, right - nameLeft - 210f), nameLeft, LIVE_TOP + LIVE_ICON / 2f + LIVE_NAME * 0.34f, extras)

        // ---- how far along: what the bottom band holds ----
        val hasBar = live.progress >= 0f || live.indeterminate
        val timer = if (live.timerBase > 0L) LiveActivities.timer(live.timerBase, live.countDown, System.currentTimeMillis()) else null
        if (timer != null) animating = true
        // A PHOTOGRAPH IS NOT AN ARROW (the owner, 2026-11-12, of Bolt's car): it stands on the
        // progress bar at the right, whole, at about its own size — tried first behind everything
        // and partly off the card, then moved up here. A picture in one flat white (a turn's
        // arrow) keeps its place among the words, as before.
        val shot = pictureOf(live.picture)
        val photo = shot != null && !liveIsMono(shot)
        val photoH = if (shot != null && photo) shot.height.toFloat().coerceIn(h * LIVE_PHOTO_MIN, h * LIVE_PHOTO_MAX) else 0f
        val photoW = if (shot != null && photo) photoH * shot.width / shot.height else 0f
        val picture = if (photo) null else shot
        // ITS BUTTONS ALONG THE VERY BOTTOM, and everything else that much higher.
        val over = live.slides && live.topActions.isNotEmpty()
        val lift = (if (live.slides) LIVE_SLIDE_H + LIVE_ACTION_GAP else if (live.actions.isEmpty()) 0f else LIVE_ACTION_H + LIVE_ACTION_GAP) +
            if (over) LIVE_TOP_H + LIVE_ACTION_GAP else 0f
        val barY = h - LIVE_BAR_BOTTOM - lift
        if (here) {
            liveButtons.clear(); liveButtonsKey = live.key
            // Another card's slider, or this one's become another (a call answered: two ends, then one).
            val sig = if (live.slides) "${live.key}|${live.slideLeft}|${live.slideRight}" else ""
            val rest = if (live.oneWay) -1f else 0f
            if (sig != liveSlideSig) {
                if (live.slides && live.key == liveSlideKey && sig.isNotEmpty() && liveSlideSig.startsWith(live.key + "|")) {
                    // THE SAME CARD'S SLIDER BECOME ANOTHER, SMOOTHLY (the owner, 2026-11-16, of a
                    // call answered): the knob goes from where it was carried to where the new
                    // one's rests, the new words come up, and the button beside it comes in.
                    liveSlideBackFrom = liveSlideNow(frameNowMs)
                    liveSlideBackAt = frameNowMs
                    liveMorphAt = frameNowMs
                } else { liveSlide = 0f; liveSlideBackAt = 0L; liveMorphAt = 0L }
                liveSlideHeld = false; liveSlideSent = 0L; liveSlideSig = sig
            }
            liveSlideRest = rest
            liveSlideKey = if (live.slides) live.key else ""
            if (!live.slides) liveSlideTrack.setEmpty()
        }
        if (over) {
            // PLAIN BUTTONS OVER THE SLIDER, small, from the left: a call's "Dismiss".
            val bottom = h - LIVE_ACTION_BOTTOM - LIVE_SLIDE_H - LIVE_ACTION_GAP
            extras.textSize = typed(LIVE_TOP_TEXT)
            extras.textAlign = Paint.Align.CENTER
            var x = left
            for ((i, name) in live.topActions.withIndex()) {
                val wide = (extras.measureText(name) + 44f).coerceAtMost((right - left) / 2f)
                liveBox.set(x, bottom - LIVE_TOP_H, x + wide, bottom)
                inkFor(liveBox.left, liveBox.right, liveBox.centerY())
                val id = live.topActionIds.getOrElse(i) { -1 }
                val lit = here && id == livePressed && frameNowMs - livePressedAt < LIVE_ACTION_LIT_MS
                if (lit) animating = true
                val pane = config.theme.isGlass && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList() &&
                    drawGlassPane(canvas, liveBox, LIVE_TOP_H / 2f, reactive(Glass.TINT, liveBox), source = liveGroundNode, held = lit)
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                if (!pane) {
                    livePaint.color = inked(if (lit) 0x66 else 0x26)
                    canvas.drawRoundRect(liveBox, LIVE_TOP_H / 2f, LIVE_TOP_H / 2f, livePaint)
                }
                extras.color = inked(0xF2)
                canvas.drawText(noticeClip(name, extras, wide - 28f), liveBox.centerX(), liveBox.centerY() + LIVE_TOP_TEXT * 0.34f, extras)
                // Not "id >= 0": the call's Silence is a button of ours, numbered below 0 (LiveActivities.SILENCE).
                if (here && id != -1) liveButtons.add(RectF(liveBox) to id)
                x += wide + LIVE_ACTION_GAP
            }
            extras.textAlign = Paint.Align.LEFT
        }
        if (live.slides) {
            // ITS SLIDER: the lock's own. Two actions: the knob in the middle and an end either
            // side, what each does written at it, going out as the knob comes over it. One: the
            // knob at the left and what it does written along the track, as the lock's is.
            val bottom = h - LIVE_ACTION_BOTTOM
            // A BUTTON BESIDE IT, at the far right: a round one, an icon and no word (a call's
            // speaker). Lit while what it switches is on.
            val morph = if (here) liveMorph(frameNowMs) else 1f
            // IT COMES AND GOES SLIDING (the owner, 2026-11-16): gone, it slides off to the right and
            // fades while the slider lengthens over the room it leaves; come, the other way.
            val sideWant = if (live.sideAction != -1) 1f else 0f
            if (here) {
                if (liveSideKey != live.key) { liveSideKey = live.key; liveSideFrom = sideWant; liveSideTo = sideWant; liveSideAt = 0L }
                else if (sideWant != liveSideTo) { liveSideFrom = liveSideNow(frameNowMs); liveSideTo = sideWant; liveSideAt = frameNowMs }
                if (live.sideAction != -1) liveSideKind = live.sideKind
            }
            val sideT = if (here) liveSideNow(frameNowMs) else sideWant
            val sideW = (LIVE_SLIDE_H + LIVE_ACTION_GAP) * sideT
            if (sideT > 0.02f) {
                val away = (1f - sideT) * (LIVE_SLIDE_H + LIVE_ACTION_GAP)
                liveBox.set(right - LIVE_SLIDE_H + away, bottom - LIVE_SLIDE_H, right + away, bottom)
                inkFor(liveBox.left, liveBox.right, liveBox.centerY())
                // ON AND OFF UNLIKE EACH OTHER (the owner, 2026-11-16: "too similar"). On: a full
                // disc of the ink, the speaker dark on it with its waves. Off: the track's own
                // quiet ground, the speaker faint, no waves, and a stroke across it.
                val cross = (if (live.sideAction != -1) live.sideKind else liveSideKind) == LiveActivities.SIDE_CLOSE
                val on = live.sideOn && !cross && live.sideAction != -1
                // What it shows fades with its coming and going, and with the slider's own change.
                @Suppress("NAME_SHADOWING") val morph = morph * sideT
                val pressed = here && live.sideAction == livePressed && frameNowMs - livePressedAt < LIVE_ACTION_LIT_MS
                if (pressed) animating = true
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                // ON AND OFF RUN INTO EACH OTHER (the owner, 2026-11-16: not "instant full white and
                // icon change"): the bright disc comes up over the quiet ground and goes down again,
                // the handset fading out as the speaker fades in, and back.
                if (here) {
                    val want = if (on) 1f else 0f
                    if (liveOnKey != live.key) { liveOnKey = live.key; liveOnFrom = want; liveOnTo = want; liveOnAt = 0L }
                    else if (want != liveOnTo) { liveOnFrom = liveOnNow(frameNowMs); liveOnTo = want; liveOnAt = frameNowMs }
                }
                val lit = if (here) liveOnNow(frameNowMs) else if (on) 1f else 0f
                // The quiet ground under it, always: glass where there is glass (with saveLayerAlpha while sliding).
                val sideLayer = if (sideT < 0.999f && lit < 0.999f && config.theme.isGlass) {
                    canvas.saveLayerAlpha(liveBox.left - 8f, liveBox.top - 8f, liveBox.right + 8f, liveBox.bottom + 8f, (sideT * 255f).toInt().coerceIn(0, 255))
                } else -1
                val pane = try {
                    lit < 0.999f && config.theme.isGlass && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList() &&
                        drawGlassPane(canvas, liveBox, liveBox.height() / 2f, reactive(Glass.TINT, liveBox), source = liveGroundNode, held = pressed)
                } finally {
                    if (sideLayer >= 0) canvas.restoreToCount(sideLayer)
                }
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                if (!pane && lit < 0.999f) {
                    livePaint.color = inked(((if (pressed) 0x55 else 0x26) * sideT).toInt())
                    canvas.drawRoundRect(liveBox, liveBox.height() / 2f, liveBox.height() / 2f, livePaint)
                }
                if (lit > 0.001f) {
                    livePaint.color = inked((0xF2 * morph * lit).toInt())
                    canvas.drawRoundRect(liveBox, liveBox.height() / 2f, liveBox.height() / 2f, livePaint)
                }
                val light = inked(0xFF) and 0xFFFFFF
                val dark = if (ink == 0xFFFFFF) 0x101010 else 0xF4F4F4
                val mx = liveBox.centerX() - 5f; val my = liveBox.centerY()
                if (cross) {
                    // A cross and nothing else.
                    livePaint.color = light or ((0xF2 * morph).toInt() shl 24)
                    livePaint.style = Paint.Style.STROKE
                    livePaint.strokeWidth = 4.5f
                    livePaint.strokeCap = Paint.Cap.ROUND
                    val cx0 = liveBox.centerX()
                    canvas.drawLine(cx0 - 11f, my - 11f, cx0 + 11f, my + 11f, livePaint)
                    canvas.drawLine(cx0 + 11f, my - 11f, cx0 - 11f, my + 11f, livePaint)
                    livePaint.style = Paint.Style.FILL
                } else {
                    if (lit > 0.001f) {
                        // The speaker, dark on the disc: its box and cone, and two waves.
                        livePaint.style = Paint.Style.FILL
                        livePaint.color = dark or ((0xFF * morph * lit).toInt() shl 24)
                        liveMark.rewind()
                        liveMark.moveTo(mx - 13f, my - 6f); liveMark.lineTo(mx - 6f, my - 6f); liveMark.lineTo(mx + 3f, my - 14f)
                        liveMark.lineTo(mx + 3f, my + 14f); liveMark.lineTo(mx - 6f, my + 6f); liveMark.lineTo(mx - 13f, my + 6f); liveMark.close()
                        canvas.drawPath(liveMark, livePaint)
                        livePaint.style = Paint.Style.STROKE
                        livePaint.strokeWidth = 3.5f
                        livePaint.strokeCap = Paint.Cap.ROUND
                        liveBox2.set(mx - 2f, my - 8f, mx + 14f, my + 8f); canvas.drawArc(liveBox2, -50f, 100f, false, livePaint)
                        liveBox2.set(mx - 8f, my - 15f, mx + 22f, my + 15f); canvas.drawArc(liveBox2, -50f, 100f, false, livePaint)
                    }
                    if (lit < 0.999f) {
                        // NOT ON THE SPEAKER: A HANDSET, not a speaker struck out (the owner, 2026-11-16) —
                        // where the call is heard now, not what is off. Its two ends and the bow between.
                        val hx = liveBox.centerX()
                        livePaint.color = light or ((0xF2 * morph * (1f - lit)).toInt() shl 24)
                        canvas.save()
                        canvas.rotate(-135f, hx, my)
                        // Its own middle onto the button's: drawn about the bow's centre it stood up and
                        // to the right of it (measured off the back, 2026-11-16: 4 px and 5).
                        canvas.translate(0f, -6.5f)
                        livePaint.style = Paint.Style.STROKE
                        livePaint.strokeWidth = 5.5f
                        livePaint.strokeCap = Paint.Cap.ROUND
                        liveBox2.set(hx - 15f, my - 6f, hx + 15f, my + 24f)
                        canvas.drawArc(liveBox2, 205f, 130f, false, livePaint)
                        livePaint.style = Paint.Style.FILL
                        liveBox2.set(hx - 19f, my + 1f, hx - 8f, my + 12f); canvas.drawRoundRect(liveBox2, 4f, 4f, livePaint)
                        liveBox2.set(hx + 8f, my + 1f, hx + 19f, my + 12f); canvas.drawRoundRect(liveBox2, 4f, 4f, livePaint)
                        canvas.restore()
                    }
                }
                livePaint.style = Paint.Style.FILL
                livePaint.alpha = 0xFF
                if (here && live.sideAction != -1) liveButtons.add(RectF(liveBox) to live.sideAction)
            }
            liveBox.set(left, bottom - LIVE_SLIDE_H, right - sideW, bottom)
            if (here) liveSlideTrack.set(liveBox)
            // Carried to an end and nothing came of it (the notification is still there): let go of it.
            if (here && liveSlideSent > 0L && frameNowMs - liveSlideSent > LIVE_SLIDE_SENT_MS) {
                liveSlideSent = 0L; liveSlideBackFrom = liveSlide; liveSlideBackAt = frameNowMs
            }
            val at = if (here) liveSlideNow(frameNowMs) else if (live.oneWay) -1f else 0f
            if (here && liveSlideSent > 0L) animating = true
            inkFor(left, right, liveBox.centerY())
            // In glass, the lock slider's own: a pane for the track and a held one for the knob,
            // bending the panel's ground (the owner, 2026-11-16).
            val glassy = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.LIVE_ACTIVITIES, config.glassOnSliders) && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList()
            if (!glassy || !drawGlassPane(canvas, liveBox, LIVE_SLIDE_H / 2f, reactive(Glass.TINT, liveBox), source = liveGroundNode)) {
                livePaint.color = inked(0x26)
                canvas.drawRoundRect(liveBox, LIVE_SLIDE_H / 2f, LIVE_SLIDE_H / 2f, livePaint)
            }
            val thumbH = LIVE_SLIDE_H - 2f * LockSlider.PAD
            val thumbW = thumbH * LockSlider.THUMB_ASPECT
            val travel = (liveBox.width() - 2f * LockSlider.PAD - thumbW) / 2f
            val cx = liveBox.centerX() + at * travel
            val cy = liveBox.centerY()
            extras.textSize = typed(LIVE_ACTION_TEXT)
            val room = travel - 34f
            val nameL = live.actions.getOrNull(live.actionIds.indexOf(live.slideLeft)).orEmpty()
            val nameR = live.actions.getOrNull(live.actionIds.indexOf(live.slideRight)).orEmpty()
            liveTrackBox.set(liveBox)
            // What each end does, written at it. Plain: going out as the knob comes over it. In
            // glass they stay, and the knob shows them through itself in the accent — the lock
            // slider's own trick ([reveal]: the copy the knob bends).
            fun names(c: Canvas, reveal: Boolean) {
                fun shade(fade: Float, tint: Int = 0) = when {
                    // In the app's own colour, the one the card's ground is made of (the owner,
                    // 2026-11-16) — lifted where it is too dark to be read through the glass. Or
                    // in the end's own, where it has one (a call's: green to answer, red to end).
                    reveal && morph < 1f -> 0
                    reveal && tint != 0 -> tint or (0xFF shl 24)
                    reveal -> (0.299f * (accent shr 16 and 0xFF) + 0.587f * (accent shr 8 and 0xFF) + 0.114f * (accent and 0xFF)).let { l ->
                        blended(accent and 0xFFFFFF, 0xFFFFFF, ((150f - l) / 255f).coerceIn(0f, 0.6f)) or (0xFF shl 24)
                    }
                    glassy -> inked((0xE6 * morph).toInt())
                    else -> inked((0xE6 * fade * morph).toInt().coerceIn(0, 255))
                }
                val base = cy + LIVE_ACTION_TEXT * 0.34f
                extras.textSize = typed(LIVE_ACTION_TEXT)
                if (live.oneWay) {
                    // In the middle of what is left of the track beside the resting knob.
                    extras.textAlign = Paint.Align.CENTER
                    extras.color = shade(1f - (at + 1f) / 2f * 1.6f, live.slideRightTint)
                    val from = liveTrackBox.left + LockSlider.PAD + thumbW
                    c.drawText(noticeClip(nameR, extras, liveTrackBox.right - from - 40f), (from + liveTrackBox.right) / 2f, base, extras)
                } else {
                    extras.textAlign = Paint.Align.LEFT
                    extras.color = shade(1f + minOf(at, 0f), live.slideLeftTint)
                    c.drawText(noticeClip(nameL, extras, room), liveTrackBox.left + 30f, base, extras)
                    extras.textAlign = Paint.Align.RIGHT
                    extras.color = shade(1f - maxOf(at, 0f), live.slideRightTint)
                    c.drawText(noticeClip(nameR, extras, room), liveTrackBox.right - 30f, base, extras)
                }
                extras.textAlign = Paint.Align.LEFT
            }
            names(canvas, reveal = false)
            // What the knob bends: the ground, the track's own body, and the words in the accent.
            val layer = if (glassy) litGround(canvas, liveGroundNode) { into ->
                panePaint.shader = null
                panePaint.style = Paint.Style.FILL
                panePaint.color = config.glassStyle?.let { styledTint(it, liveTrackBox) } ?: Glass.TINT
                into.drawRoundRect(liveTrackBox, LIVE_SLIDE_H / 2f, LIVE_SLIDE_H / 2f, panePaint)
                (config.glassStyle ?: com.newrearui.launcher.data.GlassStyle.DEFAULT).takeIf { it.opaqueness > 0.004f }?.let { gs ->
                    val alpha = Math.round(gs.opaqueness.coerceIn(0f, 1f) * 255f).coerceIn(0, 255)
                    panePaint.color = (gs.opaqueColor and 0x00FFFFFF) or (alpha shl 24)
                    into.drawRoundRect(liveTrackBox, LIVE_SLIDE_H / 2f, LIVE_SLIDE_H / 2f, panePaint)
                }
                names(into, reveal = true)
            } else null
            // Swelling while it is held, as the lock's knob does.
            // Easing up and down as the lock's does, and staying big at the end it was carried
            // to (the owner, 2026-11-16: it grew at once).
            val big = here && (liveSlideHeld || liveSlideSent > 0L)
            if (here && big != (livePressTo == 1f)) {
                livePressFrom = livePress(frameNowMs); livePressTo = if (big) 1f else 0f; livePressAt = frameNowMs
            }
            val grow = if (here) 1f + (LockSlider.PRESSED_SCALE - 1f) * livePress(frameNowMs) else 1f
            liveBox.set(cx - thumbW * grow / 2f, cy - thumbH * grow / 2f, cx + thumbW * grow / 2f, cy + thumbH * grow / 2f)
            val paned = glassy && drawGlassPane(canvas, liveBox, liveBox.height() / 2f, Glass.THUMB_TINT, source = layer ?: liveGroundNode, held = true)
            if (!paned) {
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                livePaint.color = inked(0xF2)
                canvas.drawRoundRect(liveBox, liveBox.height() / 2f, liveBox.height() / 2f, livePaint)
            }
            livePaint.shader = null
            livePaint.color = if (paned) inked(0xFF) else (if (ink == 0xFFFFFF) 0x101010 else 0xF4F4F4) or (0xFF shl 24)
            livePaint.style = Paint.Style.STROKE
            livePaint.strokeWidth = 4f
            livePaint.strokeCap = Paint.Cap.ROUND
            for (dir in if (live.oneWay) intArrayOf(1) else intArrayOf(-1, 1)) {
                val tip = if (live.oneWay) cx + 6f else cx + dir * 22f
                canvas.drawLine(tip - dir * 9f, cy - 9f, tip, cy, livePaint)
                canvas.drawLine(tip - dir * 9f, cy + 9f, tip, cy, livePaint)
            }
            livePaint.style = Paint.Style.FILL
        } else if (live.actions.isNotEmpty()) {
            val n = live.actions.size
            val each = (right - left - (n - 1) * LIVE_ACTION_GAP) / n
            val bottom = h - LIVE_ACTION_BOTTOM
            extras.textAlign = Paint.Align.CENTER
            extras.textSize = typed(LIVE_ACTION_TEXT)
            for ((i, name) in live.actions.withIndex()) {
                val l = left + i * (each + LIVE_ACTION_GAP)
                liveBox.set(l, bottom - LIVE_ACTION_H, l + each, bottom)
                inkFor(l, l + each, bottom - LIVE_ACTION_H / 2f)
                val id = live.actionIds.getOrElse(i) { i }
                val lit = here && id == livePressed && frameNowMs - livePressedAt < LIVE_ACTION_LIT_MS
                if (lit) animating = true
                val pane = config.theme.isGlass && canvas is android.graphics.RecordingCanvas && liveGroundNode.hasDisplayList() &&
                    drawGlassPane(canvas, liveBox, LIVE_ACTION_H / 2f, reactive(Glass.TINT, liveBox), source = liveGroundNode, held = lit)
                livePaint.shader = null
                livePaint.style = Paint.Style.FILL
                if (!pane) {
                    livePaint.color = inked(if (lit) 0x66 else 0x26)
                    canvas.drawRoundRect(liveBox, LIVE_ACTION_H / 2f, LIVE_ACTION_H / 2f, livePaint)
                }
                extras.color = inked(0xF2)
                canvas.drawText(noticeClip(name, extras, each - 28f), liveBox.centerX(), liveBox.centerY() + LIVE_ACTION_TEXT * 0.34f, extras)
                if (here) liveButtons.add(RectF(liveBox) to id)
            }
            extras.textAlign = Paint.Align.LEFT
        }
        val footer = hasBar || timer != null

        // ---- what it says: the title, and a line or two, in the middle of their room ----
        val bigPicture = picture != null && !hasBar
        // A picture wider than it is tall gets the width for it, up to half as much again: at the
        // square's width a car was half the square's height.
        val bigW = if (picture != null && picture.height > 0)
            (LIVE_PICTURE_BIG * picture.width / picture.height).coerceIn(LIVE_PICTURE_BIG, LIVE_PICTURE_BIG * 1.5f)
        else LIVE_PICTURE_BIG
        val room = right - left - if (bigPicture) bigW + 24f else if (photo) photoW + 24f else 0f
        if (shot != null && photo) {
            val foot = barY - LIVE_BAR_H / 2f - LIVE_PHOTO_GAP
            liveBox.set(right - photoW, foot - photoH, right, foot)
            canvas.drawBitmap(shot, null, liveBox, livePhotoPaint)
        }
        extras.textAlign = Paint.Align.LEFT
        val bodyTop = LIVE_TOP + LIVE_ICON + 18f
        val bodyBottom = if (footer) barY - (if (timer != null) 62f else 30f) else h - 34f - lift
        var titleLines = emptyList<String>()
        var textLines = emptyList<String>()
        var blockH = 0f
        fun lay(titleRoom: Float, textRoom: Float) {
            extras.textSize = typed(LIVE_TITLE)
            titleLines = wrapped(live.title.ifBlank { live.app }, titleRoom, 2)
            extras.textSize = typed(LIVE_TEXT)
            textLines = wrapped(live.text, textRoom, if (titleLines.size > 1) 1 else 2)
            blockH = titleLines.size * LIVE_TITLE_STEP + (if (textLines.isEmpty()) 0f else 8f + textLines.size * LIVE_TEXT_STEP)
        }
        lay(room, room)
        var y = bodyTop + ((bodyBottom - bodyTop - blockH) / 2f).coerceAtLeast(0f)
        // A COUNTDOWN WITH NOTHING ELSE TO SHOW IT BY HAS AN HOURGLASS (the owner, 2026-11-16: a
        // snoozed alarm's, and the clock's timer's): at the right, UNDER the words — they keep the
        // card's whole width — in a square it has room to turn in, as big as the room under them
        // lets it be. The words go up for it where they stood too low.
        var glassBox = 0f
        val glassFoot = h - 48f - lift
        if (timer != null && live.countDown && !hasBar && shot == null) {
            glassBox = ((glassFoot - (bodyTop + blockH) - 4f) / LIVE_HOURGLASS_ROOM).coerceAtMost(LIVE_HOURGLASS)
            if (glassBox >= LIVE_HOURGLASS_MIN) y = minOf(y, glassFoot - LIVE_HOURGLASS_ROOM * glassBox - 4f - blockH).coerceAtLeast(bodyTop)
            else glassBox = 0f
        }
        if (photo) {
            // A PHOTOGRAPH STANDS AT THE BOTTOM, NOT DOWN THE WHOLE SIDE (the owner, 2026-11-16, of
            // Uber's wide car: "Pick up …" on two lines of five letters, the plate cut short). The
            // words have the card's whole width and the room above it, where they fit there; only
            // when they do not are they beside it, in the room it leaves.
            val over = barY - LIVE_BAR_H / 2f - LIVE_PHOTO_GAP - photoH - 10f
            lay(right - left, right - left)
            if (bodyTop + blockH <= over) y = bodyTop + (over - bodyTop - blockH) / 2f
            else lay(room, room)
        }
        extras.textSize = typed(LIVE_TITLE)
        inkFor(left, left + room * 0.7f, y + titleLines.size * LIVE_TITLE_STEP / 2f)
        extras.color = inked(0xFF)
        for (line in titleLines) { y += LIVE_TITLE_STEP; canvas.drawText(line, left, y - 10f, extras) }
        if (textLines.isNotEmpty()) {
            y += 8f
            extras.textSize = typed(LIVE_TEXT)
            inkFor(left, left + room * 0.7f, y + textLines.size * LIVE_TEXT_STEP / 2f)
            extras.color = inked(0xD6)
            for (line in textLines) { y += LIVE_TEXT_STEP; canvas.drawText(line, left, y - 9f, extras) }
        }
        if (bigPicture && picture != null) {
            val cy = (bodyTop + bodyBottom) / 2f
            liveBox.set(right - bigW, cy - LIVE_PICTURE_BIG / 2f, right, cy + LIVE_PICTURE_BIG / 2f)
            inkFor(liveBox.left, liveBox.right, cy)
            if (!drawLiveArrow(canvas, live.key, picture, liveBox, ink)) {
                fitLiveBox(picture, alignRight = true)
                canvas.drawBitmap(picture, null, liveBox, inkedPaint(picture, ink))
            }
        }

        if (glassBox > 0f) {
            // Standing on the line the figures stand on; its empty edge hangs past the card's margin.
            val gx = (right + glassBox * 0.16f).coerceAtMost(w - 6f) - glassBox / 2f
            val gy = glassFoot - LIVE_HOURGLASS_FOOT * glassBox
            inkFor(gx - glassBox * 0.3f, gx + glassBox * 0.3f, gy)
            // The sand in the app's own colour, lifted towards the ink so it stands off a ground
            // that is made of that colour.
            hourglass.draw(
                canvas, gx, gy, glassBox, (frameNowMs % (Hourglass.LOOP * 1000f).toLong()) / 1000f,
                line = inked(0xE6), hot = blended(accent and 0xFFFFFF, ink, 0.62f), base = blended(accent and 0xFFFFFF, ink, 0.28f),
            )
            animating = true
        }

        // ---- the bottom band ----
        inkFor(left, right, barY)
        var barRight = right
        if (picture != null && hasBar) {
            liveBox.set(right - LIVE_PICTURE, barY - LIVE_PICTURE / 2f, right, barY + LIVE_PICTURE / 2f)
            ink = liveInkAt(liveBox.left, liveBox.right, barY + top)
            if (!drawLiveArrow(canvas, live.key, picture, liveBox, ink)) {
                fitLiveBox(picture, alignRight = true)
                canvas.drawBitmap(picture, null, liveBox, inkedPaint(picture, ink))
            }
            inkFor(left, right - LIVE_PICTURE, barY)
            barRight = right - LIVE_PICTURE - 20f
        }
        if (timer != null) {
            extras.textSize = typed(34f)
            extras.color = inked(0xFF)
            extras.textAlign = Paint.Align.LEFT
            canvas.drawText(timer, left, if (hasBar) barY - 24f else h - 44f - lift, extras)
        }
        val total = live.segLengths.sum()
        if (hasBar && live.segLengths.size > 1 && total > 0 && live.progress >= 0f) {
            // IN STRETCHES OF ITS OWN, EACH ITS OWN COLOUR, as the notification has it (the owner,
            // 2026-11-11, of Maps' route coloured by its traffic): one after another with a gap
            // between, and whatever rides its head — Maps' arrow — where it has got to.
            val span = barRight - left
            var x = left
            for ((i, len) in live.segLengths.withIndex()) {
                val wide = span * len / total
                val c = live.segColors.getOrNull(i) ?: 0
                livePaint.color = if (c == 0) inked(0xF2) else c or (0xFF shl 24)
                val l = if (i == 0) x else x + LIVE_SEG_GAP / 2f
                val r = if (i == live.segLengths.lastIndex) x + wide else x + wide - LIVE_SEG_GAP / 2f
                if (r > l) canvas.drawRoundRect(l, barY - LIVE_BAR_H / 2f, r, barY + LIVE_BAR_H / 2f, LIVE_BAR_H / 2f, LIVE_BAR_H / 2f, livePaint)
                x += wide
            }
            val head = left + span * ease("live:${live.key}", live.progress.coerceIn(0f, 1f), 400f)
            val rider = pictureOf(live.tracker)
            if (rider != null) {
                liveBox.set(head - LIVE_RIDER / 2f, barY - LIVE_RIDER / 2f, head + LIVE_RIDER / 2f, barY + LIVE_RIDER / 2f)
                fitLiveBox(rider, alignRight = false)
                canvas.drawBitmap(rider, null, liveBox, null)
            } else {
                livePaint.color = inked(0xFF)
                canvas.drawCircle(head, barY, LIVE_BEAD, livePaint)
                livePaint.color = accent or (0xFF shl 24)
                canvas.drawCircle(head, barY, LIVE_BEAD - 4f, livePaint)
            }
        } else if (hasBar) {
            livePaint.color = inked(0x33)
            liveBox.set(left, barY - LIVE_BAR_H / 2f, barRight, barY + LIVE_BAR_H / 2f)
            canvas.drawRoundRect(liveBox, LIVE_BAR_H / 2f, LIVE_BAR_H / 2f, livePaint)
            livePaint.color = inked(0xF2)
            if (live.indeterminate && live.progress < 0f) {
                // No amount to show: a length of light going along it.
                animating = true
                val t = (frameNowMs % 1600L) / 1600f
                val span = barRight - left
                val a = left + (span + span * 0.3f) * t - span * 0.3f
                liveBox.set(a.coerceIn(left, barRight), liveBox.top, (a + span * 0.3f).coerceIn(left, barRight), liveBox.bottom)
                canvas.drawRoundRect(liveBox, LIVE_BAR_H / 2f, LIVE_BAR_H / 2f, livePaint)
            } else {
                val fill = ease("live:${live.key}", live.progress.coerceIn(0f, 1f), 400f)
                val head = left + maxOf(LIVE_BAR_H, (barRight - left) * fill)
                liveBox.set(left, liveBox.top, head, liveBox.bottom)
                canvas.drawRoundRect(liveBox, LIVE_BAR_H / 2f, LIVE_BAR_H / 2f, livePaint)
                // Whatever the app has riding its head (Uber's little car), in the bead's place.
                val rider = pictureOf(live.tracker)
                if (rider != null) {
                    liveBox.set(head - LIVE_RIDER / 2f, barY - LIVE_RIDER / 2f, head + LIVE_RIDER / 2f, barY + LIVE_RIDER / 2f)
                    fitLiveBox(rider, alignRight = false)
                    canvas.drawBitmap(rider, null, liveBox, null)
                    return
                }
                // The bead at its head: where it has got to, in the app's colour, ringed in white.
                livePaint.color = inked(0xFF)
                canvas.drawCircle(head, barY, LIVE_BEAD, livePaint)
                livePaint.color = accent or (0xFF shl 24)
                canvas.drawCircle(head, barY, LIVE_BEAD - 4f, livePaint)
            }
        }
    }

    /** [text] on no more than [lines] lines [room] wide in [extras] as it is set: broken at spaces, the last cut short with an ellipsis. */
    private fun wrapped(text: String, room: Float, lines: Int): List<String> {
        val out = ArrayList<String>(lines)
        var rest = text.trim()
        while (rest.isNotEmpty() && out.size < lines) {
            if (out.size == lines - 1) { out += noticeClip(rest, extras, room); break }
            val n = extras.breakText(rest, true, room, null)
            if (n >= rest.length) { out += rest; break }
            val cut = rest.lastIndexOf(' ', n).takeIf { it > n / 2 } ?: n
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        return out
    }

    /** A live activity's picture, read from where the relay wrote it; again when the file has changed. */
    /** [liveBox] drawn in to [bmp]'s own shape: no wider or taller than it was, its middle kept — or its right edge. */
    private fun fitLiveBox(bmp: android.graphics.Bitmap, alignRight: Boolean) {
        if (bmp.width <= 0 || bmp.height <= 0) return
        val k = minOf(liveBox.width() / bmp.width, liveBox.height() / bmp.height)
        val bw = bmp.width * k; val bh = bmp.height * k
        val cy = liveBox.centerY()
        val l = if (alignRight) liveBox.right - bw else liveBox.centerX() - bw / 2f
        liveBox.set(l, cy - bh / 2f, l + bw, cy + bh / 2f)
    }

    private fun pictureOf(path: String): android.graphics.Bitmap? {
        if (path.isEmpty()) return null
        val file = java.io.File(path)
        val stamp = file.lastModified()
        livePictures[path]?.let { if (it.first == stamp) return it.second }
        val bmp = runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull()
        // CAUGHT HALF WRITTEN, IT IS STILL THE ONE BEFORE: a file read while it was being written
        // again gave nothing, and the arrow went for a few frames and came back before it changed
        // (the owner, 2026-11-12). The one already shown stays, and the file is read again.
        if (bmp == null) livePictures[path]?.second?.let { animating = true; return it }
        livePictures[path] = stamp to bmp
        return bmp
    }

    /** The live panel's ground as it was last drawn: its colour and its clock (LiveGround.lightAt asks by them). */
    private var liveGroundColour = 0xFF000000.toInt()
    private var liveGroundSeconds = 0f

    /**
     * What is written on the live panel's ground from [l] to [r] at height [y] (the panel's own
     * space): white where it is dark there, black where it is light, and between the two only
     * over a narrow stretch — a grey ink reads on nothing. Asked at three points along it.
     */
    private val liveProbe = LiveGroundProbe(Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())

    private fun liveInkAt(l: Float, r: Float, y: Float): Int {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        var light = 0f
        // By the ground as it is really drawn (LiveGroundProbe); by reckoning only until it has a reading.
        for (k in 0..2) {
            val x = l + (r - l) * k / 2f
            light += liveProbe.lightAt(x, y) ?: LiveGround.lightAt(x, y, w, h, liveGroundColour, liveGroundSeconds, LIVE_GROUND_SEED)
        }
        return liveInk(light / 3f)
    }

    /** The ink for a ground [light] light (0 to 1): white to black. */
    private fun liveInk(light: Float): Int {
        val x = ((light - LIVE_INK_FROM) / (LIVE_INK_TO - LIVE_INK_FROM)).coerceIn(0f, 1f)
        val v = (255 * (1f - x * x * (3f - 2f * x))).toInt().coerceIn(0, 255)
        return (v shl 16) or (v shl 8) or v
    }

    /**
     * The paint a live activity's picture is drawn with: one that is all white — a turn's arrow,
     * as the relay writes it — takes [ink]; a picture with colours of its own is left as it is.
     */
    private val livePhotoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** The live panel's ground alone, the panel's size: what the cards' glass bends. */
    private val liveGroundNode = android.graphics.RenderNode("live-ground")

    /** One live activity's arrow as glass: the form it is, the one it is coming from, and the steps between, made ready. */
    private class ArrowGlass {
        var seen: android.graphics.Bitmap? = null
        var shape = 0
        var to: FloatArray? = null
        var from: FloatArray? = null
        var startMs = 0L
        var gen = 0
        var frames = arrayOfNulls<android.graphics.Bitmap>(LiveArrow.STEPS + 1)
    }
    private val liveArrows = HashMap<String, ArrowGlass>()
    private var arrowWork: java.util.concurrent.ExecutorService? = null
    private fun arrowExecutor(): java.util.concurrent.ExecutorService =
        arrowWork?.takeIf { !it.isShutdown }
            ?: java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "live-arrow").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
            }.also { arrowWork = it }

    /**
     * What [picture] covers, fitted in the middle of a field's own room (LiveArrow.INNER in
     * LiveArrow.SIZE) — TRACED AND DRAWN AGAIN AT THAT SIZE, not stretched to it: its outline
     * (LiveArrow.outline) filled as a path, so the edge is the field's own sharpness. Any thread.
     */
    private fun arrowCoverage(picture: android.graphics.Bitmap): FloatArray {
        val n = LiveArrow.SIZE
        val pw = picture.width; val ph = picture.height
        val src = IntArray(pw * ph)
        picture.getPixels(src, 0, pw, 0, 0, pw, ph)
        val loops = LiveArrow.outline(FloatArray(pw * ph) { (src[it] ushr 24) / 255f }, pw, ph)
        val k = LiveArrow.INNER / maxOf(pw, ph).toFloat()
        // A pixel's middle is at its whole number: half a pixel in, to stand where the picture stood.
        val ox = (n - pw * k) / 2f + 0.5f * k; val oy = (n - ph * k) / 2f + 0.5f * k
        val path = android.graphics.Path().apply { fillType = android.graphics.Path.FillType.EVEN_ODD }
        for (loop in loops) {
            path.moveTo(ox + loop[0] * k, oy + loop[1] * k)
            for (p in 1 until loop.size / 2) path.lineTo(ox + loop[2 * p] * k, oy + loop[2 * p + 1] * k)
            path.close()
        }
        val into = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        Canvas(into).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; style = Paint.Style.FILL })
        val px = IntArray(n * n)
        into.getPixels(px, 0, n, 0, 0, n, n)
        into.recycle()
        return FloatArray(n * n) { (px[it] ushr 24) / 255f }
    }

    /**
     * A live activity's arrow in [box], AS GLASS (LiveArrow): bending the card's ground, tinted
     * the [ink] the ground there asks for — and when the app sends another arrow, melting from
     * the one into the other. False where there is no glass to draw with: the caller draws the
     * picture as it came.
     */
    private fun drawLiveArrow(
        canvas: Canvas, key: String, picture: android.graphics.Bitmap, box: android.graphics.RectF, ink: Int,
        source: android.graphics.RenderNode = liveGroundNode,
    ): Boolean {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
        if (!config.theme.isGlass || !source.hasDisplayList()) return false
        // Held back until the cards are a picture it can bend (drawLivePanel).
        if (arrowDefer) {
            pendingArrows.add(PendingArrow(android.graphics.Matrix(canvas.getMatrix()), android.graphics.RectF(box), key, picture, ink))
            return true
        }
        if (liveArrows.size > LiveActivities.MAX * 2) liveArrows.keys.retainAll(lives.map { it.key }.toSet() + key)
        val st = liveArrows.getOrPut(key) { ArrowGlass() }
        val n = LiveArrow.SIZE
        val steps = LiveArrow.STEPS
        if (st.seen !== picture) {
            // The app posts its notification again at every metre, the same arrow each time: only
            // another FORM is another arrow.
            //
            // MEASURED AND MADE READY OFF THIS THREAD, every step of the change, and the change
            // begun only when they are (the owner, 2026-11-12: "it hiccups for a split second ...
            // and only then does it start"). Done here, the frame the new arrow came in stood
            // still for the measuring, with the change's clock already running.
            st.seen = picture
            val was = st.shape
            // From where it is — part way between two, if it was caught changing.
            val now = st.to
            val standing = if (now == null) null else st.from?.let {
                LiveArrow.between(it, now, LiveArrow.step((frameNowMs - st.startMs).toFloat()) / steps.toFloat())
            } ?: now
            arrowExecutor().execute {
                val made = runCatching {
                    val coverage = arrowCoverage(picture)
                    val shape = LiveArrow.shape(coverage)
                    if (standing != null && shape == was) return@runCatching null
                    val next = SdfText.signed(coverage, n, n, LiveArrow.SPREAD)
                    val frames = arrayOfNulls<android.graphics.Bitmap>(steps + 1)
                    for (i in (if (standing == null) steps else 0)..steps) {
                        val sd = if (standing == null || i == steps) next else LiveArrow.between(standing, next, i / steps.toFloat())
                        frames[i] = android.graphics.Bitmap.createBitmap(SdfText.packSigned(sd, n, n, LiveArrow.SPREAD), n, n, android.graphics.Bitmap.Config.ARGB_8888)
                    }
                    Triple(shape, next, frames)
                }.getOrNull() ?: return@execute
                post {
                    if (st.seen !== picture) return@post
                    st.from = standing
                    st.to = made.second
                    st.shape = made.first
                    st.frames = made.third
                    st.gen++
                    st.startMs = SystemClock.uptimeMillis()
                    invalidate()
                }
            }
        }
        // Not measured yet, the first time: nothing for a frame or two, not the flat picture and then the glass.
        val to = st.to ?: return true
        val from = st.from
        var i = if (from == null) steps else LiveArrow.step((frameNowMs - st.startMs).toFloat())
        if (i >= steps) {
            i = steps
            // Over: the steps between are not needed again.
            if (st.from != null) { st.from = null; java.util.Arrays.fill(st.frames, 0, steps, null) }
        } else animating = true
        val field = st.frames[i] ?: st.frames[steps] ?: return true
        // In a few steps of grey, not every one: each tint is an effect kept.
        val v = ((ink and 0xFF) + 25) / 51 * 51
        // A FILM OF THE INK ON THE GLASS, NOT A COAT OF IT. At the clock's ninety-five per cent the
        // wash was all there was to see — a flat arrow, "doesn't really look like glass" (the
        // owner, 2026-11-12) — and the clock only gets away with it for the lamp at its edge. At
        // this much the bevel's light and the ground bending through the middle still show.
        val tint = (v shl 16) or (v shl 8) or v or ((LIVE_ARROW_TINT * 255f).toInt() shl 24)
        val pad = LiveArrow.SPREAD
        val side = minOf(box.width(), box.height())
        canvas.save()
        canvas.translate(box.centerX() - side / 2f, box.centerY() - side / 2f)
        canvas.scale(side / LiveArrow.INNER, side / LiveArrow.INNER)
        sdfRect.set(-pad, -pad, n - pad, n - pad)
        val node = sdfGlass(canvas, source, field, "arrow:$key:${st.gen}:$i|$tint", tint)
        recorder.drawRenderNode(node)
        canvas.restore()
        return true
    }

    /** Whether [picture] is all one flat white (an arrow, a glyph), not a photograph. */
    private fun liveIsMono(picture: android.graphics.Bitmap): Boolean = liveMono.getOrPut(picture) {
        val w = picture.width; val h = picture.height
        val px = IntArray(w * h)
        picture.getPixels(px, 0, w, 0, 0, w, h)
        px.all { (it ushr 24) < 40 || ((it shr 16 and 0xFF) > 235 && (it shr 8 and 0xFF) > 235 && (it and 0xFF) > 235) }
    }

    private fun inkedPaint(picture: android.graphics.Bitmap, ink: Int): Paint? {
        if (!liveIsMono(picture)) return null
        if (liveInkFilterFor != ink) {
            liveInkFilterFor = ink
            liveInkPaint.colorFilter = android.graphics.PorterDuffColorFilter(ink or (0xFF shl 24), android.graphics.PorterDuff.Mode.SRC_IN)
        }
        return liveInkPaint
    }
    private val liveMono = java.util.WeakHashMap<android.graphics.Bitmap, Boolean>()
    private val liveInkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var liveInkFilterFor = -1

    // ---- the clock on the live activities' panel ------------------------------------------

    /** The clock's drawings held back from the page while the live activities' panel is in: drawn over both (drawLiveClock). */
    private val pendingClock = ArrayList<PendingOver>(3)
    /** What the clock's glass bends while it is drawn there: the page and the panel as one picture. Null: the page's ground. */
    private var clockBackdrop: android.graphics.RenderNode? = null
    private fun clockGround(): android.graphics.RenderNode = clockBackdrop ?: groundNode
    /** The clock's middle and width on the page, on one line, as last laid out. */
    private var liveClockCx = 0f
    private var liveClockW = 0f
    /** How far above its place the clock page stands this frame, sliding in or out. */
    private var noticeLift = 0f
    private var clockPageAway = 0f
    /** The frame before this one, and the last the clock page was drawn in. */
    private var framePrevMs = 0L
    private var noticeDrawnMs = 0L
    /**
     * Where the carried clock last stood (its middle, its size, how far over it was): when the
     * clock page leaves from under it — waking from always-on onto another page with the live
     * activities' panel in — the figures go on from there, not in again from the side.
     */
    private var carryCx = 0f
    private var carryCy = 0f
    private var carryK = 1f
    private var carryE = 0f
    private var carryValid = false

    /** ORIGINAL's page is being recorded with the live activities' panel in: its clock is carried over too (drawPanelPicture). */
    private var carryClock = false

    /** [draw] deferred as the page's glass is (deferOver) — or, with the live activities' panel in, kept for drawLiveClock. */
    private fun deferClock(canvas: Canvas, draw: (Canvas) -> Unit): Boolean {
        val carried = (config.theme.isGlass && recordingScene) || carryClock
        if (awayIn() <= 0.001f || !carried) return deferOver(canvas, draw)
        pendingClock.add(PendingOver(android.graphics.Matrix(canvas.getMatrix()), draw))
        return true
    }

    /** Where one of the clock page's figures stands (its middle, in the panel's own space) and how big it is drawn. */
    private class ClockStart(var x: Float = 0f, var y: Float = 0f, var scale: Float = 1f)
    private val clockStarts = Array(5) { ClockStart() }
    private val clockStartSet = BooleanArray(5)
    /** Figures were noted this frame; and whether the last whole frame of the page noted them (they are showing). */
    private var clockStartsSeen = false
    private var clockStartsValid = false
    private val clockPoint = FloatArray(2)
    private val clockMatrix = android.graphics.Matrix()

    /** The analog face's dial, where it stands on the page: the figures come out of its middle when the hands are showing. */
    private val dialStart = ClockStart()
    private var dialStartSeen = false
    private var dialStartValid = false

    private fun noteDialStart(canvas: Canvas, dial: PillClock.Dial) {
        if (awayIn() > 0f) return
        canvas.getMatrix(clockMatrix)
        clockPoint[0] = dial.cx; clockPoint[1] = dial.cy
        clockMatrix.mapPoints(clockPoint)
        dialStart.x = clockPoint[0]; dialStart.y = clockPoint[1]; dialStart.scale = clockMatrix.mapRadius(1f)
        dialStartSeen = true
    }

    /** Figure [i] of the clock page's time (0–4: HH:MM) is being drawn with its middle at [cx] on the canvas as it stands. */
    private fun noteClockStart(canvas: Canvas, i: Int, cx: Float) {
        if (awayIn() > 0f) return
        canvas.getMatrix(clockMatrix)
        clockPoint[0] = cx; clockPoint[1] = CLOCK_BASELINE - CLOCK_SIZE / 2f
        clockMatrix.mapPoints(clockPoint)
        val start = clockStarts[i]
        start.x = clockPoint[0]; start.y = clockPoint[1]; start.scale = clockMatrix.mapRadius(1f)
        if (!clockStartsSeen) java.util.Arrays.fill(clockStartSet, false)
        clockStartSet[i] = true
        clockStartsSeen = true
    }

    /**
     * THE PANEL'S OWN CLOCK, ON THE LIVE ACTIVITIES' PANEL (the owner, 2026-11-11: not a copy of
     * somebody's clock in a pill). The same glass figures, with their light, in the clock's
     * colour: always the digital face, never the seconds, in 24 hours or with AM/PM as the clock
     * is set, on one line at the cards' top right.
     *
     * IT GOES THERE FROM THE PAGE. With the digital clock showing as the panel is brought in,
     * its figures leave the page and cross to their places, each from where it stood — so a
     * clock on end comes down into a line as it goes — shrinking to their size there; and back
     * again as the panel goes out. From any other page, or the analog face, the figures come in
     * with the panel.
     *
     * Over the page and the panel both, bending [under], the two as one picture.
     */
    /**
     * NO CLOCK OVER A PICTURE (the owner, 2026-11-19; a picture's card only): the panel's small
     * clock fades as a picture's card comes to be the one shown, and comes back as it leaves.
     */
    private fun drawLiveClock(canvas: Canvas, under: android.graphics.RenderNode?) {
        // (And on Rear Moments it goes and comes with a picture's buttons: SnapPanel.clockAway.)
        val fade = maxOf(photoShare(), snap.clockAway(frameNowMs) * snapIn())
        if (fade >= 0.99f) { carryValid = false; return }
        val layer = if (fade > 0.01f) canvas.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * (1f - fade)).toInt()) else -1
        drawLiveClockOn(canvas, under)
        if (layer != -1) canvas.restoreToCount(layer)
    }

    /** How much of what the live panel shows now is a picture's card, 0 to 1: by the cards' turning, and by how far in the panel is. */
    private fun photoShare(): Float {
        if (lives.isEmpty()) return 0f
        val p = liveIn()
        if (p <= 0.001f) return 0f
        val at = (livePager.advance(frameNowMs) / Panel.HEIGHT).coerceIn(0f, (lives.size - 1).toFloat())
        val i = at.toInt().coerceIn(0, lives.size - 1)
        val j = (i + 1).coerceAtMost(lives.size - 1)
        fun one(k: Int) = if (lives[k].photo.isNotEmpty()) 1f else 0f
        val amount = one(i) + (one(j) - one(i)) * (at - i)
        val arrived = ((p - 0.5f) / 0.5f).coerceIn(0f, 1f)
        return amount * arrived * arrived * (3f - 2f * arrived)
    }

    private fun drawLiveClockOn(canvas: Canvas, under: android.graphics.RenderNode?) {
        val p = awayIn()
        if (p <= 0.001f) { carryValid = false; return }
        val w = Panel.WIDTH.toFloat()
        val e = p * p * (3f - 2f * p)
        if (pendingClock.isNotEmpty()) {
            // THE PAGE'S OWN CLOCK, carried over: everything it draws — figures, hands, the goo
            // between them — under one move from where it stands on the page to the cards' top
            // right, shrinking as it goes, and bending the page and the panel as one picture.
            val k = 1f + (LIVE_CLOCK_SCALE - 1f) * e
            val cy = CLOCK_BASELINE - CLOCK_SIZE * 0.5f
            val restX = w - LIVE_PAD - 14f - liveClockW * LIVE_CLOCK_SCALE / 2f
            val restY = LIVE_TOP + LIVE_ICON / 2f
            // THE CLOCK PAGE MAY ITSELF BE ON ITS WAY, down into always-on or up out of it, from
            // a panel that stood on another page: the clock goes straight between where the
            // page has it now and its place on the panel, and does not ride the page off the top.
            val lift = noticeLift
            carryCx = liveClockCx + (restX - liveClockCx) * e
            carryCy = cy - lift + (restY - cy + lift) * e
            carryK = k; carryE = e; carryValid = true
            val wasBackdrop = paneBackdrop
            if (under != null) { paneBackdrop = under; clockBackdrop = under }
            try {
                for (o in pendingClock) {
                    canvas.save()
                    canvas.translate((restX - liveClockCx) * e, (restY - cy + lift) * e)
                    // About where the clock stands NOW: the page may be lifted, and shrinking it about
                    // its resting place threw it most of a panel down (the owner, 2026-11-11).
                    canvas.scale(k, k, liveClockCx, cy - lift)
                    canvas.concat(o.matrix)
                    o.draw(canvas)
                    canvas.restore()
                }
            } finally {
                paneBackdrop = wasBackdrop
                clockBackdrop = null
            }
            return
        }
        if (side.dragging || side.settling || snap.sliding || e >= 0.999f) carryValid = false
        // WHERE THE FIGURES STOOD ON THE CLOCK PAGE IS ONLY WHERE THEY SET OFF FROM WHILE THAT PAGE
        // IS THE ONE UNDER THE PANEL. Always-on shows the clock page whatever page the panel was
        // on, and noted its figures; waking back to the live activities over the metrics page, the
        // note was never taken back (it is only renewed with the panel out), so the first slide
        // out sent the clock to a page that was not there (the owner, 2026-11-11).
        if (noticeDrawnMs != frameNowMs) { clockStartsValid = false; dialStartValid = false }
        val carry = carryValid && carryE < 0.999f
        val e2 = if (carry) ((e - carryE) / (1f - carryE)).coerceIn(0f, 1f) else 1f
        val now = java.util.Calendar.getInstance()
        clockOverride()?.let { (h, m, _) -> now.set(java.util.Calendar.HOUR_OF_DAY, h); now.set(java.util.Calendar.MINUTE, m) }
        val time = ClockFigures.of(
            now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), 0,
            twelve = config.twelveHour(isPhone24h()),
        )
        val figures = time.figures.take(5)
        val keepPaint = extras
        extras = extrasBody
        val keepSize = extras.textSize; val keepAlign = extras.textAlign; val keepColor = extras.color
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(CLOCK_SIZE)
        val clockColour = colorFor("clock:info", config.infoClockTint) or (0xFF shl 24)
        val slot = extras.measureText("0")
        val colon = extras.measureText(":")
        val scale = LIVE_CLOCK_SCALE
        val markerScale = scale * LIVE_CLOCK_MARKER
        val markerW = time.marker?.let { extras.measureText(it) * markerScale + 10f } ?: 0f
        // On one line, its right edge the cards': where each figure's middle comes to rest.
        val right = w - LIVE_PAD - 14f
        var width = markerW
        for (ch in figures) width += when (ch) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot } * scale
        val restY = LIVE_TOP + LIVE_ICON / 2f
        val wasBackdrop = paneBackdrop
        val wasTint = sdfTintAmount
        val wasLamp = sdfLamp
        if (under != null) paneBackdrop = under
        // ON THE PANEL IT IS BLACK OR WHITE, by how light the ground is under it there (the owner,
        // 2026-11-11) — the clock's own colour on the page, run to that as it crosses, and the
        // glass taking nearly all of it, so it is read whatever the ground.
        extras.color = blended(clockColour, awayInkAt(right - width, right, restY), e)
        val ownTint = CLOCK_SDF_TINT * config.clockGlassTint.coerceIn(0f, 1f)
        sdfTintAmount = ownTint + (CLOCK_SDF_TINT - ownTint) * e
        sdfLamp = true
        // With the hands showing, the figures come out of the dial's middle as the hands fade.
        val fromDial = dialStart.takeIf { dialStartValid && !clockStartsValid && !carry }
        val fading = if (fromDial != null && e < 0.996f) canvas.saveLayerAlpha(0f, 0f, w, Panel.HEIGHT.toFloat(), (255 * e).toInt().coerceIn(0, 255)) else -1
        var x = right - width
        for ((i, ch) in figures.withIndex()) {
            val full = when (ch) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot }
            if (ch == ClockFigures.BLANK) continue
            val restX = x + full * scale / 2f
            x += full * scale
            val from = clockStarts[i].takeIf { clockStartsValid && clockStartSet[i] } ?: fromDial
            // From its place on the page; or, with none there, in with the panel.
            val mid = right - width / 2f
            val cx = when {
                carry -> (carryCx + (restX - mid) * carryK / scale).let { it + (restX - it) * e2 }
                from != null -> from.x + (restX - from.x) * e
                else -> restX + (1f - p) * w
            }
            val cy = if (carry) carryCy + (restY - carryCy) * e2 else if (from != null) from.y + (restY - from.y) * e else restY
            val k = if (carry) carryK + (scale - carryK) * e2 else if (from != null) from.scale + (scale - from.scale) * e else scale
            if (k <= 0.01f) continue
            val glyph = ch.toString()
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(k, k)
            if (!config.glassOnClock || !drawSdfText(canvas, glyph, extras, slotRight(-full / 2f, full, glyph), 0f)) {
                canvas.drawText(glyph, -extras.measureText(glyph) / 2f, CLOCK_SIZE * 0.35f, extras)
            }
            canvas.restore()
        }
        // AM or PM after it, smaller, in with the panel.
        time.marker?.let { marker ->
            canvas.save()
            canvas.translate(right - markerW + 10f + if (carry) (carryCx - (right - width / 2f)) * (1f - e2) else (1f - p) * w,
                restY + CLOCK_SIZE * scale * 0.18f + if (carry) (carryCy - restY) * (1f - e2) else 0f)
            canvas.scale(markerScale, markerScale)
            if (!config.glassOnClock || !drawSdfText(canvas, marker, extras, extras.measureText(marker), 0f)) {
                canvas.drawText(marker, 0f, CLOCK_SIZE * 0.35f, extras)
            }
            canvas.restore()
        }
        if (fading >= 0) canvas.restoreToCount(fading)
        paneBackdrop = wasBackdrop
        sdfTintAmount = wasTint
        sdfLamp = wasLamp
        extras.textSize = keepSize; extras.textAlign = keepAlign; extras.color = keepColor
        extras = keepPaint
    }

    /** A live activity's colour: its notification's own where it names one, else its app icon's. */
    private fun liveColour(live: LiveActivities.Live): Int =
        // Words shared to the back are the app's own card: its accent, whatever was kept with them.
        if (live.pinned) LOCK_REVEAL else if (live.color != 0) live.color or (0xFF shl 24) else accentOf(live.pkg)

    /** From [a] to [b], [t] of the way, opaque. */
    private fun blended(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = ((a shr shift and 0xFF) + ((b shr shift and 0xFF) - (a shr shift and 0xFF)) * u).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** [c] at [k] of its brightness, opaque. */
    private fun scaled(c: Int, k: Float): Int =
        (0xFF shl 24) or (((c shr 16 and 0xFF) * k).toInt() shl 16) or (((c shr 8 and 0xFF) * k).toInt() shl 8) or ((c and 0xFF) * k).toInt()

    /** Told when the slider is swiped through; not when the lock merely runs out. */
    var onUnlocked: (() -> Unit)? = null

    /**
     * Whether the panel's display is in a state that takes updates at all.
     *
     * MEASURED, and it is the single largest thing this panel spends: with the rear
     * display in DOZE_SUSPEND the process was burning about seventy per cent of a core,
     * drawing a hundred and twenty frames a second into a display that is suspended and
     * does not apply them. The record turned, the mascots walked, fifteen panes of glass
     * resolved their backdrops, and none of it reached a pixel anybody could see.
     *
     * DOZE_SUSPEND and ON_SUSPEND both mean the same thing for our purposes — the last
     * frame stays on the panel and further ones are dropped — which is exactly what an
     * always-on display should do with a readout that has nothing new to say. Stopping
     * is not a frame-rate cap: a capped panel still draws, this one draws nothing at all
     * and resumes the moment the display can show it.
     *
     * The heartbeat deliberately keeps running. It is one frame every fifteen seconds
     * against a hundred and twenty a second, and it is what guarantees that a state
     * change we never hear about cannot leave the panel frozen for good.
     */
    var displayAwake: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            // Straight back to work, without waiting on the heartbeat: whatever moved
            // while the panel was dark has to be caught up in the first frame after it.
            if (value) invalidate()
            // Dark: still at once, so that lighting again picks the silk up from a standstill.
            if (!value) {
                silkSpeed.stopNow()
                closeMainScreenSelectorNow()
            }
            syncVideo(fresh = value)
            syncTilt()
        }

    /**
     * Current animated value for [key], advancing toward [target] by wall clock.
     * Flags the frame as animating so onDraw knows to schedule another one.
     */
    /**
     * The animated form of a colour, keyed by what it paints.
     *
     * Everything the user can recolour goes through here — accents, mascot bodies and
     * kit, the background, the extras, the ramp. A colour that snapped while the value
     * beside it eased read as two unrelated events, and made a setting being dragged in
     * the app look like the panel had flickered rather than responded.
     */
    private fun colorFor(key: String, target: Int): Int {
        val tween = colorTweens.getOrPut(key) { ColorTween() }
        val effectiveTarget = config.bends.matchingTextColor(config.shader, key) ?: target
        val dur = if (key.startsWith("glass:")) GLASS_COLOR_MS else Tween.DURATION_MS
        val v = tween.advance(effectiveTarget, frameNowMs, dur)
        if (!tween.settled(frameNowMs, dur)) animating = true
        return v
    }

    private fun animateTo(key: String, target: Float): Float {
        val tween = tweens.getOrPut(key) { Tween() }
        val v = tween.advance(target, frameNowMs)
        if (!tween.settled(frameNowMs)) animating = true
        return v
    }

    private fun clearWallpaperTweensExcept(activeShader: String?) {
        if (activeShader != "silk") {
            colorTweens.remove("wallpaper:silk:color")
            colorTweens.remove("wallpaper:silk:color2")
        }
        if (activeShader != "bends") colorTweens.remove("wallpaper:bends:color")
        if (activeShader != "stock") {
            colorTweens.remove("wallpaper:stock:tint")
            tweens.remove("wallpaper:stock:light")
        }
        if (activeShader != "metal") {
            colorTweens.remove("wallpaper:metal:tint")
            tweens.remove("wallpaper:metal:opacity")
            tweens.remove("wallpaper:metal:shift")
            tweens.remove("wallpaper:metal:softness")
        }
    }

    /**
     * Self-scheduling redraw, independent of `state`/`geometry` pushes. Both of
     * Task 16's features (staleLabel, driftOffset) are computed live at draw time
     * from the clock, but onDraw only ever runs when something calls invalidate() —
     * and normally that "something" is RearPanelService pushing a fresh
     * PanelState roughly once a minute (the `state` setter above invalidates).
     *
     * RearActivity runs in its own `:rear` process (see the manifest), reachable
     * from RearPanelService only via the ACTION_STATE broadcast. If that service's
     * tick loop has died — precisely the condition staleLabel exists to surface —
     * no more broadcasts arrive and invalidate() stops firing from that path. Without
     * an independent trigger the view would freeze on its last frame: the stale
     * marker would never appear, and the burn-in drift would freeze at one fixed
     * offset for as long as the service stays dead, which is unbounded and turns the
     * one failure this task defends against into the worst case for it. This timer
     * is what keeps both alive with no other input.
     */
    private val redrawTick: Runnable = Runnable {
        // NOT WHILE THE PANEL IS DARK. Everything this heartbeat exists for — the
        // staleness marker appearing, the burn-in drift moving on — is about what is
        // being LOOKED at, and none of it is true of a display that is dropping frames.
        // It used to keep running as a guard against a doze signal we never heard about;
        // that guard is now a touch, which cannot happen on a screen nobody has lit. See
        // onTouchEvent.
        if (displayAwake) invalidate()
        postDelayed(redrawTick, if (displayAwake) REDRAW_INTERVAL_MS else DARK_TICK_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncVideo()
        syncTilt()
        postDelayed(redrawTick, REDRAW_INTERVAL_MS)
        // The charger going in. ACTION_POWER_CONNECTED rather than watching
        // ACTION_BATTERY_CHANGED for a status flip: the former fires once on the event,
        // the latter fires whenever the level or temperature moves and would have to be
        // filtered back down to the same thing.
        ContextCompat.registerReceiver(
            context, powerReceiver,
            android.content.IntentFilter(android.content.Intent.ACTION_POWER_CONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // GRAVITY, not the accelerometer. The accelerometer carries the hand's own
        // movement as well as gravity, so a surface answering it jitters while the phone
        // is merely being held. Gravity is the low-passed version, and is what a liquid
        // actually responds to.
        //
        // Absent on some devices, in which case the surface stays level — still a sound
        // picture of a liquid, just a still one.
        val sensors = context.getSystemService(android.hardware.SensorManager::class.java)
        val gravity = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
        if (gravity != null) {
            sensors.registerListener(
                gravityListener, gravity, android.hardware.SensorManager.SENSOR_DELAY_UI)
        }
    }

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
            showCharging()
        }
    }

    /** The gravity vector, as the sensor reports it. See chargeTilt for the axes. */
    private var gravityX = 0f
    private var gravityY = 0f

    private val gravityListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            gravityX = e.values[0]
            gravityY = e.values[1]
            // Only while there is something to move. This fires several times a second
            // for the life of the panel, and a redraw is not free.
            if (chargeAt != 0L) invalidate()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
    }

    /**
     * Gravity in the PANEL's own axes, which is not the sensor's frame.
     *
     * The sensor reports a vector pointing AWAY from the ground — Android's convention,
     * and the opposite of the acceleration a falling thing feels. The panel is a landscape
     * surface on the BACK of the phone, so a viewer looking at it sees the device turned
     * about its vertical axis: both in-plane axes flip, and those two inversions cancel
     * against the sensor's. Which is why this is the identity, and why it is written out
     * rather than left as one.
     *
     * IT WAS BRIEFLY FLIPPED ON Y, and that is worth recording because the reasoning was
     * bad in an instructive way. The liquid was piling at the top of the glass, so the
     * vertical axis was declared inverted "by observation" and the sign turned over. The
     * observation was real and the diagnosis was wrong: the pile was at the top because
     * the physics was inflating it — separation displacement was being read back as
     * velocity, so a packed heap pushed itself upward faster than gravity pulled it down.
     * Once that was fixed the flip became the bug, and the liquid climbed for a living.
     *
     * The lesson is not about axes. A symptom seen at the end of a pipeline says nothing
     * about which stage produced it, and "observed rather than derived" is only better
     * than reasoning when the thing observed is the stage in question.
     */
    private fun gravityPanelX(): Float = gravityX

    private fun gravityPanelY(): Float = gravityY

    override fun onDetachedFromWindow() {
        video.sleep()
        liveProbe.close()
        context.getSystemService(android.hardware.SensorManager::class.java)?.unregisterListener(tiltListener)
        tiltListening = false
        removeCallbacks(redrawTick)
        removeCallbacks(lockExpiryTick)
        removeCallbacks(widgetSecondTick)
        removeCallbacks(minuteTick)
        removeCallbacks(selectorLongPress)
        removeCallbacks(finishWakeBlackout)
        selectorLongPressArmed = false
        runCatching { context.unregisterReceiver(powerReceiver) }
        runCatching {
            context.getSystemService(android.hardware.SensorManager::class.java)
                ?.unregisterListener(gravityListener)
        }
        arrowWork?.shutdownNow()
        arrowWork = null
        liveArrows.clear()
        pendingArrows.clear()
        pendingOver.clear()
        pendingRings.clear()
        pendingButtons.clear()
        pendingClock.clear()
        sdfFields.clear()
        sdfEffects.clear()
        sdfGlowPaths.clear()
        artCache.clear()
        backdropCache.clear()
        groundBitmap = null
        groundShader = null
        groundKey = null
        super.onDetachedFromWindow()
    }

    /**
     * A frame, in two passes when the panes need something to refract.
     *
     * GLASS BENDS WHAT IS BEHIND IT, so the panes have to be handed the panel behind them
     * as something they can sample — and a Canvas cannot be read back. So the scene is
     * recorded into a RenderNode first, drawn, and then the overlays are drawn over it
     * with that node as their backdrop. It is not an extra rasterisation: hardware
     * rendering builds a display list for this view either way, and this is one more of
     * the same kind.
     *
     * ORIGINAL takes the single-pass path unchanged. So does anything drawing into a
     * software canvas, where there are no render nodes at all — a preview bitmap on the
     * front screen, for one.
     */
    /**
     * DEBUG BUILDS ONLY: `adb shell setprop debug.newrearui.zones 1` paints where each pull starts
     * — the control centre's (blue), the notifications' (green), the apps' (orange) — over the
     * panel, to see them by. Read at most once a second.
     */
    private fun drawPullZones(canvas: Canvas) {
        if (!com.newrearui.launcher.BuildConfig.DEBUG) return
        val now = SystemClock.uptimeMillis()
        if (now - zonesReadAt > 1_000L) {
            zonesReadAt = now
            zonesOn = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                    .invoke(null, "debug.newrearui.zones") as? String
            }.getOrNull().orEmpty().trim() == "1"
        }
        if (!zonesOn) return
        val left = Panel.CUTOUT_RIGHT.toFloat()
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val mid = left + (w - left) / 2f
        canvas.save()
        canvas.scale(fitX, fitY)
        zonePaint.color = 0x662E7BFF
        canvas.drawRect(left, 0f, mid, ControlCenter.EDGE, zonePaint)
        zonePaint.color = 0x6628C76F
        canvas.drawRect(mid, 0f, w, ControlCenter.EDGE, zonePaint)
        zonePaint.color = 0x66FF8A1F
        canvas.drawRect(left, h - PortalPull.EDGE, w, h, zonePaint)
        canvas.restore()
    }
    private var zonesReadAt = 0L
    private var zonesOn = false
    private val zonePaint = Paint().apply { style = Paint.Style.FILL }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        drawPullZones(canvas)
    }

    private val widgetSecondTick = Runnable { if (displayAwake) invalidate() }

    internal var previewDrawGen: Long = 0L
        private set
    internal var recordingPreviewBlur: Boolean = false
    internal var onPreviewFrameDrawn: (() -> Unit)? = null

    override fun onDraw(canvas: Canvas) {
        if (!recordingPreviewBlur) {
            previewDrawGen++
        }
        checkActiveAlarmOrTimerFocus()
        if (widgetsRenderer.tickLocalTimer(SystemClock.elapsedRealtime())) {
            onLocalTimerRinging?.invoke(true)
            focusAndWakeRingingWidget(wasRinging = false, slotKey = WidgetId.CLOCK_TIMER.name)
        }
        drawPicture(canvas)
        if (!recordingPreviewBlur) {
            scheduleNext()
            onPreviewFrameDrawn?.invoke()
            if (aod && !aodPeek && !pager.animating() && isOnEmptyTimerSetter()) {
                aodReturnPage = clockPage
                pager.goTo(clockPage, SystemClock.uptimeMillis(), AOD_FADE_MS.toFloat())
                invalidate()
            }
        }
    }

    /**
     * Whether to ask for the next frame — decided once EVERYTHING has drawn. It used to be
     * decided at the end of the scene, and on GLASS the overlays come after it: the glass
     * buttons and their glyphs, the slider, the table lights. Their animations set the flag
     * too late to count, so they ran only while something in the scene kept frames coming
     * — the spinning record, say — and a pause froze the play glyph's morph, the table
     * lights' walk and everything else mid-way until a touch drew again.
     */
    private fun scheduleNext() {
        publishMirror()
        removeCallbacks(widgetSecondTick)
        if (!aod && widgetsRenderer.hasActiveTimerTransitions(frameNowMs)) {
            animating = true
        }
        if (animating && displayAwake && !frozen(frameNowMs)) {
            // Keep smooth 60/120Hz pacing while AOD badges or clock text squeezes animate;
            // once settled, drop back to the power-saving cadence.
            if (aod && !aodPeek && !locked && !badgesBusy(frameNowMs) &&
                SystemClock.uptimeMillis() - aodSince >= AOD_POWER_SAVE_AFTER_MS
            ) {
                postInvalidateDelayed(AOD_DIM_FRAME_MS)
            } else {
                postInvalidateOnAnimation()
            }
        } else if (displayAwake && !selectorOpen &&
            (widgetsNoticing > 0.01f || widgetsFullscreenPresence > 0.01f)
        ) {
            val nowEl = SystemClock.elapsedRealtime()
            val activeExt = widgetsRenderer.resolvedTimer(nowEl)
            val extActive = activeExt.active
            val slots = widgetsRenderer.carouselSlotKeys(config, nowEl)
            val curSlot = slots.getOrNull(widgetCarouselTarget.coerceIn(0, (slots.size - 1).coerceAtLeast(0)))
            val timerVisible = config.effectiveWidgets.timer.frame.enabled &&
                (!config.effectiveWidgets.fullscreen || !config.effectiveWidgets.fullscreenCarousel ||
                    slots.isEmpty() || curSlot == WidgetId.TIMER.name)
            val extVisible = extActive &&
                (!config.effectiveWidgets.fullscreen || !config.effectiveWidgets.fullscreenCarousel ||
                    slots.isEmpty() || curSlot == WidgetId.CLOCK_TIMER.name)
            if (extVisible && activeExt.running) {
                // Exact 1-second boundary wakeup via dedicated Runnable so AOD seconds never stall.
                val rem = activeExt.remainingMs(nowEl)
                val mod = rem % 1000L
                val delay = (if (mod == 0L) 1000L else mod) + 16L
                postDelayed(widgetSecondTick, delay.coerceAtLeast(32L))
            } else if (timerVisible && widgetsRenderer.timerRuntime.running) {
                val delay = if (aod) {
                    val rem = widgetsRenderer.timerRuntime.remainingMs(nowEl, config.effectiveWidgets.timer)
                    val mod = rem % 1000L
                    (if (mod == 0L) 1000L else mod) + 16L
                } else 250L
                postDelayed(widgetSecondTick, delay.coerceAtLeast(32L))
            } else if (!aod && widgetsFullscreenPresence > 0.01f) {
                // A stationary awake widget page still needs time, charging and memory updates.
                postDelayed(widgetSecondTick, 1_000L)
            } else if (aod && widgetsFullscreenPresence > 0.01f) {
                val nowWall = System.currentTimeMillis()
                val pendingAlarm = widgetsRenderer.resolvedAlarm(config, nowWall)
                if (pendingAlarm.active && !pendingAlarm.ringing) {
                    val delay = if (pendingAlarm.triggerWallMs > nowWall) {
                        val mod = (pendingAlarm.triggerWallMs - nowWall) % 60_000L
                        (if (mod == 0L) 60_000L else mod) + 50L
                    } else {
                        60_000L - (nowWall % 60_000L) + 50L
                    }
                    postDelayed(widgetSecondTick, delay.coerceIn(1_000L, 60_050L))
                }
            }
        } else if (displayAwake && !selectorOpen && aod && !animating && !frozen(frameNowMs) &&
            config.effectiveWidgets.upcomingAlarmEnabled && config.effectiveWidgets.fullscreen
        ) {
            val nowWall = System.currentTimeMillis()
            widgetsRenderer.resolvedAlarm(config, nowWall)
            if (widgetsRenderer.hasPendingAlarmWithin(nowWall)) {
                val delay = (60_000L - (nowWall % 60_000L)) + 50L
                postDelayed(widgetSecondTick, delay.coerceIn(1_000L, 60_050L))
            }
        }
        removeCallbacks(lockExpiryTick)
        if (aod && locked && !lockExpiredSent && !lockGrabbed && lockSpringAt == 0L && displayAwake) {
            val left = (lockArmedAt + aodLockDurationMs() - SystemClock.uptimeMillis()).coerceAtLeast(16L)
            postDelayed(lockExpiryTick, left + 16L)
        }
    }

    private fun aodLockDurationMs(): Long {
        val t = com.newrearui.launcher.data.RearTimeout.ms(config.rearTimeoutSeconds)
        return if (t in 1L until AOD_LOCK_MS) t else AOD_LOCK_MS
    }

    /** The picture itself: the scene, refracted or flat, and its overlays. */
    /**
     * The panel is laid out in the 17 Pro's 904x572 and scaled to the rear display it is
     * actually on — the 17 Pro Max's is 976x596 — so nothing below needs to know which
     * phone this is. Everything inside draws in panel units; only the tube (CrtScreen)
     * and touches live in real pixels. Per axis, so the whole display is used; the two
     * ratios differ by under four per cent on the Pro Max, which no ring shows.
     */
    @Volatile
    var previewForceClock: Boolean = false

    val fitX: Float get() = if (width > 0) width / Panel.WIDTH.toFloat() else 1f
    val fitY: Float get() = if (height > 0) height / Panel.HEIGHT.toFloat() else 1f

    private val panelTouchMatrix = android.graphics.Matrix()

    /** A touch in real pixels, moved into panel units for everything that reads it. */
    fun toPanel(ev: android.view.MotionEvent) {
        if (fitX == 1f && fitY == 1f) return
        panelTouchMatrix.setScale(1f / fitX, 1f / fitY)
        ev.transform(panelTouchMatrix)
    }

    private fun drawPicture(canvas: Canvas) {
        canvas.save()
        // The lab is taller than the panel, and scaled alike on both axes: see Lab.
        if (lab != null) canvas.scale(fitX, fitX) else canvas.scale(fitX, fitY) // panel units from here on
        try {
            drawPictureInPanelUnits(canvas)
        } finally {
            canvas.restore()
        }
    }

    private fun drawPictureInPanelUnits(canvas: Canvas) {
        // Every pane this frame gets its own node — see GlassPainter.
        glassPainter.beginFrame(Panel.WIDTH, Panel.HEIGHT, fitX, if (lab != null) fitX else fitY)
        glassPainter.configure(animatedGlassStyle("_global", config.glassStyle))
        lab?.let { drawLab(canvas, it); return }
        // THE CONTROL CENTRE, over the panel blurred behind it. The panel is recorded into
        // a node of its own and drawn through a blur that deepens as the centre comes down;
        // a canvas that cannot hold a node (a software one) gets the centre without the blur.
        val ccNow = SystemClock.uptimeMillis()
        val cc = controlCenterProgress(ccNow)
        if (cc > 0.001f || ccSideAt != 0L) {
            val dimCc = if (ccSideAt != 0L && !ccSideIn) {
                (1f - (ccNow - ccSideAt).toFloat() / ControlCenterModel.SIDE_DIM_FADE_MS).coerceIn(0f, 1f)
            } else cc
            ccDim.color = ((CC_DIM * dimCc * 255).toInt().coerceIn(0, 255)) shl 24
            val recorder = canvas as? android.graphics.RecordingCanvas
            if (recorder != null && width > 0 && height > 0) {
                ccNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val inner = ccNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    drawPageAndSnap(inner)
                } finally {
                    ccNode.endRecording()
                }
                ccNode.setRenderEffect(null)
                val blur = CC_BLUR * cc
                val blurKey = if (blur > 0.5f) Math.round(blur * 2f) else 0
                if (blurKey != ccBlurCachedKey) {
                    ccBlurCachedKey = blurKey
                    ccBlurCachedEffect = if (blurKey > 0) {
                        val r = blurKey / 2f
                        android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                    } else null
                }
                ccBlurNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val blurInto = ccBlurNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    blurInto.drawRenderNode(ccNode)
                } finally {
                    ccBlurNode.endRecording()
                }
                ccBlurNode.setRenderEffect(ccBlurCachedEffect)
                // Soft-blur copy (less blur than the sheet's 22f blur, un-dimmed) so default
                // non-see-through glass still refracts vivid blurred shapes behind Control Center.
                if (!config.glassSeeThrough) {
                    val softBlur = CC_SOFT_BLUR * cc
                    val softKey = if (softBlur > 0.5f) Math.round(softBlur * 2f) else 0
                    if (softKey != ccSoftBlurCachedKey) {
                        ccSoftBlurCachedKey = softKey
                        ccSoftBlurCachedEffect = if (softKey > 0) {
                            val r = softKey / 2f
                            android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                        } else null
                    }
                    ccSoftBlurNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                    val softInto = ccSoftBlurNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                    try {
                        softInto.drawRenderNode(ccNode)
                    } finally {
                        ccSoftBlurNode.endRecording()
                    }
                    ccSoftBlurNode.setRenderEffect(ccSoftBlurCachedEffect)
                }
                // Record blurred + dimmed backdrop for the sheet behind Control Center.
                ccBackdropNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val backInto = ccBackdropNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    backInto.drawRenderNode(ccBlurNode)
                    backInto.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), ccDim)
                } finally {
                    ccBackdropNode.endRecording()
                }
                recorder.drawRenderNode(ccBackdropNode)
            } else {
                drawPageAndSnap(canvas)
                canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), ccDim)
            }
            drawControlCenter(canvas, controlCenterMotionProgress(ccNow), blurred = recorder != null)
            return
        }
        val chAlpha = chargeAlphaNow()
        if (chAlpha > 0.004f && !wakeBlackout) {
            val recorder = canvas as? android.graphics.RecordingCanvas
            if (recorder != null && width > 0 && height > 0) {
                ccNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val inner = ccNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                suppressInlineCharge = true
                suppressInlineLock = true
                try {
                    drawPageAndSnap(inner)
                } finally {
                    suppressInlineCharge = false
                    suppressInlineLock = false
                    ccNode.endRecording()
                }
                ccNode.setRenderEffect(null)
                // Form before the whole screen like the native home-screen charging animation:
                // blur the entire rear panel rapidly on arrival so the liquid rises over a blurred stage.
                val elapsedMs = if (chargeAt != 0L) (SystemClock.elapsedRealtime() - chargeAt).toFloat() else 0f
                val blurIn = if (chargeAt != 0L) Spring.unit((elapsedMs / 170f).coerceIn(0f, 1f)) else 1f
                val blur = CC_BLUR * minOf(1f, chAlpha * 1.15f) * maxOf(chAlpha, blurIn)
                val blurKey = if (blur > 0.5f) Math.round(blur * 2f) else 0
                if (blurKey != ccBlurCachedKey) {
                    ccBlurCachedKey = blurKey
                    ccBlurCachedEffect = if (blurKey > 0) {
                        val r = blurKey / 2f
                        android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                    } else null
                }
                ccBlurNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val blurInto = ccBlurNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    blurInto.drawRenderNode(ccNode)
                } finally {
                    ccBlurNode.endRecording()
                }
                ccBlurNode.setRenderEffect(ccBlurCachedEffect)
                recorder.drawRenderNode(ccBlurNode)
                // Record the charging animation crystal clear, then apply continuous 2-pass
                // progressive Gaussian blur ONLY toward the 2 camera lenses on the left edge.
                alphaChargeOverlayNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val fgCanvas = alphaChargeOverlayNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    drawCharge(fgCanvas)
                } finally {
                    alphaChargeOverlayNode.endRecording()
                }
                alphaChargeOverlayNode.setRenderEffect(null)

                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    val camEnd = Panel.CUTOUT_RIGHT.toFloat() + 18f
                    if (cachedChargeProgBlurEffect == null) {
                        val hS = chargeProgBlurHShader
                        hS.setFloatUniform("leftStart", camEnd)
                        hS.setFloatUniform("leftBand", camEnd)
                        hS.setFloatUniform("leftMaxRadius", 26f)
                        val vS = chargeProgBlurVShader
                        vS.setFloatUniform("leftStart", camEnd)
                        vS.setFloatUniform("leftBand", camEnd)
                        vS.setFloatUniform("leftMaxRadius", 26f)
                        cachedChargeProgBlurEffect = android.graphics.RenderEffect.createChainEffect(
                            android.graphics.RenderEffect.createRuntimeShaderEffect(vS, "content"),
                            android.graphics.RenderEffect.createRuntimeShaderEffect(hS, "content"),
                        )
                    }
                    alphaChargeProgBlurNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                    val pRec = alphaChargeProgBlurNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                    try {
                        pRec.drawRenderNode(alphaChargeOverlayNode)
                    } finally {
                        alphaChargeProgBlurNode.endRecording()
                    }
                    alphaChargeProgBlurNode.setRenderEffect(cachedChargeProgBlurEffect)
                    recorder.drawRenderNode(alphaChargeProgBlurNode)
                } else {
                    recorder.drawRenderNode(alphaChargeOverlayNode)
                }
                val chLockNow = SystemClock.uptimeMillis()
                val chLockAmt = lockSwap(chLockNow)
                val chSliderShown = !(aod && !aodPeek && !aodSliderShown)
                if (chSliderShown && chLockAmt * sleepSliderAlpha.coerceIn(0f, 1f) > 0.004f) {
                    drawLockOverlay(canvas)
                }
                return
            }
        }
        val lockNow = SystemClock.uptimeMillis()
        val bloom = IdleMotion.bloom(lockNow, bloomStart)
        val lockAmt = lockSwap(lockNow)
        val sliderShownNow = !(aod && !aodPeek && !aodSliderShown)
        val lockVis = if (sliderShownNow) lockAmt * sleepSliderAlpha.coerceIn(0f, 1f) else 0f
        if (lockVis > 0.004f || bloom >= 0f) {
            frameNowMs = SystemClock.uptimeMillis()
            val recorder = canvas as? android.graphics.RecordingCanvas
            val dimAlpha = (255 * LOCK_WAKE_DIM * lockVis).toInt().coerceIn(0, 255)
            if (recorder != null && width > 0 && height > 0) {
                ccNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val inner = ccNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                suppressInlineLock = true
                try {
                    drawPageAndSnap(inner)
                } finally {
                    suppressInlineLock = false
                    ccNode.endRecording()
                }
                ccNode.setRenderEffect(null)
                val blur = CC_BLUR * 1.45f * (if (bloom >= 0f) 1f else lockVis)
                val blurKey = if (blur > 0.5f) Math.round(blur * 2f) else 0
                if (blurKey != ccBlurCachedKey) {
                    ccBlurCachedKey = blurKey
                    ccBlurCachedEffect = if (blurKey > 0) {
                        val r = blurKey / 2f
                        android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                    } else null
                }
                ccBlurNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val blurInto = ccBlurNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    blurInto.drawRenderNode(ccNode)
                } finally {
                    ccBlurNode.endRecording()
                }
                ccBlurNode.setRenderEffect(ccBlurCachedEffect)

                val wF = Panel.WIDTH.toFloat()
                val hF = Panel.HEIGHT.toFloat()
                val region = markRegion()
                val sliderSlideY = -(1f - lockAmt) * (region.height() + LOCK_BAND_SLOP)
                ccDim.color = dimAlpha shl 24
                ccBackdropNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val backInto = ccBackdropNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    backInto.drawRenderNode(ccNode)
                    if (blurKey > 0) {
                        val bLayer = backInto.saveLayer(0f, 0f, wF, hF, null)
                        backInto.drawRenderNode(ccBlurNode)
                        val radius = region.height() / 2f
                        // Use one equal falloff all around the capsule (top and sides alike),
                        // bounded by the narrowest horizontal clearance to the cutout or right edge.
                        val feather = minOf(
                            region.height() * 0.90f,
                            (LockSlider.left() - Panel.CUTOUT_RIGHT).coerceAtLeast(12f),
                            (Panel.WIDTH - LockSlider.right()).coerceAtLeast(12f),
                        )
                        // Expand the original capsule from its resting position as the thumb leaves.
                        val spread = IdleMotion.spread(bloom) * hF
                        val lift = if (bloom >= 0f) -0.24f * spread else sliderSlideY
                        lockBlurMask.setFloatUniform("opacity", bloomHaloOpacity(bloomStart, bloom))
                        lockBlurMask.setFloatUniform("density", IdleMotion.density(bloom))
                        lockBlurMask.setFloatUniform("light", 0f)
                        lockBlurMask.setFloatUniform(
                            "track", LockSlider.left() + radius, LockSlider.right() - radius,
                            region.centerY() + lift, radius + feather + 0.78f * spread,
                        )
                        alphaChargeMaskPaint.shader = lockBlurMask
                        backInto.drawRect(0f, 0f, wF, hF, alphaChargeMaskPaint)
                        alphaChargeMaskPaint.shader = null
                        val light = IdleMotion.light(bloom)
                        if (light > 0f) {
                            // Tint only the existing masked falloff, with no independent moving edge.
                            lockBlurMask.setFloatUniform("light", light)
                            lockEdgePaint.shader = lockBlurMask
                            backInto.drawRect(0f, 0f, wF, hF, lockEdgePaint)
                            lockEdgePaint.shader = null
                        }
                        backInto.restoreToCount(bLayer)
                    }
                    backInto.drawRect(0f, 0f, wF, hF, ccDim)
                } finally {
                    ccBackdropNode.endRecording()
                }
                recorder.drawRenderNode(ccBackdropNode)
                val prevBackdrop = paneBackdrop
                paneBackdrop = ccBackdropNode
                try {
                    drawLockOverlay(canvas)
                } finally {
                    paneBackdrop = prevBackdrop
                }
            } else {
                suppressInlineLock = true
                try {
                    drawPageAndSnap(canvas)
                } finally {
                    suppressInlineLock = false
                }
                ccDim.color = dimAlpha shl 24
                canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), ccDim)
                drawLockOverlay(canvas)
            }
            if (bloom >= 0f) animating = true
            return
        }
        drawPageAndSnap(canvas)
    }

    private val snapPageNode = android.graphics.RenderNode("page-under-snap")

    /**
     * THE CLOCK PAGE GOES DOWN AS MAGIC SNAP COMES DOWN, the two moving as one — a page turned,
     * as between any two of the back's pages, not a sheet laid over a page standing still (the
     * owner, 2026-11-19: "it currently doesn't have any transition"). The page is drawn as one
     * picture, its glass and all, and that picture moved: its overlays place themselves outright
     * (drawPendingOver), so moving the canvas under them would leave them behind.
     */
    private fun drawPageAndSnap(canvas: Canvas) {
        // Always advance the frame clock before checking selectorOpenProgress so closing/swiping
        // animations keep ticking even when skipping the live scene underneath.
        val now = SystemClock.uptimeMillis()
        frameNowMs = now
        if (selectorFirstFramePending) {
            // Record the full-size card before starting the timer so setup cannot skip zoom frames.
            selectorFirstFramePending = false
            drawMainScreenSelector(canvas, 0f)
            selectorOpenAt = SystemClock.uptimeMillis()
            animating = true
            return
        }
        val openP = selectorOpenProgress(now)
        if (openP <= 0f) {
            drawPanelPicture(canvas)
        } else {
            animating = false
            drawMainScreenSelector(canvas, openP)
        }
        drawRearToast(canvas)
        // drawFrame resets animating at the start of the panel picture; the control
        // centre's settle is drawn after that, so restore its next-frame request here.
        if (controlCenterAnimating(frameNowMs)) animating = true
        // Recording a clock preview can reset the scene's animation flag.
        if (selectorOpenAt != 0L || (selectorOpen && selectorAt != 0L)) animating = true
    }

    /** The panel itself, everything but the control centre. */
    private fun drawPanelPicture(canvas: Canvas) {
        weatherCameraButton = null
        pendingButtons.clear()
        pendingRings.clear()
        ringShapes.clear()
        pendingOver.clear()
        pendingClock.clear()
        val recorder = canvas as? android.graphics.RecordingCanvas
        if (config.theme.isGlass && recorder != null && width > 0 && height > 0) {
            // POSITION, not just size. beginRecording says how big the display list is;
            // setPosition says where it goes. Without it the node has empty bounds and
            // draws nothing at all — the panel came up as two notification cards floating
            // on black, with the readout recorded perfectly and placed nowhere.
            sceneNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val scene = sceneNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            recordingScene = true
            // Asked before the frame's clock is read, so a frame late at either end: both ends
            // are drawn right whichever way it was recorded.
            // INTO ALWAYS-ON AND OUT OF IT THE GROUND DOES NOT SLIDE EITHER, but it is not taken
            // apart: there it is on its way to black with its band's veil behind the clock, and
            // the page draws over a ground it takes to be under it (apart, that gave "all sorts of
            // artifacts", and a black hole where the clock had been — the owner, 2026-11-11). The
            // page stays whole where it is, and the live activities' ground goes from over all
            // of it: one ground turning into the other, in place (drawPanelPicture, below).
            val dimming = aod || aodFade(frameNowMs) > 0.001f
            val apart = awayIn() > 0.001f && !dimming
            groundApart = apart
            try {
                drawFrame(scene, overlays = false)
            } finally {
                groundApart = false
                recordingScene = false
                sceneNode.endRecording()
            }
            // THE PAGE GOES OUT TO THE LEFT AS THE LIVE ACTIVITIES' PANEL COMES IN FROM THE RIGHT,
            // the two side by side (the owner, 2026-11-11: not the panel sliding over a page that
            // stays where it is).
            val shift = liveShift()
            val drop = snapDrop()
            if (shift <= 0f && drop <= 0f) {
                clockStartsSeen = false
                dialStartSeen = false
                if (apart) recorder.drawRenderNode(baseNode)
                recorder.drawRenderNode(sceneNode)
                drawOverlays(canvas)
                // The clock's figures, where they stand now: where they set off from if the page goes.
                clockStartsValid = clockStartsSeen
                dialStartValid = dialStartSeen
                drawLivePanel(canvas)
                return
            }
            // THE PAGE AS ONE PICTURE, moved as one. Its overlays are drawn at panel coordinates
            // via o.matrix inside pageNode, so moving the canvas under them in an outer pass would
            // leave them behind unless they are recorded into pageNode together.
            pageNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            if (apart) {
                apartNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val both = apartNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    drawGroundApart(both)
                    both.drawRenderNode(sceneNode)
                } finally {
                    apartNode.endRecording()
                }
            }
            val page = pageNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            try {
                page.drawRenderNode(sceneNode)
                if (apart) { sceneOver = apartNode; paneBackdrop = apartNode }
                drawOverlays(page)
            } finally {
                sceneOver = null
                paneBackdrop = sceneNode
                pageNode.endRecording()
            }
            // And with the live activities' panel beside it, one picture again: what the clock's
            // glass bends as it crosses from the one to the other.
            underNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val under = underNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            try {
                // THE GROUND DOES NOT SLIDE (the owner, 2026-11-11): the page's stays where it is and
                // the live activities' comes up through it, as far as the panel is in; what stands
                // on the two slides over that.
                if (dimming) {
                    // The page whole and where it is; the panel's ground over all of it, as much
                    // as the panel is in; the cards sliding on that.
                    under.drawRenderNode(pageNode)
                    drawLivePanel(under, part = LivePart.GROUND)
                    // Rear Moments too: into always-on and out of it, it was not drawn at all here —
                    // gone at once going in, and back only after everything else coming out.
                    snap.ground(under, frameNowMs)
                    drawLivePanel(under, part = LivePart.CARDS)
                    snap.cards(under, frameNowMs)
                } else {
                    if (apart) {
                        under.drawRenderNode(baseNode)
                        drawLivePanel(under, part = LivePart.GROUND)
                        snap.ground(under, frameNowMs)
                    }
                    drawPageAway(under, shift, drop)
                    drawLivePanel(under, part = if (apart) LivePart.CARDS else LivePart.ALL)
                    snap.cards(under, frameNowMs)
                }
            } finally {
                underNode.endRecording()
            }
            recorder.drawRenderNode(underNode)
            drawLiveClock(canvas, underNode)
            return
        }
        val shift = liveShift()
        val drop = snapDrop()
        if ((shift > 0f || drop > 0f) && recorder != null && width > 0 && height > 0) {
            // ORIGINAL, AS GLASS DOES IT (the owner, 2026-11-15: "they should have the same
            // behaviour"). The ground does not slide: the page goes out over it and the live
            // activities' ground comes up through it. Into always-on and out of it the page
            // stays whole where it is, the panel's ground going from over all of it. And the
            // page's own clock is carried across, not left to slide off with the page.
            val dimming = aod || aodFade(frameNowMs) > 0.001f
            pageNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val page = pageNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            groundApart = !dimming
            carryClock = true
            try {
                drawFrame(page, overlays = true)
            } finally {
                groundApart = false
                carryClock = false
                pageNode.endRecording()
            }
            if (dimming) {
                recorder.drawRenderNode(pageNode)
                drawLivePanel(canvas, part = LivePart.GROUND)
                snap.ground(canvas, frameNowMs)
            } else {
                drawWeatheredGround(canvas)
                drawLivePanel(canvas, part = LivePart.GROUND)
                snap.ground(canvas, frameNowMs)
                drawPageAway(recorder, shift, drop)
            }
            drawLivePanel(canvas, part = LivePart.CARDS)
            snap.cards(canvas, frameNowMs)
            drawLiveClock(canvas, null)
            return
        }
        val away = shift > 0f || drop > 0f
        if (away) { canvas.save(); canvas.translate(-shift, drop) }
        if (!away) { clockStartsSeen = false; dialStartSeen = false }
        drawFrame(canvas, overlays = true)
        if (away) canvas.restore() else { clockStartsValid = clockStartsSeen; dialStartValid = dialStartSeen }
        drawLivePanel(canvas)
        snap.ground(canvas, frameNowMs)
        snap.cards(canvas, frameNowMs)
        drawLiveClock(canvas, null)
    }

    /**
     * The page's picture ([pageNode]) gone off for a panel: left by [shift] for the live
     * activities', down by [drop] for Rear Moments.
     *
     * THE RINGS ROUND THE CAMERAS ARE NEVER SWIPED AWAY (the owner, 2026-11-19): going down for
     * Rear Moments, what stands beside the lenses stays where it is and fades by how far the panel
     * has come, and only what is right of them goes down.
     */
    private fun drawPageAway(canvas: android.graphics.RecordingCanvas, shift: Float, drop: Float) {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        if (drop <= 0f) {
            canvas.save()
            canvas.translate(-shift, 0f)
            canvas.drawRenderNode(pageNode)
            canvas.restore()
            return
        }
        // ONLY THE RINGS' OWN BANDS stay — not everything beside the lenses, which kept whatever
        // of the page reached in there standing too, cut off at a line (tried first; the owner:
        // "the approach was wrong"). Each band, a little over its width for its thumb, is cut out
        // of the page that goes down, and drawn where it is, fading.
        ringBands.rewind()
        for (r in ringShapes) {
            val half = r[3] / 2f + RING_KEEP
            ringBands.addCircle(r[0], r[1], r[2] + half, android.graphics.Path.Direction.CW)
            ringBands.addCircle(r[0], r[1], (r[2] - half).coerceAtLeast(0f), android.graphics.Path.Direction.CCW)
        }
        val keep = (1f - drop / h).coerceIn(0f, 1f)
        if (!ringBands.isEmpty && keep > 0.004f) {
            val layer = canvas.saveLayerAlpha(0f, 0f, w, h, (255 * keep).toInt())
            canvas.clipPath(ringBands)
            canvas.drawRenderNode(pageNode)
            canvas.restoreToCount(layer)
        }
        canvas.save()
        canvas.translate(-shift, drop)
        // Cut out where the bands stand ON THE PAGE, which goes down with it: in the page's own space.
        if (!ringBands.isEmpty) canvas.clipOutPath(ringBands)
        canvas.drawRenderNode(pageNode)
        canvas.restore()
    }

    private val pageNode = android.graphics.RenderNode("page")
    private val underNode = android.graphics.RenderNode("page-and-live")

    /** How far the page has gone out to the left for the live activities' panel, in panel units. */
    private val LIVE_GROUND_PLAIN = 0xFFEEEEEE.toInt()

    private fun liveShift(): Float = liveIn() * Panel.WIDTH

    /**
     * MAGIC SNAP COMES IN AS THE LIVE ACTIVITIES' PANEL DOES (the owner, 2026-11-19: "like the live
     * activities where the background changes like that, and the clock transforms"): the ground
     * does not slide — the panel's comes up through the page's where it is; the page goes off
     * (down, as that one goes left); the clock is carried from its place on the page to the
     * panel's top right; and what is on the panel slides in. So everything that asked "how far
     * is the live panel in" for the page, the ground and the clock asks [awayIn]: how far the
     * page has gone for EITHER panel.
     */
    private fun snapIn(): Float = snap.shown(frameNowMs)
    private fun snapDrop(): Float = snapIn() * Panel.HEIGHT
    private fun awayIn(): Float = maxOf(liveIn(), snapIn())
    /** The ink on the panel the page has gone for: Rear Moments's is white (its grounds are dark); the live one's is by its ground. */
    private fun awayInkAt(l: Float, r: Float, y: Float): Int = if (snapIn() > liveIn()) (snap.lightAt(l, r, y)?.let { liveInk(it) } ?: 0xFFFFFF) else liveInkAt(l, r, y)

    /**
     * How far in the live activities' panel shows, 0 to 1: as far as it has been slid, while it
     * may show at all (liveOn) — and eased away and back as that comes and goes (always-on, the
     * slider), so it is put aside and brought back, not dropped.
     */
    private fun liveIn(): Float {
        if (!liveSwitched) return 0f
        val may = ease("live:may", if (liveOn()) 1f else 0f, AOD_FADE_MS.toFloat())
        if (may > 0.001f && may < 0.999f) animating = true
        // GOING TO ALWAYS-ON, IT LEAVES AS THE CLOCK PAGE ARRIVES, not by a clock of its own. From
        // the media page the clock page is two pages off: the panel was gone before that page
        // was in sight, so the clock slid off with the panel and came back down with the page
        // (the owner, 2026-11-11). Held in while the page is still a whole page away, then out
        // by as much as it has come: the clock goes straight from the panel to its place.
        val held = if (aod && pager.animating()) (clockPageAway / Panel.HEIGHT).coerceIn(0f, 1f) else 0f
        return side.position(frameNowMs) * maxOf(may, held)
    }

    /**
     * The condensation, on the same glass as the drops.
     *
     * Drawn by drawWeatheredGround immediately after the water, so the two are one surface
     * and everything on the panel is in front of both. It needs no backdrop of its own:
     * mist is white with holes in it, so the shader paints its own alpha.
     */
    /**
     * Where the cameras are, for the water to go round.
     *
     * The ring layout's centres ARE the lens centres — that is what the calibration
     * measured — and the lens radius is the measured one, not the ring's: the ring is
     * drawn around the lens, and the drops ride it. Not drifted with the readout,
     * because the cameras do not drift; they are the one thing on this panel that is
     * exactly where it is.
     */
    private fun setLenses(shader: android.graphics.RuntimeShader) {
        val lay = config.effectiveRingLayout
        val r = PanelGeometry.LENS_RADIUS
        shader.setFloatUniform("lensA", lay.cx.toFloat(), lay.cyFirst.toFloat(), r)
        shader.setFloatUniform("lensB", lay.cx.toFloat(), lay.cySecond.toFloat(), r)
    }

    private fun drawMist(canvas: Canvas, keep: Float = 1f) {
        val mode = weatherMode()
        if ((mode != Weather.RAIN && mode != Weather.STORM) || width <= 0 || height <= 0 || keep <= 0.001f) return
        val shader = Weather.mist
        shader.setFloatUniform("flash", stormFlash())
        shader.setFloatUniform("size", Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        shader.setFloatUniform("mode", 0f)
        shader.setFloatUniform("amount", Weather.AMOUNT)
        setLenses(shader)
        shader.setFloatUniform(
            "time", (frameNowMs % (Weather.PERIOD_S * 1000L).toLong()) / 1000f,
        )
        mistPaint.shader = shader
        mistPaint.alpha = (255 * keep).toInt()
        panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        canvas.drawRect(panelRect, mistPaint)
        mistPaint.alpha = 255
    }

    private val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The storm's lightning now, or nothing in any other weather. See Lightning. */
    private fun stormFlash(): Float =
        if (weatherMode() == Weather.STORM) Lightning.flash(System.currentTimeMillis()) else 0f

    /** The panel behind the panes, so they have something to bend. */
    private val sceneNode = android.graphics.RenderNode("panel")

    // ---- the glass lab ----

    /**
     * Glass settings' editor: the background alone, a strip from black through the greys to
     * white under it ([STRIP] of the panel's height), and one round piece of glass, at
     * ([cx], [cy]) in panel units, to move over both — drawn by this view's own glass, with
     * the style the editor is trying, so what it shows is what the back will. Null on the
     * back and in the preview.
     */
    class Lab(var cx: Float, var cy: Float) {
        companion object {
            const val STRIP = 0.5f
            const val RADIUS = 78f
            /** The lab's height, in panel units: the panel and the strip under it. */
            val HEIGHT = Panel.HEIGHT * (1f + STRIP)

            /**
             * The strip: black, grey and white in three plain zones with short switches
             * between them, so each of the three fixed pieces ([SHARDS], across the strip)
             * sits on one brightness rather than on a slope.
             */
            val STOPS = floatArrayOf(0f, 0.38f, 0.42f, 0.58f, 0.62f, 1f)
            val GREYS = floatArrayOf(0f, 0f, 0.5f, 0.5f, 1f, 1f)
            val SHARDS = floatArrayOf(0.19f, 0.5f, 0.81f)
            const val SHARD_RADIUS = 62f

            /** The strip's brightness at [x], 0 to 1 across. */
            fun grey(x: Float): Float {
                val t = x.coerceIn(0f, 1f)
                for (i in 1 until STOPS.size) if (t <= STOPS[i]) {
                    val f = (t - STOPS[i - 1]) / (STOPS[i] - STOPS[i - 1])
                    return GREYS[i - 1] + (GREYS[i] - GREYS[i - 1]) * f
                }
                return 1f
            }
        }
    }

    var lab: Lab? = null
        set(value) { field = value; invalidate() }

    /** While the lab draws: the brightness behind a rect, or behind everything for null. */
    private var labLuminance: ((android.graphics.RectF?) -> Float)? = null
    private val stripPaint = Paint()
    private val labRect = android.graphics.RectF()

    private fun drawLab(canvas: Canvas, lab: Lab) {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return
        frameNowMs = SystemClock.uptimeMillis()
        animating = false
        parallaxDx = 0f
        parallaxDy = 0f
        tickSilk()
        val w = Panel.WIDTH
        val h = Panel.HEIGHT
        val total = Lab.HEIGHT.toInt()
        groundColor = colorFor("bg", config.background or (0xFF shl 24))
        sceneNode.setPosition(0, 0, w, total)
        val scene = sceneNode.beginRecording(w, total)
        recordingScene = true
        try {
            scene.save()
            scene.clipRect(0f, 0f, w.toFloat(), h.toFloat())
            scene.drawColor(groundColor)
            drawBackdrop(scene)
            scene.restore()
            // Black, grey, white: three brightnesses the glass can sit on. See Lab.STOPS.
            stripPaint.shader = android.graphics.LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                IntArray(Lab.GREYS.size) { val g = (Lab.GREYS[it] * 255f).toInt(); (0xFF shl 24) or (g shl 16) or (g shl 8) or g },
                Lab.STOPS, android.graphics.Shader.TileMode.CLAMP,
            )
            scene.drawRect(0f, h.toFloat(), w.toFloat(), total.toFloat(), stripPaint)
        } finally {
            recordingScene = false
            sceneNode.endRecording()
        }
        recorder.drawRenderNode(sceneNode)
        paneBackdrop = sceneNode
        refreshLuminance()
        val mean = lumCells.average().toFloat() / (1f + Lab.STRIP) + 0.5f * Lab.STRIP / (1f + Lab.STRIP)
        labLuminance = { rect ->
            when {
                rect == null -> mean
                // Over the strip: its grey at the piece's middle.
                rect.centerY() > h -> Lab.grey(rect.centerX() / w)
                else -> GlassLuminance.average(
                    lumCells, rect.left, rect.top, rect.right, minOf(rect.bottom, h.toFloat()),
                    w.toFloat(), h.toFloat(),
                )
            }
        }
        try {
            // A piece fixed on each of the strip's three zones, to see them side by side…
            val sr = Lab.SHARD_RADIUS
            val sy = h + (total - h) / 2f
            for (at in Lab.SHARDS) {
                labRect.set(at * w - sr, sy - sr, at * w + sr, sy + sr)
                drawGlassPane(canvas, labRect, sr)
            }
            // …and the one under the finger, to try anywhere.
            val r = Lab.RADIUS
            labRect.set(lab.cx - r, lab.cy - r, lab.cx + r, lab.cy + r)
            drawGlassPane(canvas, labRect, r)
        } finally {
            labLuminance = null
        }
    }

    /**
     * Just the ground and the picture on it, for panes that sit UNDER the readout.
     *
     * The overlay panes bend the finished panel, which is what makes them look like glass
     * lying on top of it. A card behind the readout cannot do that — it would be drawn
     * over the very content it is supposed to be under — so it bends the only thing that
     * exists before the readout does.
     */
    private val groundNode = android.graphics.RenderNode("ground")
    private val baseNode = android.graphics.RenderNode("ground-base")
    private val vinylNode = android.graphics.RenderNode("ground-record")
    /** This frame's page is recorded without its ground: drawn under it by whoever moves the page (drawPanelPicture). */
    private var groundApart = false

    /** The ground's colour, held between being worked out and being drawn. */
    private var groundColor = 0

    /** This view's panes: their node pool and lenses. See GlassPainter. */
    private val glassPainter = GlassPainter()

    /** Whether the scene is mid-recording, and therefore not something to sample. */
    private var recordingScene = false

    /**
     * The three things drawn over the panel rather than in it.
     *
     * Held out of the scene deliberately: they are the glass, and glass cannot be part of
     * what it refracts. Everything else — including the ambient mascot — stays in the
     * scene and is therefore something the panes can bend, which is the point.
     */
    private fun drawOverlays(canvas: Canvas) {
        val recorder = canvas as? android.graphics.RecordingCanvas
        if (recorder == null || !config.theme.isGlass || !sceneNode.hasDisplayList()) {
            swept(canvas) { drawPendingRings(it) }
            swept(canvas) { drawPendingOver(it) }
            swept(canvas) { drawPendingButtons(it) }
            drawAodVeil(canvas)
            if (!wakeBlackout) {
                drawNoticeGlow(canvas)
                drawAodBadges(canvas)
            }
            drawLockOverlay(canvas)
            if (wakeBlackoutAlpha(frameNowMs) <= 0f) drawAodSliderVeil(canvas)
            drawNotice(canvas, noticeSlideHeld, SystemClock.elapsedRealtime())
            drawCharge(canvas)
            return
        }

        // PANES STACK, RATHER THAN EACH REPLACING WHAT IS UNDER IT.
        //
        // Every pane bends a backdrop, and if that backdrop is always the bare scene then
        // a pane drawn over another shows the scene where the first one is — which erases
        // it exactly where they overlap. Not a limitation of the effect: a limitation of
        // handing every pane the same backdrop.
        //
        // So the backdrop accumulates. Each overlay is recorded into a node holding
        // everything before it, and the next one bends THAT. A pane can never sample the
        // node it is being recorded into — that is the cycle from before — but it can
        // sample the one behind, which is all it needs.
        // ONLY WHAT IS ACTUALLY THERE, and only what actually has something stacked on
        // top of it. The chain used to be built unconditionally, four layers deep, every
        // frame — so a panel showing nothing but its transport buttons still recorded
        // three full-panel nodes for a lock, a notice and a charger that were not on
        // screen. That is not free: a pane's shader resolves its backdrop through every
        // layer above the one it samples, so depth is multiplied by the fifteen panes
        // that sample it. Most frames need no chain at all.
        val active = overlayGroups
        active.clear()
        // Rings first, so a button crossing one is glass over glass in that order rather
        // than the other way round.
        if (pendingRings.isNotEmpty()) active.add(GROUP_RINGS)
        // Straight after the bands, so a ring's own label is legible on top of it.
        if (pendingOver.isNotEmpty()) active.add(GROUP_OVER)
        if (pendingButtons.isNotEmpty()) active.add(GROUP_BUTTONS)
        val hasSmallWidgets = !config.effectiveWidgets.fullscreen && widgetsNoticing > 0.004f &&
            widgetsRenderer.hasActiveWidgets(config, frameNowMs, aodFade(frameNowMs))
        val hasFullscreenWidgets = config.effectiveWidgets.fullscreen && widgetsFullscreenPresence > 0.004f
        if (hasSmallWidgets || hasFullscreenWidgets) {
            active.add(GROUP_WIDGETS)
        }
        // The lock group also carries the always-on veil and the table lights, which
        // show without any slider: in always-on the slider is always up, which hid
        // that the group never came on for the lights alone on a plain page.
        if (lockSwap(frameNowMs) > 0.001f ||
            aod || (aodUntil != 0L && frameNowMs - aodUntil < AOD_FADE_MS)
        ) active.add(GROUP_LOCK)
        if (noticeSlideHeld > 0.001f) active.add(GROUP_NOTICE)
        if (chargeAt != 0L) active.add(GROUP_CHARGE)
        if (active.isEmpty()) return

        // Every group but the last goes into a layer, because something is going to be
        // drawn over it and has to be able to bend it. The last one has nothing above it,
        // so it draws straight onto the canvas over the scene that is already there.
        var backdrop = sceneBack
        for (i in 0 until active.size - 1) {
            val group = active[i]
            backdrop = layered(backdrop) { c -> drawOverlayGroup(group, c) }
        }
        if (backdrop !== sceneBack) recorder.drawRenderNode(backdrop)
        paneBackdrop = backdrop
        try {
            drawOverlayGroup(active[active.size - 1], canvas)
        } finally {
            paneBackdrop = sceneBack
        }
    }

    private val perWidgetFaceCache = HashMap<Pair<com.newrearui.launcher.data.PanelTheme, com.newrearui.launcher.data.PanelFont?>, PanelType.Face>(4)

    private fun resolveWidgetFaceFor(widgetFont: com.newrearui.launcher.data.PanelFont?): PanelType.Face {
        val effFont = widgetFont ?: config.effectiveWidgets.font ?: config.font
        val key = config.theme to effFont
        perWidgetFaceCache[key]?.let { return it }
        if (perWidgetFaceCache.size > 16) perWidgetFaceCache.clear()
        return PanelType.face(resources, config.theme, effFont).also {
            perWidgetFaceCache[key] = it
        }
    }

    private fun resolveWidgetFace(): PanelType.Face = resolveWidgetFaceFor(null)

    private fun widgetPullAlpha(p: Float): Float =
        Tween.easeInOut(((p - 0.10f) / 0.80f).coerceIn(0f, 1f))

    private fun widgetPullLift(p: Float): Float =
        (1f - p) * 184f

    private fun widgetPullScale(p: Float): Float =
        (0.90f + 0.10f * p).coerceIn(0.86f, 1.035f)

    private fun drawRearWidgets(canvas: Canvas) {
        val fullscreen = config.effectiveWidgets.fullscreen
        val presence = if (fullscreen) widgetsFullscreenPresence else widgetsNoticing
        if (presence <= 0.004f) return
        val nonFullscreenFade = if (!fullscreen) (1f - wakeBlackoutAlpha(frameNowMs)).coerceIn(0f, 1f) else 1f
        if (!fullscreen && nonFullscreenFade <= 0.004f) return
        val fullscreenAlpha = if (fullscreen) widgetPullAlpha(presence) else presence * nonFullscreenFade
        if (fullscreenAlpha <= 0.004f) return
        canvas.save()
        val tx = if (fullscreen) 0f else widgetsDx
        val ty = if (fullscreen) widgetPullLift(presence) else widgetsDy
        canvas.translate(tx, ty)
        if (fullscreen && kotlin.math.abs(presence - 1f) > 0.0005f) {
            val s = widgetPullScale(presence)
            canvas.scale(s, s, (Panel.CUTOUT_RIGHT + Panel.WIDTH) * 0.5f, Panel.HEIGHT * 0.5f)
        }
        val activeCarousel = if (fullscreen && config.effectiveWidgets.fullscreenCarousel) {
            currentWidgetCarousel(frameNowMs)
        } else 0f
        val topBarActive = !fullscreen && (config.analogClock || config.infoDateOn || config.infoBatteryOn(readoutGone))
        val squeeze = if (fullscreen) aodBadgeSqueezeAmount() else 0f
        widgetsRenderer.draw(
            canvas = canvas,
            config = config,
            typeface = extrasDate.typeface ?: label.typeface,
            weather = shownWeather(),
            pageAlpha = fullscreenAlpha,
            aodBlend = backdropFade(frameNowMs),
            nowMs = frameNowMs,
            fullscreen = fullscreen,
            carouselFloat = activeCarousel,
            face = resolveWidgetFace(),
            topClearance = if (topBarActive) ANALOG_ROW_BASELINE + ROW_CARD_PAD_Y + 8f else 0f,
            screenCornerRadius = cornerRadius(),
            leftInset = if (fullscreen) cameraWidgetLeftInset(squeeze) else 0f,
            topInset = if (fullscreen) aodWidgetTopInset(WidgetLayout.SAFE_TOP, squeeze) else 0f,
            bottomInset = if (fullscreen) aodWidgetBottomInset(WidgetLayout.SAFE_BOTTOM, squeeze) else 0f,
            panelAspect = if (fitY > 0f && lab == null) fitX / fitY else 1f,
            faceResolver = ::resolveWidgetFaceFor,
            drawWeatherAccessory = { accessoryCanvas, slideX, slotAlpha, recordHit ->
                val weatherCfg = config.effectiveWidgets.weather
                if (fullscreen && weatherCfg.frame.enabled && weatherCfg.showCameraButton &&
                    config.activeMainScreen != PanelConfig.MAIN_SCREEN_WEATHER && !ambient
                ) {
                    val camAlpha = (slotAlpha * (1f - backdropFade(frameNowMs))).coerceIn(0f, 1f)
                    if (camAlpha > 0.004f) {
                        drawWeatherCameraButton(
                            accessoryCanvas,
                            dx = tx + slideX,
                            dy = ty,
                            alpha = camAlpha,
                            recordHit = recordHit && presence >= 0.5f && !aod,
                        )
                    } else if (recordHit && presence >= 0.5f) {
                        weatherCameraButton = null
                    }
                }
            },
            preserveWeatherPillBounds = !fullscreen && config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER,
        ) { c, rect, radius, tint, rim ->
            // Obey the global GlassStyle, glassOnWidgets toggle, and per-element WIDGETS override.
            if (config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.WIDGETS, config.glassOnWidgets)) {
                withGlassOverride(com.newrearui.launcher.data.GlassElementKey.WIDGETS) {
                    drawGlassPane(c, rect, radius, tint = tint, rim = rim, styled = currentGlassStyle() != null)
                }
            } else {
                false
            }
        }
        canvas.restore()
    }

    /** [draw], minus whatever the ripple has already taken. See [sweepFront]. */
    private inline fun swept(canvas: Canvas, draw: (Canvas) -> Unit) {
        val front = sweepFront
        if (front == null) {
            draw(canvas)
            return
        }
        canvas.save()
        canvas.clipOutPath(front)
        try {
            draw(canvas)
        } finally {
            canvas.restore()
        }
    }

    private fun drawOverlayGroup(group: Int, canvas: Canvas) {
        when (group) {
            GROUP_RINGS -> swept(canvas) { drawPendingRings(it) }
            GROUP_OVER -> swept(canvas) { drawPendingOver(it) }
            GROUP_BUTTONS -> swept(canvas) { drawPendingButtons(it) }
            GROUP_WIDGETS -> swept(canvas) { drawRearWidgets(it) }
            GROUP_LOCK -> {
                drawAodVeil(canvas)
                if (!wakeBlackout) {
                    drawNoticeGlow(canvas)
                    drawAodBadges(canvas)
                }
                drawLockOverlay(canvas)
                if (wakeBlackoutAlpha(frameNowMs) <= 0f) drawAodSliderVeil(canvas)
            }
            GROUP_NOTICE -> drawNotice(canvas, noticeSlideHeld, SystemClock.elapsedRealtime())
            else -> drawCharge(canvas)
        }
    }

    /**
     * The ripple's leading edge this frame, or null when it is not sweeping.
     *
     * The overlay pass runs on the outer canvas, after the scene node has been drawn and
     * outside every clip that was set while recording it. That is right for the notice
     * and the charger — they are why the panel is awake and should be readable whatever
     * the readout is doing — and wrong for the glass, which IS readout furniture: the
     * transport, the camera button, the gamepad itself. Left unclipped they hovered over
     * the ambient screen while the sweep passed underneath them.
     */
    private var sweepFront: android.graphics.Path? = null

    /** Which overlays have something to draw this frame, in the order they stack. */
    private val overlayGroups = ArrayList<Int>(4)

    /**
     * Draw one overlay over everything so far, and hand back the result as the next
     * backdrop.
     *
     * The node holds the previous backdrop and then the overlay on top, so what comes
     * next bends both. [paneBackdrop] is what drawGlassPane samples by default, and it
     * points at the PREVIOUS node while this one is being recorded — never at this one.
     */
    private inline fun layered(
        backdrop: android.graphics.RenderNode,
        body: (Canvas) -> Unit,
    ): android.graphics.RenderNode {
        val out = glassPainter.nextNode()
        out.setRenderEffect(null)
        out.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
        val into = out.beginRecording(Panel.WIDTH, Panel.HEIGHT)
        paneBackdrop = backdrop
        try {
            into.drawRenderNode(backdrop)
            body(into)
        } finally {
            paneBackdrop = sceneBack
            out.endRecording()
        }
        return out
    }

    /** What a pane bends when it is not given something of its own. */
    private var paneBackdrop = sceneNode

    /**
     * The scene as the glass over it is to bend it: the scene itself — or, with the page recorded
     * without its ground (groundApart), [apartNode]: the ground where it stands on the screen,
     * under the scene.
     */
    private val sceneBack: android.graphics.RenderNode get() = sceneOver ?: sceneNode
    private var sceneOver: android.graphics.RenderNode? = null
    private val apartNode = android.graphics.RenderNode("scene-on-ground")

    /**
     * THE GROUND AS THE SLIDING PAGE SEES IT. The page goes left and the ground stays, so what is
     * behind a pane of the page is the ground further along by as much as the page has gone —
     * and, as far as the panel is in, the live activities' ground over it. Drawn into the page's
     * own space: bent from where it stood before the slide, every pane kept the refraction it
     * had at rest while it moved over another part of the picture (the owner, 2026-11-12).
     */
    private fun drawGroundApart(canvas: Canvas) {
        canvas.save()
        canvas.translate(liveShift(), -snapDrop())
        canvas.drawRenderNode(baseNode)
        drawLivePanel(canvas, part = LivePart.GROUND)
        snap.ground(canvas, frameNowMs)
        canvas.restore()
    }

    /**
     * [under] (the ground, or what an earlier call made of it) with [draw] on it, drawn as [canvas] would draw it now: a backdrop for panes
     * that lie over something of their own as well as the ground (the pill clock's hands over
     * its lit hour hand). Panel-wide from the origin, as the ground is, so a pane samples it as
     * it does the ground. Null where there is no ground to draw on, or no nodes to hold it.
     */
    private fun litGround(canvas: Canvas, under: android.graphics.RenderNode, draw: (Canvas) -> Unit): android.graphics.RenderNode? {
        if (canvas !is android.graphics.RecordingCanvas || !under.hasDisplayList()) return null
        val out = glassPainter.nextNode()
        out.setRenderEffect(null)
        out.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
        val into = out.beginRecording(Panel.WIDTH, Panel.HEIGHT)
        try {
            into.drawRenderNode(under)
            into.concat(canvas.matrix)
            draw(into)
        } finally {
            out.endRecording()
        }
        return out
    }

    /** The strip's slide, taken during the scene pass so the second pass cannot re-advance it. */
    private var noticeSlideHeld = 0f

    /**
     * Draw a rounded rectangle as a piece of glass over the panel: see GlassPainter.drawPane,
     * whose parameters these are. [source] is what it bends, the panel unless it is given
     * something of its own.
     */
    private fun drawGlassPane(
        canvas: Canvas,
        rect: android.graphics.RectF,
        radius: Float,
        tint: Int = Glass.TINT,
        shape: android.graphics.Path? = null,
        refract: Boolean = true,
        rim: Boolean = true,
        source: android.graphics.RenderNode = paneBackdrop,
        held: Boolean = false,
        aberration: Float = Glass.ABERRATION,
        /** Whether the Glass settings' tint may replace [tint]; false for glass with a colour of its own (the pill clock's). */
        styled: Boolean = true,
        /** The canvas's turn, in degrees, for a pane drawn rotated: see GlassPainter.drawPane. */
        lightTurn: Float = 0f,
        /** Optional 4-corner radii [tl, tr, br, bl] for asymmetric concentric corners. */
        radii: FloatArray? = null,
    ): Boolean {
        // The glass chosen in Glass settings, when it has been: one tint for every piece,
        // reacting as asked. Never clobber clear held thumbs (Glass.THUMB_TINT).
        val allowStyleTint = styled && !(held && tint == Glass.THUMB_TINT)
        @Suppress("NAME_SHADOWING")
        val tint = currentGlassStyle()?.takeIf { allowStyleTint }?.let { styledTint(it, rect) } ?: tint
        val sampled = source.takeUnless { it === sceneNode && recordingScene }
        return glassPainter.drawPane(canvas, rect, radius, tint, shape, refract, rim, sampled, held, aberration, radii = radii, lightTurn = lightTurn)
    }

    /**
     * Magnify the panel through a body of liquid, clipped to the liquid's own shape.
     *
     * The charging cell is a glass with something IN it, and the one thing this panel
     * could never say was which part of the cell was full — the liquid was a tint, and a
     * tint is a colour rather than a substance. A volume of liquid is a lens: what is
     * behind it steps as it crosses the surface. That step is the tell, and it costs one
     * pane to say.
     *
     * [shape] is the liquid, surface and all, so the magnification ends exactly at the
     * meniscus rather than at the cell's edge — which is the difference between a glass
     * with liquid in it and a glass someone put a lens behind.
     */
    private fun drawMagnified(
        canvas: Canvas,
        rect: android.graphics.RectF,
        shape: android.graphics.Path,
        zoom: Float,
    ): Boolean {
        val w = rect.width()
        val h = rect.height()
        if (w < 1f || h < 1f) return false
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
        val source = paneBackdrop
        // The same cycle guard the panes have: a node inside the scene recording cannot
        // sample the scene. See drawGlassPane.
        if (!source.hasDisplayList() || (source === sceneNode && recordingScene)) return false

        val node = glassPainter.nextNode()
        node.setPosition(
            Math.round(rect.left), Math.round(rect.top),
            Math.round(rect.right), Math.round(rect.bottom),
        )
        val into = node.beginRecording()
        try {
            if (glassPainter.rootSpace(source)) {
                val m = android.graphics.Matrix()
                canvas.getMatrix(m)
                val sx = fitX; val sy = if (lab != null) fitX else fitY
                if (sx != 1f || sy != 1f) m.postScale(1f / sx, 1f / sy)
                val mapped = android.graphics.RectF()
                m.mapRect(mapped, rect)
                into.translate(-mapped.left, -mapped.top)
            } else {
                into.translate(-rect.left, -rect.top)
            }
            into.drawRenderNode(source)
        } finally {
            node.endRecording()
        }
        node.setRenderEffect(magnifierFor(w, h, zoom))

        canvas.save()
        canvas.clipPath(shape)
        recorder.drawRenderNode(node)
        canvas.restore()
        return true
    }

    /** The magnifier for a vessel this shape, kept for the same reason lenses are. */
    private fun magnifierFor(w: Float, h: Float, zoom: Float): android.graphics.RenderEffect {
        val key = (Math.round(w).toLong() shl 40) or
            (Math.round(h).toLong() shl 24) or
            Math.round(zoom * 64f).toLong().coerceIn(0L, 65535L)
        magnifierCache[key]?.let { return it }
        val shader = Glass.magnifier
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("zoom", zoom)
        val effect = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
        if (magnifierCache.size >= GlassPainter.LENS_CACHE_MAX) magnifierCache.clear()
        magnifierCache[key] = effect
        return effect
    }

    private val magnifierCache = HashMap<Long, android.graphics.RenderEffect>()

    /**
     * Draw something into a node of its own, and hand the node back to be lensed.
     *
     * This is the reference component's `layerBackdrop`: the track publishes itself as a
     * layer so the thumb has something local to bend. Everything drawn in [body] appears
     * on the canvas exactly as it would have — the node is drawn straight back — and is
     * additionally available as a backdrop.
     *
     * Returns null on a canvas with no render nodes, where the caller should simply draw
     * the contents itself.
     */
    private inline fun localBackdrop(
        canvas: Canvas,
        bounds: android.graphics.RectF,
        /**
         * Whether the layer is also drawn where it was recorded.
         *
         * Usually yes — a track publishes itself and appears. The exception is the tabs'
         * trick, which the unlock slider borrows: a second copy of the content in the
         * accent colour, kept INVISIBLE and used only as the indicator's backdrop, so
         * that what the indicator passes over is revealed in that colour and nothing
         * else changes.
         */
        visible: Boolean = true,
        body: (Canvas) -> Unit,
    ): android.graphics.RenderNode? {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return null
        if (bounds.width() < 1f || bounds.height() < 1f) return null
        val backdropNode = glassPainter.nextNode()
        // Cleared, because this node may have been a PANE last frame and a render effect
        // outlives the recording. A track drawn through a leftover refraction is a track
        // that bends for no reason.
        backdropNode.setRenderEffect(null)
        backdropNode.setPosition(
            Math.round(bounds.left), Math.round(bounds.top),
            Math.round(bounds.right), Math.round(bounds.bottom),
        )
        val into = backdropNode.beginRecording()
        try {
            into.translate(-bounds.left, -bounds.top)
            body(into)
        } finally {
            backdropNode.endRecording()
        }
        if (visible) recorder.drawRenderNode(backdropNode)
        return backdropNode
    }

    private val panePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * A round pane behind something that can be pressed.
     *
     * THE PANEL'S TARGETS BECOME OBJECTS UNDER GLASS. A glyph alone is a mark on a
     * surface, and a mark does not look like it can be pressed — which matters more here
     * than on a phone screen, because the finger is on the far side of the device and
     * cannot see what it is approaching. A disc gives the target a body and an edge.
     *
     * A circle is a rounded rectangle whose radius is half its side, so the lens needs no
     * special case: the distance field is exact for it.
     */
    private fun drawGlassDisc(canvas: Canvas, cx: Float, cy: Float, r: Float): Boolean {
        discRect.set(cx - r, cy - r, cx + r, cy + r)
        // HELD, like a thumb. A button and a held thumb are the same object here — a
        // small piece of glass with something on it — so they are made the same way.
        return drawGlassPane(canvas, discRect, r, Glass.DISC_TINT, held = true)
    }

    /**
     * A target as a piece of glass with its glyph inside it.
     *
     * THE GLYPH IS THE BUTTON'S BACKDROP, which is what makes a button and a thumb the
     * same object. A thumb lenses the track it rides; a button has no track, and for a
     * while that meant it had nothing to bend and came out as a bare rim — the one pane
     * on the panel with no lens in it, which is exactly what it looked like.
     *
     * Everything drawn inside the scene has this problem: the scene is being recorded, so
     * it cannot also be sampled. The answer is the same one the sliders use — give the
     * element a layer of its own — and for a button the obvious layer is the mark it
     * holds. The glyph goes into the node, the pane goes over it, and the lens bends the
     * glyph's edges the way it bends a track's. The middle passes straight through, so
     * the mark stays legible; only the outer ring distorts, which is where a real piece
     * of glass distorts too.
     *
     * Outside GLASS the glyph is simply drawn, so call sites read the same in both.
     */
    private inline fun glassButton(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        glyphH: Float,
        /**
         * The disc's own size, when it should not follow the glyph inside it.
         *
         * The camera is a 30-unit mark beside 38-unit transport marks, and sizing every
         * disc from its own glyph made it a visibly smaller button in a row of buttons —
         * which reads as a lesser control rather than as a smaller picture. A row of
         * targets should be a row of the same target.
         */
        discH: Float = glyphH,
        /**
         * How present the button is, for a page that is still arriving.
         *
         * Both the disc and its mark are laid down in the overlay pass, so neither
         * inherits whatever the caller was fading when it asked for the button — this is
         * the only thing that reaches them. It now covers the pair: they are drawn into
         * one layer at this alpha, which is what stops a disc arriving at full strength
         * ahead of the icon that belongs to it.
         */
        alpha: Float = 1f,
        glassKey: String? = null,
        glassGroupEnabled: Boolean = true,
        noinline glyph: (Canvas) -> Unit,
    ) {
        if (!config.theme.isGlass || (glassKey != null && !config.isGlassEnabledFor(glassKey, glassGroupEnabled))) {
            if (config.theme.isModernFlat) {
                val r = discH * DISC_RADIUS
                val layer = if (alpha < 0.996f) {
                    canvas.saveLayerAlpha(cx - r - 2f, cy - r - 2f, cx + r + 2f, cy + r + 2f, (255 * alpha).toInt())
                } else -1
                try {
                    discRect.set(cx - r, cy - r, cx + r, cy + r)
                    RearThemeLook.drawModernCard(
                        canvas,
                        discRect,
                        r,
                        fill = RearThemeLook.tileOffFill(config.theme, config.materialYouColors),
                        border = RearThemeLook.cardBorder(config.theme, config.materialYouColors),
                        paint = barFill,
                        alpha = 0.92f,
                    )
                    glyph(canvas)
                } finally {
                    if (layer >= 0) canvas.restoreToCount(layer)
                }
                return
            }
            glyph(canvas)
            return
        }
        val r = discH * DISC_RADIUS

        // THE GLYPH GOES OVER THE GLASS, and it used to go under it.
        //
        // What a button bends is what it is sitting ON — the scene, which is being
        // recorded right now — so the disc still cannot be drawn until that recording is
        // finished and can be sampled. That much is unchanged, and it is why a button's
        // glass is deferred at all: a layer holding only the glyph gave the lens nothing
        // to bend, because the lens works a band around the pane's EDGE and around a
        // 27-unit disc that band is the outer 21, which on a glyph-only layer is empty.
        //
        // What changed is which side of that glass the mark ends up on. Drawn into the
        // scene it went under the pane AND under the pane's tint, so the tint recoloured
        // it — and once the luminance was corrected to oppose its backdrop, that tint
        // became a white wash over a dark panel instead of a black one, which is when it
        // stopped being subtle. A mark under glass is a nice idea about buttons and a bad
        // one about legibility. The glyph is carried with the disc now and laid down
        // straight after it, the way the dial's own labels are — see deferOver.
        if (alpha <= 0.004f) return
        discRect.set(cx - r, cy - r, cx + r, cy + r)
        if (!recordingScene) {
            val layer = if (alpha < 0.996f) {
                canvas.saveLayerAlpha(cx - r - 2f, cy - r - 2f, cx + r + 2f, cy + r + 2f, (255 * alpha).toInt())
            } else -1
            try {
                val drawImmediatePane = {
                    drawGlassPane(
                        canvas, discRect, r, clearReactive(discRect), held = true,
                        aberration = Glass.BUTTON_ABERRATION,
                    )
                }
                if (glassKey != null) {
                    withGlassOverride(glassKey) { drawImmediatePane() }
                } else {
                    drawImmediatePane()
                }
                glyph(canvas)
            } finally {
                if (layer >= 0) canvas.restoreToCount(layer)
            }
            return
        }
        val m = canvas.getMatrix()
        m.mapRect(pendingRect, discRect)
        // THE CLIP TRAVELS WITH IT TOO. The readout's media row turns on a drum and is
        // clipped to the band it has emerged into; drawn later and unclipped, a disc
        // stood clear of a row that was still half under its own edge.
        val bounds = android.graphics.Rect()
        val clip = android.graphics.RectF()
        if (canvas.getClipBounds(bounds)) {
            clip.set(bounds)
            m.mapRect(clip)
        } else {
            clip.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        }
        pendingButtons.add(
            PendingButton(
                android.graphics.RectF(pendingRect.left, pendingRect.top,
                    pendingRect.right, pendingRect.bottom),
                clip,
                alpha,
                android.graphics.Matrix(m),
                glassKey,
                glyph,
            ),
        )
    }

    /** A button whose glass and mark are both still to be laid down. See glassButton. */
    private class PendingButton(
        val rect: android.graphics.RectF,
        val clip: android.graphics.RectF,
        val alpha: Float,
        /**
         * The transform the glyph was going to be drawn under.
         *
         * Kept for the same reason [rect] is mapped rather than recomputed: the offsets
         * in play are scattered across half a dozen locals — the drift, the page scroll,
         * the notice push, the media row's own drum — and a sum copied out of them is a
         * sum that will drift from them.
         */
        val matrix: android.graphics.Matrix,
        val glassKey: String? = null,
        val glyph: (Canvas) -> Unit,
    )

    /**
     * Buttons whose glass is still to be laid over them, in panel coordinates.
     *
     * Noted during the scene and drawn in the overlay pass — see glassButton. Mapped
     * through the canvas's own matrix rather than reconstructed from the offsets in play,
     * because those are scattered across half a dozen locals (the drift, the page scroll,
     * the notice push) and a copy of that sum is a copy that will drift from it.
     */
    private val pendingButtons = ArrayList<PendingButton>(8)
    private val pendingRect = android.graphics.RectF()

    /** Lay the glass over every button noted during the scene. */
    private fun drawPendingButtons(canvas: Canvas) {
        for (b in pendingButtons) {
            canvas.save()
            canvas.clipRect(b.clip)
            val fading = b.alpha < 0.999f
            if (fading) canvas.saveLayerAlpha(b.rect, (255 * b.alpha).toInt())
            // THE TINT COMES FROM THE BACKDROP rather than from the button. A disc with
            // no tint of its own is clear glass, which is what these are meant to be and
            // what they stop being at the ends of the range: over black there is nothing
            // to see through them and the disc disappears, over a bright photograph they
            // are a hole with a rim. See GlassLuminance.clearTint, which gives them
            // nothing at all in the middle, where they already work.
            val drawPaneBlock = {
                drawGlassPane(
                    canvas, b.rect, b.rect.height() / 2f, clearReactive(b.rect), held = true,
                    aberration = Glass.BUTTON_ABERRATION,
                )
            }
            if (b.glassKey != null) {
                withGlassOverride(b.glassKey) { drawPaneBlock() }
            } else {
                drawPaneBlock()
            }
            // AND THE MARK ON TOP OF IT, under the transform it was noted with, inside
            // the same fading layer so the two arrive together rather than a disc showing
            // up ahead of its own icon.
            canvas.save()
            canvas.concat(b.matrix)
            b.glyph(canvas)
            canvas.restore()
            if (fading) canvas.restore()
            canvas.restore()
        }
    }

    /** Each wave's journey out of the cone, this frame. See the speaker. */
    private val waveOut = FloatArray(WAVE_MAX)

    /**
     * A ring of glass whose band is still to be laid over the panel.
     *
     * DEFERRED FOR THE SAME REASON THE BUTTONS ARE, and it matters more here. A ring is
     * drawn early, underneath the readout, and anything drawn inside the scene recording
     * can only bend what it publishes for itself — which for a ring is its own track, a
     * hairline. Held back until the scene is finished, the band bends the whole panel:
     * the background picture, the bars it crosses, the record behind it.
     */
    private class PendingRing(
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val thickness: Float,
        val clip: android.graphics.RectF,
    )

    private val pendingRings = ArrayList<PendingRing>(4)

    /** Note a ring's band now, and lay its glass over the finished panel. */
    private fun deferRing(canvas: Canvas, cx: Float, cy: Float, radius: Float, thickness: Float) {
        if (!config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.MEDIA_RINGS, config.glassOnMedia) || !recordingScene) return
        if (radius < 1f || thickness < 0.5f) return
        val m = canvas.getMatrix()
        ringPoint[0] = cx
        ringPoint[1] = cy
        m.mapPoints(ringPoint)
        // The radius travels through the same matrix. Only translation and a uniform
        // scale are ever in play here, so one axis answers for both.
        val scale = m.mapRadius(1f)
        val bounds = android.graphics.Rect()
        val clip = android.graphics.RectF()
        if (canvas.getClipBounds(bounds)) {
            clip.set(bounds)
            m.mapRect(clip)
        } else {
            clip.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        }
        pendingRings.add(
            PendingRing(ringPoint[0], ringPoint[1], radius * scale, thickness * scale, clip),
        )
    }

    /**
     * Something that must be drawn OVER the glass rather than under it.
     *
     * The ring bands are held back to the overlay pass so they can bend the finished
     * panel, which puts them on top of everything drawn in the scene — including the
     * labels that belong to those very rings. A time and a volume read through a lens are
     * not a reading, they are a texture.
     *
     * So the label goes with them, one step later. The canvas matrix travels too: the
     * rings are drawn in their own frame and the overlay pass has no idea about it, so the
     * transform in force when the label was deferred is the transform it is replayed
     * under.
     */
    private class PendingOver(
        val matrix: android.graphics.Matrix,
        val draw: (Canvas) -> Unit,
    )

    private val pendingOver = ArrayList<PendingOver>(4)

    /** Returns false when there is no overlay pass, and the caller should just draw. */
    private fun deferOver(canvas: Canvas, draw: (Canvas) -> Unit): Boolean {
        if (!config.theme.isGlass || !recordingScene) return false
        pendingOver.add(PendingOver(android.graphics.Matrix(canvas.getMatrix()), draw))
        return true
    }

    private fun drawPendingOver(canvas: Canvas) {
        for (o in pendingOver) {
            canvas.save()
            // CONCAT, not setMatrix: inside layered()/pageNode the canvas starts at identity so
            // concat(o.matrix) reproduces o.matrix verbatim, and when GROUP_OVER is the last
            // overlay drawn directly onto onDraw's canvas, concat preserves the panel->display
            // (fitX, fitY) scale instead of resetting it to 1x and shifting the glass clock off
            // center on higher-res panels like the 17 Pro Max.
            canvas.concat(o.matrix)
            o.draw(canvas)
            canvas.restore()
        }
    }

    private val ringPoint = FloatArray(2)
    private val ringRect = android.graphics.RectF()

    /** Where each ring's band stands on the page this frame, in the panel's own space: middle x, y, radius, band's width — for [drawPageAway]. */
    private val ringShapes = ArrayList<FloatArray>(4)
    private fun noteRingShape(canvas: Canvas, cx: Float, cy: Float, radius: Float, band: Float) {
        if (radius < 1f || ringShapes.size >= 8) return
        val m = canvas.getMatrix()
        ringPoint[0] = cx; ringPoint[1] = cy
        m.mapPoints(ringPoint)
        val k = m.mapRadius(1f)
        ringShapes.add(floatArrayOf(ringPoint[0], ringPoint[1], radius * k, band * k))
    }
    private val ringBands = android.graphics.Path()

    /** Lay the glass over every ring noted during the scene. */
    private fun drawPendingRings(canvas: Canvas) {
        val recorder = canvas as? android.graphics.RecordingCanvas ?: return
        val source = paneBackdrop
        if (!source.hasDisplayList() || (source === sceneNode && recordingScene)) return
        // The bands are glass, and always-on keeps no glass on the rings.
        val glass = 1f - aodFade(frameNowMs)
        if (glass <= 0.004f) return
        for (r in pendingRings) {
            val half = r.thickness / 2f
            // Room for the feathered edge on both sides — see the shader.
            val outer = r.radius + half + RING_FEATHER
            ringRect.set(r.cx - outer, r.cy - outer, r.cx + outer, r.cy + outer)
            val node = glassPainter.nextNode()
            node.setPosition(
                Math.round(ringRect.left), Math.round(ringRect.top),
                Math.round(ringRect.right), Math.round(ringRect.bottom),
            )
            val into = node.beginRecording()
            try {
                into.translate(-ringRect.left, -ringRect.top)
                into.drawRenderNode(source)
            } finally {
                node.endRecording()
            }
            node.setRenderEffect(
                ringLensFor(
                    r.cx - ringRect.left, r.cy - ringRect.top, r.radius, half,
                    // The glass chosen in Glass settings, as every other piece takes it.
                    config.glassStyle?.let { styledTint(it, ringRect) } ?: clearReactive(ringRect),
                ),
            )
            canvas.save()
            canvas.clipRect(r.clip)
            if (glass < 0.996f) canvas.saveLayerAlpha(ringRect, (255 * glass).toInt())
            recorder.drawRenderNode(node)
            val outlineScale = config.glassStyle?.outline?.coerceIn(0f, 2f) ?: 1f
            if (outlineScale > 0.01f) {
                val rimRgb = (config.glassStyle?.outlineColor ?: Glass.LIGHT_COLOR) and 0x00FFFFFF
                val rimAlpha = (Glass.RING_RIM_ALPHA * outlineScale).toInt().coerceIn(0, 255)
                arc.color = rimRgb or (rimAlpha shl 24)
                arc.strokeWidth = Glass.RING_RIM_WIDTH * outlineScale.coerceAtLeast(0.6f)
                canvas.drawCircle(r.cx, r.cy, (r.radius - half).coerceAtLeast(1f), arc)
                canvas.drawCircle(r.cx, r.cy, r.radius + half, arc)
            }
            if (glass < 0.996f) canvas.restore()
            canvas.restore()
        }
    }

    /**
     * The lens for a band of this geometry, kept for the same reason every other one is.
     *
     * A ring's geometry does not move between frames — the rings are fixed furniture — so
     * in practice this is built once each and hit forever after. Quantised anyway, because
     * the volume ring's thumb swells and a geometry that crept would mint an effect a
     * frame, which is the native-heap leak in another costume.
     */
    private fun ringLensFor(
        cx: Float,
        cy: Float,
        radius: Float,
        half: Float,
        tint: Int,
    ): android.graphics.RenderEffect {
        val gs = (config.glassStyleFor(com.newrearui.launcher.data.GlassElementKey.MEDIA_RINGS)) ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val curve = gs.refraction.coerceIn(0f, 4f)
        val opq = gs.opaqueness.coerceIn(0f, 1f)
        val opqAlpha = Math.round(opq * 255f).coerceIn(0, 255)
        val opqCol = (gs.opaqueColor and 0x00FFFFFF) or (0xFF shl 24)
        val curveKey = Math.round(curve * 16f).toLong().coerceIn(0L, 127L)
        val key = (Math.round(cx).toLong() shl 45) or
            (Math.round(cy).toLong() shl 30) or
            (Math.round(radius).toLong() shl 15) or
            Math.round(half * 4f).toLong().coerceIn(0L, 32767L) xor
            (tint.toLong() shl 20) xor
            ((opqCol.toLong() xor (opqAlpha.toLong() shl 32)) * 31L) xor
            (curveKey shl 56)
        ringLensCache[key]?.let { return it }
        val shader = Glass.ringLens
        shader.setFloatUniform("center", cx, cy)
        shader.setFloatUniform("ringRadius", radius)
        shader.setFloatUniform("halfThickness", half)
        val short = half * 2f
        shader.setFloatUniform(
            "refractionHeight", minOf(short * Glass.HEIGHT * curve.coerceIn(0.4f, 2f), Glass.HEIGHT_MAX * 1.5f),
        )
        shader.setFloatUniform(
            "refractionAmount", -minOf(short * Glass.AMOUNT * curve, Glass.AMOUNT_MAX * 2.5f),
        )
        shader.setColorUniform("tint", tint)
        shader.setFloatUniform("opaqueness", opq)
        shader.setColorUniform("opaqueColor", opqCol)
        val effect =
            android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
        if (ringLensCache.size >= GlassPainter.LENS_CACHE_MAX) ringLensCache.clear()
        ringLensCache[key] = effect
        return effect
    }

    private val ringLensCache = HashMap<Long, android.graphics.RenderEffect>()

    private val cardRect = android.graphics.RectF()
    private val extrasRect = android.graphics.RectF()

    private val discRect = android.graphics.RectF()
    private val barRect = android.graphics.RectF()
    private val trackRect = android.graphics.RectF()
    private val shapePath = android.graphics.Path()

    private fun drawFrame(canvas: Canvas, overlays: Boolean) {
        // Absolute time, not a per-frame delta. A duration-based tween needs to know
        // how far through its leg it is, and asking the clock directly makes it immune
        // to the thing that used to need clamping: the idle redraw is every 15s, and an
        // integrator handed a 15-second step would fling its value past the target in
        // one frame. A tween handed the same gap simply reports "finished".
        framePrevMs = frameNowMs
        frameNowMs = SystemClock.uptimeMillis()
        animating = false

        // Everything the panel paints — background included — happens inside one clip,
        // so the ripple takes the whole surface rather than eating the readout off a
        // background that stays put. That was the bug: the background was painted before
        // the clip existed, so a finished ripple left a full dark panel behind.
        val rippleNow = SystemClock.elapsedRealtime()
        // ONE value: how far the ambient state has swept, 0 to 1. Both directions are the
        // same circle read the same way — the readout survives OUTSIDE it and the mascot
        // lives inside it — and the direction is only whether the number is rising or
        // falling. It used to be a progress from 0 with the CLIP SENSE FLIPPED depending
        // on which way it was going, which worked and could not be interrupted: reversing
        // mid-sweep meant restarting from nothing in the opposite sense, so a second tap
        // had to be ignored until the first finished.
        val v = ambientSweep(rippleNow)
        val hidden = v >= 0.999f
        val front = if (v > 0.001f && v < 0.999f) android.graphics.Path().apply {
            addCircle(rippleCx, rippleCy, rippleReach() * v, android.graphics.Path.Direction.CW)
        } else null

        // Opaque, and the colour is the user's.
        //
        // This was a fixed 0xB4 alpha so the system's rear wallpaper showed through. The
        // compromise cost contrast on the bar tracks, and a user who wants a particular
        // background can now simply choose it. The alpha must stay FULL: at zero the
        // panel stops working entirely — with nothing occluding it, MIUI's
        // SubScreenLauncher resumes, takes the display, and leaves RearActivity's window
        // out of the window list while its task record stays alive, which the respawn
        // watchdog cannot see. Any colour is fine; transparency is not.
        //
        // AMBIENT is the one exception, and it is a deliberate risk: see AMBIENT_ALPHA.
        // Recorded here, before the ground or the scene opens a recording of its own.
        val liveOverlayActive = (liveSwitched && side.position(frameNowMs) > 0.001f) || snap.position(frameNowMs) > 0.001f
        val preOnMediaSide = mediaPageWasWanted && mediaPageAvailable() && pager.offset < Panel.HEIGHT.toFloat() - 0.5f
        val opaqueMainScreen = !renderingStaticClockPreview && !previewForceClock &&
            config.activeMainScreen != PanelConfig.MAIN_SCREEN_CLOCK &&
            !liveOverlayActive && !preOnMediaSide
        if (opaqueMainScreen) {
            parallaxDx = 0f
            parallaxDy = 0f
            silkLastMs = 0L
            weatherReady = false
        } else {
            updateParallax()
            tickSilk()
            weatherReady = prepareWeather()
        }

        // NOT GATED ON `hidden`, and that is the point of it. The gamepad takes the
        // readout away — the bars, the rings, the record, the mark — because that screen
        // is going to be something else. It does not take away the colour or the
        // photograph the user chose to look at: those are the panel's ground, not its
        // contents, and a background that disappears along with the thing standing on it
        // was never a background.
        run {
            // Hue and opacity ease SEPARATELY, and they have to: ColorTween runs through
            // RampColor.lerp, which forces alpha to 0xFF so a ramp stop or an accent can
            // never be saved half-invisible. Alpha therefore gets a Tween of its own —
            // the same curve, the same duration, so switching the background off reads
            // as one movement rather than a colour easing while a transparency snaps.
            // FULL, ALWAYS. There used to be a switch for this and it earned its
            // removal twice over: it did nothing a user could see, and the one thing it
            // could have done — take the ground to nothing — is the documented way to
            // lose the display to MIUI's SubScreenLauncher. A setting whose only
            // reachable states are "no change" and "break the panel" is not a setting.
            val alpha = animateTo("bg:alpha", 255f)
            // always-on rests on true black: an OLED spends nothing on it
            val hue = androidx.core.graphics.ColorUtils.blendARGB(
                colorFor("bg", config.background or (0xFF shl 24)), 0xFF000000.toInt(), backdropFade(frameNowMs),
            )
            val ground = (hue and 0x00FFFFFF) or (alpha.toInt().coerceIn(0, 255) shl 24)

            groundColor = ground
        }

        // THE GROUND IS NOT SWEPT AWAY WITH THE READOUT, and this is the whole reason the
        // fill happens up here, before the sweep is clipped out, rather than inside it
        // with everything else.
        //
        // The gamepad's ripple wipes the readout to reveal what is behind it. The ground
        // was being wiped along with it, so the circle opened onto black and the colour
        // or photograph underneath only reappeared once the sweep had finished. It was
        // masked for a while by a see-through wash painted into the swept region, which
        // is why removing that wash is what exposed it.
        //
        // IT IS ALSO WHAT MADE THE GLASS LOOK WRONG MID-SWEEP. A pane takes its tint from
        // a stored luminance grid of the backdrop, not from the pixels beneath it at the
        // moment it draws — that grid is built when the background changes, because
        // reading pixels back every frame is the most expensive thing this panel could
        // do. So over a bright picture the panes lift toward white, and when the ripple
        // took the picture away they were left lifting toward white over black: every
        // pane's tint suddenly legible as a pale patch. The panes were right. The
        // backdrop had gone missing underneath them.
        //
        // Unconditional, and that is deliberate beyond this bug: this fill is the one
        // that occludes, and an occluding fill that can be clipped away is one the
        // SubScreenLauncher can find a gap in.
        // Under glass the picture is already in groundNode, panel-wide, so a second pass
        // buys nothing except while the sweep is carving a hole this one has to fill.
        // ORIGINAL has no groundNode at all, so this IS its ground — and therefore the
        // only place its weather can go.
        val preWidgetsPull = wantsFullscreenWidgetsPage() && !renderingStaticClockPreview && !previewForceClock &&
            !liveOverlayActive && pager.offset > clockPage * Panel.HEIGHT.toFloat() + 0.5f
        if (!config.theme.isGlass && groundApart && front == null) {
            // ORIGINAL's page recorded without its ground, as GLASS's is: the ground stays
            // where it is under the page as that slides (drawPanelPicture).
        } else if (!config.theme.isGlass || front != null) {
            if (opaqueMainScreen || preWidgetsPull) canvas.drawColor(0xFF000000.toInt())
            else drawWeatheredGround(canvas)
        } else if (!groundApart) {
            // Not with the ground apart: the page is then recorded with nothing under it, its
            // ground drawn below by drawPanelPicture — this fill went over that one and the page
            // came out in the plain ground colour, black, as soon as it moved (the owner, 2026-11-11).
            canvas.drawColor(if (opaqueMainScreen) 0xFF000000.toInt() else groundColor)
        }

        // Held for the overlay pass, which draws outside every clip in here. See
        // drawOverlayGroup: the glass belongs to the readout and has to leave with it.
        sweepFront = front
        canvas.save()
        if (front != null) canvas.clipOutPath(front)
        // Partial fill, so the system's own rear-screen background shows through while
        // this surface still occludes. RearTheme's translucency does nothing on its own
        // — it was in place for a full build while this line painted Palette.BG at full
        // opacity over the whole surface, hiding everything behind it.
        //
        // DO NOT take this to zero. It was tried, and the panel stops working: with
        // nothing occluding it, MIUI's SubScreenLauncher resumes and takes the display,
        // and RearActivity's window leaves the window list entirely while its process
        // and task record stay alive. The panel then shows MIUI's clock-and-steps
        // widget and none of our marks. That failure is also invisible to the respawn
        // watchdog, which asks isAlive() about the TASK — and the task is still there.
        //
        // The cost of any alpha below 255 is contrast: the bar TRACKS are a near-black
        // #2A2C2E picked against #1D1F21, so over a light background they are the first
        // thing to disappear. Filled bars, rings and type are bright palette colours
        // and hold up.
        //
        // Burn-in mitigation, applied unconditionally. The panel is always-on at the
        // user's explicit request (RearActivity holds FLAG_KEEP_SCREEN_ON with no
        // toggle — MIUI otherwise kills the rear display in about five seconds), so
        // there is no "off" state during which this composition isn't lit. Two fixed
        // rings, four fixed bars, a fixed corner mark, all saturated colour, never
        // otherwise moving, is close to worst-case burn-in geometry for an OLED panel.
        // This translate is the only thing standing between that and irreversible
        // ghosting — it is load-bearing, not cosmetic. Do not gate it behind a flag,
        // do not make it conditional, and do not remove it to "simplify" this method.
        //
        // Applied before drawRing/drawCanvasSide so it moves the *entire* composition,
        // including the ACRNM mark drawn at the end of drawCanvasSide — small, bright,
        // high-contrast and pinned to one corner, the single highest burn-in risk on
        // the panel. A drift that moved the bars but left the mark pinned would miss
        // the worst offender. The drawColor above is unaffected (it fills the canvas's
        // clip, not a shape, so it ignores the transform) which is correct: a uniform
        // wash has nothing to protect against ghosting.
        //
        // SystemClock.elapsedRealtime(), not System.currentTimeMillis(): this must be
        // monotonic so an NTP correction or timezone change can't produce a sudden,
        // meaningless jump in drawn position. Same reasoning as RearActivity's
        // armEvictionTimer() guard, which uses the same clock for the same reason.
        val nowReal = SystemClock.elapsedRealtime()
        val (dx, dy) = driftOffset(nowReal)
        dxNow = dx
        dyNow = dy
        // How far a notification strip has pushed the canvas side down. Computed here
        // rather than where it is used, because the record behind the readout rides the
        // same offset and is drawn first.
        noticeSlideHeld = noticeSlide(nowReal)
        val push = noticeHeight(nowReal) * noticeSlideHeld

        // THE LOCK OUTLIVES WHAT RAISED IT BY EXACTLY NOTHING. Checked after the slide
        // has been advanced for this frame, so "the strip has retracted" is this frame's
        // answer rather than the previous one's.
        //
        // The grace period is not politeness, it is a race. The lock is armed by its own
        // broadcast and the notification follows a fifth of a second later — the wake has
        // to land before the notice or the panel drops it — so for that fifth of a second
        // the panel is locked with nothing on it, which is indistinguishable from a lock
        // whose notice has already been and gone. Without the floor the panel armed and
        // expired before the thing it woke for ever arrived.
        //
        // Fired ONCE. This runs every frame, and putting the display out is not something
        // to ask for sixty times a second.
        val minLockMs = if (aod) aodLockDurationMs() else LOCK_MIN_MS
        if (locked && !lockExpiredSent && !lockGrabbed && lockSpringAt == 0L &&
            frameNowMs - lockArmedAt > minLockMs && lockSpent(nowReal)
        ) {
            lockExpiredSent = true
            onLockExpired?.invoke()
        }

        // Paging. The media page exists only under the vinyl style and only while
        // something is playing — see MediaPage for why a square cover gets no second
        // page. A preview is never paged: it is a picture of the panel on a phone screen,
        // and a scroll position it cannot be given is a scroll position that would just
        // be wrong.
        settlePresence(frameNowMs)

        if (media != null || departing != null) settlePlaying(frameNowMs)
        val wantsMediaPage = mediaPageAvailable()
        val wantsWidgetsPage = wantsFullscreenWidgetsPage()
        val gone = readoutGone
        val basePages = 1
        val desiredPages = basePages + (if (wantsMediaPage) 1 else 0) + (if (wantsWidgetsPage) 1 else 0)
        val oldClockPage = if (mediaPageWasWanted) 1 else 0
        val newClockPage = if (wantsMediaPage) 1 else 0
        val oldWidgetsPage = oldClockPage + 1
        val targetWidgetsPage = newClockPage + 1
        if (gone != readoutWasGone) {
            readoutWasGone = gone
            pager.pages = desiredPages
            pager.goTo(newClockPage, frameNowMs)
            pager.advance(frameNowMs + PAGE_SETTLE_MS.toLong())
            if (aod) aodReturnPage = newClockPage
        }
        val readoutAt = 0f
        run {
            if (pager.pages < desiredPages) pager.pages = desiredPages
            if (mediaWantKnown && mediaPageWasWanted != wantsMediaPage) {
                val cur = pager.page
                if (wantsMediaPage) {
                    // Media page inserted above Clock (at index 0): shift Clock & Widgets down by +1.
                    if (wantsWidgetsPage && widgetsPageWasWanted && cur == oldWidgetsPage) {
                        pager.jumpTo(targetWidgetsPage)
                        if (aod && aodReturnPage == oldWidgetsPage) aodReturnPage = targetWidgetsPage
                    } else if (cur == oldClockPage) {
                        pager.jumpTo(newClockPage)
                        if (aod && aodReturnPage == oldClockPage) aodReturnPage = newClockPage
                    }
                    if (config.autoSwitchToMedia && !aod && !pager.animating() && pager.restingAt(newClockPage)) {
                        pager.settleTo(mediaPage, frameNowMs)
                    }
                } else {
                    // Media page removed above Clock: shift Clock & Widgets back up by -1.
                    if (wantsWidgetsPage && widgetsPageWasWanted && cur == oldWidgetsPage) {
                        pager.jumpTo(targetWidgetsPage)
                        if (aod && aodReturnPage == oldWidgetsPage) aodReturnPage = targetWidgetsPage
                        pager.pages = desiredPages
                    } else if (cur == oldClockPage) {
                        pager.jumpTo(newClockPage)
                        if (aod && aodReturnPage == oldClockPage) aodReturnPage = newClockPage
                        pager.pages = desiredPages
                    } else if (aod) {
                        if (aodReturnPage == mediaPage) aodReturnPage = newClockPage
                        else if (aodReturnPage == oldClockPage) aodReturnPage = newClockPage
                        else if (aodReturnPage == oldWidgetsPage) aodReturnPage = targetWidgetsPage
                        pager.pages = desiredPages
                    } else {
                        pager.settleTo(newClockPage, frameNowMs)
                        if (pager.restingAt(newClockPage)) pager.pages = desiredPages
                    }
                }
            }
            if (!wantsWidgetsPage && pager.pages > desiredPages) {
                val safeTarget = if (wantsMediaPage && pager.page == mediaPage) mediaPage else newClockPage
                if (aod) {
                    if (aodReturnPage >= desiredPages) aodReturnPage = safeTarget
                    pager.pages = desiredPages
                } else {
                    pager.settleTo(safeTarget, frameNowMs)
                    if (pager.restingAt(safeTarget)) pager.pages = desiredPages
                }
            }
            if (!pageRestored) {
                pageRestored = true
                val activeOverride = wantsFullscreenWidgetsPage() &&
                    (widgetsRenderer.resolvedAlarm(config).active || widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime()).active)
                val saved = if (activeOverride) {
                    targetWidgetsPage
                } else if (gone && !wantsWidgetsPage) {
                    newClockPage
                } else {
                    when (panelPrefs.getInt(KEY_LOGICAL_PAGE, Int.MIN_VALUE)) {
                        PAGE_WIDGETS_AUTO -> targetWidgetsPage
                        PAGE_MEDIA -> if (wantsMediaPage) mediaPage else newClockPage
                        PAGE_NOTICES -> newClockPage
                        else -> panelPrefs.getInt(KEY_PAGE, newClockPage).coerceIn(0, desiredPages - 1)
                    }
                }
                if (aod) {
                    aodReturnPage = saved
                    val aodPage = if (wantsWidgetsPage && saved == targetWidgetsPage) targetWidgetsPage else newClockPage
                    pager.goTo(aodPage, frameNowMs)
                } else {
                    pager.goTo(saved, frameNowMs)
                }
                pager.advance(frameNowMs + PAGE_SETTLE_MS.toLong())
            }
        }
        if (pager.pages < basePages) pager.pages = basePages
        if (pager.pages != desiredPages && pager.restingAt(pager.page) && pager.page < desiredPages) {
            pager.pages = desiredPages
        }
        mediaPageWasWanted = wantsMediaPage
        widgetsPageWasWanted = wantsWidgetsPage
        mediaWantKnown = true

        // The demo turns the page itself, and has to do it after the page COUNT is
        // settled above — a segment asking for the media page while only two exist would
        // be clamped to the readout and the loop would skip a beat.
        driveDemo()
        val paged = pager.advance(frameNowMs)
        // Written only when it SETTLES, not while a drag is in flight: a scroll that is
        // abandoned halfway never happened, and a file written sixty times a second
        // during a swipe is a lot of I/O to record something that is still changing.
        if (interactive && !aod && pageRestored && pager.restingAt(pager.page)) {
            val page = logicalPage(pager.page)
            if (page != pageSaved) {
                pageSaved = page
                panelPrefs.edit().putInt(KEY_LOGICAL_PAGE, page).apply()
            }
        }
        val mediaAt = mediaPage * Panel.HEIGHT.toFloat()
        val paging = if (wantsMediaPage) {
            (1f - kotlin.math.abs(paged - mediaAt) / Panel.HEIGHT).coerceIn(0f, 1f)
        } else {
            0f
        }
        val widgetsAt = targetWidgetsPage * Panel.HEIGHT.toFloat()
        val widgetLift = widgetsAt - paged
        val fullscreenPresence = if (wantsWidgetsPage) {
            (1f - kotlin.math.abs(widgetLift) / Panel.HEIGHT).coerceIn(0f, 1f)
        } else {
            0f
        }
        val clockAt = newClockPage * Panel.HEIGHT.toFloat()
        noticing = (1f - kotlin.math.abs(paged - clockAt) / Panel.HEIGHT).coerceIn(0f, 1f)
        // How far the clock page is from standing in the panel, however many pages that is.
        clockPageAway = kotlin.math.abs(paged - clockAt)

        pagingNow = paging
        widgetsNoticing = 0f
        lastDriftDx = dx
        lastDriftDy = dy
        widgetsDx = dx
        widgetsDy = dy
        if (!widgetsSpringsPrimed || hidden || renderingStaticClockPreview || previewForceClock || !wantsWidgetsPage) {
            widgetsMotionSpring.snap(fullscreenPresence, frameNowMs)
            widgetsBackdropSpring.snap(fullscreenPresence, frameNowMs)
            widgetsSpringsPrimed = true
            widgetsWasDragging = false
        } else if (pager.dragging) {
            widgetsMotionSpring.snap(fullscreenPresence, frameNowMs)
            widgetsBackdropSpring.snap(fullscreenPresence, frameNowMs)
            widgetsWasDragging = true
        } else {
            val destP = if (pager.targetPage == targetWidgetsPage) 1f else 0f
            if (widgetsWasDragging) {
                widgetsWasDragging = false
                val releaseVel = (pager.dragVelocity * 1000f / Panel.HEIGHT).coerceIn(-12f, 12f)
                widgetsMotionSpring.retarget(destP, frameNowMs, addVelocity = releaseVel)
                widgetsBackdropSpring.retarget(destP, frameNowMs, addVelocity = releaseVel * 0.85f)
            } else {
                widgetsMotionSpring.retarget(destP, frameNowMs)
                widgetsBackdropSpring.retarget(destP, frameNowMs)
            }
        }
        val widgetsMotionP = widgetsMotionSpring.value
        val widgetsBackdropP = widgetsBackdropSpring.value.coerceIn(0f, 1f)
        if (!hidden && (!widgetsMotionSpring.settled || !widgetsBackdropSpring.settled)) {
            animating = true
        }
        widgetsFullscreenPresence = widgetsMotionP
        widgetsFullscreenDy = widgetLift
        if (wantsWidgetsPage || noticing > 0.01f) {
            widgetsRenderer.stepTransitions(frameNowMs)
        }
        val activeWidgetsCarousel = if (wantsWidgetsPage && config.effectiveWidgets.fullscreenCarousel) {
            currentWidgetCarousel(frameNowMs)
        } else 0f
        val widgetsBlurP = if (wantsWidgetsPage && !renderingStaticClockPreview && !previewForceClock && !liveOverlayActive) {
            widgetsBackdropP
        } else 0f
        widgetsBlurNow = widgetsBlurP
        val widgetsMainOutEase = if (widgetsBlurP > 0.001f) {
            Tween.easeInOut((widgetsBlurP / 0.82f).coerceIn(0f, 1f))
        } else 0f
        val widgetsTextKeep = (1f - widgetsMainOutEase).coerceIn(0f, 1f)
        widgetsMainTextKeepNow = widgetsTextKeep
        if (!hidden &&
            (
                (
                    wantsWidgetsPage && fullscreenPresence > 0.01f &&
                        (
                            widgetsRenderer.hasActiveTimerTransitions(frameNowMs) ||
                                (
                                    backdropFade(frameNowMs) < 0.99f &&
                                        (
                                            config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER ||
                                                widgetsRenderer.isExternalTimerBackdropVisible(config, frameNowMs, activeWidgetsCarousel)
                                            )
                                    )
                            )
                    ) ||
                    (!config.effectiveWidgets.fullscreen && noticing > 0.01f && widgetsRenderer.hasActiveTimerTransitions(frameNowMs))
                )
        ) {
            animating = true
        }
        // The transport records where it rests against this, so it has to be the offset
        // the readout is actually displaced by — not the pager's raw position, which now
        // counts from a page above.
        pagedNow = paged - readoutAt
        // Re-earned every frame. The row records it as it draws, and if the row is not
        // there to record it the page falls back to its own arrangement.
        transportHomeKnown = false
        nameHomeKnown = false

        // The notice pushes the READOUT down, and only while the readout is the page you
        // are on. Off-page it must not: the readout sits a full panel height above, so
        // pushing it 143 units down slid its bottom edge back into view underneath the
        // notification — a strip of the first page visible behind a card on the second.
        //
        // On the media page the notice makes room a different way. See drawMediaPage.
        // A NOTICE DOES NOT MOVE THE PANEL UNDER GLASS. Pushing the readout down is what
        // an opaque strip has to do — it is taking the room, so the room has to come from
        // somewhere. A pane takes nothing: you can see through it, so the readout can stay
        // where it is and simply be behind something. Which is also the better answer to
        // the thing the push was working around, because the panel no longer rearranges
        // itself every time somebody sends a message.
        val panelPush = if (config.theme.isGlass || config.theme.isModernFlat) 0f else push
        val readoutPush = panelPush * (1f - paging)
        if (pager.animating()) animating = true

        // The rings do NOT translate, and that is a deliberate exception to the
        // paragraph above rather than an oversight.
        //
        // These two rings are drawn concentric with the phone's actual camera lenses.
        // Sliding them ±4px slides them off the lenses, and because the lens is a hard
        // physical edge sitting right there for comparison, a 4px error is glaring in a
        // way the same 4px on a bar is not — the user noticed it and assumed the OS was
        // shifting pixels underneath us.
        //
        // They are still protected, just along the axis that alignment does not care
        // about. Breathing the RADIUS moves which pixels of the annulus are lit while
        // leaving the centre exactly on the lens, because a circle's centre is what
        // "aligned" means here and its radius is free. Rotation would not do: a full
        // circle is invariant under it, so the track — the static part, and the part
        // most at risk — would not move at all.
        val breath = ringBreath(nowReal)

        val geometry = PanelGeometry.of(config.effectiveRingLayout)

        run {

            val behind = canvas as? android.graphics.RecordingCanvas
            if (behind != null && config.theme.isGlass && width > 0 && height > 0) {
                val baseOpaqueMainScreen = !renderingStaticClockPreview && !previewForceClock &&
                    config.activeMainScreen != PanelConfig.MAIN_SCREEN_CLOCK &&
                    !liveOverlayActive && !(wantsMediaPage && paged < clockAt - 0.5f)
                // THE GROUND ALONE, AND THE RECORD ALONE, then the two as the one node the glass
                // bends. Apart, because with the live activities' panel coming in the ground stays
                // where it is and turns into that panel's, and only what stands on it slides (the
                // owner, 2026-11-11): the page is then recorded without its ground (groundApart).
                baseNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val base = baseNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    if (widgetsBlurP > 0.001f) {
                        drawWidgetsBlurredBackground(base, widgetsBlurP, backdropFade(frameNowMs))
                    } else if (baseOpaqueMainScreen) {
                        base.drawColor(0xFF000000.toInt())
                    } else {
                        drawWeatheredGround(base)
                    }
                } finally { baseNode.endRecording() }
                vinylNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val disc = vinylNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    // The record is contents, so it goes when the panel does. The ground
                    // stays. See the run block's note.
                    if (!hidden) {
                        disc.save()
                        disc.translate(dx, dy + readoutPush)
                        drawVinyl(disc, paging, panelPush, geometry)
                        disc.restore()
                    }
                } finally {
                    vinylNode.endRecording()
                }
                groundNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val into = groundNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    if (groundApart) drawGroundApart(into) else into.drawRenderNode(baseNode)
                    into.drawRenderNode(vinylNode)
                } finally {
                    groundNode.endRecording()
                }
                if (groundApart) behind.drawRenderNode(vinylNode) else behind.drawRenderNode(groundNode)
            } else if (!hidden) {
                if (widgetsBlurP > 0.001f) {
                    drawWidgetsBlurredBackground(canvas, widgetsBlurP, backdropFade(frameNowMs))
                } else if (preWidgetsPull && !opaqueMainScreen) {
                    drawWeatheredGround(canvas)
                }
                canvas.save()
            // NOT paged. The record is the one thing that does not scroll away — it
            // travels between the two pages instead, shrinking and moving to the middle
            // as the readout leaves over the top of it. That is the whole gesture: the
            // panel turns into a record player rather than showing a second screen.
            // Rides the readout's push while it is behind the readout, and none of it
            // once it has become the media page's record — where the notice shrinks it
            // instead of moving it.
            canvas.translate(dx, dy + readoutPush)
            drawVinyl(canvas, paging, panelPush, geometry)
            canvas.restore()
            }
        }

        val positions = listOf(geometry.personal, geometry.work)
        // The rings do not slide and they do not fade. They SWEEP: as the page turns,
        // each one travels from what it reports about metrics to what it reports about the
        // music — the top one to the playback position, the bottom one to the volume.
        //
        // They are the one part of this panel that could do that, because they are the
        // one part that is a dial rather than a layout. They are also drawn concentric
        // with the phone's actual camera lenses, so moving them was never an option: a
        // ring in motion is a circle visibly not on the lens it traces.
        val playing = media ?: departing
        // The playback ring and the volume ring, each in its own colour.
        val playbackRingTint = colorFor("media:playback", config.mediaPlaybackTint)
        val volumeRingTint = colorFor("media:volume", config.mediaVolumeTint)
        // EASED, which matters for exactly one moment: the end of a track. The reading
        // goes from nearly full to nothing between two frames, and a dial that jumps
        // there reads as the panel having lost its place rather than as a record
        // finishing. Eased, it winds back.
        //
        // The cost during ordinary playback is a lag of the ease's own duration — half a
        // second against a track of several minutes, which is under a third of one per
        // cent of the arc and not visible. Paying that everywhere is far simpler than
        // deciding per frame whether a change was a tick or a jump, and it is the same
        // follower the volume already uses.
        // The position is FROZEN while there is no current track.
        //
        // A skip is not instant: the player drops the session for a moment while it loads
        // the next one, and during that gap the only thing left to read is the track that
        // is leaving. It is still marked as playing, so carrying its position forward ran
        // it past its own end — the dial filled to 100% on every skip and then wound back
        // from there, which is not the dial returning to the beginning, it is the dial
        // going the long way round first.
        //
        // What is left of a departing track is whatever it last reported. It is not
        // playing any more; it is gone.
        // A POSITION STAMPED BEFORE THE TRACK CHANGED belongs to the previous track.
        //
        // Players deliver a track in stages — the same staging that put the wrong sleeve
        // on the record — so the first report carrying a new title can still carry the
        // old position. Measured: a new title arriving with 30 seconds on the clock of a
        // track that had only just begun, which put the dial a sixth of the way round
        // before it wound back. Not every skip does it, which is what made it look
        // intermittent.
        //
        // MediaSession stamps every position with the clock reading it was taken at, so
        // this is decidable rather than guessable: a stamp older than the change is not
        // about this track. It self-corrects the moment the player publishes a fresh one,
        // and gives up after a few seconds in case a player never does.
        val current = media
        val stale = current != null &&
            current.positionAtMs < trackChangedAtReal &&
            nowReal - trackChangedAtReal < POSITION_TRUST_MS
        // A seek THIS PANEL asked for, believed until the player's own reading catches up.
        //
        // Exactly the staged-metadata problem again, from the other end: between sending
        // the seek and the player reporting from its new position, every reading we have
        // is from before the jump. Holding the value we asked for keeps the dial where the
        // finger left it instead of snapping back for a moment and then jumping forward.
        // Decidable rather than guessable, by the same position stamps: a reading taken
        // before the seek is not about where the track is now.
        if (seekedTo != null &&
            (nowReal - seekedAt >= POSITION_TRUST_MS ||
                (current != null && current.positionAtMs >= seekedAt))
        ) {
            seekedTo = null
        }
        val progressRaw = when {
            stale -> 0f
            seekedTo != null -> seekedTo
            current != null ->
                MediaLayout.progress(current.elapsed(nowReal), current.durationMs)
            else -> departing?.let { MediaLayout.progress(it.positionMs, it.durationMs) }
        } ?: 0f
        val scrubbing = scrubTo
        val progressFraction = if (scrubbing != null) {
            // NO easing under the finger, the same rule the volume follows: easing exists
            // to make a value that JUMPS read as a movement, and a value being moved by
            // hand does not jump. Snapping the follower also leaves it sitting exactly
            // where the finger let go, so an abandoned scrub eases back from there rather
            // than from wherever a lagging follower had got to.
            snapEase("media:progress", scrubbing)
        } else {
            ease("media:progress", progressRaw, PLAYBACK_EASE_MS, epsilon = PROGRESS_JUMP)
        }
        // The readout page's hairline reads the SAME follower rather than the position.
        // It is the same fact on the same panel, and two readings of it that disagree
        // during a wind-back would be visible in the moment the pages overlap on a scroll.
        progressShown = progressFraction
        // Eased, because the volume moves in steps under a finger and a dial that jumped
        // between notches would read as a counter rather than as a control.
        val rawVolume = if (muted()) 0f else volumeLevel()
        val demoVol = demoVolume()
        val volumeFraction =
            if (demoVol != null) {
                // Eased like any other arriving value, so the arc is filmed MOVING to the
                // demo's figure rather than already sitting on it.
                animateTo("media:volume:demo", demoVol)
            } else if (drag == Drag.VOLUME) {
                // NO easing under the finger. Easing exists to make a value that JUMPS
                // read as a movement; a value already being moved by hand does not jump,
                // and smoothing it only puts the ring behind the finger dragging it. The
                // ease resumes the moment the finger lifts, from wherever the ring is, so
                // a change from anywhere else still arrives softly.
                snapEase("media:volume", rawVolume)
            } else {
                ease("media:volume", rawVolume, VOLUME_EASE_MS, linear = true)
            }
        val mediaFractions = listOf(progressFraction, volumeFraction)
        // How held each dial looks. Eased, so taking hold and letting go are movements
        // rather than a state the ring is suddenly found in.
        // Only the playback dial. The volume applies LIVE — you hear the result, which is
        // feedback enough — so greying it would be saying "not committed yet" about a
        // change that already happened. The grip belongs to the control that only
        // previews, and that is the position.
        val mediaEngaged = listOf(engagement(Drag.SCRUB), 0f)
        // Where the volume goes back to when unmuted. Eased on the same clock as the
        // arc it sits under, so engaging mute is one movement — the reading falls to
        // zero and the ghost of it stays where it was — rather than two.
        val ghostRaw = if (muted()) mutedFrom else 0f
        val mediaGhost = listOf(
            0f,
            // Pinned to the finger while it is the thing being dragged, eased otherwise —
            // the same rule the live arc follows, and for the same reason: easing a value
            // that is being moved by hand only puts it behind the hand.
            if (drag == Drag.VOLUME && muted()) snapEase("media:mutedfrom", ghostRaw)
            else ease("media:mutedfrom", ghostRaw, VOLUME_EASE_MS, linear = true),
        )

        if (Panel.SHOW_CAMERA_RINGS && !hidden) positions.forEachIndexed { at, geo ->
            val isVolume = at == 1
            drawRing(
                canvas, geo,
                breath = breath,
                blend = paging,
                mediaFraction = mediaFractions.getOrElse(at) { 0f },
                mediaColor = if (isVolume) volumeRingTint else playbackRingTint,
                mediaStart =
                    if (isVolume) MediaPage.VOLUME_ARC_START
                    else MediaPage.PLAYBACK_ARC_START,
                mediaSweep =
                    if (isVolume) MediaPage.VOLUME_ARC_SWEEP
                    else MediaPage.PLAYBACK_ARC_SWEEP,
                engaged = mediaEngaged.getOrElse(at) { 0f },
                // Only while the page is actually the media page: a volume gesture is
                // impossible anywhere else, and a ring that swelled on the readout would
                // be answering a touch that never happened.
                thumbHeld = if (isVolume) engagement(Drag.VOLUME) * paging else 0f,
                ghostFraction = mediaGhost.getOrElse(at) { 0f },
            )
        }

        // The strip pushes the readout down and the RINGS DO NOT MOVE. They are drawn
        // concentric with the phone's actual lenses, so shifting them would put two
        // circles a hundred pixels away from the hardware they trace. Everything else on
        // the canvas side rides down and some of it leaves the bottom of the panel,
        // which is the trade: a notification is asking for attention, and for five
        // seconds it gets it.
        canvas.save()
        canvas.translate(dx, dy + readoutPush - (paged - readoutAt))
        if (!hidden && !gone) drawCanvasSide(canvas, dx, dy + readoutPush - (paged - readoutAt))
        if (!hidden && !gone) drawExtras(canvas)

        val unlocked = 1f - lockSwap(frameNowMs)
        val awakeToggle = 1f - aodFade(frameNowMs)
        val camReadoutAlpha = ease("toggle:cam-readout", if (config.showCamera) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
            .let(Tween::hyperOsEaseOut)
        val camInfoAlpha = ease("toggle:cam-info", if (config.showCameraInfo) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
            .let(Tween::hyperOsEaseOut)
        val closeInfoAlpha = ease("toggle:close-info", if (config.showCloseInfo) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
            .let(Tween::hyperOsEaseOut)
        val isClockMainScreen = renderingStaticClockPreview || previewForceClock || config.activeMainScreen == PanelConfig.MAIN_SCREEN_CLOCK
        val sharedCamera = isClockMainScreen && !gone && config.showCamera && config.showCameraInfo
        val sharedClose = !gone && config.showClose && config.showCloseInfo
        if (sharedCamera) {
            // drawn after both pages
        } else if (camReadoutAlpha > 0.004f && !hidden && !gone && unlocked > 0.004f) {
            val a = unlocked * camReadoutAlpha * (if (isClockMainScreen) 1f else (1f - noticing).coerceIn(0f, 1f))
            if (a > 0.004f) {
                fading(canvas, cameraFadeBounds(), a) {
                    drawCamera(canvas, dx, dy + readoutPush - (paged - readoutAt), alpha = a)
                }
            } else {
                cameraButton = null
            }
        } else {
            cameraButton = null
        }
        // The close button belongs to the READOUT and scrolls away with it. It was
        // briefly pinned across both pages, on the reasoning that it is the panel's one
        // permanent control — but it closes the readout, and on a page that is not the
        // readout it is a button for somewhere else. The way back from the media page is
        // the swipe that got you there.
        if (sharedClose) {
            // drawn after both pages
        } else if (config.showClose && !hidden && !gone && unlocked > 0.004f) {
            fading(canvas, closeFadeBounds(), unlocked) {
                drawClose(canvas, dx, dy + readoutPush - (paged - readoutAt), alpha = unlocked)
            }
        } else {
            closeButton = null
        }
        canvas.restore()

        // The media page: everything on the second page except the record, which was
        // drawn behind the readout and has been travelling here the whole time.
        //
        // OUTSIDE the paged translate, which is the whole point and was wrong first
        // time: this page does not scroll, it assembles in place as the readout leaves
        // over the top of it. Nested inside, every part of it was drawn a full panel
        // height above the screen and the page came up as a bare record on black.
        // THE MEDIA PAGE STAYS UP UNDER THE LOCK, and so does the record on the readout.
        //
        // Both were taken away at first — the page faded out on the lock's drum and the
        // disc left through the bottom — and it was more than the job needed. The lock
        // exists to stop a pocket PRESSING something, and the slider already sits over the
        // band that holds every control on either page. What was left was a panel that
        // went blank whenever a notification arrived, which is a lot of ceremony for a
        // record sleeve nobody can tap.
        if (!hidden && paging > 0.001f) {
            canvas.save()
            // NOT pushed by the notice. Everything on this page is anchored to the
            // bottom of the panel and pushing it down puts the transport buttons off the
            // screen — which is what happened, and you cannot press what has left. The
            // record gives up the room instead.
            canvas.translate(dx, dy)
            // With the readout, the media page is a morph: the transport and the title
            // grow out of the readout's media strip as the swipe goes. Without it there
            // is no strip to grow out of, and they merely appeared in place — so there
            // the media page arrives as a page, sliding up from below while the clock
            // page slides away above it. The rings stay put: they are the lenses'.
            if (gone) canvas.translate(0f, mediaAt - paged)
            drawMediaPage(canvas, paging, dx, dy, panelPush, geometry, volumeFraction)

            canvas.restore()
        } else if (paging <= 0.001f) {
            volumeBar = null
        }

        // The page above the readout. Assembled in place like the media page below it and
        // for the same reason — the readout is what moves, and a second thing sliding in
        // from the other edge would be two animations explaining one gesture.
        if (!hidden && noticing > 0.001f) {
            if (widgetsBlurP > 0.001f && widgetsMainTextKeepNow <= 0.004f) {
                cameraButton = null
                closeButton = null
            } else {
            canvas.save()
            // IT REALLY IS ABOVE, so it arrives by being above and coming down.
            //
            // The media page below assembles in place and fades up, and that is right
            // for it: the record is already travelling and carrying the movement, so a
            // second thing flying in would be two animations explaining one gesture.
            // Nothing carries the movement here. A page that materialises where it
            // stands reads as a screen being switched rather than a surface being
            // scrolled, and the whole point of putting this above the readout is that it
            // IS above the readout.
            //
            // A full panel height up at rest on the readout, level with it at the top of
            // the scroll — so it tracks the finger exactly, the way the thing you are
            // dragging should.
            noticeLift = if (widgetsBlurP > 0.001f) 0f else (paged - clockAt)
            widgetsNoticing = noticing
            widgetsDx = dx
            widgetsDy = dy - noticeLift
            canvas.translate(dx, dy - noticeLift)
            if (widgetsBlurP > 0.001f && widgetsMainOutEase > 0.001f) {
                val mainScale = 1f - 0.09f * widgetsMainOutEase
                canvas.translate(0f, -30f * widgetsMainOutEase)
                canvas.scale(mainScale, mainScale, (Panel.CUTOUT_RIGHT + Panel.WIDTH) * 0.5f, Panel.HEIGHT * 0.5f)
            }
            drawNoticePage(canvas)
            run {
                val pageDy = dy - noticeLift
                val awake = (1f - backdropFade(frameNowMs)) * widgetsMainTextKeepNow
                val present = unlocked * (1f - aodFade(frameNowMs)) * widgetsMainTextKeepNow
                val gapY = (geometry.personal.cy + geometry.work.cy) / 2f
                val camW = CAMERA_H * Glyphs.aspect(PanelIcons.CAMERA, config.theme)
                val camRight = RING_BAY_X + camW / 2f
                val camBottom = gapY + CAMERA_H / 2f
                val closeCy = Panel.HEIGHT - CORNER_MARGIN - CLOSE_R
                if (sharedCamera) {
                    // drawn after both pages
                } else if (isClockMainScreen && camInfoAlpha > 0.004f && awake > 0.004f) {
                    // The camera keeps the readout's own corner, bottom right — the corner the
                    // unlock slider comes into. It gives way the way the slider arrives: down
                    // and out as the slider comes in, back up as it leaves, by the slider's
                    // own swap and over the slider's own travel. The touch target follows.
                    val swap = lockSwap(frameNowMs)
                    val drop = swap * (markRegion().height() + LOCK_BAND_SLOP)
                    val a = awake * camInfoAlpha
                    canvas.save()
                    canvas.translate(0f, drop)
                    fading(canvas, cameraFadeBounds(), a) {
                        drawCamera(canvas, dx, pageDy + drop, alpha = a, tint = config.cameraInfoTint, key = "camera:info")
                    }
                    canvas.restore()
                } else {
                    cameraButton = null
                }
                if (isClockMainScreen && noticing >= 0.5f && widgetsFullscreenPresence < 0.5f) {
                    weatherCameraButton = null
                }
                if (sharedClose) {
                    // drawn after both pages
                } else if (closeInfoAlpha > 0.004f && present > 0.004f) {
                    val a = present * closeInfoAlpha
                    fading(canvas, android.graphics.RectF(
                        RING_BAY_X - CLOSE_R - FADE_PAD, closeCy - CLOSE_R - FADE_PAD,
                        RING_BAY_X + CLOSE_R + FADE_PAD, closeCy + CLOSE_R + FADE_PAD,
                    ), a) {
                        drawClose(canvas, dx, pageDy, PointF(RING_BAY_X, closeCy), alpha = a, tint = config.closeInfoTint, key = "close:info")
                    }
                } else closeButton = null
            }
            canvas.restore()
            }
        }
        if (!hidden && (sharedCamera || sharedClose)) {
            drawSharedButtons(canvas, dx, dy, sharedCamera, sharedClose, unlocked * widgetsMainTextKeepNow,
                readoutPush - (paged - readoutAt).coerceAtLeast(0f))
        }
        canvas.restore()   // the readout clip

        if (!hidden && wantsWidgetsPage && widgetsMotionP > 0.004f) {
            val widgetsContentAlpha = widgetPullAlpha(widgetsMotionP)
            if (widgetsContentAlpha > 0.004f) {
                val fade = backdropFade(frameNowMs)
                val (backdropContentLeft, backdropTopEdge, backdropBottomEdge) = resolvedAodEdges()
                val pullLift = widgetPullLift(widgetsMotionP)
                canvas.save()
                if (kotlin.math.abs(widgetsMotionP - 1f) > 0.0005f) {
                    val s = widgetPullScale(widgetsMotionP)
                    canvas.scale(s, s, (Panel.CUTOUT_RIGHT + Panel.WIDTH) * 0.5f, Panel.HEIGHT * 0.5f)
                }
                widgetsRenderer.drawFullscreenPageBackdrop(
                    canvas = canvas,
                    config = config,
                    reading = shownWeather(),
                    topOffset = pullLift,
                    panelW = Panel.WIDTH.toFloat(),
                    panelH = Panel.HEIGHT.toFloat(),
                    fadeToBlack = fade,
                    nowMs = frameNowMs,
                    carouselFloat = activeWidgetsCarousel,
                    screenCornerRadius = cornerRadius(),
                    fitnessTypeface = resolveWidgetFaceFor(config.effectiveWidgets.fitness.frame.font).typeface(PanelType.BODY),
                    leftInset = (backdropContentLeft - WidgetLayout.SAFE_LEFT).coerceAtLeast(0f),
                    topInset = (backdropTopEdge - 24f).coerceAtLeast(0f),
                    bottomInset = (backdropBottomEdge - (Panel.HEIGHT - 548f)).coerceAtLeast(0f),
                    drawWeatherSky = false,
                    contentAlpha = widgetsContentAlpha,
                )
                canvas.restore()
            }
        }

        // THE SLIDER IS PINNED, and drawn out here rather than in the slot it replaces.
        //
        // It belongs to the panel, not to a page, and two things it cannot be subject to
        // decided this. The NOTICE PUSH: a notification slides the readout down by up to
        // a quarter of the panel, and the slot sits 26 units off the bottom — so the one
        // control that has to be reachable was pushed clean off a 572-unit display at
        // exactly the moment something had woken the panel to be unlocked for. And
        // PAGING: on the media page the slot is a panel-height away, so the slider was
        // simply not on screen if you happened to be standing there when it locked.
        //
        // Fixed here, it covers the transport row on BOTH pages — the media page puts its
        // buttons at cy 529 and the readout puts its row at 476..546, and the slider's
        // band spans both — so wherever you were, the thing that was under your thumb is
        // now the thing that asks you to swipe.
        //
        // Drawn before the notice and the charging cell, which are allowed over it: they
        // are why the panel is awake, and the knob is at the left where neither reaches.
        // The same things in the same order as GLASS's (drawOverlays, GROUP_LOCK). The margins'
        // glow and always-on's notification icons were added there and not here: on ORIGINAL
        // neither was drawn at all (the owner, 2026-11-14).
        if (overlays) {
            drawRearWidgets(canvas)
            drawAodVeil(canvas)
            if (!wakeBlackout) {
                drawNoticeGlow(canvas)
                drawAodBadges(canvas)
            }
            drawLockOverlay(canvas)
            if (wakeBlackoutAlpha(frameNowMs) <= 0f) drawAodSliderVeil(canvas)
        }

        // Over everything, and outside the readout's ripple clip: a notification arriving
        // while the panel is closing should still be readable.
        if (overlays) drawNotice(canvas, noticeSlideHeld, nowReal)

        // The mascot is outside the readout's clip because it belongs to the other side
        // of the ripple. The BUTTON is not — it is part of the readout and is swept away
        // with it, drawn up with drawCamera above.
        if ((config.showClose || config.showCloseInfo)) {
            // The mascot is clipped to the EXACT COMPLEMENT of the readout, so one
            // circle carries both: as the ripple eats the panel it uncovers the mascot
            // already walking underneath, and reversing it covers the mascot back up.
            //
            // It used to cross-fade in and out over the top, which is what made it look
            // like it spawned — a figure appearing where nothing was, rather than one
            // that had been there all along and was being revealed.
            if (v > 0.001f) {
                canvas.save()
                if (front != null) canvas.clipPath(front)
                // NOTHING IS PAINTED HERE ANY MORE, and that is the fix rather than an
                // omission. This used to wash the swept region with a see-through copy of
                // the background colour, because the ground itself was drawn only when
                // the panel was NOT put away — so without it this side came up
                // transparent. The ground is now drawn whatever state the panel is in,
                // which means a wash over the top is no longer covering a gap: it is
                // covering the photograph, at two-thirds opacity, with a flat colour.
                //
                // Which is exactly what "the gamepad trashes the panel but keeps the
                // background" rules out. The readout goes; what it was standing on stays.
                drawAmbientWalk(canvas, if (aod) aodRealAt else nowReal) // frozen in always-on
                canvas.restore()
            }
        } else {
            closeButton = null
            ambient = false
            rippleTo = 0f
        }

        // LAST, and outside every translate on the way here.
        //
        // Over both pages, unmoved by the notification push and unscrolled by the pager:
        // the charger going in is a fact about the phone rather than about whichever page
        // you happen to be looking at, so it appears where it appears and the panel
        // carries on underneath.
        if (overlays) drawCharge(canvas)

        // Next frame only while something is still moving. When everything has settled
        // this stops entirely and the view falls back to the 15s idle tick — an
        // always-on panel must not hold a 60fps loop for a display that is not changing.
        //
        // TWO SPEEDS, because not everything that moves moves at the same rate. A tween,
        // a spinning record and a dragged dial all want the next vsync. The mascots want
        // twelve frames a second, which is their own frame rate — asking for a vsync on
        // their behalf ran the whole panel at 120Hz to advance a twelve-frame walk cycle,
        // and since there is always a mascot the panel never idled at all. Measured
        // before this: 81% of a core on a static readout.
        //
        // AND ONLY WHILE THE DISPLAY CAN SHOW IT. See displayAwake — a suspended panel
        // drops every frame we hand it, so asking for the next vsync is asking to be
        // woken up to do nothing.
        // fading in or out of always-on is itself a second of frames
        if (aod || aodUntil > 0) { if (aodFade(frameNowMs) in 0.001f..0.999f) animating = true }
        if (wakeBlackoutAlpha(frameNowMs) in 0.001f..0.999f) animating = true
        if (ringsAt != 0L && frameNowMs - ringsAt < ringsDurationMs) animating = true
        // The next frame is asked for at the end of onDraw, not here: see scheduleNext.

    }

    /** When the cell arrived, and what it is filling to. */
    private var chargeAt = 0L

    /** The charging cell's liquid: its moving parts (see LiquidCellPainter.Cell). */
    private val chargeCell = LiquidCellPainter.Cell()

    /** The level the liquid is filling to, and the figure drawn over it. */
    private var chargeLevel = 0f
    private var chargePercent = 0
    private var chargeWatts = 0

    private fun readChargingWatts(): Int = runCatching {
        val bm = context.getSystemService(android.os.BatteryManager::class.java) ?: return 0
        val raw = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val mv = intent?.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        if (mv <= 0) return 0
        val absCur = kotlin.math.abs(raw.toLong())
        val ma = if (absCur > 25_000L) absCur / 1000L else absCur
        val mw = (ma * mv) / 1000L
        (mw / 1000L).toInt().coerceIn(0, 200)
    }.getOrDefault(0)

    /**
     * Show the charging cell, filling to the battery's present level.
     *
     * Public because the thing that knows a charger went in is a broadcast receiver, and
     * because it is worth being able to fire by hand — see tools/charge.sh. Re-showing
     * while one is up restarts it rather than queueing: there is one charger and one
     * answer, and two cells in a row would be the same fact twice.
     */
    fun showCharging(percent: Int = batteryPercent(), previewWatts: Int = 0) {
        if (percent < 0) return
        keepAwakeFor()
        chargePercent = percent
        chargeWatts = if (config.showChargeSpeed) readChargingWatts().let { if (it > 0) it else previewWatts } else 0
        chargeLevel = percent / 100f
        chargeAt = SystemClock.elapsedRealtime()
        chargeCell.reset()
        invalidate()
    }

    /**
     * The charging cell: a glass on the right that fills with liquid.
     *
     * NO TOUCH TARGET, and that is deliberate rather than unfinished. It sits over the
     * volume strip, and a thing that appears unbidden for five seconds must not take the
     * surface from underneath a finger already using it. Nothing is registered, so every
     * touch goes straight through to whatever was there.
     */
    private val alphaChargePath = android.graphics.Path()
    private val alphaChargeBackPath = android.graphics.Path()
    private val alphaChargeCrestPath = android.graphics.Path()
    private val alphaChargeClipPath = android.graphics.Path()
    private val alphaChargePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val alphaChargeCrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val alphaChargeBoltPath = android.graphics.Path()
    private val alphaChargeRect = RectF()
    private val alphaChargeOverlayNode = android.graphics.RenderNode("alpha-charge-overlay")
    private val alphaChargeProgBlurNode = android.graphics.RenderNode("alpha-charge-prog-blur")
    private val alphaChargeMaskPaint = Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    private var cachedChargeProgBlurEffect: android.graphics.RenderEffect? = null
    private val chargeProgBlurHShader by lazy {
        android.graphics.RuntimeShader(chargeProgBlurAgsl(vertical = false))
    }
    private val chargeProgBlurVShader by lazy {
        android.graphics.RuntimeShader(chargeProgBlurAgsl(vertical = true))
    }

    /**
     * Fullscreen Xiaomi Mi Mix Alpha-inspired charging animation: deep OLED obsidian
     * backdrop with luminous emerald-green liquid rising smoothly to the battery level,
     * dual-layer animated sine waves, glowing crest highlight, rising energy bubbles,
     * and crisp percentage + wattage readout right of the camera lenses.
     */
    private var suppressInlineCharge = false
    private var suppressInlineLock = false
    private var lastDriftDx = 0f
    private var lastDriftDy = 0f
    private val lockBlurMaskGrad = android.graphics.RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            0xFFFFFFFF.toInt(),
            0xFFFFFFFF.toInt(),
            0xB8FFFFFF.toInt(),
            0x40FFFFFF,
            0x00FFFFFF,
        ),
        floatArrayOf(0f, 0.40f, 0.63f, 0.84f, 1f),
        android.graphics.Shader.TileMode.CLAMP,
    )

    private val lockEdgePaint = Paint().apply { blendMode = android.graphics.BlendMode.SRC_ATOP }

    private val lockBlurMask by lazy {
        android.graphics.RuntimeShader(
            """
            uniform shader profile;
            uniform float opacity;
            uniform float density;
            uniform float light;
            uniform float4 track;
            half4 main(float2 p) {
                float2 nearest = float2(clamp(p.x, track.x, track.y), track.z);
                float a = profile.eval(float2(distance(p, nearest) / track.w, 0.0)).a;
                if (light > 0.0) return half4(0.20 * light * 4.0 * a * (1.0 - a));
                return half4(opacity * (a + 0.85 * density * a * (1.0 - a)));
            }
            """.trimIndent(),
        ).apply { setInputShader("profile", lockBlurMaskGrad) }
    }

    private fun chargeAlphaNow(): Float {
        if (chargeAt == 0L) return 0f
        val elapsed = (SystemClock.elapsedRealtime() - chargeAt).toFloat()
        if (ChargeOverlay.done(elapsed)) return 0f
        val fadeInMs = 240f
        val fadeOutMs = 320f
        val exitAt = ChargeOverlay.TOTAL_MS - fadeOutMs
        return when {
            elapsed < fadeInMs -> Spring.unit(elapsed / fadeInMs)
            elapsed < exitAt -> 1f
            else -> 1f - Spring.unit((elapsed - exitAt) / fadeOutMs)
        }.coerceIn(0f, 1f)
    }

    private fun drawCharge(canvas: Canvas) {
        if (suppressInlineCharge || chargeAt == 0L) return
        val elapsed = (SystemClock.elapsedRealtime() - chargeAt).toFloat()
        if (ChargeOverlay.done(elapsed)) {
            chargeAt = 0L
            chargeCell.reset()
            return
        }
        animating = true

        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        val alpha = chargeAlphaNow()
        if (alpha <= 0.004f) return

        val palette = BatteryLiquidPalette.forPercent(chargePercent)
        // Form before the whole screen: brief blur beat first, then liquid surges over ~2.05s.
        val fillT = ((elapsed - 90f) / 2_050f).coerceIn(0f, 1f)
        val fillEase = Tween.hyperOsEaseOut(fillT)
        val levelFrac = (chargeLevel * fillEase).coerceIn(0f, 1f)
        val visualLevel = (0.06f + levelFrac * 0.90f).coerceIn(0.06f, 0.98f)
        val surfaceY = h * (1f - visualLevel)
        val timeSec = elapsed / 1000f
        // Wave energy is livelier while rising and settles into a gentle breathing ripple.
        val surgeEnergy = 1f - fillT * 0.55f
        val ampFront = (11f + 13f * surgeEnergy) * (1f - (visualLevel - 0.85f).coerceAtLeast(0f) * 3f).coerceIn(0.35f, 1f)
        val ampBack = ampFront * 0.82f

        val layer = if (alpha < 0.996f) {
            canvas.saveLayerAlpha(0f, 0f, w, h, (255f * alpha).toInt().coerceIn(0, 255))
        } else {
            canvas.save()
        }

        // Clip to the rear display's rounded corners.
        val r = cornerRadius().coerceAtLeast(0f)
        alphaChargeRect.set(0f, 0f, w, h)
        alphaChargeClipPath.rewind()
        alphaChargeClipPath.addRoundRect(alphaChargeRect, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(alphaChargeClipPath)

        // 1. Tier-tinted obsidian veil forming over the blurred rear screen.
        alphaChargePaint.style = Paint.Style.FILL
        alphaChargePaint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(palette.veilTop, palette.veilMid, palette.veilBottom),
            floatArrayOf(0f, 0.58f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, alphaChargePaint)

        // 2. Soft ambient tier glow just above the rising liquid surface.
        val glowTop = (surfaceY - 140f).coerceAtLeast(0f)
        alphaChargePaint.shader = android.graphics.LinearGradient(
            0f, glowTop, 0f, (surfaceY + 40f).coerceAtMost(h),
            intArrayOf(palette.glowColor, palette.glowColor or 0x38000000, palette.glowColor),
            floatArrayOf(0f, 0.72f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, glowTop, w, (surfaceY + 40f).coerceAtMost(h), alphaChargePaint)

        // 3. Build dual-layer moving sine waves across the full screen width.
        val steps = 36
        val dxStep = w / steps
        alphaChargeBackPath.rewind()
        alphaChargePath.rewind()
        alphaChargeCrestPath.rewind()

        for (i in 0..steps) {
            val x = i * dxStep
            val normX = x / w
            val yBack = surfaceY - 5f +
                kotlin.math.sin((normX * 2.1 * Math.PI - timeSec * 3.1 + 1.4)).toFloat() * ampBack +
                kotlin.math.sin((normX * 4.3 * Math.PI + timeSec * 2.2)).toFloat() * (ampBack * 0.35f)
            val yFront = surfaceY +
                kotlin.math.sin((normX * 1.9 * Math.PI + timeSec * 3.8)).toFloat() * ampFront +
                kotlin.math.sin((normX * 3.7 * Math.PI - timeSec * 2.6 + 0.7)).toFloat() * (ampFront * 0.38f)
            if (i == 0) {
                alphaChargeBackPath.moveTo(0f, h)
                alphaChargeBackPath.lineTo(0f, yBack)
                alphaChargePath.moveTo(0f, h)
                alphaChargePath.lineTo(0f, yFront)
                alphaChargeCrestPath.moveTo(0f, yFront)
            } else {
                alphaChargeBackPath.lineTo(x, yBack)
                alphaChargePath.lineTo(x, yFront)
                alphaChargeCrestPath.lineTo(x, yFront)
            }
        }
        alphaChargeBackPath.lineTo(w, h)
        alphaChargeBackPath.close()
        alphaChargePath.lineTo(w, h)
        alphaChargePath.close()

        // 4-6. Draw back wave, front wave, and glowing meniscus crest using tiered battery colors.
        alphaChargePaint.shader = android.graphics.LinearGradient(
            0f, (surfaceY - ampBack).coerceAtLeast(0f), 0f, h,
            palette.backWaveStops,
            floatArrayOf(0f, 0.38f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawPath(alphaChargeBackPath, alphaChargePaint)

        alphaChargePaint.shader = android.graphics.LinearGradient(
            0f, (surfaceY - ampFront).coerceAtLeast(0f), 0f, h,
            palette.frontWaveStops,
            floatArrayOf(0f, 0.22f, 0.62f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawPath(alphaChargePath, alphaChargePaint)

        alphaChargeCrestPaint.shader = null
        alphaChargeCrestPaint.color = palette.crestGlow
        alphaChargeCrestPaint.strokeWidth = 10f
        canvas.drawPath(alphaChargeCrestPath, alphaChargeCrestPaint)
        alphaChargeCrestPaint.color = palette.crestCore
        alphaChargeCrestPaint.strokeWidth = 3.2f
        canvas.drawPath(alphaChargeCrestPath, alphaChargeCrestPaint)

        // 7. Subtle rising energy micro-bubbles inside the liquid.
        alphaChargePaint.shader = null
        val bubbleCount = 14
        val liquidH = (h - surfaceY).coerceAtLeast(20f)
        for (i in 0 until bubbleCount) {
            val seed = (i * 0.6180339f) % 1f
            val speed = 0.28f + (i % 4) * 0.09f
            val cycle = (timeSec * speed + seed) % 1f
            val by = h - cycle * liquidH
            if (by <= surfaceY + ampFront + 6f) continue
            val bx = Panel.CUTOUT_RIGHT * 0.35f + ((i * 73f + 41f) % (w - Panel.CUTOUT_RIGHT * 0.45f)) +
                kotlin.math.sin((timeSec * 2.4f + i * 1.3f).toDouble()).toFloat() * 10f
            val br = 2.6f + (i % 3) * 1.8f
            val bAlpha = ((1f - cycle) * kotlin.math.min(1f, cycle * 5f) * 0.52f * 255f).toInt().coerceIn(0, 255)
            alphaChargePaint.color = palette.bubbleRgb or (bAlpha shl 24)
            canvas.drawCircle(bx, by, br, alphaChargePaint)
        }

        // 8. Centered percentage + bolt + wattage readout springing into view right after backdrop blurs.
        val cx = (Panel.CUTOUT_RIGHT + w) * 0.5f
        val cy = h * 0.50f
        val shownPct = if (fillT >= 0.99f) chargePercent else Math.round(levelFrac * 100f)
        val uiT = ((elapsed - 75f) / 280f).coerceIn(0f, 1f)
        val uiScale = 0.88f + 0.12f * Tween.hyperOsSpring(uiT)
        val uiSaved = canvas.save()
        canvas.scale(uiScale, uiScale, cx, cy)

        // Glowing lightning bolt above the percentage.
        val boltCy = cy - 92f
        val bs = 22f
        alphaChargeBoltPath.rewind()
        alphaChargeBoltPath.moveTo(cx + bs * 0.14f, boltCy - bs)
        alphaChargeBoltPath.lineTo(cx - bs * 0.52f, boltCy + bs * 0.08f)
        alphaChargeBoltPath.lineTo(cx - bs * 0.02f, boltCy + bs * 0.08f)
        alphaChargeBoltPath.lineTo(cx - bs * 0.18f, boltCy + bs)
        alphaChargeBoltPath.lineTo(cx + bs * 0.52f, boltCy - bs * 0.08f)
        alphaChargeBoltPath.lineTo(cx + bs * 0.02f, boltCy - bs * 0.08f)
        alphaChargeBoltPath.close()
        alphaChargePaint.color = palette.boltGlow
        canvas.drawCircle(cx, boltCy, 28f, alphaChargePaint)
        alphaChargePaint.color = palette.boltFill
        canvas.drawPath(alphaChargeBoltPath, alphaChargePaint)

        // Large crisp percentage text with subtle shadow for readability over liquid.
        val prevSize = extras.textSize
        val prevAlign = extras.textAlign
        val prevColor = extras.color
        extras.textAlign = Paint.Align.CENTER
        extras.textSize = typed(116f)
        extras.setShadowLayer(14f, 0f, 4f, 0x99000000.toInt())
        extras.color = 0xFFFFFFFF.toInt()
        val pctBaseline = cy + 36f
        canvas.drawText("$shownPct%", cx, pctBaseline, extras)
        extras.clearShadowLayer()

        // Wattage / Charging pill below the percentage.
        val subLabel = if (config.showChargeSpeed && chargeWatts > 0) "${chargeWatts}W · Fast Charging" else "Charging"
        extras.textSize = typed(24f)
        val subW = extras.measureText(subLabel)
        val pillW = subW + 44f
        val pillH = 44f
        val pillTop = pctBaseline + 26f
        alphaChargeRect.set(cx - pillW * 0.5f, pillTop, cx + pillW * 0.5f, pillTop + pillH)
        alphaChargePaint.color = palette.pillBg
        canvas.drawRoundRect(alphaChargeRect, pillH * 0.5f, pillH * 0.5f, alphaChargePaint)
        alphaChargeCrestPaint.color = palette.pillStroke
        alphaChargeCrestPaint.strokeWidth = 2f
        canvas.drawRoundRect(alphaChargeRect, pillH * 0.5f, pillH * 0.5f, alphaChargeCrestPaint)
        extras.color = palette.pillText
        val fm = extras.fontMetrics
        canvas.drawText(subLabel, cx, pillTop + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f, extras)

        extras.textSize = prevSize
        extras.textAlign = prevAlign
        extras.color = prevColor
        canvas.restoreToCount(uiSaved)
        canvas.restoreToCount(layer)
    }

    /**
     * The liquid painter, shared with the shell's control centre (LiquidCellPainter): the
     * charging cell's glass, and through ccPainter the brightness's.
     */
    private val liquidPainter = LiquidCellPainter()

    /**
     * What the liquid and the control centre need of this view: its panes of glass over
     * whatever [paneBackdrop] is (clear, reacting to what is behind them — clearReactive),
     * the lens that magnifies through the liquid, and the glass figure.
     */
    private var ccDrawingActive = false

    private val panelLens = object : LiquidCellPainter.Lens {
        override fun configureStyle(style: com.newrearui.launcher.data.GlassStyle?) {
            activeGlassStyleOverride = style
            glassPainter.configure(style ?: config.glassStyle)
        }

        override fun pane(
            canvas: Canvas,
            rect: android.graphics.RectF,
            radius: Float,
            shape: android.graphics.Path?,
            rim: Boolean,
            radii: FloatArray?,
        ) = drawGlassPane(
            canvas, rect, radius,
            tint = if (ccDrawingActive) ccSurfaceTint(rect) else clearReactive(rect),
            shape = shape, rim = rim, radii = radii,
            styled = true,
        )
        override fun magnify(canvas: Canvas, rect: android.graphics.RectF, body: android.graphics.Path, zoom: Float) =
            drawMagnified(canvas, rect, body, zoom)
        override fun text(canvas: Canvas, text: String, paint: Paint, rightAt: Float, centreY: Float) =
            drawSdfText(canvas, text, paint, rightAt, centreY)
    }

    /**
     * A glass of liquid, as the charging cell is built: see LiquidCellPainter.draw, whose
     * parameters these are, given this panel's glass, corner, ground and gravity.
     */
    private fun drawLiquidCell(
        canvas: Canvas,
        cell: LiquidCellPainter.Cell,
        left: Float, top: Float, right: Float, bottom: Float,
        fill: Float,
        tint: Int,
        surgeAt: Float? = null,
        grow: Float = 0f,
        figure: String? = null,
    ) {
        liquidPainter.lens = panelLens
        liquidPainter.glassy = config.theme.isGlass
        liquidPainter.corner = cornerRadius()
        liquidPainter.ground = config.background
        liquidPainter.gravityX = gravityPanelX()
        liquidPainter.gravityY = gravityPanelY()
        if (figure != null) {
            liquidPainter.draw(
                canvas, cell, if (config.theme.isGlass) chargeFigure else extras, SystemClock.elapsedRealtime(),
                left, top, right, bottom, fill = fill, tint = tint, surgeAt = surgeAt, grow = grow, figure = figure,
            )
        } else {
            liquidPainter.draw(
                canvas, cell, if (config.theme.isGlass) chargeFigure else extras, SystemClock.elapsedRealtime(),
                left, top, right, bottom, fill = fill, tint = tint, surgeAt = surgeAt, grow = grow,
            )
        }
        extras.textSize = typed(18f)
    }

    /** Ambient artwork uses the first configured colour slot. */
    private fun firstMascotColor(): Int = colorFor("ambient:body", config.ambientBodyColor)

    /** Camera lens ring for playback position or volume. */
    private fun drawRing(
        canvas: Canvas,
        g: RingGeometry,
        breath: Float = 0f,
        blend: Float = 0f,
        mediaFraction: Float = 0f,
        mediaColor: Int = 0,
        /** Where this ring's media reading starts and how far round it can go. */
        mediaStart: Float = -90f,
        mediaSweep: Float = 360f,
        /** How held this dial is, 0 to 1 — see [engagement]. */
        engaged: Float = 0f,
        /**
         * How held the ring's THUMB looks, which is not the same as [engaged].
         *
         * The two say different things and the volume dial wants one without the other.
         * `engaged` greys and thickens the arc — "this reading is a proposal" — and the
         * volume must never claim that, because it applies live and you can already hear
         * it. Swelling the thumb says something else entirely: "yes, you have this",
         * which is the one thing a control on the back of a phone cannot say any other
         * way, since the finger driving it is somewhere nobody can see.
         */
        thumbHeld: Float = 0f,
        /**
         * A dim arc drawn UNDER the reading, showing where it would be otherwise.
         *
         * For the volume while muted: the live arc is at zero, correctly, because that is
         * what is coming out of the speaker — but zero on its own says nothing about
         * whether unmuting returns you to a whisper or to full. The ghost is the same
         * grey the playback dial wears under a finger, and for the same reason: it is a
         * value that is not currently a fact about what you can hear.
         */
        ghostFraction: Float = 0f,
    ) {
        val visible = 1f
        val r = g.radius + breath
        scratch.set(g.cx - r, g.cy - r, g.cx + r, g.cy + r)

        val grip = (engaged * blend).coerceIn(0f, 1f)
        arc.strokeWidth = g.stroke * (1f + (MediaPage.ENGAGED_STROKE - 1f) * grip)
        val shown = 0f
        val metricColor = Panel.Palette.DIM
        val fraction = shown + (mediaFraction.coerceIn(0f, 1f) - shown) * blend
        val settledColor =
            if (blend <= 0f) metricColor else RampColor.lerp(metricColor, mediaColor, blend)
        arc.color =
            if (grip <= 0f) settledColor
            else RampColor.lerp(settledColor, Panel.Palette.DIM, grip)
        arc.alpha = (255 * visible).toInt()
        // Where the arc starts and how far it can reach both travel with the page, so a
        // ring that becomes a segment closes up as it goes rather than jumping to its new
        // shape once the page lands.
        val startAngle = -90f + (mediaStart - -90f) * blend
        val fullSweep = 360f + (mediaSweep - 360f) * blend
        // The ghost first, so the live reading is drawn over it rather than under.
        val ghost = (ghostFraction.coerceIn(0f, 1f) * blend)
        if (ghost > 0.001f) {
            val was = arc.color
            arc.color = Panel.Palette.DIM
            arc.alpha = (255 * visible * blend).toInt().coerceIn(0, 255)
            canvas.drawArc(scratch, startAngle, fullSweep * ghostFraction, false, arc)
            arc.color = was
            arc.alpha = (255 * visible).toInt()
        }
        when {
            config.theme.isGlass -> {
                // In always-on the glass goes — band, track, thumb — and the reading stays as
                // ORIGINAL draws it, a plain arc, cross-fading so nothing pops.
                val plain = aodFade(frameNowMs)
                if (plain < 0.996f) {
                    val pad = arc.strokeWidth * 2f
                    fading(canvas, android.graphics.RectF(scratch.left - pad, scratch.top - pad,
                        scratch.right + pad, scratch.bottom + pad), 1f - plain) {
                        drawGlassRing(canvas, scratch, startAngle, fullSweep, fraction, arc, thumbHeld, present = visible)
                    }
                }
                if (plain > 0.004f) {
                    val was = arc.alpha
                    arc.alpha = (was * plain).toInt()
                    canvas.drawArc(scratch, startAngle, fullSweep * fraction, false, arc)
                    arc.alpha = was
                }
            }
            config.theme.isModernFlat -> {
                val capWas = arc.strokeCap
                val colorWas = arc.color
                val alphaWas = arc.alpha
                arc.strokeCap = Paint.Cap.ROUND
                arc.color = RearThemeLook.trackColor(config.theme, config.materialYouColors)
                arc.alpha = (alphaWas * 0.55f).toInt().coerceIn(0, 255)
                canvas.drawArc(scratch, startAngle, fullSweep, false, arc)
                arc.color = colorWas
                arc.alpha = alphaWas
                canvas.drawArc(scratch, startAngle, fullSweep * fraction, false, arc)
                arc.strokeCap = capWas
            }
            else -> canvas.drawArc(scratch, startAngle, fullSweep * fraction, false, arc)
        }
    }

    /**
     * The ring, built as the same component the bars are: a track, a reading, and a glass
     * thumb riding the end of it.
     *
     * THE SAME STRATEGY, BENT ROUND A CIRCLE. A ring and a bar are the same instrument on
     * this panel — both plot one fraction — and the reference builds that instrument one
     * way: a muted track for the whole range, the reading drawn over it, and a small glass
     * object at the value. There is no reason for the round one to be made of something
     * else, and every reason for it not to be: two materials for one idea is two things to
     * look at.
     *
     * The track and the arc are published as a layer so the thumb bends THEM rather than
     * the panel — again as the reference does. That is also what makes it work at all
     * here: a ring is drawn inside the scene recording and can never sample the scene, but
     * it can sample a node holding its own track.
     */
    private fun drawGlassRing(
        canvas: Canvas,
        oval: android.graphics.RectF,
        startAngle: Float,
        fullSweep: Float,
        fraction: Float,
        paint: Paint,
        held: Float,
        /** How much of the reading there is to show: the thumb shrinks away with it (None). */
        present: Float = 1f,
    ) {
        val reading = paint.color
        val alpha = paint.alpha
        val stroke = paint.strokeWidth
        val f = fraction.coerceIn(0f, 1f)
        // The same swell the unlock indicator gets, for the same reason — see thumbHeld.
        val grow = 1f + (LockSlider.PRESSED_SCALE - 1f) * held.coerceIn(0f, 1f)

        // The layer covers the ring plus its stroke and the thumb standing proud of it.
        val pad = stroke / 2f + stroke * RING_THUMB * LockSlider.PRESSED_SCALE
        arcBounds.set(
            oval.left - pad, oval.top - pad, oval.right + pad, oval.bottom + pad,
        )
        // ---- the reading, behind the glass -----------------------------------------
        //
        // Drawn straight onto the panel rather than into a layer of its own. The band is
        // held back to the overlay pass — see deferRing — so what it bends is the finished
        // panel with this colour already on it, which is the whole point: the reading is
        // INSIDE the ring rather than under a separate piece of glass beside it.
        //
        // Slimmer than the band that holds it. A colour the same width as its vessel reads
        // as a coloured ring that happens to be shiny; one the vessel is visibly wider than
        // reads as glass with something in it.
        val fillStroke = stroke * Glass.RING_FILL
        paint.strokeWidth = fillStroke
        // NO TRACK PAINTED INSIDE THE GLASS. The band of glass round the lens already is
        // the ring's whole circle; a grey stroke laid inside it as well read as a second
        // layer, a ring filled with something, most of all where the reading is empty.
        paint.color = reading
        paint.alpha = alpha
        if (Math.abs(fullSweep * f) > 0.4f) {
            canvas.drawArc(oval, startAngle, fullSweep * f, false, paint)
        }
        paint.strokeWidth = stroke

        // ---- and the band, which is always there ------------------------------------
        //
        // Every page, whatever the reading is doing. The ring is a physical object on this
        // panel and objects do not come and go with what they happen to be reporting: on
        // the readout it holds a metrics figure, on the media page the same glass holds the
        // playback and the volume.
        deferRing(
            canvas, oval.centerX(), oval.centerY(), oval.width() / 2f,
            stroke * Glass.RING_BAND,
        )
        noteRingShape(canvas, oval.centerX(), oval.centerY(), oval.width() / 2f, stroke * Glass.RING_BAND)
        val layer: android.graphics.RenderNode? = null

        // The thumb, on the circumference at the reading's end.
        // Deferred to the overlay pass when recording the scene so it samples the finished sceneNode.
        val angle = Math.toRadians((startAngle + fullSweep * f).toDouble())
        val r = (oval.width() / 2f)
        val cx = oval.centerX() + (Math.cos(angle) * r).toFloat()
        val cy = oval.centerY() + (Math.sin(angle) * r).toFloat()
        val tr = stroke * RING_THUMB * grow / 2f * present.coerceIn(0f, 1f)
        if (tr >= 0.5f) {
            val thumbBox = android.graphics.RectF(cx - tr, cy - tr, cx + tr, cy + tr)
            if (!deferOver(canvas) { overCanvas ->
                    drawGlassPane(overCanvas, thumbBox, tr, Glass.THUMB_TINT, source = paneBackdrop, held = true)
                }
            ) {
                if (!drawGlassPane(canvas, thumbBox, tr, Glass.THUMB_TINT, source = layer ?: sceneNode, held = true)) {
                    paint.color = reading
                    canvas.drawArc(oval, startAngle, fullSweep * f, false, paint)
                }
            }
        }
        paint.color = reading
        paint.alpha = alpha
        paint.strokeWidth = stroke
    }

    private val arcOutline = android.graphics.Path()
    private val arcBounds = android.graphics.RectF()

    /** Panel artwork and title, behind the active screen. */
    private fun drawCanvasSide(canvas: Canvas, dx: Float, dy: Float) {
        drawTitle(canvas)
        drawMark(canvas, dx, dy)
    }

    /**
     * Clock and battery, on the masthead line, flanking the title.
     *
     * Placed there because it is the only band on the panel with slack in it: the bar
     * rows are packed to fit and the ring column is the lens area. Both are optional and
     * neither shifts anything when off.
     *
     * Dim rather than accent-coloured. They are context, not readings — the panel is
     * about metrics, and a bright clock would compete with the numbers it sits above.
     */
    
    /**
     * Ambient mode: the readout rippled away, leaving the mascot walking the bottom.
     *
     * The panel is still drawing, still polling, still alive. This is the difference
     * between quiet and gone, and it matters here more than most places: an app that
     * dismisses its own panel cannot put it back — placement needs Shizuku and a task
     * that still exists.
     */
    private var ambient = false

    /**
     * When the current ripple started, or 0 when nothing is animating.
     *
     * Wall clock rather than a frame counter: this view is destroyed and recreated
     * constantly by the placement machinery, and a ripple measured in frames would
     * restart from nothing every respawn.
     */
    private var rippleStart = 0L
    private var rippleFrom = 0f
    private var rippleTo = 0f

    /**
     * Where the current ripple radiates from — the point that was touched.
     *
     * Not a fixed origin. Closing, the finger is on the close button and the two are the
     * same thing; opening, it is on the mascot, which is somewhere else entirely and
     * moving. A ripple that always came out of the button would, on the way back, appear
     * to originate from a spot nobody had touched.
     */
    private var rippleCx = CLOSE_CX
    private var rippleCy = CLOSE_CY

    /** Where the close button is, in the view's own coordinates. Null when hidden. */
    var closeButton: android.graphics.RectF? = null
        private set

    /**
     * Where the ripple is, 0 at the button and 1 covering the panel, or null when the
     * panel is simply drawn as it is.
     *
     * Returns null in both settled states — fully shown and fully ambient — so the
     * drawing code only pays for the clip while something is actually moving.
     */
    /**
     * How far the ambient state has swept, 0 to 1.
     *
     * Interruptible by construction. A tap sets a new target and the sweep continues
     * FROM WHERE IT IS — closing halfway and changing your mind reverses from halfway,
     * rather than being ignored until the first animation finishes or snapping back to
     * start again. The remaining distance is what sets the duration, so a small reversal
     * is quick and a full one is not.
     */
    private fun ambientSweep(nowMs: Long): Float {
        if (rippleStart == 0L) return rippleTo
        val span = (nowMs - rippleStart).toFloat() / RIPPLE_MS
        if (span >= 1f) { rippleStart = 0L; return rippleTo }
        animating = true
        // Eased with the same curve as everything else that moves on this panel, so a
        // ripple and a bar settling read as one machine rather than two.
        return rippleFrom + (rippleTo - rippleFrom) * Tween.easeInOut(span.coerceIn(0f, 1f))
    }

    /**
     * Where the camera button is, in the view's own coordinates, or null when it is not
     * shown. See [drawCamera] for why the drift is subtracted out of it.
     */
    var cameraButton: android.graphics.RectF? = null
        private set
    var weatherCameraButton: android.graphics.RectF? = null
        private set

    /** Set by RearActivity. Nothing on the front screen listens. */
    var onCameraTap: (() -> Unit)? = null
    var onWeatherRefreshTap: (() -> Unit)? = null

    /**
     * The strip the transport buttons live in, or null when the row is not up.
     *
     * ONE rectangle for all three, plus where each glyph's centre is inside it. Not
     * three rectangles: see MediaLayout.Row.centres for what three padded rectangles on
     * 35-unit centres actually did.
     */
    private var mediaStrip: android.graphics.RectF? = null
    /** The page [mediaStrip]'s buttons are on: the readout's row, or the media page's transport. */
    private var mediaStripPage = PAGE_READOUT
    /**
     * Where the readout's transport rests, in the media page's space.
     *
     * THE TWO PAGES SHOW THE SAME THREE BUTTONS. They were built as two sets — the row
     * lays out from its right edge against a strip, the page centres a group under a
     * record — and on a scroll one set left over the top of the other arriving. Which is
     * an odd thing to say about previous/play/next: they are the same three controls, and
     * a control that exists on both sides of a gesture should travel across it rather
     * than be destroyed and rebuilt one glyph to the left.
     *
     * So the row's arrangement is recorded here as it draws, mapped out of its own
     * transform and with the page slide taken back off, and the page interpolates from it.
     * At either end the geometry is exactly what each page had on its own; in between the
     * three buttons walk from one arrangement to the other, growing as they go.
     */
    private val transportHomeX = FloatArray(3)
    private var transportHomeY = 0f
    private var transportHomeH = 0f
    private var transportHomeKnown = false

    /** Scratch for mapping those three centres out of the readout's matrix. */
    private val transportPoints = FloatArray(6)

    /**
     * And where the name rests, for the same reason and by the same method.
     *
     * The track's title and artist are the other thing that exists on both pages: a line
     * of type in a column beside the artwork, and the same line centred under the record.
     * Recorded here as the row draws so the page can carry it across rather than fade one
     * copy out under another fading in.
     */
    private val nameHomeCard = android.graphics.RectF()
    private var nameHomeLeft = 0f
    private var nameHomeTitle = 0f
    private var nameHomeArtist = 0f
    private var nameHomeWidth = 0f
    private var nameHomeKnown = false
    private val namePoints = FloatArray(4)

    /** This frame's scroll, for the parts drawn on one page that belong to both. */
    private var pagingNow = 0f
    private var pagedNow = 0f

    /** How far onto the notification page the panel is, for the touch handler. */
    private var noticing = 0f

    /**
     * This frame's burn-in drift, RAW.
     *
     * Not the same number the canvas side is handed: that one arrives as
     * `dy + readoutPush - paged`, with the notice and the scroll already folded in. Taking
     * a rest position against it cancelled the wrong term and left the row's recorded home
     * sliding along with the scroll — so the buttons travelled to a destination that was
     * running away from them, which is what turned a transition into a slide.
     */
    private var dxNow = 0f
    private var dyNow = 0f

    private var mediaCentres: List<Float> = emptyList()

    /** In drawing order, matching [mediaCentres]. */
    private val mediaCommands = listOf(
        RearActivity.MEDIA_PREVIOUS, RearActivity.MEDIA_PLAY_PAUSE, RearActivity.MEDIA_NEXT,
    )

    /**
     * Which transport button a touch belongs to, or null if it missed the strip.
     *
     * The strip keeps the usual slop — the whole point is that this is pressed without
     * looking — but WITHIN it the nearest centre wins outright, so the padding can be as
     * generous as the surface needs without one button eating another.
     */
    /**
     * The only gesture the panel answers while locked.
     *
     * The knob must be TAKEN HOLD OF and CARRIED. Landing anywhere else does nothing —
     * not even begin — which is what stops the gesture degrading into "touch the left,
     * then touch the right". A pocket produces touches; it does not produce a touch that
     * starts in one named place and travels the width of the panel without lifting.
     *
     * Every branch returns true. The gesture is consumed whether or not it was the right
     * one, so a stray press is absorbed here rather than falling through to whatever
     * happens to be underneath.
     */
    private fun lockTouch(event: android.view.MotionEvent): Boolean {
        val band = markRegion()
        val h = band.height()
        // Vertically forgiving, and it can afford to be: the slider is the only target
        // on the panel, so there is nothing for a generous band to steal from. The X
        // axis is where the discrimination happens.
        val inBand = event.y >= band.top - LOCK_BAND_SLOP &&
            event.y <= band.bottom + LOCK_BAND_SLOP
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                lockGrabbed = inBand && LockSlider.grabs(event.x, lockProgress, h)
                if (lockGrabbed) {
                    // Where the gesture started, so the indicator moves WITH the finger
                    // rather than jumping to centre itself under it on the first move.
                    lockGrabX = event.x
                    lockGrabFrom = lockProgress
                    lockSpringAt = 0L
                    lockArmedAt = SystemClock.uptimeMillis()
                    lockExpiredSent = false
                    removeCallbacks(lockExpiryTick)
                    pressLock(true)
                    invalidate()
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (lockGrabbed) {
                    lockProgress =
                        LockSlider.progressFrom(lockGrabFrom, event.x - lockGrabX, h)
                    invalidate()
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (lockGrabbed) {
                    lockGrabbed = false
                    pressLock(false)
                    if (LockSlider.unlocks(lockProgress)) {
                        unlock()
                        bloomStart = lockAt
                    } else {
                        // Let it fall back rather than snapping. See LockSlider.SPRING_MS.
                        lockArmedAt = SystemClock.uptimeMillis()
                        lockExpiredSent = false
                        lockSpringFrom = lockProgress
                        lockSpringAt = lockArmedAt
                        invalidate()
                    }
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                // The system taking the gesture away is not a decision to unlock, however
                // far the knob had got. It falls back like any unfinished drag.
                if (lockGrabbed) {
                    lockGrabbed = false
                    pressLock(false)
                    lockArmedAt = SystemClock.uptimeMillis()
                    lockExpiredSent = false
                    lockSpringFrom = lockProgress
                    lockSpringAt = lockArmedAt
                    invalidate()
                }
            }
        }
        return true
    }

    /** The artwork slot, which is also the band the slider is drawn in. */
    private fun markRegion() = android.graphics.RectF(
        BAR_LEFT, Panel.HEIGHT - MARK_BOTTOM - LOCK_SLIDER_LIFT - MARK_H,
        BAR_RIGHT, (Panel.HEIGHT - MARK_BOTTOM - LOCK_SLIDER_LIFT).toFloat(),
    )

    private fun mediaAt(x: Float, y: Float): String? {
        val strip = mediaStrip ?: return null
        // ONLY ON THE PAGE THE BUTTONS ARE ON, at rest there. The strip is kept in its page's own
        // place, whichever page is showing (the scroll is taken back out of it, as the drift is),
        // and nothing clears it when another page comes up: with music playing, the readout's
        // transport — or the media page's, left behind — still answered where it would have
        // stood, which on the clock page is the weather's line (reported by a user, found by
        // reading, 2026-11-11: "ghost media controls over the weather widget").
        if (!pager.restingAt(mediaStripPage)) return null
        if (!near(strip, x, y)) return null
        val i = mediaCentres.indices.minByOrNull { kotlin.math.abs(mediaCentres[it] - x) }
            ?: return null
        return mediaCommands[i]
    }

    /** Set by RearActivity, which forwards the press to the main process. */
    var onMediaTap: ((String) -> Unit)? = null

    /**
     * On a transport button or the mute button. Two quick presses of one — skipping two
     * songs, pause and play again — are a double tap to RearActivity's detector, and must
     * not put the panel to sleep.
     */
    fun onMediaControl(x: Float, y: Float): Boolean = mediaAt(x, y) != null || near(muteButton, x, y)

    /**
     * On anything a single tap presses on its way up: the media controls above, and the
     * camera and close buttons (the mascot, in ambient) — tested as onTouchEvent tests them.
     * A double tap is only seen on its second touch, so the first had already pressed what
     * it landed on: a sleep double tap in the camera's corner opened the camera. The same
     * answer as the media controls': two quick presses of a button are the button's, never
     * a sleep. Nothing counts while locked — the slider is the only target then.
     */
    private var lastWidgetTapAt = 0L

    private fun widgetTapAt(x: Float, y: Float): Int {
        val weatherMainActive = config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER && pager.restingAt(clockPage)
        val smallTimerActive = !config.effectiveWidgets.fullscreen && pager.restingAt(clockPage)
        val fullWidgetsActive = config.effectiveWidgets.fullscreen && pager.restingAt(fullscreenWidgetsPage())
        val carouselMoving = fullWidgetsActive && config.effectiveWidgets.fullscreenCarousel &&
            (widgetCarouselDragging || widgetCarouselAt != 0L)
        if (ambient || carouselMoving || (!smallTimerActive && !fullWidgetsActive && !weatherMainActive)) return 0
        val touchOffsetX = if (config.effectiveWidgets.fullscreen || weatherMainActive) 0f else widgetsDx
        val touchOffsetY = when {
            weatherMainActive -> 0f
            config.effectiveWidgets.fullscreen -> widgetsFullscreenDy
            else -> widgetsDy
        }
        val extActive = widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime()).active
        val alarmActive = widgetsRenderer.resolvedAlarm(config).active
        val tx = x - touchOffsetX
        val ty = y - touchOffsetY
        val weatherPillVisible = weatherMainActive ||
            (config.effectiveWidgets.weather.frame.enabled && (smallTimerActive || fullWidgetsActive))
        return when {
            alarmActive && widgetsRenderer.extAlarmSnoozeBounds.contains(tx, ty) -> 6
            alarmActive && widgetsRenderer.extAlarmDismissBounds.contains(tx, ty) -> 7
            extActive && widgetsRenderer.extTimerResetBounds.contains(tx, ty) -> 5
            extActive && widgetsRenderer.extTimerToggleBounds.contains(tx, ty) -> 4
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localMinusBounds.contains(tx, ty) -> 8
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localPlusBounds.contains(tx, ty) -> 9
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localStartBounds.contains(tx, ty) -> 10
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localPreset1Bounds.contains(tx, ty) -> 11
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localPreset2Bounds.contains(tx, ty) -> 12
            !extActive && config.effectiveWidgets.clockTimer.frame.enabled && widgetsRenderer.localPreset3Bounds.contains(tx, ty) -> 13
            config.effectiveWidgets.timer.frame.enabled && widgetsRenderer.timerResetBounds.contains(tx, ty) -> 2
            config.effectiveWidgets.timer.frame.enabled && widgetsRenderer.timerToggleBounds.contains(tx, ty) -> 1
            config.effectiveWidgets.note.frame.enabled && config.effectiveWidgets.note.showTapCounter && widgetsRenderer.noteCounterBounds.contains(tx, ty) -> 3
            weatherPillVisible && widgetsRenderer.weatherClockPillBounds.contains(tx, ty) -> 14
            else -> 0
        }
    }

    fun onTapTarget(x: Float, y: Float): Boolean {
        if (onMediaControl(x, y)) return true
        if (locked) return false
        if (widgetTapAt(x, y) != 0) return true
        val onWidgets = !ambient && (
            (!config.effectiveWidgets.fullscreen && pager.restingAt(clockPage)) ||
                (config.effectiveWidgets.fullscreen && pager.restingAt(fullscreenWidgetsPage()))
            )
        if (onWidgets && SystemClock.uptimeMillis() - lastWidgetTapAt < 1_000L) return true
        val onCamera = !ambient && (near(cameraButton, x, y) || near(weatherCameraButton, x, y))
        val onClose = (config.showClose || config.showCloseInfo) &&
            if (ambient) near(mascotButton, x, y) else near(closeButton, x, y)
        return onCamera || onClose
    }

    private fun near(r: android.graphics.RectF?, x: Float, y: Float): Boolean {
        val b = r ?: return false
        return x >= b.left - CAMERA_SLOP && x <= b.right + CAMERA_SLOP &&
            y >= b.top - CAMERA_SLOP && y <= b.bottom + CAMERA_SLOP
    }

    /**
     * Inside a target on the X axis alone.
     *
     * For the volume strip, where the Y axis is the reading and cannot also be the test:
     * running off the top is how you ask for maximum, so treating it as leaving the
     * control would cancel the gesture at exactly the moment it succeeded.
     */
    private fun within(r: android.graphics.RectF?, x: Float): Boolean {
        val b = r ?: return false
        return x >= b.left - CAMERA_SLOP && x <= b.right + CAMERA_SLOP
    }

    @Suppress("ClickableViewAccessibility")   // the rear panel has no accessibility path
    private var noticeEdge = false
    private var noticeEdgeTaken = false
    private var noticeEdgeX = 0f
    private var noticeEdgeY = 0f

    /**
     * A drag down from the top edge's right half is the notifications' pull, on every page: the
     * shell service opens the list (ShellNotices), so here it only must not also move the page.
     * A tap there is still whatever it was, and the gesture is only taken once it is that drag;
     * whatever had begun under it is cancelled.
     */
    /**
     * A drag up from the bottom edge is the portal's pull (the shell opens its sheet, PortalPull): here
     * it only must not also turn the page. A finger drifting sideways on its way up was taken as a
     * page swipe too, and the sheet opened over the next page (the owner, 2026-11-09). Taken once it
     * goes up more than across, and quickly — before the pager's own slop would have it; whatever had
     * begun under it is cancelled. A plainly sideways swipe from there still turns the page.
     */
    private var portalEdge = false
    private var portalEdgeTaken = false
    private var portalEdgeX = 0f
    private var portalEdgeY = 0f

    private fun portalPullTouch(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                portalEdgeTaken = false
                portalEdgeX = event.x
                portalEdgeY = event.y
                portalEdge = !aod && PortalPull.startsPull(event.x, event.y, Panel.CUTOUT_RIGHT.toFloat())
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val up = portalEdgeY - event.y
                if (portalEdge && !portalEdgeTaken && up >= PORTAL_TAKE && up > kotlin.math.abs(event.x - portalEdgeX)) {
                    portalEdge = false
                    val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    onTouchEvent(cancel)
                    cancel.recycle()
                    portalEdgeTaken = true
                }
                return portalEdgeTaken
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                val taken = portalEdgeTaken
                portalEdge = false
                portalEdgeTaken = false
                return taken
            }
        }
        return false
    }

    private fun noticePullTouch(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                noticeEdgeTaken = false
                noticeEdgeX = event.x
                noticeEdgeY = event.y
                noticeEdge = !aod &&
                    !(!ccOpen && ccGesture) &&
                    NoticeShade.startsPull(event.x, event.y, Panel.CUTOUT_RIGHT.toFloat(), swapped = config.swapTopPulls)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dy = event.y - noticeEdgeY
                val slop = if (widgetTapAction == 14) DRAG_SLOP else EdgeGestures.EDGE_SLOP
                if (noticeEdge && !noticeEdgeTaken && dy >= slop && dy >= kotlin.math.abs(event.x - noticeEdgeX) * 0.75f) {
                    noticeEdge = false
                    val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    onTouchEvent(cancel)
                    cancel.recycle()
                    if (ccOpen) closeControlCenter()
                    noticeEdgeTaken = true
                }
                return noticeEdgeTaken
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                val taken = noticeEdgeTaken
                noticeEdge = false
                noticeEdgeTaken = false
                return taken
            }
        }
        return false
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            onInteraction?.invoke()
            // A FINGER IS PROOF OF A LIT SCREEN, and it is the backstop for the whole
            // sleeping arrangement. Everything below stops drawing on the strength of a
            // display-state callback; if one is ever missed, the panel would sit frozen
            // with no timer left to rescue it. Nobody taps a display they cannot see, so
            // a touch says the callback was wrong more reliably than any heartbeat.
            displayAwake = true
        }
        if (!interactive) return false
        // The control centre, when it is open or being pulled: it has the whole surface.
        if (controlCenterTouch(event)) return true
        // LOCKED MEANS LOCKED. Every other target on this panel is skipped entirely —
        // not tested and rejected, never reached — so there is no path by which a
        // pocket can press play, change the volume or turn the page. The slider is the
        // only thing with an answer, and it consumes the gesture either way so that
        // nothing underneath sees it.
        if (locked) return lockTouch(event)
        if (selectorTouch(event)) return true
        if (noticePullTouch(event)) return true
        if (portalPullTouch(event)) return true
        if (snap.touch(event, SystemClock.uptimeMillis())) return true
        if (liveTouch(event)) return true
        val onCamera = !ambient && (near(cameraButton, event.x, event.y) || near(weatherCameraButton, event.x, event.y))
        // In ambient mode the whole panel is the way back, not just the button. The
        // mascot is walking and the button is a 16-unit disc on the back of a phone
        // being held — asking someone to hit either is asking them to look at it, which
        // is the one thing this surface cannot be used for.
        // In ambient, ONLY the mascot brings the panel back. Tapping anywhere was
        // forgiving but it made the whole rear display inert to everything else, and the
        // mascot is a deliberate target: it is the one thing drawn there, and it is
        // where the button turned into.
        val onClose =
            if (ambient) near(mascotButton, event.x, event.y)
            else near(closeButton, event.x, event.y)
        // The transport buttons, which exist only while the row is up and never in
        // ambient mode — the readout has been swept away, and with it the slot they
        // live in. Nothing here needs a showMedia check: the strip is null unless the
        // row was actually drawn.
        val onMedia = if (ambient) null else mediaAt(event.x, event.y)
        val onMute = !ambient && near(muteButton, event.x, event.y)
        // Checked after mute, so the button wins where their slop regions overlap: it
        // sits inside the volume area, and a press meant for mute that instead began a
        // volume drag would look identical and do the wrong thing.
        val onVolume = !ambient && !onMute && near(volumeBar, event.x, event.y)
        // The open area, which is everything above the buttons that is not the strip.
        // A scrub is only offered where there is something to scrub to: a live stream or
        // a player that reports no timeline has no position to drag, and a dial that
        // followed the finger and then sprang back would be a control that lies.
        val onScrub = !ambient && !onMute && !onVolume &&
            (media?.durationMs ?: 0L) > 0L && near(scrubBar, event.x, event.y)
        val tappedWidgetAction = widgetTapAt(event.x, event.y)
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            widgetTapAction = tappedWidgetAction
            if (tappedWidgetAction != 0) lastWidgetTapAt = SystemClock.uptimeMillis()
        }
        val hit = onCamera || onMedia != null || onVolume || onScrub || onMute ||
            widgetTapAction != 0 || ((config.showClose || config.showCloseInfo) && onClose)

        return when (event.actionMasked) {
            // Claim the gesture on the way down if it started on a target, so a slight
            // drag still counts — a finger on the back of a phone is not steady, and
            // without claiming it there is no ACTION_UP to act on.
            //
            // And claim it when there is anywhere to page to, whether or not it landed on
            // anything: a drag has to be watched from the start to be recognised at all.
            android.view.MotionEvent.ACTION_DOWN -> {
                drag = Drag.UNDECIDED
                downX = event.x
                downY = event.y
                dragInBounds = true
                volumeDragArmed = onVolume
                scrubDragArmed = onScrub
                volumeDownY = event.y
                volumeDownGhost = mutedFrom
                volumeDownLevel = if (onVolume) {
                    audio?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)?.toFloat() ?: 0f
                } else 0f
                // All three are armed on the way down; which one gets the gesture is
                // decided on the first move that clears the slop.
                pager.onDown(event.y, SystemClock.uptimeMillis(), event.eventTime)
                gestureVx = 0f; gestureVy = 0f
                gestureLastX = event.x; gestureLastY = event.y; gestureLastAt = event.eventTime
                removeCallbacks(selectorLongPress)
                selectorLongPressArmed = !aod && !ambient &&
                    pager.restingAt(clockPage) && !onCamera && onMedia == null && !onClose && widgetTapAction == 0
                if (selectorLongPressArmed) {
                    postDelayed(selectorLongPress, 420L)
                }
                // The notifications are the shell's list now (ShellNotices), pulled down from
                // the top edge on any page: the clock page keeps no wheel of its own.
                hit || (!ambient && pager.enabled()) || onVolume || onScrub || selectorLongPressArmed
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                trackGesture(event.x, event.y, event.eventTime)
                val dxTravel = Math.abs(event.x - downX)
                val dyTravel = Math.abs(event.y - downY)
                val slop = if (widgetTapAction == 14) DRAG_SLOP * 2f else DRAG_SLOP
                if (drag == Drag.UNDECIDED && maxOf(dxTravel, dyTravel) >= slop) {
                    widgetTapAction = 0
                    selectorLongPressArmed = false
                    removeCallbacks(selectorLongPress)
                    // Region AND axis, both. Each control owns one direction in one
                    // place, so the other two remain reachable from inside it.
                    val sideways = dxTravel > dyTravel
                    drag = when {
                        !sideways && volumeDragArmed -> Drag.VOLUME
                        sideways && scrubDragArmed -> Drag.SCRUB
                        sideways && config.effectiveWidgets.fullscreen && config.effectiveWidgets.fullscreenCarousel &&
                            pager.restingAt(fullscreenWidgetsPage()) &&
                            widgetCarouselCount(SystemClock.uptimeMillis()) > 1 &&
                            !(liveOn() && downX > Panel.WIDTH - 72f) -> {
                            widgetCarouselFrom = currentWidgetCarousel(SystemClock.uptimeMillis())
                            widgetCarouselDragging = true
                            Drag.WIDGET_SWIPE
                        }
                        // Swipe in from the right on the clock screen opens Rear Moments when something
                        // has been added; otherwise opens Live Activities if enabled.
                        sideways && event.x < downX && snapOn() && pager.restingAt(clockPage) &&
                            side.position(android.os.SystemClock.uptimeMillis()) < 0.01f -> {
                            snap.grab(downX, android.os.SystemClock.uptimeMillis())
                            Drag.SNAP
                        }
                        sideways && event.x < downX && liveOn() -> {
                            side.grab(downX, android.os.SystemClock.uptimeMillis())
                            Drag.SIDE
                        }
                        else -> Drag.PAGE
                    }
                    // NO auto-unmute here any more. It used to fire on the first move,
                    // on the reasoning that raising the volume on a muted stream should
                    // start from where it was muted rather than fight the mute — but the
                    // effect was that the volume control could do exactly one thing while
                    // muted, which was cancel the mute. A drag now moves the ghost and
                    // leaves the silence alone; see dragVolume.
                }
                when (drag) {
                    Drag.VOLUME -> {
                        // No bounds test and nothing to take back: this applies live, and
                        // a relative drag has no absolute position to be outside of. The
                        // way to undo it is to drag the other way, which is how it has
                        // always worked and is the reason it needs no ceremony.
                        dragVolume(event.y)
                        true
                    }
                    Drag.SCRUB -> {
                        dragInBounds = near(scrubBar, event.x, event.y)
                        val area = scrubBar
                        if (area != null) {
                            scrubTo =
                                MediaPage.scrubFraction(event.x, area.left, area.right)
                        }
                        invalidate()
                        true
                    }
                    Drag.PAGE -> {
                        if (pager.enabled() &&
                            pager.onMove(event.y, event.eventTime)
                        ) {
                            invalidate()
                        }
                        true
                    }
                    Drag.SIDE -> {
                        side.drag(event.x, android.os.SystemClock.uptimeMillis())
                        invalidate()
                        true
                    }
                    Drag.SNAP -> {
                        snap.drag(event.x, android.os.SystemClock.uptimeMillis())
                        invalidate()
                        true
                    }
                    Drag.WIDGET_SWIPE -> {
                        val maxIdx = (widgetCarouselCount(SystemClock.uptimeMillis()) - 1).coerceAtLeast(0).toFloat()
                        val deltaPages = (downX - event.x) / (Panel.WIDTH + RearWidgetsRenderer.CAROUSEL_GAP)
                        widgetCarouselFloat = (widgetCarouselFrom + deltaPages).coerceIn(-0.28f, maxIdx + 0.28f)
                        invalidate()
                        true
                    }
                    Drag.UNDECIDED -> hit
                    // The control centre's: handled before this, never reached here.
                    Drag.CC, Drag.CC_SWITCH, Drag.BRIGHT -> true
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                selectorLongPressArmed = false
                removeCallbacks(selectorLongPress)
                widgetTapAction = 0
                if (drag == Drag.WIDGET_SWIPE) {
                    val now = SystemClock.uptimeMillis()
                    widgetCarouselFrom = widgetCarouselFloat
                    widgetCarouselVel = 0f
                    widgetCarouselMs = ControlCenter.settleMs(kotlin.math.abs(widgetCarouselTarget - widgetCarouselFrom) * (Panel.WIDTH + RearWidgetsRenderer.CAROUSEL_GAP), 0f)
                    widgetCarouselAt = now
                    widgetCarouselDragging = false
                }
                if (drag == Drag.SIDE) side.release(event.x, android.os.SystemClock.uptimeMillis())
                if (drag == Drag.SNAP) snap.release(event.x, android.os.SystemClock.uptimeMillis())
                // The system taking the gesture away is not a decision to commit to it.
                endDrag(commit = false)
                pager.cancel(SystemClock.uptimeMillis())
                invalidate()
                false
            }
            android.view.MotionEvent.ACTION_UP -> {
                selectorLongPressArmed = false
                removeCallbacks(selectorLongPress)
                if (drag == Drag.WIDGET_SWIPE) {
                    val now = android.os.SystemClock.uptimeMillis()
                    val maxIdx = (widgetCarouselCount(now) - 1).coerceAtLeast(0)
                    val velocityX = if (event.eventTime - gestureLastAt > 80L) 0f else gestureVx
                    val nextTarget = carouselDestination(widgetCarouselFrom, widgetCarouselFloat, velocityX, maxIdx, 0.22f)
                    val span = Panel.WIDTH + RearWidgetsRenderer.CAROUSEL_GAP
                    val towardPx = if (nextTarget > widgetCarouselFloat) -velocityX else velocityX
                    val cappedPx = minOf(towardPx.coerceAtLeast(0f), ControlCenter.SPEED_MAX)
                    val dir = if (nextTarget > widgetCarouselFloat) 1f else -1f
                    widgetCarouselFrom = widgetCarouselFloat
                    widgetCarouselTarget = nextTarget
                    widgetCarouselVel = dir * (cappedPx / span)
                    widgetCarouselMs = ControlCenter.settleMs(kotlin.math.abs(nextTarget - widgetCarouselFrom) * span, cappedPx)
                    widgetCarouselAt = now
                    widgetCarouselDragging = false
                    drag = Drag.UNDECIDED
                    invalidate()
                    return true
                }
                if (drag == Drag.SIDE || drag == Drag.SNAP) {
                    if (drag == Drag.SIDE) side.release(event.x, android.os.SystemClock.uptimeMillis())
                    else snap.release(event.x, android.os.SystemClock.uptimeMillis())
                    drag = Drag.UNDECIDED
                    pager.onUp(SystemClock.uptimeMillis(), event.eventTime)
                    invalidate()
                    return true
                }
                if (drag == Drag.VOLUME || drag == Drag.SCRUB) {
                    if (drag == Drag.VOLUME) dragVolume(event.y)
                    endDrag(commit = dragInBounds)
                    return true
                }
                drag = Drag.UNDECIDED
                // A drag is not a tap, and must not also fire whatever it started on.
                // Without this, letting go of a page swipe that happened to begin over
                // the close button closed the panel.
                if (pager.dragging) {
                    pager.onUp(SystemClock.uptimeMillis(), event.eventTime)
                    invalidate()
                    return true
                }
                pager.onUp(SystemClock.uptimeMillis(), event.eventTime)
                if (pager.animating()) invalidate()
                val pillReleaseOk = widgetTapAction == 14 && (
                    tappedWidgetAction == 14 ||
                        (
                            drag == Drag.UNDECIDED &&
                                (config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER || config.effectiveWidgets.weather.frame.enabled) &&
                                near(widgetsRenderer.weatherClockPillBounds, event.x, event.y)
                            )
                    )
                if (widgetTapAction != 0 && tappedWidgetAction != widgetTapAction && !pillReleaseOk) {
                    widgetTapAction = 0
                    return true
                }
                when {
                    widgetTapAction in 1..14 -> {
                        lastWidgetTapAt = SystemClock.uptimeMillis()
                        when (widgetTapAction) {
                            14 -> {
                                showBriefToast("Refreshing weather...")
                                onWeatherRefreshTap?.invoke()
                            }
                            3 -> widgetsRenderer.incrementNoteCounter()
                            13 -> widgetsRenderer.setLocalPresetMinutesValue(10)
                            12 -> widgetsRenderer.setLocalPresetMinutesValue(5)
                            11 -> widgetsRenderer.setLocalPresetMinutesValue(1)
                            10 -> {
                                widgetsRenderer.startLocalRearTimer(config, SystemClock.elapsedRealtime())
                                checkActiveAlarmOrTimerFocus()
                            }
                            9 -> widgetsRenderer.adjustLocalPresetMinutes(+1, config)
                            8 -> widgetsRenderer.adjustLocalPresetMinutes(-1, config)
                            7 -> {
                                val alarm = widgetsRenderer.resolvedAlarm(config)
                                val cmd = if (alarm.ringing) RearActivity.ALARM_CMD_DISMISS else RearActivity.ALARM_CMD_CANCEL
                                onExternalAlarmCommand?.invoke(alarm, cmd)
                                widgetsRenderer.triggerAlarmDismiss(alarm)
                            }
                            6 -> {
                                val alarm = widgetsRenderer.resolvedAlarm(config)
                                if (alarm.ringing) {
                                    onExternalAlarmCommand?.invoke(alarm, RearActivity.ALARM_CMD_SNOOZE)
                                    widgetsRenderer.triggerAlarmDismiss(alarm)
                                }
                            }
                            5 -> {
                                val ext = widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime())
                                if (ext.active) {
                                    if (widgetsRenderer.isLocalRearTimerActive()) {
                                        widgetsRenderer.dismissOrCancelLocalRearTimer()
                                        onLocalTimerRinging?.invoke(false)
                                    } else {
                                        val cmd = if (ext.ringing) RearActivity.TIMER_CMD_DISMISS else RearActivity.TIMER_CMD_CANCEL
                                        onExternalTimerCommand?.invoke(ext, cmd)
                                        widgetsRenderer.cancelExternalTimerOptimistic(config)
                                    }
                                }
                            }
                            4 -> {
                                val ext = widgetsRenderer.resolvedTimer(SystemClock.elapsedRealtime())
                                if (ext.active && !ext.ringing) {
                                    val updated = widgetsRenderer.toggleLocalOrExternalTimer(SystemClock.elapsedRealtime())
                                    if (updated != null) {
                                        val cmd = if (ext.running) RearActivity.TIMER_CMD_PAUSE else RearActivity.TIMER_CMD_RESUME
                                        onExternalTimerCommand?.invoke(ext, cmd)
                                    }
                                }
                            }
                            2 -> widgetsRenderer.timerRuntime.reset(config.effectiveWidgets.timer)
                            1 -> widgetsRenderer.timerRuntime.toggle(SystemClock.elapsedRealtime(), config.effectiveWidgets.timer)
                        }
                        invalidate()
                    }
                    onCamera -> onCameraTap?.invoke()
                    // Before the close branch: a transport press is a press on the
                    // readout, not a request to sweep it away.
                    onMute -> toggleMute()
                    onMedia != null -> {
                        val now = android.os.SystemClock.uptimeMillis()
                        when (onMedia) {
                            // A skip we ASKED FOR, which is the case the guard exists
                            // for and the case it was missing. It used to be inferred
                            // from the title changing, and a skip that drops the session
                            // never produces one to compare: `active` goes false, so
                            // there is no new title, and when the track returns there is
                            // no old one left to have changed from.
                            RearActivity.MEDIA_NEXT,
                            RearActivity.MEDIA_PREVIOUS,
                            -> skipUntil = now + SKIP_GUARD_MS
                            // And a toggle we asked for, which needs the opposite: the
                            // player's answer to our own button press is evidence, and
                            // waiting half a second to believe it is lag on the one
                            // press where the user already knows what they did.
                            RearActivity.MEDIA_PLAY_PAUSE -> {
                                expecting = !playGate.shown
                                expectingUntil = now + EXPECT_MS
                            }
                        }
                        onMediaTap?.invoke(onMedia)
                    }
                    // ONLY the close button, never a general "something was hit".
                    //
                    // This tested `hit`, which was correct while the only two targets
                    // were the camera and the close button. Every target added since
                    // joined `hit`, so by the time the volume area existed a tap anywhere
                    // above the transport row swept the whole panel away — the media page
                    // behaved as one enormous close button.
                    onClose -> {
                        val now = android.os.SystemClock.elapsedRealtime()
                        ambient = !ambient
                        // Continue from wherever the sweep is, not from the start. The
                        // duration shrinks with the distance left, so turning it around
                        // near the end is near-instant rather than a full crossing.
                        rippleFrom = ambientSweep(now)
                        rippleTo = if (ambient) 1f else 0f
                        // From the finger, whichever direction we are going.
                        rippleCx = event.x
                        rippleCy = event.y
                        rippleStart = now
                        invalidate()
                    }
                }
                widgetTapAction = 0
                hit
            }
            else -> false
        }
    }

    /**
     * A camera, in the corner the artwork does not reach.
     *
     * Bottom-right specifically: the mark region ends at BAR_RIGHT and the lens column
     * owns the left, so this is the one part of the panel with nothing in it. It is also
     * the furthest point from the rings, which matters because it is the only thing here
     * that can be pressed by accident.
     *
     * The glyph is traced from the same Terminess Nerd Font as the clock and the
     * battery, by the same generator. It was hand-drawn from rectangles first, and sat
     * beside two traced icons looking exactly like what it was.
     */
    /**
     * Draw something at reduced opacity, through a layer.
     *
     * A layer rather than an alpha on the paint, because both of these are built from
     * more than one colour: the close button is a filled disc with its cross knocked out
     * in the BACKGROUND colour, and making that translucent would show the panel through
     * the hole while the disc around it was still half there — the cross would stop being
     * a hole and start being a grey X. Compositing the finished button and fading that
     * keeps it a button the whole way out.
     *
     * The bounds are generous on purpose. They only decide how much of the canvas the
     * layer covers, and both of these are small corner glyphs that the burn-in drift
     * moves by a few units; a rect measured exactly would clip its own subject.
     */
    private inline fun fading(
        canvas: Canvas,
        bounds: android.graphics.RectF,
        alpha: Float,
        draw: () -> Unit,
    ) {
        if (alpha >= 0.999f) { draw(); return }
        canvas.saveLayerAlpha(bounds, (255 * alpha).toInt().coerceIn(0, 255))
        draw()
        canvas.restore()
    }

    /** Room for the camera glyph, its margin and the drift. See [fading]. */
    // The whole button and its glass disc, with room: it started FADE_PAD from the right
    // edge, which cut the camera through its middle for as long as a fade ran — the
    // deferred glass button records the clip it was given, and this layer's bounds were it.
    private fun cameraFadeBounds(shiftY: Float = 0f, transformWeight: Float = 1f): android.graphics.RectF {
        val rect = android.graphics.RectF(
            Panel.WIDTH - CAMERA_H * 3f - FADE_PAD, Panel.HEIGHT - MARK_BOTTOM - MARK_H - FADE_PAD + shiftY,
            Panel.WIDTH.toFloat() + FADE_PAD, Panel.HEIGHT.toFloat() + FADE_PAD + shiftY,
        )
        if (transformWeight > 0.001f) {
            val dpToPanel = PanelConfig.PANEL_DP
            val cScale = 1f + (config.cameraScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX) - 1f) * transformWeight
            val cDx = config.cameraOffsetX.coerceIn(PanelConfig.CAMERA_OFFSET_X_MIN, PanelConfig.CAMERA_OFFSET_X_MAX) * dpToPanel * transformWeight
            val cDy = config.cameraOffsetY.coerceIn(PanelConfig.CAMERA_OFFSET_Y_MIN, PanelConfig.CAMERA_OFFSET_Y_MAX) * dpToPanel * transformWeight
            val cRot = config.cameraRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX) * transformWeight
            val centreY = Panel.HEIGHT - MARK_BOTTOM - MARK_H / 2f
            val h = CAMERA_H
            val w = h * Glyphs.aspect(PanelIcons.CAMERA, config.theme)
            val margin = Panel.HEIGHT - (centreY + h / 2f)
            val pivotX = Panel.WIDTH - margin - w / 2f
            val pivotY = centreY + shiftY
            applyElementTransformToBand(rect, pivotX, pivotY, cDx, cDy, cScale, cRot)
            rect.inset(-48f, -48f)
        }
        return rect
    }

    /** The same for the close button, in the opposite corner. */
    /**
     * How far down the extras row moves to hang in the bottom-right corner with the same
     * air under it as it has above it at the top right — the glass card's rect on GLASS,
     * the icons' and baselines' extent on ORIGINAL.
     */
    private fun closeFadeBounds() = android.graphics.RectF(
        CLOSE_CX - CLOSE_R - FADE_PAD, CLOSE_CY - CLOSE_R - FADE_PAD,
        CLOSE_CX + CLOSE_R + FADE_PAD, CLOSE_CY + CLOSE_R + FADE_PAD,
    )

    /**
     * The camera and the controller when both the readout and the clock page show them: one
     * button each, travelling from its place on one page to its place on the other as the
     * pages turn ([noticing]), its colour and its fade blending between the two pages' — not
     * two buttons scrolling away with their pages. [readoutDy] is where the readout stands
     * (the notice's push, and how far it has paged down towards the media page, which it
     * still scrolls away with).
     */
    private fun drawSharedButtons(
        canvas: Canvas, dx: Float, dy: Float, camera: Boolean, close: Boolean, unlocked: Float, readoutDy: Float,
    ) {
        val t = noticing
        val awake = 1f - backdropFade(frameNowMs)
        canvas.save()
        canvas.translate(dx, dy)
        if (camera) {
            val alpha = unlocked + (awake - unlocked) * t
            if (alpha > 0.004f) {
                // Both pages keep it in the readout's corner: on the clock page it steps down
                // out of the slider's way as the slider arrives (see drawNoticePage's caller).
                val drop = lockSwap(frameNowMs) * (markRegion().height() + LOCK_BAND_SLOP)
                val shift = readoutDy + (drop - readoutDy) * t
                val h = CAMERA_H
                val centreY = Panel.HEIGHT - MARK_BOTTOM - MARK_H / 2f
                val margin = Panel.HEIGHT - (centreY + h / 2f)
                val at = PointF(Panel.WIDTH - margin, centreY + h / 2f + shift)
                val ink = RampColor.lerp(colorFor("camera", config.cameraTint), colorFor("camera:info", config.cameraInfoTint), t)
                fading(canvas, cameraFadeBounds(shiftY = shift, transformWeight = t), alpha) {
                    drawCamera(canvas, dx, dy, at, alpha = alpha, ink = ink, transformWeight = t)
                }
            } else cameraButton = null
        }
        if (close) {
            val present = unlocked * awake
            val alpha = unlocked + (present - unlocked) * t
            if (alpha > 0.004f) {
                // The readout's top-left, by the masthead; the clock page's bottom-left,
                // under the bay the rings leave.
                val fromX = CLOSE_CX
                val fromY = (if (firstCardTop > 0f) firstCardTop / 2f else CLOSE_CY) + readoutDy
                val toX = RING_BAY_X
                val toY = Panel.HEIGHT - CORNER_MARGIN - CLOSE_R
                val e = Tween.easeInOut(t)
                val at = PointF(fromX + (toX - fromX) * e, fromY + (toY - fromY) * e)
                val ink = RampColor.lerp(colorFor("close", config.closeColor), colorFor("close:info", config.closeInfoTint), t)
                fading(canvas, android.graphics.RectF(
                    at.x - CLOSE_R - FADE_PAD, at.y - CLOSE_R - FADE_PAD,
                    at.x + CLOSE_R + FADE_PAD, at.y + CLOSE_R + FADE_PAD,
                ), alpha) {
                    drawClose(canvas, dx, dy, at, alpha = alpha, ink = ink)
                }
            } else closeButton = null
        }
        canvas.restore()
    }

    private fun drawCamera(
        canvas: Canvas, dx: Float, dy: Float, at: PointF? = null, alpha: Float = 1f,
        /** The page's own colour, and the name it eases under — see PanelConfig.showCameraInfo. */
        tint: Int = config.cameraTint, key: String = "camera",
        /** A colour already worked out — the shared button's blend — taken as it is. */
        ink: Int? = null,
        transformWeight: Float = if (key == "camera:info") 1f else 0f,
    ) {
        val visibleAlpha = alpha * (1f - sleepBackdropFade)
        if (visibleAlpha <= 0.004f) {
            cameraButton = null
            return
        }
        val h = CAMERA_H
        val w = h * Glyphs.aspect(PanelIcons.CAMERA, config.theme)
        val centreY = Panel.HEIGHT - MARK_BOTTOM - MARK_H / 2f
        val margin = Panel.HEIGHT - (centreY + h / 2f)
        val bottom = at?.y ?: (centreY + h / 2f)
        val right = at?.x ?: (Panel.WIDTH - margin)
        val dpToPanel = PanelConfig.PANEL_DP
        val tw = transformWeight.coerceIn(0f, 1f)
        val targetCamScale = 1f + (config.cameraScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX) - 1f) * tw
        val targetCamDx = config.cameraOffsetX.coerceIn(PanelConfig.CAMERA_OFFSET_X_MIN, PanelConfig.CAMERA_OFFSET_X_MAX) * dpToPanel * tw
        val targetCamDy = config.cameraOffsetY.coerceIn(PanelConfig.CAMERA_OFFSET_Y_MIN, PanelConfig.CAMERA_OFFSET_Y_MAX) * dpToPanel * tw
        val targetCamRot = config.cameraRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX) * tw
        val cScale = ease("camera:user-scale", targetCamScale, 150f, linear = true)
        val cDx = ease("camera:user-ox", targetCamDx, 150f, linear = true)
        val cDy = ease("camera:user-oy", targetCamDy, 150f, linear = true)
        val cRot = ease("camera:user-rot", targetCamRot, 150f, linear = true)
        val pivotX = right - w / 2f
        val pivotY = bottom - h / 2f

        val uSaved = saveAndApplyElementTransform(canvas, pivotX, pivotY, cDx, cDy, cScale, cRot)
        try {
            glassButton(
                canvas, pivotX, pivotY, h, discH = MediaLayout.GLYPH_H, alpha = visibleAlpha,
                glassKey = com.newrearui.launcher.data.GlassElementKey.CAMERA,
                glassGroupEnabled = config.glassOnDateBattery,
            ) { c ->
                extras.color = ink ?: colorFor(key, tint)
                drawIcon(c, PanelIcons.CAMERA, right - w - (h - w) / 2f, bottom - h, h)
            }
        } finally {
            if (uSaved >= 0) canvas.restoreToCount(uSaved)
        }

        val hitRect = android.graphics.RectF(
            right - w + dx, bottom - h + dy, right + dx, bottom + dy,
        )
        applyElementTransformToBand(hitRect, pivotX + dx, pivotY + dy, cDx, cDy, cScale, cRot)
        cameraButton = hitRect
    }

    /** Places the Weather clock-pill-styled camera launch button in the middle-left gap mirrored from PIN X. */
    private fun drawWeatherCameraButton(
        canvas: Canvas,
        dx: Float,
        dy: Float,
        alpha: Float,
        recordHit: Boolean = true,
    ) {
        val visibleAlpha = alpha * (1f - sleepBackdropFade)
        if (visibleAlpha <= 0.004f) {
            if (recordHit) weatherCameraButton = null
            return
        }
        val closeBox = betweenCamerasLockBox()
        drawWeatherPillCameraButton(canvas, closeBox, alpha = visibleAlpha)
        if (recordHit) {
            weatherCameraButton = android.graphics.RectF(
                closeBox.left + dx, closeBox.top + dy,
                closeBox.right + dx, closeBox.bottom + dy,
            )
        }
    }

    private var rearToastText: String? = null
    private var rearToastAtMs = 0L
    private val rearToastPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rearToastRect = android.graphics.RectF()

    fun showBriefToast(message: String) {
        rearToastText = message
        rearToastAtMs = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun drawRearToast(canvas: Canvas) {
        val text = rearToastText ?: return
        val elapsed = (SystemClock.uptimeMillis() - rearToastAtMs).coerceAtLeast(0L)
        val totalMs = 2_000L
        if (elapsed >= totalMs) {
            rearToastText = null
            return
        }
        animating = true
        val fadeIn = (elapsed / 140f).coerceIn(0f, 1f)
        val fadeOut = ((totalMs - elapsed) / 220f).coerceIn(0f, 1f)
        val alpha = minOf(fadeIn, fadeOut).coerceIn(0f, 1f)
        if (alpha <= 0.004f) return
        val cx = (Panel.CUTOUT_RIGHT + Panel.WIDTH) * 0.5f
        val cy = Panel.HEIGHT - 54f
        extras = extrasBody
        extras.textSize = typed(24f)
        extras.textAlign = Paint.Align.CENTER
        val tw = extras.measureText(text)
        val pw = tw + 52f
        val ph = 52f
        rearToastRect.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f)
        rearToastPaint.style = Paint.Style.FILL
        rearToastPaint.color = android.graphics.Color.argb((220 * alpha).toInt().coerceIn(0, 255), 24, 26, 32)
        canvas.drawRoundRect(rearToastRect, ph * 0.5f, ph * 0.5f, rearToastPaint)
        rearToastPaint.style = Paint.Style.STROKE
        rearToastPaint.strokeWidth = 1.4f
        rearToastPaint.color = android.graphics.Color.argb((64 * alpha).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(rearToastRect, ph * 0.5f, ph * 0.5f, rearToastPaint)
        extras.color = android.graphics.Color.argb((248 * alpha).toInt().coerceIn(0, 255), 255, 255, 255)
        val fm = extras.fontMetrics
        canvas.drawText(text, cx, cy - (fm.ascent + fm.descent) * 0.5f, extras)
    }

    /**
     * How far the ripple must travel to clear the panel: the distance from the button to
     * the farthest corner. Anything shorter leaves a wedge of readout behind.
     */
    private fun rippleReach(): Float {
        // The farthest CORNER from wherever it started. Anything shorter leaves a wedge
        // of the old state standing in the corner opposite the touch, and which corner
        // that is now depends on where the finger landed.
        var far = 0f
        for (x in floatArrayOf(0f, Panel.WIDTH.toFloat())) {
            for (y in floatArrayOf(0f, Panel.HEIGHT.toFloat())) {
                far = maxOf(far, kotlin.math.hypot(x - rippleCx, y - rippleCy))
            }
        }
        return far
    }

    /**
     * The way into the game: a controller, on a disc.
     *
     * IT USED TO BE A CROSS, which was an honest description of what the button did — it
     * closed the readout — and a poor one of where it went. What is behind the readout is
     * not nothing; it is the mascot's own screen, and that screen is going to be something
     * to play with. A cross says "dismiss this", a controller says "go there", and only
     * one of those is true.
     *
     * Drawn INSIDE the readout's clip, with the rest of the panel, so the ripple sweeps it
     * away and back exactly as it does everything else. It used to sit outside and
     * cross-fade on its own — the reasoning being that the ripple came out of it and so
     * must not eat it, which sounded right and looked wrong: one element dissolving while
     * the surface around it was wiped reads as two different effects.
     *
     * Under ORIGINAL the glyph is knocked out of a filled disc, so the disc reads as
     * missing material rather than as a second colour laid on top. Under GLASS it gets
     * what every other control on this panel gets — the mark, and glass over it.
     */
    private fun drawClose(
        canvas: Canvas, dx: Float, dy: Float, at: PointF? = null, alpha: Float = 1f,
        /** The page's own colour, and the name it eases under — see PanelConfig.showCloseInfo. */
        tint: Int = config.closeColor, key: String = "close",
        /** A colour already worked out — the shared button's blend — taken as it is. */
        ink: Int? = null,
    ) {
        // The glass reads as a bigger object than the filled disc did, so it IS one — a
        // pane with a lit rim needs room around the mark, or it looks like a lens clamped
        // onto it rather than a button the mark is sitting on. The target grows with it:
        // what looks pressable has to be pressable, and a rim you can see but cannot hit
        // is worse than no rim at all.
        val hit = if (config.theme.isGlass) CLOSE_R * GAMEPAD_DISC else CLOSE_R

        val closeCx = at?.x ?: CLOSE_CX
        val closeCy = at?.y ?: (if (firstCardTop > 0f) firstCardTop / 2f else CLOSE_CY)
        // Drift subtracted, for the same reason the camera's is: touches arrive in the
        // view's coordinates, which the burn-in translate never moves.
        closeButton = android.graphics.RectF(
            closeCx - hit + dx, closeCy - hit + dy,
            closeCx + hit + dx, closeCy + hit + dy,
        )

        // SIZED BY ITS WIDTH, not its height. The controller is a wide glyph in one theme
        // and a square one in the other — 22 by 13 traced, 1:1 on Material's grid — so
        // asking for a height would give two very different marks on the same disc.
        val aspect = Glyphs.aspect(PanelIcons.GAMEPAD, config.theme)
        val gh = CLOSE_R * GAMEPAD_SPAN / aspect
        val gx = closeCx - gh / 2f
        val gy = closeCy - gh / 2f

        if (config.theme.isGlass || config.theme.isModernFlat) {
            // The disc sized so its glass lands exactly where the filled one used to,
            // which is also where the touch target still is.
            extras.color = ink ?: colorFor(key, tint)
            glassButton(canvas, closeCx, closeCy, gh, discH = hit / DISC_RADIUS, alpha = alpha) { c ->
                extras.color = (ink ?: colorFor(key, tint))
                drawIcon(c, PanelIcons.GAMEPAD, gx, gy, gh)
            }
            return
        }

        closePaint.style = Paint.Style.FILL
        closePaint.color = ink ?: colorFor(key, tint)
        canvas.drawCircle(closeCx, closeCy, CLOSE_R, closePaint)

        // The controller in the panel's own background, so the disc reads as missing
        // material rather than as a second colour laid on top.
        extras.color = colorFor("bg", config.background or (0xFF shl 24))
        drawIcon(canvas, PanelIcons.GAMEPAD, gx, gy, gh)
    }

    /**
     * The mascot, walking the full width of the panel, with nothing else on it.
     *
     * WalkRig rather than a clip, for the same reason the idle state uses it: it is the
     * only mascot that travels, and travelling is the entire point of leaving it here.
     * It spans the whole panel because there is no bar to stay on any more.
     */
    /** Where the walking mascot is, for the tap that brings the panel back. */
    var mascotButton: android.graphics.RectF? = null
        private set

    private fun drawAmbientWalk(canvas: Canvas, nowMs: Long) {
        // The walk is a continuous animation, so it has to ask for the next frame the
        // way every other moving thing here does. Without this the panel stopped
        // redrawing the moment the ripple settled — `animating` was only ever set while
        // the sweep was in flight — and the mascot froze mid-stride with nothing else on
        // screen to make it obvious the whole surface had stalled.
        animating = true

        // ---- what this screen is going to be ---------------------------------------
        //
        // CENTRED ON WHAT CAN BE SEEN, not on the panel. The left 296 units are camera
        // glass: the pixels are live and nothing drawn on them is visible, so type centred
        // on the panel's own middle sits a third of the way under a lens. Everything here
        // that has to be read is measured against the usable width instead — see the
        // unlock slider, which learned it the same way.
        //
        // Above the mascot rather than behind it. The animal walks the bottom of this
        // screen and is the way back out of it; type crossing its path would read as
        // something it was carrying.
        val wasAlign = title.textAlign
        val wasSize = title.textSize
        val wasColor = title.color
        title.textAlign = Paint.Align.CENTER
        title.textSize = typed(COMING_SIZE)
        title.color = Panel.Palette.FG
        canvas.drawText(
            COMING_SOON,
            Panel.CUTOUT_RIGHT + (Panel.WIDTH - Panel.CUTOUT_RIGHT) / 2f,
            Panel.HEIGHT * COMING_AT,
            title,
        )
        title.textAlign = wasAlign
        title.textSize = wasSize
        title.color = wasColor

        val stand = MascotFrames.CLIPS.firstOrNull { it.name == MascotMood.STAND }
        val h = MASCOT_HEIGHT * (stand?.scale ?: 1f)
        val w = h * WalkRig.ASPECT
        // The full width, now that the close button has moved off this row.
        val left = CONTENT_EDGE
        val top = Panel.HEIGHT - MARK_BOTTOM - h
        val span = Panel.WIDTH - MARK_BOTTOM - left - w
        mascotButton = WalkRig.boundsAt(nowMs, left, top, h, span)
        WalkRig.draw(
            canvas, nowMs,
            left = left,
            top = top,
            h = h,
            span = span,
            paint = mascotPaint,

            bodyColor = firstMascotColor(),
        )
    }

    /**
     * Show another app's notification.
     *
     * A new one arriving while one is up does NOT restart the old one's clock — it
     * replaces it, and the two change places on the wheel. That is what [leaving] is
     * for: through the turn there are two notices on screen, one going and one coming.
     */
    fun showNotification(
        app: String,
        pkg: String,
        title: String,
        text: String,
        moreTitle: String = "",
        moreText: String = "",
        key: String = "",
    ) {
        val now = SystemClock.elapsedRealtime()
        val next = Notice(app, pkg, title, text, moreTitle, moreText, key)

        // KEPT BEFORE IT IS JUDGED, and the two decisions are genuinely different.
        //
        // What follows drops anything that arrived while the panel was dark, on the
        // grounds that a strip replaying ten hours of somebody's evening is a log rather
        // than news. That reasoning is about the STRIP. The history behind it wants
        // exactly the opposite: the whole point of a page you can scroll back through is
        // that it holds what you were not there to see.
        //
        // Duplicates are the one thing not kept. Apps re-post the same notification for
        // their own reasons — a progress update, a re-rank — and ten copies of one
        // message is not ten notifications.
        // ONE CARD PER NOTIFICATION. An app re-posting one it already has — an update, a
        // message added to a thread — replaces its card rather than adding a second, so
        // the list is the front's and clearing it on the front clears one card here.
        if (key.isNotEmpty() && history.firstOrNull() != next) {
            val old = history.indexOfFirst { it.key == key }
            if (old >= 0) removeHistoryAt(old)
        }
        if (history.firstOrNull() != next) {
            history.addFirst(next)
            // Matching the front, the back keeps what the front has, not just the last few.
            val most = if (config.matchFrontNotifications) HISTORY_MATCHED_MAX else HISTORY_MAX
            while (history.size > most) history.removeLast()
            saveHistory()
            // In always-on with its own icons: the margins glow in the app's colour as it lands.
            if (aod && !aodPeek && config.aodNoticeGlow) glowForNotice(pkg)
            invalidate()
        }

        // A NOTIFICATION THAT ARRIVES WHILE THE PANEL IS DARK IS NOT NEWS, IT IS HISTORY.
        //
        // The rear display sleeps; the broadcasts do not stop. Everything posted through
        // the night was still being queued, and the first thing the panel did on waking
        // was play back ten hours of other people's evenings — which is not a
        // notification strip, it is a log.
        //
        // Dropped rather than shown late, and dropped HERE, before the queue: the queue's
        // job is to pace things worth showing, and it cannot do that job well if it is
        // also holding things that should never have been admitted. Nothing else about it
        // changes — see promoteNotices.
        //
        // The display's own state is the test, not a timestamp. What matters is whether
        // there was a screen to show it on, and the display knows that exactly.
        if (display?.state == android.view.Display.STATE_OFF) return

        // Worth keeping the display up for: the shell's banner is on its way (ShellNotices), on
        // any page. The panel draws no strip of its own any more; this is only the list's store.
        keepAwakeFor()
        // THE LOCK WAITS FOR THE BANNER. It used to wait for the panel's own strip, and with
        // the strip gone it was spent a second and a half after the card: the panel let go of
        // the display, said so, and the shell took the banner down with everything else of a
        // sleeping panel's — up for a second and gone with no going (a user's, 2026-11-23).
        if (config.noticesOverApps) {
            val up = BannerTime.totalMs(BannerTime.holdMs(config.noticeBannerSeconds)) + BANNER_SLACK_MS
            bannerUntil = now + up
            // The frame that finds the lock spent has to be asked for: nothing else may be moving.
            postInvalidateDelayed(up + 32L)
        }
        invalidate()
    }

    /** Until when the shell's banner for the last notification is up (elapsedRealtime), with [BANNER_SLACK_MS]. */
    private var bannerUntil = 0L

    /** What is playing, as much of it as the panel shows. */
    private data class Media(
        val title: String,
        val artist: String,
        val playing: Boolean,
        /** Where the cover was written, or empty. See MediaWatcher.writeArt. */
        val artPath: String = "",
        /** The timeline. 0 duration means there is none — see [elapsed]. */
        val durationMs: Long = 0L,
        val positionMs: Long = 0L,
        val positionAtMs: Long = 0L,
        val speed: Float = 1f,
    ) {
        /** See MediaLayout.elapsed, which is where the arithmetic lives. */
        fun elapsed(nowMs: Long): Long = MediaLayout.elapsed(
            positionMs, positionAtMs, speed, playing, durationMs, nowMs,
        )
    }

    private var media: Media? = null

    /**
     * The sheet for whatever is playing, and the raw text it was parsed from.
     *
     * The raw copy is kept ONLY so the same broadcast arriving twice does not re-parse a
     * couple of hundred lines. Media broadcasts land on every pause, every position
     * report and every artwork callback, and almost all of them carry the same sheet.
     */
    private var lyrics: com.newrearui.launcher.data.Lrc = com.newrearui.launcher.data.Lrc.NONE
    private var lyricsRaw = ""

    /**
     * Which recording the held sheet was resolved for.
     *
     * Not the same question as "which sheet is this", which [lyricsRaw] answers. Two
     * tracks can carry the same words — a live cut and the studio one — and the panel
     * still has to know that the sheet on screen stopped being about what is playing.
     */
    private var lyricsShownFor = ""

    /** The sheet the departing record carries out with it — see drawLeavingLyrics. */
    private var swapLyrics: com.newrearui.launcher.data.Lrc = com.newrearui.launcher.data.Lrc.NONE
    private var swapLyricLine = -1

    /** Which line is up, which one it came from, and when it arrived. */
    private var lyricLine = -1
    private var lyricFrom = -1
    private var lyricAt = 0L

    /** Whether words are WANTED. What is drawn lags this by a fade — see [lyricFade]. */
    private var lyricsOn = false

    /**
     * How present the pair of lines is, 0 to 1.
     *
     * The whole block arriving or leaving, which is a different event from a line being
     * promoted and gets a different treatment: promotion travels because a song moving on
     * has a direction, and this fades because being switched on does not.
     *
     * Multiplied by the page, so scrolling between the readout and the record carries the
     * words with it instead of snapping them on at the end of the gesture.
     */
    private fun lyricFade(paging: Float, notice: Float): Float =
        ease(
            "media:lyricfade",
            if (lyricsOn && lyricsFit(notice)) 1f else 0f,
            LyricsRing.FADE_MS,
        ) * paging.coerceIn(0f, 1f)

    /**
     * How much room the lyric arcs are taking, and how much they are on their way to.
     *
     * The target is only ever moved on a RESOLVED answer — a sheet, or a definite "this
     * track has none". It is deliberately NOT moved during the gap while the next track's
     * sheet is being looked up, and that gap is why this is a held field rather than a
     * question asked of [lyrics] each frame.
     *
     * Without the hold the record pumps once per song: the sheet is dropped the moment the
     * title changes, so the disc grows back to full size, and a second later the new sheet
     * lands and it shrinks again. Two animations per track change, neither of which is
     * about anything the listener did. Holding the band through the gap costs a second of
     * empty arc — a space where words are about to be — and the record simply stays put.
     *
     * Zero when the feature is off or a resolved track has no sheet, which is most of
     * them: instrumentals, podcasts, browser tabs, anything nobody has written one for.
     */
    private var lyricsWanted = false

    /**
     * Whether the words fit alongside whatever else is on the page.
     *
     * Derived from the record they would wrap, rather than from a rule about
     * notifications: if giving up the band would leave a record too small to bend a
     * sentence around, there is no room, and the answer corrects itself if any of the
     * sizes ever move. Measured against the FULL band rather than the eased one, so the
     * decision cannot oscillate with its own animation.
     */
    private fun lyricsFit(notice: Float): Boolean =
        MediaPage.disc(notice + LyricsRing.STACK).second >= LyricsRing.MIN_DISC

    private fun lyricBand(notice: Float): Float =
        ease(
            "media:lyricband",
            if (lyricsWanted && lyricsFit(notice)) LyricsRing.STACK else 0f,
            LyricsRing.BAND_MS,
        )

    /** Where the artwork/controls drum is and where it is heading — see [mediaSwap]. */
    private var mediaFrom = 0f
    private var mediaTo = 0f
    private var mediaAt = 0L

    /** Same three fields again for the play/pause glyph, which turns on its own clock:
     *  a track can be paused without the row going anywhere. */
    private var playFrom = 0f
    private var playTo = 0f
    private var playAt = 0L

    /**
     * What the main process says is playing.
     *
     * [active] false covers both "nothing is playing" and "the feature is off", which
     * are the same thing to the panel: give the slot back to the artwork.
     */
    /**
     * Whether the demo has taken the player over.
     *
     * Set the moment a segment pushes a track, and never cleared while the demo runs: the
     * phone's own music does not stop just because something is being filmed, and a real
     * update arriving mid-take would put somebody's actual listening on the panel halfway
     * through a segment about Aphex Twin.
     */
    private var demoOwnsMedia = false

    /** True only while the demo itself is calling showMedia. See demoOwnsMedia. */
    private var demoPushing = false

    fun showMedia(
        active: Boolean,
        title: String,
        artist: String,
        playing: Boolean,
        artPath: String = "",
        durationMs: Long = 0L,
        positionMs: Long = 0L,
        positionAtMs: Long = 0L,
        speed: Float = 1f,
        lyricsLrc: String = "",
        lyricsFor: String = "",
    ) {
        // THE PHONE'S OWN MUSIC DOES NOT STOP FOR A FILM. Once a segment has pushed a
        // track the demo keeps the player, or a real update arriving mid-take puts
        // somebody's actual listening on the panel halfway through a segment about
        // something else. The demo's own pushes come through demoPushing.
        if (demoOwnsMedia && !demoPushing) return
        val now = SystemClock.uptimeMillis()
        // The sheet has to NAME the recording before it is hung on it.
        //
        // This is the artwork's oldest bug, pre-empted in the one place it would be most
        // obvious. Metadata is staged, so a broadcast during a track change carries the
        // new title beside whatever was resolved for the old one — and a stranger's words
        // over the wrong song is not a subtle mistake the way a stale sleeve is. The id
        // is built the same way on both sides; if they disagree, there are no lyrics yet.
        val wants = com.newrearui.launcher.data.RecordingKey.of(title, artist, durationMs / 1000L)
        val resolved = config.showLyrics && active && lyricsFor.isNotEmpty() &&
            lyricsFor == wants
        if (!resolved) {
            // A SHEET ABOUT ANOTHER RECORDING GOES AT ONCE, with no fade.
            //
            // Fading is right for the apparatus LEAVING — switched off, scrolled away,
            // the music stopping — where the words on screen are still about the song
            // that is playing and simply on their way out. It is wrong for a track
            // change, and this is where that was got wrong: the sheet was left to fade
            // over three hundred milliseconds while the new track's title, artist and
            // record were already up, so the old song's words appeared, briefly, to be
            // the new song's. That is the artwork's oldest bug with a stranger's
            // sentence in it, which is worse than a stale sleeve rather than better.
            //
            // Decidable rather than guessable, by the same identity the broadcast
            // carries: if the held sheet was resolved for a different recording than the
            // one now playing, it is not late, it is wrong.
            if (lyricsShownFor != wants) {
                // Handed to the record that is leaving, exactly as the artwork is — see
                // swapCover. The words belong to that disc, so they go out with it and
                // fade on the way rather than being cut off the instant the title
                // changes. What they must never do is attach to the ARRIVING disc, which
                // is why this is a snapshot travelling with the old one rather than the
                // live sheet being allowed to linger.
                if (!lyrics.isEmpty) {
                    swapLyrics = lyrics
                    swapLyricLine = lyricLine
                }
                lyricsRaw = ""
                lyricsShownFor = ""
                lyrics = com.newrearui.launcher.data.Lrc.NONE
                lyricLine = -1
                lyricFrom = -1
                snapEase("media:lyricfade", 0f)
            }
            lyricsOn = false
            if (!config.showLyrics || !active) lyricsWanted = false
        } else {
            if (lyricsLrc != lyricsRaw || lyricsShownFor != wants) {
                lyricsRaw = lyricsLrc
                lyricsShownFor = wants
                lyrics = com.newrearui.launcher.data.Lrc.parse(lyricsLrc)
                // A new sheet starts fresh rather than promoting from the last song's line.
                lyricLine = -1
                lyricFrom = -1
            }
            // A resolved answer, either way: claim the band or give it back.
            lyricsOn = !lyrics.isEmpty
            lyricsWanted = !lyrics.isEmpty
        }
        val next =
            if (active && config.showMedia) {
                Media(title, artist, playing, artPath,
                    durationMs, positionMs, positionAtMs, speed)
            } else {
                null
            }

        // PRESENCE IS DEBOUNCED TOO, on the same rule as the play/pause glyph.
        //
        // Pressing next does not hand over one track for another. The player drops the
        // session for a moment while it loads — active goes false, then true again a few
        // hundred milliseconds later — so a row driven by every report tore itself down
        // and rebuilt on every skip: the record slid off the bottom and climbed back, the
        // artwork flashed in between, and on the media page the whole page went away and
        // returned. The gap is not news, and only holding the play state still was
        // treating half the problem.
        //
        // A gap that does NOT come back inside the window is a real stop, and then the
        // record leaves properly.
        presenceGate.report(next != null, now)
        if (next != null && media == null && !presenceGate.shown) {
            // Arriving from nothing: no reason to wait, there is nothing on screen yet.
            presenceGate.snap(true)
        }
        val wasShown = media != null
        // Only the ARRIVAL is acted on here. A departure waits for settlePresence, or a
        // skip would start the record sliding off before the next track had a chance to
        // arrive — which is the flicker this is all here to prevent.
        if (next != null && !wasShown) {
            mediaFrom = mediaSwap(now)
            mediaTo = 1f
            mediaAt = now
        }

        // The GLYPH's state is only REPORTED here, not acted on — see PlayGate, which
        // holds a verdict back until the player has stopped changing its mind.
        // A track change starts the skip guard. Both titles have to be real for it to
        // count: arriving from nothing is not a skip, and neither is stopping.
        // Falls back to the DEPARTING track, so a skip that drops the session on the way
        // through is still recognised when the next one arrives — by then `media` is
        // already null and there would be nothing to compare against.
        val previous = media?.title ?: departing?.title
        if (next != null && !previous.isNullOrBlank() && !next.title.isNullOrBlank() &&
            next.title != previous
        ) {
            skipUntil = now + SKIP_GUARD_MS
            // And start the record changer. The track that is leaving is held so the
            // disc can carry its own sleeve out — the cover file is a single path that
            // has already been overwritten by now, which is why the outgoing bitmap is
            // kept rather than re-read.
            // ANOTHER CHANGE WHILE ONE IS IN FLIGHT GOES ON FROM WHERE THE DECK IS (the owner,
            // 2026-11-16: skipped quickly, "the animation glitches"). It began again from the
            // start every time: a record half way in jumped back to standing on the deck and set
            // off out again. Now, with the old one still on its way out, it simply goes on out —
            // the one that will come in is whichever is newest by then; and with one on its way
            // in, that one goes out from where it has got to.
            // Where the record that was coming in had got to is where it sets off out from
            // ([swapFromDisc]) — not the deck it never reached, nor the far end of the way out,
            // which is another way altogether: in from the bottom ring and out by the top one,
            // and it jumped from the one to the other.
            when {
                swapAt == 0L -> { swapFrom = media; swapAt = now; swapCover = coverBitmap; swapFromDisc = null }
                !swapArriving -> Unit
                else -> {
                    swapFrom = media
                    swapCover = coverBitmap
                    swapFromDisc = swapArrivingDisc
                    swapAt = now
                    swapArriving = false
                }
            }
            // When the change happened, on the clock positions are stamped against. A
            // report whose stamp PREDATES this is describing the track that just left —
            // see the note in progressRaw.
            trackChangedAtReal = SystemClock.elapsedRealtime()
            // Hold the bitmap that is ON SCREEN right now, not a path to it. There is one
            // cover file and the new track overwrites it, so asking for "the departing
            // track's artwork" by path returns whatever has since been decoded into that
            // file — which is the arriving cover. That is how a record on its way out
            // ended up wearing the sleeve of the one replacing it. (Taken above, with the rest.)
        }

        val reported = next?.playing == true
        if (next != null && !wasShown) {
            // Arriving: adopt it outright and open the glyph on it, no tween and no wait.
            playGate.snap(reported)
            playFrom = if (reported) 1f else 0f
            playTo = playFrom
            playAt = 0L
        } else {
            playGate.report(reported, now)
        }

        // Held so the record can leave. Cleared only once the slide has finished, in
        // mediaSwap — a departing track that were dropped here would take the disc with
        // it before it had moved.
        if (next == null) {
            if (media != null) departing = media
        } else {
            departing = null
        }
        media = next
        invalidate()
    }

    /**
     * Commit a presence change once it has held.
     *
     * Called every frame, next to settlePlaying, and does the same job for "is there
     * anything playing" that that does for "is it running". A skip trips this and it
     * never reports it; a real stop trips it and half a second later the row goes.
     */
    private fun settlePresence(nowMs: Long) {
        if (presenceGate.waiting()) animating = true
        if (!presenceGate.commit(nowMs)) return
        if (!presenceGate.shown && media == null) {
            // Confirmed gone. Start the record on its way out; departing already holds
            // the track it needs to draw while it leaves.
            mediaFrom = mediaSwap(nowMs)
            mediaTo = 0f
            mediaAt = nowMs
        }
    }

    private val presenceGate = PlayGate(MEDIA_SETTLE_MS)

    /** While the clock is short of this, a track change is still in flight. */
    private var skipUntil = 0L

    /** When the track last changed, on the clock positions are stamped against. */
    private var trackChangedAtReal = 0L

    /** The track that just stopped, kept until the record has slid off. */
    private var departing: Media? = null

    /** The track being replaced, and when the change started. See [swapPhase]. */
    private var swapFrom: Media? = null
    private var swapAt = 0L

    /**
     * The record that is coming in, where it was last drawn, and whether one is (the far half
     * of a change); and where a record sent out before it had arrived sets off from. See the
     * track change in showMedia.
     */
    private var swapArriving = false
    private var swapArrivingDisc: MediaLayout.Disc? = null
    private var swapFromDisc: MediaLayout.Disc? = null

    /**
     * Commit the transport state once it has held still, and only then move the glyph.
     *
     * Skipping a track is not one event. The player reports the old track stopping, then
     * a moment with nothing playing while the next one loads, then playing again — so a
     * glyph driven by every report flicked from pause to play and back on every press of
     * next or previous. Half a second of quiet is the difference between that and someone
     * actually pausing.
     *
     * The cost is honest and small: a real pause takes half a second to show. The button
     * has already been pressed by then, and a button that twitches under the finger is
     * worse than one that answers deliberately.
     */
    private fun settlePlaying(nowMs: Long) {
        // Keep the frame clock open while a verdict is pending, or it would arrive
        // whenever something else next happened to redraw rather than on time.
        if (playGate.waiting()) animating = true
        // A SKIP GETS LONGER THAN THE ORDINARY SETTLE, and needs it.
        //
        // Half a second covers a player changing its mind; it does not cover a player
        // fetching the next track. Pressing next put the glyph back to play for a moment
        // whenever the load ran past the settle, which is most of the time on anything
        // streaming. So a skip suspends the verdict outright until the player has had a
        // fair chance to start the new track.
        //
        // Detected from the TRACK CHANGING rather than from the button, so a skip from
        // the phone, a headset or the next track simply ending is covered too — the
        // panel has no idea which of those happened and the answer is the same for all
        // of them.
        // An answer to our own press is believed at once.
        expecting?.let { want ->
            if (playGate.latest == want) {
                expecting = null
                if (playGate.accept()) retargetPlayGlyph(nowMs)
                return
            }
            if (nowMs > expectingUntil) expecting = null else animating = true
        }
        if (nowMs < skipUntil) {
            animating = true
            return
        }
        if (!playGate.commit(nowMs)) return
        retargetPlayGlyph(nowMs)
    }

    /**
     * Send the play/pause glyph to whatever the gate has settled on.
     *
     * Retargeted from wherever it currently is, so a change arriving mid-travel reverses
     * instead of snapping — the same rule the ambient ripple follows.
     */
    private fun retargetPlayGlyph(nowMs: Long) {
        playFrom = playSwap(nowMs)
        playTo = if (playGate.shown) 1f else 0f
        playAt = nowMs
    }

    /** A state this panel asked for, and how long it will wait to see it. */
    private var expecting: Boolean? = null
    private var expectingUntil = 0L

    private val playGate = PlayGate(MEDIA_SETTLE_MS)

    /**
     * Vertical paging. One page today plus the media page; built for more.
     *
     * The span is the whole panel, so a page IS a screenful. That is the unit the eye
     * expects from a surface with no scrollbar and no visible edges to judge against.
     */
    private val pager = PanelPager(Panel.HEIGHT.toFloat(), PAGE_SETTLE_MS)

    /**
     * Where the panel keeps the little it must survive its own process.
     *
     * ITS OWN FILE, not the config. The config is the user's settings, written by the
     * front screen and read here; this is the panel's own scratch note about where it
     * was standing, and mixing the two would mean a scroll position rides in the same
     * blob as everything a person deliberately chose.
     *
     * Only this process reads or writes it, which matters: SharedPreferences caches per
     * process, so a file edited under a live reader is ignored. Here the reader is the
     * writer, and a respawn is a fresh process reading fresh.
     */
    private val panelPrefs by lazy {
        context.getSharedPreferences(PANEL_PREFS, android.content.Context.MODE_PRIVATE)
    }

    private var pageRestored = false
    private var pageSaved = Int.MIN_VALUE

    /** The volume area's touch target, or null when the media page is not up. */
    private var volumeBar: android.graphics.RectF? = null

    /** The mute button, beside the speaker rather than on it — see drawMediaPage. */
    private var muteButton: android.graphics.RectF? = null

    /**
     * The music stream's volume, 0..1.
     *
     * Read and written HERE rather than sent to the main process the way transport
     * commands are. Those have to travel because a MediaController belongs to the process
     * that obtained it under notification access; volume is an ordinary system service
     * any app may call, so a round trip would buy nothing and cost the delay between
     * moving a finger and seeing the bar follow it.
     */
    private val audio by lazy {
        context.getSystemService(android.media.AudioManager::class.java)
    }

    private fun volumeLevel(): Float {
        val a = audio ?: return 0f
        val max = a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        if (max <= 0) return 0f
        return a.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / max
    }

    /**
     * Move the volume by how far the finger has travelled since it went down.
     *
     * RELATIVE, from wherever the volume already was — the axis changed when the control
     * moved to the right-hand strip, and nothing else about it did. Absolute was tried
     * on the way past and it was worse in use: it makes every touch a commitment to a
     * level rather than a nudge, on a surface nobody is looking at.
     *
     * Rounded to the stream's own steps, because that is all the system can store — a bar
     * drawn from a finer number than the device holds drifts away from what it claims.
     */
    private fun dragVolume(y: Float) {
        val a = audio ?: return
        val max = a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val travelledNow = MediaPage.volumeTravel(y, volumeDownY, Panel.HEIGHT.toFloat())
        if (muted()) {
            // MUTED, SO THE DRAG SETS WHERE IT COMES BACK TO.
            //
            // The stream stays silent — that is what mute means, and a drag should not
            // quietly undo it — but the level you are choosing has to be visible or you
            // are setting a number you cannot see. So the ghost is the thing being
            // dragged, and unmuting lands exactly where you left it.
            //
            // This replaces an auto-unmute on the first move, which made the volume
            // control unable to do anything while muted except cancel the mute.
            mutedFrom = (volumeDownGhost + travelledNow).coerceIn(0f, 1f)
            invalidate()
            return
        }
        // A DRAG FORGETS THE GHOST, whatever the system thinks about mute.
        //
        // Dragging to the bottom sets the stream to zero, and Android may set its mute
        // flag along with it — so the panel found itself "muted" holding a remembered
        // level from some earlier press of the mute button. The ghost then promised a
        // volume that unmuting would not restore, which is worse than no ghost: it is a
        // reading that is confidently wrong.
        //
        // The ghost belongs to the mute BUTTON alone. That is the only gesture that
        // means "keep this level, I will want it back"; setting the volume by hand is a
        // statement about where it should be now, and silence reached that way is just
        // silence.
        mutedFrom = 0f
        applyVolume(Math.round(volumeDownLevel + travelledNow * max).coerceIn(0, max))
    }

    /** Where the volume gesture started, and what the volume was then. */
    private var volumeDownY = 0f
    private var volumeDownLevel = 0f

    /** And where the ghost was, for a drag that is moving the ghost rather than the stream. */
    private var volumeDownGhost = 0f

    /**
     * Where the scrub has been dragged to, or null when nothing is being scrubbed.
     *
     * The dial and the elapsed label both read this instead of the player while it is
     * set, which is what makes the whole page follow the finger rather than just an arc.
     */
    private var scrubTo: Float? = null

    /** Whether the finger is still inside the control it started in. */
    private var dragInBounds = true

    /**
     * Which way a drag on the media page is going, decided once and then held.
     *
     * Three controls share this surface and are told apart by REGION AND AXIS together,
     * which is what makes them impossible to confuse:
     *
     *   the right sixth, vertically   → the volume
     *   the open area, horizontally   → the playback position
     *   anywhere, vertically          → the page
     *
     * So a sideways wobble inside the strip cannot start a scrub, and a vertical one in
     * the open area still turns the page. Splitting the panel into regions ALONE was an
     * earlier attempt and it was worse in the way that matters: the way back from this
     * page moved somewhere you had to learn.
     *
     * Decided at the moment the slop is crossed and then not revisited, because a gesture
     * that changes its mind halfway does both things badly.
     */
    private enum class Drag { UNDECIDED, VOLUME, SCRUB, PAGE, CC, CC_SWITCH, BRIGHT, SIDE, SNAP, WIDGET_SWIPE }

    private var drag = Drag.UNDECIDED
    private var downX = 0f
    private var downY = 0f

    /** The scrub area's touch target, or null when the media page is not up. */
    private var scrubBar: android.graphics.RectF? = null

    /**
     * How engaged each control looks, 0 to 1, eased.
     *
     * A dial being DRIVEN should not look like a dial being read, or there is no way to
     * tell that a finger has taken hold of it — which matters most here, because the
     * finger is on the far side of the phone from the eye and cannot be seen. So the ring
     * thickens and greys while it is held: grey because the reading under a finger is not
     * yet a fact about the music, and thicker because that is what a thing being gripped
     * does.
     */
    private fun engagement(which: Drag): Float =
        ease(
            "ring:engaged:" + which.name,
            if (drag == which) 1f else 0f,
            MediaPage.ENGAGED_MS,
        )

    /**
     * Let go of a drag: commit it, or put it back.
     *
     * Lifting OUTSIDE the control abandons the gesture, which is the standard way to
     * change your mind about a slider and the only one available on a surface where you
     * cannot see what you are about to commit to.
     *
     * The two controls part company on WHEN they commit, and it is not an inconsistency —
     * it is the whole reason only one of them has an abandon at all:
     *
     *   The volume is applied LIVE, because the point of moving it is to hear the result.
     *   There is nothing to commit and so nothing to take back; the way to undo it is to
     *   drag the other way.
     *
     *   The position is only PREVIEWED. Seeking a player live would have it re-buffer on
     *   every frame of the drag, so the dial and the clock move alone and the seek is sent
     *   once, on release. Abandoning sends nothing and the dial eases back on its own —
     *   the follower is already pointed at the true position, so letting go IS the animation.
     */
    private fun endDrag(commit: Boolean) {
        when (drag) {
            Drag.SCRUB -> {
                val to = scrubTo
                val m = media
                if (commit && to != null && m != null && m.durationMs > 0L) {
                    onMediaTap?.invoke(
                        RearActivity.MEDIA_SEEK + ":" + (to * m.durationMs).toLong(),
                    )
                    // Believe our own seek at once rather than holding the preview until
                    // the player answers. The same reasoning as the play/pause gate: a
                    // report that answers a command this panel just sent is evidence, and
                    // waiting for it is a visible hesitation on the one gesture where the
                    // user already knows what they did.
                    seekedTo = to
                    seekedAt = SystemClock.elapsedRealtime()
                }
                scrubTo = null
            }
            else -> Unit
        }
        drag = Drag.UNDECIDED
        dragInBounds = true
        invalidate()
    }

    /** A seek we asked for, believed until the player catches up. */
    private var seekedTo: Float? = null
    private var seekedAt = 0L

    /**
     * Set the stream, and tick once per step actually crossed.
     *
     * The haptic is on the STEP, not on the movement, and that is what makes it useful
     * rather than noise: dragging the column feels like counting notches, so the volume
     * can be set without looking at a screen that is facing away from you. A buzz per
     * frame would be a rattle.
     */
    private fun applyVolume(step: Int) {
        val a = audio ?: return
        val current = a.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        if (step == current) return
        // No system UI flag: this panel is the UI, and the phone's own volume popup
        // appearing on the FRONT screen because someone touched the back is the exact
        // surprise this app exists to avoid.
        runCatching {
            a.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, step, 0)
        }
        // IGNORE_VIEW_SETTING, because this view is on a display the user cannot see and
        // has never had the chance to enable feedback on. The gesture is deliberate and
        // the tick is the only confirmation it has.
        performHapticFeedback(
            android.view.HapticFeedbackConstants.CLOCK_TICK,
            android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
        )
        invalidate()
    }

    /**
     * Mute, using the system's own mute rather than a volume of zero.
     *
     * These are genuinely different states on Android, as they are on a Mac: a muted
     * stream remembers the level it was at and comes back to it, where a stream turned
     * down to zero has simply lost that number. The first version here zeroed the volume
     * and kept the old value in a field of its own — which reimplemented the platform's
     * behaviour, worse, and threw it away whenever the panel's process was recycled.
     *
     * ADJUST_TOGGLE_MUTE also means the phone agrees with the panel: mute set anywhere
     * else shows here, and mute set here shows everywhere else.
     */
    /**
     * The level a muted stream will come back to, 0..1, or 0 when not muted.
     *
     * Remembered here because it cannot be read back: a muted stream reports a volume of
     * zero, so once mute is on there is nothing left to ask about what it was. Android
     * keeps that number internally and restores it on unmute — this is the panel's copy
     * of the same fact, kept so it can be SHOWN.
     */
    private var mutedFrom = 0f

    private fun toggleMute() {
        val a = audio ?: return
        // Read BEFORE the toggle, and only when engaging it: after the call the stream
        // reports zero, and on the way back out the live level is the answer again.
        // ADJUST_MUTE and ADJUST_UNMUTE rather than ADJUST_TOGGLE_MUTE. The toggle asks
        // the system which way to go, and the system's answer comes from the same
        // overloaded flag: at zero volume it already considers the stream muted, so
        // "toggle" on a stream the user had merely turned down would UNMUTE it and put
        // the volume back up. Saying which direction is meant removes the question.
        val wasMuted = muted()
        if (!wasMuted) mutedFrom = volumeLevel()
        runCatching {
            a.adjustStreamVolume(
                android.media.AudioManager.STREAM_MUSIC,
                if (wasMuted) android.media.AudioManager.ADJUST_UNMUTE
                else android.media.AudioManager.ADJUST_MUTE,
                0,
            )
        }
        mutedHere = !wasMuted
        if (wasMuted) {
            // Land on the level the ghost was showing, which is not necessarily the one
            // Android remembers: the ghost can have been dragged while muted, and the
            // arc has been promising that number the whole time. Honouring the system's
            // own memory instead would make the visible promise the wrong one.
            val max = a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            if (max > 0) applyVolume(Math.round(mutedFrom * max).coerceIn(0, max))
            mutedFrom = 0f
            // applyVolume can trip the system flag again on the way past zero, so the
            // panel's own state is restated after it rather than before.
            mutedHere = false
        }
        performHapticFeedback(
            android.view.HapticFeedbackConstants.CLOCK_TICK,
            android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
        )
        invalidate()
    }

    /**
     * Muted, as this panel means it: a deliberate silence with a level to come back to.
     *
     * NOT the system's own flag, and that is the whole point. Setting STREAM_MUSIC to
     * zero makes isStreamMute() true, so as far as Android is concerned "muted" and
     * "turned all the way down" are the same bit — and they are not the same thing here.
     * One keeps a level it will return to and shows it as a ghost arc; the other IS the
     * level, with nothing held in reserve and nothing to promise.
     *
     * Reading the system flag conflated them, and the result was worse than cosmetic:
     * dragging to the bottom set the flag, the panel then believed itself muted, and the
     * next drag moved the GHOST instead of the volume — so once you reached silence by
     * hand you could not get back out of it by hand.
     *
     * So the state is owned here and set only by [toggleMute]. The system flag still has
     * one job: if it says the stream is live while this says otherwise, something else
     * unmuted it — the volume keys, another app — and this defers to that.
     */
    private fun muted(): Boolean {
        if (mutedHere && audio?.isStreamMute(android.media.AudioManager.STREAM_MUSIC)
            == false
        ) {
            mutedHere = false
            mutedFrom = 0f
        }
        return mutedHere
    }

    private var mutedHere = false

    // -- the lock -------------------------------------------------------------------
    //
    // THE PANEL LOCKS WHEN IT LIT ITSELF. A notification or a charger now wakes the rear
    // display, and the phone that happens to is very often in a pocket. Every control
    // here is then under a thigh: the volume strip, the transport buttons, the page
    // swipe. So a screen that turned itself on refuses to be used until somebody proves
    // they meant it — see LockSlider for why the proof is a long drag and not a tap.
    //
    // Only when it lit ITSELF. If the display was already on, the panel was already
    // there to be touched and nothing has changed; locking then would be the panel
    // seizing up in front of somebody who was looking at it. ShizukuBridge.wake decides
    // this, because it is the only place that sees the display state before the keyevent
    // lands — by the time this process hears about the notification the screen is on
    // either way, and the difference is gone.

    /** Whether the panel is refusing input, and when the slider began arriving. */
    private var locked = false
    private var lockAt = 0L

    /** Fades the lock slider with the activity's double-tap dim, leaving the clock untouched. */
    var sleepSliderAlpha: Float = 1f
        set(value) {
            val alpha = value.coerceIn(0f, 1f)
            if (field == alpha) return
            field = alpha
            invalidate()
        }

    /**
     * When the lock was last given a reason, which is NOT when the slider arrived.
     *
     * Two clocks because two different things are being timed. [lockAt] drives the drum
     * and must not be disturbed by a second notification, or the slider drops out and
     * slides back every time somebody messages you. This one arms the expiry, and it
     * must be reset by every fresh reason — otherwise the second notification of a burst
     * inherits the first one's countdown and the panel puts the display out underneath a
     * notice that has only just arrived.
     */
    private var lockArmedAt = 0L

    /** How far the knob has been carried, 0..1, and where it is falling back from. */
    private var lockProgress = 0f
    private var lockSpringFrom = 0f
    private var lockSpringAt = 0L

    /** Whether the gesture in flight took hold of the indicator. See LockSlider.grabs. */
    private var lockGrabbed = false

    /** Where that gesture started, and from what progress. See progressFrom. */
    private var lockGrabX = 0f
    private var lockGrabFrom = 0f

    private val lockExpiryTick = Runnable { if (locked) invalidate() }

    /** Whether the display has already been asked to go out for this lock. */
    private var lockExpiredSent = false

    /** Told when the lock has nothing left to keep it up. Set by RearActivity. */
    var onLockExpired: (() -> Unit)? = null

    /**
     * Told when the panel has something to show and needs the display kept up for it.
     *
     * Separate from the lock, and it has to be. The lock's expiry RELEASES the screen so
     * MIUI can doze it, and for the few seconds between that release and the display
     * actually going out the panel is still live — a notification arriving in that window
     * was being shown onto a screen already on its way down, and then had the queued
     * hand-back unlock the panel underneath it.
     *
     * So anything worth waking for says so directly, rather than the hold being inferred
     * from the lock. A panel with a notice on it should be lit whether or not it happens
     * to be locked.
     */
    var onNeedsScreen: (() -> Unit)? = null

    /**
     * A finger landed on the panel.
     *
     * Distinct from [onNeedsScreen], which says something ARRIVED worth lighting the
     * display for. This says somebody is looking at it right now, which is the other
     * reason to put off letting it sleep. See RearActivity's sleep timer.
     */
    var onInteraction: (() -> Unit)? = null

    /**
     * Something arrived that is worth being seen: keep the display, and renew the lock.
     *
     * The renewal is only a renewal — it never LOCKS a panel that was not already locked.
     * A notification arriving at a panel somebody is watching must not lock it, and that
     * decision belongs to the wake, which is the only thing that can tell. See
     * ShizukuBridge.wake.
     */
    private fun keepAwakeFor() {
        onNeedsScreen?.invoke()
        if (!locked) return
        // Same clock, same reason as lock().
        lockArmedAt = SystemClock.uptimeMillis()
        lockExpiredSent = false
    }

    fun prepareForIdle() {
        if (locked || aod || urgentShowing) return
        val now = SystemClock.uptimeMillis()
        val overlay = controlCenterUp || selectorOpen || side.heading || snap.open
        if (controlCenterUp) closeControlCenter()
        if (selectorOpen) closeMainScreenSelector(now)
        if (side.heading) side.show(false, now)
        if (snap.open) snap.close(now)
        if (IdleMotion.returnHome(overlay, pager.page == clockPage, isShowingFullscreenWidgets())) {
            pager.goTo(clockPage, now, 300f)
        }
        invalidate()
    }

    private var bloomStart = 0L

    /**
     * Put the panel into lock mode.
     *
     * Idempotent while already locked, and deliberately so: a second notification
     * arriving during the first one must not restart the drum, or the slider drops out
     * and comes back every time somebody messages you.
     */
    fun lock() {
        sleepSliderAlpha = 1f
        bloomStart = 0L
        // Nothing stays open over a lock.
        closeControlCenterNow()
        closeMainScreenSelectorNow()
        // THE REAL CLOCK, NOT THE FRAME CLOCK. frameNowMs is the last frame the panel
        // DREW, and a panel that has been dozing has not drawn for as long as it slept —
        // so stamping the lock with it dated the lock minutes into the past, the grace
        // period below read as long expired, and the lock let go of the display on its
        // first frame. Which then cascaded: the release armed the wait for a doze, the
        // display was still settling out of one, and the hand-back fired at once. The
        // panel woke for a notification and was unlocked again before it arrived.
        val now = SystemClock.uptimeMillis()
        // A fresh reason re-arms the expiry WHETHER OR NOT the panel was already locked,
        // and that half is not idempotent on purpose. Everything else here is: a second
        // notification must not restart the slider's arrival.
        lockArmedAt = now
        lockExpiredSent = false
        if (locked) { invalidate(); return }
        locked = true
        syncVideo()
        lockAt = now
        lockProgress = 0f
        lockSpringAt = 0L
        lockGrabbed = false
        invalidate()
    }

    /** Re-show an AOD slider whose lock is still active but whose affordance is hidden. */
    fun revealAodLock() {
        if (!aod || !locked) return
        aodSliderShown = true
        val now = SystemClock.uptimeMillis()
        lockArmedAt = now
        lockExpiredSent = false
        lockAt = now
        lockProgress = 0f
        lockSpringAt = 0L
        lockGrabbed = false
        invalidate()
    }

    /**
     * Let the panel be used again.
     *
     * The record and the media page come back on their own once this clears — they were
     * never removed, only told there was nothing to show — so this hands back to the same
     * animations that took them away. That is the whole reason lock mode is expressed as
     * "there is no media" rather than as a separate screen: the way back is already
     * written, and it is the way the panel already moves.
     */
    fun unlock() {
        removeCallbacks(lockExpiryTick)
        if (!locked) {
            aodSliderShown = false
            return
        }
        locked = false
        onUnlocked?.invoke()
        syncVideo(fresh = true)
        // Unlocked with an alarm ringing or a call coming in: to its card, where its slider is.
        toUrgent()
        lockAt = SystemClock.uptimeMillis()
        // the thumb stays where the swipe left it while the band slides out; lockSwap
        // resets it once the band has gone, so the next lock starts clean
        lockSpringAt = 0L
        lockGrabbed = false
        lockExpiredSent = false
        invalidate()
    }

    val isLocked: Boolean get() = locked

    /**
     * 0 while the slot holds what it normally would, 1 while the slider does.
     *
     * The SAME drum as the artwork and the controls swap on, at the same duration, by
     * asking for it in the same terms. The instruction was that changing into lock mode
     * should move the way changing between the artwork and the player moves, and the
     * cheapest way to honour that exactly is to use the movement rather than to imitate
     * its numbers.
     */
    private fun lockSwap(nowMs: Long): Float {
        if (lockAt == 0L) return if (locked) 1f else 0f
        val t = (nowMs - lockAt).toFloat() / lockTransitionMs()
        val to = if (locked) 1f else 0f
        if (t >= 1f) {
            if (!locked) {
                aodSliderShown = false
                if (lockProgress != 0f) { lockProgress = 0f; lockSpringAt = 0L } // gone: the thumb rests
            }
            return to
        }
        animating = true
        val from = 1f - to
        return from + (to - from) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }

    /**
     * Where the knob is now, easing back to rest if the last drag did not finish.
     *
     * A drag in flight is read straight from the finger; only the fall back is animated.
     */
    private fun lockKnob(nowMs: Long): Float {
        if (lockGrabbed) return lockProgress
        if (lockSpringAt == 0L) return lockProgress
        val t = ((nowMs - lockSpringAt).toFloat() / LockSlider.SPRING_MS).coerceIn(0f, 1f)
        if (t >= 1f) {
            lockSpringAt = 0L
            lockProgress = 0f
            return 0f
        }
        animating = true
        return lockSpringFrom * (1f - Tween.easeInOut(t))
    }

    /**
     * Whether the lock still has a reason to be up.
     *
     * It goes when the things that woke the panel have gone — the notice strip fully
     * retracted and the charging cell finished — because at that point there is nothing
     * on screen worth keeping a pocket lit for. The strip has to be RETRACTED rather than
     * merely empty: the queue drains a moment before the strip finishes sliding away, and
     * putting the display out mid-movement would cut the last notification in half.
     */
    private fun lockSpent(nowReal: Long): Boolean =
        noticesIdle(nowReal) && chargeAt == 0L && nowReal >= bannerUntil

    /** Nothing up, queued or turning on the notification strip, and the strip retracted (NoticeStrip). */
    private fun noticesIdle(nowReal: Long): Boolean =
        NoticeStrip.idle(notice != null, pending.size, leaving != null, noticeSlideNow(nowReal))

    /**
     * The same, for the activity: always-on's notification peek lasts until this, the grace
     * after the last card being only its least — see RearActivity.peekForNotice.
     */
    val noticesIdle: Boolean get() = noticesIdle(SystemClock.elapsedRealtime())

    /** 0 while the artwork holds the slot, 1 while the controls do. */
    private fun mediaSwap(nowMs: Long): Float {
        val v = slide(mediaFrom, mediaTo, mediaAt, nowMs)
        // Once the slot is fully back with the artwork there is nothing left to animate
        // out, so the departing track can go. Released here rather than on a timer
        // because this is the value that decides when the movement is over.
        if (v <= 0.001f && departing != null) departing = null
        return v
    }

    /** 0 on the play glyph, 1 on the pause glyph. */
    private fun playSwap(nowMs: Long): Float = slide(playFrom, playTo, playAt, nowMs)

    /** One eased leg, shared by the two drums above. */
    private fun slide(from: Float, to: Float, startMs: Long, nowMs: Long): Float {
        if (startMs == 0L) return to
        val t = (nowMs - startMs).toFloat() / MEDIA_MS
        if (t >= 1f) return to
        animating = true
        return from + (to - from) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }

    /**
     * How far the strip is down, 0 to 1, on the same eased curve as everything else.
     *
     * Driven by whether a notice is live rather than by an explicit animation: the strip
     * is a consequence of there being something to say, so it retracts by itself the
     * moment the last one expires.
     */
    /**
     * How tall the strip needs to be right now.
     *
     * A quarter of the panel, plus a line for each of the group's other notifications.
     * Taken as the MAX of the arriving and departing notices while the wheel turns, or
     * the taller of the two would be cut off by a container sized for the shorter.
     */
    /** How far through a replacement the wheel is; 1 when nothing is being replaced. */
    private fun wheelTurn(nowMs: Long): Float =
        if (leaving == null) 1f
        else Tween.easeInOut(((nowMs - wheelAt).toFloat() / WHEEL_MS).coerceIn(0f, 1f))

    private fun heightOf(n: Notice?): Float =
        NOTICE_H + if (n?.hasMore == true) CASCADE_H else 0f

    /**
     * How tall the strip is right now, INTERPOLATED across a replacement.
     *
     * So a notification from another app — which has no sibling of its own to show —
     * collapses the second card as part of the same turn rather than snapping the strip
     * shorter when the wheel finishes. The height is part of the change, not a
     * consequence of it having happened.
     */
    private fun noticeHeight(nowMs: Long): Float = NOTICE_H + CASCADE_H * miniSlide(nowMs)

    /**
     * How far the mini card is out, 0 to 1.
     *
     * It arrives AFTER the headline and leaves BEFORE it, by [MINI_LAG] at each end,
     * rather than moving with it. Two cards starting and stopping on the same frame read
     * as one object changing size; staggered, the second one reads as a consequence of
     * the first — which is what it is.
     *
     * Leaving early is possible only because the dismissal is on a clock: the notice
     * expires at a known moment, so the mini can begin retracting before anything has
     * happened. A user-dismissed card could not do this.
     */
    private fun miniSlide(nowMs: Long): Float {
        val n = notice
        val age = nowMs - noticeAt
        val want = n != null && n.hasMore &&
            age >= MINI_LAG &&
            age <= NOTICE_MS - MINI_LAG
        val target = if (want) 1f else 0f
        if (target != miniTo) {
            miniFrom = miniNow(nowMs)
            miniTo = target
            miniAt = nowMs
        }
        val value = miniNow(nowMs)
        if (value != miniTo) animating = true
        // While waiting for the delay to elapse there is nothing to redraw for, but the
        // frame that starts it has to be asked for or the card never appears until
        // something else happens to invalidate.
        if (n != null && n.hasMore && age < MINI_LAG) animating = true
        return value
    }

    private fun miniNow(nowMs: Long): Float {
        if (miniAt == 0L) return miniTo
        val t = ((nowMs - miniAt).toFloat() / SLIDE_MS).coerceIn(0f, 1f)
        return miniFrom + (miniTo - miniFrom) * Tween.easeInOut(t)
    }

    /**
     * Move the queue along, if the one on screen has had its turn.
     *
     * MIN_SHOW_MS is a floor on how long a notice is up, not a target: with nothing
     * waiting, a notice still gets the full NOTICE_MS. It only shortens the wait when
     * something is queued behind it, which is the case where holding the full five
     * seconds each would put a burst of four notifications twenty seconds into the
     * future — long enough that the last of them arrives as news about the past.
     */
    private fun promoteNotices(nowMs: Long) {
        // BEFORE the early return, because that is exactly when this matters: `outgoing`
        // is only ever set once `notice` is null, so a cleanup below the guard would
        // never run and the last notice's words would be held on the row for good.
        if (outgoing != null && nowMs - outgoingAt > SLIDE_MS) outgoing = null
        val showing = notice ?: return
        val age = nowMs - noticeAt
        if (pending.isNotEmpty()) {
            if (age >= MIN_SHOW_MS) {
                leaving = showing
                wheelAt = nowMs
                notice = pending.removeFirst()
                noticeAt = nowMs
            } else {
                // The frame that ends the hold has to be asked for, or the next notice
                // waits for something else to happen to invalidate the view.
                animating = true
            }
        } else if (age > NOTICE_MS) {
            // HANDED TO `outgoing` RATHER THAN DROPPED.
            //
            // The strip slides up when there is no notice, and it did that correctly —
            // but the words vanished on the frame the clock ran out, so what left the
            // screen was an empty card. The card was animating and its contents were not.
            //
            // The text now rides the strip out, exactly as the artwork rides the record
            // out on a track change: the thing leaving keeps what it was showing until it
            // has gone.
            outgoing = showing
            outgoingAt = nowMs
            notice = null
        }
    }

    private fun noticeSlide(nowMs: Long): Float {
        promoteNotices(nowMs)
        if (leaving != null && nowMs - wheelAt > WHEEL_MS) leaving = null

        // Its own timing rather than the shared Tween, which runs at 1.8s. That is right
        // for a bar easing to a new reading — news arriving gently — and far too slow for
        // a panel that has to be in front of you before you have finished glancing at it.
        val target = if (notice != null) 1f else 0f
        if (target != slideTo) {
            slideFrom = noticeSlideNow(nowMs)
            slideTo = target
            slideAt = nowMs
        }
        val value = noticeSlideNow(nowMs)
        if (value != slideTo) animating = true
        return value
    }

    private fun noticeSlideNow(nowMs: Long): Float {
        if (slideAt == 0L) return slideTo
        val t = ((nowMs - slideAt).toFloat() / SLIDE_MS).coerceIn(0f, 1f)
        return slideFrom + (slideTo - slideFrom) * Tween.easeInOut(t)
    }

    /**
     * The notification strip: title and body on the left, the app's icon on the right.
     *
     * Only right of the camera cutout. The left of this panel is lens glass with the
     * rings drawn around it — a banner there would be half on a surface that cannot show
     * it, and the rings must not move, being aligned to physical hardware.
     *
     * Items enter from the top and leave through the BOTTOM, both at once when one
     * replaces another: a drum turning behind a window rather than one card fading into
     * the next. Sending the outgoing one back up the way it came would read as
     * "cancelled"; continuing downward says the next thing is already here.
     */
    private fun drawNotice(canvas: Canvas, slide: Float, nowMs: Long) {
        if (slide <= 0.001f) return
        if (config.theme.isGlass || config.theme.isModernFlat) {
            drawGlassNotice(canvas, slide, nowMs)
            return
        }
        val total = noticeHeight(nowMs)
        val top = -total + total * slide
        val turn = wheelTurn(nowMs)
        val r = cornerRadius() / CORNER_DIVISOR
        val m = miniSlide(nowMs)

        val miniTop = top + NOTICE_H
        val miniLeft = miniCardLeft()

        // ---- the mini card, drawn FIRST so it sits UNDER the headline ----------
        //
        // NO OUTLINE on either card. They used to carry a hairline stroke at a tenth of
        // the notification's own colour, and it was doing two jobs badly: separating the
        // card from the panel, which its opaque ground already does, and separating the
        // two cards from each other, which the step between them does. What it added was
        // a third edge on a shape that has two.
        //
        // Stuck to the card above with no gap, running to the same right edge, but
        // stepped IN on the left — so the two make one shape with a shoulder rather than
        // two cards floating separately. It carries the same single rounded corner the
        // card above would have had, which is now the bottom of the whole assembly.
        //
        // It is TUCKED UP behind the headline by a full corner radius, and its contents
        // are padded down by the same amount, so nothing visible moves. The card is
        // taller than the band it shows in and the extra is hidden.
        //
        // That is the fix for a junction that read as clipped. The headline's bottom-left
        // corner is rounded and the mini's top-left was square, sitting exactly on the
        // headline's bottom edge — two cards of similar width met at a seam where one
        // curved away and the other did not, and the eye took the mini for the headline
        // cut off rather than for a second card. With the square corners hidden behind an
        // opaque card there is no seam to read: the mini simply continues out from under.
        //
        // Order matters and is the whole mechanism. Drawn after the headline, the tuck
        // would cover the card it is meant to hide behind.
        if (m > 0.001f) {
            // Slid up behind the headline and clipped to the band it has emerged into, so
            // it comes out from under the card above rather than growing in place — the
            // difference between something arriving and something inflating.
            val cardTop = miniTop - r - (1f - m) * CASCADE_H
            val miniBottom = cardTop + r + CASCADE_H
            val mini = android.graphics.Path().apply {
                addRoundRect(
                    miniLeft, cardTop, Panel.WIDTH.toFloat(), miniBottom,
                    floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r),
                    android.graphics.Path.Direction.CW,
                )
            }
            canvas.save()
            canvas.clipRect(miniLeft, cardTop, Panel.WIDTH.toFloat(), miniTop + CASCADE_H * m)
            canvas.clipPath(mini)
            noticePaint.style = Paint.Style.FILL
            noticePaint.color =
                colorFor("notice:bg", config.notificationGround or (0xFF shl 24))
            noticePaint.alpha = 255
            canvas.drawRect(
                miniLeft, cardTop, Panel.WIDTH.toFloat(), miniBottom, noticePaint)

            // The shadow the headline card casts onto this one.
            //
            // This card comes out from UNDER the one above it, and nothing said so — the
            // two cards are the same colour, so the join between them read as one shape
            // with a step in it rather than as one sheet lying over another. A gradient
            // from the top edge is what tells you which is in front.
            //
            // Spent by half the card's height, because a shadow that reached the bottom
            // would be a dark card rather than a shadow: the eye reads the fade as depth
            // only while it can see where it ends.
            //
            // Drawn over the ground and UNDER the text. A real shadow would fall across
            // the type as well, and on a panel read from across a room the legibility is
            // worth more than the last of the realism.
            val shadowTop = cardTop + r
            noticePaint.shader = android.graphics.LinearGradient(
                0f, shadowTop, 0f, shadowTop + CASCADE_H * MINI_SHADOW_SPAN,
                (MINI_SHADOW_ALPHA shl 24), 0x00000000,
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRect(
                miniLeft, shadowTop, Panel.WIDTH.toFloat(),
                shadowTop + CASCADE_H * MINI_SHADOW_SPAN, noticePaint,
            )
            noticePaint.shader = null

            // Padded down by the tuck, which is what keeps the text where it was. Its own
            // wheel turns with the card above it, so a replacement moves both.
            val rowTop = cardTop + r
            leaving?.takeIf { it.hasMore }
                ?.let { drawMiniRow(canvas, it, rowTop + turn * CASCADE_H, CASCADE_H) }
            notice?.takeIf { it.hasMore }
                ?.let { drawMiniRow(canvas, it, rowTop - (1f - turn) * CASCADE_H, CASCADE_H) }
            canvas.restore()
        }

        // ---- the headline card, OVER it ---------------------------------------
        //
        // Rounded at the BOTTOM-LEFT only. That is the one corner of it sitting in open
        // panel — its top and right edges run off the screen, where the display's own
        // rounding already shapes them. Matching the hardware's radius, scaled down,
        // makes it read as part of the screen rather than a rectangle laid on it: the
        // display's 97 is a corner on a 572-tall screen and a quarter-circle on a
        // 143-tall card.
        //
        // The bottom-left curve stays, ALWAYS, and it was a mistake to fade it. The
        // reasoning was that a card attached below puts this corner in the middle of a
        // stepped shape, where a curve is a notch. That would be true if the mini card
        // covered this edge — but it is stepped in by MINI_INSET_LEFT, which clears the
        // curve, so the corner remains an exposed outside corner of the assembly and
        // wants rounding exactly as much as it did alone.
        val card = android.graphics.Path().apply {
            addRoundRect(
                NOTICE_LEFT, top, Panel.WIDTH.toFloat(), top + NOTICE_H,
                floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r),
                android.graphics.Path.Direction.CW,
            )
        }
        canvas.save()
        canvas.clipPath(card)
        noticePaint.style = Paint.Style.FILL
        noticePaint.color = colorFor("notice:bg", config.notificationGround or (0xFF shl 24))
        noticePaint.alpha = 255
        canvas.drawRect(
            NOTICE_LEFT, top, Panel.WIDTH.toFloat(), top + NOTICE_H, noticePaint)

        // Position only. Nothing fades: this is a window onto a drum, and a drum's rows
        // do not become transparent as they turn — they pass the edge and are gone.
        leaving?.let { drawNoticeRow(canvas, it, top + turn * NOTICE_H) }
        // `outgoing` stands in for a notice that has expired, so the words leave with the
        // card rather than blinking out from under it. It is never both — a notice is
        // either current or on its way out.
        (notice ?: outgoing)?.let { drawNoticeRow(canvas, it, top - (1f - turn) * NOTICE_H) }
        canvas.restore()
    }

    /**
     * The same notification, as glass: two cards that float rather than one shape with a
     * shoulder.
     *
     * ORIGINAL's strip runs off the top and right of the panel and its second card is
     * TUCKED behind the first, sharing an edge — one assembly, stepped, anchored to the
     * screen. That is right for a readout drawn to the display's own corners, and wrong
     * for glass: a pane is an object with all four edges, and an object cannot be half
     * under another object of the same material and still read as either.
     *
     * So both cards are inset from every edge and fully rounded, and the group card sits
     * BELOW the headline with air between them rather than behind it. It is narrower as
     * well as shorter — inset further on both sides — because that is what says it is
     * subordinate to the card above rather than a second one of equal standing.
     */
    private fun drawGlassNotice(canvas: Canvas, slide: Float, nowMs: Long) {
        val total = noticeHeight(nowMs)
        val top = -total + total * slide
        val turn = wheelTurn(nowMs)
        val m = miniSlide(nowMs)
        val r = GLASS_NOTICE_RADIUS

        // The design's own margin, not one inflated to clear the display's cut. The card's
        // top-right corner follows that curve instead, which is what the inset buys.
        val margin = GlassCard.MIN
        val cardTop = top + margin
        val cardBottom = top + NOTICE_H
        val right = Panel.WIDTH - margin

        // ---- the group card, below and narrower ------------------------------------
        //
        // Drawn FIRST and slid out from under the headline, which keeps ORIGINAL's one
        // good idea: a card that grows in place reads as something inflating, where one
        // that emerges reads as something arriving. It simply emerges into open panel
        // here instead of staying tucked.
        if (m > 0.001f) {
            val miniH = CASCADE_H - GLASS_MINI_SHRINK
            val miniTop = cardBottom + GLASS_NOTICE_GAP - (1f - m) * (miniH + GLASS_NOTICE_GAP)
            val mini = android.graphics.RectF(
                NOTICE_LEFT + GLASS_MINI_INSET, miniTop,
                right - GLASS_MINI_INSET, miniTop + miniH,
            )
            canvas.save()
            // Clipped to the gap below the headline, so it is not seen crossing the card
            // above on its way out.
            canvas.clipRect(
                0f, cardBottom + GLASS_NOTICE_GAP, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
            )
            val noticeSurfaceTheme = if (config.theme.isGlass && !config.glassOnNotifications) com.newrearui.launcher.data.PanelTheme.MIUIX else config.theme
            if (noticeSurfaceTheme.isModernFlat) {
                RearThemeLook.drawModernCard(
                    canvas,
                    mini,
                    r,
                    fill = RearThemeLook.noticeCardFill(noticeSurfaceTheme, config.materialYouColors),
                    border = RearThemeLook.noticeCardBorder(noticeSurfaceTheme, config.materialYouColors),
                    paint = noticePaint,
                )
            } else if (!drawGlassPane(canvas, mini, r, reactive(glassNoticeTint(), mini), held = true)) {
                noticePaint.style = Paint.Style.FILL
                noticePaint.color = glassNoticeTint()
                canvas.drawRoundRect(mini, r, r, noticePaint)
            }
            canvas.save()
            canvas.clipRect(mini)
            val rowTop = mini.top + (miniH - CASCADE_H) / 2f
            leaving?.takeIf { it.hasMore }
                ?.let { drawMiniRow(canvas, it, rowTop + turn * CASCADE_H, CASCADE_H, right = mini.right) }
            notice?.takeIf { it.hasMore }
                ?.let { drawMiniRow(canvas, it, rowTop - (1f - turn) * CASCADE_H, CASCADE_H, right = mini.right) }
            canvas.restore()
            canvas.restore()
        }

        // ---- the headline, over it -------------------------------------------------
        //
        // ITS TOP-RIGHT CORNER FOLLOWS THE DISPLAY'S. That corner is the only one of the
        // four sitting next to the screen's own curve, and a small radius beside a large
        // one reads as a card that has been dropped there. Given screen-minus-inset the
        // two arcs share a centre exactly, so the card's edge runs parallel to the
        // display's the whole way round at a constant margin — see GlassCard.
        val card = android.graphics.RectF(NOTICE_LEFT, cardTop, right, cardBottom)
        val tr = GlassCard.innerRadius(cornerRadius(), margin, r)
        noticeShape.rewind()
        noticeShape.addRoundRect(
            card,
            floatArrayOf(r, r, tr, tr, r, r, r, r),
            android.graphics.Path.Direction.CW,
        )
        // REACTIVE, like the mini one directly above it. This was the bare tint, which
        // made the notification the one pane on the panel that ignored what was behind
        // it — the cards, the buttons, the rings, the charging cell and the notice's own
        // collapsed form all ask, and the full card did not. Over a photograph it sat at
        // whatever weight suited a black panel, which is exactly the failure the
        // luminance grid was built for.
        val noticeSurfaceTheme = if (config.theme.isGlass && !config.glassOnNotifications) com.newrearui.launcher.data.PanelTheme.MIUIX else config.theme
        if (noticeSurfaceTheme.isModernFlat) {
            RearThemeLook.drawModernCard(
                canvas,
                noticeShape,
                fill = RearThemeLook.noticeCardFill(noticeSurfaceTheme, config.materialYouColors),
                border = RearThemeLook.noticeCardBorder(noticeSurfaceTheme, config.materialYouColors),
                paint = noticePaint,
            )
        } else if (!drawGlassPane(
                canvas, card, r, reactive(glassNoticeTint(), card),
                shape = noticeShape, held = true,
                radii = floatArrayOf(r, tr, r, r),
            )
        ) {
            noticePaint.style = Paint.Style.FILL
            noticePaint.color = glassNoticeTint()
            canvas.drawPath(noticeShape, noticePaint)
        }
        canvas.save()
        canvas.clipRect(card)
        // The drum still turns inside the card. Position only, nothing fades — see the
        // note in drawNotice.
        val rowShift = (card.height() - NOTICE_H) / 2f
        leaving?.let { drawNoticeRow(canvas, it, cardTop + rowShift + turn * NOTICE_H) }
        (notice ?: outgoing)?.let {
            drawNoticeRow(canvas, it, cardTop + rowShift - (1f - turn) * NOTICE_H)
        }
        canvas.restore()
    }

    /**
     * The glass card's own tint, until Glass settings chooses one (see drawGlassPane): the
     * notification colour at most of its opacity, so the card stays a surface to read on.
     */
    private fun glassNoticeTint(): Int =
        (colorFor("notice:bg", config.notificationGround or (0xFF shl 24)) and 0x00FFFFFF) or
            (GLASS_NOTICE_ALPHA shl 24)

    /**
     * The display's own corner radius, asked of the display rather than assumed.
     *
     * The rear panel reports 97. Hardcoding that would be right for this phone and
     * silently wrong for the next one, and the API has existed since API 31 — there is
     * no reason to guess. Falls back to the measured value only if the display declines
     * to say, which it does on some emulated ones.
     */
    private fun cornerRadius(): Float {
        cornerRadius?.let { return it }
        val fromWindow = rootWindowInsets
            ?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)
            ?.radius
        // real pixels from the window, brought into panel units
        return ((fromWindow?.toFloat() ?: FALLBACK_CORNER) / fitX).also { cornerRadius = it }
    }

    private var cornerRadius: Float? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cornerRadius = null
    }

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        cornerRadius = null
        return super.onApplyWindowInsets(insets)
    }

    /** The hairline that makes a card read as laid OVER the panel rather than cut into it. */
    /** The mini card's contents: the next notification in the group, no icon. */
    /**
     * Where the cascaded card's left edge is.
     *
     * The step must CLEAR the curve it steps around. MINI_INSET_LEFT is 34 and the radius
     * here is about 32 — correct on this display and one bad panel away from wrong, since
     * the radius is read from the hardware and the inset is a constant. Taking the larger
     * of the two makes the relationship hold wherever it runs rather than by two units of
     * luck.
     *
     * A function because TWO things need it, and only one of them knew: the card was
     * drawn from this and its text was positioned from the bare constant, so the text's
     * padding was silently whatever was left over. That is how the second card ended up
     * with fifteen units of margin against the headline's twenty-six, tight enough to
     * read as clipped.
     */
    private fun miniCardLeft(): Float =
        NOTICE_LEFT + maxOf(MINI_INSET_LEFT, cornerRadius() / CORNER_DIVISOR + MINI_CORNER_CLEARANCE)

    private fun drawMiniRow(canvas: Canvas, raw: Notice, y: Float, h: Float, right: Float = Panel.WIDTH.toFloat()) {
        val item = shown(raw)
        // Padded from the CARD, not from the panel, and by the same amount the headline
        // uses — so the two cards' text lines up against their own edges the same way.
        val left = miniCardLeft() + NOTICE_PAD
        val width = (right - left - NOTICE_PAD).coerceAtLeast(16f)
        val mid = y + h / 2f

        val tint = colorFor("notice", config.notificationTint)
        val titleInk = RearThemeLook.noticeText(config.theme, config.materialYouColors, tint)
        val bodyInk = RearThemeLook.noticeBodyInk(config.theme, config.materialYouColors, tint, bodyOverride = config.notificationBodyTint)
        if (item.moreText.isBlank()) {
            cascadePaint.color = titleInk
            cascadePaint.alpha = 230
            canvas.drawText(noticeClip(item.moreTitle, cascadePaint, width),
                left, mid + CASCADE_TEXT / 3f, cascadePaint)
        } else {
            cascadePaint.color = titleInk
            cascadePaint.alpha = 235
            canvas.drawText(noticeClip(item.moreTitle, cascadePaint, width),
                left, mid - 2f, cascadePaint)
            cascadePaint.color = bodyInk
            cascadePaint.alpha = if (config.theme.isModernFlat) 220 else 165
            canvas.drawText(noticeClip(item.moreText, cascadePaint, width),
                left, mid + CASCADE_TEXT + 3f, cascadePaint)
        }
        cascadePaint.alpha = 255
    }

    /** One row of the wheel, at [y]. Clipped by the strip, never faded. */
    private fun drawNoticeRow(canvas: Canvas, raw: Notice, y: Float) {
        val item = shown(raw)
        val alpha = 255
        val left = NOTICE_LEFT + NOTICE_PAD
        val right = Panel.WIDTH - NOTICE_PAD

        val icon = iconFor(item.pkg)
        // Bigger, and held further off the right edge than the text is.
        //
        // The strip is clipped by the DISPLAY'S own top-right corner, whose arc centre
        // sits at (807, 97) with a radius of 97. At the text's margin the icon's corner
        // came within five pixels of that arc — geometrically clear and visibly bitten,
        // because the icon is a rounded square and the eye reads the gap, not the maths.
        // At this inset it clears by fifteen.
        val size = NOTICE_H * ICON_FRACTION
        val iconLeft = Panel.WIDTH - ICON_INSET - size
        if (icon != null) {
            icon.setBounds(
                iconLeft.toInt(), (y + (NOTICE_H - size) / 2f).toInt(),
                (iconLeft + size).toInt(), (y + (NOTICE_H + size) / 2f).toInt(),
            )
            icon.alpha = alpha
            icon.draw(canvas)
        }

        val textRight = iconLeft - NOTICE_PAD
        val tint = colorFor("notice", config.notificationTint)
        val noticeSurfaceTheme = if (config.theme.isGlass && !config.glassOnNotifications) com.newrearui.launcher.data.PanelTheme.MIUIX else config.theme
        val appInk = RearThemeLook.noticeAppTint(noticeSurfaceTheme, config.materialYouColors, tint)
        val titleInk = RearThemeLook.noticeText(noticeSurfaceTheme, config.materialYouColors, tint)
        val bodyInk = RearThemeLook.noticeBodyInk(noticeSurfaceTheme, config.materialYouColors, tint, bodyOverride = config.notificationBodyTint)
        label.color = appInk
        label.alpha = if (noticeSurfaceTheme.isModernFlat) (alpha * 0.92f).toInt() else (alpha * 0.6f).toInt()
        label.textAlign = Paint.Align.LEFT
        canvas.drawText(noticeClip(item.app.uppercase(), label, textRight - left),
            left, y + NOTICE_H * 0.30f, label)

        heading.color = titleInk
        heading.alpha = alpha
        heading.textAlign = Paint.Align.LEFT
        canvas.drawText(noticeClip(item.title, heading, textRight - left),
            left, y + NOTICE_H * 0.56f, heading)

        // The headline block sits in the top NOTICE_H of the strip whatever the strip's
        // total height, so the cascade below it starts at a fixed offset rather than a
        // fraction — a fraction would push the title around as the group grew.
        if (item.text.isNotBlank()) {
            label.color = bodyInk
            label.alpha = if (noticeSurfaceTheme.isModernFlat) (alpha * 0.92f).toInt() else alpha
            canvas.drawText(noticeClip(item.text, label, textRight - left),
                left, y + NOTICE_H * 0.80f, label)
        }

        label.alpha = 255
        heading.alpha = 255
    }

    /** [text] cut to whatever fits [width], with an ellipsis when it had to be cut. */
    private fun noticeClip(text: String, paint: Paint, width: Float): String {
        if (paint.measureText(text) <= width) return text
        var n = text.length
        while (n > 1 && paint.measureText(text.take(n) + "…") > width) n--
        return text.take(n) + "…"
    }

    private fun glassCard(
        canvas: Canvas,
        rect: android.graphics.RectF,
        radius: Float = CARD_RADIUS,
        screenCorner: Boolean = false,
        /** How present it is, for a page still arriving. See the transport buttons. */
        alpha: Float = 1f,
        /** With [screenCorner]: the card sits in the screen's bottom-right corner, not its top-right. */
        bottom: Boolean = false,
    ) {
        if ((!config.theme.isGlass && !config.theme.isModernFlat) || alpha <= 0.004f) return
        if (config.theme.isModernFlat) {
            val resolvedRadius = if (radius == CARD_RADIUS) RearThemeLook.noticeRadius(config.theme) else radius
            val path = android.graphics.Path()
            if (screenCorner) {
                val tr = GlassCard.innerRadius(cornerRadius(), Panel.WIDTH - rect.right, resolvedRadius)
                path.addRoundRect(
                    rect,
                    if (bottom) floatArrayOf(resolvedRadius, resolvedRadius, resolvedRadius, resolvedRadius, tr, tr, resolvedRadius, resolvedRadius)
                    else floatArrayOf(resolvedRadius, resolvedRadius, tr, tr, resolvedRadius, resolvedRadius, resolvedRadius, resolvedRadius),
                    android.graphics.Path.Direction.CW,
                )
            } else {
                path.addRoundRect(rect, resolvedRadius, resolvedRadius, android.graphics.Path.Direction.CW)
            }
            RearThemeLook.drawModernCard(
                canvas,
                path,
                fill = RearThemeLook.cardFill(config.theme, config.materialYouColors),
                border = RearThemeLook.cardBorder(config.theme, config.materialYouColors),
                paint = barFill,
                alpha = alpha,
            )
            return
        }
        if (alpha < 0.999f) {
            fading(canvas, rect, alpha) { glassCard(canvas, rect, radius, screenCorner, bottom = bottom) }
            return
        }
        var shape: android.graphics.Path? = null
        var radii: FloatArray? = null
        if (screenCorner) {
            val tr = GlassCard.innerRadius(cornerRadius(), Panel.WIDTH - rect.right, radius)
            radii = if (bottom) floatArrayOf(radius, radius, tr, radius) else floatArrayOf(radius, tr, radius, radius)
            cardShape.rewind()
            cardShape.addRoundRect(
                rect,
                if (bottom) floatArrayOf(radius, radius, radius, radius, tr, tr, radius, radius)
                else floatArrayOf(radius, radius, tr, tr, radius, radius, radius, radius),
                android.graphics.Path.Direction.CW,
            )
            shape = cardShape
        }
        drawGlassPane(
            canvas, rect, radius, clearReactive(rect), shape = shape,
            source = groundNode, held = true, aberration = Glass.BUTTON_ABERRATION, radii = radii,
        )
    }

    private val cardShape = android.graphics.Path()

    /** Whether the corner block has anything to say at all. */
    private fun anyExtra(): Boolean =
        config.showClock || config.showDate || config.showBattery

    /**
     * The corner block's box, or false when nothing is in it.
     *
     * Worked out in one place because two things need it: the block draws it, and the
     * masthead has to stop short of it. A card cut for the largest possible block would
     * leave a pane of empty glass under a single clock, so the count decides the height
     * and the widest line the width.
     */
    private fun extrasCard(out: android.graphics.RectF): Boolean {
        if ((!config.theme.isGlass && !config.theme.isModernFlat) || !anyExtra()) return false

        val was = extras.textSize
        extras.textSize = typed(18f)
        val widest = maxOf(
            extras.measureText("00:00"),
            maxOf(extras.measureText("WED 00"), extras.measureText("100%")),
        )
        extras.textSize = was
        val iconColW =
            if (config.showBattery && config.batteryPercentExternal) {
                maxOf(EXTRA_ICON_H, batteryGlyphWidth(EXTRA_ICON_H, inside = false))
            } else {
                EXTRA_ICON_H
            }
        val h = EXTRA_ICON_H + (EXTRA_ROWS - 1) * EXTRA_LINE_H + EXTRA_PAD_Y * 2f
        val top = topBandCentre() - h / 2f
        out.set(
            CONTENT_RIGHT + EXTRA_PAD_X -
                (EXTRA_PAD_X * 2f + iconColW + EXTRA_ICON_GAP + widest),
            top,
            CONTENT_RIGHT + EXTRA_PAD_X,
            top + h,
        )
        return true
    }

    private fun drawExtras(canvas: Canvas, bottomRight: Boolean = false) {

        // ---- the card, sized to whichever of the three are on ------------------------
        //
        // A block of one line and a block of three are different objects, and a card cut
        // for the largest of them would leave a pane of empty glass under a single clock.
        // The count decides the height; the widest line decides the width.
        // LEFT-ALIGNED INSIDE THEIR OWN BOX, not right-aligned against the panel.
        //
        // Right-aligned, three lines of different lengths leave three different left
        // edges — which nothing notices while the block floats on the panel, and which is
        // the first thing you see once it has a card around it: the type drifts away from
        // the edge it is supposed to be sitting against. The icons keep their own column
        // on the right, so both edges of the block are straight.
        val boxed = extrasCard(cardRect)
        if (boxed) glassCard(canvas, cardRect, screenCorner = true, bottom = bottomRight)

        // THE ICON LEADS. Left-aligned rows read left to right, so the mark that says what
        // the number IS should arrive before the number does — trailing it, the eye has to
        // read the value, then check what it was, then go back.
        val iconColW =
            if (config.showBattery && config.batteryPercentExternal) {
                maxOf(EXTRA_ICON_H, batteryGlyphWidth(EXTRA_ICON_H, inside = false))
            } else {
                EXTRA_ICON_H
            }
        val iconLeft = if (boxed) cardRect.left + EXTRA_PAD_X else CONTENT_RIGHT - EXTRA_ICON_H
        val squareIconX = if (boxed) iconLeft + (iconColW - EXTRA_ICON_H) / 2f else iconLeft
        val textLeft = iconLeft + iconColW + EXTRA_ICON_GAP
        val align = if (boxed) Paint.Align.LEFT else Paint.Align.RIGHT
        // Its own paint, size and alignment, every frame. `extras` is shared with the
        // clock page (92px figures), the media title, the date and the weather, and this
        // row never set its size — so whatever had drawn last decided how big the date
        // and the battery came out, and after the right sequence they stayed huge,
        // restart or not, since the sequence recurred.
        extras = extrasBody
        extras.textSize = typed(EXTRA_TEXT_SIZE)
        extras.textAlign = align

        // From the card's own top, so the two cannot drift apart when either changes.
        var baseline =
            if (boxed) cardRect.top + EXTRA_PAD_Y + EXTRA_ICON_H - 2f
            else TITLE_BASELINE - EXTRA_LIFT
        // BATTERY FIRST, then the time, then the day. The order is the user's: the
        // reading that changes fastest and matters soonest is the one at the top.
        // Battery, clock, date from the top at the top right; the same three from the
        // bottom when the row hangs in the bottom-right corner, so the battery sits
        // nearest the corner either way.
        val rows = mutableListOf<() -> Unit>()
        if (config.showBattery) rows += {
                val readoutBatteryInk = if (config.theme == com.newrearui.launcher.data.PanelTheme.MATERIAL_YOU && config.batteryColor == null) {
                    config.materialYouColors.primary
                } else {
                    config.batteryTint
                }
                extras.color = colorFor("battery", readoutBatteryInk)
                // Read from the sticky ACTION_BATTERY_CHANGED broadcast rather than
                // registering a receiver: this view is destroyed and recreated constantly,
                // and a receiver would have to be unregistered on a lifecycle this view does
                // not own. A sticky read is a snapshot with nothing to leak.
                val level = batteryPercent()
                if (level >= 0) {
                    val inside = !config.batteryPercentExternal
                    val iconW = batteryGlyphWidth(EXTRA_ICON_H, inside)
                    val iconX = if (boxed) iconLeft else CONTENT_RIGHT - iconW
                    val iconY = baseline - EXTRA_ICON_H + 2f
                    if (!inside) {
                        extras.textAlign = align
                        canvas.drawText("$level%", if (boxed) textLeft else iconX - 8f, baseline, extras)
                    }
                    drawBatteryGlyph(canvas, iconX, iconY, EXTRA_ICON_H, level)
                }
                // DOWN A LINE, like the two below it. The battery had no advance for as long
                // as it was drawn last, where there was nothing after it to push out of the
                // way. Reading order put it first — battery, hour, date — and a row that does
                // not move the baseline is a row the next one is drawn on top of.
        }
        if (config.showClock) rows += {
                // Each extra takes its own colour, eased separately. They shared one until
                // the panel had three of them, at which point "the extras colour" stopped
                // describing anything — a clock and a battery are different readings and
                // there is no reason they should agree.
                extras.color = colorFor("clock", config.clockTint)
                val now = java.util.Calendar.getInstance()
                val text = String.format(
                    "%02d:%02d",
                    now.get(java.util.Calendar.HOUR_OF_DAY),
                    now.get(java.util.Calendar.MINUTE),
                )
                // Icon on the RIGHT, text to its left. Both icons then share one edge at
                // CONTENT_RIGHT, so the two lines end on a common vertical rather than each
                // ending wherever its own text happens to stop.
                drawIcon(canvas, PanelIcons.CLOCK, squareIconX,
                    baseline - EXTRA_ICON_H + 2f, EXTRA_ICON_H)
                extras.textAlign = align
                canvas.drawText(text, if (boxed) textLeft else CONTENT_RIGHT - EXTRA_ICON_H - 8f, baseline, extras)
        }
        if (config.showDate) rows += {
                val now = java.util.Calendar.getInstance()
                // Day of the week, then the day of the month. Not the month name: on a panel
                // read at a glance, "which day is it" is the question, and the month is the
                // one part of a date nobody needs reminding of.
                val text = String.format(
                    "%s %02d",
                    DAYS[now.get(java.util.Calendar.DAY_OF_WEEK) - 1],
                    now.get(java.util.Calendar.DAY_OF_MONTH),
                )
                extras.color = colorFor("date", config.dateTint)
                // Icon on the right like its neighbours. It carries no information "TUE 20"
                // does not — but a column of three rows where one lacks the mark the other
                // two share reads as a rendering fault, and the alignment is worth more here
                // than the argument against ornament.
                drawIcon(canvas, PanelIcons.CALENDAR, squareIconX,
                    baseline - EXTRA_ICON_H + 2f, EXTRA_ICON_H)
                extras.textAlign = align
                canvas.drawText(text, if (boxed) textLeft else CONTENT_RIGHT - EXTRA_ICON_H - 8f, baseline, extras)
        }
        for (row in if (bottomRight) rows.asReversed() else rows) {
            row()
            baseline += EXTRA_LINE_H
        }
    }

    /**
     * Draws an icon centred in a fixed SQUARE cell of side [h] at [x],[y].
     *
     * The cell is the point. These glyphs are not monospaced — the clock is 0.947 of its
     * height and the battery 0.579, which at h=20 is a 7px difference — so drawing each
     * at its natural width left the two lines' text ending at different x and nothing
     * lining up. A square cell gives every icon the same footprint whatever its shape,
     * and the readings beside them share one right edge.
     */
    /**
     * An icon at [h] tall, centred in a square cell of that height at [x], [y].
     *
     * The aspect comes from the icon itself. It used to be picked by an if-chain here —
     * CLOCK's aspect for the clock, BATTERY's for everything else — so the first icon
     * added after that was written came out battery-shaped: tall and narrow, on a
     * camera. The pair now travels together and cannot be mismatched. See PanelIcons.Icon.
     *
     * In the panel's theme and the extras' colour, through Glyphs.draw — which the shell's
     * sheet draws with too; the rules for both sets are there.
     */
    private fun drawIcon(
        canvas: Canvas,
        icon: PanelIcons.Icon,
        x: Float,
        y: Float,
        h: Float,
        /** Anti-alias a traced glyph, for one drawn under a rotation. */
        smooth: Boolean = false,
    ) = Glyphs.draw(canvas, icon, config.theme, x, y, h, extras.color, iconPaint, smooth)

    /**
     * The battery as the extras row draws it: the charging glyph while a charger is in,
     * otherwise the shell with its level filled — under GLASS the traced shell, under
     * ORIGINAL the glyph. Shared with the battery line always-on puts above the clock.
     */
    private fun batteryGlyphWidth(
        h: Float,
        inside: Boolean = !config.batteryPercentExternal,
        charging: Boolean = charging(),
    ): Float {
        val bodyH = if (inside) h * 1.08f else h * 0.96f
        val bodyW = if (inside) bodyH * 1.70f else bodyH * 1.66f
        val nubW = bodyH * 0.11f
        val boltExtra = if (inside && charging) bodyH * 0.52f else 0f
        return bodyW + nubW + boltExtra
    }

    /**
     * HyperOS 3/4 horizontal pill battery icon, used appwide across all themes.
     * Supports both external percentage (charge bar + centered charging bolt) and
     * inside-icon percentage (digits clipped in contrasting ink over the charge bar).
     */
    private fun drawBatteryGlyph(
        canvas: Canvas,
        iconX: Float,
        iconY: Float,
        h: Float,
        level: Int,
        charging: Boolean = charging(),
        glass: Boolean = false,
    ) {
        val inside = !config.batteryPercentExternal
        val bodyH = if (inside) h * 1.08f else h * 0.96f
        val bodyW = if (inside) bodyH * 1.70f else bodyH * 1.66f
        val nubW = bodyH * 0.11f
        val nubH = bodyH * 0.42f

        val bodyTop = iconY + (h - bodyH) / 2f
        val bodyBottom = bodyTop + bodyH
        val bodyLeft = iconX
        val bodyRight = iconX + bodyW
        val cornerR = bodyH * 0.30f

        batteryBounds.set(bodyLeft, bodyTop, bodyRight, bodyBottom)
        batteryPath.reset()
        batteryPath.addRoundRect(batteryBounds, cornerR, cornerR, android.graphics.Path.Direction.CW)

        // Connected flush to the main body (tiny overlap avoids any AA seam).
        val nubTop = iconY + (h - nubH) / 2f
        batteryNubRect.set(bodyRight - 0.5f, nubTop, bodyRight + nubW, nubTop + nubH)
        val nubR = nubW * 0.55f

        val baseColor = extras.color
        val baseAlpha = android.graphics.Color.alpha(baseColor)
        val shellAlpha = (baseAlpha * 0.34f).toInt().coerceIn(0, 255)
        val clamped = level.coerceIn(0, 100)
        val fillRight = bodyLeft + bodyW * (clamped / 100f)

        val wasColor = extras.color
        val wasStyle = extras.style
        extras.style = Paint.Style.FILL

        val glassTintStrength = config.glassTintFor(com.newrearui.launcher.data.GlassElementKey.BATTERY)
        val gs = currentGlassStyle()
        val curStyle = activeGlassStyleOverride ?: gs ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
        val customGlassTint = gs != null && (gs.color and 0x00FFFFFF) != 0x00FFFFFF
        val pillTintAlpha = (0x10 + Math.round(glassTintStrength * 0x20)).coerceIn(0x0C, 0x36)
        val pillTint = (baseColor and 0x00FFFFFF) or (pillTintAlpha shl 24)
        // For Glass battery icons, paint the base/drained shell as darker blurred smoked glass so
        // drained area + white percentage digits never blend into an opaque white pill.
        val darkShellStyle = curStyle.copy(
            color = 0xFF0A0E16.toInt(),
            intensity = 0.85f,
            blur = maxOf(curStyle.blur, 14f),
            opaqueness = curStyle.opaqueness.coerceIn(0.22f, 0.44f),
            opaqueColor = 0xFF0B0F18.toInt(),
        )
        val glassDrawn = if (glass) {
            glassPainter.configure(darkShellStyle)
            try {
                drawGlassPane(
                    canvas, batteryBounds, cornerR, 0x440A0E16,
                    shape = null, source = clockGround(), held = true,
                    aberration = Glass.ABERRATION, styled = false,
                )
            } finally {
                glassPainter.configure(curStyle)
            }
        } else false

        // Translucent HyperOS battery shell (when flat or glass fallback) + delicate rim/nub for Liquid Glass.
        if (!glassDrawn) {
            extras.color = (baseColor and 0x00FFFFFF) or (shellAlpha shl 24)
            canvas.drawPath(batteryPath, extras)
        }
        val fillColor = if (glassDrawn && customGlassTint) {
            (colorFor(glassColorKey("glass:tint"), gs!!.color) and 0x00FFFFFF) or (baseAlpha shl 24)
        } else {
            baseColor
        }
        val nubAlpha = if (glassDrawn) {
            if (clamped >= 100) (baseAlpha * 0.46f).toInt().coerceIn(0, 255)
            else (baseAlpha * 0.28f).toInt().coerceIn(0, 255)
        } else if (clamped >= 100) {
            baseAlpha
        } else {
            shellAlpha
        }
        extras.color = (fillColor and 0x00FFFFFF) or (nubAlpha shl 24)
        canvas.drawRoundRect(batteryNubRect, nubR, nubR, extras)

        // Left-to-right charge level fill: luminous frosted glass sheen on Liquid Glass, solid color otherwise.
        if (clamped > 0) {
            if (glassDrawn) {
                canvas.save()
                canvas.clipPath(batteryPath)
                canvas.clipRect(bodyLeft, bodyTop, fillRight, bodyBottom)
                drawGlassPane(
                    canvas, batteryBounds, cornerR, pillTint,
                    shape = null, refract = clamped >= 15, rim = false, source = clockGround(),
                    held = true, aberration = Glass.ABERRATION, styled = customGlassTint,
                )
                val fillTintAlpha = (baseAlpha * (0.42f + 0.24f * glassTintStrength)).toInt().coerceIn(88, 184)
                extras.color = (fillColor and 0x00FFFFFF) or (fillTintAlpha shl 24)
                canvas.drawRect(bodyLeft, bodyTop, fillRight, bodyBottom, extras)
                canvas.restore()
            } else {
                val layer = canvas.saveLayer(batteryBounds.left - 1f, batteryBounds.top - 1f, batteryBounds.right + 1f, batteryBounds.bottom + 1f, null)
                canvas.drawRoundRect(batteryBounds, cornerR, cornerR, batteryMaskPaint)
                batterySrcInPaint.color = (fillColor and 0x00FFFFFF) or (baseAlpha shl 24)
                canvas.drawRect(bodyLeft, bodyTop, fillRight, bodyBottom, batterySrcInPaint)
                canvas.restoreToCount(layer)
            }
        }
        if (glassDrawn) {
            extras.style = Paint.Style.STROKE
            extras.strokeWidth = 1.3f
            extras.color = (0x00FFFFFF) or ((baseAlpha * 0.30f).toInt().coerceIn(24, 96) shl 24)
            canvas.drawRoundRect(batteryBounds, cornerR, cornerR, extras)
            if (clamped in 1..99) {
                extras.color = (0x00FFFFFF) or ((baseAlpha * 0.44f).toInt().coerceIn(36, 128) shl 24)
                canvas.drawLine(fillRight, bodyTop + 1.5f, fillRight, bodyBottom - 1.5f, extras)
            }
            extras.style = Paint.Style.FILL
        }

        // Contrasting ink for overlays (percentage digits or centered bolt) over the filled bar.
        val r = android.graphics.Color.red(fillColor)
        val g = android.graphics.Color.green(fillColor)
        val b = android.graphics.Color.blue(fillColor)
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        val contrastInk = (if (luma > 140f) 0x00101014 else 0x00FFFFFF) or (baseAlpha shl 24)

        if (inside) {
            val label = "$clamped"
            batteryTextPaint.textSize = bodyH * 0.78f
            batteryTextPaint.getTextBounds(label, 0, label.length, batteryTextBounds)
            val textX = (bodyLeft + bodyRight) / 2f - batteryTextBounds.exactCenterX() - bodyW * 0.018f
            val textY = (bodyTop + bodyBottom) / 2f - batteryTextBounds.exactCenterY()

            if (clamped < 100) {
                canvas.save()
                canvas.clipPath(batteryPath)
                canvas.clipRect(fillRight, bodyTop, bodyRight, bodyBottom)
                batteryTextPaint.color = fillColor
                canvas.drawText(label, textX, textY, batteryTextPaint)
                canvas.restore()
            }
            if (clamped > 0) {
                canvas.save()
                canvas.clipPath(batteryPath)
                canvas.clipRect(bodyLeft, bodyTop, fillRight, bodyBottom)
                batteryTextPaint.color = contrastInk
                canvas.drawText(label, textX, textY, batteryTextPaint)
                canvas.restore()
            }
            if (charging) {
                val bx = batteryNubRect.right + bodyH * 0.12f
                val bw = bodyH * 0.36f
                val bh = bodyH * 0.70f
                val by = iconY + (h - bh) / 2f
                setBatteryBoltPath(bx, by, bw, bh)
                extras.color = fillColor
                canvas.drawPath(batteryBoltPath, extras)
            }
        } else if (charging) {
            val bw = bodyH * 0.46f
            val bh = bodyH * 0.74f
            val bx = (bodyLeft + bodyRight - bw) / 2f
            val by = bodyTop + (bodyH - bh) / 2f
            setBatteryBoltPath(bx, by, bw, bh)

            if (clamped < 100) {
                canvas.save()
                canvas.clipPath(batteryPath)
                canvas.clipRect(fillRight, bodyTop, bodyRight, bodyBottom)
                extras.color = fillColor
                canvas.drawPath(batteryBoltPath, extras)
                canvas.restore()
            }
            if (clamped > 0) {
                canvas.save()
                canvas.clipPath(batteryPath)
                canvas.clipRect(bodyLeft, bodyTop, fillRight, bodyBottom)
                extras.color = contrastInk
                canvas.drawPath(batteryBoltPath, extras)
                canvas.restore()
            }
        }

        extras.color = wasColor
        extras.style = wasStyle
    }

    private fun setBatteryBoltPath(x: Float, y: Float, w: Float, h: Float) {
        batteryBoltPath.reset()
        batteryBoltPath.moveTo(x + w * 0.60f, y)
        batteryBoltPath.lineTo(x, y + h * 0.56f)
        batteryBoltPath.lineTo(x + w * 0.44f, y + h * 0.56f)
        batteryBoltPath.lineTo(x + w * 0.34f, y + h)
        batteryBoltPath.lineTo(x + w, y + h * 0.44f)
        batteryBoltPath.lineTo(x + w * 0.56f, y + h * 0.44f)
        batteryBoltPath.close()
    }

    private fun charging(): Boolean {
        val intent = context.registerReceiver(
            null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
        ) ?: return false
        val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
        return status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
            status == android.os.BatteryManager.BATTERY_STATUS_FULL
    }

    private fun batteryPercent(): Int {
        val intent = context.registerReceiver(
            null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
        ) ?: return -1
        val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        return if (level < 0 || scale <= 0) -1 else level * 100 / scale
    }

    /**
     * The masthead's baseline: the middle of the band above the first card.
     *
     * Optical rather than arithmetic — text centres on its own ink, not on its line box,
     * so the half-height used here is half the CAP height and the descenders are ignored.
     * A title centred on its line box sits visibly low, every time.
     */
    /**
     * Where the masthead's centre is.
     *
     * The bar column's middle until the corner block is there, and then the middle of
     * what is left of the row. Centred on the column it reached under the clock — close
     * enough to look accidental before either had a card, and plainly wrong once both
     * did. Centring it on the space it actually has is the same idea the block above the
     * first card uses: put a thing in the middle of its own region, not at an offset from
     * somewhere else.
     */
    private fun titleMid(w: Float): Float {
        val mid = (BAR_LEFT + BAR_RIGHT) / 2f
        if (!extrasCard(extrasRect)) return mid
        // PUSHED LEFT ONLY AS FAR AS IT HAS TO BE.
        //
        // The first attempt centred the masthead in the space beside the corner block,
        // which moved it the WRONG WAY: that space is wider than the bar column, so
        // centring in it shifted the title right, into the very thing it was supposed to
        // clear. What it actually needs is its own column's centre, and to give ground
        // only when the block would otherwise be underneath it.
        val limit = extrasRect.left - CARD_GAP - w / 2f - TITLE_PAD_X
        return minOf(mid, limit)
    }

    private fun titleBaseline(): Float {
        if (firstCardTop <= 0f) return TITLE_BASELINE
        return topBandCentre() + title.textSize * TITLE_OPTICAL
    }

    private fun topBandCentre(): Float =
        if (firstCardTop > 0f) firstCardTop / 2f
        else TITLE_BASELINE - EXTRA_ICON_H / 2f

    /** How far below a centre a cap-height baseline sits, as a fraction of the size. */
    private var firstCardTop = 0f

    private fun drawTitle(canvas: Canvas) {
        // Centred over the BAR COLUMN, not the whole canvas side — the same rule the
        // maker's mark follows, so the masthead and the artwork share one axis instead
        // of each being centred on something different.
        //
        // PAINTED IN BOTH THEMES. It was briefly a lens shaped like its own letterforms
        // under GLASS — the panel showing through the type, bevelled at the strokes —
        // which worked and was not wanted: a masthead is the one thing on this panel that
        // has to be read at a glance from across a room, and a lens over a dark panel is
        // dark. Glass is for the things you look past; this is a thing you look at.
        // ---- its own card -----------------------------------------------------------
        //
        // Sized to the title rather than to the column: the masthead is free text and a
        // card cut to the bar column would be a wide empty pane behind a short word. The
        // corner is not the screen's — this one sits in the middle of the panel and has
        // the display's curve nowhere near it.
        val baseline = titleBaseline()
        if (config.theme.isGlass || config.theme.isModernFlat) {
            val w = title.measureText(config.title)
            val mid = titleMid(w)
            // STOPPING SHORT OF THE CORNER BLOCK. The masthead is centred on the bar
            // column and the clock is in the corner, and until both had cards the two
            // merely came close; two overlapping sheets of glass make it obvious, and
            // they double their own tint where they cross.
            var rightEdge = mid + w / 2f + TITLE_PAD_X
            if (extrasCard(extrasRect)) {
                rightEdge = minOf(rightEdge, extrasRect.left - CARD_GAP)
            }
            // THE SAME HEIGHT AS THE BLOCK BESIDE IT. Two cards on one row at two
            // heights read as two unrelated things that happen to be level; matched, they
            // read as one band of furniture. The corner block is the taller of the two and
            // is sized by its contents, so it sets the height and the masthead takes it —
            // centred on the title's own middle, so the type stays where it was.
            val mine = title.textSize * TITLE_OPTICAL * 2f + TITLE_PAD_Y * 2f
            val h = if (extrasCard(extrasRect)) maxOf(mine, extrasRect.height()) else mine
            val centreY = baseline - title.textSize * TITLE_OPTICAL
            cardRect.set(
                mid - w / 2f - TITLE_PAD_X,
                centreY - h / 2f,
                rightEdge,
                centreY + h / 2f,
            )
            if (cardRect.width() > CARD_RADIUS * 2f) glassCard(canvas, cardRect)
        }

        title.color = colorFor("title", config.fontColor ?: config.titleColor)

        canvas.drawText(config.title, titleMid(title.measureText(config.title)), baseline, title)
    }

    /** Media sits above the main screen, with the widget drawer below it. */
    private val readoutGone: Boolean get() = true
    private val mediaPage: Int get() = 0
    private val clockPage: Int get() = if (mediaPageAvailable()) 1 else 0
    private val homePage: Int get() = clockPage
    private var readoutWasGone = false

    /**
     * What the preview on the front screen mirrors so that it shows what the back
     * shows: the page, always-on, the slider, the closed rings, the table lights, and
     * the display's own corner radius. The panel publishes one whenever it changes;
     * the preview applies it. Everything else the two already share — the state, the
     * config, the notifications and the media arrive at both by the same broadcasts.
     */
    data class Mirror(
        val page: Int, val aod: Boolean, val locked: Boolean, val ringsClosed: Boolean,
        val tableGlow: Boolean, val corner: Float,
        /** The control centre is down, or on its way (not the preview's: the panel's guard rides on it). */
        val controlCenter: Boolean = false,
    )
    var onMirror: ((Mirror) -> Unit)? = null
    private var lastMirror: Mirror? = null
    private fun logicalPage(p: Int): Int = when {
        wantsFullscreenWidgetsPage() && p == fullscreenWidgetsPage() -> PAGE_WIDGETS_AUTO
        mediaPageAvailable() && p == mediaPage -> PAGE_MEDIA
        else -> PAGE_NOTICES
    }

    private fun publishMirror() {
        val cb = onMirror ?: return
        val m = Mirror(logicalPage(pager.page), aod, locked, ringsClosed, tableGlow, cornerRadius(), controlCenterUp)
        if (m != lastMirror) { lastMirror = m; cb(m) }
    }
    /** Have the mirror published again on the next frame, whether or not it changed. */
    fun republishMirror() { lastMirror = null; invalidate() }

    /** The preview takes the back's state. The corner is the back's measured one, not this window's. */
    fun mirror(m: Mirror) {
        cornerRadius = m.corner
        if (ringsClosed != m.ringsClosed) ringsClosed = m.ringsClosed
        if (tableGlow != m.tableGlow) tableGlow = m.tableGlow
        val requestedPage = when (m.page) {
            PAGE_WIDGETS_AUTO -> fullscreenWidgetsPage()
            PAGE_MEDIA -> if (mediaPageAvailable()) mediaPage else clockPage
            PAGE_NOTICES -> clockPage
            else -> m.page.coerceIn(0, (pager.pages - 1).coerceAtLeast(0))
        }
        val stayingWidgetsAod = m.aod && wantsFullscreenWidgetsPage() && requestedPage == fullscreenWidgetsPage()
        if (stayingWidgetsAod) pager.jumpTo(requestedPage)
        val leavingAod = aod && !m.aod
        if (aod != m.aod) aod = m.aod
        if (m.locked) aodSliderShown = true
        if (m.locked && !locked) lock() else if (!m.locked && locked) unlock()
        if (!m.locked && lockAt == 0L) aodSliderShown = false
        if (stayingWidgetsAod) {
            aodReturnPage = requestedPage
            pager.jumpTo(requestedPage)
        } else if (leavingAod) pager.goTo(requestedPage, SystemClock.uptimeMillis(), AOD_FADE_MS.toFloat())
        else if (!aod) pager.settleTo(requestedPage, SystemClock.uptimeMillis())
        invalidate()
    }

    /** Whether the media page was wanted last frame, and whether that has been seen at all yet. */
    private var mediaPageWasWanted = false
    private var mediaWantKnown = false

    /**
     * The artwork slot: the maker's mark, the user's own image, or the media controls.
     *
     * One region, one occupant. The controls do not sit beside the artwork or shrink it
     * — they take the whole slot for as long as something is playing and hand it back
     * when it stops. Anything else divides 278 units of a 904-unit panel into two things
     * that are each too small to read.
     */
    private fun drawMark(canvas: Canvas, dx: Float, dy: Float) {
        val region = markRegion()

        // THE LOCK TAKES THE SLOT, on the same drum and over the same 200ms as the two
        // things that normally share it. Whatever is in there leaves through the bottom
        // and the slider arrives from the top — one movement, indistinguishable from the
        // artwork handing over to the player, which is what was asked for.
        val lock = lockSwap(frameNowMs)
        if (lock >= 0.999f) {
            mediaStrip = null
            return
        }
        if (lock > 0.001f) {
            // The occupant leaves through the bottom on the lock's drum. What replaces it
            // is NOT drawn here — see drawLockOverlay for why the slider cannot live in
            // this slot even though it takes its place.
            canvas.save()
            canvas.clipRect(mediaClip(region))
            canvas.translate(0f, lock * mediaClip(region).height())
            drawSlot(canvas, region, dx, dy)
            canvas.restore()
            // No strip while the slider is anywhere near the slot. The transport buttons
            // register their targets as they draw, and a half-departed row that still
            // answered to a press is exactly the kind of thing the lock exists to stop.
            mediaStrip = null
            return
        }
        drawSlot(canvas, region, dx, dy)
    }

    /** What the slot holds when the panel is not locked: the mark, or the player. */
    private fun drawSlot(
        canvas: Canvas,
        region: android.graphics.RectF,
        dx: Float,
        dy: Float,
    ) {
        val swap = mediaSwap(frameNowMs)
        if (swap <= 0.001f) {
            mediaStrip = null
            drawArt(canvas, region)
            return
        }

        // A drum, exactly like the notification wheel, and for the same reason: the two
        // occupants of this slot are alternatives rather than states of one thing, so
        // one leaves as the other arrives. A cross-fade would have the mark and the
        // track name both half-visible over each other in the middle, which on a
        // 70-unit strip is a smudge.
        canvas.save()
        // Clipped to the WIDER band, or the cover would be cut off at the mark's edge
        // as it slides — and to the strip above it, which the progress bar lives in.
        canvas.clipRect(mediaClip(region))
        val h = region.height()
        if (swap < 0.999f) {
            canvas.save()
            // The artwork leaves through the BOTTOM of the clip, which now extends below
            // the band for the progress bar — travelling only the band's height would
            // leave a sliver of it standing in that strip for the whole crossing.
            canvas.translate(0f, swap * mediaClip(region).height())
            drawArt(canvas, region)
            canvas.restore()
        }
        canvas.save()
        canvas.translate(0f, -(1f - swap) * h)
        drawMediaRow(canvas, region, swap >= 0.999f, dx, dy)
        canvas.restore()
        canvas.restore()
    }

    /**
     * The slider, at its fixed place on the panel, arriving on the lock's drum.
     *
     * Same movement as the slot's occupant leaving — in from the top over the same 200ms
     * — so the two read as one drum turning even though only one of them is in the slot.
     * Clipped to its own band so it is not visible above the panel on the way in.
     *
     * No burn-in drift. The drift shifts what is painted and never the window, so a
     * drifted slider would walk a few units away from the touch target that answers for
     * it — and this one is only up for seconds at a time, which is no burn-in risk at all.
     */
    private fun drawLockOverlay(canvas: Canvas) {
        if (suppressInlineLock) return
        if (aod && !aodPeek && !aodSliderShown) return
        val lock = lockSwap(frameNowMs)
        if (lock <= 0.001f) return
        val alpha = sleepSliderAlpha.coerceIn(0f, 1f)
        if (alpha <= 0.001f) return
        val alphaLayer = if (alpha < 0.999f) {
            canvas.saveLayerAlpha(null, (alpha * 255f).toInt())
        } else {
            -1
        }
        val region = markRegion()
        canvas.save()
        // THE BAND IS FOR THE ARRIVAL, AND NOTHING ELSE. It clips the slider to the slot
        // while it slides down into it, which is the whole reason it exists — but it was
        // left in place afterwards, and a held knob swells to one and a half times the
        // slot's height. Half of that swell is above the band, so the thing that grows to
        // say "yes, you have this" had its top sheared off at the moment it grew.
        //
        // Once it has arrived there is nothing to slide and the translate is zero, so the
        // band has no work left to do.
        if (lock < 0.999f) {
            canvas.clipRect(
                0f, region.top, Panel.WIDTH.toFloat(), region.bottom + LOCK_BAND_SLOP,
            )
            canvas.translate(0f, -(1f - lock) * (region.height() + LOCK_BAND_SLOP))
        }
        drawLock(canvas, region, lockKnob(frameNowMs))
        canvas.restore()
        if (alphaLayer >= 0) canvas.restoreToCount(alphaLayer)
    }

    /**
     * The unlock slider.
     *
     * Drawn in the panel's own vocabulary rather than in a system lockscreen's: a groove,
     * a knob and a word, in the same greys and the same mono face as everything else. It
     * is not pretending to be Android's lockscreen, because it is not one — the phone is
     * not locked, this one surface is.
     *
     * The track is the FULL slot band and the knob is a disc inside it. That is what
     * makes the target findable by thumb on the back of a phone: the groove is a physical
     * hint about where to put a finger and which way to push, and it is the only thing on
     * the panel at that moment.
     */
    private fun drawLock(
        canvas: Canvas,
        region: android.graphics.RectF,
        progress: Float,
    ) {
        val h = region.height()
        val r = h / 2f
        scratch.set(LockSlider.left(), region.top, LockSlider.right(), region.bottom)
        val glass = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.LOCK_SLIDER, config.glassOnSliders)

        when {
            glass -> {
                if (!drawGlassPane(canvas, scratch, r, reactive(Glass.TINT, scratch))) {
                    barTrack.color = Panel.Palette.TRACK
                    canvas.drawRoundRect(scratch, r, r, barTrack)
                }
            }
            config.theme.isModernFlat -> {
                RearThemeLook.drawModernCard(
                    canvas,
                    scratch,
                    r,
                    fill = RearThemeLook.tileOffFill(config.theme, config.materialYouColors),
                    border = RearThemeLook.cardBorder(config.theme, config.materialYouColors),
                    paint = barTrack,
                )
            }
            else -> {
                // Filled at the palette's track grey and edged a shade brighter, the same two
                // tones the metrics bars use — a channel cut into the panel rather than a
                // control laid on top of it.
                barTrack.color = Panel.Palette.TRACK
                canvas.drawRoundRect(scratch, r, r, barTrack)
                track.color = Panel.Palette.RULE
                track.strokeWidth = 1.5f
                canvas.drawRoundRect(scratch, r, r, track)
            }
        }

        // The instruction, defaulting to crisp white or the user's custom lock text color.
        val labelInk = config.lockTextColor?.let { (it and 0x00FFFFFF) or (0xFF shl 24) }
            ?: if (config.theme.isModernFlat) RearThemeLook.onSurface(config.theme, config.materialYouColors) else 0xFFFFFFFF.toInt()
        drawLockLabel(canvas, region, labelInk, LOCK_TEXT_ALPHA)

        // AND A SECOND COPY OF IT, IN THE ACCENT, INVISIBLE — with the panel behind it.
        //
        // This is the tab bar's own trick. Its tabs are drawn twice: once normally, and
        // once tinted and at zero alpha, and the indicator's backdrop is the tinted copy.
        // So a tab the indicator is over shows through it in the accent while every other
        // tab stays plain — the indicator does not paint anything, it REVEALS.
        //
        // The panel goes in underneath because this is an overlay: the scene is finished
        // and can be sampled, so the indicator bends the readout as well as the words.
        val customSliderColor = config.lockSliderColor?.let { (it and 0x00FFFFFF) or (0xFF shl 24) }
        val revealColor = customSliderColor ?: labelInk
        val layer = if (glass) {
            localBackdrop(canvas, scratch, visible = false) { into ->
                (into as? android.graphics.RecordingCanvas)?.drawRenderNode(paneBackdrop)
                // The container's own body, so the indicator bends the track it is
                // riding rather than showing the panel straight through it.
                panePaint.shader = null
                panePaint.style = Paint.Style.FILL
                panePaint.color = config.glassStyle?.let { styledTint(it, scratch) } ?: Glass.TINT
                into.drawRoundRect(scratch, r, r, panePaint)
                (config.glassStyle ?: com.newrearui.launcher.data.GlassStyle.DEFAULT).takeIf { it.opaqueness > 0.004f }?.let { gs ->
                    val alpha = Math.round(gs.opaqueness.coerceIn(0f, 1f) * 255f).coerceIn(0, 255)
                    panePaint.color = (gs.opaqueColor and 0x00FFFFFF) or (alpha shl 24)
                    into.drawRoundRect(scratch, r, r, panePaint)
                }
                drawLockLabel(into, region, revealColor, 255f)
            }
        } else {
            null
        }

        // The indicator, swelling while it is held — the reference's pressedScale. The
        // finger is on the BACK of the phone and covers nothing, so there is no contact
        // patch to see; the control growing is the only acknowledgement available.
        val press = lockPress(frameNowMs)
        val grow = 1f + (LockSlider.PRESSED_SCALE - 1f) * press
        val tw = LockSlider.thumbWidth(h) * grow
        val th = LockSlider.thumbHeight(h) * grow
        val cx = LockSlider.thumbLeft(progress, h) + LockSlider.thumbWidth(h) / 2f
        val cy = region.centerY()
        lockThumb.set(cx - tw / 2f, cy - th / 2f, cx + tw / 2f, cy + th / 2f)
        val tr = th / 2f

        val gs = currentGlassStyle()
        val hasCustomGlass = gs != null && (gs.opaqueness > 0.004f || (gs.color and 0x00FFFFFF) != 0x00FFFFFF)
        val thumbTint = customSliderColor?.let { (it and 0x00FFFFFF) or (0x78 shl 24) } ?: Glass.THUMB_TINT
        val paned = glass && drawGlassPane(
            canvas, lockThumb, tr, thumbTint,
            source = layer ?: sceneNode, held = true,
            styled = customSliderColor == null && hasCustomGlass,
        )
        val thumbFill = customSliderColor ?: when {
            config.theme.isMaterialYou -> config.materialYouColors.primary
            config.theme.isMiuix -> 0xFFFFFFFF.toInt()
            else -> Panel.Palette.FG
        }
        if (!paned) {
            barFill.color = thumbFill
            canvas.drawRoundRect(lockThumb, tr, tr, barFill)
        }

        // A chevron pointing the way. Two strokes rather than a traced glyph: the icon
        // set has no arrow, and an arrow is two lines.
        val a = LOCK_CHEV * 0.5f * grow
        arc.color = when {
            customSliderColor != null ->
                if (androidx.core.graphics.ColorUtils.calculateLuminance(customSliderColor) > 0.45) 0xFF101216.toInt() else 0xFFFFFFFF.toInt()
            paned -> Panel.Palette.FG
            config.theme.isMaterialYou -> config.materialYouColors.onPrimary
            config.theme.isMiuix -> RearThemeLook.MIUIX_CARD_FILL
            else -> Panel.Palette.BG
        }
        arc.strokeWidth = LOCK_CHEV_W
        arc.strokeCap = Paint.Cap.ROUND
        canvas.save()
        canvas.translate(cx, cy)
        canvas.drawLine(-a * 0.45f, -a, a * 0.5f, 0f, arc)
        canvas.drawLine(a * 0.5f, 0f, -a * 0.45f, a, arc)
        canvas.restore()
        arc.strokeCap = Paint.Cap.BUTT
    }

    /**
     * The instruction, centred in the track.
     *
     * Drawn twice per frame at two colours — see drawLock — so it is one function rather
     * than one function and a copy of it that will drift.
     */
    private fun drawLockLabel(
        canvas: Canvas,
        region: android.graphics.RectF,
        colour: Int,
        alpha: Float,
    ) {
        val was = extras.textAlign
        extras.textAlign = Paint.Align.CENTER
        extras.textSize = typed(LOCK_TEXT)
        extras.color =
            (colour and 0x00FFFFFF) or (alpha.toInt().coerceIn(0, 255) shl 24)
        canvas.drawText(
            LOCK_LABEL,
            (LockSlider.left() + LockSlider.right()) / 2f,
            region.centerY() + LOCK_TEXT * 0.36f,
            extras,
        )
        extras.textAlign = was
    }

    /**
     * How far the media page's title block moves up to clear the unlock slider.
     *
     * MEASURED, not a constant, because both ends of it move: the slider sits in the mark
     * band, whose height is derived from the bar span, and the artist's descent depends on
     * the face and the theme's scale. A number typed in here would be right for one of
     * those and quietly wrong for the next.
     *
     * Scaled by the lock's own swap so the block rises as the slider arrives and settles
     * back as it leaves — the same movement, not a jump on either side of it.
     */
    private fun lockLift(): Float {
        val swap = lockSwap(frameNowMs)
        if (swap <= 0.001f) return 0f
        val hasArtist = !media?.artist.isNullOrBlank()
        val was = extras.textSize
        extras.textSize = typed(if (hasArtist) MediaPage.ARTIST_SIZE else MediaPage.TITLE_SIZE)
        val below = (if (hasArtist) MediaPage.ARTIST_BASELINE else MediaPage.TITLE_BASELINE) + extras.fontMetrics.descent
        extras.textSize = was
        val room = markRegion().top - LOCK_TEXT_CLEARANCE
        return swap * kotlin.math.max(0f, below - room)
    }

    /** How much air the title block keeps above the slider once it has moved. */
    private val LOCK_TEXT_CLEARANCE = 4f

    /** How far the indicator has swollen, 0 to 1, easing both ways. */
    private fun lockPress(nowMs: Long): Float {
        if (lockPressAt == 0L) return lockPressTo
        val t = (nowMs - lockPressAt).toFloat() / LockSlider.PRESS_MS
        if (t >= 1f) return lockPressTo
        animating = true
        return lockPressFrom + (lockPressTo - lockPressFrom) * Tween.easeInOut(t.coerceIn(0f, 1f))
    }

    private fun pressLock(down: Boolean) {
        val to = if (down) 1f else 0f
        if (to == lockPressTo) return
        lockPressFrom = lockPress(SystemClock.uptimeMillis())
        lockPressTo = to
        lockPressAt = SystemClock.uptimeMillis()
    }

    private var lockPressFrom = 0f
    private var lockPressTo = 0f
    private var lockPressAt = 0L

    private val lockThumb = android.graphics.RectF()
    private val noticeShape = android.graphics.Path()

    /**
     * The band the media row occupies: the artwork slot, plus the corner the close
     * button used to sit in.
     *
     * Wider than the slot the mark uses. The mark is a logo and belongs on the bar
     * column it is aligned to; the media row is three things side by side and was
     * cramped into 278 units, clipping most track titles at thirteen characters. The
     * space left of the bar column was doing nothing once the close button moved, and it
     * is exactly where a cover wants to be.
     */
    /**
     * A record, big, behind the readout.
     *
     * The first version drew the cover art over the whole disc and it looked like a CD,
     * because that is what a CD is. A record is black; its picture is a label the size of
     * a fist in the middle; and the rest of it is grooves. Getting that round meant
     * giving up the idea that the artwork IS the disc.
     *
     * The grooves are concentric and therefore invariant under rotation — they cannot
     * show that it is turning, and are not asked to. The label carries the movement,
     * exactly as it does on a deck.
     *
     * Everything here is drawn against the panel's own foreground at low alpha rather
     * than in absolute greys. The background is the user's to choose, and a record mixed
     * from black would vanish on a dark panel and sit like a hole in a light one.
     */
    /**
     * The cover object: placement, and how many of them there are this frame.
     *
     * Split from the drawing because a track change can put TWO on the panel at once —
     * one leaving and one arriving — and the thing that draws a record has no business
     * knowing about that.
     */
    private fun drawVinyl(
        canvas: Canvas,
        paging: Float,
        notice: Float,
        rings: PanelGeometry,
    ) {
        // The track that is playing, or the one that just stopped. A cover cannot leave
        // if it is deleted the instant the music ends — this used to return here and the
        // disc simply blinked out, which is the one exit a physical object never makes.
        val m = media ?: departing ?: return
        val swap = mediaSwap(frameNowMs)
        if (swap <= 0.001f) return

        // THE LOCK LEAVES THE RECORD ALONE, at the user's decision after seeing it both
        // ways. It was sent out and brought back at first, on the same exit the music
        // stopping gives it — which animated well, and was the wrong call: the disc is
        // scenery rather than a control, so hiding it bought no safety and cost the panel
        // most of what it looks like. What has to go is anything that can be PRESSED, and
        // the slider covers that band on both pages by itself.
        val base = discAt(paging, notice)
        // Slides out of the bottom when the music stops. It arrived as an object and it
        // leaves as one, the way a record comes off a deck.
        // AND IT GETS OUT OF THE WAY OF THE PAGE ABOVE. The record is drawn behind every
        // page, which is right for the two that were built around it and wrong for the
        // notification page: a clock, a date and a card of somebody's messages, all laid
        // over a black disc with grooves in it. The date in particular was unreadable
        // wherever it crossed the label.
        //
        // It goes DOWN rather than fading, and it goes down with the scroll, because that
        // is what the gesture is already saying: the readout is sliding off the bottom and
        // the record is part of the readout. Sunk until only a slice of its top edge shows
        // along the bottom of the panel — enough to say what is still down there, not
        // enough to read anything through.
        val sunk =
            if (config.mediaArt == MediaArt.VINYL) {
                noticing * (Panel.HEIGHT * (1f - VINYL_PEEK) - (base.cy - base.radius))
            } else {
                // THE SQUARE IS NOT SCENERY. Everything above about the lock and the peek
                // is true of the record and false of the row's thumbnail, which is a
                // control-sized picture sitting in the very band the slider covers and in
                // the corner the page above the readout is supposed to clear.
                //
                // So it leaves through the bottom on the lock's own drum, the way the
                // rest of the row does — on the readout page only, weighted by how far it
                // has travelled toward the media page, where it is the picture in the
                // middle and the slider covers its band by itself. And on the page above
                // it goes ALL the way down rather than to a peek: a peek is a slice of a
                // record's top edge saying what is down there, and a slice of a thumbnail
                // is a stripe of nothing in particular.
                val exit = Panel.HEIGHT - (base.cy - base.radius)
                maxOf(noticing, lockSwap(frameNowMs) * (1f - paging)) * exit
            }
        val resting = MediaLayout.Disc(
            base.cx,
            base.cy + (1f - swap) * (Panel.HEIGHT + base.radius) + maxOf(0f, sunk),
            base.radius,
        )

        // ---- changing tracks --------------------------------------------------
        //
        // The two styles change differently, because they are different objects — and
        // the record changes differently again depending on which page it is on, because
        // only one of them has rings to use.
        //
        // A RECORD crosses: the old one slides away and the new one arrives from the
        // opposite side at the same moment, the way a stack feeds through. A SQUARE does
        // not cross — it leaves and the next one follows it back in from the same side,
        // like a card being pulled out and another pushed in behind it. Two pictures
        // passing each other mid-air would read as a shuffle rather than a change.
        //
        // The AXIS follows the page: down and up on the readout, where the panel is tall
        // and the record hangs off the bottom, and sideways on the media page, where it
        // is the only thing in the middle and there is width to move it through. Blended
        // by `paging`, so a change caught mid-scroll travels on the diagonal rather than
        // snapping from one axis to the other.
        val leaving = swapFrom
        val progress = swapProgress(frameNowMs)
        if (progress == null || leaving == null) {
            swapArriving = false
            swapFromDisc = null
            // The change is over: the departing sheet has nothing left to travel with.
            if (!swapLyrics.isEmpty) {
                swapLyrics = com.newrearui.launcher.data.Lrc.NONE
                swapLyricLine = -1
            }
            drawCoverAt(canvas, resting, m, paging)
            // Around the settled record only. A track being changed has no sheet yet by
            // construction — the old one was dropped the moment the title moved — so
            // there is nothing to carry through the swap and nothing to decide about how
            // it should travel.
            drawLyrics(canvas, resting, paging, notice, colorFor("media:lyrics", config.mediaLyricsTint))
            return
        }
        animating = true

        val reach = MediaLayout.Disc(0f, 0f, resting.radius)
        val down = Panel.HEIGHT + reach.radius
        val right = Panel.WIDTH - Panel.CUTOUT_RIGHT + reach.radius

        fun shifted(along: Float) = MediaLayout.Disc(
            resting.cx + right * along * paging,
            resting.cy + down * along * (1f - paging),
            resting.radius,
        )

        val exit = MediaPage.SWAP_EXIT_MS /
            (MediaPage.SWAP_EXIT_MS + MediaPage.SWAP_ENTER_MS)
        // Where the one going out sets off from: the deck, or where it had got to coming in.
        val start = swapFromDisc ?: resting
        fun coming(disc: MediaLayout.Disc): MediaLayout.Disc { swapArriving = true; swapArrivingDisc = disc; return disc }

        // ON THE MEDIA PAGE a record still changes through the rings: it shrinks into
        // the top one and the next grows out of the bottom one. That belongs to this page
        // and to this object — there are two lens rings here doing nothing else, and a
        // ring encircles a lens with no display behind it, so a disc shrunk to that size
        // has genuinely gone rather than merely faded.
        //
        // The readout page has no such rings to use, which is why the record slides there
        // instead. Chosen by which page the change lands on rather than blended between
        // them: a flight into a ring and a slide off the bottom are different journeys,
        // and halfway between the two is neither.
        if (config.mediaArt == MediaArt.VINYL && paging > 0.5f) {
            val ring = if (progress < exit) rings.personal else rings.work
            val inRing = MediaLayout.Disc(
                ring.cx, ring.cy, ring.radius - MediaPage.SWAP_RING_INSET)
            if (progress < exit) {
                val e = Tween.easeInOut(progress / exit)
                val going = lerpDisc(start, inRing, e)
                swapArriving = false
                drawCoverAt(canvas, going, leaving, paging)
                drawLeavingLyrics(canvas, going, 1f - e, paging,
                    colorFor("media:lyrics", config.mediaLyricsTint))
            } else {
                val e = Tween.easeInOut((progress - exit) / (1f - exit))
                drawCoverAt(canvas, coming(lerpDisc(inRing, resting, e)), m, paging)
            }
            return
        }

        if (config.mediaArt == MediaArt.VINYL) {
            // Crossing: both at once, one going and one coming from the far side.
            val e = Tween.easeInOut(progress)
            if (e < 0.999f) {
                val going = if (swapFromDisc != null) lerpDisc(start, shifted(1f), e) else shifted(e)
                drawCoverAt(canvas, going, leaving, paging)
                drawLeavingLyrics(canvas, going, 1f - e, paging,
                    colorFor("media:lyrics", config.mediaLyricsTint))
            }
            // The one coming is the one to send out again only once it is the nearer of the two.
            val arriving = shifted(-(1f - e))
            if (e >= 0.5f) coming(arriving) else swapArriving = false
            drawCoverAt(canvas, arriving, m, paging)
            return
        }

        // Following: out first, then the next one back in behind it.
        if (progress < exit) {
            val e = Tween.easeInOut(progress / exit)
            val going = if (swapFromDisc != null) lerpDisc(start, shifted(1f), e) else shifted(e)
            swapArriving = false
            drawCoverAt(canvas, going, leaving, paging)
            drawLeavingLyrics(canvas, going, 1f - e, paging,
                colorFor("media:lyrics", config.mediaLyricsTint))
        } else {
            val e = Tween.easeInOut((progress - exit) / (1f - exit))
            drawCoverAt(canvas, coming(shifted(1f - e)), m, paging)
        }
    }

    /**
     * How far through a track change we are, 0 to 1, or null when nothing is changing.
     *
     * One number for both styles even though they spend it differently — the record
     * crosses over the whole of it, the square splits it into a leaving half and an
     * arriving one.
     */
    private fun swapProgress(nowMs: Long): Float? {
        if (swapAt == 0L) return null
        val total = MediaPage.SWAP_EXIT_MS + MediaPage.SWAP_ENTER_MS
        val t = (nowMs - swapAt) / total
        if (t >= 1f) {
            swapAt = 0L
            swapFrom = null
            swapCover = null
            return null
        }
        return t.coerceIn(0f, 1f)
    }

    /** One cover, drawn at [disc]: a record, or the sleeve on its own. */
    private fun drawCoverAt(
        canvas: Canvas,
        disc: MediaLayout.Disc,
        sleeve: Media,
        paging: Float,
    ) {

        // The record takes the media colour like everything else on the row. It used to
        // have a colour of its own, which is a setting that existed because the record was
        // DRAWN — and a drawn record is a shape that has to be told what colour to be.
        val ink = colorFor("media:playback", config.mediaPlaybackTint)
        // Full strength throughout: the slide is what says it is leaving, and a record
        // that faded as it slid would read as two things happening to one object.
        fun shade(alpha: Int) = (ink and 0x00FFFFFF) or (alpha shl 24)

        // ---- the square cover, which is the same journey without the record ---
        //
        // No body, no grooves, no rim, no spin: it is the sleeve itself, travelling and
        // resizing between the row's corner and the middle of the media page. That IS the
        // difference between the two styles — one is an object pretending to be a record
        // and the other is a picture, and a picture that rotated would be a picture on a
        // turntable rather than a cover.
        if (config.mediaArt != MediaArt.VINYL) {
            val square = sleeveArt(sleeve) ?: return
            val face = android.graphics.RectF(
                disc.cx - disc.radius, disc.cy - disc.radius,
                disc.cx + disc.radius, disc.cy + disc.radius,
            )
            canvas.save()
            canvas.clipRect(face)
            artPaint.alpha = 255
            canvas.drawBitmap(
                square, null,
                ArtPlacement.destination(face, square.width, square.height, 0f, 0f, 1f),
                artPaint,
            )
            canvas.restore()
            // A hairline of the row's colour around it, because a photograph on black
            // with no edge has no size — the corners of a dark cover simply dissolve.
            vinylPaint.style = Paint.Style.STROKE
            vinylPaint.strokeWidth = SQUARE_EDGE
            vinylPaint.color = shade(VINYL_LABEL_ALPHA)
            canvas.drawRect(face, vinylPaint)
            return
        }

        // ---- the record itself, which is a photograph of one -----------------------
        //
        // It used to be constructed: a black circle, thirty-four concentric strokes for
        // the grooves, a rim and two sheen arcs. That drew a diagram of a record, and it
        // is the honest limit of the approach — the things that actually say "vinyl" are
        // the way light runs in bands across the grooves, the sheen falling off toward
        // the rim, the faint unevenness of a pressing. A stack of circles at graded
        // alphas can gesture at those; it cannot claim them.
        //
        // THE DISC IS NOT TURNED, which is the decision the sheen used to make on its own
        // and for the same reason. This image has a fixed highlight lying across it the
        // way a record under a lamp does, and spinning the disc would spin the lamp with
        // it. What turns is the label, which is where a record's rotation is legible
        // anyway — the grooves are a featureless black ring whichever way round they are.
        // THE SPINDLE IS A HOLE, and it has to be cut rather than painted.
        //
        // It used to be a dot filled with the panel's background colour, which is the same
        // thing as a hole for exactly as long as the panel's background IS that colour.
        // Put a photograph behind the readout and the illusion goes: the record gains a
        // small flat disc of the wrong colour in its middle, sitting on top of a picture
        // it is supposed to be showing through.
        //
        // So the disc is composed in a layer and the spindle is taken OUT of it, which
        // reveals whatever the panel had already drawn underneath — the ground, the
        // photograph, the readout, whatever it happens to be. A clip would have been
        // cheaper than a layer, but clip paths are not anti-aliased on a hardware canvas
        // and this hole is six pixels across; a jagged six-pixel circle is worse than the
        // wrong colour.
        spindleBounds.set(
            disc.cx - disc.radius, disc.cy - disc.radius,
            disc.cx + disc.radius, disc.cy + disc.radius,
        )
        val discLayer = canvas.saveLayer(spindleBounds, null)

        val record = recordArt
        if (record != null) {
            recordRect.set(
                disc.cx - disc.radius, disc.cy - disc.radius,
                disc.cx + disc.radius, disc.cy + disc.radius,
            )
            // SOLID ON THE MEDIA PAGE, SHEER ON THE READOUT, and travelling between the
            // two with the scroll.
            //
            // The two pages want opposite things from it. On the readout the record is
            // behind six bars and two rings, and a solid disc there is a hole punched in
            // the panel — the background has to carry through it or the readout looks
            // like it is sitting on a coaster. On the media page the record IS the page,
            // and a sheer one looks like a picture of a record rather than the thing.
            //
            // `paging` is already the scroll between them, 0 at the readout and 1 at the
            // media page, so the disc thickens as it arrives. Riding the existing value
            // rather than tweening a second one means it cannot disagree with the scroll.
            artPaint.alpha = (
                VINYL_BODY_ALPHA + (255 - VINYL_BODY_ALPHA) * paging.coerceIn(0f, 1f)
            ).toInt()
            // THE DISC ONLY, never the label. A record's grooves are featureless and its
            // artwork is not: a few degrees of shake reads as a running deck on the black,
            // and as a picture being jogged on the label. The two are drawn separately
            // here anyway, so the wobble simply stops at the edge of the disc.
            canvas.save()
            canvas.rotate(vinylWobble(sleeve), disc.cx, disc.cy)
            canvas.drawBitmap(record, null, recordRect, artPaint)
            canvas.restore()
            artPaint.alpha = 255
        } else {
            // The image ships with the build, so this is not a state that should arise —
            // but a media page with no record on it would look like the panel broke,
            // where a plain black disc just looks like a plain black disc.
            vinylPaint.style = Paint.Style.FILL
            vinylPaint.color = (0x000000 or (VINYL_BODY_ALPHA shl 24))
            canvas.drawCircle(disc.cx, disc.cy, disc.radius, vinylPaint)
        }

        // The label, which is where the cover finally goes and the only part that turns.
        val label = disc.radius * MediaLayout.VINYL_LABEL
        // The departing record shows the departing sleeve. There is one cover file and
        // the new track has already overwritten it, so what leaves is the bitmap the
        // panel had decoded before — see coverArt, which keeps the one it replaces.
        val cover = sleeveArt(sleeve)
        val face = android.graphics.RectF(
            disc.cx - label, disc.cy - label, disc.cx + label, disc.cy + label,
        )
        canvas.save()
        canvas.clipPath(
            android.graphics.Path().apply {
                addCircle(disc.cx, disc.cy, label, android.graphics.Path.Direction.CW)
            },
        )
        // Clip first, rotate second: the circle is inscribed in the square, so a square
        // bitmap turned about their shared centre covers it at every angle.
        canvas.rotate(vinylAngle(sleeve), disc.cx, disc.cy)
        if (cover != null) {
            artPaint.alpha = 255
            canvas.drawBitmap(
                cover, null,
                ArtPlacement.destination(face, cover.width, cover.height, 0f, 0f, 1f),
                artPaint,
            )
            artPaint.alpha = 255
        } else {
            // No cover is not no label. A record without one has a blank label, not a
            // hole in the middle of the disc.
            vinylPaint.style = Paint.Style.FILL
            vinylPaint.color = shade(VINYL_LABEL_ALPHA)
            canvas.drawCircle(disc.cx, disc.cy, label, vinylPaint)
        }
        canvas.restore()

        // NO EDGE ROUND THE LABEL: a hairline in the playback colour round the cover read as
        // a stroke on the picture, not as part of the record. The spindle is punched through.
        // Cut, not painted. Anti-aliased, which is the whole reason this is a layer.
        vinylPaint.style = Paint.Style.FILL
        vinylPaint.xfermode = clearMode
        canvas.drawCircle(
            disc.cx, disc.cy, disc.radius * MediaLayout.VINYL_SPINDLE, vinylPaint)
        vinylPaint.xfermode = null
        canvas.restoreToCount(discLayer)
    }

    /** The record's body, grooves and label. Anti-aliased — it is the one thing on this
     *  panel that is genuinely round rather than pixel art. */
    private val vinylPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The record's extent, for the layer the spindle is cut out of. */
    private val spindleBounds = android.graphics.RectF()

    /**
     * Kept rather than made, like everything else that wraps a native object here.
     *
     * A PorterDuffXfermode is a small Java object in front of a native one, allocated on
     * the draw path — the exact shape that filled the native heap when the pane lenses
     * were built per frame.
     */
    private val clearMode =
        android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)

    /**
     * The page above the readout: what has come in, and what time it is.
     *
     * Takes no progress value, and that absence is the design: nothing here responds to
     * HOW FAR the scroll has come, because nothing here fades or grows. The page is drawn
     * as it will look and the scroll simply moves it — see the translate at the call site.
     */
    private fun drawNoticePage(canvas: Canvas) {
        val ink = colorFor("clock:info", config.infoClockTint).let { own ->
            val t = awayIn()
            if (t <= 0.001f) own
            else blended(own or (0xFF shl 24), awayInkAt(Panel.WIDTH - 260f, Panel.WIDTH - LIVE_PAD - 14f, LIVE_TOP + LIVE_ICON / 2f), t * t * (3f - 2f * t))
        }
        val (contentLeft, topEdge, bottomEdge) = resolvedAodEdges()
        aodContentLeft = contentLeft
        val cx = MediaPage.centreX(Panel.WIDTH.toFloat(), contentLeft)
        // NO FADE ON ANYTHING HERE. The page arrives by sliding down from above it — see
        // the translate at the call site — and something that is both moving into place
        // AND becoming visible reads as two effects where the gesture only asked for one.
        // A sheet of paper slid over another does not also become transparent.

        // ---- the clock, one wheel per digit -----------------------------------------
        //
        // EACH FIGURE ON ITS OWN WHEEL, which is the whole look of it: the seconds roll
        // every second, the tens of seconds every ten, and the hour sits still all hour.
        // A single wheel carrying the whole string would turn all six figures over
        // whenever any one of them changed, which reads as the time being replaced rather
        // than running.
        //
        // Monospaced by construction rather than by font: every slot is measured at the
        // width of a zero and the digit is centred in it, so a 1 does not pull the rest
        // of the clock left as it rolls past.
        val now = java.util.Calendar.getInstance()
        // The face: 0 the rolling figures, 1 the glass pills, eased between as always-on's fades are.
        // The change of face: [faceT] runs straight across it for the morph (ClockGoo); [analog],
        // eased in and out, carries what only moves — the date, the battery, the weather.
        // Always-on may have a face of its own (PanelConfig.aodClockFace): going in and out of it,
        // the faces change with the same morph, as the page dims and brightens.
        // ON THE LIVE ACTIVITIES' PANEL THE CLOCK IS THE DIGITAL ONE, on one line, with no seconds
        // (the owner, 2026-11-11) — and it is this clock, not another: it changes face with the
        // goo as it does between always-on and the page, and is drawn over there (drawLiveClock).
        //
        // BY WHAT IS MEANT, NOT BY HOW FAR IN THE PANEL SHOWS. [liveIntent]: the panel has been
        // brought in, whether or not it shows this moment (in always-on it is put aside, and
        // eased back on waking). Going by how far in it showed, the first frames of a wake were
        // "not in": the clock set off for the analog face and its seconds, then turned round.
        // MAGIC SNAP'S IS THE SAME CLOCK, changed the same way (the owner, 2026-11-19): the hands
        // melt into the figures as its panel comes down, under the finger too.
        val snapAt = snap.position(frameNowMs)
        val liveIntent = ((liveSwitched && side.position(frameNowMs) > 0.001f) || snapAt > 0.001f)
        val inAod = aod && !aodPeek
        if (!renderingStaticClockPreview && !previewForceClock && !liveIntent && config.activeMainScreen != PanelConfig.MAIN_SCREEN_CLOCK) {
            if (aod) armMinuteTick()
            // Smoothly ease burn-in drift back to flush across AOD wake transitions instead of snapping on frame 0.
            val fade = backdropFade(frameNowMs)
            canvas.save()
            val undoDrift = 1f - fade
            canvas.translate(-lastDriftDx * undoDrift, -lastDriftDy * undoDrift)
            drawMainScreenContent(
                canvas,
                config.activeMainScreen,
                fadeToBlack = fade,
                recordTouchBounds = noticing >= 0.5f && widgetsMainTextKeepNow > 0.5f,
                hitOffsetX = lastDriftDx * fade,
                hitOffsetY = (lastDriftDy - noticeLift) - lastDriftDy * undoDrift,
                drawBackground = widgetsBlurNow <= 0.001f,
                contentAlpha = widgetsMainTextKeepNow,
            )
            canvas.restore()
            return
        }
        animating = true
        val liveWant = liveIntent && !inAod
        val restingFaceRaw = config.clockFace
        val normRestingFace = restingFaceRaw.takeIf { it in PanelConfig.CLOCK_FACES } ?: PanelConfig.FACE_DIGITAL
        val wantFace = if (liveWant) PanelConfig.FACE_DIGITAL else normRestingFace
        // UNDER THE FINGER, NOT AFTER IT (the owner, 2026-11-11): while the panel is dragged, or
        // settling from a drag, the clock's change is as far along as the panel is — the face,
        // the line it stands on, the seconds — and no longer waits for the finger to lift.
        val scrub = if (liveOn() && (side.dragging || side.settling)) 1f - side.position(frameNowMs)
            else if (snapOn() && snap.sliding) 1f - snapAt else null
        if (liveIntent && noticeDrawnMs != framePrevMs && noticeDrawnMs != frameNowMs) {
            clockMorphFrom = wantFace
            clockMorphTo = wantFace
            clockMorphReady = true
            snapEase("clock:morph", 1f); snapEase("clock:vertical", 0f)
            snapEase("clock:seconds", 0f); snapEase("clock:pill-seconds", 0f); snapEase("clock:custom-seconds", 0f)
        }
        noticeDrawnMs = frameNowMs
        val morphT: Float
        if (scrub != null && normRestingFace != PanelConfig.FACE_DIGITAL) {
            clockMorphFrom = normRestingFace
            clockMorphTo = PanelConfig.FACE_DIGITAL
            clockMorphReady = true
            morphT = (1f - scrub).coerceIn(0f, 1f)
            legs["clock:morph"] = Leg(morphT, morphT, frameNowMs)
        } else {
            if (!clockMorphReady) {
                clockMorphFrom = wantFace
                clockMorphTo = wantFace
                clockMorphReady = true
                snapEase("clock:morph", 1f)
            } else if (wantFace != clockMorphTo) {
                val curT = legs["clock:morph"]?.let { l ->
                    val lt = ((frameNowMs - l.startMs).toFloat() / FACE_MORPH_MS).coerceIn(0f, 1f)
                    l.from + (l.to - l.from) * lt
                } ?: 1f
                if (wantFace == clockMorphFrom && curT > 0.001f && curT < 0.999f) {
                    val prevFrom = clockMorphFrom
                    clockMorphFrom = clockMorphTo
                    clockMorphTo = prevFrom
                    legs["clock:morph"] = Leg(1f - curT, 1f, frameNowMs)
                } else {
                    val anchor = if (curT < 0.5f) clockMorphFrom else clockMorphTo
                    clockMorphFrom = anchor
                    clockMorphTo = wantFace
                    legs["clock:morph"] = Leg(0f, 1f, frameNowMs)
                }
            }
            morphT = ease("clock:morph", 1f, FACE_MORPH_MS, linear = true)
        }
        val morphSettled = clockMorphFrom == clockMorphTo || morphT >= 0.999f
        val isMorphing = clockMorphFrom != clockMorphTo && morphT > 0.001f && morphT < 0.999f
        val fromShare = if (clockMorphFrom == clockMorphTo) 0f else ClockGoo.digitalShown(morphT)
        val toShare = if (clockMorphFrom == clockMorphTo) 1f else ClockGoo.analogShown(morphT)
        val weightFrom = if (clockMorphFrom == clockMorphTo) 0f else Tween.easeInOut(1f - morphT)
        val weightTo = if (clockMorphFrom == clockMorphTo) 1f else Tween.easeInOut(morphT)
        val faceT = 0f
        analogShown = false
        faceAmount = faceT
        faceMorphing = isMorphing
        val analog = faceT
        customBandFromWeight = if (hyperOsClockFaces.isCustomFace(clockMorphFrom)) weightFrom else 0f
        customBandToWeight = if (hyperOsClockFaces.isCustomFace(clockMorphTo)) weightTo else 0f
        customClockAmount = (customBandFromWeight + customBandToWeight).coerceIn(0f, 1f)
        val customHeroAmount = customClockAmount
        val wantCustomFace = wantFace.takeIf { hyperOsClockFaces.isCustomFace(it) }
        val wantAnalog = false
        val dial = pillDial(cx, contentLeft)
        clockOverride()?.let { (h, m, s) ->
            now.set(java.util.Calendar.HOUR_OF_DAY, h); now.set(java.util.Calendar.MINUTE, m)
            now.set(java.util.Calendar.SECOND, s); now.set(java.util.Calendar.MILLISECOND, 0)
        }
        // Twelve hours with AM/PM, or twenty-four (PanelConfig.clock12h): ClockFigures.
        val clockFigures = ClockFigures.of(
            now.get(java.util.Calendar.HOUR_OF_DAY),
            now.get(java.util.Calendar.MINUTE),
            now.get(java.util.Calendar.SECOND),
            twelve = config.twelveHour(isPhone24h()),
        )
        val figures = clockFigures.figures
        // Smooth ease for 12h <-> 24h leading digit slot & AM/PM pill (zero overshoot jump).
        val leadT = ease("clock:lead", if (figures[0] == ClockFigures.BLANK) 0f else 1f, LEAD_SLOT_MS, linear = true)
            .let(Tween::easeInOut)
        val markScale = Tween.easeInOut(
            ease("clock:marker", if (clockFigures.marker != null) 1f else 0f, MARKER_ANIM_MS, linear = true),
        )
        val marker = (clockFigures.marker ?: if (now.get(java.util.Calendar.HOUR_OF_DAY) < 12) "AM" else "PM")
            .takeIf { markScale > 0.01f }
        extras = extrasBody
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(CLOCK_SIZE)
        val slot = extras.measureText("0")
        val colon = extras.measureText(":")
        val secondsOn = scrubbed("clock:seconds", if (config.clockSeconds && !liveIntent && !config.analogClock) 1f else 0f, PILL_SPLIT_MS, scrub?.let { it * if (config.clockSeconds && !config.analogClock) 1f else 0f })
        val secondsAlpha = (1f - backdropFade(frameNowMs)) * secondsOn
        val secondsScale = Tween.easeInOut(secondsAlpha)
        var span = 0f
        for (c in figures) span += when (c) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot }
        aodClockCx = cx
        // the full width, before the seconds shrink — the band must not breathe — but
        // without the seconds when they are switched off and never coming back
        aodClockSpan = if (config.clockSeconds) span else span - (colon + 2f * slot)
        span -= (colon + 2f * slot) * (1f - secondsScale)
        // STOOD ON END (PanelConfig.clockVertical, ClockStack): silky S-curve slide horizontal <-> vertical.
        val hasDigitalInMorph = clockMorphFrom == PanelConfig.FACE_DIGITAL || clockMorphTo == PanelConfig.FACE_DIGITAL
        val wantVerticalDigital = config.clockVertical && !liveWant && hasDigitalInMorph && (wantFace == PanelConfig.FACE_DIGITAL || verticalAmount > 0.5f)
        val verticalT = scrubbed("clock:vertical", if (config.clockVertical && !liveWant && wantFace == PanelConfig.FACE_DIGITAL) 1f else 0f, VERTICAL_MS, scrub?.let { it * if (config.clockVertical && wantFace == PanelConfig.FACE_DIGITAL) 1f else 0f })
        val vertical = if (scrub != null) verticalT else Tween.easeInOut(verticalT)
        verticalShown = verticalT >= 0.5f
        verticalAmount = verticalT.coerceIn(0f, 1f)
        verticalMoving = verticalT > 0.001f && verticalT < 0.999f
        colonShrink = vertical.coerceIn(0f, 1f)
        val stackTop = ANALOG_ROW_BASELINE + ROW_CARD_PAD_Y + DIAL_GAP
        val stackBottom = markRegion().top - DIAL_CLEARANCE
        val customArea = RectF(
            contentLeft + CLOCK_FIT_MARGIN,
            stackTop,
            Panel.WIDTH - CLOCK_FIT_MARGIN,
            stackBottom,
        )
        if (hyperOsClockFaces.isCustomFace(clockMorphFrom)) {
            hyperOsClockFaces.aodBand(clockMorphFrom, cx, customArea, customClockBandFromBox)
        } else {
            customClockBandFromBox.setEmpty()
        }
        if (hyperOsClockFaces.isCustomFace(clockMorphTo)) {
            hyperOsClockFaces.aodBand(clockMorphTo, cx, customArea, customClockBandToBox)
        } else {
            customClockBandToBox.setEmpty()
        }
        val markW = marker?.let { markerWidth(it) } ?: 0f
        val markRoom = if (marker != null) (AMPM_GAP + markW) * markScale else 0f
        val markRow = if (marker != null) markScale else 0f
        val stackHalf = maxOf(slot, markW / 2f)
        val stackMinX = contentLeft + CLOCK_FIT_MARGIN + stackHalf
        val stackMaxX = Panel.WIDTH - CLOCK_FIT_MARGIN - stackHalf
        val stackCx = if (stackMaxX >= stackMinX) {
            stackMinX + (stackMaxX - stackMinX) * config.verticalClockX.coerceIn(0f, 1f)
        } else cx
        val leadCompX = if (figures[0] == ClockFigures.BLANK) {
            slot * 0.5f * leadT * (1f - colonShrink)
        } else {
            -slot * 0.5f * (1f - leadT) * (1f - colonShrink)
        }
        val timeCx = cx - markRoom / 2f * (1f - vertical) + leadCompX
        if (marker != null) aodClockSpan += markRoom
        ClockStack.shifts(figures, timeCx, span, slot, colon, secondsScale, CLOCK_BASELINE, CLOCK_SIZE, stackTop, stackBottom, vertical, figureShift, marker = markRow, stackCx = stackCx)
        val markLineX = timeCx + span / 2f + AMPM_GAP * markScale
        val markX = markLineX + ((stackCx - markW / 2f) - markLineX) * vertical
        val markBase = CLOCK_BASELINE + (ClockStack.markerBaseline(CLOCK_SIZE, stackTop, stackBottom, secondsScale, markRow) - CLOCK_BASELINE) * vertical
        // FITTED TO THE WIDTH: the time and a full-size AM/PM ran past the screen's rounded edge
        // and up to the lenses (2026-11-09). Wider than the room beside the lenses, the line is
        // drawn smaller about its middle, and as the seconds or AM/PM come and go it grows back.
        // On end it is narrow, and stands at its size.
        val clockFit = run {
            val half = minOf(cx - (contentLeft + CLOCK_FIT_MARGIN), (Panel.WIDTH - CLOCK_FIT_MARGIN) - cx)
            val wide = span + markRoom
            val fit = if (wide > 0f) minOf(1f, half * 2f / wide) else 1f
            fit + (1f - fit) * vertical
        }
        aodClockSpan *= clockFit
        run {
            // Always-on's band round the stack, as it stands on end.
            val rowH = CLOCK_SIZE * ClockStack.ROW
            val rows = 2f + secondsScale.coerceIn(0f, 1f) + markRow
            val middle = (stackTop + stackBottom) / 2f
            // With room over and under for the figures' halo (the lamp's, sdfHalo): the band stopped
            // at the rows, and always-on's veil cut the top row's light off flat (the owner,
            // 2026-11-10).
            val glow = CLOCK_SIZE * AOD_BAND_GLOW
            verticalBox.set(stackCx - stackHalf - AOD_BAND_AIR, middle - rows / 2f * rowH - glow, stackCx + stackHalf + AOD_BAND_AIR, middle + rows / 2f * rowH + glow)
        }
        val clockBase = CLOCK_BASELINE
        var x = timeCx - span / 2f
        if (aod) armMinuteTick()

        // The battery level above the clock, and the charging glyph beside it while a
        // charger is in: by the page's Battery switch, and always-on's — cross-fading as
        // the date's do. Until the page's is set, it shows only with no readout, whose
        // corner row would have carried it (PanelConfig.infoBatteryOn).
        val noReadout = readoutGone
        val batteryOn = ease("toggle:battery", if (config.infoBatteryOn(noReadout)) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
            .let(Tween::hyperOsEaseOut)
        val batteryKeep = batteryOn * widgetsMainTextKeepNow

        extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
        val clockOn = ease("toggle:clock", if (config.infoClockOn) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
            .let(Tween::hyperOsEaseOut)
        val clockKeep = clockOn * widgetsMainTextKeepNow
        val clockDpScale = PanelConfig.PANEL_DP
        clockUserScale = ease("clock:user-scale", config.clockScale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX), 150f, linear = true)
        clockUserDx = ease("clock:user-ox", config.clockOffsetX.coerceIn(PanelConfig.CLOCK_OFFSET_X_MIN, PanelConfig.CLOCK_OFFSET_X_MAX) * clockDpScale, 150f, linear = true)
        clockUserDy = ease("clock:user-oy", config.clockOffsetY.coerceIn(PanelConfig.CLOCK_OFFSET_Y_MIN, PanelConfig.CLOCK_OFFSET_Y_MAX) * clockDpScale, 150f, linear = true)
        clockUserRotDeg = ease("clock:user-rot", config.clockRotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX), 150f, linear = true)
        // Each face's own glass, handing over to the goo between them (ClockGoo).
        val digitalShare = (if (clockMorphFrom == PanelConfig.FACE_DIGITAL) fromShare else 0f) +
            (if (clockMorphTo == PanelConfig.FACE_DIGITAL) toShare else 0f)
        val analogShare = 0f
        val digitsKeep = clockKeep * digitalShare.coerceIn(0f, 1f)
        val pillsKeep = clockKeep * analogShare.coerceIn(0f, 1f)
        // The lamp's clock, for whichever face is up: running while the page is awake, slowing
        // to a stop as always-on comes in — the glow is locked there, and no frames are asked
        // for it.
        val clockGlass = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.CLOCK, config.glassOnClock)
        if (clockKeep > 0.004f && clockGlass) {
            val awake = 1f - aodFade(frameNowMs)
            if (lampAt != 0L) lampSeconds = (lampSeconds + (frameNowMs - lampAt).coerceIn(0L, 100L) / 1000f * awake) % LAMP_LOOP_S
            lampAt = frameNowMs
            if (awake > 0.004f) animating = true
        }
        // Where it stands on the page as one line, for its crossing (drawLiveClock).
        liveClockCx = cx
        liveClockW = (span + markRoom) * clockFit
        val liveE = awayIn().let { it * it * (3f - 2f * it) }
        val clockTint = config.glassTintFor(com.newrearui.launcher.data.GlassElementKey.CLOCK).let { it + (1f - it) * liveE }
        val safeTopEdge = maxOf(16f, topEdge)
        val safeBottomEdge = (Panel.HEIGHT - bottomEdge).coerceAtLeast(safeTopEdge + 120f)
        val tallT = maxOf(analog, vertical, customHeroAmount).coerceIn(0f, 1f)
        val cornerWeight = (
            (if (clockMorphFrom == PanelConfig.FACE_CORNER) weightFrom else 0f) +
                (if (clockMorphTo == PanelConfig.FACE_CORNER) weightTo else 0f)
            ).coerceIn(0f, 1f)
        val basePivotX = cx + (stackCx - cx) * vertical
        val cornerPivotX = (customArea.left + 110f).coerceAtLeast(cx - 260f)
        clockUserPivotX = basePivotX + (cornerPivotX - basePivotX) * cornerWeight
        val smallPivotY = CLOCK_BASELINE - typed(CLOCK_SIZE) * 0.42f
        val tallPivotY = (stackTop + stackBottom) * 0.5f
        val cornerSz = minOf(84f, customArea.height().coerceAtLeast(120f) * 0.28f).coerceAtLeast(36f)
        val cornerPivotY = customArea.top + cornerSz * 1.55f
        val basePivotY = smallPivotY + (tallPivotY - smallPivotY) * tallT
        clockUserPivotY = basePivotY + (cornerPivotY - basePivotY) * cornerWeight
        val smallTop = (clockBatteryBaseline() - DATE_SIZE).coerceAtLeast(120f)
        val tallTop = ANALOG_ROW_BASELINE - DATE_SIZE - 4f
        val smallBottom = DATE_BASELINE + 14f
        val tallBottom = markRegion().top - DIAL_CLEARANCE
        val natTop = smallTop + (tallTop - smallTop) * tallT
        val natBottom = smallBottom + (tallBottom - smallBottom) * tallT
        val natH = (natBottom - natTop).coerceAtLeast(80f)
        val availH = (safeBottomEdge - safeTopEdge).coerceAtLeast(80f)
        val squashScale = minOf(1f, availH / natH)
        val scaledH = natH * squashScale
        val targetTopEdge = natTop.coerceIn(safeTopEdge, (safeBottomEdge - scaledH).coerceAtLeast(safeTopEdge))
        val squashDy = targetTopEdge - natTop
        aodSquashPivotY = natTop
        aodSquashScale = squashScale
        aodSquashDy = squashDy

        val squashSaved = if (squashDy != 0f || squashScale < 0.999f) {
            canvas.save().also {
                canvas.translate(0f, squashDy)
                canvas.scale(squashScale, squashScale, cx, natTop)
            }
        } else -1
        try {
            val pillSeconds = scrubbed("clock:pill-seconds", if (config.clockSeconds && !liveIntent) 1f else 0f, PILL_SPLIT_MS, scrub?.let { it * if (config.clockSeconds) 1f else 0f }) *
                (1f - backdropFade(frameNowMs))
            val angles = PillClock.angles(
                now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE),
                now.get(java.util.Calendar.SECOND), now.get(java.util.Calendar.MILLISECOND),
            )
            val customSeconds = (1f - backdropFade(frameNowMs)) * scrubbed(
                "clock:custom-seconds",
                if (config.clockSeconds && !liveIntent) 1f else 0f,
                PILL_SPLIT_MS,
                scrub?.let { it * if (config.clockSeconds) 1f else 0f },
            )
            val faceTp = extrasBody.typeface
            val aodFadeNow = aodFade(frameNowMs)

            val glassClock = digitsKeep > 0.004f && clockGlass &&
                deferClock(canvas) { c ->
                    val layer = if (digitsKeep < 0.996f) c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * digitsKeep).toInt()) else -1
                    val userSaved = saveAndApplyClockUserTransform(c, clockUserPivotX, clockUserPivotY)
                    val fitted = fitClock(c, cx, clockFit)
                    withGlassOverride(com.newrearui.launcher.data.GlassElementKey.CLOCK) {
                        sdfTintAmount = CLOCK_SDF_TINT * clockTint
                        drawGlassClock(c, figures, timeCx, span, slot, colon, ink, secondsScale)
                        marker?.let { drawClockMarker(c, it, markX, markBase, ink, markW, markScale) }
                        sdfTintAmount = Glass.SDF_TINT
                    }
                    c.restoreToCount(fitted)
                    if (userSaved >= 0) c.restoreToCount(userSaved)
                    if (layer >= 0) c.restoreToCount(layer)
                }
            if (!glassClock && digitsKeep > 0.004f) {
                val x0 = x
                val plain: (Canvas) -> Unit = { c ->
                    extras = extrasBody
                    extras.textAlign = Paint.Align.LEFT
                    extras.textSize = typed(CLOCK_SIZE)
                    extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
                    var px = x0
                    val layer = if (digitsKeep < 0.996f) c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * digitsKeep).toInt()) else -1
                    val userSaved = saveAndApplyClockUserTransform(c, clockUserPivotX, clockUserPivotY)
                    val fitted = fitClock(c, cx, clockFit)
                    for ((i, ch) in figures.withIndex()) {
                        val full = when (ch) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot }
                        val w = if (i >= 5) full * secondsScale else full
                        if (i >= 5 && secondsScale <= 0.01f) break
                        if (ch == ClockFigures.BLANK) { px += w; continue }
                        val placed = figureAt(c, i, ch, px, w)
                        if (i >= 5) {
                            c.save()
                            c.scale(secondsScale, secondsScale, px + w / 2f, clockBase - CLOCK_SIZE * 0.35f)
                            c.translate(-(full - w) / 2f, 0f)
                        }
                        if (ch == ':') {
                            c.drawText(":", px, clockBase, extras)
                        } else {
                            val cSz = typed(CLOCK_SIZE)
                            rolling(
                                c, "clock:$i", ch.toString(),
                                px + (w - extras.measureText(ch.toString())) / 2f, clockBase,
                                android.graphics.RectF(
                                    px, clockBase - cSz, px + w, clockBase + cSz * 0.35f,
                                ),
                                animate = !aod || locked,
                            )
                        }
                        if (i >= 5) c.restore()
                        c.restoreToCount(placed)
                        px += w
                    }
                    marker?.let { drawClockMarker(c, it, markX, markBase, ink, markW, markScale) }
                    c.restoreToCount(fitted)
                    if (userSaved >= 0) c.restoreToCount(userSaved)
                    if (layer >= 0) c.restoreToCount(layer)
                }
                if (!deferClock(canvas, plain)) plain(canvas)
            }

            if (pillsKeep > 0.004f) {
                val lampSeconds = lampSeconds
                val pills: (Canvas) -> Unit = { c ->
                    noteDialStart(c, dial)
                    var lit: android.graphics.RenderNode? = null
                    val userSaved = saveAndApplyClockUserTransform(c, clockUserPivotX, clockUserPivotY)
                    withGlassOverride(com.newrearui.launcher.data.GlassElementKey.CLOCK) {
                        val gs = currentGlassStyle()
                        val customTint = gs != null && (gs.color and 0x00FFFFFF) != 0x00FFFFFF
                        val pillInk = if (customTint) colorFor(glassColorKey("glass:tint"), gs!!.color) else ink
                        pillClock.draw(
                            c, dial, angles, pillInk, pillSeconds, pillsKeep, glass = clockGlass, tintStrength = clockTint,
                            time = lampSeconds,
                            light = { hand -> lit = litGround(c, lit ?: clockGround(), hand) },
                        ) { cc, r, radius, tint, turn, outline, overLamp ->
                            drawGlassPane(
                                cc, r, radius, tint, shape = outline,
                                source = (if (overLamp) lit else null) ?: clockGround(),
                                held = true, aberration = if (overLamp) 0f else Glass.BUTTON_ABERRATION, styled = customTint, lightTurn = turn,
                            )
                        }
                    }
                    if (userSaved >= 0) c.restoreToCount(userSaved)
                }
                if (!deferClock(canvas, pills)) pills(canvas)
            }

            // Custom HyperOS endpoints (`fromShare` and/or `toShare` when active).
            fun drawCustomEndpoint(faceId: String, endpointKeep: Float) {
                if (endpointKeep <= 0.004f) return
                val renderCustom: (Canvas) -> Unit = { c ->
                    val layer = if (endpointKeep < 0.996f) c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * endpointKeep).toInt().coerceIn(0, 255)) else -1
                    val userSaved = saveAndApplyClockUserTransform(c, clockUserPivotX, clockUserPivotY)
                    withGlassOverride(com.newrearui.launcher.data.GlassElementKey.CLOCK) {
                        sdfTintAmount = CLOCK_SDF_TINT * clockTint
                        hyperOsClockFaces.draw(
                            canvas = c,
                            faceId = faceId,
                            now = now,
                            area = customArea,
                            cx = cx,
                            ink = ink,
                            config = config,
                            typeface = faceTp,
                            twelveHour = config.twelveHour(isPhone24h()),
                            secondsAlpha = customSeconds,
                            aodBlend = aodFadeNow,
                            alpha = 1f,
                            glassClock = clockGlass,
                            drawSdf = { dc, txt, p, rightAt, midY ->
                                clockGlass && drawSdfText(dc, txt, p, rightAt, midY)
                            },
                            drawSdfPath = { dc, key, path, w, h, p ->
                                clockGlass && drawSdfPath(dc, key, path, w, h, p)
                            },
                            drawDualGlass = { dc, chars, xOffsets, paths, w, h, inkCol, overlapOpq ->
                                clockGlass && drawDualGlassPaths(dc, chars, xOffsets, paths, w, h, inkCol, overlapOpq)
                            },
                            drawGlassPill = { dc, rect, rad, tintCol ->
                                clockGlass && drawGlassPane(
                                    dc, rect, rad,
                                    tint = tintCol,
                                    source = clockGround(),
                                    held = true,
                                    aberration = Glass.BUTTON_ABERRATION,
                                    styled = currentGlassStyle() != null,
                                )
                            },
                        )
                        sdfTintAmount = Glass.SDF_TINT
                    }
                    if (userSaved >= 0) c.restoreToCount(userSaved)
                    if (layer >= 0) c.restoreToCount(layer)
                }
                if (!deferClock(canvas, renderCustom)) renderCustom(canvas)
            }
            if (hyperOsClockFaces.isCustomFace(clockMorphFrom)) {
                drawCustomEndpoint(clockMorphFrom, clockKeep * fromShare)
            }
            if (hyperOsClockFaces.isCustomFace(clockMorphTo)) {
                drawCustomEndpoint(clockMorphTo, clockKeep * toShare)
            }

            // Universal liquid/glass ClockGoo morph between ANY two faces across all scenarios.
            if (clockKeep > 0.004f && isMorphing) {
                fun drawSilhouetteFor(gc: Canvas, p: Paint, faceId: String) {
                    val userSaved = saveAndApplyClockUserTransform(gc, clockUserPivotX, clockUserPivotY)
                    when {
                        hyperOsClockFaces.isCustomFace(faceId) -> {
                            hyperOsClockFaces.draw(
                                canvas = gc,
                                faceId = faceId,
                                now = now,
                                area = customArea,
                                cx = cx,
                                ink = p.color,
                                config = config,
                                typeface = faceTp,
                                twelveHour = config.twelveHour(isPhone24h()),
                                secondsAlpha = customSeconds,
                                aodBlend = aodFadeNow,
                                alpha = 1f,
                                glassClock = false,
                                drawSdf = { _, _, _, _, _ -> false },
                                drawGlassPill = { _, _, _, _ -> false },
                                silhouette = true,
                            )
                        }
                        else -> {
                            val fitted = fitClock(gc, cx, clockFit)
                            drawFiguresFlat(gc, p, figures, timeCx, span, slot, colon, secondsScale)
                            marker?.let { drawMarkerFlat(gc, p, it, markX, markBase, markW, markScale) }
                            gc.restoreToCount(fitted)
                        }
                    }
                    if (userSaved >= 0) gc.restoreToCount(userSaved)
                }
                val goo: (Canvas) -> Unit = { c ->
                    val layer = if (clockKeep < 0.996f) c.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * clockKeep).toInt()) else -1
                    val gooOpq = (config.glassStyleFor(com.newrearui.launcher.data.GlassElementKey.CLOCK) ?: com.newrearui.launcher.data.GlassStyle.DEFAULT).opaqueness.coerceIn(0f, 1f)
                    val gooTint = (PillClockPainter.TINT_MAX * clockTint).let { it + (1f - it) * gooOpq * 0.65f }
                    clockGoo.draw(
                        c, morphT, Panel.WIDTH, Panel.HEIGHT, ink,
                        ground = clockGround().takeIf { clockGlass },
                        tint = gooTint,
                        digital = { gc, p -> drawSilhouetteFor(gc, p, clockMorphFrom) },
                        analog = { gc, p -> drawSilhouetteFor(gc, p, clockMorphTo) },
                    )
                    if (layer >= 0) c.restoreToCount(layer)
                }
                if (!deferClock(canvas, goo)) goo(canvas)
            }

            // ---- the date, spelled out ---------------------------------------------------
            //
            // Longhand, unlike the corner block's WED 00. That one is a glance at a panel
            // already full of readings and has to be small; this page has room and nothing
            // competing, so it can say the whole thing.
            val aodNow = aodFade(frameNowMs)
            val dateOn = ease("toggle:date", if (config.infoDateOn) 1f else 0f, HYPER_TOGGLE_MS, linear = true)
                .let(Tween::hyperOsEaseOut)
            val builtInDateFace = clockMorphFrom == PanelConfig.FACE_SPLIT || clockMorphFrom == PanelConfig.FACE_CORNER
            val builtInDateTo = clockMorphTo == PanelConfig.FACE_SPLIT || clockMorphTo == PanelConfig.FACE_CORNER
            val builtInDateWeight = (
                (if (builtInDateFace) weightFrom else 0f) +
                    (if (builtInDateTo) weightTo else 0f)
                ).coerceIn(0f, 1f)
            val dateAll = dateOn * (1f - builtInDateWeight) * widgetsMainTextKeepNow
            // The analog face has its own column for them, right of the dial; these are the digital face's.
            // Aside — over and under — for the dial and for the clock on end alike.
            drawClockLines(canvas, cx, contentLeft, now, maxOf(analog, vertical, customHeroAmount), batteryKeep, dateAll, aodNow)
        } finally {
            if (squashSaved >= 0) canvas.restoreToCount(squashSaved)
        }
        extras = extrasBody
        extras.textSize = typed(18f)
    }

    /** Open, or settling there; the drag's travel while a finger has it. See ControlCenter. */
    private var ccOpen = false
    private var ccDy = 0f
    private var ccFrom = 0f
    private var ccTo = 0f
    private var ccAt = 0L
    /** Whether this gesture belongs to the control centre, and whether it began on the cell. */
    private var ccGesture = false
    private var ccStartedOpen = false
    private var ccOnCell = false
    // The same live scene feeds the full-screen blur and every glass tile. Composite
    // it once so those consumers reuse its pixels instead of rerunning the wallpaper.
    private val ccNode = android.graphics.RenderNode("control-centre").apply {
        setUseCompositingLayer(true, null)
    }
    private val ccBlurNode = android.graphics.RenderNode("control-centre-blur")
    private val ccSoftBlurNode = android.graphics.RenderNode("control-centre-soft-blur")
    private val ccBackdropNode = android.graphics.RenderNode("control-centre-backdrop")
    private var ccBlurCachedKey = -1
    private var ccBlurCachedEffect: android.graphics.RenderEffect? = null
    private var ccSoftBlurCachedKey = -1
    private var ccSoftBlurCachedEffect: android.graphics.RenderEffect? = null
    private val ccDim = Paint()

    /** The brightness cell: its liquid, its level (0 to 1, -1 until read), whether it can be set. */
    private val brightCell = LiquidCellPainter.Cell()
    private var brightLevel = -1f
    private var brightUnavailable = false
    private var brightFrom = 0f
    private var brightChangedAt = 0L
    private var brightSentAt = 0L
    private var brightGrowFrom = 0f
    private var brightGrowTo = 0f
    private var brightGrowAt = 0L

    /** Told when the control centre starts to come down: the brightness is read then. */
    var onControlCenterOpening: (() -> Unit)? = null
    var onControlCenterSwitchToNotices: ((Float) -> Unit)? = null
    private var ccSideAt = 0L
    private var ccSideDir = 0f
    private var ccSideIn = false

    /** Told the brightness to set, 1 to 255, as the cell is dragged and when it is let go. */
    var onBrightness: ((Int) -> Unit)? = null

    /** Whether HyperOS sets the brightness itself from the rear light sensor. */
    private var brightAuto = false
        set(value) {
            if (field == value) return
            autoFrom = autoShownNow(); field = value; autoAt = SystemClock.uptimeMillis()
        }
    private var autoFrom = 0f
    private var autoAt = 0L
    private var autoStrobeAt = 0L

    /** The button's colour, 0 off to 1 on, easing between the two over a quarter second. */
    private fun autoShownNow(): Float {
        val to = if (brightAuto) 1f else 0f
        if (autoAt == 0L) return to
        val t = ((SystemClock.uptimeMillis() - autoAt) / AUTO_FADE_MS).coerceIn(0f, 1f)
        if (t < 1f) animating = true
        return autoFrom + (to - autoFrom) * Tween.easeInOut(t)
    }

    /**
     * The level the cell shows: the finger's while it drags; otherwise easing to the last
     * one read, so a new reading — automatic switched on, picking its own — is a pour, not a jump.
     */
    private var shownFrom = -1f
    private var shownAt = 0L
    private fun brightShown(): Float {
        val to = brightLevel.coerceAtLeast(ControlCenter.MIN_LEVEL)
        if (drag == Drag.BRIGHT || shownFrom < 0f) { shownFrom = to; shownAt = 0L; return to }
        if (shownAt == 0L) return to
        val t = ((frameNowMs - shownAt) / BRIGHT_POUR_MS).coerceIn(0f, 1f)
        if (t >= 1f) { shownFrom = to; shownAt = 0L; return to }
        animating = true
        return shownFrom + (to - shownFrom) * Tween.easeInOut(t)
    }
    private var ccOnButton = false

    // ---- the control centre's switches: silent, Bluetooth, mobile data, Wi-Fi ----

    /** On or off, as last told, and whether the last three can be switched (Shizuku). */
    private val quickOn = BooleanArray(4)
    private var quickReachable = false
    /** Each tile's colour, eased: from, and since when. */
    private val quickFrom = FloatArray(4)
    private val quickAt = LongArray(4)
    private var ccOnTile = -1

    /** Told to switch one: "silent", "bluetooth", "data" or "wifi". */
    var onQuick: ((String, Boolean) -> Unit)? = null

    /** What the switches are now: silent, Bluetooth, mobile data, Wi-Fi. */
    fun quickStates(states: BooleanArray, reachable: Boolean) {
        quickReachable = reachable
        for (i in 0 until 4) setQuickOn(i, states.getOrElse(i) { false })
        invalidate()
    }

    private fun setQuickOn(i: Int, on: Boolean) {
        if (quickOn[i] == on) return
        quickFrom[i] = quickShown(i)
        quickOn[i] = on
        quickAt[i] = SystemClock.uptimeMillis()
    }

    /** Tile [i]'s colour, 0 off to 1 on, easing over the button's quarter second. */
    private fun quickShown(i: Int): Float {
        val to = if (quickOn[i]) 1f else 0f
        if (quickAt[i] == 0L) return to
        val t = ((SystemClock.uptimeMillis() - quickAt[i]) / AUTO_FADE_MS).coerceIn(0f, 1f)
        if (t < 1f) animating = true
        return quickFrom[i] + (to - quickFrom[i]) * Tween.easeInOut(t)
    }

    /** A tile where it stands at [progress]: see ControlCenterLayout.tileRect. */
    private fun quickTileRect(i: Int, progress: Float): RectF = ControlCenterLayout.tileRect(i, progress, CC_LENS_RIGHT)

    private val quickNames = ControlCenterPainter.QUICK_NAMES

    /** Told to switch automatic brightness on or off: the round button under the cell. */
    var onAutoBrightness: ((Boolean) -> Unit)? = null

    /** The rear display's brightness, as read: 1 to 255, or -1 when it cannot be; and whether it is automatic. */
    fun rearBrightness(value: Int, auto: Boolean = brightAuto) {
        if (drag != Drag.BRIGHT) brightAuto = auto
        if (value in 1..255) {
            if (drag != Drag.BRIGHT) {
                // From wherever the cell is showing now, to the new reading.
                val now = if (brightLevel < 0f) -1f else brightShown()
                brightLevel = ControlCenter.level(value)
                if (now >= 0f && Math.abs(now - brightLevel) > 0.005f) { shownFrom = now; shownAt = SystemClock.uptimeMillis() }
            }
            brightUnavailable = false
        } else {
            brightUnavailable = true
            if (brightLevel < 0f) brightLevel = 0.5f
        }
        invalidate()
    }

    /** How far down it is now: under a finger, settling, or at rest. */
    /**
     * The control centre is up, or coming or going. It covers the whole panel, and two quick
     * presses anywhere in it — a tile and back, the auto button — are its own, never a sleep.
     */
    val controlCenterUp: Boolean get() = ccOpen || ccTo > 0f || ccSideAt != 0L || drag == Drag.CC || drag == Drag.CC_SWITCH

    /** Direct 1:1 finger tracking + two-layer velocity-driven physics springs for in-panel QS. */
    private val ccChase = ControlCenter.Chase()
    private val ccMotionSpring = PhysicsSpring(stiffness = 360f, dampingRatio = 0.72f, restEpsilon = 0.0008f)
    private val ccBackdropSpring = PhysicsSpring(stiffness = 330f, dampingRatio = 0.96f, restEpsilon = 0.0008f)

    private var ccDragBase = 0f
    private var ccPointerId = -1
    /** A settle was caught under a finger and has not yet been resumed or replaced. */
    private var ccCaughtSettle = false

    private fun controlCenterProgress(nowMs: Long = frameNowMs): Float {
        if (ccSideAt != 0L) {
            val elapsed = nowMs - ccSideAt
            val t = (elapsed.toFloat() / ControlCenterModel.SIDE_MS).coerceIn(0f, 1f)
            if (t < 1f) animating = true
            else {
                ccSideAt = 0L
                ccOpen = ccSideIn
                ccFrom = if (ccOpen) 1f else 0f
                ccTo = ccFrom
                ccAt = 0L
                ccMotionSpring.snap(ccTo, nowMs)
                ccBackdropSpring.snap(ccTo, nowMs)
            }
            return if (ccSideIn || elapsed < ControlCenterModel.SIDE_HANDOFF_MS) 1f else 0f
        }
        if (drag == Drag.CC) {
            val raw = ccDragBase + ccDy / ControlCenter.TRAVEL
            val p = raw.coerceIn(0f, 1f)
            ccMotionSpring.snap(ControlCenter.rubberBand(raw), nowMs)
            ccBackdropSpring.snap(p, nowMs)
            return p
        }
        if (ccAt == 0L && ccBackdropSpring.settled && ccMotionSpring.settled) return ccTo
        val bgP = ccBackdropSpring.step(nowMs)
        ccMotionSpring.step(nowMs)
        if (!ccBackdropSpring.settled || !ccMotionSpring.settled) animating = true
        return bgP.coerceIn(0f, 1f)
    }

    private fun controlCenterMotionProgress(nowMs: Long = frameNowMs): Float {
        if (ccSideAt != 0L) return controlCenterProgress(nowMs)
        if (drag == Drag.CC) return ControlCenter.rubberBand(ccDragBase + ccDy / ControlCenter.TRAVEL)
        if (ccAt == 0L && ccMotionSpring.settled) return ccTo
        val p = ccMotionSpring.step(nowMs)
        if (!ccMotionSpring.settled) animating = true
        return p
    }

    /** Whether the control centre still has a frame-driven motion to finish. */
    private fun controlCenterAnimating(nowMs: Long): Boolean {
        if (ccSideAt != 0L && nowMs - ccSideAt < ControlCenterModel.SIDE_MS) return true
        if (drag == Drag.CC) return false
        if (!ccMotionSpring.settled || !ccBackdropSpring.settled) return true
        if (ccAt != 0L && nowMs - ccAt < ccSettleMs) return true
        return false
    }

    /** The finger's speed down the panel, in panel units a millisecond, while it drags. */
    private val ccSpeed = FingerSpeed()
    private var ccTouchX = 0f
    private var ccTouchY = 0f
    private var ccDownEventTime = 0L
    private var ccSettleMs = ControlCenter.SETTLE_MAX_MS
    private var ccSettleVelocity = 0f

    /** Go [open] from [from], carrying on at [velocity] (down positive) or preserving live spring velocity if interrupting mid-settle. */
    private fun settleControlCenter(open: Boolean, from: Float, velocity: Float = 0f) {
        ccCaughtSettle = false
        val now = SystemClock.uptimeMillis()
        if (!open && from <= 0.001f) {
            ccOpen = false; ccFrom = 0f; ccTo = 0f; ccAt = 0L; ccSettleVelocity = 0f
            ccMotionSpring.snap(0f, now)
            ccBackdropSpring.snap(0f, now)
            invalidate()
            return
        }
        val liveVel = if (velocity == 0f && !ccMotionSpring.settled) {
            ccMotionSpring.velocity * ControlCenter.TRAVEL / 1000f
        } else velocity
        ccOpen = open
        ccFrom = from
        ccTo = if (open) 1f else 0f
        val toward = if (open) liveVel else -liveVel
        val maxP = ControlCenter.SPEED_MAX / ControlCenter.TRAVEL
        ccSettleVelocity = (liveVel / ControlCenter.TRAVEL).coerceIn(-maxP, maxP)
        ccSettleMs = ControlCenter.settleMs(Math.abs(ccTo - from) * ControlCenter.TRAVEL, toward, closing = !open)
        ccAt = now
        val releaseVel = (liveVel * 1000f / ControlCenter.TRAVEL).coerceIn(-16f, 16f)
        ccMotionSpring.stiffness = if (open) 360f else 400f
        ccMotionSpring.dampingRatio = if (open) 0.72f else 0.96f
        val motionFrom = if (open && ccMotionSpring.value > from) ccMotionSpring.value else from
        ccMotionSpring.snap(motionFrom, now)
        ccMotionSpring.retarget(ccTo, now, addVelocity = releaseVel)
        ccBackdropSpring.stiffness = if (open) 310f else 390f
        ccBackdropSpring.dampingRatio = 0.96f
        ccBackdropSpring.snap(from, now)
        ccBackdropSpring.retarget(ccTo, now, addVelocity = releaseVel * 0.85f)
        invalidate()
    }

    fun openControlCenter() {
        if (ccOpen || locked || aod) return
        onControlCenterOpening?.invoke()
        settleControlCenter(true, controlCenterProgress(SystemClock.uptimeMillis()))
    }

    fun openControlCenterBySlide(dir: Float) {
        if (ccOpen || locked || aod) return
        onControlCenterOpening?.invoke()
        ccCaughtSettle = false
        ccOpen = true; ccFrom = 1f; ccTo = 1f; ccAt = 0L
        ccSideAt = SystemClock.uptimeMillis(); ccSideDir = dir; ccSideIn = true
        invalidate()
    }

    private fun slideOutControlCenter(dir: Float) {
        ccCaughtSettle = false
        ccOpen = false; ccFrom = 0f; ccTo = 0f; ccAt = 0L
        if (drag == Drag.CC || drag == Drag.CC_SWITCH || drag == Drag.BRIGHT) drag = Drag.UNDECIDED
        ccGesture = false
        ccPointerId = -1
        ccSideAt = SystemClock.uptimeMillis(); ccSideDir = dir; ccSideIn = false
        invalidate()
    }

    /** Closed as a swipe up would close it, from wherever it stands: the shell's word (a swipe under Xiaomi's bottom window). */
    fun closeControlCenter() {
        if (!ccOpen && ccTo == 0f && drag != Drag.CC) return
        if (drag == Drag.CC || drag == Drag.BRIGHT) drag = Drag.UNDECIDED
        ccGesture = false
        ccPointerId = -1
        settleControlCenter(false, controlCenterProgress(SystemClock.uptimeMillis()))
    }

    /** Live edge drag opening or closing the control centre when forwarded by the shell service. */
    fun dragControlCenter(dy: Float, opening: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (opening) {
            if (locked || aod) return
            if (drag != Drag.CC) {
                val cur = controlCenterProgress(now)
                if (!ccOpen) onControlCenterOpening?.invoke()
                ccDragBase = cur
                ccOpen = false
                ccFrom = cur; ccTo = cur; ccAt = 0L; ccSideAt = 0L
            }
        } else {
            if (!ccOpen && drag != Drag.CC && ccAt == 0L) return
            if (drag != Drag.CC) {
                val cur = controlCenterProgress(now)
                ccDragBase = cur
                ccOpen = cur > 0.5f
                ccFrom = cur; ccTo = cur; ccAt = 0L
            }
        }
        if (drag != Drag.CC) {
            drag = Drag.CC
            ccChase.snap(0f, now)
        }
        ccDy = dy
        invalidate()
    }

    /** Finish a forwarded edge drag for the control centre at [dy] and finger [velocity]. */
    fun releaseControlCenter(dy: Float, velocity: Float, lifted: Boolean, opening: Boolean = false) {
        if (!opening && drag != Drag.CC && !ccOpen && ccAt == 0L) return
        val at = (ccDragBase + dy / ControlCenter.TRAVEL).coerceIn(0f, 1f)
        val wasOpen = !opening && ccOpen
        val open = ControlCenter.settleDecision(wasOpen, dy, at, velocity, lifted)
        drag = Drag.UNDECIDED
        ccDy = 0f
        ccDragBase = 0f
        ccGesture = false
        ccPointerId = -1
        settleControlCenter(open, at, if (lifted) velocity else 0f)
    }

    /** Shut at once: a lock, always-on. */
    private fun closeControlCenterNow() {
        if (!ccOpen && ccTo == 0f && ccSideAt == 0L && drag != Drag.CC && drag != Drag.CC_SWITCH && drag != Drag.BRIGHT) return
        ccCaughtSettle = false
        ccOpen = false; ccFrom = 0f; ccTo = 0f; ccAt = 0L; ccSideAt = 0L
        ccMotionSpring.snap(0f, 0L)
        ccBackdropSpring.snap(0f, 0L)
        if (drag == Drag.CC || drag == Drag.CC_SWITCH || drag == Drag.BRIGHT) drag = Drag.UNDECIDED
        ccGesture = false
        ccDragBase = 0f
        ccPointerId = -1
        invalidate()
    }

    /** The brightness cell and the button under it where they stand: see ControlCenterLayout. */
    private fun brightCellRect(progress: Float): RectF = ControlCenterLayout.cellRect(progress, CC_LENS_RIGHT)
    private fun autoButtonRect(progress: Float): RectF = ControlCenterLayout.autoRect(progress, CC_LENS_RIGHT)

    private var ccEdgePending = false
    private var ccEdgePendingPointerId = -1

    /**
     * The control centre's share of the touches: a pull from the edge, a drag up to close,
     * a drag on the brightness cell. False when it is none of its business.
     */
    private fun controlCenterTouch(event: android.view.MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                ccEdgePending = false
                ccEdgePendingPointerId = -1
                ccCaughtSettle = false
                val curProgress = controlCenterProgress(now)
                val shown = curProgress > 0.01f
                val startsPull = !shown && !locked && !aod &&
                    ControlCenter.startsPull(event.x, event.y, CC_LENS_RIGHT, swapped = config.swapTopPulls)
                if (startsPull && widgetTapAt(event.x, event.y) != 0) {
                    ccEdgePending = true
                    ccEdgePendingPointerId = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    ccDownEventTime = event.eventTime
                    return false
                }
                ccGesture = shown || startsPull
                if (!ccGesture) {
                    ccPointerId = -1
                    return false
                }
                ccPointerId = event.getPointerId(0)
                ccStartedOpen = shown
                if (!shown) onControlCenterOpening?.invoke()
                downX = event.x; downY = event.y
                ccDownEventTime = event.eventTime
                drag = Drag.UNDECIDED
                ccDy = 0f
                ccSpeed.start(event.y, event.eventTime)
                ccTouchX = event.x; ccTouchY = event.y
                ccOnCell = shown && brightCellRect(1f).contains(event.x, event.y)
                ccOnButton = shown && autoButtonRect(1f).contains(event.x, event.y)
                ccOnTile = if (shown) (0 until ControlCenterLayout.TILES).firstOrNull { quickTileRect(it, 1f).contains(event.x, event.y) } ?: -1 else -1
                ccDragBase = if (shown) curProgress else 0f
                // Freeze settle seamlessly at [curProgress] without snapping to 0 or 1.
                if (shown && ccAt != 0L) {
                    ccCaughtSettle = now - ccAt < ccSettleMs
                    ccOpen = ccTo > 0.5f
                    ccFrom = curProgress
                    ccTo = curProgress
                    ccAt = 0L
                }
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!ccGesture && ccEdgePending) {
                    val pIdx = if (ccEdgePendingPointerId != -1) event.findPointerIndex(ccEdgePendingPointerId) else 0
                    if (pIdx >= 0) {
                        val ex = event.getX(pIdx)
                        val ey = event.getY(pIdx)
                        val dx = ex - downX
                        val dy = ey - downY
                        if (dy >= DRAG_SLOP && dy >= Math.abs(dx) * 0.75f) {
                            ccEdgePending = false
                            ccGesture = true
                            ccPointerId = ccEdgePendingPointerId
                            ccEdgePendingPointerId = -1
                            ccStartedOpen = false
                            onControlCenterOpening?.invoke()
                            drag = Drag.CC
                            ccDy = dy
                            ccDragBase = 0f
                            ccChase.snap(0f, now)
                            ccSpeed.start(downY, event.eventTime)
                            ccSpeed.move(ey, event.eventTime)
                            ccTouchX = ex
                            ccTouchY = ey
                            widgetTapAction = 0
                            selectorLongPressArmed = false
                            removeCallbacks(selectorLongPress)
                            pager.cancel(now)
                            invalidate()
                            return true
                        }
                    }
                    return false
                }
                if (!ccGesture) return false
                val pIdx = if (ccPointerId != -1) event.findPointerIndex(ccPointerId) else 0
                if (pIdx < 0) return true
                val ex = event.getX(pIdx)
                val ey = event.getY(pIdx)
                ccTouchX = ex; ccTouchY = ey
                val dx = ex - downX
                val dy = ey - downY
                val slop = if (ccStartedOpen) DRAG_SLOP else EdgeGestures.EDGE_SLOP
                if (drag == Drag.UNDECIDED && maxOf(Math.abs(dx), Math.abs(dy)) >= slop) {
                    val switchDir = if (config.swapTopPulls) -1f else 1f
                    drag = when {
                        ccStartedOpen && Math.abs(dx) > Math.abs(dy) && dx * switchDir > 0f -> Drag.CC_SWITCH
                        ccOnCell && Math.abs(dy) > Math.abs(dx) -> Drag.BRIGHT
                        else -> Drag.CC
                    }
                    if (drag == Drag.CC) {
                        ccChase.snap(0f, now)
                        ccSpeed.start(downY, event.eventTime)
                    }
                    if (drag == Drag.BRIGHT) {
                        if (brightAuto) {
                            autoStrobeAt = now
                            AutoBrightnessFeedback.vibrate(context)
                            invalidate()
                        } else {
                            brightFrom = if (brightLevel < 0f) 0.5f else brightLevel.coerceAtLeast(ControlCenter.MIN_LEVEL)
                        }
                    }
                }
                when (drag) {
                    Drag.CC -> {
                        ccDy = dy
                        ccSpeed.move(ey, event.eventTime)
                        invalidate()
                    }
                    Drag.CC_SWITCH -> {
                        val switchDir = if (config.swapTopPulls) -1f else 1f
                        if (dx * switchDir >= 36f) {
                            drag = Drag.UNDECIDED
                            ccGesture = false
                            ccPointerId = -1
                            closeControlCenterNow()
                            postOnAnimation { onControlCenterSwitchToNotices?.invoke(switchDir) }
                            return true
                        }
                    }
                    Drag.BRIGHT -> {
                        if (!brightUnavailable && !brightAuto) {
                            brightLevel = ControlCenter.drag(brightFrom, dy)
                            if (now - brightSentAt >= BRIGHT_SEND_MS) {
                                brightSentAt = now
                                onBrightness?.invoke(ControlCenter.setting(brightLevel))
                            }
                        }
                        brightChangedAt = now
                        invalidate()
                    }
                    else -> Unit
                }
                return true
            }
            android.view.MotionEvent.ACTION_POINTER_UP -> {
                if (!ccGesture) return false
                val pid = event.getPointerId(event.actionIndex)
                if (pid != ccPointerId) return true
                val ex = event.getX(event.actionIndex)
                val ey = event.getY(event.actionIndex)
                finishControlCenterPointer(ex, ey, lifted = true, now = now, eventTime = event.eventTime)
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                ccEdgePending = false
                ccEdgePendingPointerId = -1
                if (!ccGesture) return false
                val pIdx = if (ccPointerId != -1) event.findPointerIndex(ccPointerId).takeIf { it >= 0 } ?: 0 else 0
                val ex = event.getX(pIdx)
                val ey = event.getY(pIdx)
                val lifted = event.actionMasked == android.view.MotionEvent.ACTION_UP
                finishControlCenterPointer(ex, ey, lifted = lifted, now = now, eventTime = event.eventTime)
                return true
            }
        }
        return ccGesture
    }

    private fun finishControlCenterPointer(ex: Float, ey: Float, lifted: Boolean, now: Long, eventTime: Long = now) {
        if (lifted && (ex != ccTouchX || ey != ccTouchY)) {
            ccTouchX = ex; ccTouchY = ey
            val dx = ex - downX
            val dy = ey - downY
            val slop = if (ccStartedOpen) DRAG_SLOP else EdgeGestures.EDGE_SLOP
            if (drag == Drag.UNDECIDED && maxOf(Math.abs(dx), Math.abs(dy)) >= slop) {
                val switchDir = if (config.swapTopPulls) -1f else 1f
                drag = when {
                    ccStartedOpen && Math.abs(dx) > Math.abs(dy) && dx * switchDir > 0f -> Drag.CC_SWITCH
                    ccOnCell && Math.abs(dy) > Math.abs(dx) -> Drag.BRIGHT
                    else -> Drag.CC
                }
                if (drag == Drag.CC) {
                    ccDy = dy
                    ccChase.snap(dy, now)
                    ccSpeed.start(downY, ccDownEventTime)
                    ccSpeed.move(ey, eventTime)
                }
            } else if (drag == Drag.CC) {
                ccDy = dy
            }
        }
        when (drag) {
            Drag.CC -> {
                val at = (ccDragBase + ccDy / ControlCenter.TRAVEL).coerceIn(0f, 1f)
                val v = ccSpeed.at(eventTime)
                val open = ControlCenter.settleDecision(ccOpen, ccDy, at, v, lifted)
                drag = Drag.UNDECIDED
                ccDy = 0f
                ccDragBase = 0f
                settleControlCenter(open, at, if (lifted) v else 0f)
            }
            Drag.CC_SWITCH -> {
                drag = Drag.UNDECIDED
                val switchDir = if (config.swapTopPulls) -1f else 1f
                if (lifted && (ex - downX) * switchDir >= 24f) {
                    ccDragBase = 0f
                    closeControlCenterNow()
                    postOnAnimation { onControlCenterSwitchToNotices?.invoke(switchDir) }
                } else {
                    ccDragBase = 0f
                }
            }
            Drag.BRIGHT -> {
                drag = Drag.UNDECIDED
                ccDragBase = 0f
                if (!brightUnavailable && !brightAuto) onBrightness?.invoke(ControlCenter.setting(brightLevel))
                brightChangedAt = now
                invalidate()
            }
            else -> {
                drag = Drag.UNDECIDED
                ccDragBase = 0f
                if (!ccOpen) settleControlCenter(false, controlCenterProgress(now))
                if (ccOnCell) { brightChangedAt = now; invalidate() }
                val tile = ccOnTile
                if (backLocked && tile in 1 until 4 && lifted) {
                    onAskCode?.invoke()
                } else if ((tile == ControlCenterLayout.SHOT || tile == ControlCenterLayout.RECORD) && lifted) {
                    onCapture?.invoke(tile == ControlCenterLayout.RECORD)
                } else if (tile >= 0 && (tile == 0 || quickReachable) && lifted) {
                    val to = !quickOn[tile]
                    setQuickOn(tile, to)
                    onQuick?.invoke(quickNames[tile], to)
                    invalidate()
                }
                if (ccOnButton && !brightUnavailable && lifted) {
                    brightAuto = !brightAuto
                    onAutoBrightness?.invoke(brightAuto)
                    invalidate()
                }
            }
        }
        // A non-drag gesture (tap, brightness, cancelled switch) that caught a settle
        // must let it finish instead of leaving the control centre frozen mid-flight.
        if (ccCaughtSettle && ccAt == 0L && ccSideAt == 0L && drag == Drag.UNDECIDED) {
            settleControlCenter(ccOpen, controlCenterProgress(now))
        }
        ccGesture = false
        ccPointerId = -1
    }

    /** How far the brightness figure is grown in: in while it changes, out two seconds after. */
    private fun brightFigureGrow(): Float {
        val want = if (ControlCenter.figureShown(frameNowMs, brightChangedAt)) 1f else 0f
        val now = frameNowMs
        val t0 = ((now - brightGrowAt) / ChargeOverlay.SLIDE_MS).coerceIn(0f, 1f)
        val current = brightGrowFrom + (brightGrowTo - brightGrowFrom) * Tween.easeInOut(t0)
        if (want != brightGrowTo) { brightGrowFrom = current; brightGrowTo = want; brightGrowAt = now }
        val t = ((now - brightGrowAt) / ChargeOverlay.SLIDE_MS).coerceIn(0f, 1f)
        if (t < 1f || want > 0f) animating = true
        return brightGrowFrom + (brightGrowTo - brightGrowFrom) * Tween.easeInOut(t)
    }

    /**
     * The control centre's painter (ControlCenterPainter), shared with the shell's control
     * centre over a guest. Made on first use, in the panel's face; applyTheme keeps its face.
     */
    private var ccPainter: ControlCenterPainter? = null

    private fun ccPainter(): ControlCenterPainter =
        ccPainter ?: ControlCenterPainter(PanelType.face(resources, config.theme, config.font), CC_LENS_RIGHT).also { ccPainter = it }

    /**
     * The control centre at [progress], drawn by ControlCenterPainter: the brightness as a
     * glass of liquid at the left of the usable area — the charging cell's glass, white
     * liquid — with its figure on its right while it is being changed, the automatic
     * button under it and the four tiles. Its glass bends the blurred panel ([blurred]).
     */
    private fun drawControlCenter(canvas: Canvas, progress: Float, blurred: Boolean) {
        // Nothing until halfway (Arrival): the eased values below are not even asked for
        // before then, as they never were, so their clocks run as they always did.
        if (ccSideAt == 0L && Arrival.of(progress) <= 0.004f) return
        val level = brightShown()
        val auto = if (brightUnavailable) 0f else autoShownNow()
        val tiles = FloatArray(4) { i -> if (i == 0 || quickReachable) quickShown(i) else 0f }
        val autoStrobe = ControlCenterPainter.autoStrobe(frameNowMs, autoStrobeAt)
        if (autoStrobe > 0f) animating = true
        val look = ControlCenterPainter.Look(
            level = level, figureGrow = brightFigureGrow(), unavailable = brightUnavailable,
            auto = auto, tiles = tiles, reachable = quickReachable, locked = backLocked, recording = recording,
            autoStrobe = autoStrobe,
        )
        val painter = ccPainter()
        painter.theme = config.theme
        painter.glassEnabled = config.glassOnControlCenter
        painter.glassStyle = config.glassStyle
        painter.elementOverrides = config.glassElements
        painter.palette = config.materialYouColors
        painter.primaryTile = config.primaryQuickTile
        val was = paneBackdrop
        val wasCc = ccDrawingActive
        ccDrawingActive = true
        // See-through ON: refract the sharp rear panel (ccNode) right through the sheet blur.
        // See-through OFF (default): refract ccSoftBlurNode (softly blurred, less blur than the
        // sheet's heavy background blur) so tiles stay visibly glass without sharp x-ray see-through.
        if (blurred) paneBackdrop = if (config.glassSeeThrough) ccNode else ccSoftBlurNode
        try {
            if (ccSideAt != 0L) {
                val t = ((frameNowMs - ccSideAt).toFloat() / ControlCenterModel.SIDE_MS).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t) * (1f - t)
                val offsetX = if (ccSideIn) -ccSideDir * ControlCenterModel.SIDE_TRAVEL * (1f - eased) else ccSideDir * ControlCenterModel.SIDE_TRAVEL * eased
                val alpha = if (ccSideIn) eased else 1f - eased
                val layer = if (alpha < 0.999f) canvas.saveLayerAlpha(null, (alpha.coerceIn(0f, 1f) * 255).toInt()) else canvas.save()
                canvas.translate(offsetX, 0f)
                painter.draw(
                    canvas, 1f, look, brightCell, panelLens, SystemClock.elapsedRealtime(),
                    corner = cornerRadius(),
                    buttonGround = { colorFor("bg", config.background or (0xFF shl 24)) },
                    cellGround = config.background,
                    gravityX = gravityPanelX(), gravityY = gravityPanelY(),
                )
                canvas.restoreToCount(layer)
            } else {
                painter.draw(
                    canvas, progress, look, brightCell, panelLens, SystemClock.elapsedRealtime(),
                    corner = cornerRadius(),
                    buttonGround = { colorFor("bg", config.background or (0xFF shl 24)) },
                    cellGround = config.background,
                    gravityX = gravityPanelX(), gravityY = gravityPanelY(),
                )
            }
        } finally {
            ccDrawingActive = wasCc
            paneBackdrop = was
        }
        // The panel's extras at the body size its other users expect, as the cell left them.
        extras.textSize = typed(18f)
    }

    // ---- the finger's speed, for whatever carries on after it lets go ----

    private var gestureVx = 0f
    private var gestureVy = 0f
    private var gestureLastX = 0f
    private var gestureLastY = 0f
    private var gestureLastAt = 0L

    /** Smoothed a little: a raw last-two-points speed on a 120 Hz digitiser is mostly noise. */
    private fun trackGesture(x: Float, y: Float, now: Long) {
        val ms = maxOf(now - gestureLastAt, 4L)
        gestureVx = 0.6f * ((x - gestureLastX) / ms) + 0.4f * gestureVx
        gestureVy = 0.6f * ((y - gestureLastY) / ms) + 0.4f * gestureVy
        gestureLastX = x; gestureLastY = y; gestureLastAt = now
    }

    /** The finger's speed as it lifted, units a millisecond — none if it had stopped first. */
    private fun releaseVelocity(): Pair<Float, Float> =
        if (SystemClock.uptimeMillis() - gestureLastAt > 80L) 0f to 0f else gestureVx to gestureVy

    /** Take one card out of the list, and off the strip with it. */
    private fun removeHistoryAt(index: Int) {
        if (index !in history.indices) return
        val gone = history.removeAt(index)
        saveHistory()
        forgetOnStrip(gone)
        invalidate()
    }

    /**
     * A card gone from the list is gone from the strip too. The strip holds its own copy of
     * the newest notifications for their few seconds, so a card swiped away while it was
     * still up came back on the strip the moment the list was out of the way. Waiting ones
     * are dropped; the one up slides away now.
     */
    private fun forgetOnStrip(n: Notice) {
        fun same(o: Notice) = o === n || o == n || (n.key.isNotEmpty() && o.key == n.key)
        pending.removeAll { same(it) }
        notice?.let { if (same(it)) noticeAt = SystemClock.elapsedRealtime() - NOTICE_MS - 1 }
        invalidate()
    }

    /** A notification left the front (Match the front notifications): its card goes too. */
    fun removeNotice(key: String) {
        if (key.isEmpty()) return
        fun hits(nKey: String) = nKey == key || com.newrearui.launcher.data.NoticeMatch.matches(nKey, key)
        pending.removeAll { hits(it.key) }
        notice?.let { if (hits(it.key)) noticeAt = SystemClock.elapsedRealtime() - NOTICE_MS - 1 }
        val removed = history.filter { hits(listKey(it)) }
        if (removed.isNotEmpty()) {
            history.removeAll { hits(listKey(it)) }
            saveHistory()
            removed.forEach(::forgetOnStrip)
            invalidate()
        }
    }

    /** What is on the front now (Match the front notifications): cards whose notification left go. */
    fun keepNotices(active: Set<String>, everything: Boolean = false) {
        pending.removeAll { everything || (it.key.isNotEmpty() && active.none { a -> com.newrearui.launcher.data.NoticeMatch.matches(it.key, a) }) }
        val keep = if (everything) history.map { false } else com.newrearui.launcher.data.NoticeMatch.keep(history.map { it.key }, active)
        if (keep.all { it }) return
        val kept = history.filterIndexed { i, _ -> keep[i] }
        history.filterIndexed { i, _ -> !keep[i] }.forEach(::forgetOnStrip)
        history.clear(); history.addAll(kept)
        saveHistory()
        invalidate()
    }

    /**
     * A run of glass glyphs, left to right: the clock's numerals with nothing rolling.
     *
     * IT SETS ITS OWN PAINT, exactly as drawGlassClock does, and for the same reason:
     * this only ever runs deferred, and by the time the overlay pass replays it the
     * view's extras has been pointed at the body paint and resized. A run measured with
     * that paint comes out the wrong width, in the wrong ink, under the wrong baseline.
     *
     * Each glyph advances by its own measure rather than a slot. A clock is a column of
     * digits that must not shuffle when a 1 follows a 0; this is a temperature read as a
     * word, and letter-spacing it to the widest figure would look like a ransom note.
     */
    private fun drawGlassRun(c: Canvas, text: String, x: Float, baseline: Float, ink: Int) {
        extras = extrasDate
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(DATE_SIZE)
        extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
        var pen = x
        for (glyph in text) {
            val s = glyph.toString()
            val w = extras.measureText(s)
            // drawSdfText's centreY is the field's own midpoint, not a baseline — so this
            // is the centre whose midpoint IS `baseline`, the same conversion the charge
            // figure's fallback makes near line 3212, and why plain text below still lines
            // up with it.
            if (!drawSdfText(c, s, extras, pen + w, baseline + (extras.ascent() + extras.descent()) / 2f)) {
                c.drawText(s, pen, baseline, extras)
            }
            pen += w
        }
        // HANDED BACK, because this is the last thing the overlay pass replays and the
        // unlock label draws through whatever extras points at: left on the date's paint,
        // its title axes put LOCK on the panel a weight heavier than every other label.
        extras = extrasBody
    }

    /**
     * The clock, one glass numeral at a time.
     *
     * Runs in the overlay pass, where there is a finished panel behind it to bend. Each
     * slot keeps its own roll — see clockRolls — so only the columns that actually
     * changed move, and a numeral leaving is drawn one cell above the one arriving.
     */
    private fun drawGlassClock(
        canvas: Canvas,
        figures: String,
        cx: Float,
        span: Float,
        slot: Float,
        colon: Float,
        ink: Int,
        /** always-on: the seconds' scale, 1 at rest, 0 gone — see drawNoticePage */
        secondsScale: Float = 1f,
    ) {
        extras = extrasBody
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(CLOCK_SIZE)
        extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
        val cell = CLOCK_SIZE * CLOCK_ROLL_CELL
        var x = cx - span / 2f
        for ((i, ch) in figures.withIndex()) {
            val full = when (ch) { ':' -> colon; ClockFigures.BLANK -> 0f; else -> slot }
            val seconds = i >= 5
            if (seconds && secondsScale <= 0.01f) break
            val w = if (seconds) full * secondsScale else full
            if (ch == ClockFigures.BLANK) { x += w; continue }
            val placed = figureAt(canvas, i, ch, x, w)
            if (i < 5) noteClockStart(canvas, i, x + w / 2f)
            if (seconds) {
                // the glyph at its full size, scaled about the centre of its shrunken slot
                canvas.save()
                canvas.scale(secondsScale, secondsScale, x + w / 2f, CLOCK_BASELINE - CLOCK_SIZE * 0.35f)
                canvas.translate(-(full - w) / 2f, 0f)
            }
            if (ch == ':') {
                // The colon never rolls. It is punctuation, not a reading.
                if (!drawSdfText(canvas, ":", extras, slotRight(x, full, ":"), CLOCK_BASELINE + (extras.ascent() + extras.descent()) / 2f)) {
                    canvas.drawText(":", x, CLOCK_BASELINE, extras)
                }
                if (seconds) canvas.restore()
                canvas.restoreToCount(placed)
                x += w
                continue
            }
            rollGlass(canvas, "clock:$i", ch, x, full)
            if (seconds) canvas.restore()
            canvas.restoreToCount(placed)
            x += w
        }
    }

    /**
     * One glass slot of the clock, [ch] in the slot from [x], [full] wide, on CLOCK_BASELINE (the
     * caller moves the canvas for any other place): rolling up when it changes — the new figure
     * from below, the old one out through the top — on the wheel keyed [key], which stays with the
     * slot and not the figure. The figures' own, and AM/PM's.
     */
    private fun rollGlass(canvas: Canvas, key: String, ch: Char, x: Float, full: Float) {
        val cell = typed(CLOCK_SIZE) * CLOCK_ROLL_CELL
        val was = clockRolls[key]
        if (was == null || was.first != ch) {
            val animateRoll = was != null && (!aod || locked)
            clockRolls[key] = ch to if (animateRoll) frameNowMs else 0L
            clockLeaving[key] = if (animateRoll) was?.first ?: ch else ch
            if (animateRoll) clockRollUntil = frameNowMs + CLOCK_ROLL_MS.toLong()
        }
        val state = clockRolls[key]!!
        val since = frameNowMs - state.second
        val t =
            if (state.second == 0L) 1f
            else (since / CLOCK_ROLL_MS).coerceIn(0f, 1f)
        if (t < 1f) animating = true
        val eased = Tween.hyperOsEaseOut(t)
        val mid = CLOCK_BASELINE + (extras.ascent() + extras.descent()) / 2f
        canvas.save()
        // WIDE ENOUGH FOR THE FIELD, not just the figure. A signed distance field is
        // the glyph PLUS a margin for its spread to live in, and that margin is where
        // the bevel is — the part that makes it read as glass rather than as a hole.
        // Clipped to the slot, every numeral lost its right-hand edge.
        //
        // Horizontally there is nothing to clip anyway: the slots do not overlap and
        // only one figure is ever drawn in each. The clip exists for the ROLL, which
        // is vertical, so it runs the width of the panel and only bounds the cell.
        // NOT THE PANEL'S WIDTH EITHER: fitted to the width (fitClock) the line is drawn smaller,
        // and in its own units it runs past the panel's right edge — clipped there, the M of a
        // full-size AM was cut in half (2026-11-09). Only the cell's height is the roll's.
        // AND ONLY WHILE IT ROLLS: at rest there is one figure and nothing to hide, and the cell
        // cut the top off the figure's halo (the lamp's, sdfHalo) — the top row's showed, flat
        // across, in always-on (the owner, 2026-11-10).
        if (t < 1f) canvas.clipRect(-Panel.WIDTH.toFloat(), mid - cell / 2f, 2f * Panel.WIDTH, mid + cell / 2f)
        // Arriving from below, and whatever it replaced leaving through the top.
        val rise = (1f - eased) * cell
        if (!drawSdfText(canvas, ch.toString(), extras, slotRight(x, full, ch.toString()), mid + rise)) {
            canvas.drawText(ch.toString(), x, CLOCK_BASELINE + rise, extras)
        }
        val leaving = clockLeaving[key]
        if (t < 1f && leaving != null && leaving != ch) {
            if (!drawSdfText(
                    canvas, leaving.toString(), extras,
                    slotRight(x, full, leaving.toString()), mid + rise - cell,
                )
            ) {
                canvas.drawText(leaving.toString(), x, CLOCK_BASELINE + rise - cell, extras)
            }
        }
        canvas.restore()
        if (t >= 1f) clockLeaving[key] = ch
    }

    /**
     * Where to ask [drawSdfText] to put a glyph's right edge so it lands CENTRED in its
     * slot rather than right-aligned in it.
     *
     * drawSdfText was written for a charge figure, which is one string set against a
     * fixed right margin, so it takes the right edge of the FIELD — and a field is the
     * glyph plus a margin for the spread to live in. Handed a slot's right edge, a narrow
     * numeral therefore sits further right than a wide one: a 1 stood twenty-four units
     * clear of the 2 beside it, which is the gap in a clock reading 15:2 1:42.
     *
     * A clock wants the opposite of a right margin. Every slot is the width of a zero and
     * the figure belongs in the middle of it, so that a 1 rolling past does not shunt the
     * rest of the time sideways.
     */
    /**
     * The canvas moved for figure [i] ([ch], its slot from [x], [w] wide) from its place in the
     * line to where the clock standing on end puts it (ClockStack), and a colon shrunk away about
     * its middle as it does. Restore with the count it returns.
     */
    private fun figureAt(canvas: Canvas, i: Int, ch: Char, x: Float, w: Float): Int {
        val saved = canvas.save()
        if (2 * i + 1 < figureShift.size) canvas.translate(figureShift[2 * i], figureShift[2 * i + 1])
        if (ch == ':' && colonShrink > 0.001f) {
            val k = 1f - colonShrink
            canvas.scale(k, k, x + w / 2f, CLOCK_BASELINE - CLOCK_SIZE * ClockStack.CENTRE)
        }
        return saved
    }

    /**
     * AM or PM ([marker], [width] wide, at [scale] as it comes and goes) AT THE FIGURES' SIZE,
     * its left at [x] on [base], in the clock's [ink]
     * (the owner, 2026-11-09): two slots, the A or P one ROLLING as the figures do when it changes
     * at noon and midnight, the M standing. Glass under GLASS, type otherwise, as the figures.
     */
    private fun drawClockMarker(canvas: Canvas, marker: String, x: Float, base: Float, ink: Int, width: Float, scale: Float) {
        val was = extras
        extras = extrasBody
        val size = extras.textSize
        val align = extras.textAlign
        extras.textSize = typed(CLOCK_SIZE)
        extras.textAlign = Paint.Align.LEFT
        extras.color = (ink and 0x00FFFFFF) or (0xFF shl 24)
        val ap = markerSlot()
        canvas.save()
        // Coming and going as the seconds do: scaled about its middle.
        if (scale < 0.999f) canvas.scale(scale, scale, x + width / 2f, base - CLOCK_SIZE * ClockStack.CENTRE)
        canvas.translate(0f, base - CLOCK_BASELINE)
        var at = x
        for ((k, ch) in marker.withIndex()) {
            val full = if (k == 0) ap else extras.measureText(ch.toString())
            if (config.theme.isGlass) {
                rollGlass(canvas, "clock:ampm$k", ch, at, full)
            } else {
                rolling(
                    canvas, "clock:ampm$k", ch.toString(),
                    at + (full - extras.measureText(ch.toString())) / 2f, CLOCK_BASELINE,
                    android.graphics.RectF(at, CLOCK_BASELINE - CLOCK_SIZE, at + full, CLOCK_BASELINE + CLOCK_SIZE * 0.35f),
                )
            }
            at += full
        }
        canvas.restore()
        extras.textSize = size
        extras.textAlign = align
        extras = was
    }

    /** The A/P slot: as wide as the wider of the two, so the M does not move when it rolls. extras at the figures' size. */
    /**
     * AM/PM flat, for the change of face (ClockGoo): each letter on the pixels its glass or type
     * stands on (as drawFiguresFlat's figures), [paint]'s colour. After drawFiguresFlat, whose
     * paint settings it keeps.
     */
    private fun drawMarkerFlat(canvas: Canvas, paint: Paint, marker: String, x: Float, base: Float, width: Float, scale: Float) {
        val ap = maxOf(paint.measureText("A"), paint.measureText("P"))
        canvas.save()
        if (scale < 0.999f) canvas.scale(scale, scale, x + width / 2f, base - CLOCK_SIZE * ClockStack.CENTRE)
        canvas.translate(0f, base - CLOCK_BASELINE)
        var at = x
        for ((k, ch) in marker.withIndex()) {
            val glyph = ch.toString()
            val adv = paint.measureText(glyph)
            val full = if (k == 0) ap else adv
            canvas.drawText(glyph, at + (full - adv) / 2f, CLOCK_BASELINE, paint)
            at += full
        }
        canvas.restore()
    }

    private fun markerSlot(): Float = maxOf(extras.measureText("A"), extras.measureText("P"))

    private fun markerWidth(marker: String): Float {
        val was = extras
        extras = extrasBody
        val size = extras.textSize
        extras.textSize = typed(CLOCK_SIZE)
        val w = markerSlot() + marker.drop(1).sumOf { extras.measureText(it.toString()).toDouble() }.toFloat()
        extras.textSize = size
        extras = was
        return w
    }

    /** The canvas scaled by [fit] about the clock's middle ([cx], its figures' middle line); restore with the count. */
    private fun fitClock(canvas: Canvas, cx: Float, fit: Float): Int {
        val saved = canvas.save()
        if (fit < 0.999f) canvas.scale(fit, fit, cx, CLOCK_BASELINE - CLOCK_SIZE * ClockStack.CENTRE)
        return saved
    }

    /** This frame's shifts for the figures (ClockStack) and how far the colons have shrunk. */
    private val figureShift = FloatArray(16)
    private var colonShrink = 0f

    private fun slotRight(x: Float, w: Float, glyph: String): Float =
        x + (w + extras.measureText(glyph)) / 2f

    /** Per slot: the numeral shown, and when it arrived. See drawGlassClock. */
    private val clockRolls = HashMap<String, Pair<Char, Long>>()

    /** Per slot: the numeral it replaced, still rolling out. */
    private val clockLeaving = HashMap<String, Char>()

    private val clockRect = android.graphics.RectF()

    /**
     * The media page's furniture: type, transport, timeline and volume.
     *
     * Everything here fades in with [paging] rather than sliding. The record is already
     * carrying the movement — it shrinks and travels while the readout leaves over the
     * top of it — and a second set of things flying in from the edge at the same time
     * would be two animations competing to explain one gesture.
     *
     * Positioned absolutely rather than relative to the page's scroll, because this
     * canvas is not translated by the page offset: the page does not slide in, it
     * assembles in place as the readout clears.
     */
    private fun drawMediaPage(
        canvas: Canvas,
        paging: Float,
        dx: Float,
        dy: Float,
        notice: Float,
        rings: PanelGeometry,
        /** The eased volume the arc is actually drawn at, so the glyph rides its head
         *  rather than the raw value and arrives ahead of it. */
        volumeShown: Float,
    ) {
        val m = media ?: return
        // Each part in its own colour: see PanelConfig.mediaPlaybackColor and the rest.
        val playbackTint = colorFor("media:playback", config.mediaPlaybackTint)
        val volumeTint = colorFor("media:volume", config.mediaVolumeTint)
        val buttonsTint = colorFor("media:buttons", config.mediaButtonsTint)
        val titleTint = colorFor("media:title", config.mediaTitleTint)
        val artistTint = colorFor("media:artist", config.mediaArtistTint)
        val alpha = { a: Int -> (a * paging).toInt().coerceIn(0, 255) }
        fun shade(base: Int, a: Int) = (base and 0x00FFFFFF) or (alpha(a) shl 24)

        // THE SAME, WITHOUT THE SCROLL IN IT. Everything on this page fades in with the
        // paging, which is right for page furniture — the timeline, the arcs, the speaker
        // — because it genuinely arrives when the page does. It is wrong for the two
        // things that DO NOT arrive: the transport and the name exist on the readout too
        // and cross between the pages, and multiplying their alpha by the scroll dissolves
        // something that is only moving. That is what made the row's copies vanish at the
        // first flicker of a drag and the page's copies wash in behind them.
        fun solid(base: Int, a: Int) =
            (base and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

        val (contentLeft, topEdge, bottomEdge) = resolvedAodEdges()
        aodContentLeft = contentLeft
        val cx = MediaPage.centreX(Panel.WIDTH.toFloat(), contentLeft)

        // The labels and end marks naming the two rings.
        //
        // The BURN-IN DRIFT IS UNDONE around them, and that is not a nicety. The rings
        // are the one thing on this panel that deliberately does not drift — they are
        // drawn concentric with the camera lenses and must stay there — while everything
        // in this method rides the drift with the rest of the page. So a mark meant to
        // sit two units off a ring was sliding up to four units against it on a
        // ten-minute cycle: sometimes clear, sometimes touching, sometimes overlapping.
        // That is the "some look aligned and some do not" of it, and the answer is that
        // anything attached to a ring has to keep the ring's frame.
        canvas.save()
        canvas.translate(-dx, -dy)
        if (Panel.SHOW_CAMERA_RINGS) {
            drawMediaRings(canvas, rings, paging, playbackTint, volumeTint, volumeShown)
        }
        canvas.restore()

        // ---- title and artist, centred under the disc -------------------------
        // Centred while it fits, scrolling when it does not — and left-aligned once it
        // scrolls, because a marquee has to start somewhere fixed. Centring a line that
        // is travelling means centring it on a different position every frame.
        //
        // The raw text goes to `rolling`, not a shortened copy: it compares strings to
        // notice a change, and two different long titles cut to the same width are the
        // same string.
        // OUT OF THE SLIDER'S WAY, if it is here. The unlock slider is pinned to the
        // mark band so a notification cannot push it off the panel, and on this page the
        // artist line ends three units inside that band — enough for the glass to sit on
        // its descenders and for the whole line to read as slightly sunk.
        //
        // The block lifts rather than the slider moving, because the slider's position is
        // the one thing on the panel that must not depend on which page is showing: a
        // thumb reaching for it in a pocket has to find it in the same place every time.
        val lift = lockLift()
        val titleBase = MediaPage.TITLE_BASELINE - lift
        val artistBase = MediaPage.ARTIST_BASELINE - lift

        val nt = if (nameHomeKnown) paging else 1f
        // The row sets the name lighter than the panel, on the grounds that it is somebody
        // else's writing rather than a label this app chose, and this page has always set
        // it at the panel's weight. A weight cannot be interpolated — it is a different
        // typeface, not a number — so the swap happens at the midpoint of the travel,
        // where the type is moving and resizing fastest and is least likely to be read.
        val wasPen = extras
        extras = if (nt < 0.5f) extrasMedia else extrasBody

        extras.textSize = typed(MediaPage.TITLE_SIZE)
        val pageTitle = sequenced("page:title", m.title) { extras.measureText(it) }
        var pageWant = sequencedWidth
        var pageArtist = ""
        if (m.artist.isNotBlank()) {
            extras.textSize = typed(MediaPage.ARTIST_SIZE)
            pageArtist = sequenced("page:artist", m.artist) { extras.measureText(it) }
            pageWant = maxOf(pageWant, sequencedWidth)
        }
        if (config.theme.isGlass || config.theme.isModernFlat) {
            var w = pageWant
            // EASED TO THE NEW WIDTH, not cut to it. The name changes while you are looking
            // at it, and a card that jumps to the next title's width reads as a second
            // thing happening — the card flinching at the same moment the words turn over.
            // Grown, the two are one event: the sheet opens out and the new name arrives
            // on it. The same wheel the text itself rolls on, near enough.
            w = ease("page:card:w", minOf(w, PAGE_TEXT_WIDTH), CARD_GROW_MS, back = true)
            // Where it is GOING, and then where it is: the row's card travels to this
            // one, corner by corner, and its radius with it. No fade — the card the row
            // drew and the card under the record are one sheet.
            val toL = cx - w / 2f - TRACK_PAD_X
            val toT = titleBase - typed(MediaPage.TITLE_SIZE) - TRACK_PAD_Y
            val toR = cx + w / 2f + TRACK_PAD_X
            val toB = (if (m.artist.isNotBlank()) artistBase else titleBase) + TRACK_PAD_Y
            if (nameHomeKnown) {
                cardRect.set(
                    nameHomeCard.left + (toL - nameHomeCard.left) * nt,
                    nameHomeCard.top + (toT - nameHomeCard.top) * nt,
                    nameHomeCard.right + (toR - nameHomeCard.right) * nt,
                    nameHomeCard.bottom + (toB - nameHomeCard.bottom) * nt,
                )
            } else {
                cardRect.set(toL, toT, toR, toB)
            }
            glassCard(
                canvas, cardRect,
                ROW_CARD_RADIUS + (CARD_RADIUS - ROW_CARD_RADIUS) * nt,
            )
        }

        // ---- the name, in flight ----------------------------------------------
        //
        // Drawn LEFT-aligned at an interpolated left edge rather than centred, which is
        // not a change of appearance: a centred line IS a left-aligned line placed at
        // half its own width back from the centre, and saying it that way gives one
        // number to interpolate instead of two incompatible alignments.
        val titleSize =
            MediaLayout.TEXT_SIZE + (MediaPage.TITLE_SIZE - MediaLayout.TEXT_SIZE) * nt
        val artistSize =
            MediaLayout.TEXT_SIZE + (MediaPage.ARTIST_SIZE - MediaLayout.TEXT_SIZE) * nt
        val bandW = nameHomeWidth + (PAGE_TEXT_WIDTH - nameHomeWidth) * nt
        val tBase = nameHomeTitle + (titleBase - nameHomeTitle) * nt
        val aBase = nameHomeArtist + (artistBase - nameHomeArtist) * nt

        extras.textSize = typed(titleSize)
        extras.color = solid(titleTint, 0xFF)
        line(canvas, "page:title", pageTitle, nt, cx, tBase, typed(titleSize), bandW)
        if (m.artist.isNotBlank()) {
            extras.textSize = typed(artistSize)
            extras.color = solid(artistTint, MediaLayout.ARTIST_ALPHA)
            line(canvas, "page:artist", pageArtist, nt, cx, aBase, typed(artistSize), bandW)
        }
        extras = wasPen
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(18f)

        // ---- the transport row, centred ---------------------------------------
        //
        // Its own geometry rather than MediaLayout's, which lays out from the right
        // against a strip. Here the three are a group centred under a record, which is a
        // different arrangement of the same three things.
        val gh = MediaPage.TRANSPORT_H
        val widths = listOf(
            gh * Glyphs.aspect(PanelIcons.PREV, config.theme),
            gh * Glyphs.aspect(PanelIcons.PAUSE, config.theme),
            gh * Glyphs.aspect(PanelIcons.NEXT, config.theme),
        )
        val total = widths.sum() + MediaPage.TRANSPORT_GAP * 2f
        var x = cx - total / 2f
        val top = MediaPage.TRANSPORT_CY - gh / 2f
        val centres = mutableListOf<Float>()

        // THE BUTTONS LEAVE WHEN THE LOCK ARRIVES, on the lock's own drum — down and out
        // through the bottom, the same movement the readout's row makes as the slider
        // takes its place.
        //
        // Covering them was not enough. The slider is opaque and sits over this row, but
        // it is a stadium 70 units tall and these glyphs are centred at 529 on a panel
        // 572 deep, so their bottom edge showed underneath it. A control half-visible
        // beneath the thing that exists to say "you cannot press this" is worse than
        // either state on its own.
        val lockOut = lockSwap(frameNowMs)
        canvas.save()
        if (lockOut > 0.001f) {
            canvas.clipRect(0f, top - gh, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
            canvas.translate(0f, lockOut * (Panel.HEIGHT - top + gh))
        }

        // WHERE THE THREE ACTUALLY ARE THIS FRAME. The arrangement above is where they
        // are GOING; transportHomeX is where the readout's row left them. They travel
        // between the two on the scroll, growing from the row's glyph height to this
        // page's as they go, and they no longer fade — a fade is for something arriving,
        // and nothing arrives here. They were already on the panel.
        val pageCx = floatArrayOf(
            x + widths[0] / 2f,
            x + widths[0] + MediaPage.TRANSPORT_GAP + widths[1] / 2f,
            x + widths.sum() - widths[2] / 2f + MediaPage.TRANSPORT_GAP * 2f,
        )
        val pageCy = top + gh / 2f
        val t = if (transportHomeKnown) paging else 1f
        val bh = transportHomeH + (gh - transportHomeH) * t
        val bcy = transportHomeY + (pageCy - transportHomeY) * t
        val bTop = bcy - bh / 2f
        fun travelled(i: Int) =
            if (!transportHomeKnown) pageCx[i]
            else transportHomeX[i] + (pageCx[i] - transportHomeX[i]) * t

        extras.color = solid(buttonsTint, 0xFF)
        val prevCx = travelled(0)
        val prevX = prevCx - bh * Glyphs.aspect(PanelIcons.PREV, config.theme) / 2f
        glassButton(canvas, prevCx, bcy, bh) { c ->
            extras.color = solid(buttonsTint, 0xFF)
            drawIcon(c, PanelIcons.PREV, prevX, bTop, bh)
        }
        centres += prevCx

        // The play/pause drum again. Same clip-and-slide as the row's.
        val playCx = travelled(1)
        val playX = playCx - bh * Glyphs.aspect(PanelIcons.PAUSE, config.theme) / 2f
        glassButton(canvas, playCx, bcy, bh) { c ->
            c.save()
            c.clipRect(playX, bTop - bh, playX + bh, bTop + bh * 2f)
            drawPlayPause(c, playX, bTop, bh, solid(buttonsTint, 0xFF))
            c.restore()
        }
        centres += playCx

        val nextCx = travelled(2)
        val nextX = nextCx - bh * Glyphs.aspect(PanelIcons.NEXT, config.theme) / 2f
        glassButton(canvas, nextCx, bcy, bh) { c ->
            extras.color = solid(buttonsTint, 0xFF)
            drawIcon(c, PanelIcons.NEXT, nextX, bTop, bh)
        }
        centres += nextCx
        canvas.restore()

        // No clocks along the bottom. Elapsed and total are on the playback ring now,
        // curved at the two ends of the arc that measures them; a second copy pinned to
        // the panel's bottom corners was the same two numbers again, five hundred units
        // from the dial they belong to and from each other.

        // ---- the speaker, riding the head of the volume arc -------------------
        //
        // It travels with the arc and turns with it, so the glyph is the arc's pointer
        // rather than a legend parked beside it — the reading is one object, and where
        // it is IS the value.
        //
        // Which costs it its old job. It used to be the mute button, and the whole lower
        // ring is drawn over the camera glass where there is no digitizer: anywhere the
        // arc goes is somewhere a finger cannot follow. So mute moved to a TAP anywhere
        // in the volume area — drag to set it, tap to silence it — and this is now purely
        // something to look at.
        val isMuted = muted()
        val level = if (isMuted) 0f else volumeLevel()
        // THE CONE IS A GLYPH; THE WAVES ARE DRAWN.
        //
        // It used to be three whole glyphs — no waves, one wave, and the three-wave one
        // above a single threshold at half volume — so the middle of the range had no
        // picture of its own. There is no fourth glyph to reach for: this font's only
        // clean two-wave speaker is Octicons' f485, whose cone is an OUTLINE where every
        // FontAwesome one here is solid, and putting the two side by side on a dial is a
        // mismatch you notice immediately. Clipping a wave off the three-wave glyph was
        // the other attempt, and its arcs merge into one run at the top and bottom rows,
        // so every clip leaves a stub where it cut through them.
        //
        // So the bare cone is the glyph and the waves are arcs, which the panel draws
        // everywhere already — the rings, the ticks, and this glyph's own mute slash.
        // Nothing has to match a typeface, the count is free, and it scales exactly.
        val speaker = PanelIcons.VOLUME_OFF
        val waves = if (isMuted) 0 else MediaPage.volumeWaves(level)
        val ring = rings.work
        // In the RING's frame, not the page's — see the note by drawMediaRings. This
        // orbits a ring that does not drift, so it must not drift either.
        canvas.save()
        canvas.translate(-dx, -dy)
        // OUTSIDE the arc. Inside is the camera lens — there is no display in the hole a
        // ring encircles, so a glyph put there is drawn onto glass.
        //
        // The glyph is CENTRED on its orbit, so half its height comes off the clearance
        // too — missing that is what made a stated gap of ten read as stuck to the ring.
        val orbit = ring.radius + ring.stroke / 2f + MediaPage.MUTE_GAP + MediaPage.MUTE_H / 2f
        // The arc's head, held back to wherever the glyph still fits on the panel.
        //
        // At this size it cannot reach the end. The lower ring is centred 420 down a 572
        // panel and the glyph orbits 178 units out, so at five o'clock its bottom lands
        // twenty units past the edge — it rides the head to about four fifths of the
        // range and then holds while the arc carries on. See MediaPage.speakerLimit,
        // which works that limit out from the sizes rather than stating an angle.
        val head = (MediaPage.VOLUME_ARC_START + MediaPage.VOLUME_ARC_SWEEP * volumeShown)
            .coerceAtMost(MediaPage.speakerLimit(ring.cy, orbit, Panel.HEIGHT.toFloat()))
        val radians = Math.toRadians(head.toDouble())
        val hx = ring.cx + orbit * Math.cos(radians).toFloat()
        val hy = ring.cy + orbit * Math.sin(radians).toFloat()
        val mh = MediaPage.MUTE_H
        val speakerW = mh * speaker.aspect

        extras.color = shade(
            volumeTint,
            ((if (isMuted) MediaLayout.ARTIST_ALPHA else 0xFF) * paging).toInt()
                .coerceIn(0, 255),
        )
        canvas.save()
        // Turned to the arc's own angle, so the speaker points out of the ring wherever
        // it has got to. The glyph's natural direction is +x, which is the angle's own
        // direction, so the rotation IS the angle.
        canvas.rotate(head, hx, hy)

        // THE WAVES ARE WORKED OUT FIRST, because the button is sized from them.
        //
        // Each has its own leg — see the loop below — and the disc swells with the sum of
        // them, so a wave leaving the cone pushes the glass out as it goes. Reading them
        // here rather than in the loop is what lets one number serve both: `ease` is
        // driven by the frame clock and returns the same value twice in a frame, but
        // asking it twice for the same thing is the kind of coupling that quietly stops
        // being true when somebody changes the easing.
        for (i in 1..WAVE_MAX) {
            waveOut[i - 1] = ease("vol:wave:" + i, if (i <= waves) 1f else 0f, WAVE_MS)
        }
        // HOW FAR THE SOUND HAS GOT, measured from the cone's mouth. Not how MANY waves
        // there are — the outermost one is what the bubble has to contain, and a wave is
        // still travelling for the whole of its leg.
        var reach = 0f
        for (i in 1..WAVE_MAX) {
            val out = waveOut[i - 1]
            if (out > 0.01f) reach = maxOf(reach, (WAVE_FIRST + WAVE_STEP * (i - 1)) * out)
        }
        // The far edge of that wave, from the disc's centre: the mouth is offset from the
        // centre by half the cone, and the arc is a stroke with width of its own.
        // OPENS QUICKLY, THEN SETTLES. Sized to exactly contain the outermost wave, the
        // glass met the sound at its edge and read as a bubble straining to hold something
        // — worst at two waves, where the disc reached 1.51 of the glyph's cell and the
        // wave ended at 1.51. Scaling everything up instead fixed the low end and overshot
        // the top, which had been right all along.
        //
        // So the reach is curved rather than scaled. A root gives the most room where the
        // sound has travelled least and none at all at full volume, which lands the three
        // steps where they should be — and because a root of a fraction is always larger
        // than the fraction, the glass still holds the wave at every point in between.
        val fullReach = WAVE_FIRST + WAVE_STEP * (WAVE_MAX - 1)
        val opened =
            if (reach <= 0f) 0f
            else Math.sqrt((reach / fullReach).toDouble()).toFloat() * fullReach
        val soundEdge = speakerW / 2f + opened * mh +
            mh * WAVE_STROKE / 2f + mh * SPEAKER_WAVE_MARGIN

        // A BUTTON, because it is one. It mutes when you tap it, and everything else on
        // this panel that does something when tapped sits on a disc of glass. This was the
        // last control still drawn as a bare mark, which read as a label for the ring
        // rather than as a thing to press.
        //
        // Centred on the orbit point, which is where drawIcon's square cell lands anyway,
        // so the two agree without being told to. The disc is a circle turned about its own
        // centre, so the rotation the speaker rides makes no difference to its shape.
        // SIZED TO HOLD THE SOUND. A fixed swell was the first attempt and it was the
        // wrong quantity: at one wave the disc had grown by a third and the wave had
        // travelled further than that, so the thing the bubble was meant to be showing
        // was outside it. Sized from the wave's own reach it cannot happen — the glass
        // is always big enough for what is inside it, and it grows because the sound does.
        //
        // Never smaller than the glyph's own cell, so a muted speaker is a button the same
        // size as every other button rather than a shrunken one.
        // WHERE THE BUBBLE'S MIDDLE ACTUALLY IS.
        //
        // It was centred on the glyph, which is only right when the glyph is all there is.
        // The waves leave the cone's mouth and travel one way — outward, along the arc —
        // so what the glass has to hold is lopsided, and a bubble centred on the cone grows
        // as much empty space behind the speaker as it does room in front of it.
        //
        // The contents run from the glyph's own left edge to the far side of the outermost
        // wave, so the centre is the middle of THAT and the radius is half of it. Measured
        // along the direction the speaker points, then placed in the panel's coordinates.
        // Plus air all round. Sized to exactly enclose its contents the glass sat on them,
        // and a bubble that meets what it holds at every point reads as shrink-wrap rather
        // than as a vessel. Symmetric, so it does not undo the centring above.
        val need = (soundEdge + mh / 2f) / 2f * SPEAKER_BUBBLE_ROOM
        val shift = (soundEdge - mh / 2f) / 2f
        val bubbleX = hx + Math.cos(radians).toFloat() * shift
        val bubbleY = hy + Math.sin(radians).toFloat() * shift

        drawIcon(
            canvas, speaker,
            hx - speakerW / 2f - (mh - speakerW) / 2f, hy - mh / 2f, mh,
            smooth = true,
        )
        // The waves, concentric on the cone's mouth and clipped to a wedge, so they read
        // as sound leaving the speaker rather than as rings around it.
        run {
            closePaint.style = Paint.Style.STROKE
            closePaint.strokeCap = Paint.Cap.ROUND
            closePaint.strokeWidth = mh * WAVE_STROKE
            val originX = hx + speakerW / 2f
            for (i in 1..WAVE_MAX) {
                // A WAVE LEAVES THE CONE AND TRAVELS OUT, rather than appearing where it
                // will end up. That is what sound does, and it is also what makes a
                // change of one step legible: a wave arriving at full radius is a shape
                // switching on somewhere in the corner of your eye, where one moving
                // outward from the speaker's mouth reads as the speaker doing something.
                //
                // Each has its own leg, so going from one wave to three sends two out
                // together from where they belong rather than as one group. Turning down
                // runs the same journey backwards, into the cone.
                val out = waveOut[i - 1]
                if (out <= 0.01f) continue
                // Radius from the cone's mouth outward. Alpha with it, so a wave that has
                // barely left is not a hard dot sitting on the speaker's lip.
                val r = mh * (WAVE_FIRST + WAVE_STEP * (i - 1)) * out
                closePaint.color = (extras.color and 0x00FFFFFF) or
                    ((((extras.color ushr 24) and 0xFF) * out).toInt()
                        .coerceIn(0, 255) shl 24)
                scratch.set(originX - r, hy - r, originX + r, hy + r)
                canvas.drawArc(scratch, -WAVE_SPREAD / 2f, WAVE_SPREAD, false, closePaint)
            }
            closePaint.strokeWidth = 0f
        }
        if (isMuted) {
            // TWO strokes: a wider one in the panel's own background, then the slash
            // itself inside it. The gap is what makes the line read as a cut THROUGH the
            // speaker rather than a wire laid across it — the same trick the close
            // button's X uses to look like missing material.
            closePaint.style = Paint.Style.STROKE
            closePaint.strokeCap = Paint.Cap.ROUND
            val x0 = hx - speakerW / 2f - MUTE_SLASH
            val y0 = hy + mh / 2f + MUTE_SLASH
            val x1 = hx + speakerW / 2f + MUTE_SLASH
            val y1 = hy - mh / 2f - MUTE_SLASH
            closePaint.strokeWidth = MUTE_SLASH * 3f
            closePaint.color = colorFor("bg", config.background or (0xFF shl 24))
            canvas.drawLine(x0, y0, x1, y1, closePaint)
            closePaint.strokeWidth = MUTE_SLASH
            closePaint.color = extras.color
            canvas.drawLine(x0, y0, x1, y1, closePaint)
        }
        canvas.restore()

        // THE BUBBLE, OUTSIDE THE ROTATION. A circle does not need turning, and turning it
        // costs something real: a pane is noted by mapping its square through the canvas's
        // matrix, and the bounding box of a rotated square is up to half again as wide as
        // the square. That was invisible while the bubble sat on the rotation's own pivot;
        // centred anywhere else it would swing the glass off the speaker and breathe with
        // the angle. Placed unrotated, it is simply a circle where the circle belongs.
        // ON THE SCROLL, like the transport it sits beside. The speaker belongs to the
        // media page and was the one control still switching on when the page arrived
        // rather than coming in with it.
        glassButton(
            canvas, bubbleX, bubbleY, mh,
            discH = maxOf(mh, need / DISC_RADIUS),
            alpha = paging,
        ) { }
        canvas.restore()

        // Targets, and only once the page has arrived — the same rule the row follows.
        // A button that can be pressed while it is still fading in is a button in a place
        // it does not yet occupy.
        // And their targets go with them, from the first frame of the movement rather
        // than the last. A glyph on its way off the panel must not still answer.
        if (paging >= 0.999f && lockOut <= 0.001f) {
            mediaStripPage = mediaPage
            mediaStrip = android.graphics.RectF(
                centres.first() - MediaPage.TRANSPORT_GAP + dx, top + dy,
                centres.last() + MediaPage.TRANSPORT_GAP + dx, top + gh + dy,
            )
            mediaCentres = centres.map { it + dx }
            // The volume is a full-height strip down the right edge, and the position
            // takes the open area to its left. They swapped places: the volume used to
            // have the whole area and the position had nothing, which put the wide
            // horizontal region on the control with no width to it and left a timeline
            // with nowhere to be dragged.
            //
            // FULL HEIGHT, deliberately, and it is the one target here that ignores the
            // notification push. There is no edge to find on the back of a phone, so the
            // strip runs the whole way and spends its range over the middle 70% — see
            // MediaPage.stripFraction. Starting it below a card would move the volume's
            // ends every time a notification arrived.
            volumeBar = android.graphics.RectF(
                MediaPage.volumeStripLeft(Panel.WIDTH.toFloat()) + dx, dy,
                Panel.WIDTH + dx, Panel.HEIGHT + dy,
            )
            // The scrub area starts below whatever a notification is occupying, so a drag
            // meant for the position cannot begin on a card.
            scrubBar = android.graphics.RectF(
                Panel.CUTOUT_RIGHT + dx, notice + dy,
                MediaPage.volumeStripLeft(Panel.WIDTH.toFloat()) + dx,
                MediaPage.dragAreaBottom() + dy,
            )
            // Mute is a BUTTON again, not the whole area. Tap-anywhere-to-mute meant
            // every stray touch on two thirds of the page silenced the music, which is
            // the one thing on this panel you would not want to happen by accident.
            //
            // It sits just clear of the cutout at the speaker's own height, because the
            // speaker itself is over camera glass with no digitizer behind it. Tracking
            // the glyph's height is what keeps the two associated when they cannot share
            // a position.
            // NO drift correction on this one. `hy` comes from the ring's frame, which
            // is the view's frame — the rings do not drift — so subtracting the drift
            // again would walk the target away from the glyph it belongs to, in the
            // opposite direction to the bug it was meant to fix.
            muteButton = android.graphics.RectF(
                Panel.CUTOUT_RIGHT.toFloat(),
                hy - MediaPage.MUTE_TARGET_H / 2f,
                Panel.CUTOUT_RIGHT + MediaPage.MUTE_TARGET_W,
                hy + MediaPage.MUTE_TARGET_H / 2f,
            )

        } else {
            volumeBar = null
            scrubBar = null
            muteButton = null
        }
        if (m.playing) animating = true
    }

    /**
     * The two lens rings, reporting on the music instead of on metrics.
     *
     * The best thing about this page is that it did not need to invent anything: there
     * are already two rings on this panel, drawn concentric with the phone's actual
     * camera lenses, and on this page they had nothing to say. So the top one becomes the
     * playback position and the bottom one becomes the volume — two dials, on the two
     * pieces of hardware that look like dials.
     *
     * They CROSS-FADE with the metrics rings rather than replacing them: same centres, same
     * radius, same stroke, one fading out as the other fades in. The circle never moves,
     * which is the whole reason the metrics rings were made to fade in the first place.
     */
    private fun drawMediaRings(
        canvas: Canvas,
        rings: PanelGeometry,
        paging: Float,
        tint: Int,
        /** The volume ring's colour; [tint] is the playback ring's. */
        volumeTint: Int,
        /** The eased volume the arc is drawn at, so its label reads the same number. */
        volumeShown: Float,
    ) {
        val m = media ?: departing ?: return
        val alpha = (255 * paging).toInt().coerceIn(0, 255)
        if (alpha <= 0) return

        val elapsed = m.elapsed(SystemClock.elapsedRealtime())

        // Where each arc starts and stops. Drawn under the labels and over nothing, so a
        // volume at zero still shows its two ends and a track at the beginning still
        // shows how far it has to run.
        tick(canvas, rings.personal, MediaPage.PLAYBACK_ARC_START, tint, alpha)
        tick(canvas, rings.personal, MediaPage.PLAYBACK_ARC_END, tint, alpha)
        tick(canvas, rings.work, MediaPage.VOLUME_ARC_START, volumeTint, alpha)
        tick(
            canvas, rings.work,
            MediaPage.VOLUME_ARC_START + MediaPage.VOLUME_ARC_SWEEP, volumeTint, alpha,
        )

        // The rings themselves are drawn with the readout's, sweeping from the metrics
        // reading to this one — see drawRing's blend. What is left here is what could not
        // travel: text, which cannot tween from one string to another, so it fades in.
        //
        // The labels, curved inside their rings. Remaining time rather than elapsed:
        // elapsed is already the arc's own length, and a number that repeats the shape
        // beside it is a number saying nothing.
        extras.textSize = typed(MediaPage.LABEL_SIZE)
        extras.textAlign = Paint.Align.CENTER
        extras.color = (tint and 0x00FFFFFF) or
            ((MediaLayout.ARTIST_ALPHA * paging).toInt().coerceIn(0, 255) shl 24)
        // How far in where the arc used to start, how long it runs where it used to end.
        // The arc has been turned half an hour out from under them — see
        // MediaPage.PLAYBACK_ROTATE — so each label sits in the gap that opened just
        // before its own mark. Two readings, and
        // no third: a remaining-time counter sat between them for a while and it was the
        // same fact a third way — the arc already shows how much is left, as a shape.
        //
        // They face opposite ways because of where they are. Text stands perpendicular to
        // its path, so tops-outward reads correctly around the upper half and tops-inward
        // around the lower — at five o'clock, outward would have the total reading down
        // and to the left.
        // The clock reads WHERE THE DIAL IS, not where the player is, whenever the two
        // disagree — which is the whole of a scrub and the moment after one. A dial that
        // followed the finger while the number beside it stayed put would be two answers
        // to the same question, and the number is the one you scrub by.
        val held = scrubTo ?: seekedTo
        val shownElapsed =
            if (held != null && m.durationMs > 0L) (held * m.durationMs).toLong()
            else elapsed
        val labelColor = extras.color

        // OVER THE GLASS, NOT UNDER IT.
        //
        // These belong to the rings, and the rings are bands of glass now, held back to
        // the overlay pass so they can bend the finished panel. A label drawn here in the
        // scene therefore ends up UNDER a lens — and a time read through a lens is a
        // texture rather than a reading.
        //
        // So it goes one step later, with the paint set inside rather than outside: by the
        // time this runs, `extras` has been through half the panel.
        val labels = { c: Canvas ->
            extras.textSize = typed(MediaPage.LABEL_SIZE)
            extras.textAlign = Paint.Align.CENTER
            extras.color = labelColor
            curvedRolling(
                c, "dial:elapsed", MediaPage.clock(shownElapsed), rings.personal,
                centreDeg = MediaPage.ELAPSED_AT, outward = true,
                animate = scrubTo == null,
            )
            if (m.durationMs > 0L) {
                curvedRolling(
                    c, "dial:total", MediaPage.clock(m.durationMs), rings.personal,
                    centreDeg = MediaPage.TOTAL_AT, outward = false,
                )
            }
            // Bottom-left of its ring rather than over the top of it. Outside at twelve
            // o'clock lands in the twenty units between the two rings, which is not
            // enough, and any further out is inside the ring above. Down here there is
            // open panel. VOLUME with its reading attached, so the percentage rolls in the
            // same wheel as everything else and the word acts as its unit.
            extras.color = (volumeTint and 0x00FFFFFF) or (labelColor and 0xFF000000.toInt())
            curvedRolling(
                c, "dial:volume",
                MediaPage.VOLUME_LABEL + " " + Math.round(volumeShown * 100f) + "%",
                rings.work, centreDeg = 135f, outward = false,
            )
            extras.textAlign = Paint.Align.LEFT
            extras.textSize = typed(18f)
        }
        if (!deferOver(canvas, labels)) labels(canvas)
    }

    /**
     * Text that turns over when it changes, like the notification strip's drum.
     *
     * ONLY when it actually changes, and only when the change is worth showing. A track
     * ending and the next one starting replaces four things at once — title, artist,
     * elapsed, total — and any of them may be identical across that change: two tracks
     * from the same album share an artist, two tracks of the same length share a total.
     * Rolling a value to itself is a flicker that says something happened when nothing
     * did, so each field decides for itself.
     *
     * [animate] false updates the text with no movement at all. That is what the running
     * clock uses for its ordinary tick: a second passing is not news, and a wheel turning
     * once a second would be the most distracting thing on the panel.
     *
     * Position only, nothing fades — see drawNotice. A drum's rows do not become
     * transparent as they turn, they pass the edge and are gone.
     */
    private fun rolling(
        canvas: Canvas,
        key: String,
        text: String,
        x: Float,
        baseline: Float,
        clip: android.graphics.RectF,
        /** The column a line may scroll inside, or 0 to cut it short instead. */
        width: Float = 0f,
        animate: Boolean = true,
        fitTravelT: Float? = null,
        fitCenterX: Float = clip.centerX(),
    ) {
        val state = rolls[key] ?: run {
            if (rolls.size > 64) {
                rolls.entries.removeIf { it.value.leaving == null && it.key.startsWith("aod-badge-n:") }
            }
            Roll(text).also { rolls[key] = it }
        }
        if (text != state.shown) {
            // A first sighting is not a change. getOrPut has already seeded `shown` with
            // the text, so this only fires for a genuine replacement.
            state.leaving = if (animate) state.shown else null
            state.at = if (animate) frameNowMs else 0L
            state.shown = text
            // ORIGINAL's clock rolls through here: a frozen always-on page thaws for it
            if (animate) clockRollUntil = maxOf(clockRollUntil, frameNowMs + WHEEL_MS.toLong())
        }
        val rawTurn =
            if (state.at == 0L) 1f
            else ((frameNowMs - state.at) / WHEEL_MS).coerceIn(0f, 1f)
        if (rawTurn >= 1f) {
            state.leaving = null
            state.at = 0L
        } else {
            animating = true
        }
        val turn = Tween.hyperOsEaseOut(rawTurn)

        val height = clip.height()
        canvas.save()
        canvas.clipRect(clip)
        // Each row of the wheel can itself be scrolling. The two clips nest: this one
        // is the line's band, the marquee's is the text column, and a long title being
        // replaced by another long title needs both at once.
        state.leaving?.let { line(canvas, it, x, baseline + turn * height, width, clip, fitTravelT, fitCenterX) }
        line(canvas, state.shown, x, baseline - (1f - turn) * height, width, clip, fitTravelT, fitCenterX)
        canvas.restore()
    }

    /** One line: drawn plainly if it fits, scrolled if it does not. */
    private fun line(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        width: Float,
        band: android.graphics.RectF,
        fitTravelT: Float? = null,
        fitCenterX: Float = band.centerX(),
    ) {
        val measured = extras.measureText(text)
        if (fitTravelT != null && width > 0f) {
            val wasAlign = extras.textAlign
            if (measured <= width) {
                extras.textAlign = Paint.Align.CENTER
                val fromCx = nameHomeLeft + measured / 2f
                val cx = fromCx + (fitCenterX - fromCx) * fitTravelT
                canvas.drawText(text, cx, baseline, extras)
            } else {
                extras.textAlign = Paint.Align.LEFT
                marquee(canvas, text, band.left, baseline, width, band)
            }
            extras.textAlign = wasAlign
            return
        }
        if (width <= 0f || measured <= width) {
            canvas.drawText(text, x, baseline, extras)
        } else {
            marquee(canvas, text, x, baseline, width, band)
        }
    }

    /** One rolling field: what is shown, what is leaving, and when it started. */
    private class Roll(var shown: String, var leaving: String? = null, var at: Long = 0L)

    private val rolls = mutableMapOf<String, Roll>()

    /** The last whole second the elapsed clock showed, so an ordinary tick can be told
     *  from a jump. -1 until the first draw, which is neither. */
    private var lastElapsedSeconds = -1L

    /**
     * The band a line of text occupies, for a wheel to turn inside.
     *
     * Generous on width — a rolling replacement can be wider than the text it replaces,
     * and a clip cut to the outgoing string would shave the incoming one.
     */
    /**
     * One line of the track's name, wherever along its travel it happens to be.
     *
     * ANCHORED THE WAY EACH END ANCHORS IT, and getting this wrong is what made the name
     * shift about while it changed. A line that FITS is centred — which is what the media
     * page has always done, and it matters for more than symmetry: the wheel draws the
     * outgoing title and the incoming one at the same moment, and centring puts each on
     * its own middle. Pinning them to a left edge computed from the incoming string's
     * width drags the outgoing one sideways as the card grows, which is a layout shift
     * with nothing behind it. A line that does NOT fit is left-aligned at the band's
     * edge, because a marquee has to start somewhere definite.
     *
     * [t] runs 0 at the readout's row to 1 here. At 1 this is exactly what the page drew
     * before there was any travel at all.
     */
    private fun line(
        canvas: Canvas,
        key: String,
        text: String,
        t: Float,
        cx: Float,
        baseline: Float,
        size: Float,
        width: Float,
    ) {
        val bandLeft = nameHomeLeft + ((cx - width / 2f) - nameHomeLeft) * t
        rolling(
            canvas, key, text, bandLeft, baseline,
            android.graphics.RectF(
                bandLeft, baseline - size, bandLeft + width, baseline + size * 0.35f,
            ),
            width = width,
            fitTravelT = t,
            fitCenterX = cx,
        )
    }

    /**
     * The play/pause drum: one glyph leaves as the other arrives.
     *
     * Slides AND fades, which is the one place on this panel where both happen at once
     * and the exception is deliberate. The notification wheel is a window onto a drum and
     * its rows do not become transparent as they turn — they pass the edge and are gone,
     * and fading them would break the illusion that there is a physical thing behind the
     * opening. This is a single glyph on open panel with no window to pass out of, so a
     * slide alone reads as the icon jumping rather than changing.
     *
     * The two are cross-faded rather than fading out and then in: at the halfway point
     * both are half strength, which keeps the total ink roughly constant instead of
     * blinking dark in the middle of every press.
     */
    private fun drawPlayPause(canvas: Canvas, x: Float, top: Float, h: Float, tint: Int) {
        val turn = playSwap(frameNowMs)
        fun at(alpha: Float) =
            (tint and 0x00FFFFFF) or
                ((((tint ushr 24) and 0xFF) * alpha).toInt().coerceIn(0, 255) shl 24)
        if (turn < 0.999f) {
            extras.color = at(1f - turn)
            drawIcon(canvas, PanelIcons.PLAY, x, top + turn * h, h)
        }
        if (turn > 0.001f) {
            extras.color = at(turn)
            drawIcon(canvas, PanelIcons.PAUSE, x, top - (1f - turn) * h, h)
        }
        extras.color = tint
    }

    /**
     * A short stub of ring at [deg], marking one end of an arc's travel.
     *
     * A hairline pointing straight out of the ring, in the arc's own colour.
     *
     * PERPENDICULAR, which is the whole difference. Drawn along the ring — as this was
     * twice — the mark is an arc of the same circle as the reading, in the same colour,
     * and reads as a piece of arc already filled in. Crossing the scale rather than lying
     * on it is what a mark on a dial has always looked like.
     */
    private fun tick(
        canvas: Canvas,
        g: RingGeometry,
        deg: Float,
        tint: Int,
        alpha: Int,
    ) {
        arc.strokeWidth = MediaPage.TICK_STROKE
        arc.color = tint
        arc.alpha = alpha
        // A line straight out of the ring, starting just clear of its edge.
        val inner = g.radius + g.stroke / 2f + MediaPage.TICK_GAP
        val outer = inner + MediaPage.TICK_LEN
        val radians = Math.toRadians(deg.toDouble())
        val cos = Math.cos(radians).toFloat()
        val sin = Math.sin(radians).toFloat()
        canvas.drawLine(
            g.cx + inner * cos, g.cy + inner * sin,
            g.cx + outer * cos, g.cy + outer * sin,
            arc,
        )
        arc.alpha = 255
    }

    /**
     * A curved label whose characters roll individually when they change.
     *
     * One clock ticking from 1:21 to 1:22 should move ONE digit. Rolling the whole string
     * makes a change of one second look like a change of track, which on a panel read out
     * of the corner of an eye is the difference between "time is passing" and "something
     * happened".
     *
     * Each character is drawn with the canvas TURNED so that character stands upright
     * above the ring's centre — after which it is ordinary straight text with a
     * rectangular clip, and the wheel is the same one the flat labels use. Bending each
     * glyph along a path instead would mean clipping to an annular sector per character,
     * which is a lot of geometry to arrive at the same picture.
     *
     * Monospaced, so the angular step is one advance divided by the radius and every
     * character's place is arithmetic. [outward] flips the direction of travel, because
     * left-to-right runs with increasing angle above the ring and against it below.
     */
    private fun curvedRolling(
        canvas: Canvas,
        key: String,
        text: String,
        g: RingGeometry,
        centreDeg: Float,
        outward: Boolean,
        /**
         * False while a value is being DRAGGED. The wheel says "this turned over on its
         * own"; under a finger the digits are being moved by hand, and rolling each one
         * as it passes turns a scrub into a blur of tumbling numerals.
         */
        animate: Boolean = true,
    ) {
        if (text.isEmpty()) return
        val radius = MediaPage.labelRadius(g.radius, g.stroke, outward)
        val advance = extras.measureText("0")
        val step = Math.toDegrees((advance / radius).toDouble()).toFloat()
        val size = extras.textSize
        val previous = extras.textAlign
        extras.textAlign = Paint.Align.CENTER
        extras.style = Paint.Style.FILL_AND_STROKE
        extras.strokeWidth = MediaPage.LABEL_WEIGHT

        for (i in text.indices) {
            val fromMiddle = (i - (text.length - 1) / 2f) * step
            val deg = if (outward) centreDeg + fromMiddle else centreDeg - fromMiddle
            canvas.save()
            // Turn the canvas so this character stands upright directly above (or below)
            // the centre, then everything below is flat text.
            canvas.rotate(if (outward) deg + 90f else deg - 90f, g.cx, g.cy)
            val x = g.cx
            // The baseline sits EXACTLY on the label radius, as it does when the whole
            // string is bent along a path. Half the text size was being added here and
            // nowhere else, which pushed the outward labels down onto the ring and the
            // inward ones out past it — the same label at two different distances
            // depending on which way up it was, which is what read as bad alignment.
            val baseline = if (outward) g.cy - radius else g.cy + radius
            rolling(
                canvas, key + ":" + i, text[i].toString(), x, baseline,
                android.graphics.RectF(
                    x - advance, baseline - size, x + advance, baseline + size * 0.35f,
                ),
                animate = animate,
            )
            canvas.restore()
        }

        extras.style = Paint.Style.FILL
        extras.strokeWidth = 0f
        extras.textAlign = previous
    }

    /**
     * A label bent around a ring, centred on [centreDeg].
     *
     * [outward] chooses which way up the glyphs stand: true points their tops away from
     * the ring's centre, which is what reads correctly anywhere on the upper half; false
     * points them inward, which is what reads correctly underneath. Text stands
     * perpendicular to the way its path travels, so the two cases are the same arc swept
     * in opposite directions — and getting that backwards is exactly what put an earlier
     * version of these labels on the right-hand edge of their rings, reading vertically.
     *
     * The radius is OUTSIDE the ring, always. Inside is the camera lens the ring is
     * drawn around, and there is no display there — labels put inside rendered into the
     * framebuffer and onto a piece of glass.
     *
     * The arc is built to FIT the text rather than the text positioned along a
     * half-circle. Passing a long path and centring with drawTextOnPath's hOffset is the
     * obvious way and the offset is measured along the curve, which is a way to be wrong
     * quietly. An arc whose sweep is the text's own angular width starts and ends exactly
     * where the text does, so the offset is zero and there is nothing left to get wrong.
     */
    private fun curved(
        canvas: Canvas,
        text: String,
        g: RingGeometry,
        centreDeg: Float,
        outward: Boolean,
    ) = curvedOn(
        canvas, text, g.cx, g.cy,
        MediaPage.labelRadius(g.radius, g.stroke, outward), centreDeg, outward,
    )

    /**
     * Text bent along any circle, rather than around a ring's label orbit.
     *
     * The same drawing the ring labels use, with the circle handed in — because the
     * lyrics are concentric with the RECORD, which moves and changes size, and nothing
     * about bending a string along an arc cares which circle it is.
     */
    private fun curvedOn(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        radius: Float,
        centreDeg: Float,
        outward: Boolean,
    ) {
        val width = extras.measureText(text)
        // What the text subtends at this radius. Android's angles are degrees, clockwise
        // from three o'clock.
        val span = Math.toDegrees((width / radius).toDouble()).toFloat()
        scratch.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val path = android.graphics.Path().apply {
            if (outward) {
                addArc(scratch, centreDeg - span / 2f, span)
            } else {
                addArc(scratch, centreDeg + span / 2f, -span)
            }
        }
        // Thickened with a stroke over the fill. Restored immediately: `extras` is shared
        // with the clock, the battery, the media row and the transport glyphs, and a
        // paint left in FILL_AND_STROKE would quietly embolden all of them.
        extras.style = Paint.Style.FILL_AND_STROKE
        extras.strokeWidth = MediaPage.LABEL_WEIGHT
        canvas.drawTextOnPath(text, path, 0f, 0f, extras)
        extras.style = Paint.Style.FILL
        extras.strokeWidth = 0f
    }

    /**
     * The words, curved around the record.
     *
     * The line being sung sits against the disc; the one coming next waits dimmed outside
     * it. When the song moves on the outer line travels INWARD and brightens while the old
     * one sinks toward the record and fades — so the change has a direction, and what
     * arrives is the thing you were already reading ahead of. A cross-fade in place would
     * deliver the same words and none of that.
     *
     * Drawn INSIDE the drift, with the record — which is the opposite of the rule for
     * everything else bent around a circle here, and for the same underlying reason. The
     * ring labels are held still because the rings are held still, being concentric with
     * physical lenses. The record has no hardware to stay aligned with and IS a burn-in
     * target, so it drifts; words wrapped around it have to drift with it or they would
     * swim against the thing they are wrapped around.
     */
    private fun drawLyrics(
        canvas: Canvas,
        disc: MediaLayout.Disc,
        paging: Float,
        notice: Float,
        tint: Int,
    ) {
        if (lyrics.isEmpty) return
        val fade = lyricFade(paging, notice)
        if (fade <= 0.004f) return
        val m = media ?: return
        // The sung position, not the dial's. While a scrub is in flight the dial is a
        // proposal and the music has not moved — showing the words for a place nobody is
        // listening to would be the panel narrating a gesture rather than a song.
        //
        // FROZEN while the block is leaving. On the way out these words belong to a song
        // that has ended, and running the new track's clock against the old sheet would
        // have them promoting through someone else's verses as they faded.
        if (lyricsOn) {
            val at = lyrics.indexAt(m.elapsed(SystemClock.elapsedRealtime()))
            if (at != lyricLine) {
                lyricFrom = lyricLine
                lyricLine = at
                lyricAt = frameNowMs
            }
        }
        val t = LyricsRing.promotion(lyricFrom, lyricLine, (frameNowMs - lyricAt).toFloat())
        if (t < 1f) animating = true

        val eased = Tween.easeInOut(t)
        val previous = extras.textSize
        val was = extras.textAlign
        extras.textAlign = Paint.Align.CENTER

        // A curve is what you do to text that has to follow the edge of a record. A
        // square cover has no edge to follow, so under that style the lines are straight —
        // bending them anyway would be decoration borrowed from a shape that is not there.
        //
        // The two share everything else: the same band, the same pair of lines, the same
        // promotion. Only the path differs, and "further from the cover" means a larger
        // radius in one and a higher baseline in the other.
        val curved = config.mediaArt == MediaArt.VINYL
        val now = if (curved) LyricsRing.currentRadius(disc.radius)
            else LyricsRing.rowBaseline(disc.cy - disc.radius)
        val next = if (curved) LyricsRing.nextRadius(disc.radius)
            else LyricsRing.rowNextBaseline(disc.cy - disc.radius)
        // Leaving means sinking toward the cover, which is inward on a circle and downward
        // on a page — the same gesture, opposite signs.
        val exit = if (curved) -LyricsRing.EXIT_DROP else LyricsRing.EXIT_DROP

        fun place(text: String, at: Float, alpha: Int) {
            if (curved) drawLyricArc(canvas, text, disc, at, tint, alpha)
            else drawLyricRow(canvas, text, disc, at, tint, alpha)
        }

        // The line on its way out: from where it was sung, toward the cover, fading. Only
        // during a promotion — a settled line has no predecessor still on screen.
        if (t < 1f) {
            lyrics.lineAt(lyricFrom)?.let {
                place(it, now + exit * eased, ((1f - eased) * 255f * fade).toInt())
            }
        }
        // The line being sung, arriving from where it waited.
        lyrics.lineAt(lyricLine)?.let {
            place(
                it, next + (now - next) * eased,
                ((LyricsRing.NEXT_ALPHA +
                    (255 - LyricsRing.NEXT_ALPHA) * eased) * fade).toInt(),
            )
        }
        // And the one after it, taking its place as the promotion finishes.
        lyrics.lineAt(lyricLine + 1)?.let {
            place(it, next, (LyricsRing.NEXT_ALPHA * eased * fade).toInt())
        }

        extras.textSize = previous
        extras.textAlign = was
    }

    /**
     * The departing record's words, going out with it.
     *
     * Only ever drawn around the disc that is LEAVING, and only while it is leaving. The
     * lines are the ones that were up when the track changed — frozen, because they are
     * about a song that has ended and running its clock on would have them promoting
     * through verses nobody is listening to.
     */
    private fun drawLeavingLyrics(
        canvas: Canvas,
        disc: MediaLayout.Disc,
        fade: Float,
        paging: Float,
        tint: Int,
    ) {
        if (swapLyrics.isEmpty || fade <= 0.01f || paging <= 0.001f) return
        val a = (fade * paging).coerceIn(0f, 1f)
        val curved = config.mediaArt == MediaArt.VINYL
        val now = if (curved) LyricsRing.currentRadius(disc.radius)
            else LyricsRing.rowBaseline(disc.cy - disc.radius)
        val next = if (curved) LyricsRing.nextRadius(disc.radius)
            else LyricsRing.rowNextBaseline(disc.cy - disc.radius)
        val was = extras.textAlign
        val size = extras.textSize
        extras.textAlign = Paint.Align.CENTER
        fun place(text: String, at: Float, alpha: Int) {
            if (curved) drawLyricArc(canvas, text, disc, at, tint, alpha)
            else drawLyricRow(canvas, text, disc, at, tint, alpha)
        }
        swapLyrics.lineAt(swapLyricLine)?.let { place(it, now, (255 * a).toInt()) }
        swapLyrics.lineAt(swapLyricLine + 1)
            ?.let { place(it, next, (LyricsRing.NEXT_ALPHA * a).toInt()) }
        extras.textSize = size
        extras.textAlign = was
    }

    /** One line, bent along its arc. Blank entries draw nothing — see Lrc. */
    private fun drawLyricArc(
        canvas: Canvas,
        text: String,
        disc: MediaLayout.Disc,
        radius: Float,
        tint: Int,
        alpha: Int,
    ) {
        if (text.isBlank() || alpha <= 2 || radius <= 1f) return
        val fitted = LyricsRing.fit(text, radius) { size ->
            extras.textSize = size
            extras.measureText("0")
        }
        extras.textSize = fitted.size
        extras.color = (tint and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
        // Tops outward, which is the only way round that reads over the top of a circle.
        curvedOn(
            canvas, fitted.text, disc.cx, disc.cy, radius,
            LyricsRing.CENTRE_DEG, outward = true,
        )
    }

    /**
     * One line, straight, centred over a square cover.
     *
     * No stroke thickening, unlike the curved form and the ring labels. That weight exists
     * because bent, anti-aliased type sitting over camera glass at the edge of the display
     * is the least favourable place type can be. A horizontal line in the middle of open
     * panel is the most favourable, and thickening it there would just make it look heavy.
     */
    private fun drawLyricRow(
        canvas: Canvas,
        text: String,
        disc: MediaLayout.Disc,
        baseline: Float,
        tint: Int,
        alpha: Int,
    ) {
        if (text.isBlank() || alpha <= 2) return
        val room = LyricsRing.straightRoom(
            disc.cx, Panel.CUTOUT_RIGHT.toFloat(), Panel.WIDTH.toFloat(),
        )
        val fitted = LyricsRing.fitTo(text, room) { size ->
            extras.textSize = size
            extras.measureText("0")
        }
        extras.textSize = fitted.size
        extras.color = (tint and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
        canvas.drawText(fitted.text, disc.cx, baseline, extras)
    }

    /**
     * The bitmap belonging to a particular track.
     *
     * There is ONE cover file, and by the time a change is being animated the new track
     * has already overwritten it — so a cover that is not the current one comes from the
     * bitmap the panel decoded before and deliberately did not release. See coverArt.
     */
    private fun sleeveArt(sleeve: Media): android.graphics.Bitmap? =
        if (sleeve === swapFrom) swapCover else coverArt(sleeve.artPath)

    /** The artwork the outgoing cover keeps while it leaves. */
    private var swapCover: android.graphics.Bitmap? = null

    /** Two discs, blended. */
    private fun lerpDisc(a: MediaLayout.Disc, b: MediaLayout.Disc, t: Float) =
        MediaLayout.Disc(
            a.cx + (b.cx - a.cx) * t,
            a.cy + (b.cy - a.cy) * t,
            a.radius + (b.radius - a.radius) * t,
        )

    /**
     * Where the record is, between its two pages.
     *
     * One disc, two destinations, interpolated. It is not two records cross-fading, and
     * that is the point of the gesture: the object stays put under your finger while the
     * readout slides off over the top of it, then settles into the middle of a page that
     * is about the music. Cross-fading would make it a slide transition between screens,
     * which is a different and much cheaper effect.
     */
    private fun discAt(paging: Float, notice: Float): MediaLayout.Disc {
        // Where the cover sits on the READOUT page, which is the one thing the two styles
        // genuinely differ about. The record is a panel-height object behind everything;
        // the square is the row's own thumbnail, tucked in the corner beside the track
        // name. Both then travel to the same place on the media page — which is what lets
        // one piece of arithmetic carry either of them.
        val readout =
            if (config.mediaArt == MediaArt.VINYL) {
                MediaLayout.vinyl(
                    Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
                    Panel.CUTOUT_RIGHT.toFloat(),
                )
            } else {
                val half = MARK_H / 2f
                MediaLayout.Disc(
                    cx = CONTENT_EDGE + half,
                    cy = Panel.HEIGHT - MARK_BOTTOM - half,
                    radius = half,
                )
            }
        if (paging <= 0.001f) return readout
        val (contentLeft, topEdge, bottomEdge) = resolvedAodEdges()
        aodContentLeft = contentLeft
        val cx = MediaPage.centreX(Panel.WIDTH.toFloat(), contentLeft)
        // The page's disc is sized against whatever the notice has left, so a strip
        // arriving shrinks the record rather than moving anything. Lyrics claim their
        // band the same way and by the same mechanism — the record already knows how to
        // be smaller when something is above it, so two things above it simply shrink it
        // twice and neither needs to know about the other.
        val cardExtraPad = if (config.theme.isGlass || config.theme.isModernFlat) TRACK_PAD_Y else 0f
        val lockBottomShift = maxOf(
            0f,
            (MediaPage.STACK_TOP - MediaPage.DISC_GAP) -
                (MediaPage.TITLE_BASELINE - lockLift() - typed(MediaPage.TITLE_SIZE) - cardExtraPad - 6f),
        )
        val (pageCy, pageRadius) = MediaPage.disc(notice + lyricBand(notice), bottomShift = lockBottomShift)
        return MediaLayout.Disc(
            cx = readout.cx + (cx - readout.cx) * paging,
            cy = readout.cy + (pageCy - readout.cy) * paging,
            radius = readout.radius + (pageRadius - readout.radius) * paging,
        )
    }

    /**
     * Whether there is a second page to scroll to.
     *
     * Under EITHER cover style. It was the record's page at first, on the reasoning that
     * a square cover gives nothing to carry across the transition — which turned out to
     * be wrong: the row's thumbnail is an object, it simply travels rather than spins.
     *
     * With nothing playing there is no page, though. There would be nothing for it to be
     * a page about, and a panel that scrolls to a blank record player is a panel that
     * appears to have broken.
     */
    private fun mediaPageAvailable(): Boolean =
        // NOT gated on the lock, though it was at first. Taking the page away walked the
        // panel back to the readout, which is a page change nobody asked for — and worse,
        // it is one the panel cannot undo: the saved page is restored once per process,
        // so unlocking left you on the readout having been put there by a notification.
        // The lock does not need it. Input is refused wherever you are standing and the
        // slider is drawn over both pages, so the page you were on is simply still the
        // page you are on when you get back.
        config.showMedia &&
            // The GATE, not `media`, so a skip does not take the page away and bring it
            // back underneath someone who is standing on it.
            (media != null || presenceGate.shown)

    /**
     * Where the record has turned to, in degrees.
     *
     * DERIVED FROM THE POSITION IN THE TRACK, at one revolution per [SPIN_MS] of music,
     * rather than accumulated off the wall clock. The angle is then a picture of where
     * the track is rather than of how long the panel has been awake, and three separate
     * behaviours stop needing code of their own:
     *
     *  - It stops on pause, because the position stops.
     *  - It turns UNDER A SCRUB, forward or backward, because it reads the same eased
     *    follower the dial does, and that follower is pinned to the finger while a drag
     *    is in flight.
     *  - It SPINS BACK when a scrub is abandoned outside the area, because the follower
     *    eases back to the true position and the record simply follows it there.
     *
     * The follower is one frame stale here — the record is drawn before this frame's
     * reading is worked out — which at sixteen milliseconds is a third of a degree.
     *
     * A track with NO TIMELINE has no position to derive from: a live stream, a radio
     * session. Those keep the old accumulating spin, so the record still reads as
     * running rather than as stopped.
     */
    private fun vinylAngle(m: Media): Float {
        if (m.durationMs > 0L) {
            if (m.playing) animating = true
            // IT TURNS BY ITS OWN CLOCK AND IS ONLY STEERED BY THE POSITION (the owner, 2026-11-16).
            // Read straight off the position it went back on every pause and every resume: a
            // player says where it is to the second when it stops and when it starts, and the
            // record turned back to that second's beginning — up to a tenth of a turn, on a thing
            // that should have stood still. So: while it plays it turns at the music's pace;
            // paused, it stands exactly where it stopped; and the position is followed only where
            // it really is somewhere else — under a scrub, at once; after a seek, turning to it.
            val target = progressShown.coerceIn(0f, 1f) * m.durationMs
            val now = frameNowMs
            val dt = if (vinylAt == 0L) 0f else (now - vinylAt).coerceIn(0L, 100L).toFloat()
            vinylAt = now
            val track = m.title + "\u0000" + m.artist + "\u0000" + m.durationMs
            if (track != vinylTrack) {
                // Another track: the record goes on from where it stood, not back to nought.
                if (vinylTrack.isNotEmpty()) vinylBase = (vinylBase + vinylMusic - target) % SPIN_MS
                vinylMusic = target
                vinylTrack = track
            } else if (drag == Drag.SCRUB || scrubTo != null) {
                vinylMusic = target
            } else {
                if (m.playing) vinylMusic += dt * m.speed
                val off = target - vinylMusic
                if (Math.abs(off) > VINYL_RESYNC_MS) {
                    vinylMusic += off * (dt / VINYL_SEEK_MS).coerceAtMost(1f)
                    animating = true
                } else if (m.playing) vinylMusic += off * (dt / VINYL_STEER_MS).coerceAtMost(1f)
            }
            val turned = ((vinylMusic + vinylBase) / SPIN_MS * 360f) % 360f
            return if (turned < 0f) turned + 360f else turned
        }
        val now = frameNowMs
        val since = if (vinylAt == 0L) 0L else now - vinylAt
        vinylAt = now
        if (m.playing) {
            animating = true
            vinylTurn = (vinylTurn + since * VINYL_DEG_PER_MS) % 360f
        }
        return vinylTurn
    }

    private var vinylTurn = 0f
    private var vinylAt = 0L
    /** The music the record has turned through (ms), what it carries over from the tracks before, and whose it is. */
    private var vinylMusic = 0f
    private var vinylBase = 0f
    private var vinylTrack = ""

    /** The eased playback reading, shared by the dial and the readout page's hairline. */
    private var progressShown = 0f

    /**
     * How far through the track we are, as a hairline under the row.
     *
     * Drawn only when there IS a timeline. A live stream, a radio session or a player
     * that simply does not report one gives a duration of zero, and an empty bar sitting
     * above every one of those would be a reading that is never true rather than a
     * reading that happens to be at the start.
     *
     * Position is carried forward from the last report rather than waiting to be told
     * again — see Media.elapsed. That is what makes this move at all: the player speaks
     * only when something changes.
     */
    private fun drawMediaProgress(
        canvas: Canvas,
        m: Media,
        band: android.graphics.RectF,
        tint: Int,
    ) {
        // WHETHER to draw is this track's question — no duration, no timeline, no bar.
        // HOW FULL is the follower's, which is why the reading is not recomputed here.
        // This used to take the position directly, and so it was the one part of the
        // panel that was always right and never moved: it snapped to the new track's
        // start instead of running down to it.
        if (m.durationMs <= 0L) return
        val fraction = progressShown
        val top = band.bottom + MediaLayout.PROGRESS_GAP
        val bottom = top + MediaLayout.PROGRESS_H

        // The track it runs in, at the same dim the artist line uses — the two are the
        // same class of thing, context rather than reading, and giving the bar a ground
        // of its own would make it a third colour on a row that has two.
        noticePaint.style = Paint.Style.FILL
        noticePaint.color = (tint and 0x00FFFFFF) or (MEDIA_TRACK_ALPHA shl 24)
        val end = band.left + (band.right - band.left) * fraction

        if (config.theme.isGlass || config.theme.isModernFlat) {
            // THE PLAY BAR IS THE SAME INSTRUMENT AS THE OTHERS, at the one size it has.
            // Capsule ends and a thumb, published as its own layer for the thumb to bend
            // — see the bars. It is four units tall, so the thumb is what carries it: at
            // this size a track is a hairline and a hairline has no reading in it.
            val r = (bottom - top) / 2f
            trackRect.set(band.left, top, band.right, bottom)
            val layer = localBackdrop(canvas, trackRect) { into ->
                into.drawRoundRect(trackRect, r, r, noticePaint)
                if (end > band.left + 0.5f) {
                    noticePaint.color = tint
                    noticePaint.alpha = 255
                    barRect.set(band.left, top, end, bottom)
                    into.drawRoundRect(barRect, r, r, noticePaint)
                }
            }
            if (layer == null) {
                canvas.drawRoundRect(trackRect, r, r, noticePaint)
                noticePaint.color = tint
                noticePaint.alpha = 255
                barRect.set(band.left, top, end, bottom)
                canvas.drawRoundRect(barRect, r, r, noticePaint)
            }
            val th = (bottom - top) * MEDIA_THUMB
            val tw = th * SLIDER_THUMB_W / SLIDER_THUMB_H
            val span = band.right - band.left
            val cx = band.left + SliderThumb.centre(span, tw, fraction)
            val cy = (top + bottom) / 2f
            barRect.set(cx - tw / 2f, cy - th / 2f, cx + tw / 2f, cy + th / 2f)
            if (config.theme.isModernFlat) {
                barFill.color = if (config.theme.isMaterialYou) config.materialYouColors.primary else 0xFFFFFFFF.toInt()
                canvas.drawRoundRect(barRect, th / 2f, th / 2f, barFill)
            } else {
                drawGlassPane(
                    canvas, barRect, th / 2f, Glass.THUMB_TINT,
                    source = layer ?: sceneNode, held = true,
                )
            }
            noticePaint.color = tint
            noticePaint.alpha = 255
        } else {
            canvas.drawRect(band.left, top, band.right, bottom, noticePaint)
            noticePaint.color = tint
            noticePaint.alpha = 255
            canvas.drawRect(band.left, top, end, bottom, noticePaint)
        }
        // While something is playing this has to keep redrawing, or it advances only when
        // the player next happens to say something.
        if (m.playing) animating = true
    }

    /**
     * A line of the media row, scrolled when it does not fit.
     *
     * NOT ellipsised, which is what this replaced. An ellipsis is right for a
     * notification — that strip is up for five seconds and the first few words are the
     * whole point — but a track plays for minutes, and a title cut at thirteen
     * characters is a title you never get to read. There is time here to show the rest,
     * so the rest is shown.
     *
     * A ticker rather than a ping-pong: the text runs left and a second copy follows a
     * gap behind it, so the line never rewinds and is never empty. It dwells at the
     * start of each lap, because a line that begins moving the instant it appears is one
     * you have to wait a full lap to read from the beginning.
     *
     * Phase comes from the frame clock alone — no stored offset, nothing to reset when
     * the track changes or `:rear` is recreated, and two lines of different lengths
     * drift apart by themselves instead of marching in step.
     *
     * The continuous redraw costs nothing extra in practice: the mascots hold the frame
     * clock open whenever there are bars to draw. It stops being true only if every
     * mascot is switched off, which is why this sets the flag itself rather than
     * assuming someone else has.
     */
    private fun marquee(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        width: Float,
        band: android.graphics.RectF,
    ) {
        val w = extras.measureText(text)
        if (w <= width) {
            canvas.drawText(text, x, baseline, extras)
            return
        }
        animating = true
        val span = w + MARQUEE_GAP
        val cycle = (MARQUEE_DWELL_MS + span / MARQUEE_SPEED * 1000f).toLong()
        val t = (frameNowMs % cycle).toFloat()
        val offset =
            if (t < MARQUEE_DWELL_MS) 0f
            else (t - MARQUEE_DWELL_MS) / 1000f * MARQUEE_SPEED

        val wasAlign = extras.textAlign
        extras.textAlign = Paint.Align.LEFT
        canvas.save()
        // Clipped to the text column, so a long title runs out of sight rather than
        // through the buttons. Full band height: the clip is about width, and trimming
        // it vertically would only risk shaving a descender.
        canvas.clipRect(x, band.top, x + width, band.bottom)
        canvas.drawText(text, x - offset, baseline, extras)
        // The chaser. Only ever one — MARQUEE_GAP is wider than any column this is given,
        // so a third copy cannot be on screen while the first still is.
        canvas.drawText(text, x - offset + span, baseline, extras)
        canvas.restore()
        extras.textAlign = wasAlign
    }

    private fun mediaRegion(mark: android.graphics.RectF) = android.graphics.RectF(
        CONTENT_EDGE, mark.top, mediaRight(config.theme), mark.bottom,
    )

    /**
     * What the media row is clipped to: its content band plus the strip above it.
     *
     * Separate from [mediaRegion] rather than folded into it. The band's HEIGHT is what
     * makes the cover square and centres the two lines of text, so growing it to make
     * room for the progress bar would have quietly stretched both.
     */
    private fun mediaClip(mark: android.graphics.RectF) = android.graphics.RectF(
        CONTENT_EDGE, mark.top, mediaRight(config.theme),
        // ROOM FOR THE PLAY BAR'S THUMB. The clip used to stop at the progress bar's own
        // bottom edge, which is right for a four-unit line and wrong for a thumb standing
        // proud of it — the lower half was cut off against a panel that had twenty units
        // of room left underneath. The bar is the last thing in this band, so extending
        // the clip takes nothing from anything else.
        mark.bottom + MediaLayout.PROGRESS_TOTAL +
            if (config.theme.isGlass) mediaThumbOverhang() else 0f,
    )

    /** How far the play bar's thumb stands below the bar it rides. */
    private fun mediaThumbOverhang(): Float =
        (MediaLayout.PROGRESS_H * MEDIA_THUMB - MediaLayout.PROGRESS_H) / 2f

    /**
     * Track and artist on the left, three transport glyphs on the right.
     *
     * No album art. It would have to be pushed across the process boundary as a bitmap
     * on every track change — the one thing the notification path was careful not to do
     * — and at 70 units square it would cost half the width that the title needs to be
     * readable at all.
     *
     * The glyphs are FILLED where the clock, battery and calendar are outlines. Those
     * are labels; these are the only things on this panel meant to be pressed, and a
     * solid shape is a target where a hairline is a note.
     */
    private fun drawMediaRow(
        canvas: Canvas,
        region: android.graphics.RectF,
        settled: Boolean,
        dx: Float,
        dy: Float,
    ) {
        val m = media ?: departing ?: return
        val tint = colorFor("media:buttons", config.mediaButtonsTint)
        val band = mediaRegion(region)

        drawMediaProgress(canvas, m, band, colorFor("media:playback", config.mediaPlaybackTint))

        // The cover first, because where it ends is where the text begins.
        //
        // A missing cover is ordinary — plenty of tracks have none, and a podcast or a
        // browser tab rarely does — so the row closes up rather than leaving a hole. The
        // text simply starts at the band's left edge instead.
        // The thumbnail belongs to the SQUARE style alone. Under VINYL the record behind
        // the readout IS the artwork, and a second copy of the same cover in the row
        // would be the same picture twice — so the text takes the width instead.
        // The thumbnail is RESERVED here but drawn elsewhere. Under the square style the
        // cover is the object that travels between this row and the media page, so it is
        // painted by the travelling layer — see discAt, which treats this corner as its
        // readout-page position. Drawing it here as well would put two copies on the
        // panel the moment the page began to move.
        val hasCover =
            config.mediaArt == MediaArt.SQUARE && coverArt(m.artPath) != null
        // ROOM FOR THE CARD'S OWN EDGE. With a cover there is a gap already; without one
        // the name started exactly at the row's left, which left its card a choice between
        // reaching past the clip and having no padding down that side. Neither is a
        // margin — so the text moves in by one instead, and the card sits where the row
        // starts with the same air on both sides.
        val textLeft = when {
            hasCover -> band.left + band.height() + MediaLayout.COVER_GAP
            config.theme.isGlass -> band.left + ROW_CARD_PAD_X
            else -> band.left
        }

        // ROOM FOR THE DISCS. The row is laid out from its right edge leftwards, so the
        // last glyph's own box ends exactly there — and under GLASS each glyph sits on a
        // disc wider than the box it is in. The overhang is the difference between the
        // disc's radius and half the glyph, and without allowing for it the NEXT button's
        // disc is cut down its right-hand side by the row's clip.
        val discRoom =
            if (config.theme.isGlass) MediaLayout.GLYPH_H * (DISC_RADIUS - 0.5f) else 0f
        val row = MediaLayout.of(
            textLeft, band.right - discRoom, region.centerY(), config.theme,
        )
        val gh = MediaLayout.GLYPH_H
        val (prev, play, next) = Triple(row.prev, row.play, row.next)

        extras.color = tint
        val discCy = row.glyphTop + gh / 2f

        // WHERE THESE THREE REST, for the media page to travel them to. Mapped through
        // the live matrix rather than reasoned about: this row sits inside the readout,
        // which is drifting for burn-in, pushed by a notice and slid by the scroll all at
        // once, and the only honest way to say where it is on the panel is to ask. The
        // slide is then taken back off, because the destination wants the place the row
        // RESTS, not the place the scroll has already dragged it to.
        transportPoints[0] = prev + gh * Glyphs.aspect(PanelIcons.PREV, config.theme) / 2f
        transportPoints[2] = play + gh * Glyphs.aspect(PanelIcons.PAUSE, config.theme) / 2f
        transportPoints[4] = next + gh * Glyphs.aspect(PanelIcons.NEXT, config.theme) / 2f
        transportPoints[1] = discCy
        transportPoints[3] = discCy
        transportPoints[5] = discCy
        canvas.getMatrix().mapPoints(transportPoints)
        transportHomeX[0] = transportPoints[0] - dxNow
        transportHomeX[1] = transportPoints[2] - dxNow
        transportHomeX[2] = transportPoints[4] - dxNow
        transportHomeY = transportPoints[1] + pagedNow - dyNow
        transportHomeH = gh
        transportHomeKnown = true

        // AND THE ROW ONLY DRAWS THEM WHERE IT OWNS THEM. Off rest they belong to the
        // travelling set, which the media page draws — see drawMediaPage. Drawing both
        // would be the same three buttons twice, which is what this replaced.
        if (pagingNow <= 0.001f) {
            glassButton(
                canvas,
                prev + gh * Glyphs.aspect(PanelIcons.PREV, config.theme) / 2f, discCy, gh,
            ) { c -> extras.color = tint; drawIcon(c, PanelIcons.PREV, prev, row.glyphTop, gh) }
            glassButton(
                canvas,
                next + gh * Glyphs.aspect(PanelIcons.NEXT, config.theme) / 2f, discCy, gh,
            ) { c -> extras.color = tint; drawIcon(c, PanelIcons.NEXT, next, row.glyphTop, gh) }
        }

        // The middle glyph is its own little drum, clipped to one cell: pause rises out
        // of the top as play drops off the bottom. It is the same gesture as the row
        // arriving, one size down, so a track being paused and the controls appearing
        // read as the same machine.
        //
        // On a disc like the two beside it. It was the only one of the three without,
        // because it is drawn apart from them — the drum needs its own clip — and taking
        // it out of the row cost it the button it sits on.
        if (pagingNow <= 0.001f) {
            glassButton(
                canvas,
                play + gh * Glyphs.aspect(PanelIcons.PAUSE, config.theme) / 2f, discCy, gh,
            ) { c ->
                c.save()
                c.clipRect(play, region.top, play + gh, region.bottom)
                drawPlayPause(c, play, row.glyphTop, gh, tint)
                c.restore()
            }
        }

        val hasArtist = m.artist.isNotBlank()
        var baseline = MediaLayout.firstBaseline(region.centerY(), hasArtist)

        // The same card the media page's name gets. This row is the same information in a
        // smaller place, and over a photograph it needs something to sit on just as much.
        extrasMedia.textSize = typed(MediaLayout.TEXT_SIZE)
        val rowTitle = sequenced("row:title", m.title) { extrasMedia.measureText(it) }
        var rowWant = sequencedWidth
        val rowArtist =
            if (!hasArtist) ""
            else sequenced("row:artist", m.artist) { extrasMedia.measureText(it) }
        if (hasArtist) rowWant = maxOf(rowWant, sequencedWidth)
        if (config.theme.isGlass || config.theme.isModernFlat) {
            var w = ease("row:card:w", minOf(rowWant, row.textWidth), CARD_GROW_MS, back = true)
            val top = baseline - MediaLayout.TEXT_SIZE - ROW_CARD_PAD_Y
            val bottom =
                (if (hasArtist) baseline + MediaLayout.LINE else baseline) + ROW_CARD_PAD_Y
            // Never left of the row itself. With no cover the text starts AT the row's
            // left edge, so a card with padding around it reached past into the clip and
            // came back with a straight edge down one side.
            cardRect.set(
                maxOf(textLeft - ROW_CARD_PAD_X, band.left),
                top,
                textLeft + w + ROW_CARD_PAD_X,
                bottom,
            )
            // Where this card rests, in the media page's space. See nameHomeCard.
            nameHomeCard.set(cardRect)
            canvas.getMatrix().mapRect(nameHomeCard)
            nameHomeCard.offset(-dxNow, pagedNow - dyNow)
            if (pagingNow <= 0.001f) glassCard(canvas, cardRect, ROW_CARD_RADIUS)
        }

        // And where the two lines rest. Mapped, like the transport's, because this row is
        // drifting and pushed and slid all at once.
        namePoints[0] = textLeft
        namePoints[1] = baseline
        namePoints[2] = textLeft
        namePoints[3] = baseline + MediaLayout.LINE
        canvas.getMatrix().mapPoints(namePoints)
        nameHomeLeft = namePoints[0] - dxNow
        nameHomeTitle = namePoints[1] + pagedNow - dyNow
        nameHomeArtist = namePoints[3] + pagedNow - dyNow
        nameHomeWidth = row.textWidth
        nameHomeKnown = true

        // The same wheel the media page uses, for the same reason: a track changing is
        // news and should be seen changing. `rolling` hands each line to the marquee when
        // it does not fit, so a long title both turns over and then scrolls.
        // LIGHTER THAN THE PANEL, and put back afterwards. See PanelType.MEDIA:
        // this is the one string here that is somebody else's writing rather than a label
        // this app chose, and at the readings' weight it competes with them.
        //
        // A different PAINT, swapped before anything is set on it so the colour and size
        // land on the one that is going to draw. See extrasMedia.
        extras = extrasMedia
        extras.textAlign = Paint.Align.LEFT
        extras.textSize = typed(MediaLayout.TEXT_SIZE)
        extras.color = colorFor("media:title", config.mediaTitleTint)
        // Only where the row owns them. Off rest the name belongs to the travelling copy
        // the media page draws — see nameHomeCard.
        if (pagingNow <= 0.001f) rolling(
            canvas, "row:title", rowTitle, textLeft, baseline,
            android.graphics.RectF(
                textLeft, baseline - MediaLayout.TEXT_SIZE,
                textLeft + row.textWidth, baseline + MediaLayout.TEXT_SIZE * 0.35f,
            ),
            width = row.textWidth,
        )
        if (hasArtist) {
            baseline += MediaLayout.LINE
            // Dimmed against the title rather than given a colour of its own. Which of
            // the two lines is the track is the only thing this row has to say at a
            // glance, and a second hue would make that a question about the palette.
            extras.color = (colorFor("media:artist", config.mediaArtistTint) and 0x00FFFFFF) or (MediaLayout.ARTIST_ALPHA shl 24)
            // The artist goes with the title. Left at the panel's weight it would come
            // out bolder than the name of the track above it.
            if (pagingNow <= 0.001f) rolling(
                canvas, "row:artist", rowArtist, textLeft, baseline,
                android.graphics.RectF(
                    textLeft, baseline - MediaLayout.TEXT_SIZE,
                    textLeft + row.textWidth, baseline + MediaLayout.TEXT_SIZE * 0.35f,
                ),
                width = row.textWidth,
            )
        }
        // Back to the panel's weight. `extras` is shared with the clock, the battery and
        // half the media page, and a paint left lighter than it was found is a setting
        // that leaks into whatever draws next.
        extras = extrasBody
        extras.textSize = typed(18f)

        // Targets only once the row has ARRIVED. A button that can be pressed while it
        // is still sliding is a button in a place it is about to leave, and the whole
        // travel is a fifth of a second — there is nothing to gain by accepting a press
        // during it and a mis-tap to lose.
        if (!settled) {
            mediaStrip = null
            mediaCentres = emptyList()
            return
        }
        // Full region height, not the glyph's 24 units. Same reasoning as CAMERA_SLOP:
        // this is glass on the back of a phone being held, and the glyph is what says
        // the target is there rather than what the target is.
        //
        // The canvas offset is taken BACK OUT, for the reason drawCamera gives at
        // length: touches arrive in the view's own coordinates, which neither the
        // burn-in drift nor a notification's push ever moves. Storing the shifted strip
        // would walk the targets away from the glyphs — a few pixels on a ten-minute
        // cycle, and a third of the panel for the five seconds a notification is up.
        mediaStripPage = PAGE_READOUT
        mediaStrip = android.graphics.RectF(
            prev - MediaLayout.GAP / 2f + dx,
            region.top + dy,
            band.right + dx,
            region.bottom + dy,
        )
        mediaCentres = row.centres.map { it + dx }
    }

    /**
     * The cover, decoded once and cached against the file's identity.
     *
     * Same trick and same reason as [customArt]: there is ONE cover file and it is
     * overwritten in place, so the path never changes and caching on the path alone
     * would pin the first album forever. Keyed on size and modification time instead,
     * which is what actually changes when a track does.
     */
    private fun coverArt(path: String): android.graphics.Bitmap? {
        if (path.isEmpty()) return null
        val file = java.io.File(path)
        val key = "$path:${file.lastModified()}:${file.length()}"
        if (key != coverKey) {
            coverKey = key
            val decoded = try {
                android.graphics.BitmapFactory.decodeFile(path)
            } catch (_: Exception) {
                null
            }
            // Decode first, release after, and only on success — a failed decode must
            // not destroy the image a draw in flight is still holding.
            if (decoded != null) {
                // NOT recycled. The bitmap being replaced may be the one a departing
                // cover is still drawing — recycling it would draw from freed memory,
                // and a cover animation is not worth a crash. Letting the collector have
                // it is a 140-pixel PNG's worth of patience.
                coverBitmap = decoded
            }
        }
        return coverBitmap
    }

    private var coverKey: String? = null
    private var coverBitmap: android.graphics.Bitmap? = null

    /** ACRNM maker's mark, or the user's image. White mask, tinted at draw time — never
     *  edit the drawable. */
    private fun drawArt(canvas: Canvas, region: android.graphics.RectF) {
        val custom = customArt()
        if (custom != null) {
            drawCustomArt(canvas, custom, region)
            return
        }
        ray.setTint(Panel.Palette.PERSONAL)
        ray.setBounds(region.left.toInt(), region.top.toInt(),
            region.right.toInt(), region.bottom.toInt())
        ray.draw(canvas)
    }

    /**
     * The user's image, loaded once and cached against its path.
     *
     * Decoded here rather than pushed through the payload: a bitmap cannot travel in a
     * broadcast of any size worth having, and this process can read the file directly —
     * it is in the app's own storage, and :rear is the same app.
     *
     * A file that will not decode returns null and the built-in mark is drawn. A panel
     * that renders nothing at all because an image went missing would look like the
     * panel had broken.
     */
    private fun customArt(): android.graphics.Bitmap? = artCache.of(config.art.imagePath)

    /**
     * A decoded picture, kept until the file behind it changes.
     *
     * There are two of these now — the maker's mark and the panel's backdrop — and they
     * are the same problem twice: decode once, notice when the file is replaced, and
     * never hold two copies of the same image. Keyed on the path AND the file's stamp,
     * because both live at a fixed filename and choosing a new picture overwrites it, so
     * the path alone would never look like it had changed.
     */
    private class CachedImage {
        private var key: String? = null
        private var bitmap: android.graphics.Bitmap? = null

        fun clear() {
            bitmap = null
            key = null
        }

        fun of(path: String?): android.graphics.Bitmap? {
            if (path == null) return null
            val file = java.io.File(path)
            val id = path + ":" + file.lastModified() + ":" + file.length()
            if (id != key) {
                key = id
                val decoded = try {
                    android.graphics.BitmapFactory.decodeFile(path)
                } catch (_: Exception) {
                    null
                }
                // A file that will not decode leaves what was there. A panel that went
                // blank because an image went missing would look like the panel broke.
                if (decoded != null) {
                    bitmap = decoded
                }
            }
            return bitmap
        }
    }

    private val artCache = CachedImage()
    private val backdropCache = CachedImage()

    /**
     * The user's own picture behind the whole readout.
     *
     * CLIPPED TO THE PANEL and drawn straight after the ground colour, so everything else
     * sits over it — this is a backdrop, not a layer the readout has to compete with.
     * Under GLASS it is also the best thing that has ever been behind a pane: the lenses
     * have had almost nothing but flat black to bend until now.
     */
    
    /**
     * Record the weather's node, BEFORE anything else opens a recording of its own.
     *
     * TWO NODES CANNOT BE RECORDED AT ONCE. This built its node from inside the ground's
     * beginRecording — one recording opened while another was still open — and the panel
     * came out with flat horizontal bands torn across it, strips of display list that had
     * gone somewhere they did not belong. Prepared first and merely DRAWN later, the two
     * recordings never overlap.
     *
     * Returns false when there is no weather, or nowhere to put it.
     */
    private fun prepareWeather(): Boolean {
        if (weatherMode() == Weather.OFF || width <= 0 || height <= 0) return false
        // Nothing falls on a frozen page: the weather fades with the backdrop and is not
        // even prepared once always-on has settled — its shader is the dearest thing here.
        if (backdropFade(frameNowMs) >= 0.999f) return false
        // A background that moves cannot be a cached bitmap: the weather's ground is then
        // the live shader itself, rebuilt as cheaply as a shader object per frame.
        val live = liveGround()
        if (live != null) {
            groundKey = null
            groundBitmap = null
            groundShader = null
        }
        // THE GROUND, AS A TEXTURE. Rebuilt only when the background changes — it is a
        // colour and a photograph, and neither moves between frames.
        val key = config.effectiveBackdrop.name + "|" + (config.backdrop.imagePath ?: "-") + "|" + groundColor + "|" +
            config.backdrop.panX + "," + config.backdrop.panY + "," + config.backdrop.zoom +
            "|" + config.backdrop.opacity
        if (live == null && (key != groundKey || groundShader == null)) {
            groundKey = key
            val bmp = android.graphics.Bitmap.createBitmap(
                Panel.WIDTH, Panel.HEIGHT, android.graphics.Bitmap.Config.ARGB_8888,
            )
            val onto = Canvas(bmp)
            onto.drawColor(groundColor)
            drawBackdrop(onto)
            groundBitmap = bmp
            groundShader = android.graphics.BitmapShader(
                bmp,
                android.graphics.Shader.TileMode.CLAMP,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        val shader = Weather.shader
        shader.setInputShader("ground", live ?: groundShader!!)
        shader.setFloatUniform("size", Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        shader.setFloatUniform("mode", if (weatherMode() == Weather.SNOW) 1f else 0f)
        shader.setFloatUniform("flash", stormFlash())
        shader.setFloatUniform("amount", Weather.AMOUNT)
        setLenses(shader)
        shader.setFloatUniform(
            "time", (frameNowMs % (Weather.PERIOD_S * 1000L).toLong()) / 1000f,
        )
        // DRAWN, NOT APPLIED. With the ground as a texture there is nothing left for a
        // RenderEffect to do: the shader produces the finished picture rather than
        // transforming one, so it is simply painted over the panel. That also disposes of
        // the per-frame effect allocation the animation used to require.
        weatherPaint.shader = shader
        // Rain that only moves when something else does is not falling.
        animating = true
        return true
    }

    /**
     * The ground, with whatever is falling on it.
     *
     * Draws the node [prepareWeather] recorded, or the plain ground when there is none —
     * which also covers the front screen's preview, where there is no recording canvas to
     * draw a node into at all.
     */
    private fun drawWeatheredGround(canvas: Canvas) {
        val keep = 1f - backdropFade(frameNowMs)
        if (weatherReady && keep > 0.001f) {
            // On the way into always-on the weather thins out over the plain ground, which
            // is itself fading to black underneath; the weather's own ground is a cached
            // bitmap that knows nothing of the fade, so it must not be the only thing drawn.
            if (keep < 0.999f) {
                canvas.drawColor(groundColor)
                drawBackdrop(canvas)
            }
            panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
            weatherPaint.alpha = (255 * keep).toInt()
            canvas.drawRect(panelRect, weatherPaint)
            weatherPaint.alpha = 255
            drawMist(canvas, keep)
            drawAodBandVeil(canvas)
            return
        }
        canvas.drawColor(groundColor)
        drawBackdrop(canvas)
        drawAodBandVeil(canvas)
    }

    private val weatherPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var groundKey: String? = null
    private var groundBitmap: android.graphics.Bitmap? = null
    private var groundShader: android.graphics.BitmapShader? = null

    /** Whether this frame's weather node is recorded and can simply be drawn. */
    private var weatherReady = false

    private val weatherNode = android.graphics.RenderNode("weather")

    /**
     * The background over the ground colour, whichever it is: the picture, the video's
     * latest frame, or the silk. Every place that drew the picture draws this.
     */
    private fun drawBackdrop(canvas: Canvas) {
        when (config.effectiveBackdrop) {
            com.newrearui.launcher.data.BackdropKind.IMAGE -> drawImageBackdrop(canvas)
            com.newrearui.launcher.data.BackdropKind.SHADER -> drawSilkBackdrop(canvas)
            com.newrearui.launcher.data.BackdropKind.VIDEO -> drawVideoBackdrop(canvas)
            com.newrearui.launcher.data.BackdropKind.COLOR -> Unit
        }
    }

    /** The silk, at the front's settings, over the panel's units; its own clock. */
    private val silk by lazy {
        com.newrearui.launcher.ui.glass.Silk.create().apply {
            setFloatUniform("size", Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        }
    }
    private val silkPaint = Paint()
    private val silkSpeed = SpeedRamp()
    private val silkShift = android.graphics.Matrix()
    private var silkTime = 0f
    private var silkLookKey: String? = null

    /** The Color Bends, the other shader: the same clock, in seconds. */
    private val bends by lazy {
        com.newrearui.launcher.ui.glass.ColorBends.create().apply {
            setFloatUniform("size", Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        }
    }
    private val bendsOn get() = config.shader == "bends"
    /** The liquid metal, the third: the same clock, in seconds. */
    private val metal by lazy {
        com.newrearui.launcher.ui.glass.LiquidMetal.create().apply {
            setFloatUniform("resolution", Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        }
    }
    private val metalOn get() = config.shader == "metal"
    /** The flowing LiveGround stock wallpaper, the fourth shader: default white, blue or orange. */
    private val stockGround by lazy {
        LiveGround.create()?.also {
            LiveGround.look(
                it, config.stock.resolvedTint, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
                LIVE_GROUND_SEED, light = config.stock.isWhite,
            )
        }
    }
    private val stockOn get() = config.shader == "stock"
    /** The shader chosen: the silk, the bends, the metal, or the stock ground. */
    private val shaderNow: android.graphics.RuntimeShader get() = when {
        metalOn -> metal
        bendsOn -> bends
        stockOn -> stockGround ?: silk
        else -> silk
    }

    /** The chosen shader's look, as one key: what it is set again for, and the brightness map read for. */
    private fun silkLook() =
        if (metalOn) "metal|${config.metal}"
        else if (bendsOn) "bends|${config.bends}"
        else if (stockOn) "stock|${config.stock}"
        else "silk|${config.shaderColor}|${config.shaderColor2}|${config.shaderScale}|${config.shaderRotation}"

    private fun animatedMetalPreset(): com.newrearui.launcher.ui.glass.LiquidMetal.Preset {
        val preset = com.newrearui.launcher.ui.glass.LiquidMetal.preset(config.metal)
        return preset.copy(
            tint = colorFor("wallpaper:metal:tint", preset.tint),
            opacity = animateTo("wallpaper:metal:opacity", preset.opacity),
            shift = animateTo("wallpaper:metal:shift", preset.shift),
            softness = animateTo("wallpaper:metal:softness", preset.softness),
        )
    }

    private fun animatedBendsLook() =
        config.bends.copy(color = colorFor("wallpaper:bends:color", config.bends.color))

    private fun animatedStockTint() =
        colorFor("wallpaper:stock:tint", config.stock.resolvedTint)

    private fun animatedStockLight() =
        animateTo("wallpaper:stock:light", if (config.stock.isWhite) 1f else 0f)

    private fun animatedSilkColor() =
        colorFor("wallpaper:silk:color", config.shaderColor)

    private fun animatedSilkColor2() =
        colorFor("wallpaper:silk:color2", config.shaderColor2)

    private var silkLastMs = 0L

    /**
     * The silk moving while the panel is awake and frozen in always-on, where it darkens to
     * black at the backdrop's pace as the picture does. Software canvases (the brightness
     * map, the weather's ground) never reach here — see refreshLuminance and liveGround.
     */
    /**
     * The silk's clock, once a frame, before anything draws it — the weather's ground is the
     * same shader, and under rain the backdrop itself is never drawn, so the clock cannot
     * live in the drawing.
     */
    private fun tickSilk() {
        if (config.effectiveBackdrop != com.newrearui.launcher.data.BackdropKind.SHADER) { silkLastMs = 0L; return }
        // It slows to a stop going into always-on or the double tap's dim, and picks up
        // again coming out — always, as the videos do with their ease. See SpeedRamp.
        silkSpeed.toward(if (aod || videoPaused || wakeBlackout) 0f else 1f, frameNowMs)
        val speed = silkSpeed.at(frameNowMs)
        if (silkLastMs != 0L) silkTime += 0.1f * (frameNowMs - silkLastMs).coerceIn(0L, 100L) / 1000f * speed
        if (silkTime >= 3600f && (aod || wakeBlackout || speed <= 0.001f)) silkTime %= 3600f
        if (silkTime >= 7200f) silkTime %= 3600f
        val moving = speed > 0f || silkSpeed.turning(frameNowMs)
        silkLastMs = if (moving) frameNowMs else 0L
        // The silk's time is a tenth of the wall's, as its original; the bends' is in seconds.
        when {
            metalOn -> metal.setFloatUniform("time", silkTime * 10f)
            bendsOn -> bends.setFloatUniform("time", silkTime * 10f)
            stockOn -> stockGround?.setFloatUniform("time", silkTime * 10f)
            else -> silk.setFloatUniform("time", silkTime)
        }
        // The look chosen for it, set again when its eased values change.
        when {
            metalOn -> {
                val look = animatedMetalPreset()
                val key = "${silkLook()}|$look"
                if (silkLookKey != key) {
                    silkLookKey = key
                    com.newrearui.launcher.ui.glass.LiquidMetal.look(metal, config.metal, look)
                }
            }
            bendsOn -> {
                val look = animatedBendsLook()
                val key = "${silkLook()}|$look"
                if (silkLookKey != key) {
                    silkLookKey = key
                    com.newrearui.launcher.ui.glass.ColorBends.look(bends, look)
                }
            }
            stockOn -> {
                val tint = animatedStockTint()
                val light = animatedStockLight()
                val key = "${silkLook()}|$tint|$light"
                if (silkLookKey != key) {
                    silkLookKey = key
                    stockGround?.let {
                        LiveGround.look(
                            it, tint, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(),
                            LIVE_GROUND_SEED, light = light,
                        )
                    }
                }
            }
            else -> {
                val color = animatedSilkColor()
                val color2 = animatedSilkColor2()
                val key = "${silkLook()}|$color|$color2"
                if (silkLookKey != key) {
                    silkLookKey = key
                    com.newrearui.launcher.ui.glass.Silk.look(
                        silk, color, color2, config.shaderScale, config.shaderRotation,
                    )
                }
            }
        }
        if (bendsOn || metalOn) {
            // The bends lean toward the parallax as the original's do toward the mouse, and the
            // metal's stripes with it; the shift taken back out of pixels, y up.
            val px = -parallaxDx / (Parallax.MARGIN * Panel.WIDTH)
            val py = parallaxDy / (Parallax.MARGIN * Panel.HEIGHT)
            if (metalOn) com.newrearui.launcher.ui.glass.LiquidMetal.pointer(metal, px, py)
            else com.newrearui.launcher.ui.glass.ColorBends.pointer(bends, px, py)
        } else {
            silkShift.setTranslate(parallaxDx, parallaxDy)
            shaderNow.setLocalMatrix(silkShift)
        }
        if (moving) animating = true
    }

    private fun drawSilkBackdrop(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated) return
        val fade = backdropFade(frameNowMs)
        if (fade >= 0.999f) return
        silkPaint.shader = shaderNow
        silkPaint.colorFilter = if (fade > 0f) {
            val keep = (255 * (1f - fade)).toInt().coerceIn(0, 255)
            android.graphics.LightingColorFilter((keep shl 16) or (keep shl 8) or keep, 0)
        } else null
        panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        canvas.drawRect(panelRect, silkPaint)
    }

    private val video = VideoPlayback(onFrame = { invalidate() }, onLost = { syncVideo(fresh = true) })

    /** Whether this panel's window is on screen — the front's preview, with the app in the background, is not. */
    private var windowShown = true

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val shown = visibility == VISIBLE
        if (shown == windowShown) return
        windowShown = shown
        syncVideo(fresh = shown)
        syncTilt()
    }

    /**
     * The double tap's dim: the video stops on the frame it was showing. Set by the activity
     * around the dim; called off, the video starts over from that frame. See VideoState.
     */
    var videoPaused: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            syncVideo(fresh = !value)
        }

    /**
     * Brings the player in line with the panel; [fresh] when the panel has just come back,
     * [changed] when the video itself was changed. See VideoState.
     */
    private fun syncVideo(fresh: Boolean = false, changed: Boolean = false) {
        val v = config.video
        val clip = v.clipPath?.takeIf { java.io.File(it).canRead() }
        val hiddenByMainScreen = interactive &&
            config.activeMainScreen != PanelConfig.MAIN_SCREEN_CLOCK && !mediaPageAvailable()
        val action = VideoState.decide(
            isVideo = config.effectiveBackdrop == com.newrearui.launcher.data.BackdropKind.VIDEO,
            hasClip = clip != null, attached = isAttachedToWindow, displayAwake = displayAwake, visible = windowShown,
            aod = aod, paused = videoPaused || wakeBlackout || hiddenByMainScreen, locked = locked, mode = v.playable, preview = !interactive,
            fresh = fresh, changed = changed,
        )
        // The reversed copy only when the video goes backwards.
        val backwards = v.playable == com.newrearui.launcher.data.VideoPlayMode.YOYO ||
            v.playable == com.newrearui.launcher.data.VideoPlayMode.PING_PONG
        val created = when (action) {
            VideoAction.DROP -> { video.drop(); false }
            VideoAction.SLEEP -> { video.sleep(); false }
            else -> video.open(clip!!, v.reversePath?.takeIf { backwards && java.io.File(it).canRead() })
        }
        // The eases' seconds on screen, as the stretches of clip that take that long.
        val easeIn = EaseCurve.clipRampFor(v.easeInWallMs.toLong())
        val easeOut = EaseCurve.clipRampFor(v.easeOutWallMs.toLong())
        val (passIn, passOut) = VideoState.passEase(!interactive, v.playable, easeIn, easeOut)
        // On the back, the ease also softens every stop and start: the double tap, always-on, a wake.
        video.easeStops(into = if (interactive) easeIn else 0L, out = if (interactive) easeOut else 0L)
        when (VideoState.afterOpen(action, created)) {
            VideoAction.FREEZE -> video.freeze()
            VideoAction.LOOP -> video.loop(restart = false, passIn, passOut)
            VideoAction.RESTART_LOOP -> video.loop(restart = true, passIn, passOut)
            VideoAction.PLAY_ONCE -> video.playOnce(easeIn, easeOut)
            VideoAction.TO_END -> video.toEnd(easeIn, easeOut)
            VideoAction.TO_START -> video.toStart(easeIn, easeOut)
            VideoAction.PING_PONG -> video.pingPong(restart = false, passIn, passOut)
            VideoAction.RESTART_PING_PONG -> video.pingPong(restart = true, passIn, passOut)
            else -> Unit
        }
        invalidate()
    }

    private val videoPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * The video's latest frame over the whole panel, at its opacity, darkening to black in
     * always-on as the picture does. A hardware bitmap draws only on a hardware canvas;
     * the software ones (brightness, the weather's cached ground) take the stored values.
     */
    private fun drawVideoBackdrop(canvas: Canvas) {
        val frame = video.shown ?: return
        if (!canvas.isHardwareAccelerated) return
        val fade = backdropFade(frameNowMs)
        if (fade >= 0.999f) return
        panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        val now = SystemClock.uptimeMillis()
        videoRegion(videoDest)
        canvas.save()
        canvas.clipRect(panelRect)
        // A slowed run: the frame fading in over the one before it. A restart: the frame it
        // stopped on, fading out over the new run.
        val blend = video.blend(now)
        val previous = video.previous?.takeIf { blend < 1f }
        val from = video.fadeFrom
        val left = video.fadeLeft(now)
        val opacity = config.video.opacity.coerceIn(0f, 1f)
        // Stacked frames at the video's opacity would let more through mid-blend than at
        // either end; drawn whole into a layer that has the opacity, they cannot.
        val stacked = previous != null || (from != null && left > 0f)
        val layered = stacked && opacity < 0.999f
        if (layered) canvas.saveLayerAlpha(panelRect, (255 * opacity).toInt())
        val full = if (layered) 255f else 255f * opacity
        videoPaint.colorFilter = if (fade > 0f) {
            val keep = (255 * (1f - fade)).toInt().coerceIn(0, 255)
            android.graphics.LightingColorFilter((keep shl 16) or (keep shl 8) or keep, 0)
        } else null
        if (previous != null) {
            videoPaint.alpha = full.toInt()
            canvas.drawBitmap(previous, null, videoDest, videoPaint)
        }
        videoPaint.alpha = (full * if (previous != null) blend else 1f).toInt()
        canvas.drawBitmap(frame, null, videoDest, videoPaint)
        if (from != null && left > 0f) {
            videoPaint.alpha = (full * left).toInt()
            canvas.drawBitmap(from, null, videoDest, videoPaint)
        }
        if (layered) canvas.restore()
        canvas.restore()
        if (stacked) animating = true
    }

    private val videoDest = RectF()

    /**
     * Where the video is drawn: the panel, or past it by the clip's own margin of footage —
     * or, for a clip cut without one, enlarged by the parallax margin while parallax is on —
     * and moved by the parallax.
     */
    private fun videoRegion(out: RectF): RectF {
        val m = config.video.margin.takeIf { it > 0f } ?: if (parallaxOn) Parallax.MARGIN else 0f
        return backdropRegion(m, out)
    }

    // ---- parallax ----

    /** The phone's tilt, from the gravity sensor, while it is read. See syncTilt. */
    private val tilt = TiltTracker()
    private var parallaxDx = 0f
    private var parallaxDy = 0f

    private val parallaxOn: Boolean
        get() = config.parallaxTilt &&
            config.effectiveBackdrop != com.newrearui.launcher.data.BackdropKind.COLOR

    /**
     * This frame's shift of the background, in panel units: away from the tilt, as a
     * picture behind glass moves.
     */
    private fun updateParallax() {
        if (!parallaxOn) { parallaxDx = 0f; parallaxDy = 0f; return }
        val tx = tilt.x
        val ty = tilt.y
        val (x, y) = Parallax.combine(tx, ty, 0f)
        parallaxDx = -Parallax.px(x, Panel.WIDTH.toFloat())
        parallaxDy = -Parallax.px(y, Panel.HEIGHT.toFloat())
    }

    /** The panel, [margin] bigger on every side, moved by this frame's parallax. */
    private fun backdropRegion(margin: Float, out: RectF): RectF {
        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        out.set(-margin * w, -margin * h, w + margin * w, h + margin * h)
        out.offset(parallaxDx, parallaxDy)
        return out
    }

    private var tiltListening = false
    private var tiltAtNs = 0L
    private val tiltListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val g = kotlin.math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            if (g < 1f) return
            val dtMs = if (tiltAtNs == 0L) 16L else ((e.timestamp - tiltAtNs) / 1_000_000L).coerceIn(1L, 200L)
            tiltAtNs = e.timestamp
            val beforeX = tilt.x
            val beforeY = tilt.y
            tilt.update(
                roll = kotlin.math.asin((e.values[0] / g).coerceIn(-1f, 1f)),
                pitch = -kotlin.math.asin((e.values[1] / g).coerceIn(-1f, 1f)),
                dtMs = dtMs,
            )
            if (kotlin.math.abs(tilt.x - beforeX) > 0.002f || kotlin.math.abs(tilt.y - beforeY) > 0.002f) invalidate()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
    }

    /**
     * Reads gravity while parallax can actually be seen: stopped cleanly during AOD/sleep.
     */
    private fun syncTilt() {
        val want = config.parallaxTilt && parallaxOn &&
            isAttachedToWindow && displayAwake && windowShown && !aod
        if (want == tiltListening) return
        val sensors = context.getSystemService(android.hardware.SensorManager::class.java) ?: return
        if (want) {
            val gravity = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
                ?: sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
                ?: return
            tilt.reset()
            tiltAtNs = 0L
            sensors.registerListener(tiltListener, gravity, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        } else {
            sensors.unregisterListener(tiltListener)
        }
        tiltListening = want
    }

    /**
     * The ground as a shader when the background moves: the silk, or the video's frame over
     * the ground colour at its opacity. Null for a colour or a picture, whose ground is the
     * cached bitmap.
     */
    private fun liveGround(): android.graphics.Shader? = when (config.effectiveBackdrop) {
        com.newrearui.launcher.data.BackdropKind.SHADER -> shaderNow
        com.newrearui.launcher.data.BackdropKind.VIDEO -> videoGround()
        // A picture that moves with the parallax is a live ground too: a cached one would be rebuilt every frame.
        com.newrearui.launcher.data.BackdropKind.IMAGE -> if (parallaxOn) imageGround() else null
        else -> null
    }

    private fun imageGround(): android.graphics.Shader? {
        val bitmap = backdropCache.of(config.backdrop.imagePath) ?: return null
        val dest = ArtPlacement.destination(
            backdropRegion(Parallax.MARGIN, imageRegion), bitmap.width, bitmap.height,
            config.backdrop.panX, config.backdrop.panY, config.backdrop.zoom,
        )
        return pictureGround(bitmap, dest, config.backdrop.opacity)
    }

    /** The frame over the ground colour at the video's opacity, as one shader for the weather. */
    private fun videoGround(): android.graphics.Shader? {
        val frame = video.shown ?: return null
        return pictureGround(frame, videoRegion(videoDest), config.video.opacity)
    }

    private val picMatrix = android.graphics.Matrix()
    private val picSrcRect = android.graphics.RectF()
    private var picBitmapRef: android.graphics.Bitmap? = null
    private var picShaderCached: android.graphics.BitmapShader? = null
    private val solidShaderCache = HashMap<Int, android.graphics.LinearGradient>(8)
    private var picComposedBmp: android.graphics.Bitmap? = null
    private var picComposedOpacity = Float.NaN
    private var picComposedGround = 0
    private var picComposedShader: android.graphics.Shader? = null

    /** A picture drawn into [dest] over the ground colour at [opacity], as one shader for the weather. */
    private fun pictureGround(bitmap: android.graphics.Bitmap, dest: RectF, opacity: Float): android.graphics.Shader {
        val shader = if (picBitmapRef === bitmap && picShaderCached != null) {
            picShaderCached!!
        } else {
            picBitmapRef = bitmap
            android.graphics.BitmapShader(
                bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP,
            ).also {
                picShaderCached = it
                picComposedShader = null
            }
        }
        picSrcRect.set(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        picMatrix.setRectToRect(picSrcRect, dest, android.graphics.Matrix.ScaleToFit.FILL)
        shader.setLocalMatrix(picMatrix)

        val clampedOp = opacity.coerceIn(0f, 1f)
        if (picComposedBmp === bitmap && picComposedOpacity == clampedOp && picComposedGround == groundColor && picComposedShader != null) {
            return picComposedShader!!
        }
        val alpha = (255 * clampedOp).toInt() shl 24
        val thinned = android.graphics.ComposeShader(
            shader, solid(alpha), android.graphics.PorterDuff.Mode.DST_IN,
        )
        return android.graphics.ComposeShader(solid(groundColor), thinned, android.graphics.PorterDuff.Mode.SRC_OVER).also {
            picComposedBmp = bitmap
            picComposedOpacity = clampedOp
            picComposedGround = groundColor
            picComposedShader = it
        }
    }

    /** One colour as a shader, cached by ARGB to prevent per-frame native shader churn. */
    private fun solid(argb: Int): android.graphics.LinearGradient =
        solidShaderCache[argb] ?: android.graphics.LinearGradient(
            0f, 0f, 1f, 0f, argb, argb, android.graphics.Shader.TileMode.CLAMP,
        ).also {
            if (solidShaderCache.size >= 16) solidShaderCache.clear()
            solidShaderCache[argb] = it
        }

    private fun drawImageBackdrop(canvas: Canvas) {
        val bitmap = backdropCache.of(config.backdrop.imagePath) ?: return
        panelRect.set(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        // Placed in the panel — or, with parallax, in the panel and its margin, moved.
        val dest = ArtPlacement.destination(
            backdropRegion(if (parallaxOn) Parallax.MARGIN else 0f, imageRegion), bitmap.width, bitmap.height,
            config.backdrop.panX, config.backdrop.panY, config.backdrop.zoom,
        )
        // always-on: the backdrop fades to black over a second and stays there. The picture
        // shows only as much as its opacity, the ground colour through the rest.
        //
        // DARKENED, NOT THINNED. The ground fades to black underneath on its own, so the
        // picture fading by its alpha let more of the ground through as it went: the panel
        // passed through the colour behind on its way to black — pink, under a picture with
        // no pink in it. The picture keeps its opacity and its colours go to black at the
        // ground's pace, so the two fade as the one picture they are.
        val fade = backdropFade(frameNowMs)
        if (fade >= 0.999f) return
        val opacity = config.backdrop.opacity.coerceIn(0f, 1f)
        canvas.save()
        canvas.clipRect(panelRect)
        if (opacity < 1f) artPaint.alpha = (255 * opacity).toInt()
        if (fade > 0f) {
            val keep = (255 * (1f - fade)).toInt().coerceIn(0, 255)
            artPaint.colorFilter = android.graphics.LightingColorFilter((keep shl 16) or (keep shl 8) or keep, 0)
        }
        canvas.drawBitmap(bitmap, null, dest, artPaint)
        artPaint.alpha = 255
        artPaint.colorFilter = null
        canvas.restore()
    }

    private val panelRect = android.graphics.RectF()
    private val imageRegion = android.graphics.RectF()

    /**
     * Draws [bitmap] inside [region], panned and zoomed, and CLIPPED to it.
     *
     * The clip is the point. This region is the only part of the panel with no data in
     * it, so it is the only part an arbitrary image may occupy — without the clip, a
     * zoomed image would cover the bars and the rings, and the panel would stop being a
     * readout.
     *
     * Zoom is relative to "fills the region" (aspect preserved, cropping the overflow),
     * so 1.0 is always sensible whatever the image's proportions. Pan is a fraction of
     * the slack at the current zoom, so it cannot pull the image off its own region
     * however far it is dragged.
     */
    private fun drawCustomArt(
        canvas: Canvas,
        bitmap: android.graphics.Bitmap,
        region: android.graphics.RectF,
    ) {
        // Shared with the cropper, so what was chosen there is what appears here.
        val dest = ArtPlacement.destination(
            region, bitmap.width, bitmap.height,
            config.art.panX, config.art.panY, config.art.zoom,
        )
        canvas.save()
        canvas.clipRect(region)
        canvas.drawBitmap(bitmap, null, dest, artPaint)
        canvas.restore()
    }

    /** A local demonstration of the screens that the app currently supports. */
    private val demoSegments = listOf(
        DemoStep(8f, PAGE_READOUT),
        DemoStep(6f, PAGE_NOTICES),
        DemoStep(7f, PAGE_MEDIA, track = "Apple", artist = "Bladee", volume = 0.30f),
        DemoStep(4f, PAGE_MEDIA, track = "Apple", artist = "Bladee", playing = false, volume = 0.72f),
        DemoStep(7f, PAGE_MEDIA, track = "Apple", artist = "Bladee", volume = 0.55f),
        DemoStep(7f, PAGE_READOUT, charge = true),
    )

    private class DemoStep(
        val seconds: Float,
        val page: Int,
        val charge: Boolean = false,
        val track: String = "",
        val artist: String = "",
        val playing: Boolean = true,
        val volume: Float = -1f,
    )

    /** Held, not rebuilt: see demoWeather. */
    private var demoWeatherReading: com.newrearui.launcher.data.WeatherReading? = null
    private val demoWeatherClock = java.util.Calendar.getInstance()

    /**
     * Demo mode's weather: a fixed light rain for "Somewhere", day or night by the clock,
     * so the line and the rain appear in the filmed loop without a network.
     *
     * HELD RATHER THAN MADE. Every frame asks for this — the line on one page, and the
     * glass on all of them — so a reading built each time is garbage at the display's
     * full rate for a fact that changes twice a day. Rebuilt when the sky flips between
     * day and night, and when the one being held has aged out, because Auto refuses a
     * reading older than two hours and a filmed loop can run longer than that.
     */
    private fun demoWeather(): com.newrearui.launcher.data.WeatherReading? {
        demoNow() ?: return null
        val now = System.currentTimeMillis()
        demoWeatherClock.timeInMillis = now
        val day = demoWeatherClock.get(java.util.Calendar.HOUR_OF_DAY) in 7..19
        val held = demoWeatherReading
        if (held != null && held.isDay == day && held.isFresh(now)) return held
        return com.newrearui.launcher.data.WeatherReading(
            12f, 61, isDay = day, place = "Somewhere", fetchedAt = now,
        ).also { demoWeatherReading = it }
    }

    /** The reset column's text for this row, or null when the demo is off. */

    /** Where the volume arc should sit, or null to read the phone's own. */
    private fun demoVolume(): Float? {
        val step = demoNow() ?: return null
        return if (step.volume < 0f) null else step.volume
    }

    /** The fill this row should show, or null when the demo is off. */

    /**
     * The ten notifications the demo shows instead of the real ones.
     *
     * NOT SOMEBODY'S ACTUAL MESSAGES. The whole point of the notification page is that it
     * holds what has just come in, and the whole point of the demo is that it gets filmed
     * — so the honest default is the one that does not publish a stranger's WhatsApp to
     * whoever watches the video. Written rather than borrowed, and dull on purpose.
     */
    /**
     * REAL ICONS, WITHOUT IMPORTING ANY.
     *
     * drawNoticeRow already asks the PackageManager for an app's icon by package name —
     * that is how a real notification gets its badge — so a written notification only
     * needs to claim a package that is actually on the phone and the icon arrives by
     * itself. Nothing to bundle, nothing to keep in step with a rebrand, and nothing that
     * puts somebody else's trademark in this repository.
     *
     * Each entry names a first choice and falls back through the alternatives until one
     * is installed, because no two phones carry the same apps. If none of them are, the
     * row draws without a badge exactly as it does for an app that has been uninstalled
     * since its notification arrived — which is a real case, and already handled.
     */
    private val demoPackages = listOf(
        listOf("com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging"),
        listOf("com.google.android.calendar", "com.android.calendar", "com.miui.calendar"),
        listOf("com.google.android.gm", "com.android.email", "com.microsoft.office.outlook"),
        listOf("com.google.android.apps.photos", "com.miui.gallery", "com.android.gallery3d"),
        listOf("com.google.android.apps.maps", "com.waze"),
        listOf("com.google.android.deskclock", "com.android.deskclock"),
        listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.miui.player"),
        listOf("com.android.chrome", "com.brave.browser", "org.mozilla.firefox"),
        listOf("com.android.settings"),
        listOf("com.android.vending", "com.xiaomi.market"),
    )

    /** The first of [demoPackages]'s candidates that this phone actually has. */
    private val demoResolved: List<String> by lazy {
        val pm = context.packageManager
        demoPackages.map { candidates ->
            candidates.firstOrNull { pkg ->
                runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
            } ?: candidates.first()
        }
    }

    private val demoNotices = listOf(
        Notice("Messages", "com.google.android.apps.messaging", "Sam", "on my way, 10 min"),
        Notice("Calendar", "com.google.android.calendar", "Standup", "in 15 minutes"),
        Notice("Mail", "com.google.android.gm", "Invoice #2231", "has been paid"),
        Notice("Photos", "com.google.android.apps.photos", "3 new memories", "from last August"),
        Notice("Maps", "com.google.android.apps.maps", "Traffic on the A3", "12 min slower than usual"),
        Notice("Weather", "com.google.android.apps.weather", "Rain at 4pm", "18 degrees, light wind"),
        Notice("Podcasts", "com.google.android.apps.podcasts", "New episode", "The Long Now, 42 min"),
        Notice("Bank", "com.google.android.apps.walletnfcrel", "Card payment", "GBP 4.20 at a coffee shop"),
        Notice("Clock", "com.google.android.deskclock", "Alarm set", "for 07:00 tomorrow"),
        Notice("Files", "com.google.android.documentsui", "Backup finished", "1.2 GB copied"),
    )

    /** The history the page should draw: invented while filming, real otherwise. */
    private fun shownHistory(): List<Notice> =
        if (demoNow() != null) demoNotices.mapIndexed { i, n ->
            n.copy(pkg = demoResolved.getOrElse(i) { n.pkg })
        } else history

    private var demoStartedAt = 0L
    private var demoStep = -1

    /** Which segment the loop is in, or null when the demo is off. */
    private fun demoNow(): DemoStep? {
        // BOTH ENDS, not just the switch. The setting is written to a file that survives
        // an upgrade, so a panel that had the demo on in a debug build and was then given
        // a release one would come up inventing its readings with no way to turn it off —
        // the switch that set it is not in that build. Refused here as well, which makes
        // the flag inert rather than merely unreachable.
        if (!BuildConfig.DEBUG || !config.demoMode) return null
        if (demoStartedAt == 0L) demoStartedAt = frameNowMs
        val total = demoSegments.sumOf { it.seconds.toDouble() }.toFloat()
        var t = ((frameNowMs - demoStartedAt) / 1000f) % total
        for (step in demoSegments) {
            if (t < step.seconds) return step
            t -= step.seconds
        }
        return demoSegments.last()
    }

    /**
     * Turn the page, and light the cell, on the loop's own schedule.
     *
     * Called once a frame from the draw. The page is SETTLED rather than jumped to, so the
     * demo shows the same movement a thumb would produce — the point is to film the
     * transition, not to arrive.
     */
    /** The made-up track's cover (res/raw/preview_cover.jpg, as the front preview's) as a file. */
    private fun demoCover(): String = runCatching {
        val file = java.io.File(context.cacheDir, "demo-cover.jpg")
        if (!file.exists()) context.resources.openRawResource(com.newrearui.launcher.R.raw.preview_cover).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        file.path
    }.getOrDefault("")

    private fun driveDemo() {
        val step = demoNow() ?: run {
            demoStep = -1
            // Handed straight back, so switching the demo off does not leave the panel
            // showing a track nobody is playing.
            demoOwnsMedia = false
            return
        }
        // Asked as the demo starts, so the sheet is there before the media page comes round.
        fetchDemoLyrics()
        // A demo that lets the display doze halfway through a take is not a demo.
        animating = true
        keepAwakeFor()
        val index = demoSegments.indexOf(step)
        if (index == demoStep) return
        demoStep = index
        pager.settleTo(step.page, frameNowMs)
        // Fired on ENTERING the segment only, or the cell would restart every frame and
        // never fill.
        if (step.charge) showCharging(DEMO_CHARGE)
        // THE TRACK, pushed through the same door a real one comes in by — so the record
        // crosses and the name rolls over on its wheel exactly as they do for anybody
        // else. A demo that set the fields directly would show the new title already in
        // place, which is the one thing worth filming about a track change.
        if (step.track.isNotEmpty()) {
            // THE SONG'S OWN CLOCK: it runs while playing and holds while paused, across the
            // media segments, so the bar and the lyrics move as a real track's do.
            val now = SystemClock.elapsedRealtime()
            if (demoTrackAt == 0L) demoTrackPos = DEMO_TRACK_FROM_MS
            else if (demoTrackPlaying) demoTrackPos += now - demoTrackAt
            demoTrackAt = now
            demoTrackPlaying = step.playing
            val lrc = demoLrc
            demoOwnsMedia = true
            demoPushing = true
            showMedia(
                active = true, title = step.track, artist = step.artist,
                playing = step.playing,
                // The front preview's made-up record, so the film shows the same one it does.
                artPath = demoCover(),
                durationMs = DEMO_TRACK_MS,
                positionMs = demoTrackPos.coerceAtMost(DEMO_TRACK_MS),
                positionAtMs = now,
                lyricsLrc = lrc,
                lyricsFor = if (lrc.isEmpty()) "" else com.newrearui.launcher.data.RecordingKey.of(step.track, step.artist, DEMO_TRACK_MS / 1000L),
            )
            demoPushing = false
        } else {
            // Off the media page the song starts over next time round.
            demoTrackAt = 0L
        }
    }

    private var demoTrackPos = 0L
    private var demoTrackAt = 0L
    private var demoTrackPlaying = false
    @Volatile private var demoLrc = ""
    private var demoLyricsAsked = false

    /**
     * The demo track's synced lyrics, from LRCLIB as a real track's are (MediaWatcher), asked
     * once per process off the draw; the media segments come round long after it answers.
     */
    private fun fetchDemoLyrics() {
        if (demoLyricsAsked) return
        demoLyricsAsked = true
        Thread {
            demoLrc = runCatching {
                com.newrearui.launcher.data.LyricsApi(okhttp3.OkHttpClient())
                    .fetch("Apple", "Bladee", "Apple", DEMO_TRACK_MS / 1000L)
            }.getOrNull().orEmpty()
            android.util.Log.i("NewRearUiDemo", "demo lyrics: ${if (demoLrc.isEmpty()) "none" else "${demoLrc.lines().size} lines"}")
        }.apply { isDaemon = true; name = "demo-lyrics"; start() }
    }

    companion object {
        const val AOD_FADE_MS = 500L
        private const val BOTTOM_SLIDER_HIDE_MS = 160f
        private const val AOD_EDGE_ANIM_MS = 500f
        private const val GLASS_EFFECT_MS = 380f
        private const val GLASS_COLOR_MS = 180f

        /** Combined backdrop blackout fraction across AOD fade, double-tap sleep, and non-AOD wake blackout. */
        internal fun backdropFadeAmount(
            aodFade: Float,
            sleepBackdropFade: Float,
            wakeBlackoutAlpha: Float,
        ): Float = maxOf(aodFade, sleepBackdropFade, wakeBlackoutAlpha).coerceIn(0f, 1f)

        /** Halo mask opacity that stays 0 once an unlock bloom has run past its 376 ms window. */
        internal fun bloomHaloOpacity(bloomStart: Long, bloom: Float): Float =
            if (bloomStart > 0L && bloom < 0f) 0f else IdleMotion.opacity(bloom)
        private const val AOD_POWER_SAVE_AFTER_MS = 5_000L
        private const val AOD_DIM_FRAME_MS = 200L
        /** the battery figure's distance above the clock's figures — see clockBatteryBaseline */
        const val AOD_BATTERY_GAP = 18f
        /** how dark always-on makes everything but the slider */
        const val AOD_VEIL_ALPHA = 0.6f
        /** air either side of the clock inside its undimmed band, and how far under its baseline the band goes */
        const val AOD_BAND_BELOW = 4f
        const val AOD_BAND_AIR = 28f
        /** The share of a change of face, at each end, in which the always-on band's edges move (bandToward). */
        const val BAND_EDGE = 0.2f
        const val DIAL_BAND_AIR = 14f
        /** Room over and under the clock on end, in always-on's band, for its figures' halo: in the figures' size. */
        const val AOD_BAND_GLOW = 0.2f
        /** and the slider's own, lighter one */
        const val AOD_SLIDER_VEIL_ALPHA = 0.15f
        /**
         * How often [redrawTick] reschedules itself. Chosen to be frequent enough
         * that the ±4px/10-minute drift reads as a slow wander rather than a single
         * jump (40 steps per cycle) and that a fresh `⟳ Nm` reading never lags more
         * than this far behind the real minute it crossed — but far from tight
         * enough to matter for battery or CPU on a canvas this simple. Not something
         * StalenessTest can cover: it drives a real Handler/Looper tied to this
         * View's window, which is UI glue, not the pure clock math in staleLabel/
         * driftOffset — same split this file already draws between companion
         * functions (tested) and onDraw/drawRing/drawBars/etc. (not).
         */
        /**
         * Masthead baseline, and the size of the square the mark is drawn into.
         * The mark's box is bottom-aligned to the text baseline so the two sit on one
         * line regardless of the font's own metrics.
         */
        /**
         * Opacity of the background fill, 0..255.
         *
         * Not a style knob — it trades two things off against each other. At 255 the
         * panel is the Tomorrow Night ground the palette was designed against, and
         * nothing shows through. At 0 the system wallpaper shows through completely and
         * the panel stops working entirely (see onDraw for what that failure looks
         * like). This sits between: enough coverage to keep occluding the sub-screen
         * launcher and to keep the near-black bar tracks legible, while the wallpaper
         * still reads through it.
         */

        /**
         * The canvas side's two vertical rules. Everything on the right of the panel
         * lines up on one or the other: labels and the masthead at CONTENT_LEFT, bars
         * and the maker's mark between BAR_LEFT and BAR_RIGHT.
         *
         * These were four separate literals spread across drawBars, drawTitle and
         * drawMark. Sharing them is what makes "the mark is the same width as the bars"
         * a fact of the layout rather than a coincidence that survives until someone
         * retunes one of the margins.
         */
        private const val CONTENT_LEFT = Panel.CUTOUT_RIGHT + 34f
        private const val CONTENT_RIGHT = Panel.WIDTH - 34f
        
        private const val BAR_LEFT = CONTENT_LEFT + 112f
        /**
         * Each row is four columns: label, bar, percentage, time-to-reset. The last two
         * are derived backwards from the panel edge so the bar absorbs the remaining
         * width — adding the time column had to take its space from somewhere, and the
         * bar is the only element that reads fine at any length.
         *
         * Widths are sized against the worst case each column can hold: "100%" at 21f
         * for the percentage, "3d17h" at 18f for the time.
         */
        private const val TIME_RIGHT = CONTENT_RIGHT
        private const val PCT_RIGHT = CONTENT_RIGHT - 82f
        private const val BAR_RIGHT = PCT_RIGHT - 68f

        /**
         * Maker's mark. Spans exactly the bar column (BAR_LEFT..BAR_RIGHT) at the
         * user's request, so its edges line up vertically with every bar above it.
         *
         * The height is derived from the drawable's own 405x102 viewport rather than
         * chosen, so the fan is never stretched: fixing the width to the bar column and
         * also hand-picking a height is exactly how an aspect-ratio distortion gets
         * baked in unnoticed.
         */
        private const val MARK_H = (BAR_RIGHT - BAR_LEFT) * 102f / 405f
        private const val MARK_BOTTOM = 26
        /** Lift the unlock slider slightly so its blur halo breathes cleanly above the bottom edge. */
        private const val LOCK_SLIDER_LIFT = 22f
        /** Dimness behind the unlock slider: lighter so content stays bright behind the slider. */
        private const val LOCK_WAKE_DIM = 0.22f

        /**
         * Mascot size and gait. Raising the frame rate raises the redraw rate of the
         * WHOLE view, which is the real cost on an always-on display — 83ms is 12fps.
         */
        
        private val MASCOT_STOPS = floatArrayOf(0.45f, 0.80f)

        private const val ACCENT_ORANGE = 0xFFD97757.toInt()
        private const val ACCENT_WORK = 0xFF006EFF.toInt()

        private const val ROW_PITCH = 33f

        /** Nominal mascot height in panel units; each clip scales it by its own factor. */
        const val MASCOT_HEIGHT = 62f
        // 1.5x the original 125ms pace, at the user's request. Every clip shares it, so
        // the 8-frame and 36-frame animations stay in step rather than one appearing to
        // play in slow motion.
        private const val MASCOT_FRAME_MS = 83L

        /** Room around a ring's band for its feathered edge. See the ring lens. */
        private const val RING_FEATHER = 2f
        /** How much over a ring's band each way is kept with it when the page goes down: its thumb, its feathered edge. */
        private const val RING_KEEP = 10f

        /** What is behind the readout, for now. */
        private const val COMING_SOON = "COMING SOON"

        /** Big, because there is nothing else on this screen to be big next to. */
        private const val COMING_SIZE = 58f

        /** How far down the panel it sits — above the mascot's row, not across it. */
        private const val COMING_AT = 0.42f

        /** How much of the disc's radius the controller spans, across its widest. */
        private const val GAMEPAD_SPAN = 1.30f

        /**
         * How much bigger the glass bubble is than the filled disc it replaced.
         *
         * A filled disc ends where its colour ends and needs no more room than the mark
         * inside it. Glass ends at a RIM, and a rim drawn tight around a controller reads
         * as a lens clamped to it rather than as a button it is sitting on.
         */
        private const val GAMEPAD_DISC = 1.42f

        /**
         * How much room the speaker's bubble keeps around its contents.
         *
         * Between the two attempts either side of it: centred on the glyph it was far too
         * generous behind the cone, and sized to exactly enclose the contents it was too
         * tight all round. This is the middle, and it is air rather than waste because the
         * bubble is centred on what it holds now.
         */
        private const val SPEAKER_BUBBLE_ROOM = 1.40f

        /** Air between the outermost wave and the glass holding it. */
        private const val SPEAKER_WAVE_MARGIN = 0.12f

        /**
         * How long the record takes to swing from one side of its shake to the other.
         *
         * Half a second, which is slow enough to read as weight rather than as vibration.
         * At a fifth of a second the disc buzzed: the eye tracks the motion instead of the
         * record, and a turntable's play is a slow lean, not a shiver.
         */
        private const val VINYL_WOBBLE_MS = 500f

        /**
         * How far it goes, per step. See vinylWobble.
         *
         * A third of a degree at most, which is far less than it sounds like it should be
         * and took three goes to believe. Five degrees read as a record being shaken; one
         * still read as a record being nudged. At this diameter even a third of a degree
         * moves the rim by a couple of units, and that is the whole budget — a deck's play
         * is the kind of thing you only notice once it stops.
         */
        private const val VINYL_WOBBLE_MIN = 0.12f
        private const val VINYL_WOBBLE_MAX = 0.34f

        /** The overlay groups, in the order they stack over the panel. See drawOverlays. */
        private const val GROUP_RINGS = 4
        private const val GROUP_OVER = 5
        private const val GROUP_WIDGETS = 6
        private const val GROUP_BUTTONS = 0
        private const val GROUP_LOCK = 1
        /** Always-on's notification icons: the count's pill and its figures, and how long an icon takes to move up a place. */
        private const val BADGE_TEXT = 15f
        private const val BADGE_PILL_H = 21f
        private const val BADGE_PILL_PAD = 6f
        /** From one icon to the next as they come out of the camera with always-on, and go back into it. */
        private const val BADGE_STAGGER_MS = 40L
        /** How many live activities' apps stand round the top camera in always-on. */
        private const val LIVE_BADGES = 3
        /** The green glass pill on a live activity's icon in always-on. */
        private const val LIVE_PILL_W = 22f
        private const val LIVE_PILL_H = 13f
        private const val LIVE_GREEN = 0xFF34E07A.toInt()
        /** A live activity's card: its margins, its app's icon, its picture, its progress bar. */
        private const val LIVE_PAD = 30f
        private const val LIVE_TOP = 34f
        private const val LIVE_ICON = 64f
        private const val LIVE_PICTURE = 60f
        private const val LIVE_ARROW_TINT = 0.38f
        private const val LIVE_PHOTO_MIN = 0.22f
        private const val LIVE_PHOTO_MAX = 0.34f
        private const val LIVE_PHOTO_GAP = 10f
        private const val LIVE_PICTURE_BIG = 104f
        // A countdown's hourglass: the square it turns in, at its biggest and at the least worth
        // drawing; how far under the square's middle the glass's foot stands, and how much of the
        // square it needs clear above that foot while it turns (both as shares of the square).
        private const val LIVE_HOURGLASS = 250f
        private const val LIVE_HOURGLASS_MIN = 120f
        private const val LIVE_HOURGLASS_FOOT = 0.393f
        private const val LIVE_HOURGLASS_ROOM = 0.863f
        private const val LIVE_BAR_H = 12f
        private const val LIVE_BAR_BOTTOM = 58f
        /** A card's buttons: a row of pills along its bottom. */
        private const val LIVE_ACTION_H = 54f
        private const val LIVE_ACTION_GAP = 12f
        private const val LIVE_ACTION_BOTTOM = 22f
        private const val LIVE_ACTION_TEXT = 25f
        private const val LIVE_ACTION_LIT_MS = 260L
        /** An alarm's slider: as tall as this, back to the middle in this long, and held at an end this long for the alarm to go. */
        private const val DEMO_LIVE = "demo|"
        private const val DEMO_LIVE_TURN_MS = 3_000L
        private const val LIVE_SLIDE_H = 68f
        private const val LIVE_SLIDE_BACK_MS = 240f
        private const val LIVE_MORPH_MS = 420f
        private const val LIVE_SIDE_MS = 320f
        private const val LIVE_PRESS_AGAIN_MS = 700L
        /** A picture's own buttons: numbered as no notification's action is. */
        private const val PHOTO_LOCK = -10
        private const val PHOTO_CLOSE = -11
        private const val PHOTO_BUTTON = 56f
        private const val KEY_SNAP_TEXT = "snap_text_size"
        private const val PHOTO_CHROME_MS = 220f
        /** Shared words: their largest and smallest type, and a line's height in the type's size. */
        private const val PINNED_TEXT_MAX = 64f
        private const val PINNED_TEXT_MIN = 26f
        private const val PINNED_LINE = 1.22f
        /** Something shared arriving: how long its wash and edge take, and the edge's corner. */
        private const val SHARE_ARRIVE_MS = 1500f
        /** From the front's card setting off to its coming over the top here: the front's tip-over, less a little. */
        private const val SHARE_DELAY_MS = 620L
        private const val SHARE_CORNER = 92f
        private const val LIVE_LEAVE_WAIT_MS = 650L
        /** The plain buttons over a slider: their height and type. */
        private const val LIVE_TOP_H = 46f
        private const val LIVE_TOP_TEXT = 22f
        private const val LIVE_SLIDE_SENT_MS = 1500L
        private const val LIVE_BEAD = 12f
        /** The clock on the live activities' panel: its figures at this much of the clock page's, and its AM/PM at this much of that. */
        private const val LIVE_CLOCK_SCALE = 0.42f
        private const val LIVE_CLOCK_MARKER = 0.5f
        /** How light the ground is where the ink starts to go from white to black, and where it is black. */
        private const val LIVE_INK_FROM = 0.42f
        private const val LIVE_INK_TO = 0.52f
        /** A progress in stretches: the gap between two, and the size of what rides its head. */
        private const val LIVE_SEG_GAP = 7f
        private const val LIVE_RIDER = 34f
        /** Where the ground's flowing bands lie: one field for the whole panel, whichever card is up. */
        private const val LIVE_GROUND_SEED = 1.7f
        /** Its words: the title's size and line, and the text's. */
        private const val LIVE_TITLE = 46f
        /** The app's name beside its icon: its figures as tall as the icon's side allows. */
        private const val LIVE_NAME = 44f
        private const val LIVE_TITLE_STEP = 54f
        private const val LIVE_TEXT = 27f
        private const val LIVE_TEXT_STEP = 37f
        /** The bar at the right edge that says something is live. */
        private const val LIVE_MARK_W = 5f
        private const val LIVE_MARK_H = 64f
        private const val BADGE_PILL = 0xF01A1A1E.toInt()
        private const val BADGE_MOVE_MS = 320f
        private const val GROUP_NOTICE = 2
        private const val GROUP_CHARGE = 3

        /** Icon height for the clock and battery, matched to the extras' text size. */
        /**
         * How long the ripple takes to cross the panel.
         *
         * Slower than a bar settling. A bar easing is news arriving and should be
         * glanceable; this is the whole readout leaving, and at 1.8s it looked like a
         * glitch rather than a decision.
         */
        private const val RIPPLE_MS = 1200f

        private const val CLOSE_STROKE = 3f

        /**
         * Just clear of the display cutout, on the artwork's centre line.
         *
         * The left 296 units of this panel are a CUTOUT — the physical camera glass the
         * rings are drawn around. There is no display there and, crucially, no digitizer:
         * a button at x=43 was drawn perfectly and could not be pressed, because nothing
         * on that side of the panel can be. Anything interactive has to live right of
         * Panel.CUTOUT_RIGHT.
         *
         * Inset from the cutout by the same margin the camera keeps from the right edge,
         * and centred on the artwork's line like the camera is, so the two buttons and
         * the mark share one row across the panel.
         */
        /**
         * The left edge of everything that can be drawn OR pressed.
         *
         * The panel's left 296 units are the cutout — camera glass, no display and no
         * digitizer — so this is the cutout plus the margin the rest of the panel keeps
         * from its edges.
         */
        private const val CONTENT_EDGE = (Panel.CUTOUT_RIGHT + MARK_BOTTOM).toFloat()

        private const val CLOSE_R = 19f
        private const val CLOSE_CX = CONTENT_EDGE + CLOSE_R

        /**
         * TOP left, not bottom left, and it moved there to make room.
         *
         * It sat on the artwork's centre line, which put it in the only clear space on
         * the bottom band — the space the media row's cover now occupies. There is
         * nothing else in the top-left corner: the rings are drawn inside the cutout and
         * end at 278, and the masthead is centred on the bar column and cannot reach
         * left of 377 at its longest permitted title (see TitleLimits, which caps it at
         * 16 characters). That leaves this corner empty and reachable.
         *
         * Mirrors the bottom margin so the button sits the same distance from its corner
         * as the camera does from the opposite one.
         */
        private const val CLOSE_CY = MARK_BOTTOM + CLOSE_R

        /** Camera button height in panel units; its width follows the glyph's aspect. */
        private const val CAMERA_H = 30f
        /** on the clock page with no readout: the column in the rings' bay the camera sits on, and the controller under it */
        private const val RING_BAY_X = 330f
        private const val CORNER_BUTTON_GAP = 16f

        /**
         * The media row's right edge: where the camera button starts, less a gap.
         *
         * NOT the bar column's right edge, which is where it used to stop. The row is
         * three things side by side and the bars are one thing; stopping the row where
         * the bars stop left 80 units of empty panel between it and the camera while the
         * track title was being clipped at thirteen characters.
         *
         * Derived from the camera's own placement rather than measured against it, so
         * the two cannot drift apart. Held whether or not the camera is drawn — a row
         * whose width depended on another switch would resize when that was toggled.
         */
        private fun mediaRight(theme: com.newrearui.launcher.data.PanelTheme): Float {
            val bottom = (Panel.HEIGHT - MARK_BOTTOM - MARK_H / 2f) + CAMERA_H / 2f
            val right = Panel.WIDTH - (Panel.HEIGHT - bottom)
            return right - CAMERA_H * Glyphs.aspect(PanelIcons.CAMERA, theme) - MEDIA_CAMERA_GAP
        }

        /**
         * Between the last transport button and the camera.
         *
         * WIDER than the gap inside the row, deliberately, and this is the one place the
         * even spacing does not apply. The camera is not part of the player — it opens
         * another app — and at the row's own spacing it read as a fourth transport
         * button. The three belong together; this says the next thing does not.
         */
        private const val MEDIA_CAMERA_GAP = 44f

        /**
         * How far outside the drawn glyph a touch still counts.
         *
         * Generous, and it has to be: 30 panel units on a 904-unit panel is a few
         * millimetres of glass on the back of a phone being held rather than looked at.
         * The target is what the finger needs; the glyph is only what says it is there.
         */
        private const val CAMERA_SLOP = 26f

        /** How long a notification holds the strip before it retracts. */
        /** The charging cell's ink. See ChargeOverlay for the shape and the timings, LiquidCellPainter for the rest. */
        internal const val CHARGE_LIQUID_ALPHA = 0x66
        internal const val CHARGE_RIM_ALPHA = 0x99
        internal const val CHARGE_RIM = 2f

        private const val NOTICE_MS = 5_000L

        /**
         * The shortest a notice stays up when another is waiting behind it.
         *
         * Long enough to read a name and a line of text, which is all the strip carries.
         * Below about this the burst becomes a flicker of half-read messages and the
         * queue is worse than no queue at all.
         */
        private const val MIN_SHOW_MS = 3_000L

        /** How many notices may wait. Beyond this the OLDEST unshown one is dropped. */
        private const val MAX_QUEUED = 8

        /** How long one item takes to replace another on the wheel. */
        private const val WHEEL_MS = 300f

        /** How long the strip takes to arrive or leave. */
        private const val SLIDE_MS = 260f
        /** How far up from the bottom edge a finger goes before its pull is the portal's, not the page's: under the pager's slop. */
        private const val PORTAL_TAKE = 6f
        /** A notification's headline while the back is locked (backLocked). */
        private const val LOCKED_NOTICE = "New notification"

        /**
         * How long the artwork takes to hand the slot over, and the play glyph to
         * become the pause glyph.
         *
         * Shorter than the notification's SLIDE_MS. That strip is 143 units tall and
         * crosses a third of the panel; this travels 70 and is a button changing under
         * a finger that has just pressed it. The same duration over a fifth of the
         * distance reads as lag.
         */
        private const val MEDIA_MS = 200f
        /** AOD's slider retracts slowly enough to remain visible as it leaves. */
        private const val AOD_LOCK_RETRACT_MS = 420f

        /**
         * The lock's wording and type.
         *
         * Short enough to fit beside the knob at rest, and an instruction rather than a
         * state — "LOCKED" would say what is wrong where this says what to do, and the
         * panel already looks locked.
         */
        private const val LOCK_LABEL = "SWIPE TO UNLOCK"
        private const val LOCK_TEXT = 19f

        /** Dim. It is a hint under a knob, not a heading. */
        private const val LOCK_TEXT_ALPHA = 150f

        /** The chevron on the knob: how tall, and how heavy. */
        private const val LOCK_CHEV = 20f
        private const val LOCK_CHEV_W = 3f

        /**
         * How far above and below the slider's band a touch still counts.
         *
         * Wide, because it can be: while the panel is locked the slider is the only
         * target on it, so there is nothing for a generous band to take a press from.
         * The X axis carries the whole gesture and is not loosened.
         */
        private const val LOCK_BAND_SLOP = 60f

        /**
         * The colour the instruction is revealed in under the indicator: the app's accent,
         * as the front shows it.
         */
        private const val LOCK_REVEAL = com.newrearui.launcher.ui.glass.Ink.ACCENT

        /** Slack around a faded corner glyph, covering its margin and the drift. */
        private const val FADE_PAD = 60f

        /**
         * The least time a lock may last before it can put the display out.
         *
         * Covers the gap between the lock being armed and the notification it was armed
         * for arriving — see the check in onDraw. Comfortably shorter than the shortest
         * thing it can be waiting on (a notice holds for three seconds, the charging cell
         * for five), so it never cuts anything short.
         */
        private const val LOCK_MIN_MS = 1_500L
        /** How long the unlock slider stays up in always-on after tapping to wake. */
        private const val AOD_LOCK_MS = 5_000L

        /** What the banner may take to start, past the card reaching the panel: its layer, a rear still lighting. */
        private const val BANNER_SLACK_MS = 600L

        /**
         * The scrolling media line: how fast, how far apart the two copies run, and how
         * long it holds still at the start of each lap.
         *
         * Slow on purpose. This is read at arm's length, over someone's shoulder, on a
         * panel nobody is staring at — 40 units a second is about two characters, which
         * is a reading pace rather than a ticker's.
         *
         * The gap must exceed the widest column this can be given (243 units, the band
         * with no cover in it), or the chasing copy arrives before the first has left
         * and the line reads as doubled.
         */
        /**
         * How long the transport state must hold before the glyph believes it.
         *
         * See settlePlaying. Long enough to cover a player's load gap on a skip, short
         * enough that a deliberate pause still feels answered.
         */
        private const val MEDIA_SETTLE_MS = 500L

        /**
         * How long a track change suspends the play/pause verdict for.
         *
         * Generous, because the cost of being wrong in this direction is a pause taking a
         * moment longer to show on a track you just skipped, and the cost in the other is
         * the button flicking under the finger that pressed it.
         */
        private const val SKIP_GUARD_MS = 2_000L

        /**
         * How long a position stamped before a track change is disbelieved.
         *
         * Bounded, because a player that never refreshes its stamp would otherwise leave
         * the dial pinned at the beginning for the whole track. Long enough to cover the
         * gap, short enough that being wrong costs seconds rather than a song.
         */
        private const val POSITION_TRUST_MS = 3_000L

        /** How long the panel waits for the player to answer its own play/pause press
         *  before going back to treating reports with the usual suspicion. */
        private const val EXPECT_MS = 3_000L

        /**
         * How long a full page takes to settle after a release.
         *
         * Longer than any other movement on this panel, and it should be: everything
         * else here is a strip or a glyph, and this is the entire surface travelling its
         * own height. PanelPager shortens it in proportion to the distance actually
         * left, so a release near the edge still lands at once.
         */
        private const val PANEL_PREFS = "rear_panel"
        private const val KEY_PAGE = "page"
        private const val KEY_LOGICAL_PAGE = "logical_page"
        private const val KEY_HISTORY = "notices"
        const val KEYLESS = "keyless:"
        /** The Info page's notifications, put away by a swipe to the right. */
        private const val FIELD_SEP = "\u0001"
        private const val RECORD_SEP = "\u0002"

        private const val PAGE_SETTLE_MS = 280f

        /** How long the volume ring takes to catch up with a step. Short: it is
         *  following a finger, not settling to a poll. */
        /** How quickly the volume ring catches up when the volume changes from
         *  somewhere else. Short — it is confirming a change, not settling to a poll. */
        private const val VOLUME_EASE_MS = 130f

        /**
         * How long the playback dial takes to wind back when a track ends.
         *
         * Longer than the volume's, and for the opposite reason: the volume is following
         * a finger and must not lag it, while this is a movement nobody asked for and
         * should be seen happening.
         */
        private const val PLAYBACK_EASE_MS = 550f

        /**
         * How far the playback reading must move to count as a jump rather than a tick.
         *
         * One frame of an ordinary track advances the dial by about eight
         * hundred-thousandths; a track change moves it by tenths. Anything between is
         * a seek, and easing one of those is right.
         */
        private const val PROGRESS_JUMP = 0.01f

        /** How far a finger travels before the panel decides what the gesture is. */
        private const val DRAG_SLOP = 16f
        /** The control centre's blur at full, in panel units (the front's portal preview blurs by it too), and its dim. */
        internal const val CC_BLUR = 64f
        /** Lighter backdrop blur for default non-see-through glass panes (less blur than CC_BLUR so refraction stays visible). */
        internal const val CC_SOFT_BLUR = 12f
        private const val CC_DIM = 0.25f
        /** Perpetual Gaussian blur radius (in panel units) and darker scrim behind the pulled-up fullscreen Widgets page. */
        private const val WIDGETS_BG_BLUR = 44f
        private const val WIDGETS_BG_BLUR_STEPS = 88
        private const val WIDGETS_BG_DIM = 0.34f
        /** How often a brightness drag writes the setting, at most. */
        private const val BRIGHT_SEND_MS = ControlCenter.SEND_MS
        /** How long a new brightness reading takes to pour in, and the button's colour to change. */
        private const val BRIGHT_POUR_MS = ControlCenter.POUR_MS
        private const val AUTO_FADE_MS = ControlCenter.SWITCH_MS

        /** The stroke through a muted speaker. */
        /** The waves beside the cone, as fractions of the glyph's height. */
        private const val WAVE_FIRST = 0.34f
        private const val WAVE_STEP = 0.24f
        private const val WAVE_STROKE = 0.09f

        /** How much of each circle is drawn, in degrees, centred on straight out. */
        private const val WAVE_SPREAD = 108f

        /** The most the speaker ever shows — see MediaPage.volumeWaves. */
        private const val WAVE_MAX = 3

        /**
         * How long a wave takes to travel out of the cone, or back into it.
         *
         * Quick. This is feedback on a control being turned, not an event: a drag across
         * the volume strip crosses both thresholds in well under a second, and a wave
         * still ambling outward while the next one leaves would read as lag.
         */
        private const val WAVE_MS = 220f

        private const val MUTE_SLASH = 2.5f

        /** How far outside the volume column a touch still counts. It is 10 units wide
         *  and this is the back of a phone. */
        private const val VOLUME_SLOP = 30f

        /** What a title on the media page may occupy before it is cut. Centred, so the
         *  binding limit is twice the distance to the nearer edge. */
        private val PAGE_TEXT_WIDTH =
            2f * (MediaPage.centreX(Panel.WIDTH.toFloat(), Panel.CUTOUT_RIGHT.toFloat()) -
                Panel.CUTOUT_RIGHT - MediaPage.MARGIN)

        /**
         * The vinyl: how fast it turns, and where its groove, label and spindle sit as
         * fractions of the radius.
         *
         * 100 degrees a second — a little over 16rpm, well under a record's 33. A real
         * speed on a 70-unit disc is a blur rather than a record, and this is meant to be
         * read from across a room as "it is playing" rather than measured.
         */
        private const val VINYL_DEG_PER_MS = 0.1f

        /**
         * How much music one revolution of the record represents.
         *
         * Ten seconds. Nothing like a real record — 33 rpm is one turn per 1.8s — and
         * that is the point: this disc is a readout as much as an object, and at record
         * speed a scrub is a blur and ordinary playback is a flicker on an always-on
         * panel. Slow enough to follow with the eye makes winding legible AS winding.
         */
        private const val SPIN_MS = 10_000f
        /** The record and the position this far apart (ms of music) is a seek, turned to in about [VINYL_SEEK_MS]; nearer, it is steered over [VINYL_STEER_MS]. */
        private const val VINYL_RESYNC_MS = 1_500f
        private const val VINYL_SEEK_MS = 160f
        private const val VINYL_STEER_MS = 4_000f
        /**
         * The record's material.
         *
         * BODY is black over the panel, not a shade of the row's colour — see drawVinyl.
         * Everything else is the row's tint at a low alpha, so the disc takes its
         * highlights from whatever colour the media row was set to.
         */
        private const val VINYL_BODY_ALPHA = 0xC4

        /** The cover on the label, held back so the buttons over it stay findable. */
        /** How far the empty part of the battery is held back. See the battery block. */
        private const val BATTERY_SHELL_ALPHA = 0x59

        /** The hairline around a square cover. Without it a dark sleeve on a black panel
         *  has no corners and therefore no size. */
        private const val SQUARE_EDGE = 1.4f
        private const val VINYL_LABEL_ALPHA = 0x55

        /** The unfilled part of the progress bar, against the row's tint. */
        private const val MEDIA_TRACK_ALPHA = 0x33

        private const val MARQUEE_SPEED = 40f
        private const val MARQUEE_GAP = MediaLayout.MARQUEE_GAP
        private const val MARQUEE_DWELL_MS = 1_800f

        /** How far the mini card's step must stay clear of the headline's curve. */
        private const val MINI_CORNER_CLEARANCE = 4f

        /**
         * The shadow the headline card casts on the cascaded one: how dark at the top
         * edge, and how far down it is spent.
         *
         * Half the card. Any further and it stops reading as depth and starts reading as
         * a darker card — the fade is only legible as a shadow while its end is visible.
         */
        private const val MINI_SHADOW_ALPHA = 0x8C
        private const val MINI_SHADOW_SPAN = 0.5f

        /** A quarter of the panel, which is what the strip was asked for. */
        private const val NOTICE_H = Panel.HEIGHT / 4f
        /**
         * The cards' left edge: clear of the cutout, not flush against it.
         *
         * Flush, the card ran straight into the lower ring, which is drawn around a
         * physical lens right up to the cutout boundary — two unrelated things touching
         * with no gap read as one object with a seam. Ten units is enough to say they
         * are separate without wasting width the text wants.
         */
        private val NOTICE_LEFT = Panel.CUTOUT_RIGHT + 10f

        private const val NOTICE_PAD = 26f

        /**
         * The mini card: how tall it is, how far it sits below the headline card, and
         * how far it is inset on each side.
         *
         * Inset MORE on the right than the left. The headline card runs to the panel
         * edge, so a mini card ending at the same place would look like a continuation
         * of it rather than a separate thing standing underneath.
         */
        private const val CASCADE_H = 76f

        /**
         * How long after the headline the mini card follows, and how long before it it
         * retracts. Same figure at both ends, so the stagger is symmetrical.
         */
        private const val MINI_LAG = 250L

        /**
         * How far the mini card steps in from the card above.
         *
         * The step is the only thing separating them, since they are flush against each
         * other and share a right edge — so it has to be enough to read as a shoulder
         * rather than as a rendering seam.
         */
        private const val MINI_INSET_LEFT = 34f
        private const val CASCADE_TEXT = 15f

        /** The app icon: how far its right edge sits from the panel edge, and its size. */
        private const val ICON_INSET = 48f
        private const val ICON_FRACTION = 0.56f

        /** What this phone's rear display reports, for when the display will not say. */
        private const val FALLBACK_CORNER = LiquidCellPainter.FALLBACK_CORNER
        /**
         * The panel's own control centre stands right of the panel's lens column, as all of the
         * panel is laid out (the shell's over a guest takes the rear's own: ShellControlCenter).
         */
        private const val CC_LENS_RIGHT = Panel.CUTOUT_RIGHT.toFloat()

        /**
         * How much smaller the strip's corner is than the screen's.
         *
         * The strip is roughly a quarter of the panel's height, so a corner sized for
         * the whole screen is proportionally four times too round on it.
         */
        private const val CORNER_DIVISOR = 3f

        // -- the glass notification ---------------------------------------------------

        /** The air between the headline and the group card below it. */
        private const val GLASS_NOTICE_GAP = 8f

        /** How much narrower the group card is, each side. Subordinate, not second. */
        private const val GLASS_MINI_INSET = 22f

        /** And how much shorter, so the two are not the same card twice. */
        private const val GLASS_MINI_SHRINK = 14f

        /** Rounded like a pane rather than like the display. */
        private const val GLASS_NOTICE_RADIUS = 22f

        /**
         * How opaque a glass card's ground is.
         *
         * Enough to read type against, little enough that the refraction underneath still
         * carries — an opaque pane is a card, and the whole point is that it is glass.
         */
        private const val GLASS_NOTICE_ALPHA = 0xB0

        /**
         * A target disc's radius, as a multiple of the glyph's height.
         *
         * Above a half, so there is glass visible around the mark rather than a rim
         * touching it. Below one, or three transport discs on 35-unit centres merge into
         * a single lozenge and stop reading as three things.
         */
        private const val DISC_RADIUS = 0.72f

        /** How tall one reading's row is. Shared with the mascots, which stand on it. */
        private const val BAR_ROW_H = 20f

        private const val CARD_PAD_X = 14f
        private const val CARD_PAD_TOP = 10f
        private const val CARD_PAD_BOTTOM = 8f

        /** Its corner. The notification cards' own, so one panel has one radius. */
        private const val CARD_RADIUS = 18f

        /** Air between two cards that would otherwise touch. */
        private const val CARD_GAP = 8f

        private const val BLOCKS_DROP = 6f

        // -- the glass bars, built as sliders -------------------------------------------
        //
        // Proportions taken from the reference component rather than invented: its track
        // is 6dp and its thumb 40x24, so a thumb is four times the track's height and
        // half again as wide as it is tall. Expressed against the row's height, which is
        // the only fixed thing here.

        /** How much of the row the track takes. The rest is the thumb standing proud. */
        private const val SLIDER_TRACK = 0.3f

        /** The thumb, as multiples of the row's height. */
        private const val SLIDER_THUMB_H = 1.05f
        private const val SLIDER_THUMB_W = 1.6f

        /**
         * The ring's thumb, as a multiple of the ring's own stroke.
         *
         * Above one, so it stands proud of the track the way the bar's does. The ring is
         * drawn around a camera lens and its stroke is 25 units, so this is a disc of
         * about 35 — a reading you can find at a glance from across a room.
         */
        private const val RING_THUMB = 1.4f

        /** How present the ring's unfilled track is. Muted, like the reference's. */
        private const val RING_TRACK_ALPHA = 0.36f

        /**
         * The play bar's thumb, as a multiple of its track height.
         *
         * Much larger than the bars' multiple, because the track it rides is much
         * thinner — four units against twenty. The thumb is what makes a four-unit line
         * into a control you can read a position off.
         */
        private const val MEDIA_THUMB = 4.5f

        private const val EXTRA_ICON_H = 20f
        /** the row's text: the extras paint's own size, which nothing else may leave behind */
        private const val EXTRA_TEXT_SIZE = 18f

        /** Line pitch when both extras are shown. */
        /** Short weekday names, Sunday first — Calendar.DAY_OF_WEEK is 1-based there. */
        private val DAYS = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")

        private const val EXTRA_LINE_H = 26f

        /** How far the corner block sits above where it used to. */
        private const val EXTRA_LIFT = 6f

        /** Air inside its card. */
        private const val EXTRA_PAD_X = 12f
        /** the air under the extras row in the bottom-right corner: the same as at its right */
        private const val CORNER_MARGIN = Panel.WIDTH - CONTENT_RIGHT - EXTRA_PAD_X
        private const val EXTRA_PAD_Y = 8f

        /** Between an icon and the text it introduces. */
        private const val EXTRA_ICON_GAP = 8f

        /** How many rows the corner block always reserves. See extrasCard. */
        private const val EXTRA_ROWS = 3

        private const val SINGLE_ACCOUNT_TOP = 24f

        private const val TITLE_BASELINE = 54f

        /** Half a cap height, near enough, for centring type on its ink. */
        private const val TITLE_OPTICAL = 0.36f

        /** Air inside the masthead's card. */
        private const val TITLE_PAD_X = 18f
        private const val TITLE_PAD_Y = 9f

        /** And inside the one behind a track's name. */
        private const val TRACK_PAD_X = 14f
        private const val TRACK_PAD_Y = 8f

        /** And inside the readout row's smaller one. */
        private const val ROW_CARD_PAD_X = 10f
        private const val ROW_CARD_PAD_Y = 6f
        private const val ROW_CARD_RADIUS = 12f

        /**
         * How long a name's card takes to spring to its new width.
         *
         * Short. It is not the movement anybody is meant to watch — it is the box getting
         * out of the way so the name can turn over inside it, and the roll is the part
         * with something to say.
         */
        private const val CARD_GROW_MS = 170f
/**
         * How long a value takes to travel from its old reading to its new one.
         *
         * This replaced a damped spring, at the user's request, and the reason is worth
         * keeping: the spring was underdamped (zeta 0.56) so that a change would
         * overshoot by about a tenth and settle back, which reads as physical. But a bar
         * is a bounded quantity. Heading to 94% it overshot past 100%, clamped flat
         * against the top, and crept back down; heading to 0% it went negative and
         * clamped at empty. The overshoot that makes a spring feel alive makes a
         * PERCENTAGE look wrong — it reports a value the data never held.
         *
         * A cubic in-out cannot pass its target, so there is nothing to clamp.
         */

        /**
         * How often the heartbeat looks up while the panel is dark.
         *
         * Not zero, because the runnable has to be somewhere to notice the panel is back
         * if every other signal failed; long, because that is the only thing it does. It
         * draws nothing at this interval — see redrawTick.
         */
        private const val DARK_TICK_MS = 60_000L

        /** How far back the notification page can be scrolled. */
        const val HISTORY_MAX = 10
        /**
         * And with Match the front notifications on (the owner, 2026-11-11: "we shouldn't limit
         * the notifications to only 10"): the list is the front's then, so it holds what the front
         * holds. Still a number, a large one: the list is handed to the shell whole, with its
         * apps' icons, in one binder call, and that has a size it cannot pass.
         */
        const val HISTORY_MATCHED_MAX = 60

        /** Where the readout sits in the pager now that something is above it. */
        const val PAGE_READOUT = 1
        const val PAGE_NOTICES = 0
        const val PAGE_MEDIA = 2
        const val PAGE_WIDGETS_AUTO = -2

        /**
         * How much of the panel the record still occupies from the notification page.
         *
         * A slice along the bottom, and no more. Enough that the page reads as sitting
         * above something rather than floating on nothing; little enough that the clock
         * and the date have plain background under them.
         */
        private const val VINYL_PEEK = 0.15f

        /** Long enough that the playback ring is visibly part-way round, not near an end. */
        /** Bladee's "Apple" as LRCLIB has it: 1:44. */
        private const val DEMO_TRACK_MS = 104_000L
        /** Just before its first line, so the lyrics start as the media page comes up. */
        private const val DEMO_TRACK_FROM_MS = 7_500L

        /** A charge worth filming: past the halfway mark, so the cell is visibly full. */
        private const val DEMO_CHARGE = 68

        /** The notification page's clock: big, because the page is otherwise empty. */
        private const val CLOCK_SIZE = 92f
        private const val CLOCK_BASELINE = 330f
        private const val CLOCK_DATE_SIZE = 28f
        /** The analog dial's band: from here down to the slider's band less [DIAL_CLEARANCE]. */
        private const val DIAL_TOP = 16f
        private const val DIAL_CLEARANCE = 12f
        /** The analog face's date row: its baseline, the air between its date and battery, and the dial's air under it. */
        private const val ANALOG_ROW_BASELINE = 48f // DIAL_TOP + DATE_SIZE + ROW_CARD_PAD_Y, declared below it
        /** Between the date text and the battery's card. */
        private const val ANALOG_CARD_GAP = 10f
        /** How far left of the dial's middle the row stands. */
        private const val ANALOG_ROW_LEFT = 24f
        private const val DIAL_GAP = 10f
        /** How long the second hand takes to come out of the minute hand, or go back in. */
        private const val PILL_SPLIT_MS = 460f
        /** The lamp's clock starts over after this long, so its seconds stay fine-grained: a jump in its glow once in hours. */
        private const val LAMP_LOOP_S = 10_000f
        /** How long the clock takes to change face, digital to analog or back. */
        private const val FACE_MORPH_MS = 740f
        /** How long the digital clock takes to stand on end, or lie back down. */
        private const val VERTICAL_MS = 520f
        /** Smooth timing for 12h/24h marker, leading zero slot, and clock/detail toggles. */
        private const val MARKER_ANIM_MS = 420f
        private const val LEAD_SLOT_MS = 400f
        private const val HYPER_TOGGLE_MS = 380f
        /** The air between AM/PM and the figures before it. */
        private const val AMPM_GAP = 18f
        /** The clock's line keeps this far from the lenses and from the screen's right edge. */
        private const val CLOCK_FIT_MARGIN = 44f
        /**
         * The glass figures' tint at the clock's full glass tint (PanelConfig.clockGlassTint): nearly
         * the colour, as the hands' (PillClockPainter.TINT_MAX). At the default tint that is about a
         * third — less than other glass figures' (Glass.SDF_TINT), which made the digital clock read
         * far more coloured than the analog one (the owner, 2026-11-09).
         */
        private const val CLOCK_SDF_TINT = 0.16f
        /** The lamp's halo behind a glass figure: its blur, in the type's size, and its strength. */
        private const val SDF_HALO_BLUR = 0.1f
        private const val SDF_HALO_ALPHA = 0.08f
        /**
         * The lamp's light inside a glass figure's edge, in the type's size: the line's width
         * (half of it shows, inside the edge) and softness, its strength, how far apart the dark
         * bands lie, and how far they drift a second.
         */
        private const val SDF_GLOW_WIDTH = 0.07f
        private const val SDF_GLOW_SOFT = 0.022f
        private const val SDF_GLOW_ALPHA = 0.25f
        /** The battery glyph's width, in its height (the glass one is narrower; room for the charging bolt). */
        private const val BATTERY_GLYPH_W = 0.6f
        private const val CLOCK_PAD_X = 20f
        private const val CLOCK_PAD_Y = 16f
        /**
         * How tall a numeral's cell is, as a multiple of its size — and the roll's travel.
         *
         * Both at once, and that is what sets the number. The cell has to be taller than
         * the FIELD or it cuts the figure's top and bottom off; a field is ascent to
         * descent plus a spread margin at each end, which for this face comes to about
         * 1.45 times the size. And the travel has to equal the cell exactly, or a figure
         * rolling out is still half in view when it stops.
         */
        private const val CLOCK_ROLL_CELL = 1.7f
        private const val CLOCK_ROLL_MS = 340f
        private const val DATE_SIZE = 26f
        private const val DATE_BASELINE = 372f // above the slider's band, so the weather under it stays

        /** How many measured glyphs to keep. Eleven for a clock, a hundred for a charge. */
        private const val SDF_CACHE_MAX = 160

        private const val REDRAW_INTERVAL_MS = 15_000L

        /** Accent until it matters, then the ramp's upper stops. Mirrors waybar's battery rule. */

        /**
         * Slow sub-pixel wander so a permanently-lit panel doesn't ghost. 10-minute
         * period, ±4px, applied to the whole composition including the ACRNM mark —
         * see onDraw for why this is load-bearing rather than cosmetic now that the
         * panel is always-on unconditionally.
         *
         * `now` should be a monotonic clock (SystemClock.elapsedRealtime()) at the
         * call site — see onDraw's KDoc. This function itself is clock-agnostic; it
         * just needs a steadily-increasing Long, verified by StalenessTest.
         *
         * ±4px and a 10-minute period are the brief's numbers, written for the
         * original opt-in/default-off toggle design. They still hold here — see
         * the analysis behind them, now that the panel runs this unconditionally, 24/7.
         * Do not change them without re-checking the ring geometry margins in
         * PanelGeometry.DEFAULT first: this
         * function's contract (StalenessTest's `dx in -4f..4f && dy in -4f..4f`)
         * pins the amplitude, and PanelGeometry's default ring placement has as
         * little as ~1-2px of margin from the panel edge at this amplitude already.
         */
        /**
         * Radial burn-in offset for the rings, in px.
         *
         * ±3 against a 25px stroke, so about a quarter of the annulus is fresh at each
         * extreme — comparable to what the ±4px translation achieved for a shape of
         * this size, without moving the centre off the lens.
         *
         * A 7-minute period, deliberately coprime-ish with driftOffset's 10, so the two
         * mitigations do not lock into a common phase and leave some pixel pair lit
         * together every cycle.
         */
        @JvmStatic
        fun ringBreath(now: Long): Float {
            val period = 420_000.0
            return (Math.sin((now % period.toLong()) / period * 2 * Math.PI) * 3).toFloat()
        }

        /**
         * The burn-in walk: where the whole composition sits this minute.
         *
         * ROUNDED TO WHOLE PIXELS, and that is load-bearing rather than tidy. This is a
         * translate applied to the entire canvas, so a fractional offset puts every edge
         * on the panel a fraction of a pixel off its grid — and the traced glyphs are
         * stacks of one-pixel rows, which the rasteriser then renders with partial
         * coverage. The transport buttons came out banded, measured at (93,99,189) and
         * (104,111,212) on alternating rows of a solid shape, and snapping the
         * rectangles themselves did nothing because the translate under them was still
         * fractional.
         *
         * Costs nothing. This exists to keep a static image from sitting on the same
         * OLED pixels for hours; whether it moves in whole pixels or fractions of one is
         * irrelevant to that, and whole pixels are what a panel drawn from pixel art
         * wants underneath it.
         */
        @JvmStatic
        fun driftOffset(now: Long): Pair<Float, Float> {
            val period = 600_000.0
            val phase = (now % period.toLong()) / period * 2 * Math.PI
            return Math.round(Math.sin(phase) * 4).toFloat() to
                Math.round(Math.cos(phase) * 4).toFloat()
        }

        private fun chargeProgBlurAgsl(vertical: Boolean): String {
            val offset = if (vertical) "float2(0.0, f * radius)" else "float2(f * radius, 0.0)"
            return """
                uniform shader content;
                uniform float leftStart;
                uniform float leftBand;
                uniform float leftMaxRadius;

                half4 main(float2 coord) {
                    float t = clamp((leftStart - coord.x) / max(leftBand, 1.0), 0.0, 1.0);
                    float s = t * t * (3.0 - 2.0 * t);
                    float radius = s * leftMaxRadius;
                    if (radius < 0.25) {
                        return content.eval(coord);
                    }
                    half4 acc = half4(0.0);
                    float wSum = 0.0;
                    for (int i = -11; i <= 11; i++) {
                        float f = float(i) / 11.0;
                        float w = exp(-2.3 * f * f);
                        acc += content.eval(coord + $offset) * half(w);
                        wSum += w;
                    }
                    return acc / half(wSum);
                }
            """.trimIndent()
        }
    }
}
