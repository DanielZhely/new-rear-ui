package com.newrearui.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.ArtConfig
import com.newrearui.launcher.data.ArtImport
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.PortalApps
import com.newrearui.launcher.data.StatePayload
import com.newrearui.launcher.rear.WidgetId
import com.newrearui.launcher.rear.Parallax
import com.newrearui.launcher.rear.RearActivity
import com.newrearui.launcher.rear.RearDialView
import com.newrearui.launcher.rear.RearDensity
import com.newrearui.launcher.rear.ShizukuBridge
import com.newrearui.launcher.service.Graph
import com.newrearui.launcher.service.PortalAppsLoader
import com.newrearui.launcher.service.UpdateCheck
import com.newrearui.launcher.service.RearPanelService
import com.newrearui.launcher.service.WeatherPoll
import com.newrearui.launcher.ui.video.VideoEditor
import com.newrearui.launcher.ui.video.ClipExport
import com.newrearui.launcher.ui.video.VideoCrop
import com.newrearui.launcher.ui.video.VideoCropView
import com.newrearui.launcher.ui.video.TrimBar
import com.newrearui.launcher.ui.video.VideoFiles
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The control surface: everything else in the app runs headless (the service,
 * the rear activity in its own process). This is the only screen a human ever
 * looks at, and the only place that starts the poll loop — see onCreate().
 *
 * The front-screen UI is rendered in Compose with MiuiX ([MiuixSettingsApp])
 * on a plain surface with no custom dynamic background; rear-screen content and
 * [PanelPreviewView] remain unchanged.
 */
class MainActivity : ComponentActivity() {

    private val graph by lazy { Graph.of(this) }

    internal val graphPub get() = graph

    // ── Reactive state observed by MiuiX Compose UI ──────────────────────────
    internal val uiConfigState = mutableStateOf(PanelConfig())
    internal val uiPreviewConfigState = mutableStateOf<PanelConfig?>(null)
    internal val uiShizukuState = mutableStateOf(ShizukuBridge.Status(running = false, granted = false, rearDisplayId = -1))
    internal val uiSetupSteps = mutableStateOf<List<Setup.Step>>(emptyList())
    internal val uiShowLabel = mutableStateOf("Show on the back")
    internal val uiHasNotificationAccess = mutableStateOf(false)
    internal val uiGeocodingPlace = mutableStateOf(false)
    internal val uiPreviewWidgetsAod = mutableStateOf(false)
    internal val uiPreviewWidgetIndex = mutableStateOf(0)
    internal val uiExpandedWidgetId = mutableStateOf<WidgetId?>(null)
    internal val uiWidgetSectionTab = mutableStateOf(0)
    internal val activeDialog = mutableStateOf<ActiveDialog?>(null)
    internal val uiUpdateState = mutableStateOf(UpdateCheck.State())

    private var previewView: PanelPreviewView? = null
    private var currentTab = TAB_GENERAL
    private var panelHidden = false
    private var stopWatchingConfig: (() -> Unit)? = null
    private var geocodeJob: Job? = null

    private val portalPreviewApps = PortalPreviewApps<android.graphics.Bitmap>()
    private var portalPreviewFor: Pair<List<String>, Boolean>? = null
    private var portalPreviewContent: PortalPreviewContent? = null
    private var portalPreviewJob: Job? = null
    private var updateCheckJob: Job? = null

    private data class PortalPreviewContent(
        val packages: List<String>,
        val labels: List<String>,
        val icons: List<android.graphics.Bitmap?>,
        val pinnedCount: Int,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        uiConfigState.value = loadConfig()
        uiHasNotificationAccess.value = Setup.notificationAccess(this)
        uiUpdateState.value = UpdateCheck.state(this)

        setContent {
            MiuixSettingsApp(activity = this)
        }

        // Starts the poll loop once across the app.
        RearPanelService.start(this)

        bindPreview()
        refreshStatus()

        if (noticeDue()) {
            activeDialog.value = ActiveDialog.PrivacyNotice {
                buildSetupRows(autoOpen = true)
            }
        } else {
            buildSetupRows(autoOpen = true)
        }
    }

    override fun onPause() {
        super.onPause()
        stopWatchingConfig?.invoke()
        stopWatchingConfig = null
        // Backgrounding re-locks revealed account details.
        Unlock.lockForBackground()
    }

    override fun onResume() {
        super.onResume()
        uiHasNotificationAccess.value = Setup.notificationAccess(this)
        syncFromConfig(force = true)
        stopWatchingConfig = ConfigStore(this).listen {
            runOnUiThread { syncFromConfig(force = false) }
        }

        val resumeCfg = ConfigStore(this).load()
        loadPortalPreview(resumeCfg.portalApps, resumeCfg.portalOnlySelected, again = true)

        if (graph.bridge.status().granted) graph.bridge.bind()
        refreshStatus()
        buildSetupRows(autoOpen = false)
        checkForUpdates(force = true)
    }

