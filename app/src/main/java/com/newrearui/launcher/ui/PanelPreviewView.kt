package com.newrearui.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.isVisible
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.PanelGeometry
import com.newrearui.launcher.rear.RearDialView

/**
 * What the back of the phone is showing, on the front of it.
 *
 * Holds a REAL [RearDialView] at its true 904x572 and scales it down, rather than
 * reimplementing the panel at preview size. Two things follow from that, and both are
 * the reason it is built this way:
 *
 *  * It cannot drift. A second implementation would be a second thing to keep in step,
 *    and the whole point of a preview is to be trusted — one that lies is worse than
 *    none, because a setting that looks wrong here would send you hunting for a bug on
 *    the panel that does not exist.
 *  * It animates. Bars ease, rings sweep, mascots walk, the burn-in drift drifts. This
 *    is the panel, just smaller.
 *
 * Scaling with a view transform rather than by drawing into a bitmap keeps it live and
 * costs nothing extra: the child was going to draw anyway.
 */
class PanelPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val dial = RearDialView(context)
    /** The App Portal's sheet over the panel, while the Portal tab is chosen ([portal]). */
    private val sheet = PortalSheetPreview(context).apply { visibility = GONE }
    /** The two physical rear camera lenses on the left of the Xiaomi 17 Pro / Pro Max display. */
    private val lenses = CameraLensesOverlay(context)

    /** Always keep preview state empty so only Clock/Media/Notifications/Portal pages appear. */
    var state: PanelState = PanelState.EMPTY
        set(value) {
            field = value
            dial.state = PanelState.EMPTY
        }

    var config: PanelConfig
        get() = dial.config
        // The notification too: its colours and whether it says the message, as they are set.
        set(value) {
            if (dial.config == value && sheet.config == value) return
            dial.config = value
            sheet.config = value
            peek.show(shouldShowNoticePreview(noticeRequested, noticeForced, value.noticesOverApps))
            peek.invalidate()
            lenses.invalidate()
            if (pageShown != null || aodShown || last != null) {
                dial.mirror(currentMirror())
            }
        }
    /** The weather reading the back has; without it the preview had no weather line at all. */
    var weather: com.newrearui.launcher.data.WeatherReading?
        get() = dial.weather
        set(value) { dial.weather = value; dial.invalidate() }

    /**
     * Mirror a notification onto the preview, exactly as the panel receives it.
     *
     * The preview and the panel are the same view class drawing the same config, but
     * they live in different processes and only `:rear` was listening — so the preview
     * showed the readout and none of the things that arrive by broadcast. Somebody
     * setting up notification mirroring or the media row on the front screen was
     * configuring features they could not see.
     */
    fun showNotification(
        app: String,
        pkg: String,
        title: String,
        text: String,
        moreTitle: String,
        moreText: String,
        key: String = "",
    ) = dial.showNotification(app, pkg, title, text, moreTitle, moreText, key)

    fun showMedia(
        active: Boolean,
        title: String,
        artist: String,
        playing: Boolean,
        artPath: String,
        durationMs: Long,
        positionMs: Long,
        positionAtMs: Long,
        speed: Float,
        lyricsLrc: String = "",
        lyricsFor: String = "",
    ) {
        realMedia = active
        if (active) {
            faking = false
            removeCallbacks(fakeAgain)
            dial.showMedia(
                active, title, artist, playing, artPath,
                durationMs, positionMs, positionAtMs, speed, lyricsLrc, lyricsFor,
            )
        } else fakeMedia()
    }

    /** Whether the back has a track of its own; without one, the preview plays a made-up one. Never on the back. */
    private var realMedia = false

    /**
     * The made-up track is up. Once: "nothing playing" comes again and again, and each new track
     * starts its record's arrival over, so pushed each time it never finished arriving.
     */
    private var faking = false

    private fun fakeMedia() {
        if (faking || !isAttachedToWindow) return
        faking = true
        playFake()
    }

    /**
     * From the start, playing: the position runs 0 to 100% over the track and the record turns with
     * it (RearDialView.vinylAngle), and at the end it starts again. The same track each time, so it
     * is a seek, not a new arrival.
     */
    @Volatile private var cachedFakeCover: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun playFake() {
        removeCallbacks(fakeAgain)
        if (!faking || realMedia || !isAttachedToWindow) return
        val art = cachedFakeCover ?: ""
        if (art.isEmpty()) {
            Thread {
                val path = fakeCover()
                cachedFakeCover = path
                mainHandler.post { if (faking && !realMedia && path.isNotEmpty() && isAttachedToWindow) playFake() }
            }.apply { isDaemon = true }.start()
        }
        dial.showMedia(
            active = true, title = "Apple", artist = "Bladee", playing = true, artPath = art,
            durationMs = FAKE_TRACK_MS, positionMs = 0L,
            positionAtMs = android.os.SystemClock.elapsedRealtime(),
        )
        postDelayed(fakeAgain, FAKE_TRACK_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        dial.invalidate()
        invalidate()
        if (!realMedia) post { if (!realMedia && isAttachedToWindow) fakeMedia() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fakeAgain)
        removeCallbacks(closeControlCenterFlash)
        faking = false
        portalAnim?.cancel()
        portalAnim = null
        portalAt(portalTo)
        peek.release()
        super.onDetachedFromWindow()
    }

    private val fakeAgain = Runnable { playFake() }

    /**
     * The made-up track's cover (res/raw/preview_cover.jpg) as a file, which is how the panel
     * takes a cover (MediaWatcher writes the real one to one). Empty if it cannot be written.
     */
    private fun fakeCover(): String = runCatching {
        val app = context.applicationContext
        val file = java.io.File(app.cacheDir, "preview-cover.jpg")
        if (!file.exists()) app.resources.openRawResource(com.newrearui.launcher.R.raw.preview_cover).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        file.path
    }.getOrDefault("")

    /**
     * The App Portal's sheet as the back shows it, open over the panel: the panel blurred
     * and dimmed under it, as SurfaceFlinger blurs the rear under the shell's sheet — by
     * the control centre's blur, which the sheet's is tuned to read as (ShellOverlay.BLUR_MAX).
     * Off, the panel as it is. A RenderEffect is a hardware renderer's: drawn in software,
     * the panel goes unblurred and the sheet's dim alone is over it.
     */
    fun portal(on: Boolean, guestControls: Boolean = false) {
        sheet.showGuestControls = guestControls
        val to = if (on) 1f else 0f
        if (portalTo == to) {
            if (on) sheet.invalidate()
            return
        }
        portalTo = to
        portalAnim?.cancel()
        val from = if (sheet.isVisible) sheet.progress else 0f
        portalAt(from)
        sheet.isVisible = true
        // As the back's sheet comes up from a pull let go at rest: its settle, over the control
        // centre's time for the distance (ControlCenter.settleMs), the blur and dim coming with it.
        portalAnim = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = com.newrearui.launcher.rear.ControlCenter.settleMs(Math.abs(to - from), 0f)
            interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { a -> portalAt(a.animatedValue as Float) }
            start()
        }
    }

    private var portalTo = 0f
    private var portalAnim: android.animation.ValueAnimator? = null

    private fun portalAt(p: Float) {
        sheet.progress = p
        sheet.isVisible = p > 0f
        val blur = RearDialView.CC_BLUR * p
        dial.setRenderEffect(if (blur >= 0.5f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) else null)
    }

    /**
     * A notification popping in at the top of the preview and back out, as one arrives on the back
     * (ShellNotices' banner, drawn by the same NoticeCard): while the Notifications settings are in
     * view on the General tab (MainActivity.peekNotice). A made-up one, with this app's icon.
     */
    private var noticeRequested = false
    private var noticeForced = false
    fun notice(on: Boolean, force: Boolean = false) {
        noticeRequested = on
        noticeForced = force
        peek.show(shouldShowNoticePreview(on, force, config.noticesOverApps))
    }

    private val closeControlCenterFlash = Runnable { dial.closeControlCenter() }
    private var controlCenterHeld = false

    /** Open or close Quick Settings persistently in the live preview. */
    fun controlCenter(on: Boolean) {
        removeCallbacks(closeControlCenterFlash)
        controlCenterHeld = on
        if (on) {
            if (aodShown || portalTo > 0f) return
            dial.openControlCenter()
        } else {
            dial.closeControlCenter()
        }
    }

    /** Briefly open Quick Settings in the live preview (e.g. when changing the primary tile). */
    fun flashControlCenter() {
        removeCallbacks(closeControlCenterFlash)
        if (aodShown || portalTo > 0f) return
        dial.openControlCenter()
        if (!controlCenterHeld) {
            postDelayed(closeControlCenterFlash, 2_600L)
        }
    }

    /** Show the live charging liquid pill in the preview (e.g. when toggling wattage display). */
    fun flashCharging() {
        if (portalTo > 0f) return
        dial.showCharging(82, previewWatts = 45)
    }

    /** Show or hide the HyperOS hold-to-switch main screen selector carousel in the live preview. */
    fun selector(on: Boolean) {
        if (on && (aodShown || portalTo > 0f)) return
        dial.setSelectorPreview(on)
    }

    private val peek = NoticePeek(context)

    private inner class NoticePeek(context: Context) : android.view.View(context) {
        private var shown = 0f
        internal val hasVisibleBanner: Boolean get() = shown > 0.01f
        private var to = 0f
        private var anim: android.animation.ValueAnimator? = null
        private val icon: Bitmap? by lazy {
            runCatching { context.packageManager.getApplicationIcon(context.packageName).toBitmap(96, 96) }.getOrNull()
        }
        private val card = com.newrearui.launcher.rear.NoticeCard(
            { com.newrearui.launcher.rear.PanelType.face(resources, config.theme, config.font) },
            { cornerPx },
            { icon },
        )
        private val item = com.newrearui.launcher.rear.NoticeShade.Item("preview", context.packageName, "Messages", "Ana", "Are we still on for tonight?")
        private val rect = android.graphics.RectF()
        private val cut = android.graphics.Path()
        private val under by lazy {
            val b = com.newrearui.launcher.rear.ShellNotices.BANNER_BLUR_PX.toFloat()
            android.graphics.RenderNode("notice-peek-blur").apply {
                setRenderEffect(RenderEffect.createBlurEffect(b, b, Shader.TileMode.CLAMP))
            }
        }
        private val textTween = com.newrearui.launcher.rear.ColorTween()
        private val groundTween = com.newrearui.launcher.rear.ColorTween()
        private var lastUnderDrawGen = -1L
        private var lastLook: com.newrearui.launcher.rear.NoticeCard.Look? = null
        private var body = 1f
        private var bodyFrom = 1f
        private var bodyTo = 1f
        private var bodyAt = 0L

        fun release() {
            anim?.cancel()
            anim = null
            shown = to
            invalidate()
        }

        fun show(on: Boolean) {
            val target = if (on) 1f else 0f
            if (target == to) return
            to = target
            anim?.cancel()
            // The banner's own times: in over IN_MS, out over OUT_MS (ShellNotices).
            anim = android.animation.ValueAnimator.ofFloat(shown, target).apply {
                duration = if (on) 260L else 220L
                interpolator = if (on) android.view.animation.DecelerateInterpolator(2f) else android.view.animation.AccelerateInterpolator(2f)
                addUpdateListener { a -> shown = a.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            if (shown <= 0f) return
            val c = config
            // A change of colour, or of the message line, fades as the panel's own colours do
            // (ColorTween, Tween.DURATION_MS).
            val now = android.os.SystemClock.uptimeMillis()
            val text = textTween.advance(c.notificationTint, now)
            val ground = groundTween.advance(c.notificationGround, now)
            val wantBody = if (c.showNotificationText) 1f else 0f
            if (wantBody != bodyTo) { bodyFrom = body; bodyTo = wantBody; bodyAt = now }
            val t = ((now - bodyAt).toFloat() / com.newrearui.launcher.rear.Tween.DURATION_MS).coerceIn(0f, 1f)
            body = bodyFrom + (bodyTo - bodyFrom) * com.newrearui.launcher.rear.Tween.easeInOut(t)
            val fading = text != c.notificationTint || ground != c.notificationGround || t < 1f
            val bannerGlass = c.theme.isGlass && c.isGlassEnabledFor(
                com.newrearui.launcher.data.GlassElementKey.NOTIF_BANNER,
                c.glassOnNotifications,
            )
            val bannerStyle = c.glassStyleFor(com.newrearui.launcher.data.GlassElementKey.NOTIF_BANNER)
            val effectiveTheme = if (c.theme.isGlass && !bannerGlass) com.newrearui.launcher.data.PanelTheme.MIUIX else c.theme
            val look = lastLook?.takeIf {
                it.theme == effectiveTheme && it.text == text && it.ground == ground &&
                    it.palette == c.materialYouColors && it.style == bannerStyle &&
                    it.glassEnabled == bannerGlass && it.bodyColor == c.notificationBodyTint
            } ?: com.newrearui.launcher.rear.NoticeCard.Look(
                effectiveTheme, text, ground,
                com.newrearui.launcher.rear.SheetTint.of(bannerGlass, bannerStyle),
                c.materialYouColors,
                style = bannerStyle,
                glassEnabled = bannerGlass,
                bodyColor = c.notificationBodyTint,
            ).also { lastLook = it }
            val rounded = c.theme.isGlass || c.theme.isModernFlat
            val h = com.newrearui.launcher.rear.NoticeCard.HEIGHT
            val y = -(1f - shown) * h
            val left = Panel.CUTOUT_RIGHT + 10f
            if (rounded) rect.set(left, com.newrearui.launcher.rear.NoticeCard.MARGIN, Panel.WIDTH - com.newrearui.launcher.rear.NoticeCard.MARGIN, h)
            else rect.set(left, 0f, Panel.WIDTH.toFloat(), h)
            // THE PANEL BLURRED UNDER THE CARD, cut to it, as the back's banner has it (ShellNotices:
            // SurfaceFlinger's there, the panel drawn again through a blur here). Clear, the preview
            // showed a card the back never shows (the owner, 2026-11-23). A hardware canvas's only.
            val live = canvas.isHardwareAccelerated && android.os.Build.VERSION.SDK_INT >= 31
            if (live) {
                val r = com.newrearui.launcher.rear.RearThemeLook.noticeRadius(c.theme)
                val drawGen = dial.previewDrawGen
                if (drawGen != lastUnderDrawGen || !under.hasDisplayList()) {
                    lastUnderDrawGen = drawGen
                    under.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                    val rec = under.beginRecording()
                    dial.recordingPreviewBlur = true
                    try {
                        dial.draw(rec)
                    } finally {
                        dial.recordingPreviewBlur = false
                        under.endRecording()
                    }
                }
                cut.rewind()
                cut.addRoundRect(rect.left, rect.top + y, rect.right, rect.bottom + y, r, r, android.graphics.Path.Direction.CW)
                canvas.save()
                canvas.clipPath(cut)
                canvas.drawRenderNode(under)
                canvas.restore()
            }
            canvas.save()
            canvas.translate(0f, y)
            card.draw(canvas, rect, item, 1f, square = !rounded, screenTop = rect.top + y, look = look, body = body)
            if (fading) postInvalidateOnAnimation()
            canvas.restore()
        }
    }

    /** The pinned apps for the portal's sheet, in grid order — see PortalSheetPreview.apps. */
    fun portalApps(labels: List<String>, icons: List<Bitmap?>, pinnedCount: Int) =
        sheet.apps(labels, icons, pinnedCount)

    /** The back's corner radius in panel pixels, until the back says otherwise. */
    private var cornerPx = DEFAULT_CORNER
    private var last: RearDialView.Mirror? = null


    init {
        // Nothing playing until the back says otherwise.
        post { if (!realMedia) fakeMedia() }
        addView(dial, LayoutParams(Panel.WIDTH, Panel.HEIGHT))
        addView(sheet, LayoutParams(Panel.WIDTH, Panel.HEIGHT))
        addView(peek, LayoutParams(Panel.WIDTH, Panel.HEIGHT))
        addView(lenses, LayoutParams(Panel.WIDTH, Panel.HEIGHT))
        clipChildren = true
        // Black behind the panel, as the rear display is: a translucent ground or picture
        // must not let the settings scrolling behind the preview show through it.
        setBackgroundColor(android.graphics.Color.BLACK)
        dial.interactive = false
        dial.onPreviewFrameDrawn = {
            if (peek.isAttachedToWindow && peek.hasVisibleBanner) peek.invalidate()
        }
        // The slider has its own timeout; the back re-locks it under always-on, so the
        // preview does the same from the last mirror rather than letting it leave alone.
        dial.onLockExpired = { last?.let { if (it.locked) dial.lock() } }
        // The real display's rounded corners, so the preview is the shape of the back.
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerPx * view.width / Panel.WIDTH)
            }
        }
    }

    /**
     * The back's state: page, always-on, slider, rings, table lights, corner. Not its dim:
     * the preview is for seeing the settings, and a preview that went dark with the back's
     * double tap hid the very thing being set.
     */
    @Suppress("UNUSED_PARAMETER")
    fun mirror(m: RearDialView.Mirror, dim: Boolean) {
        last = m
        if (cornerPx != m.corner) { cornerPx = m.corner; invalidateOutline() }
        dial.mirror(currentMirror())
    }

    /**
     * What the settings' bottom bar has chosen to look at: a page of the panel, or
     * always-on — shown here over whatever the back is doing, so each tab previews the
     * screen its settings are for. The rest of the back's state (rings, table lights,
     * the corner) is still mirrored. Null and false: the back as it is.
     */
    private var pageShown: Int? = null
    private var aodShown = false

    fun show(page: Int?, aod: Boolean) {
        pageShown = page
        aodShown = aod
        dial.mirror(currentMirror())
    }

    fun forceClock(on: Boolean) {
        if (dial.previewForceClock != on) {
            dial.previewForceClock = on
            dial.invalidate()
        }
    }

    fun showWidgetCarouselIndex(index: Int) {
        dial.setWidgetCarouselIndex(index)
    }

    private fun currentMirror(): RearDialView.Mirror {
        val m = last ?: RearDialView.Mirror(
            pageShown ?: RearDialView.PAGE_READOUT, false, false, false, false, cornerPx,
        )
        return resolveShownMirror(m, pageShown, aodShown, config.skipWakeSlider)
    }

    private fun shown(m: RearDialView.Mirror): RearDialView.Mirror =
        resolveShownMirror(m, pageShown, aodShown, config.skipWakeSlider)

    internal companion object {
        /** The 17 Pro's rear display corner, in its own pixels, until measured. */
        const val DEFAULT_CORNER = 97f
        /** Short, so the whole run from the start to the end and round again is seen. */
        const val FAKE_TRACK_MS = 30_000L

        internal fun shouldShowNoticePreview(requested: Boolean, force: Boolean, noticesOverApps: Boolean): Boolean =
            requested && (force || noticesOverApps)

        internal fun resolveShownMirror(
            base: RearDialView.Mirror,
            pageShown: Int?,
            aodShown: Boolean,
            skipWakeSlider: Boolean,
        ): RearDialView.Mirror = when {
            aodShown -> {
                val targetPage = pageShown ?: base.page
                val widgetsAod = targetPage == RearDialView.PAGE_WIDGETS_AUTO
                base.copy(
                    page = targetPage,
                    aod = true,
                    locked = if (widgetsAod) false else !skipWakeSlider,
                    ringsClosed = true,
                )
            }
            pageShown != null -> base.copy(page = pageShown, aod = false, locked = false, ringsClosed = false)
            else -> base
        }
    }

    /**
     * The back's real proportions. The panel is drawn in its 904x572 units and the back
     * stretches it to its own pixels, a little differently on each axis on a Pro Max; the
     * preview stretches it the same way, so it is the shape of the phone's own back.
     */
    private val aspect = com.newrearui.launcher.ui.video.RearSize.pixels(context).let { (w, h) -> w.toFloat() / h }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val height = (width / aspect).toInt()
        setMeasuredDimension(width, height)
        for (child in listOf(dial, sheet, peek, lenses)) child.measure(
            MeasureSpec.makeMeasureSpec(Panel.WIDTH, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(Panel.HEIGHT, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // The sheet and the notification over the panel, laid and scaled alike.
        for (child in listOf(dial, sheet, peek, lenses)) {
            child.layout(0, 0, Panel.WIDTH, Panel.HEIGHT)
            // Pivot at the top-left so the scaled child lands exactly on this view's origin;
            // the default pivot is the centre, which would leave it offset by half the
            // difference between the panel's size and the preview's.
            child.pivotX = 0f
            child.pivotY = 0f
            child.scaleX = width / Panel.WIDTH.toFloat()
            child.scaleY = height / Panel.HEIGHT.toFloat()
        }
    }

    /**
     * Draws the two physical rear camera lenses in the front preview window at
     * [PanelGeometry] coordinates, matching the detected Xiaomi rear-screen model
     * (Xiaomi 18 Pro Max uses its dedicated lens artwork; 17 Pro / 17 Pro Max keep
     * the existing lenses).
     */
    private inner class CameraLensesOverlay(context: Context) : android.view.View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val lensSet = com.newrearui.launcher.data.XiaomiDevice.previewLensSet()
        private val topBitmap = android.graphics.BitmapFactory.decodeResource(
            resources,
            when (lensSet) {
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO,
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO_MAX,
                -> R.drawable.lens_top
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_18_PRO_MAX -> R.drawable.lens_18pm_top
            },
        )
        private val bottomBitmap = android.graphics.BitmapFactory.decodeResource(
            resources,
            when (lensSet) {
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO -> R.drawable.lens_17p_bottom
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_18_PRO_MAX -> R.drawable.lens_18pm_bottom
                com.newrearui.launcher.data.XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO_MAX -> R.drawable.lens_bottom
            },
        )
        private val dst = android.graphics.RectF()

        override fun onDraw(canvas: android.graphics.Canvas) {
            // Balanced physical lenses: r = 122f with equal ~22-unit bezel margins and ~22-unit gap between them.
            val r = 122f
            val ry = r * aspect / (Panel.WIDTH.toFloat() / Panel.HEIGHT)
            val bezelMargin = 22f
            val cx = r + bezelMargin
            val topCy = ry + bezelMargin
            val botCy = Panel.HEIGHT - ry - bezelMargin
            drawLensBitmap(canvas, topBitmap, cx, topCy, r, ry)
            drawLensBitmap(canvas, bottomBitmap, cx, botCy, r, ry)
        }

        private fun drawLensBitmap(
            canvas: android.graphics.Canvas,
            bmp: Bitmap?,
            cx: Float,
            cy: Float,
            rx: Float,
            ry: Float,
        ) {
            if (bmp == null) return
            dst.set(cx - rx, cy - ry, cx + rx, cy + ry)
            canvas.drawBitmap(bmp, null, dst, paint)
        }
    }
}
