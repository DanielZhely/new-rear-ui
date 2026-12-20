package dev.kb896.aiusage.ui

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
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.data.ArtConfig
import dev.kb896.aiusage.data.ArtImport
import dev.kb896.aiusage.data.BackdropKind
import dev.kb896.aiusage.data.ConfigStore
import dev.kb896.aiusage.data.DashboardState
import dev.kb896.aiusage.data.MaterialYouPalette
import dev.kb896.aiusage.data.PanelConfig
import dev.kb896.aiusage.data.PanelFont
import dev.kb896.aiusage.data.PanelTheme
import dev.kb896.aiusage.data.PortalApps
import dev.kb896.aiusage.data.StatePayload
import dev.kb896.aiusage.rear.WidgetId
import dev.kb896.aiusage.rear.Parallax
import dev.kb896.aiusage.rear.RearActivity
import dev.kb896.aiusage.rear.RearDialView
import dev.kb896.aiusage.rear.RearDensity
import dev.kb896.aiusage.rear.ShizukuBridge
import dev.kb896.aiusage.service.Graph
import dev.kb896.aiusage.service.PortalAppsLoader
import dev.kb896.aiusage.service.UpdateCheck
import dev.kb896.aiusage.service.UsagePollService
import dev.kb896.aiusage.service.WeatherPoll
import dev.kb896.aiusage.ui.video.VideoEditor
import dev.kb896.aiusage.ui.video.VideoFiles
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
    private var portalPreviewFor: List<String>? = null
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
        UsagePollService.start(this)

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

        loadPortalPreview(ConfigStore(this).load().portalApps, again = true)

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

    override fun onDestroy() {
        runCatching { unregisterReceiver(previewRelay) }
        super.onDestroy()
    }

    // ── Config read/write ────────────────────────────────────────────────────

    private fun withResolvedTheme(config: PanelConfig): PanelConfig {
        val resolved = dev.kb896.aiusage.rear.RearThemeLook.resolveMaterialYou(
            this, config.materialYouPreset, config.materialYouColors,
        )
        if (config.theme.isMaterialYou &&
            config.materialYouPreset == MaterialYouPalette.DYNAMIC &&
            resolved != config.materialYouColors
        ) {
            return dev.kb896.aiusage.rear.RearThemeLook.applyThemePreset(
                this, config, PanelTheme.MATERIAL_YOU, MaterialYouPalette.DYNAMIC,
            )
        }
        return config.copy(materialYouColors = resolved)
    }

    fun loadConfig(): PanelConfig = withResolvedTheme(ConfigStore(this).load())

    private val livePreviewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastLivePushMs = 0L
    private var pendingLiveConfig: PanelConfig? = null
    private val flushLivePreview = Runnable {
        val cfg = pendingLiveConfig ?: return@Runnable
        pendingLiveConfig = null
        lastLivePushMs = android.os.SystemClock.uptimeMillis()
        graph.bridge.update(StatePayload.encode(DashboardState.EMPTY, cfg, WeatherPoll.latest))
    }

    internal fun writeConfig(edit: (PanelConfig) -> PanelConfig) {
        livePreviewHandler.removeCallbacks(flushLivePreview)
        pendingLiveConfig = null
        val store = ConfigStore(this)
        val prev = store.load()
        val config = withResolvedTheme(edit(prev))
        store.save(config)
        if ((config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER && prev.activeMainScreen != PanelConfig.MAIN_SCREEN_WEATHER) ||
            (config.widgets.weather.frame.enabled && !prev.widgets.weather.frame.enabled)
        ) {
            WeatherPoll.nudge()
        }
        uiPreviewConfigState.value = null
        uiConfigState.value = config
        lastLivePushMs = android.os.SystemClock.uptimeMillis()
        graph.bridge.update(StatePayload.encode(DashboardState.EMPTY, config, WeatherPoll.latest))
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
            uiPreviewConfigState.value = null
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
        val resolved = withResolvedTheme(config)
        uiPreviewConfigState.value = resolved
        previewView?.config = resolved
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - lastLivePushMs
        if (elapsed >= 33L) {
            livePreviewHandler.removeCallbacks(flushLivePreview)
            pendingLiveConfig = null
            lastLivePushMs = now
            graph.bridge.update(StatePayload.encode(DashboardState.EMPTY, resolved, WeatherPoll.latest))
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
        preview.state = DashboardState.EMPTY
        preview.weather = WeatherPoll.latest
        applyTabToPreview(preview, currentTab)
        loadPortalPreview(config.portalApps)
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
            sendBroadcast(Intent(UsagePollService.ACTION_REFRESH_STEPS).setPackage(packageName))
        } else {
            askActivityRecognition.launch(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    private val askActivityRecognition = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        uiHasActivityPermission.value = granted
        if (granted) {
            sendBroadcast(Intent(UsagePollService.ACTION_REFRESH_STEPS).setPackage(packageName))
        }
    }

    internal fun onTabChanged(tab: Int) {
        currentTab = tab
        uiPreviewSurface.value = PREVIEW_AUTO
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
                preview.notice(true)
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
            key == dev.kb896.aiusage.data.GlassElementKey.WIDGETS -> applyExplicitSurface(preview, PREVIEW_WIDGETS)
            key == dev.kb896.aiusage.data.GlassElementKey.MEDIA_RINGS -> applyExplicitSurface(preview, PREVIEW_MEDIA)
            key == dev.kb896.aiusage.data.GlassElementKey.LIVE_ACTIVITIES -> {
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

    private fun loadPortalPreview(pinned: List<String>, again: Boolean = false) {
        if (!again && pinned == portalPreviewFor) {
            portalPreviewContent?.let {
                previewView?.portalApps(it.labels, it.icons, it.pinnedCount)
            }
            return
        }
        val request = pinned.toList()
        portalPreviewFor = request
        portalPreviewJob?.cancel()
        portalPreviewContent?.let { previous ->
            val pinnedSet = request.toSet()
            val ordered = request.filter { it in previous.packages } +
                previous.packages.filter { it !in pinnedSet }
            val (labels, icons) = portalPreviewApps.arranged(ordered)
            val content = PortalPreviewContent(
                ordered, labels, icons, ordered.takeWhile { it in pinnedSet }.size,
            )
            portalPreviewContent = content
            previewView?.portalApps(content.labels, content.icons, content.pinnedCount)
        }
        val pm = packageManager
        portalPreviewJob = lifecycleScope.launch {
            val shown = withContext(Dispatchers.IO) { PortalAppsLoader.shown(pm, request) }
            val missing = portalPreviewApps.missing(shown.map { it.first }).toSet()
            val read = withContext(Dispatchers.IO) { PortalAppsLoader.read(pm, shown.filter { it.first in missing }) }
            if (portalPreviewFor != request) return@launch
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
                graph.bridge.show(StatePayload.encode(DashboardState.EMPTY, loadConfig(), WeatherPoll.latest))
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
        writeConfig { it.copy(weatherPlace = typed) }
        geocodeJob?.cancel()
        if (typed.isBlank()) {
            uiGeocodingPlace.value = false
            geocodeJob = lifecycleScope.launch {
                writeConfig {
                    it.copy(
                        weatherPlaceLabel = "",
                        weatherLat = null,
                        weatherLon = null,
                    )
                }
            }
            return
        }
        uiGeocodingPlace.value = true
        geocodeJob = lifecycleScope.launch {
            delay(600)
            val place = withContext(Dispatchers.IO) { graph.weatherApi.geocode(typed) }
            uiGeocodingPlace.value = false
            writeConfig {
                it.copy(
                    weatherPlaceLabel = place?.label.orEmpty(),
                    weatherLat = place?.latitude,
                    weatherLon = place?.longitude,
                )
            }
            if (place != null) WeatherPoll.nudge()
        }
    }

    internal fun onLocationToggle(on: Boolean) {
        val allowed = checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        when {
            !on -> writeConfig { it.copy(weatherUseDevice = false) }
            allowed -> {
                writeConfig { it.copy(weatherUseDevice = true) }
                WeatherPoll.nudge()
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
        if (granted) WeatherPoll.nudge()
    }

    private var fontImportForWidgets = false

    internal fun openFontPickerPub() {
        val config = ConfigStore(this).load()
        FontPicker.show(
            this, config.theme, config.font,
            onPick = ::setFont,
            onImport = {
                fontImportForWidgets = false
                pickFont.launch(arrayOf("font/*", "application/*"))
            },
            onRemove = { font ->
                val cur = ConfigStore(this).load()
                PanelFonts.remove(font)
                if (cur.font == font || cur.widgets.font == font) {
                    writeConfig { c ->
                        c.copy(
                            font = if (c.font == font) null else c.font,
                            widgets = if (c.widgets.font == font) c.widgets.copy(font = null) else c.widgets,
                        )
                    }
                }
                toast("${font.name} removed")
            },
        )
    }

    internal fun openWidgetFontPickerPub() {
        val config = ConfigStore(this).load()
        val panelLabel = config.font?.name ?: "Theme default"
        FontPicker.show(
            this, config.theme, config.widgets.font,
            onPick = ::setWidgetFont,
            onImport = {
                fontImportForWidgets = true
                pickFont.launch(arrayOf("font/*", "application/*"))
            },
            onRemove = { font ->
                val cur = ConfigStore(this).load()
                PanelFonts.remove(font)
                if (cur.font == font || cur.widgets.font == font) {
                    writeConfig { c ->
                        c.copy(
                            font = if (c.font == font) null else c.font,
                            widgets = if (c.widgets.font == font) c.widgets.copy(font = null) else c.widgets,
                        )
                    }
                }
                toast("${font.name} removed")
            },
            title = "Widget font",
            defaultLabel = "Match panel font ($panelLabel)",
            defaultFaceFont = config.font,
        )
    }

    private val pickFont = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val font = PanelFonts.import(this, uri)
        if (font == null) {
            toast("That file is not a font the panel can use")
            return@registerForActivityResult
        }
        if (fontImportForWidgets) setWidgetFont(font) else setFont(font)
        toast("${font.name} imported")
    }

    private fun setFont(font: PanelFont?) {
        writeConfig { it.copy(font = font) }
    }

    private fun setWidgetFont(font: PanelFont?) {
        writeConfig { it.copy(widgets = it.widgets.copy(font = font)) }
    }

    internal fun pickArtPub() = pickArt.launch("image/*")

    private val pickArt = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val path = ArtImport.store(this, uri)
        if (path == null) {
            toast("Could not read that image")
            return@registerForActivityResult
        }
        cropArtworkPub(path)
    }

    internal fun cropArtworkPub(path: String, reuseTransform: Boolean = false) {
        val bitmap = BitmapFactory.decodeFile(path)
        if (bitmap == null) {
            toast("Could not read that image")
            return
        }
        val existing = ConfigStore(this).load().art
        val view = ArtCropView(this).apply {
            setImage(
                bitmap,
                if (reuseTransform) existing.panX else 0f,
                if (reuseTransform) existing.panY else 0f,
                if (reuseTransform) existing.zoom else 1f,
            )
        }
        Modal.show(
            Modal.builder(this)
                .setTitle("Drag to move, pinch to zoom")
                .setView(view)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use it") { _, _ ->
                    writeConfig {
                        it.copy(art = ArtConfig(imagePath = path, panX = view.panX, panY = view.panY, zoom = view.zoom))
                    }
                    toast("Artwork set")
                },
        )
    }

    internal fun pickBackdropPub() = pickBackdrop.launch("image/*")

    private val pickBackdrop = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val path = ArtImport.store(this, uri, ArtImport.Slot.BACKGROUND_PENDING)
        if (path == null) {
            toast("Could not read that image")
            return@registerForActivityResult
        }
        cropBackdropPub(path, pending = true)
    }

    internal fun cropBackdropPub(path: String, reuseTransform: Boolean = false, pending: Boolean = false) {
        val bitmap = BitmapFactory.decodeFile(path)
        if (bitmap == null) {
            toast("Could not read that image")
            return
        }
        val config = ConfigStore(this).load()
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

    internal fun pickVideoPub() = pickVideo.launch(arrayOf("video/*"))

    private val pickVideo = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        VideoFiles.hold(this, uri)
        val keep = ConfigStore(this).load().video
        editVideoPub(
            uri,
            dev.kb896.aiusage.data.VideoConfig(
                loop = keep.loop, playback = keep.playback,
                easeIn = keep.easeIn, easeOut = keep.easeOut,
                easeInMs = keep.easeInMs, easeOutMs = keep.easeOutMs,
            ),
        )
    }

    internal fun editVideoPub(
        uri: Uri,
        initial: dev.kb896.aiusage.data.VideoConfig = ConfigStore(this).load().video,
    ) {
        VideoEditor.show(this, uri, initial, ConfigStore(this).load().background) { video, behind ->
            writeConfig {
                it.copy(video = video, background = behind, backdropKind = BackdropKind.VIDEO)
            }
            VideoFiles.keepOnly(this, video.clipPath, video.reversePath)
            toast("Background set")
        }
    }

    internal fun openAppPickerPub() {
        val store = ConfigStore(this)
        AppPicker.show(
            this,
            object : AppPicker.Actions {
                override fun pinned() = store.load().portalApps
                override fun pin(pkg: String, on: Boolean): Boolean {
                    val next = PortalApps.pinned(store.load().portalApps, pkg, on)
                    if (on && pkg !in next) return false
                    writeConfig {
                        if (on) it.copy(portalApps = next)
                        else it.copy(
                            portalApps = next, portalDpi = it.portalDpi - pkg,
                            portalWidth = it.portalWidth - pkg, portalConfined = it.portalConfined - pkg,
                        )
                    }
                    return true
                }
                override fun moveUp(pkg: String) {
                    writeConfig { it.copy(portalApps = PortalApps.movedUp(it.portalApps, pkg)) }
                }
                override fun settings(pkg: String, label: String, changed: () -> Unit) {
                    val now = store.load()
                    PortalAppSheet.show(
                        this@MainActivity, pkg, label,
                        now.portalDpi[pkg], RearDensity.appDefault(pkg),
                        pkg in now.portalConfined, now.portalWidth[pkg],
                        onDpi = { dpi ->
                            writeConfig { c -> c.copy(portalDpi = if (dpi == null) c.portalDpi - pkg else c.portalDpi + (pkg to dpi)) }
                        },
                        onWidth = { w ->
                            writeConfig { c ->
                                if (w == null) c.copy(portalWidth = c.portalWidth - pkg)
                                else c.copy(portalWidth = c.portalWidth + (pkg to w), portalConfined = c.portalConfined + pkg)
                            }
                        },
                        onConfined = { on ->
                            writeConfig { c ->
                                c.copy(portalConfined = if (on) c.portalConfined + pkg else c.portalConfined - pkg)
                            }
                        },
                        onUnpin = if (pkg in now.portalApps) ({ pin(pkg, false); changed() }) else null,
                    )
                }
            },
        ) { syncFromConfig(force = true) }
    }

    internal fun askPortalTilePub() {
        Thread {
            val addedDirect = graph.bridge.addPortalTile()
            runOnUiThread {
                if (addedDirect) {
                    val config = ConfigStore(this).load()
                    if (!config.portalTileAdded) {
                        writeConfig { PortalGuide.settled(it.copy(portalTileAdded = true)) }
                    }
                    Toast.makeText(this, "Added “Send to back” to Quick Settings", Toast.LENGTH_SHORT).show()
                } else {
                    PortalGuideCard.requestTile(this) { added ->
                        when (added) {
                            true -> {
                                val config = ConfigStore(this).load()
                                if (!config.portalTileAdded) {
                                    writeConfig { PortalGuide.settled(it.copy(portalTileAdded = true)) }
                                }
                            }
                            false -> Unit
                            null -> Toast.makeText(
                                this,
                                "Couldn't ask here: add “Send to back” from Quick Settings' edit list",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
            }
        }.start()
    }

    // ── Advanced / Debug / Xiaomi Rear App ───────────────────────────────────

    internal fun resetEverythingPub() {
        val store = ConfigStore(this)
        ArtImport.clear(this)
        store.save(PanelConfig.DEFAULT)
        uiConfigState.value = PanelConfig.DEFAULT
        graph.bridge.update(StatePayload.encode(DashboardState.EMPTY, PanelConfig.DEFAULT, WeatherPoll.latest))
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
                val text = "New Rear UI ${dev.kb896.aiusage.BuildConfig.VERSION_NAME}\n$report"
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
                            StatePayload.encode(DashboardState.EMPTY, loadConfig(), WeatherPoll.latest),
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
        val handler = Handler(Looper.getMainLooper())
        fakes.forEachIndexed { i, (app, title, text) ->
            handler.postDelayed({
                val key = "fake:${System.currentTimeMillis()}:$i"
                sendBroadcast(
                    Intent(RearActivity.ACTION_NOTIFICATION).setPackage(packageName)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, app)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, packageName)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_TITLE, title)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, text),
                )
                dev.kb896.aiusage.service.BackNotices.posted(
                    this, dev.kb896.aiusage.rear.NoticeShade.Item(key, packageName, app, title, text),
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
            "adb shell pm grant dev.kb896.aiusage moe.shizuku.manager.permission.API_V23"
    }
}