    internal fun checkForUpdates(force: Boolean = false) {
        if (updateCheckJob?.isActive == true) return
        uiUpdateState.value = uiUpdateState.value.copy(checking = true, error = null)
        updateCheckJob = lifecycleScope.launch {
            try {
                if (force) UpdateCheck.checkNow(this@MainActivity)
                else UpdateCheck.maybe(this@MainActivity)
                uiUpdateState.value = UpdateCheck.state(this@MainActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                uiUpdateState.value = UpdateCheck.state(this@MainActivity).copy(
                    error = e.message ?: "The release check failed.",
                )
            }
        }
    }

    internal fun openRelease(release: UpdateCheck.Release) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.url)))
        } catch (_: ActivityNotFoundException) {
            toast("No browser is available to open the release page")
        }
    }

    private val fakeNotifHandler = Handler(Looper.getMainLooper())

    override fun onDestroy() {
        livePreviewHandler.removeCallbacksAndMessages(null)
        fakeNotifHandler.removeCallbacksAndMessages(null)
        geocodeJob?.cancel()
        imageImportJob?.cancel()
        runCatching { unregisterReceiver(previewRelay) }
        super.onDestroy()
    }

    // ── Config read/write ────────────────────────────────────────────────────

    private fun withResolvedTheme(config: PanelConfig, previous: PanelConfig? = null): PanelConfig {
        val resolved = com.newrearui.launcher.rear.RearThemeLook.resolveMaterialYou(
            this, config.materialYouPreset, config.materialYouColors,
        )
        var out = if (config.theme.isMaterialYou &&
            config.materialYouPreset == MaterialYouPalette.DYNAMIC &&
            resolved != config.materialYouColors
        ) {
            com.newrearui.launcher.rear.RearThemeLook.applyThemePreset(
                this, config, PanelTheme.MATERIAL_YOU, MaterialYouPalette.DYNAMIC,
            )
        } else {
            config.copy(materialYouColors = resolved)
        }
        val wallpaperChanged = previous != null &&
            com.newrearui.launcher.rear.RearThemeLook.hasWallpaperChanged(previous, out)
        val switchedToGlass = previous != null && !previous.theme.isGlass && out.theme.isGlass
        if (out.theme.isGlass && (wallpaperChanged || switchedToGlass || (out.glassWallpaperAuto && out.glassWallpaperOpaqueColor == null))) {
            val wpColor = com.newrearui.launcher.rear.RearThemeLook.extractWallpaperGlassColor(this, out)
            out = out.copy(
                glassWallpaperAuto = true,
                glassWallpaperOpaqueColor = wpColor,
            )
        }
        return out
    }

    fun loadConfig(): PanelConfig = withResolvedTheme(ConfigStore(this).load())

    private val livePreviewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastLivePushMs = 0L
    private var pendingLiveConfig: PanelConfig? = null
    private val flushLivePreview = Runnable {
        val cfg = pendingLiveConfig ?: return@Runnable
        pendingLiveConfig = null
        lastLivePushMs = android.os.SystemClock.uptimeMillis()
        graph.bridge.update(StatePayload.encode(PanelState.EMPTY, cfg, WeatherPoll.latest))
    }

    internal fun writeConfig(edit: (PanelConfig) -> PanelConfig) {
        livePreviewHandler.removeCallbacks(flushLivePreview)
        pendingLiveConfig = null
        val store = ConfigStore(this)
        var prev = store.load()
        val config = store.update { current ->
            prev = current
            withResolvedTheme(edit(current), current)
        }
        if (WeatherPoll.needsRefresh(prev, config)) {
            WeatherPoll.nudge()
        }
        if (prev.frontSwipe != config.frontSwipe) {
            graph.bridge.setFrontSwipe(config.frontSwipe)
        }
        uiPreviewConfigState.value = null
        uiConfigState.value = config
        if (prev.activeMainScreen != config.activeMainScreen && currentTab == TAB_SCREENS) {
            uiPreviewSurface.value = PREVIEW_AUTO
        }
        lastLivePushMs = android.os.SystemClock.uptimeMillis()
        graph.bridge.update(StatePayload.encode(PanelState.EMPTY, config, WeatherPoll.latest))
        refreshPreview()
        sendBroadcast(
            Intent(RearActivity.ACTION_MEDIA_COMMAND)
                .setPackage(packageName)
                .putExtra(RearActivity.EXTRA_MEDIA_COMMAND, RearActivity.MEDIA_SYNC),
        )
    }

    private fun syncFromConfig(force: Boolean) {
        val config = withResolvedTheme(ConfigStore(this).load())
        if (force || uiConfigState.value != config) {
            if (force) uiPreviewConfigState.value = null
            uiConfigState.value = config
            refreshPreview()
        }
    }

    // ── Preview wiring ───────────────────────────────────────────────────────

    internal fun obtainPreviewView(context: Context): PanelPreviewView {
        val v = previewView ?: PanelPreviewView(context).also { previewView = it }
        refreshPreview()
        return v
    }

    internal fun previewConfigForUi(): PanelConfig = uiPreviewConfigState.value ?: uiConfigState.value

    internal fun previewConfig(config: PanelConfig) {
        val resolved = withResolvedTheme(config, uiPreviewConfigState.value ?: uiConfigState.value)
        uiPreviewConfigState.value = resolved
        previewView?.config = resolved
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - lastLivePushMs
        if (elapsed >= 33L) {
            livePreviewHandler.removeCallbacks(flushLivePreview)
            pendingLiveConfig = null
            lastLivePushMs = now
            graph.bridge.update(StatePayload.encode(PanelState.EMPTY, resolved, WeatherPoll.latest))
        } else {
            pendingLiveConfig = resolved
            livePreviewHandler.removeCallbacks(flushLivePreview)
            livePreviewHandler.postDelayed(flushLivePreview, 33L - elapsed)
        }
    }

    private fun bindPreview() {
        refreshPreview()
        ContextCompat.registerReceiver(
            this,
            previewRelay,
            IntentFilter().apply {
                addAction(RearActivity.ACTION_NOTIFICATION)
                addAction(RearActivity.ACTION_MEDIA)
                addAction(RearActivity.ACTION_MIRROR)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sendBroadcast(
            Intent(RearActivity.ACTION_MEDIA_COMMAND)
                .setPackage(packageName)
                .putExtra(RearActivity.EXTRA_MEDIA_COMMAND, RearActivity.MEDIA_SYNC),
        )
        sendBroadcast(Intent(RearActivity.ACTION_MIRROR_SYNC).setPackage(packageName))
    }

    private fun refreshPreview() {
        val preview = previewView
        if (preview == null) return
        val config = uiPreviewConfigState.value ?: loadConfig()
        preview.config = config
        preview.state = PanelState.EMPTY
        preview.weather = WeatherPoll.latest
        applyTabToPreview(preview, currentTab)
        loadPortalPreview(config.portalApps, config.portalOnlySelected)
    }

    internal val uiPreviewSurface = mutableStateOf(PREVIEW_AUTO)
    internal val uiPreviewSelector = mutableStateOf(false)
    internal val uiHasActivityPermission = mutableStateOf(false)
    private var glassPreviewKey: String? = null

    internal fun refreshActivityPermission() {
        uiHasActivityPermission.value = checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
    }

    internal fun requestActivityRecognition() {
        if (checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            uiHasActivityPermission.value = true
            sendBroadcast(Intent(RearPanelService.ACTION_REFRESH_STEPS).setPackage(packageName))
        } else {
            askActivityRecognition.launch(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    private val askActivityRecognition = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        uiHasActivityPermission.value = granted
        if (granted) {
            sendBroadcast(Intent(RearPanelService.ACTION_REFRESH_STEPS).setPackage(packageName))
        }
    }

    internal fun onTabChanged(tab: Int, resetPreviewSurface: Boolean = true) {
        currentTab = tab
        if (resetPreviewSurface) uiPreviewSurface.value = PREVIEW_AUTO
        if (tab == TAB_SCREENS || tab == TAB_WIDGETS) refreshActivityPermission()
        if (tab != TAB_GLASS) glassPreviewKey = null
        if (tab != TAB_WIDGETS && uiPreviewWidgetsAod.value) uiPreviewWidgetsAod.value = false
        if (tab != TAB_SCREENS && uiPreviewSelector.value) uiPreviewSelector.value = false
        previewView?.let { applyTabToPreview(it, tab) }
    }

    internal fun setPreviewSelector(on: Boolean) {
        uiPreviewSelector.value = on
        previewView?.let { applyTabToPreview(it, currentTab) }
    }

    internal fun openHyperOsSubscreenTools() {
        val candidates = listOf(
            "com.xiaomi.subscreencenter",
            "com.android.thememanager",
        )
        for (pkg in candidates) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                runCatching { startActivity(launch) }.onSuccess { return }
            }
        }
        val themeIntent = Intent("miui.intent.action.THEME_MANAGER").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(themeIntent) }.isSuccess) return
        toast("Open Settings → Rear display or Themes app to download more HyperOS rear screens")
    }

    internal fun setPreviewSurface(surface: Int) {
        uiPreviewSurface.value = surface
        previewView?.let { applyTabToPreview(it, currentTab) }
    }

    internal fun setGlassPreviewTarget(key: String?) {
        if (glassPreviewKey == key) return
        glassPreviewKey = key
        if (currentTab == TAB_GLASS && uiPreviewSurface.value == PREVIEW_AUTO) {
            previewView?.let { applyTabToPreview(it, currentTab) }
        }
    }

    private fun applyTabToPreview(preview: PanelPreviewView, tab: Int) {
        val override = uiPreviewSurface.value
        if (override != PREVIEW_AUTO) {
            applyExplicitSurface(preview, override)
            return
        }
        when (tab) {
            TAB_SCREENS -> {
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.selector(uiPreviewSelector.value)
            }
            TAB_GLASS -> {
                preview.selector(false)
                applyGlassKeyToPreview(preview, glassPreviewKey)
            }
            TAB_INFO -> {
                preview.selector(false)
                preview.forceClock(true)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            TAB_MEDIA -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_MEDIA, aod = false)
            }
            TAB_AOD -> {
                preview.selector(false)
                preview.forceClock(true)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = true)
            }
            TAB_PORTAL -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.portal(true, guestControls = false)
            }
            TAB_WIDGETS -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.live(false)
                preview.portal(false)
                val full = preview.config.widgets.fullscreen
                if (!full && uiPreviewWidgetsAod.value) uiPreviewWidgetsAod.value = false
                preview.show(
                    if (full) RearDialView.PAGE_WIDGETS_AUTO else RearDialView.PAGE_NOTICES,
                    aod = full && uiPreviewWidgetsAod.value,
                )
            }
            else -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
        }
    }

    private fun applyExplicitSurface(preview: PanelPreviewView, surface: Int) {
        preview.selector(false)
        preview.forceClock(surface == PREVIEW_CLOCK || surface == PREVIEW_AOD)
        when (surface) {
            PREVIEW_CLOCK -> {
                preview.controlCenter(false); preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            PREVIEW_QS -> {
                preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.controlCenter(true)
            }
            PREVIEW_NOTIF -> {
                preview.controlCenter(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.notice(true, force = true)
            }
            PREVIEW_MEDIA -> {
                preview.controlCenter(false); preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_MEDIA, aod = false)
            }
            PREVIEW_APPS -> {
                preview.controlCenter(false); preview.notice(false); preview.live(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.portal(true, guestControls = true)
            }
            PREVIEW_AOD -> {
                preview.controlCenter(false); preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = true)
            }
            PREVIEW_WIDGETS -> {
                preview.controlCenter(false); preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_WIDGETS_AUTO, aod = false)
            }
        }
    }

    private fun applyGlassKeyToPreview(preview: PanelPreviewView, key: String?) {
        when {
            key == null -> {
                preview.forceClock(true)
                preview.controlCenter(false); preview.notice(false); preview.live(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            key.startsWith("qs_") -> applyExplicitSurface(preview, PREVIEW_QS)
            key.startsWith("notif_") -> applyExplicitSurface(preview, PREVIEW_NOTIF)
            key.startsWith("portal_") -> applyExplicitSurface(preview, PREVIEW_APPS)
            key == com.newrearui.launcher.data.GlassElementKey.WIDGETS -> applyExplicitSurface(preview, PREVIEW_WIDGETS)
            key == com.newrearui.launcher.data.GlassElementKey.LOCK_SLIDER -> applyExplicitSurface(preview, PREVIEW_AOD)
            key == com.newrearui.launcher.data.GlassElementKey.MEDIA_RINGS -> applyExplicitSurface(preview, PREVIEW_MEDIA)
            key == com.newrearui.launcher.data.GlassElementKey.LIVE_ACTIVITIES -> {
                preview.forceClock(false)
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.live(true)
            }
            else -> applyExplicitSurface(preview, PREVIEW_CLOCK)
        }
    }

    internal fun setPreviewPeek(notice: Boolean, live: Boolean) {
        if (uiPreviewSurface.value != PREVIEW_AUTO) return
        val preview = previewView ?: return
        preview.live(live)
        preview.notice(notice)
    }

    internal fun setPreviewWidgetsAod(aod: Boolean) {
        uiPreviewWidgetsAod.value = aod
        previewView?.let { applyTabToPreview(it, currentTab) }
    }

    internal fun setPreviewWidgetIndex(index: Int) {
        uiPreviewWidgetIndex.value = index.coerceAtLeast(0)
        previewView?.showWidgetCarouselIndex(uiPreviewWidgetIndex.value)
    }

    internal fun flashPreviewControlCenter() {
        previewView?.flashControlCenter()
    }

    internal fun flashPreviewCharging() {
        previewView?.flashCharging()
    }

    private val previewRelay = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val preview = previewView
            if (preview == null) return
            when (intent?.action) {
                RearActivity.ACTION_NOTIFICATION -> preview.showNotification(
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_APP).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_PKG).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_TITLE).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_TEXT).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TITLE).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TEXT).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY).orEmpty(),
                )
                RearActivity.ACTION_MIRROR -> preview.mirror(
                    RearDialView.Mirror(
                        page = intent.getIntExtra(RearActivity.EXTRA_MIRROR_PAGE, 1),
                        aod = intent.getBooleanExtra(RearActivity.EXTRA_MIRROR_AOD, false),
                        locked = intent.getBooleanExtra(RearActivity.EXTRA_MIRROR_LOCKED, false),
                        ringsClosed = intent.getBooleanExtra(RearActivity.EXTRA_MIRROR_RINGS, false),
                        tableGlow = intent.getBooleanExtra(RearActivity.EXTRA_MIRROR_TABLE, false),
                        corner = intent.getFloatExtra(RearActivity.EXTRA_MIRROR_CORNER, 97f),
                    ),
                    dim = intent.getBooleanExtra(RearActivity.EXTRA_MIRROR_DIM, false),
                )
                RearActivity.ACTION_MEDIA -> preview.showMedia(
                    intent.getBooleanExtra(RearActivity.EXTRA_MEDIA_ACTIVE, false),
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_TITLE).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_ARTIST).orEmpty(),
                    intent.getBooleanExtra(RearActivity.EXTRA_MEDIA_PLAYING, false),
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_ART).orEmpty(),
                    intent.getLongExtra(RearActivity.EXTRA_MEDIA_DURATION, 0L),
                    intent.getLongExtra(RearActivity.EXTRA_MEDIA_POSITION, 0L),
                    intent.getLongExtra(RearActivity.EXTRA_MEDIA_POSITION_AT, 0L),
                    intent.getFloatExtra(RearActivity.EXTRA_MEDIA_SPEED, 1f),
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_LYRICS).orEmpty(),
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_LYRICS_FOR).orEmpty(),
                )
            }
        }
    }

    private fun loadPortalPreview(pinned: List<String>, onlySelected: Boolean = false, again: Boolean = false) {
        val cacheKey = pinned to onlySelected
        if (!again && cacheKey == portalPreviewFor) {
            portalPreviewContent?.let {
                previewView?.portalApps(it.labels, it.icons, it.pinnedCount)
            }
            return
        }
        val request = pinned.toList()
        val reqKey = request to onlySelected
        portalPreviewFor = reqKey
        portalPreviewJob?.cancel()
        portalPreviewContent?.let { previous ->
            val pinnedSet = request.toSet()
            val ordered = if (onlySelected) {
                request.filter { it in previous.packages }
            } else {
                request.filter { it in previous.packages } +
                    previous.packages.filter { it !in pinnedSet }
            }
            val (labels, icons) = portalPreviewApps.arranged(ordered)
            val content = PortalPreviewContent(
                ordered, labels, icons, ordered.takeWhile { it in pinnedSet }.size,
            )
            portalPreviewContent = content
            previewView?.portalApps(content.labels, content.icons, content.pinnedCount)
        }
        val pm = packageManager
        portalPreviewJob = lifecycleScope.launch {
            val shown = withContext(Dispatchers.IO) { PortalAppsLoader.shown(pm, request, onlySelected) }
            val missing = portalPreviewApps.missing(shown.map { it.first }).toSet()
            val read = withContext(Dispatchers.IO) { PortalAppsLoader.read(pm, shown.filter { it.first in missing }) }
            if (portalPreviewFor != reqKey) return@launch
            read.forEach { portalPreviewApps.put(it.pkg, it.label, it.icon) }
            val (labels, icons) = portalPreviewApps.arranged(shown.map { it.first })
            val pinnedSet = request.toSet()
            val content = PortalPreviewContent(
                shown.map { it.first }, labels, icons,
                shown.takeWhile { it.first in pinnedSet }.size,
            )
            portalPreviewContent = content
            previewView?.portalApps(content.labels, content.icons, content.pinnedCount)
        }
    }

    // ── Control / Setup / Recovery / Privacy ─────────────────────────────────

    private fun noticeDue(): Boolean = Privacy.noticeDue(this)

    internal fun markPrivacyNoticeSeen() {
        getSharedPreferences("privacy", MODE_PRIVATE).edit()
            .putInt("notice_version_seen", Privacy.NOTICE_VERSION)
            .apply()
    }

    private fun refreshStatus() {
        uiShizukuState.value = graph.bridge.status()
    }

    private fun refreshControl(steps: List<Setup.Step>) {
        val done = Setup.allDone(steps)
        if (!done) {
            uiShowLabel.value = "Setup"
            return
        }
        val hidden = when (Setup.xiaomiRearAppInstalled(this)) {
            true -> true
            false -> false
            null -> panelHidden
        }
        uiShowLabel.value = if (hidden) "Show on the back" else "Hide"
    }

    private fun buildSetupRows(autoOpen: Boolean = false) {
        val status = graph.bridge.status()
        val steps = Setup.steps(this, status.granted, status.running)
        uiSetupSteps.value = steps
        refreshControl(steps)
        val done = Setup.allDone(steps)
        if (autoOpen && !done && activeDialog.value == null) {
            activeDialog.value = ActiveDialog.SetupChecklist
        }
    }

    internal fun onShowHideClicked() {
        val status = graph.bridge.status()
        val steps = Setup.steps(this, status.granted, status.running)
        uiSetupSteps.value = steps
        if (!Setup.allDone(steps)) {
            activeDialog.value = ActiveDialog.SetupChecklist
            return
        }
        when (Setup.xiaomiRearAppInstalled(this)) {
            true -> activeDialog.value = ActiveDialog.ConfirmRemoveXiaomiApp
            false -> setXiaomiRearAppPub(installed = true)
            null -> if (panelHidden) {
                panelHidden = false
                graph.bridge.show(StatePayload.encode(PanelState.EMPTY, loadConfig(), WeatherPoll.latest))
                refreshControl(steps)
            } else {
                panelHidden = true
                graph.bridge.hide()
                refreshControl(steps)
            }
        }
    }

    internal fun handleSetupStepClick(step: Setup.Step) {
        fun go() {
            val intent = step.open?.invoke()
            if (intent == null) {
                graph.bridge.requestPermission(this)
                return
            }
            try {
                startActivity(intent)
            } catch (_: Exception) {
                toast("Could not open that settings page")
            }
        }

        if (step.kind == Setup.Kind.XIAOMI_APP) {
            if (step.satisfied == true) setXiaomiRearAppPub(installed = true)
            else activeDialog.value = ActiveDialog.ConfirmRemoveXiaomiApp
            return
        }
        if (step.kind == Setup.Kind.SHIZUKU && !graph.bridge.status().running) {
            toast("Start Shizuku first — the row above")
            return
        }
        val access = step.access
        if (access == null) {
            go()
        } else {
            activeDialog.value = ActiveDialog.PrivacyDisclosure(
                access = access,
                next = step.next,
                onConfirm = { go() },
            )
        }
    }

    internal fun askNotificationAccessPub(feature: String, declined: () -> Unit) {
        if (Setup.notificationAccess(this)) return
        activeDialog.value = ActiveDialog.PrivacyDisclosure(
            access = Privacy.Access.NOTIFICATIONS,
            lead = "$feature needs Android's notification access.",
            next = "Allow it for this app on the next screen.",
            onCancel = declined,
            onConfirm = { openNotificationAccess() },
        )
    }

    internal fun discloseNotificationAccessPub() {
        activeDialog.value = ActiveDialog.PrivacyDisclosure(
            access = Privacy.Access.NOTIFICATIONS,
            next = "Allow it for this app on the next screen.",
            onConfirm = { openNotificationAccess() },
        )
    }

    private fun openNotificationAccess() {
        try {
            startActivity(Setup.notificationAccessIntent())
        } catch (_: Exception) {
            toast("Could not open that settings page")
        }
    }

    // ── Pickers / Editors / Weather / Portal ─────────────────────────────────

    internal fun openColorPicker(initial: Int, onPick: (Int) -> Unit) {
        activeDialog.value = ActiveDialog.ColorPicker(initial, onPick)
    }

    internal fun openChoicePicker(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        activeDialog.value = ActiveDialog.ChoicePicker(title, options, selected, onSelect)
    }

    internal fun onPlaceTyped(typed: String) {
        val current = ConfigStore(this).load()
        geocodeJob?.cancel()
        if (typed.isBlank()) {
            uiGeocodingPlace.value = false
            if (current.weatherPlace.isNotEmpty() || current.weatherPlaceLabel.isNotEmpty() ||
                current.weatherLat != null || current.weatherLon != null
            ) {
                writeConfig {
                    it.copy(
                        weatherPlace = "",
                        weatherPlaceLabel = "",
                        weatherLat = null,
                        weatherLon = null,
                    )
                }
            }
            return
        }
        if (typed == current.weatherPlace && current.weatherLat != null && current.weatherLon != null) return
        if (typed != current.weatherPlace) {
            writeConfig { it.copy(weatherPlace = typed) }
        }
        uiGeocodingPlace.value = true
        geocodeJob = lifecycleScope.launch {
            delay(600)
            val place = withContext(Dispatchers.IO) { graph.weatherApi.geocode(typed) }
            uiGeocodingPlace.value = false
            if (isFinishing || isDestroyed) return@launch
            writeConfig {
                if (it.weatherPlace != typed) it
                else it.copy(
                    weatherPlaceLabel = place?.label.orEmpty(),
                    weatherLat = place?.latitude,
                    weatherLon = place?.longitude,
                )
            }
        }
    }

    internal fun onLocationToggle(on: Boolean) {
        val allowed = checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        when {
            !on -> writeConfig { it.copy(weatherUseDevice = false) }
            allowed -> {
                geocodeJob?.cancel()
                uiGeocodingPlace.value = false
                writeConfig { it.copy(weatherUseDevice = true) }
            }
            else -> activeDialog.value = ActiveDialog.PrivacyDisclosure(
                access = Privacy.Access.LOCATION,
                onConfirm = { askLocation.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION) },
            )
        }
    }

    private val askLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        writeConfig { it.copy(weatherUseDevice = granted) }
    }

    private var fontImportForWidgets = false

    private var pendingImportTargetWidget: WidgetId? = null
    private var pendingImportForMiFitness = false

    internal fun openFontPickerPub() {
        activeDialog.value = ActiveDialog.FontPicker(forWidgets = false)
    }

    internal fun openWidgetFontPickerPub(targetWidget: WidgetId? = null) {
        activeDialog.value = ActiveDialog.FontPicker(forWidgets = true, targetWidget = targetWidget)
    }

    internal fun openMiFitnessFontPickerPub() {
        activeDialog.value = ActiveDialog.FontPicker(forWidgets = false, forMiFitnessScreen = true)
    }

    internal fun importFontPub(forWidgets: Boolean, targetWidget: WidgetId? = null, forMiFitnessScreen: Boolean = false) {
        pendingImportTargetWidget = targetWidget
        pendingImportForMiFitness = forMiFitnessScreen
        if (forWidgets) {
            pickWidgetFont.launch(arrayOf("font/*", "application/*"))
        } else {
            fontImportForWidgets = false
            pickFont.launch(arrayOf("font/*", "application/*"))
        }
    }

    internal fun setFontPub(font: PanelFont?) = setFont(font)

    internal fun setWidgetFontPub(font: PanelFont?, targetWidget: WidgetId? = null) {
        if (targetWidget == null) {
            setWidgetFont(font)
        } else {
            setSingleWidgetFont(targetWidget, font)
        }
    }

    internal fun setMiFitnessFontPub(font: PanelFont?) {
        writeConfig { c -> c.copy(fitnessMainScreenFont = font) }
    }

    internal fun removeFontPub(font: PanelFont) {
        val cur = ConfigStore(this).load()
        PanelFonts.remove(font)
        val clearedWidgets = cur.widgets.let { w ->
            w.copy(
                font = if (PanelFonts.sameChoice(w.font, font)) null else w.font,
                charging = if (PanelFonts.sameChoice(w.charging.frame.font, font)) w.charging.copy(frame = w.charging.frame.copy(font = null)) else w.charging,
                weather = if (PanelFonts.sameChoice(w.weather.frame.font, font)) w.weather.copy(frame = w.weather.frame.copy(font = null)) else w.weather,
                clockTimer = if (PanelFonts.sameChoice(w.clockTimer.frame.font, font)) w.clockTimer.copy(frame = w.clockTimer.frame.copy(font = null)) else w.clockTimer,
                system = if (PanelFonts.sameChoice(w.system.frame.font, font)) w.system.copy(frame = w.system.frame.copy(font = null)) else w.system,
                timer = if (PanelFonts.sameChoice(w.timer.frame.font, font)) w.timer.copy(frame = w.timer.frame.copy(font = null)) else w.timer,
                note = if (PanelFonts.sameChoice(w.note.frame.font, font)) w.note.copy(frame = w.note.frame.copy(font = null)) else w.note,
                fitness = if (PanelFonts.sameChoice(w.fitness.frame.font, font)) w.fitness.copy(frame = w.fitness.frame.copy(font = null)) else w.fitness,
            )
        }
        if (PanelFonts.sameChoice(cur.font, font) ||
            PanelFonts.sameChoice(cur.fitnessMainScreenFont, font) ||
            clearedWidgets != cur.widgets
        ) {
            writeConfig { c ->
                c.copy(
                    font = if (PanelFonts.sameChoice(c.font, font)) null else c.font,
                    fitnessMainScreenFont = if (PanelFonts.sameChoice(c.fitnessMainScreenFont, font)) null else c.fitnessMainScreenFont,
                    widgets = clearedWidgets,
                )
            }
        }
        toast("${font.name} removed")
    }

    internal fun toastPub(message: String) = toast(message)

    private fun handlePickedFont(uri: Uri?, forWidgets: Boolean) {
        if (uri == null) return
        val widgetTarget = pendingImportTargetWidget
        val fitnessTarget = pendingImportForMiFitness
        pendingImportTargetWidget = null
        pendingImportForMiFitness = false
        lifecycleScope.launch {
            val font = PanelFonts.importOffMain(this@MainActivity, uri)
            if (font == null) {
                toast("That file is not a font the panel can use")
                return@launch
            }
            when {
                fitnessTarget -> setMiFitnessFontPub(font)
                widgetTarget != null -> setSingleWidgetFont(widgetTarget, font)
                forWidgets -> setWidgetFont(font)
                else -> setFont(font)
            }
            toast("${font.name} imported")
        }
    }

    private val pickFont = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> handlePickedFont(uri, forWidgets = false) }

    private val pickWidgetFont = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> handlePickedFont(uri, forWidgets = true) }

    private fun setFont(font: PanelFont?) {
        writeConfig { it.copy(font = font) }
    }

    private fun setWidgetFont(font: PanelFont?) {
        writeConfig { it.copy(widgets = it.widgets.copy(font = font)) }
    }

    private fun setSingleWidgetFont(targetWidget: WidgetId, font: PanelFont?) {
        writeConfig { c ->
            val w = c.widgets
            val updated = when (targetWidget) {
                WidgetId.CHARGING -> w.copy(charging = w.charging.copy(frame = w.charging.frame.copy(font = font)))
                WidgetId.WEATHER -> w.copy(weather = w.weather.copy(frame = w.weather.frame.copy(font = font)))
                WidgetId.CLOCK_TIMER -> w.copy(clockTimer = w.clockTimer.copy(frame = w.clockTimer.frame.copy(font = font)))
                WidgetId.SYSTEM -> w.copy(system = w.system.copy(frame = w.system.frame.copy(font = font)))
                WidgetId.TIMER -> w.copy(timer = w.timer.copy(frame = w.timer.frame.copy(font = font)))
                WidgetId.NOTE -> w.copy(note = w.note.copy(frame = w.note.frame.copy(font = font)))
                WidgetId.FITNESS -> w.copy(fitness = w.fitness.copy(frame = w.fitness.frame.copy(font = font)))
            }
            c.copy(widgets = updated)
        }
    }

    private var imageImportJob: Job? = null

    internal fun pickArtPub() {
        if (imageImportJob?.isActive != true) pickArt.launch("image/*")
    }

    private val pickArt = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        imageImportJob = lifecycleScope.launch {
            val path = ArtImport.storeOffMain(this@MainActivity, uri, ArtImport.Slot.ART_PENDING)
            if (path == null) { toast("Could not read that image"); return@launch }
            cropArtworkPub(path, pending = true)
        }
    }

    private var cropBackdropJob: Job? = null

    private fun decodeBitmapBounded(path: String, maxEdge: Int = 2400): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private var cropArtworkJob: Job? = null

    internal fun cropArtworkPub(path: String, reuseTransform: Boolean = false, pending: Boolean = false) {
        cropArtworkJob?.cancel()
        cropArtworkJob = lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeBitmapBounded(path) }
            if (isFinishing || isDestroyed) {
                bitmap?.recycle()
                return@launch
            }
            if (bitmap == null) {
                if (pending) ArtImport.clear(this@MainActivity, ArtImport.Slot.ART_PENDING)
                toast("Could not read that image")
                return@launch
            }
            val existing = ConfigStore(this@MainActivity).load().art
            activeDialog.value = ActiveDialog.CropArtwork(
                path = path,
                bitmap = bitmap,
                pending = pending,
                initialPanX = if (reuseTransform) existing.panX else 0f,
                initialPanY = if (reuseTransform) existing.panY else 0f,
                initialZoom = if (reuseTransform) existing.zoom else 1f,
            )
        }
    }

    internal fun pickBackdropPub() {
        if (imageImportJob?.isActive != true) pickBackdrop.launch("image/*")
    }

    private val pickBackdrop = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        imageImportJob = lifecycleScope.launch {
            val path = ArtImport.storeOffMain(this@MainActivity, uri, ArtImport.Slot.BACKGROUND_PENDING)
            if (path == null) { toast("Could not read that image"); return@launch }
            cropBackdropPub(path, pending = true)
        }
    }

    internal fun cropBackdropPub(path: String, reuseTransform: Boolean = false, pending: Boolean = false) {
        cropBackdropJob?.cancel()
        cropBackdropJob = lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeBitmapBounded(path) }
            if (isFinishing || isDestroyed) {
                bitmap?.recycle()
                return@launch
            }
            if (bitmap == null) {
                if (pending) ArtImport.clear(this@MainActivity, ArtImport.Slot.BACKGROUND_PENDING)
                toast("Could not read that image")
                return@launch
            }
            val config = ConfigStore(this@MainActivity).load()
            val existing = config.backdrop
            activeDialog.value = ActiveDialog.CropBackdrop(
                path = path,
                bitmap = bitmap,
                pending = pending,
                initialPanX = if (reuseTransform) existing.panX else 0f,
                initialPanY = if (reuseTransform) existing.panY else 0f,
                initialZoom = if (reuseTransform) existing.zoom else 1f,
                initialOpacity = if (reuseTransform) existing.opacity else 1f,
                initialBehind = config.background,
                movingParallax = config.parallaxTilt,
            )
        }
    }

    internal fun pickVideoPub() = pickVideo.launch(arrayOf("video/*"))

    private val pickVideo = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        VideoFiles.hold(this, uri)
        val keep = ConfigStore(this).load().video
        editVideoPub(
            uri,
            com.newrearui.launcher.data.VideoConfig(
                loop = keep.loop, playback = keep.playback,
                easeIn = keep.easeIn, easeOut = keep.easeOut,
                easeInMs = keep.easeInMs, easeOutMs = keep.easeOutMs,
            ),
        )
    }

    internal fun editVideoPub(
        uri: Uri,
        initial: com.newrearui.launcher.data.VideoConfig = ConfigStore(this).load().video,
    ) {
        val duration = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(this, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
            } finally {
                r.release()
            }
        }.getOrNull() ?: 0L
        if (duration <= 0L) {
            toast("Could not read that video")
            return
        }
        activeDialog.value = ActiveDialog.VideoEditor(
            source = uri,
            durationMs = duration,
            initial = initial,
            initialBehind = ConfigStore(this).load().background,
        )
    }

    internal fun openAppPickerPub() {
        activeDialog.value = ActiveDialog.AppPicker
    }

    internal fun askPortalTilePub() {
        lifecycleScope.launch {
            val addedDirect = withContext(Dispatchers.IO) { graph.bridge.addPortalTile() }
            if (isFinishing || isDestroyed) return@launch
            if (addedDirect) {
                val config = ConfigStore(this@MainActivity).load()
                if (!config.portalTileAdded) {
                    writeConfig { PortalGuide.settled(it.copy(portalTileAdded = true)) }
                }
                Toast.makeText(this@MainActivity, "Added “Send to back” to Quick Settings", Toast.LENGTH_SHORT).show()
            } else {
                PortalGuideCard.requestTile(this@MainActivity) { added ->
                    if (isFinishing || isDestroyed) return@requestTile
                    when (added) {
                        true -> {
                            val config = ConfigStore(this@MainActivity).load()
                            if (!config.portalTileAdded) {
                                writeConfig { PortalGuide.settled(it.copy(portalTileAdded = true)) }
                            }
                        }
                        false -> Unit
                        null -> Toast.makeText(
                            this@MainActivity,
                            "Couldn't ask here: add “Send to back” from Quick Settings' edit list",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    // ── Advanced / Debug / Xiaomi Rear App ───────────────────────────────────

    internal fun resetEverythingPub() {
        val store = ConfigStore(this)
        for (slot in ArtImport.Slot.entries) ArtImport.clear(this, slot)
        com.newrearui.launcher.ui.video.VideoFiles.keepOnly(this)
        val clean = withResolvedTheme(PanelConfig.DEFAULT)
        store.save(clean)
        graph.bridge.setFrontSwipe(clean.frontSwipe)
        uiPreviewConfigState.value = null
        uiPreviewWidgetsAod.value = false
        uiPreviewSelector.value = false
        uiPreviewWidgetIndex.value = 0
        uiExpandedWidgetId.value = null
        uiConfigState.value = clean
        graph.bridge.update(StatePayload.encode(PanelState.EMPTY, clean, WeatherPoll.latest))
        refreshPreview()
        toast("Every setting reset")
    }

    internal fun copyRearReportPub() {
        if (!graph.bridge.status().ready) {
            toast("Shizuku first — this needs its privilege")
            return
        }
        toast("Gathering…")
        lifecycleScope.launch(Dispatchers.IO) {
            val report = graph.bridge.rearReport()
            withContext(Dispatchers.Main) {
                if (report.isNullOrBlank()) {
                    toast("Shizuku's service did not answer — is Shizuku running?")
                    return@withContext
                }
                val text = "New Rear UI ${com.newrearui.launcher.BuildConfig.VERSION_NAME}\n$report"
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("rear-display report", text))
                activeDialog.value = ActiveDialog.RearReport(text)
            }
        }
    }

    internal fun setXiaomiRearAppPub(installed: Boolean) {
        if (!graph.bridge.status().ready) {
            toast("Shizuku first — this needs its privilege")
            return
        }
        toast(if (installed) "Restoring…" else "Removing…")
        lifecycleScope.launch(Dispatchers.IO) {
            val result = graph.bridge.setXiaomiRearApp(installed)
            withContext(Dispatchers.Main) {
                when (result) {
                    null -> toast("Shizuku's service did not answer — is Shizuku running?")
                    true -> {
                        toast(if (installed) "Xiaomi's rear-screen app restored" else "Xiaomi's rear-screen app removed")
                        graph.bridge.show(
                            StatePayload.encode(PanelState.EMPTY, loadConfig(), WeatherPoll.latest),
                        )
                    }
                    false -> toast("That did not work — see the log")
                }
                buildSetupRows(autoOpen = false)
            }
        }
    }

    internal fun sendFakeNotificationsPub() {
        val fakes = listOf(
            Triple("Messages", "Ana", "Are we still on for tonight?"),
            Triple("Mail", "Your order has shipped", "Arriving Tuesday between 10:00 and 14:00"),
            Triple("Calendar", "Stand-up in 10 minutes", "Room 4 · with the team"),
            Triple("Music", "New release", "An album you follow is out now"),
        )
        fakeNotifHandler.removeCallbacksAndMessages(null)
        fakes.forEachIndexed { i, (app, title, text) ->
            fakeNotifHandler.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                val key = "fake:${System.currentTimeMillis()}:$i"
                sendBroadcast(
                    Intent(RearActivity.ACTION_NOTIFICATION).setPackage(packageName)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, app)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, packageName)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_TITLE, title)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, text),
                )
                com.newrearui.launcher.service.BackNotices.posted(
                    this, com.newrearui.launcher.rear.NoticeShade.Item(key, packageName, app, title, text),
                )
            }, i * 1_500L)
        }
        toast("Four notifications on their way to the back")
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAB_GENERAL = 0
        private const val TAB_SCREENS = 1
        private const val TAB_GLASS = 2
        private const val TAB_INFO = 3
        private const val TAB_MEDIA = 4
        private const val TAB_PORTAL = 5
        private const val TAB_AOD = 6
        private const val TAB_WIDGETS = 7

        internal const val PREVIEW_AUTO = 0
        internal const val PREVIEW_CLOCK = 1
        internal const val PREVIEW_QS = 2
        internal const val PREVIEW_NOTIF = 3
        internal const val PREVIEW_MEDIA = 4
        internal const val PREVIEW_APPS = 5
        internal const val PREVIEW_AOD = 6
        internal const val PREVIEW_WIDGETS = 7

        /**
         * Copy-pasted by the user out of this app, verbatim, onto their Mac's
         * terminal — it MUST stay exactly one line with no `sh -c` wrapper.
         */
        const val SHIZUKU_START_COMMAND =
            "adb shell 'SRC=\$(pm path moe.shizuku.privileged.api | sed s/package://); " +
                "TOKEN=\$(cat /proc/sys/kernel/random/uuid); \$(dirname \$SRC)/lib/arm64/libshizuku.so " +
                "--apk=\$SRC --token=\$TOKEN --package=moe.shizuku.privileged.api &'"

        const val SHIZUKU_GRANT_COMMAND =
            "adb shell pm grant com.newrearui.launcher moe.shizuku.manager.permission.API_V23"
    }
}
