package com.newrearui.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.lifecycle.withResumed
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
    internal val uiStatusTick = mutableStateOf(0)
    internal val uiFaceEnrolled = mutableStateOf(false)
    internal val uiFaceCameraAllowed = mutableStateOf(false)
    internal val uiGeocodingPlace = mutableStateOf(false)
    internal val uiPreviewWidgetsAod = mutableStateOf(false)
    internal val uiPreviewWidgetIndex = mutableStateOf(0)
    internal val uiExpandedWidgetId = mutableStateOf<WidgetId?>(null)
    internal val uiWidgetSectionTab = mutableStateOf(0)
    internal val activeDialog = mutableStateOf<ActiveDialog?>(null)
    internal val uiUpdateState = mutableStateOf(UpdateCheck.State())

    private var previewView: PanelPreviewView? = null
    private var previewBound = false
    private var currentTab = TAB_GENERAL
    private var panelHidden = false
    private var stopWatchingConfig: (() -> Unit)? = null
    private var writingConfig = false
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

        val target = savedInstanceState?.getString("fontWidgetTarget")
        pendingImportTargetWidget = WidgetId.entries.firstOrNull { it.name == target }
        pendingImportForMiFitness = savedInstanceState?.getBoolean("fontFitnessTarget") == true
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
        val saved = uiConfigState.value
        if (savedInstanceState?.getBoolean("geocoding") == true &&
            !saved.weatherUseDevice && saved.weatherPlace.isNotBlank() && saved.weatherLat == null
        ) {
            onPlaceTyped(saved.weatherPlace)
        }

        if (noticeDue()) {
            activeDialog.value = ActiveDialog.PrivacyNotice {
                buildSetupRows(autoOpen = true)
            }
        } else {
            buildSetupRows(autoOpen = true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("fontWidgetTarget", pendingImportTargetWidget?.name)
        outState.putBoolean("fontFitnessTarget", pendingImportForMiFitness)
        outState.putBoolean("geocoding", uiGeocodingPlace.value)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        super.onPause()
        stopWatchingConfig?.invoke()
        stopWatchingConfig = null
        if (uiPreviewConfigState.value != null) {
            clearLivePreview()
            graph.bridge.update(WeatherPoll.payload(graph.repository.state.value, loadConfig()))
        }
        // Backgrounding re-locks revealed account details.
        Unlock.lockForBackground()
    }

    override fun onResume() {
        super.onResume()
        uiFaceEnrolled.value = com.newrearui.launcher.face.FaceStore(this).enrolled()
        uiFaceCameraAllowed.value = checkSelfPermission(android.Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        graph.bridge.syncRearFace()
        uiHasNotificationAccess.value = Setup.notificationAccess(this)
        val hadActivityPermission = uiHasActivityPermission.value
        refreshActivityPermission()
        if (hadActivityPermission != uiHasActivityPermission.value) {
            sendBroadcast(Intent(RearPanelService.ACTION_REFRESH_STEPS).setPackage(packageName))
        }
        stopWatchingConfig?.invoke()
        stopWatchingConfig = null
        val resumeCfg = ConfigStore(this).load()
        loadPortalPreview(resumeCfg.portalApps, resumeCfg.portalOnlySelected, again = true)
        syncFromConfig(force = true, loaded = resumeCfg)
        stopWatchingConfig = ConfigStore(this).listen {
            if (writingConfig) return@listen
            runOnUiThread {
                if (!isFinishing && !isDestroyed) syncFromConfig(force = false)
            }
        }

        if (graph.bridge.status().granted) graph.bridge.bind()
        refreshStatus()
        buildSetupRows(autoOpen = false)
        checkForUpdates()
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
            } catch (e: Exception) {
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
        stopWatchingConfig?.invoke()
        stopWatchingConfig = null
        (activeDialog.value as? ActiveDialog.CropArtwork)?.bitmap
            ?.takeIf { !it.isRecycled }?.recycle()
        (activeDialog.value as? ActiveDialog.CropBackdrop)?.bitmap
            ?.takeIf { !it.isRecycled }?.recycle()
        livePreviewHandler.removeCallbacksAndMessages(null)
        fakeNotifHandler.removeCallbacksAndMessages(null)
        geocodeJob?.cancel()
        imageImportJob?.cancel()
        previewBound = false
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
        graph.bridge.update(WeatherPoll.payload(graph.repository.state.value, cfg))
    }

    private fun clearLivePreview() {
        livePreviewHandler.removeCallbacks(flushLivePreview)
        pendingLiveConfig = null
        uiPreviewConfigState.value = null
    }

    internal fun writeConfig(edit: (PanelConfig) -> PanelConfig) {
        clearLivePreview()
        val store = ConfigStore(this)
        lateinit var prev: PanelConfig
        val config = try {
            writingConfig = true
            store.update { current ->
                prev = current
                withResolvedTheme(edit(current), current)
            }
        } finally {
            writingConfig = false
        }
        if (prev.frontSwipe != config.frontSwipe) {
            graph.bridge.setFrontSwipe(config.frontSwipe)
        }
        uiConfigState.value = config
        if (prev.activeMainScreen != config.activeMainScreen && currentTab == TAB_SCREENS) {
            uiPreviewSurface.value = PREVIEW_AUTO
        }
        lastLivePushMs = android.os.SystemClock.uptimeMillis()
        graph.bridge.update(WeatherPoll.payload(graph.repository.state.value, config))
        refreshPreview()
    }

    private fun syncFromConfig(force: Boolean, loaded: PanelConfig? = null) {
        val config = withResolvedTheme(loaded ?: ConfigStore(this).load())
        if (force || uiConfigState.value != config) {
            if (force) clearLivePreview()
            uiConfigState.value = config
            refreshPreview()
        }
    }

    // ── Preview wiring ───────────────────────────────────────────────────────

    internal fun obtainPreviewView(context: Context): PanelPreviewView {
        val first = previewView == null
        val v = previewView ?: PanelPreviewView(context).also { previewView = it }
        refreshPreview()
        if (first && previewBound) requestPreviewState()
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
            graph.bridge.update(WeatherPoll.payload(graph.repository.state.value, resolved))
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
        previewBound = true
        if (previewView != null) requestPreviewState()
    }

    private fun requestPreviewState() {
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
        val config = uiPreviewConfigState.value ?: uiConfigState.value
        preview.config = config
        preview.state = PanelState.EMPTY
        preview.weather = WeatherPoll.readingFor(config)
        applyTabToPreview(preview, currentTab)
        loadPortalPreview(config.portalApps, config.portalOnlySelected)
    }

    internal val uiPreviewSurface = mutableStateOf(PREVIEW_AUTO)
    internal val uiPreviewSelector = mutableStateOf(false)
    internal val uiHasActivityPermission = mutableStateOf(false)
    private var glassPreviewKey: String? = null

    private var pendingPermAskAtMs = 0L
    private var pendingPermFallbackTitle: String? = null
    private var pendingPermFallbackMsg: String? = null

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
            refreshStatusPub()
        } else {
            pendingPermAskAtMs = android.os.SystemClock.elapsedRealtime()
            pendingPermFallbackTitle = "Physical Activity permission needed"
            pendingPermFallbackMsg = "Android won't show the prompt again because it was denied earlier. Allow Physical activity under App info -> Permissions so Mi Fitness & step widgets can count steps."
            askActivityRecognition.launch(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    private val askActivityRecognition = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        uiHasActivityPermission.value = granted
        if (granted) {
            sendBroadcast(Intent(RearPanelService.ACTION_REFRESH_STEPS).setPackage(packageName))
        } else if (android.os.SystemClock.elapsedRealtime() - pendingPermAskAtMs < 350L &&
            !shouldShowRequestPermissionRationale(android.Manifest.permission.ACTIVITY_RECOGNITION)
        ) {
            toastForStatus("Enable Physical activity in Permissions")
            openAppSettingsPub()
        }
        refreshStatusPub()
    }

    internal fun requestLocationPermissionPub() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            refreshStatusPub()
        } else {
            pendingPermAskAtMs = android.os.SystemClock.elapsedRealtime()
            askLocationStatus.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    private val askLocationStatus = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted && android.os.SystemClock.elapsedRealtime() - pendingPermAskAtMs < 350L &&
            !shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            toastForStatus("Enable Location in Permissions")
            openAppSettingsPub()
        }
        refreshStatusPub()
    }

    internal fun requestCameraPermissionPub() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            uiFaceCameraAllowed.value = true
            refreshStatusPub()
        } else {
            pendingPermAskAtMs = android.os.SystemClock.elapsedRealtime()
            askCameraStatus.launch(android.Manifest.permission.CAMERA)
        }
    }

    private val askCameraStatus = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        uiFaceCameraAllowed.value = granted
        if (!granted && android.os.SystemClock.elapsedRealtime() - pendingPermAskAtMs < 350L &&
            !shouldShowRequestPermissionRationale(android.Manifest.permission.CAMERA)
        ) {
            toastForStatus("Enable Camera in Permissions")
            openAppSettingsPub()
        }
        refreshStatusPub()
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
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            TAB_MEDIA -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_MEDIA, aod = false)
            }
            TAB_AOD -> {
                preview.selector(false)
                preview.forceClock(true)
                preview.controlCenter(false)
                preview.notice(false)
                preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = true)
            }
            TAB_PORTAL -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.portal(true, guestControls = false)
            }
            TAB_WIDGETS -> {
                preview.selector(false)
                preview.forceClock(false)
                preview.controlCenter(false)
                preview.notice(false)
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
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            PREVIEW_QS -> {
                preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.controlCenter(true)
            }
            PREVIEW_NOTIF -> {
                preview.controlCenter(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.notice(true, force = true)
            }
            PREVIEW_MEDIA -> {
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_MEDIA, aod = false)
            }
            PREVIEW_APPS -> {
                preview.controlCenter(false); preview.notice(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
                preview.portal(true, guestControls = true)
            }
            PREVIEW_AOD -> {
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = true)
            }
            PREVIEW_WIDGETS -> {
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_WIDGETS_AUTO, aod = false)
            }
        }
    }

    private fun applyGlassKeyToPreview(preview: PanelPreviewView, key: String?) {
        when {
            key == null -> {
                preview.forceClock(true)
                preview.controlCenter(false); preview.notice(false); preview.portal(false)
                preview.show(RearDialView.PAGE_NOTICES, aod = false)
            }
            key.startsWith("qs_") -> applyExplicitSurface(preview, PREVIEW_QS)
            key.startsWith("notif_") -> applyExplicitSurface(preview, PREVIEW_NOTIF)
            key.startsWith("portal_") -> applyExplicitSurface(preview, PREVIEW_APPS)
            key == com.newrearui.launcher.data.GlassElementKey.WIDGETS -> applyExplicitSurface(preview, PREVIEW_WIDGETS)
            key == com.newrearui.launcher.data.GlassElementKey.LOCK_SLIDER -> applyExplicitSurface(preview, PREVIEW_AOD)
            key == com.newrearui.launcher.data.GlassElementKey.MEDIA_RINGS -> applyExplicitSurface(preview, PREVIEW_MEDIA)
            else -> applyExplicitSurface(preview, PREVIEW_CLOCK)
        }
    }

    internal fun setPreviewPeek(notice: Boolean) {
        if (uiPreviewSurface.value != PREVIEW_AUTO) return
        val preview = previewView ?: return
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
        uiStatusTick.value++
    }

    internal fun refreshStatusPub() {
        uiHasNotificationAccess.value = Setup.notificationAccess(this)
        refreshStatus()
        buildSetupRows(autoOpen = false)
    }

    internal fun rebindNotificationRelayPub() {
        runCatching {
            android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(this, com.newrearui.launcher.service.NotificationRelay::class.java),
            )
            toastForStatus("Rebinding notification relay…")
        }.onFailure {
            discloseNotificationAccessPub()
        }
        lifecycleScope.launch {
            delay(800)
            refreshStatusPub()
        }
    }

    internal fun openSystemSettingPub(action: String) {
        val opened = runCatching { startActivity(Intent(action)) }.isSuccess
        if (!opened) openAppSettingsPub()
    }

    internal fun openAppSettingsPub() {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null),
                ),
            )
        }
    }

    internal fun repairBrokenAssetsPub(): Int {
        var repaired = 0
        fun valid(path: String?) = !path.isNullOrBlank() && java.io.File(path).let { it.isFile && it.canRead() }
        fun fixFont(font: PanelFont?): PanelFont? {
            if (font == null) return null
            if (font.files.all { valid(it.path) }) return font
            repaired++
            return null
        }
        fun fixFrame(frame: com.newrearui.launcher.data.WidgetFrame): com.newrearui.launcher.data.WidgetFrame =
            frame.copy(font = fixFont(frame.font))
        writeConfig { cfg ->
            val safeBackdrop = cfg.backdrop.let { b ->
                if (b.imagePath != null && !valid(b.imagePath)) {
                    repaired++
                    b.copy(imagePath = null)
                } else b
            }
            val safeArt = cfg.art.let { a ->
                if (a.imagePath != null && !valid(a.imagePath)) {
                    repaired++
                    ArtConfig()
                } else a
            }
            val safeVideo = cfg.video.let { v ->
                val clipOk = v.clipPath == null || valid(v.clipPath)
                if (!clipOk) repaired++
                val clip = if (clipOk) v.clipPath else null
                val rev = if (clip != null) v.reversePath?.takeIf(::valid) else null
                v.copy(clipPath = clip, reversePath = rev)
            }
            val safeWidgets = cfg.widgets.let { w ->
                w.copy(
                    font = fixFont(w.font),
                    charging = w.charging.copy(frame = fixFrame(w.charging.frame)),
                    weather = w.weather.copy(frame = fixFrame(w.weather.frame)),
                    clockTimer = w.clockTimer.copy(frame = fixFrame(w.clockTimer.frame)),
                    system = w.system.copy(frame = fixFrame(w.system.frame)),
                    timer = w.timer.copy(frame = fixFrame(w.timer.frame)),
                    note = w.note.copy(frame = fixFrame(w.note.frame)),
                    fitness = w.fitness.copy(frame = fixFrame(w.fitness.frame)),
                )
            }
            val safeKind = when (cfg.backdropKind) {
                BackdropKind.IMAGE -> if (safeBackdrop.imagePath != null) BackdropKind.IMAGE else BackdropKind.SHADER
                BackdropKind.VIDEO -> if (safeVideo.clipPath != null) BackdropKind.VIDEO else BackdropKind.SHADER
                else -> cfg.backdropKind
            }
            cfg.copy(
                backdrop = safeBackdrop,
                art = safeArt,
                video = safeVideo,
                font = fixFont(cfg.font),
                fitnessMainScreenFont = fixFont(cfg.fitnessMainScreenFont),
                widgets = safeWidgets,
                backdropKind = safeKind,
            )
        }
        if (repaired > 0) {
            toastForStatus("Repaired $repaired missing asset reference${if (repaired == 1) "" else "s"}")
            refreshStatusPub()
        }
        return repaired
    }

    internal fun healStatusPub() {
        val serviceWasDown = !RearPanelService.isRunning
        RearPanelService.start(this)
        refreshStatusPub()
        var status = uiShizukuState.value
        if (status.running && status.granted) {
            graph.bridge.bind()
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    if (graph.bridge.panelAlive() == false) {
                        graph.bridge.ensureOnRear()
                    }
                }
                delay(900)
                withContext(Dispatchers.Main) { refreshStatusPub() }
            }
        }
        refreshStatusPub()
        status = uiShizukuState.value
        val steps = Setup.steps(this, status.granted, status.running)
        fun step(title: String) = steps.firstOrNull { it.title == title }
        if (!status.running) {
            step("Shizuku running")?.let { handleSetupStepClick(it) }
                ?: toastForStatus("Open Shizuku to start it")
            refreshStatusPub()
            return
        }
        if (!status.granted) {
            step("Allow this app in Shizuku")?.let { handleSetupStepClick(it) }
                ?: graph.bridge.requestPermission(this)
            refreshStatusPub()
            return
        }
        if (status.rearDisplayId < 0) {
            toastForStatus("Rear display not found on this phone")
            return
        }
        if (step("No battery restrictions")?.satisfied != true) {
            step("No battery restrictions")?.let { handleSetupStepClick(it) }
            refreshStatusPub()
            return
        }
        val config = uiConfigState.value
        val notifNeeded = config.showNotifications || config.showMedia
        if (!Setup.notificationAccess(this) && notifNeeded) {
            discloseNotificationAccessPub()
            refreshStatusPub()
            return
        }
        if (Setup.notificationAccess(this) && notifNeeded && !com.newrearui.launcher.service.RelayWatch.connected) {
            rebindNotificationRelayPub()
            return
        }
        if (checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED &&
            (config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS ||
                PanelConfig.MAIN_SCREEN_MI_FITNESS in config.enabledMainScreens ||
                config.widgets.fitness.frame.enabled)
        ) {
            requestActivityRecognition()
            return
        }
        if (Setup.xiaomiRearAppInstalled(this) == true) {
            onShowHideClicked()
            refreshStatusPub()
            return
        }
        if (uiShowLabel.value == "Setup" || uiShowLabel.value == "Show on the back") {
            onShowHideClicked()
            refreshStatusPub()
            return
        }
        if (repairBrokenAssetsPub() > 0) {
            return
        }
        if (Setup.panelAllowed(this, status)) {
            graph.bridge.show(WeatherPoll.payload(PanelState.EMPTY, loadConfig()))
        }
        refreshStatusPub()
        toastForStatus(if (serviceWasDown) "Restarted background service" else "Diagnostics complete — healed")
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
                graph.bridge.show(WeatherPoll.payload(PanelState.EMPTY, loadConfig()))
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
        val current = uiConfigState.value
        geocodeJob?.cancel()
        uiGeocodingPlace.value = false
        if (current.weatherUseDevice) return
        if (typed.isBlank()) {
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
            // A new query must never be saved with the previous city's coordinates,
            // even if the activity is recreated before the debounce expires.
            writeConfig { it.copy(weatherPlace = typed, weatherPlaceLabel = "", weatherLat = null, weatherLon = null) }
        }
        uiGeocodingPlace.value = true
        geocodeJob = lifecycleScope.launch {
            delay(600)
            val place = withContext(Dispatchers.IO) { graph.weatherApi.geocode(typed) }
            uiGeocodingPlace.value = false
            if (isFinishing || isDestroyed) return@launch
            writeConfig {
                if (it.weatherUseDevice || it.weatherPlace != typed) it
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
            !on -> {
                writeConfig { it.copy(weatherUseDevice = false) }
                val config = uiConfigState.value
                if (config.weatherPlace.isNotBlank() && config.weatherLat == null) onPlaceTyped(config.weatherPlace)
            }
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
        if (granted) onLocationToggle(true)
    }

    internal val importedFontsRevision = mutableStateOf(0)
    private var fontImportJob: Job? = null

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
        val app = applicationContext
        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                if (!PanelFonts.remove(app, font)) return@withContext false
                ConfigStore(app).update { PanelFonts.withoutImported(app, it, font) }
                true
            }
            importedFontsRevision.value++
            toast(if (removed) "${font.name} removed" else "Could not remove ${font.name}")
        }
    }

    internal fun toastPub(message: String) = toast(message)

    internal fun toastForStatus(message: String) = toast(message)

    private fun handlePickedFont(uri: Uri?, forWidgets: Boolean) {
        val widgetTarget = pendingImportTargetWidget
        val fitnessTarget = pendingImportForMiFitness
        pendingImportTargetWidget = null
        pendingImportForMiFitness = false
        if (uri == null) return
        fontImportJob?.cancel()
        fontImportJob = lifecycleScope.launch {
            val font = PanelFonts.importOffMain(this@MainActivity, uri)
            if (isFinishing || isDestroyed) return@launch
            if (font == null) {
                toast("That file is not a font the panel can use")
                return@launch
            }
            importedFontsRevision.value++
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
            if (isFinishing || isDestroyed) {
                if (path != null) ArtImport.clear(this@MainActivity, ArtImport.Slot.ART_PENDING)
                return@launch
            }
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
            var decoded: Bitmap? = null
            var handedOff = false
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching { decodeBitmapBounded(path) }.getOrNull().also { decoded = it }
                }
                if (isFinishing || isDestroyed) return@launch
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
                handedOff = true
            } finally {
                if (!handedOff) decoded?.takeIf { !it.isRecycled }?.recycle()
            }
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
            if (isFinishing || isDestroyed) {
                if (path != null) ArtImport.clear(this@MainActivity, ArtImport.Slot.BACKGROUND_PENDING)
                return@launch
            }
            if (path == null) { toast("Could not read that image"); return@launch }
            cropBackdropPub(path, pending = true)
        }
    }

    internal fun cropBackdropPub(path: String, reuseTransform: Boolean = false, pending: Boolean = false) {
        cropBackdropJob?.cancel()
        cropBackdropJob = lifecycleScope.launch {
            var decoded: Bitmap? = null
            var handedOff = false
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching { decodeBitmapBounded(path) }.getOrNull().also { decoded = it }
                }
                if (isFinishing || isDestroyed) return@launch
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
                handedOff = true
            } finally {
                if (!handedOff) decoded?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }

    private var videoReadJob: Job? = null

    internal fun pickVideoPub() {
        videoReadJob?.cancel()
        pickVideo.launch(arrayOf("video/*"))
    }

    private val pickVideo = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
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
        videoReadJob?.cancel()
        videoReadJob = lifecycleScope.launch {
            val duration = withContext(Dispatchers.IO) {
                runCatching {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(applicationContext, uri)
                        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    } finally {
                        r.release()
                    }
                }.getOrNull() ?: 0L
            }
            lifecycle.withResumed {
                if (isFinishing || isDestroyed || activeDialog.value != null) return@withResumed
                if (duration <= 0L) {
                    if (initial.originalUri == uri.toString()) {
                        toast("Could not read the original video. Choose it again.")
                        pickVideoPub()
                    } else {
                        toast("Could not read that video")
                    }
                    return@withResumed
                }
                activeDialog.value = ActiveDialog.VideoEditor(
                    source = uri,
                    durationMs = duration,
                    initial = initial,
                    initialBehind = ConfigStore(this@MainActivity).load().background,
                )
            }
        }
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
        clearLivePreview()
        imageImportJob?.cancel()
        cropArtworkJob?.cancel()
        cropBackdropJob?.cancel()
        fontImportJob?.cancel()
        videoReadJob?.cancel()
        geocodeJob?.cancel()
        uiGeocodingPlace.value = false
        val store = ConfigStore(this)
        for (slot in ArtImport.Slot.entries) ArtImport.clear(this, slot)
        VideoFiles.release(this, store.load().video.originalUri)
        VideoFiles.keepOnly(this)
        // Step history belongs to the sensor tracker. Resetting appearance must
        // not zero it on the panel only to jump back on the next step.
        val clean = store.update { current ->
            withResolvedTheme(PanelConfig.DEFAULT.copy(
                fitnessSteps = current.fitnessSteps,
                fitnessStepBuckets = current.fitnessStepBuckets,
            ))
        }
        graph.bridge.setFrontSwipe(clean.frontSwipe)
        uiPreviewWidgetsAod.value = false
        uiPreviewSelector.value = false
        uiPreviewWidgetIndex.value = 0
        uiExpandedWidgetId.value = null
        uiConfigState.value = clean
        graph.bridge.update(WeatherPoll.payload(PanelState.EMPTY, clean))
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
                val text = "TergoUI ${com.newrearui.launcher.BuildConfig.VERSION_NAME}\n$report"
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
                            WeatherPoll.payload(PanelState.EMPTY, loadConfig()),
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
        private const val TAB_STATUS = 8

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
