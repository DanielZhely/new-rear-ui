package com.newrearui.launcher.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.view.ViewGroup
import android.widget.Toast
import com.newrearui.launcher.rear.HapticCue
import com.newrearui.launcher.rear.RearHaptics
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import com.newrearui.launcher.BuildConfig
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.*
import com.newrearui.launcher.rear.BannerTime
import com.newrearui.launcher.rear.RearActivity
import com.newrearui.launcher.rear.RearThemeLook
import com.newrearui.launcher.rear.Weather
import com.newrearui.launcher.service.UpdateCheck
import com.newrearui.launcher.ui.glass.Silk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import top.yukonga.miuix.kmp.theme.miuixShape
import kotlin.math.roundToInt

private const val TAB_GENERAL = 0
private const val TAB_SCREENS = 1
private const val TAB_GLASS = 2
private const val TAB_CLOCK = 3
private const val TAB_MEDIA = 4
private const val TAB_PORTAL = 5
private const val TAB_AOD = 6
private const val TAB_WIDGETS = 7
private const val TAB_STATUS = 8

/**
 * Root composable for the front-screen settings UI.
 *
 * Uses MiuiX on a plain system-matching surface (no dynamic silk/backdrop wallpaper
 * or custom glass panes on the front screen). All rear-screen content and [PanelPreviewView]
 * remain completely intact.
 */
@Composable
fun MiuixSettingsApp(activity: MainActivity) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme() else lightColorScheme()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    MiuixTheme(colors = colors, smoothRounding = true) {
        val tabs = remember {
            listOf(
                R.drawable.ic_tab_general to "General",
                R.drawable.ic_tab_screens to "Screens",
                R.drawable.ic_tab_glass to "Glass",
                R.drawable.ic_tab_info to "Clock",
                R.drawable.ic_tab_media to "Media",
                R.drawable.ic_tab_portal to "Apps",
                R.drawable.ic_tab_aod to "AOD",
                R.drawable.ic_tab_widgets to "Widgets",
                R.drawable.ic_tab_status to "Status",
            )
        }
        var selectedTab by rememberSaveable { mutableStateOf(TAB_GENERAL) }
        var searchQuery by rememberSaveable { mutableStateOf("") }
        var pendingScrollKey by remember { mutableStateOf<String?>(null) }
        var pendingSearchPreview by remember { mutableStateOf<Int?>(null) }
        val listState = rememberLazyListState()
        val statusListState = rememberLazyListState()
        val backdrop = rememberLayerBackdrop()
        val config = activity.uiConfigState.value
        val shizukuStatus = activity.uiShizukuState.value
        val isStatusPage = selectedTab == TAB_STATUS && searchQuery.isBlank()
        // Pre-warm status checks off the UI thread so entering Status renders immediately with zero stutter.
        val (statusChecks, statusEnvLoaded) = rememberStatusChecks(activity)
        var statusScanNonce by remember { mutableIntStateOf(0) }
        var statusEntranceTick by remember { mutableIntStateOf(0) }
        val statusTransition by animateFloatAsState(
            targetValue = if (isStatusPage) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.92f, stiffness = 400f),
            label = "statusHeaderTransition",
        )
        val darkTheme = isSystemInDarkTheme()
        val pageSurfaceBg by animateColorAsState(
            targetValue = if (isStatusPage && darkTheme) Color.Black else MiuixTheme.colorScheme.surface,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
            label = "pageSurfaceBg",
        )
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        val density = LocalDensity.current
        val imeVisible = WindowInsets.ime.getBottom(density) > 0
        var imeClosingGrace by remember { mutableStateOf(false) }
        LaunchedEffect(imeVisible) {
            if (imeVisible) {
                imeClosingGrace = true
            } else {
                // Keep BackHandler disabled briefly while predictive-back / IME close settles so
                // dismissing the keyboard never simultaneously clears search results.
                delay(350)
                imeClosingGrace = false
            }
        }

        // Only clear search on Back once the keyboard is already dismissed.
        BackHandler(enabled = searchQuery.isNotEmpty() && !imeVisible && !imeClosingGrace) {
            searchQuery = ""
            focusManager.clearFocus()
            keyboardController?.hide()
        }

        LaunchedEffect(listState.isScrollInProgress, searchQuery) {
            if (listState.isScrollInProgress && searchQuery.isNotEmpty() && imeVisible) {
                keyboardController?.hide()
                focusManager.clearFocus()
            }
        }

        var shownTab by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(selectedTab) {
            val previousTab = shownTab
            shownTab = selectedTab
            val preview = pendingSearchPreview
            activity.onTabChanged(selectedTab, resetPreviewSurface = preview == null)
            preview?.let { activity.setPreviewSurface(it) }
            if (selectedTab == TAB_STATUS) {
                statusScanNonce++
                statusEntranceTick++
                if (pendingScrollKey == null) statusListState.scrollToItem(0)
                // Let the initial spring transition frames run at full frame rate before polling Shizuku/Setup.
                delay(160)
                activity.refreshStatusPub()
            } else if (pendingScrollKey == null && previousTab != null && previousTab != selectedTab) {
                listState.scrollToItem(0)
            }
        }

        LaunchedEffect(pendingScrollKey) {
            val key = pendingScrollKey ?: return@LaunchedEffect
            val preview = pendingSearchPreview
            if (preview != null) {
                activity.setPreviewSurface(preview)
            } else {
                activity.setPreviewSurface(MainActivity.PREVIEW_AUTO)
            }
            try {
                val targetList = if (selectedTab == TAB_STATUS) statusListState else listState
                if (selectedTab == TAB_STATUS) delay(60)
                val idx = expectedTabItemKeys(
                    tab = selectedTab,
                    config = config,
                    hasRecoveryIssue = !shizukuStatus.running || !shizukuStatus.granted || shizukuStatus.rearDisplayId < 0,
                ).indexOf(key)
                if (idx >= 0) {
                    targetList.animateScrollToItem(idx)
                } else {
                    targetList.scrollToItem(0)
                }
            } finally {
                if (pendingScrollKey == key) {
                    pendingScrollKey = null
                    pendingSearchPreview = null
                }
            }
        }

        // Mirror notification surface peeks onto the preview while scrolling.
        val searching = searchQuery.isNotBlank()
        LaunchedEffect(searching, selectedTab) {
            if (searching) {
                activity.setPreviewPeek(notice = false)
                return@LaunchedEffect
            }
            when (selectedTab) {
                TAB_GENERAL -> {
                    snapshotFlow {
                        listState.layoutInfo.visibleItemsInfo.any { it.key == "general_notifications" }
                    }
                        .distinctUntilChanged()
                        .collect { notice ->
                            activity.setPreviewPeek(notice = notice)
                        }
                }
                TAB_GLASS -> {
                    // Preserve Glass preview targets (notif_*, etc.) while scrolling.
                }
                else -> activity.setPreviewPeek(notice = false)
            }
        }

        Scaffold(
            bottomBar = {
                if (!imeVisible) {
                    HyperOsCapsuleTabBar(
                        tabs = tabs,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                        backdrop = backdrop,
                    )
                }
            },
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
                    .background(pageSurfaceBg)
                    .padding(top = paddingValues.calculateTopPadding()),
            ) {
                // Smoothly collapse the pinned preview + search header when entering Status without
                // detaching PanelPreviewView (zero AndroidView re-inflation hitch on tab switches).
                val headerAlpha = (1f - statusTransition * 1.55f).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val collapsedHeight = (placeable.height * (1f - statusTransition))
                                .roundToInt()
                                .coerceAtLeast(0)
                            layout(placeable.width, collapsedHeight) {
                                if (collapsedHeight > 0) {
                                    placeable.placeWithLayer(0, 0) {
                                        alpha = headerAlpha
                                        translationY = -placeable.height * 0.16f * statusTransition
                                        val s = 1f - 0.03f * statusTransition
                                        scaleX = s
                                        scaleY = s
                                        clip = true
                                    }
                                }
                            }
                        },
                ) {
                    MiuixPinnedHeader(
                        activity = activity,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        compactForIme = imeVisible,
                        previewAlpha = headerAlpha,
                    )
                }

                AnimatedContent(
                    targetState = isStatusPage,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .imePadding(),
                    transitionSpec = {
                        if (targetState) {
                            (fadeIn(tween(280, delayMillis = 45, easing = FastOutSlowInEasing)) +
                                slideInVertically(spring(dampingRatio = 0.88f, stiffness = 310f)) { (it * 0.06f).roundToInt() } +
                                scaleIn(initialScale = 0.96f, animationSpec = spring(dampingRatio = 0.88f, stiffness = 310f))) togetherWith
                                (fadeOut(tween(170, easing = FastOutSlowInEasing)) +
                                    scaleOut(targetScale = 0.98f, animationSpec = tween(170)))
                        } else {
                            (fadeIn(tween(260, delayMillis = 40, easing = FastOutSlowInEasing)) +
                                slideInVertically(spring(dampingRatio = 0.90f, stiffness = 340f)) { -(it * 0.04f).roundToInt() }) togetherWith
                                (fadeOut(tween(170, easing = FastOutSlowInEasing)) +
                                    scaleOut(targetScale = 0.95f, animationSpec = tween(170)))
                        }
                    },
                    label = "statusPageTransition",
                ) { onStatus ->
                    if (onStatus) {
                        LazyColumn(
                            state = statusListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                top = 6.dp,
                                end = 16.dp,
                                bottom = paddingValues.calculateBottomPadding() + 20.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            statusTabItems(
                                activity = activity,
                                checks = statusChecks,
                                envLoaded = statusEnvLoaded,
                                scanNonce = statusScanNonce,
                                onRequestScan = { statusScanNonce++ },
                                entranceTick = statusEntranceTick,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                top = 12.dp,
                                end = 16.dp,
                                bottom = paddingValues.calculateBottomPadding() + 16.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (searchQuery.isNotBlank()) {
                                settingsSearchItems(
                                    query = searchQuery,
                                    onPickSuggestion = { searchQuery = it },
                                    onPickResult = { result ->
                                        searchQuery = ""
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                        result.entry.expandWidget?.let { wid ->
                                            activity.uiWidgetSectionTab.value = (result.entry.widgetSectionTab ?: 0).coerceIn(0, 1)
                                            activity.uiExpandedWidgetId.value = wid
                                        }
                                        pendingSearchPreview = result.entry.previewSurface
                                        pendingScrollKey = result.entry.sectionKey
                                        selectedTab = result.entry.tab
                                    },
                                )
                            } else {
                                recoveryStatusItems(activity)

                                when (selectedTab) {
                                    TAB_GENERAL -> {
                                        creditsAndUpdateItems(activity)
                                        generalTabItems(activity, onOpenGlassTab = { selectedTab = TAB_GLASS })
                                    }
                                    TAB_SCREENS -> screensTabItems(
                                        activity = activity,
                                        onOpenClockTab = { selectedTab = TAB_CLOCK },
                                        onOpenWeatherSettings = {
                                            pendingScrollKey = "general_weather"
                                            selectedTab = TAB_GENERAL
                                        },
                                    )
                                    TAB_GLASS -> glassTabItems(activity)
                                    TAB_CLOCK -> clockTabItems(activity)
                                    TAB_MEDIA -> mediaTabItems(activity)
                                    TAB_PORTAL -> portalTabItems(activity)
                                    TAB_AOD -> aodTabItems(activity)
                                    TAB_WIDGETS -> widgetsTabItems(activity)
                                }
                            }
                        }
                    }
                }
            }

            MiuixDialogHost(activity = activity)
        }
    }
}

@Composable
private fun HyperOsCapsuleTabBar(
    tabs: List<Pair<Int, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop,
) {
    val dark = isSystemInDarkTheme()
    val barBg = if (dark) Color(0xFF222428).copy(alpha = 0.45f) else Color(0xFFE2E4E8).copy(alpha = 0.52f)
    val pillBg = if (dark) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.08f)
    val borderCol = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.22f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(59.dp)
                .shadow(10.dp, CircleShape, clip = false)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { CircleShape },
                    effects = {
                        blur(17.dp.toPx())
                    },
                    highlight = { null },
                    shadow = { null },
                    innerShadow = { null },
                    onDrawSurface = {
                        drawRect(barBg)
                        val w = 1.dp.toPx()
                        val half = w * 0.5f
                        val r = (size.height - w) * 0.5f
                        drawRoundRect(
                            color = borderCol,
                            topLeft = Offset(half, half),
                            size = Size(size.width - w, size.height - w),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = w),
                        )
                    },
                )
                .padding(4.dp),
        ) {
            val visibleSlots = 5
            val maxShift = (tabs.size - visibleSlots).coerceAtLeast(0).toFloat()
            val slotWidth = maxWidth / visibleSlots
            // Keep the selected icon centered in the 5-slot dock whenever possible.
            val targetAutoShift = if (maxShift <= 0f) 0f else (selectedIndex - 2f).coerceIn(0f, maxShift)
            val latestAutoShift by rememberUpdatedState(targetAutoShift)
            var manualShift by remember { mutableStateOf<Float?>(null) }
            LaunchedEffect(selectedIndex) { manualShift = null }
            val shiftTarget = manualShift ?: targetAutoShift
            val shiftSlots by animateFloatAsState(
                targetValue = shiftTarget,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "tab_capsule_shift",
            )
            val indicatorRelX by animateDpAsState(
                targetValue = slotWidth * selectedIndex,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "tab_capsule",
            )
            val slotPx = with(androidx.compose.ui.platform.LocalDensity.current) { slotWidth.toPx().coerceAtLeast(1f) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .pointerInput(maxShift, slotPx) {
                        if (maxShift <= 0f) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                val cur = manualShift ?: latestAutoShift
                                manualShift = cur.roundToInt().toFloat().coerceIn(0f, maxShift)
                            },
                            onDragCancel = { manualShift = null },
                        ) { change, dragAmount ->
                            change.consume()
                            val cur = manualShift ?: latestAutoShift
                            manualShift = (cur - dragAmount / slotPx).coerceIn(0f, maxShift)
                        }
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .wrapContentWidth(align = Alignment.Start, unbounded = true)
                        .offset(x = indicatorRelX - slotWidth * shiftSlots)
                        .width(slotWidth)
                        .clip(CircleShape)
                        .background(pillBg),
                )
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .wrapContentWidth(align = Alignment.Start, unbounded = true)
                        .offset(x = -slotWidth * shiftSlots)
                        .width(slotWidth * tabs.size),
                ) {
                    tabs.forEachIndexed { index, (iconRes, label) ->
                        val selected = index == selectedIndex
                        val tint = if (selected) MiuixTheme.colorScheme.onSurface
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary
                        val pos = index - shiftSlots
                        val visibleFraction = (minOf(pos + 1f, visibleSlots.toFloat()) - maxOf(pos, 0f)).coerceIn(0f, 1f)
                        val tabContext = androidx.compose.ui.platform.LocalContext.current
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .alpha(visibleFraction)
                                .clip(CircleShape)
                                .clickable(enabled = visibleFraction > 0.15f) {
                                    manualShift = null
                                    if (!selected) RearHaptics.play(tabContext, HapticCue.TICK)
                                    onSelect(index)
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(iconRes),
                                contentDescription = label,
                                tint = tint,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = label,
                                color = tint,
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ─── Pinned header: icon, label, live rear-screen preview ─────────────────────

@Composable
private fun MiuixPinnedHeader(
    activity: MainActivity,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    compactForIme: Boolean = false,
    previewAlpha: Float = 1f,
) {
    val previewConfig = activity.previewConfigForUi()
    var appIcon by remember(activity) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(activity) {
        appIcon = withContext(Dispatchers.IO) {
            runCatching {
                val app = activity.applicationContext
                app.packageManager.getApplicationIcon(app.applicationInfo)
                    .toBitmap(96, 96)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    val appName = remember(activity) {
        activity.applicationInfo.loadLabel(activity.packageManager).toString()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val icon = appIcon
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(miuixShape(9.dp)),
                )
            } else {
                Spacer(Modifier.size(34.dp))
            }
            Text(
                text = appName,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        AnimatedVisibility(
            visible = !compactForIme,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AndroidView(
                    factory = { ctx ->
                        activity.obtainPreviewView(ctx).also { view ->
                            (view.parent as? ViewGroup)?.removeView(view)
                        }
                    },
                    update = { preview ->
                        if (preview.config != previewConfig) preview.config = previewConfig
                        if (preview.alpha != previewAlpha) preview.alpha = previewAlpha
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(miuixShape(22.dp)),
                )

                val previewSurface = activity.uiPreviewSurface.value
                val previewChips = remember {
                    listOf(
                        MainActivity.PREVIEW_AUTO to "Auto",
                        MainActivity.PREVIEW_CLOCK to "Clock",
                        MainActivity.PREVIEW_QS to "QS",
                        MainActivity.PREVIEW_NOTIF to "Notif",
                        MainActivity.PREVIEW_MEDIA to "Media",
                        MainActivity.PREVIEW_APPS to "Apps",
                        MainActivity.PREVIEW_AOD to "AOD",
                        MainActivity.PREVIEW_WIDGETS to "Widgets",
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    previewChips.forEach { (id, label) ->
                        val active = previewSurface == id
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f),
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (active) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                                    shape = CircleShape,
                                )
                                .clickable { activity.setPreviewSurface(id) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) MiuixTheme.colorScheme.primary
                                else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                            .border(
                                width = 1.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                                shape = CircleShape,
                            )
                            .clickable { activity.flashPreviewCharging() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Charge",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Sculpted HyperOS-style search capsule with vector lens icon & animated clear badge.
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var searchFocused by remember { mutableStateOf(false) }
        val active = searchFocused || searchQuery.isNotEmpty()
        val containerColor by animateColorAsState(
            targetValue = if (active) {
                MiuixTheme.colorScheme.surfaceContainer
            } else {
                MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f)
            },
            label = "searchBarBg",
        )
        val borderColor by animateColorAsState(
            targetValue = if (searchFocused) {
                MiuixTheme.colorScheme.primary.copy(alpha = 0.78f)
            } else if (searchQuery.isNotEmpty()) {
                MiuixTheme.colorScheme.primary.copy(alpha = 0.36f)
            } else {
                MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f)
            },
            label = "searchBarBorder",
        )
        val iconTint by animateColorAsState(
            targetValue = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            label = "searchIconTint",
        )
        val shape = RoundedCornerShape(22.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(shape)
                .background(containerColor)
                .border(
                    width = if (searchFocused) 1.5.dp else 1.dp,
                    color = borderColor,
                    shape = shape,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(modifier = Modifier.size(17.dp)) {
                val r = size.minDimension * 0.34f
                val cx = size.width * 0.42f
                val cy = size.height * 0.42f
                drawCircle(
                    color = iconTint,
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round),
                )
                val start = Offset(cx + r * 0.72f, cy + r * 0.72f)
                val end = Offset(size.width * 0.90f, size.height * 0.90f)
                drawLine(
                    color = iconTint,
                    start = start,
                    end = end,
                    strokeWidth = 2.0.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Search settings, toggles, colors…",
                        fontSize = 14.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { searchFocused = it.isFocused },
                )
            }

            AnimatedVisibility(
                visible = searchQuery.isNotEmpty(),
                enter = fadeIn() + scaleIn(initialScale = 0.75f),
                exit = fadeOut() + scaleOut(targetScale = 0.75f),
            ) {
                val closeTint = MiuixTheme.colorScheme.onSurfaceVariantSummary
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.14f))
                        .clickable {
                            onSearchQueryChange("")
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(9.dp)) {
                        drawLine(
                            color = closeTint,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height),
                            strokeWidth = 1.7.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawLine(
                            color = closeTint,
                            start = Offset(size.width, 0f),
                            end = Offset(0f, size.height),
                            strokeWidth = 1.7.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
    }
}

private fun expectedTabItemKeys(
    tab: Int,
    config: PanelConfig,
    hasRecoveryIssue: Boolean,
): List<String> {
    val prefix = if (hasRecoveryIssue && tab != TAB_STATUS) listOf("card_recovery") else emptyList()
    val tabKeys = when (tab) {
        TAB_GENERAL -> buildList {
            add("card_credits")
            add("card_updates")
            addAll(
                listOf(
                    "general_control", "general_security", "general_look", "general_backdrop", "general_weather",
                    "general_notifications", "general_behavior",
                ),
            )
            if (BuildConfig.DEBUG) add("general_debug")
        }
        TAB_SCREENS -> listOf("screens_active", "screens_switcher")
        TAB_GLASS -> if (!config.theme.isGlass) listOf("glass_inactive") else listOf(
            "glass_style", "glass_per_clock_info", "glass_per_cc",
            "glass_per_notifs", "glass_per_portal", "glass_per_other",
        )
        TAB_CLOCK -> listOf("clock_profiles", "clock_page", "clock_battery", "clock_battery_percent", "clock_date")
        TAB_MEDIA -> buildList {
            add("media_page")
            if (config.showMedia) add("media_colors")
        }
        TAB_PORTAL -> listOf("portal_settings")
        TAB_AOD -> buildList {
            add("aod_power")
            if (config.alwaysOn || config.flipToPeek) add("aod_items")
            add("aod_automation")
        }
        TAB_WIDGETS -> listOf(
            "widgets_rear_overview", "widgets_alarms", "widgets_order",
            "widget_1_fitness", "widget_2_weather", "widget_3_charging",
            "widget_4_clock_timer", "widget_5_system", "widget_6_note", "widget_7_timer",
        )
        TAB_STATUS -> listOf("status_overview", "status_checks", "status_tools")
        else -> emptyList()
    }
    return prefix + tabKeys
}

private fun LazyListScope.settingsSearchItems(
    query: String,
    onPickSuggestion: (String) -> Unit,
    onPickResult: (SettingsSearch.Result) -> Unit,
) {
    val response = SettingsSearch.searchDetailed(query)
    val results = response.results
    if (results.isEmpty()) {
        item(key = "search_empty") {
            MiuixSectionCard(title = "No matching setting") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Try naming the feature you want to turn on or adjust:",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("notifications", "enable glass", "aod", "widgets", "timeout", "unlock slider", "white text").forEach { chip ->
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f))
                                    .clickable { onPickSuggestion(chip) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = chip,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    item(key = "search_count") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Search results",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = "${results.size} ${if (results.size == 1) "match" else "matches"}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }

    results.forEach { result ->
        val e = result.entry
        item(key = "search_${e.id}") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPickResult(result) },
                cornerRadius = 18.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = e.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f))
                                .border(
                                    width = 0.8.dp,
                                    color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.65f),
                                    shape = CircleShape,
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = e.tabName,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    Text(
                        text = e.summary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

// ─── Top status cards (Credits & Updates on General; Shizuku Recovery everywhere) ─

private fun LazyListScope.creditsAndUpdateItems(activity: MainActivity) {
    val update = activity.uiUpdateState.value
    val release = update.release
    val hasUpdate = release?.let { UpdateCheck.newer(it.tag, UpdateCheck.version(activity)) } == true
    val installedVersion = UpdateCheck.version(activity)
    val releaseLabel = release?.tag?.let(UpdateCheck::displayTag)
    val statusTitle = when {
        update.checking -> "Checking for updates…"
        update.error != null -> "Couldn't check for updates"
        hasUpdate -> "Update available"
        release != null || update.checked -> "You're up to date"
        else -> "Updates"
    }
    val statusDetail = when {
        update.checking -> null
        update.error != null -> update.error
        hasUpdate -> "Version $releaseLabel available. You have $installedVersion."
        release != null -> "Latest is $releaseLabel. You have $installedVersion."
        update.checked -> "No newer version found."
        else -> "Check GitHub Releases for a newer version."
    }
    item(key = "card_credits") {
        val subtle = MiuixTheme.colorScheme.onSurfaceVariantSummary
        val linkColor = if (isSystemInDarkTheme()) Color(0xFF5CAEFF) else Color(0xFF196FE8)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Made with \u2661 by:",
                fontSize = 12.sp,
                color = subtle,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(miuixShape(8.dp))
                        .clickable {
                            runCatching {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/DanielZhely")))
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_github),
                        contentDescription = "GitHub",
                        tint = linkColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "DanielZhely",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = linkColor,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(miuixShape(8.dp))
                        .clickable {
                            runCatching {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/@xiaomi17promax_hype")))
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_tiktok),
                        contentDescription = "TikTok",
                        tint = linkColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "@xiaomi17promax_hype",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = linkColor,
                    )
                }
            }
        }
    }
    item(key = "card_updates") {
        MiuixSectionCard(title = "Updates") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = statusTitle,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (update.error != null) Color(Panel.Palette.CRIT)
                        else MiuixTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    statusDetail?.let { detail ->
                        Text(
                            text = detail,
                            fontSize = 14.sp,
                            color = if (update.error != null) Color(Panel.Palette.CRIT)
                            else MiuixTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (hasUpdate) {
                    val currentRelease = release!!
                    val changelog = UpdateCheck.plain(currentRelease.notes)
                    var showChangelog by remember(currentRelease.tag) { mutableStateOf(false) }
                    if (changelog.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(miuixShape(12.dp))
                                .clickable { showChangelog = true }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "Show full changelog",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "What's new in ${currentRelease.name}",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            val arrowColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            Canvas(modifier = Modifier.size(12.dp)) {
                                val chevron = Path().apply {
                                    moveTo(size.width * 0.3f, size.height * 0.15f)
                                    lineTo(size.width * 0.7f, size.height * 0.5f)
                                    lineTo(size.width * 0.3f, size.height * 0.85f)
                                }
                                drawPath(
                                    path = chevron,
                                    color = arrowColor,
                                    style = Stroke(
                                        width = 1.6.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                            }
                        }
                    }
                    if (showChangelog) {
                        MiuixDialogShell(
                            title = "TergoUI ${currentRelease.name}",
                            onDismiss = { showChangelog = false },
                            buttons = {
                                MiuixButton(
                                    text = "Open release",
                                    primary = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        showChangelog = false
                                        activity.openRelease(currentRelease)
                                    },
                                )
                                MiuixButton(
                                    text = "Close",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { showChangelog = false },
                                )
                            },
                            content = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Latest is ${UpdateCheck.displayTag(currentRelease.tag)}",
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = "You have ${UpdateCheck.version(activity)}",
                                        fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                Text(
                                    text = "WHAT'S NEW",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(miuixShape(16.dp))
                                        .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                                        .padding(16.dp),
                                ) {
                                    Text(
                                        text = changelog,
                                        fontSize = 14.sp,
                                        lineHeight = 21.sp,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                }
                            },
                        )
                    }
                    MiuixButton(
                        text = "View release",
                        primary = true,
                        onClick = { activity.openRelease(release!!) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                MiuixButton(
                    text = if (update.checking) "Checking…" else "Check for updates",
                    enabled = !update.checking,
                    onClick = { activity.checkForUpdates(force = true) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun LazyListScope.recoveryStatusItems(activity: MainActivity) {
    val status = activity.uiShizukuState.value
    if (!status.running || !status.granted || status.rearDisplayId < 0) {
        item(key = "card_recovery") {
            MiuixSectionCard(title = "Rear display status") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!status.running) {
                        Text(
                            text = "Shizuku server is not running. It does not survive a reboot, and " +
                                "restarting it is a manual step on this non-rooted device — the " +
                                "panel stays dark until you run this:",
                            fontSize = 14.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        MiuixCopyCommandRow(activity, MainActivity.SHIZUKU_START_COMMAND)
                    } else if (!status.granted) {
                        Text(
                            text = "Shizuku is running but this app hasn't been granted permission. " +
                                "Tap Setup below or run:",
                            fontSize = 14.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        MiuixCopyCommandRow(activity, MainActivity.SHIZUKU_GRANT_COMMAND)
                    }
                    if (status.rearDisplayId < 0) {
                        Text(
                            text = "Rear panel not found — this build only supports the Xiaomi 18 Pro / MAX & Xiaomi 17 Pro / MAX.",
                            fontSize = 14.sp,
                            color = Color(Panel.Palette.CRIT),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiuixCopyCommandRow(activity: MainActivity, command: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(miuixShape(16.dp))
            .background(MiuixTheme.colorScheme.surface)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = command,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
        MiuixButton(
            text = "Copy command",
            primary = true,
            onClick = {
                activity.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("adb command", command))
                Toast.makeText(activity, "Command copied", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ─── GENERAL TAB ──────────────────────────────────────────────────────────────

private fun LazyListScope.generalTabItems(
    activity: MainActivity,
    onOpenGlassTab: () -> Unit = {},
) {
    val config = activity.uiConfigState.value

    item(key = "general_control") {
        val label = activity.uiShowLabel.value
        MiuixButton(
            text = label,
            primary = label != "Hide",
            onClick = { activity.onShowHideClicked() },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    item(key = "general_security") {
        MiuixSectionCard(title = "Security") {
            MiuixArrowRow(
                title = "Rear face unlock",
                summary = when {
                    !activity.uiFaceEnrolled.value -> "Look at the rear camera to unlock"
                    !activity.uiFaceCameraAllowed.value -> "Paused · Allow camera access to resume"
                    else -> "On · Manage your saved face"
                },
                onClick = { activity.startActivity(android.content.Intent(activity, FaceSetupActivity::class.java)) },
            )
        }
    }

    item(key = "general_look") {
        MiuixSectionCard(title = "Appearance") {
            val themes = listOf(PanelTheme.GLASS, PanelTheme.MATERIAL_YOU)
            MiuixPillsRow(
                label = "Design",
                options = listOf("Glass", "Material"),
                selectedIndex = themes.indexOf(config.theme).coerceAtLeast(0),
                onSelect = { idx ->
                    activity.writeConfig { RearThemeLook.applyThemePreset(activity, it, themes[idx]) }
                },
            )
            AnimatedVisibility(
                visible = config.theme.isMaterialYou,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Color scheme",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = MaterialYouPalette.presetLabel(config.materialYouPreset),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(config.materialYouColors.primary),
                        )
                    }
                    MaterialYouPalette.PRESETS.chunked(4).forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowPresets.forEach { preset ->
                                val resolved = remember(preset.id, config.materialYouColors) {
                                    if (preset.id == MaterialYouPalette.DYNAMIC && config.materialYouPreset == preset.id) {
                                        config.materialYouColors
                                    } else {
                                        RearThemeLook.resolveMaterialYou(activity, preset.id)
                                    }
                                }
                                val active = config.materialYouPreset == preset.id
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(miuixShape(12.dp))
                                        .background(
                                            if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                                            else MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f),
                                        )
                                        .border(
                                            width = if (active) 1.5.dp else 1.dp,
                                            color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                                            shape = miuixShape(12.dp),
                                        )
                                        .clickable {
                                            activity.writeConfig {
                                                RearThemeLook.applyThemePreset(
                                                    activity,
                                                    it,
                                                    PanelTheme.MATERIAL_YOU,
                                                    preset.id,
                                                )
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(Color(resolved.wallpaperPrimary))
                                            .border(1.dp, Color(resolved.outline).copy(alpha = 0.55f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(Color(resolved.primary)),
                                        )
                                    }
                                    Text(
                                        text = preset.name,
                                        fontSize = 11.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    val customActive = config.materialYouPreset == MaterialYouPalette.CUSTOM
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(miuixShape(12.dp))
                            .background(
                                if (customActive) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                                else MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f),
                            )
                            .border(
                                width = if (customActive) 1.5.dp else 1.dp,
                                color = if (customActive) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                                shape = miuixShape(12.dp),
                            )
                            .clickable {
                                activity.openColorPicker(config.materialYouColors.wallpaperPrimary) { seed ->
                                    val custom = MaterialYouPalette.fromSeed(seed)
                                    activity.writeConfig {
                                        RearThemeLook.applyThemePreset(
                                            activity,
                                            it,
                                            PanelTheme.MATERIAL_YOU,
                                            MaterialYouPalette.CUSTOM,
                                            custom,
                                        )
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Custom color",
                            fontSize = 13.sp,
                            fontWeight = if (customActive) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (customActive) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                        )
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color(config.materialYouColors.wallpaperPrimary))
                                .border(1.dp, Color(config.materialYouColors.outline).copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(config.materialYouColors.primary)),
                            )
                        }
                    }
                }
                }
            }
            val fontLabel = config.font?.name ?: "Theme default"
            MiuixArrowRow(
                title = "Font",
                summary = fontLabel,
                onClick = { activity.openFontPickerPub() },
            )
            MiuixColorRow(
                title = "Font color",
                summary = "Shared color for rear clock and text labels",
                color = config.fontColor ?: config.extrasColor,
                isModified = config.fontColor != null,
                onReset = { activity.writeConfig { it.copy(fontColor = null) } },
                onClick = {
                    activity.openColorPicker(config.fontColor ?: config.extrasColor) { color ->
                        activity.writeConfig { it.copy(fontColor = color) }
                    }
                },
            )
        }
    }

    item(key = "general_backdrop") {
        val kinds = BackdropKind.entries
        val kind = config.effectiveBackdrop
        val disabledReason = clockMainScreenDisabledReason(config)
        MiuixSectionCard(
            title = "Background",
            disabledReason = disabledReason,
            onSwitchToClock = { activity.writeConfig { it.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK) } },
        ) {
            MiuixPillsRow(
                label = "Type",
                options = listOf("Color", "Image", "Video", "Shader"),
                selectedIndex = kind.ordinal,
                onSelect = { i ->
                    when (val picked = kinds[i]) {
                        BackdropKind.IMAGE ->
                            if (config.backdrop.imagePath == null) activity.pickBackdropPub()
                            else activity.writeConfig { it.copy(backdropKind = picked) }
                        BackdropKind.VIDEO ->
                            if (config.video.clipPath == null) activity.pickVideoPub()
                            else activity.writeConfig { it.copy(backdropKind = picked) }
                        else -> activity.writeConfig { it.copy(backdropKind = picked) }
                    }
                },
            )

            when (kind) {
                BackdropKind.COLOR -> {
                    MiuixColorRow("Color", config.background) {
                        activity.openColorPicker(config.background) { c ->
                            activity.writeConfig { it.copy(background = c) }
                        }
                    }
                }
                BackdropKind.IMAGE -> {
                    val path = config.backdrop.imagePath
                    if (path != null) {
                        MiuixArrowRow("Edit image") {
                            activity.cropBackdropPub(path, reuseTransform = true)
                        }
                    }
                    MiuixArrowRow(if (path != null) "Choose another" else "Choose image") {
                        activity.pickBackdropPub()
                    }
                }
                BackdropKind.VIDEO -> {
                    val set = config.video.clipPath != null
                    if (set) {
                        MiuixArrowRow("Edit video") {
                            val uri = config.video.originalUri
                            if (!uri.isNullOrBlank()) {
                                activity.editVideoPub(Uri.parse(uri))
                            } else {
                                Toast.makeText(activity, "The original video is gone — choose it again", Toast.LENGTH_SHORT).show()
                                activity.pickVideoPub()
                            }
                        }
                    }
                    MiuixArrowRow(if (set) "Choose another" else "Choose video") {
                        activity.pickVideoPub()
                    }
                    val modes = VideoPlayMode.entries
                    MiuixPillsRow(
                        label = "Playback",
                        options = listOf("Linear", "Yoyo", "Loop", "Ping-pong"),
                        selectedIndex = config.video.mode.ordinal,
                        onSelect = { i ->
                            activity.writeConfig { it.copy(video = it.video.copy(playback = modes[i])) }
                        },
                    )
                    if (config.video.mode != config.video.playable) {
                        Text(
                            text = "This clip has no reversed copy, so it plays as " +
                                "${if (config.video.playable == VideoPlayMode.LINEAR) "Linear" else "Loop"} for now. " +
                                "Edit video, then Use it, to make one.",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    val step = 100
                    val maxSteps = VideoConfig.MAX_EASE_MS / step
                    MiuixSliderRow(
                        label = "Ease in",
                        valueText = { v -> val ms = v.roundToInt() * step; if (ms == 0) "off" else "%.1f s".format(ms / 1000f) },
                        value = (config.video.easeInWallMs / step).toFloat(),
                        range = 0f..maxSteps.toFloat(),
                        isModified = config.video.easeInWallMs != VideoConfig().easeInWallMs,
                        onReset = { activity.writeConfig { it.copy(video = it.video.copy(easeInMs = VideoConfig().easeInMs)) } },
                        onChangeFinished = { v ->
                            val ms = v.roundToInt() * step
                            activity.writeConfig { it.copy(video = it.video.copy(easeInMs = ms)) }
                        },
                        onPreviewChange = { v ->
                            val ms = v.roundToInt() * step
                            activity.previewConfig(config.copy(video = config.video.copy(easeInMs = ms)))
                        },
                    )
                    MiuixSliderRow(
                        label = "Ease out",
                        valueText = { v -> val ms = v.roundToInt() * step; if (ms == 0) "off" else "%.1f s".format(ms / 1000f) },
                        value = (config.video.easeOutWallMs / step).toFloat(),
                        range = 0f..maxSteps.toFloat(),
                        isModified = config.video.easeOutWallMs != VideoConfig().easeOutWallMs,
                        onReset = { activity.writeConfig { it.copy(video = it.video.copy(easeOutMs = VideoConfig().easeOutMs)) } },
                        onChangeFinished = { v ->
                            val ms = v.roundToInt() * step
                            activity.writeConfig { it.copy(video = it.video.copy(easeOutMs = ms)) }
                        },
                        onPreviewChange = { v ->
                            val ms = v.roundToInt() * step
                            activity.previewConfig(config.copy(video = config.video.copy(easeOutMs = ms)))
                        },
                    )
                }
                BackdropKind.SHADER -> {
                    val shaders = listOf("silk", "bends", "metal", "stock")
                    MiuixPillsRow(
                        label = "Shader",
                        options = listOf("Silk", "Color bends", "Metal", "Liquid"),
                        selectedIndex = shaders.indexOf(config.shader).coerceAtLeast(0),
                        onSelect = { i ->
                            activity.writeConfig {
                                val selected = it.copy(shader = shaders[i])
                                if (it.theme.isMaterialYou) {
                                    RearThemeLook.applyThemePreset(activity, selected, PanelTheme.MATERIAL_YOU)
                                } else selected
                            }
                        },
                    )
                    when (config.shader) {
                        "stock" -> {
                            val s = config.stock
                            MiuixColorRow("Color", s.resolvedTint) {
                                activity.openColorPicker(s.resolvedTint) { c ->
                                    activity.writeConfig { it.copy(stock = it.stock.copy(preset = "tint", tint = c)) }
                                }
                            }
                        }
                        "metal" -> {
                            val m = config.metal
                            MiuixPillsRow(
                                label = "Finish",
                                options = listOf("Chrome", "Tinted"),
                                selectedIndex = if (m.preset == "tint") 1 else 0,
                                onSelect = { idx ->
                                    activity.writeConfig {
                                        it.copy(metal = it.metal.copy(preset = if (idx == 1) "tint" else "silver"))
                                    }
                                },
                            )
                            if (m.preset == "tint") {
                                val shownTint = m.tint or 0xFF000000.toInt()
                                MiuixColorRow("Color", shownTint) {
                                    activity.openColorPicker(shownTint) { c ->
                                        activity.writeConfig {
                                            it.copy(metal = it.metal.copy(tint = (c and 0xFFFFFF) or (it.metal.tint and 0xFF000000.toInt())))
                                        }
                                    }
                                }
                                val tintPct = ((m.tint ushr 24) and 0xFF) / 2.55f
                                val defTintAlpha = (MetalConfig().tint ushr 24) and 0xFF
                                MiuixSliderRow(
                                    label = "Tint",
                                    valueText = { "${it.roundToInt()}%" },
                                    value = tintPct,
                                    range = 0f..100f,
                                    isModified = ((m.tint ushr 24) and 0xFF) != defTintAlpha,
                                    onReset = {
                                        activity.writeConfig { c ->
                                            c.copy(metal = c.metal.copy(tint = (c.metal.tint and 0xFFFFFF) or (MetalConfig().tint and 0xFF000000.toInt())))
                                        }
                                    },
                                    onPreviewChange = { p ->
                                        val alpha = (p.roundToInt() * 2.55f).roundToInt() shl 24
                                        activity.previewConfig(config.copy(metal = m.copy(tint = (m.tint and 0xFFFFFF) or alpha)))
                                    },
                                    onChange = { p ->
                                        val alpha = (p.roundToInt() * 2.55f).roundToInt() shl 24
                                        activity.writeConfig { c ->
                                            c.copy(metal = c.metal.copy(tint = (c.metal.tint and 0xFFFFFF) or alpha))
                                        }
                                    },
                                )
                            }
                            MiuixSliderRow(
                                label = "Repetition",
                                valueText = { "×%.1f".format(it) },
                                value = m.repetition,
                                range = 1f..10f,
                                isModified = kotlin.math.abs(m.repetition - MetalConfig().repetition) > 0.01f,
                                onReset = { activity.writeConfig { it.copy(metal = it.metal.copy(repetition = MetalConfig().repetition)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(metal = m.copy(repetition = (v * 10f).roundToInt() / 10f))) },
                                onChange = { v -> activity.writeConfig { it.copy(metal = it.metal.copy(repetition = (v * 10f).roundToInt() / 10f)) } },
                            )
                            MiuixSliderRow(
                                label = "Angle",
                                valueText = { "${it.roundToInt()}°" },
                                value = m.angle.toFloat(),
                                range = 0f..360f,
                                isModified = m.angle != MetalConfig().angle,
                                onReset = { activity.writeConfig { it.copy(metal = it.metal.copy(angle = MetalConfig().angle)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(metal = m.copy(angle = v.roundToInt()))) },
                                onChange = { v -> activity.writeConfig { it.copy(metal = it.metal.copy(angle = v.roundToInt())) } },
                            )
                            MiuixSliderRow(
                                label = "Distortion",
                                valueText = { "${it.roundToInt()}%" },
                                value = m.distortion * 100f,
                                range = 0f..100f,
                                isModified = kotlin.math.abs(m.distortion - MetalConfig().distortion) > 0.005f,
                                onReset = { activity.writeConfig { it.copy(metal = it.metal.copy(distortion = MetalConfig().distortion)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(metal = m.copy(distortion = v.roundToInt() / 100f))) },
                                onChange = { v -> activity.writeConfig { it.copy(metal = it.metal.copy(distortion = v.roundToInt() / 100f)) } },
                            )
                        }
                        "bends" -> {
                            val b = config.bends
                            MiuixColorRow("Color", b.color) {
                                activity.openColorPicker(b.color) { c ->
                                    activity.writeConfig { it.copy(bends = it.bends.copy(color = c)) }
                                }
                            }
                            MiuixSwitchRow(
                                title = "Match clock, battery & date",
                                checked = b.matchClockBatteryDateColor,
                                onCheckedChange = { checked ->
                                    activity.writeConfig {
                                        it.copy(bends = it.bends.copy(matchClockBatteryDateColor = checked))
                                    }
                                },
                            )
                            MiuixSliderRow(
                                label = "Rotation",
                                valueText = { "${it.roundToInt()}°" },
                                value = b.rotation.toFloat(),
                                range = 0f..360f,
                                isModified = b.rotation != BendsConfig().rotation,
                                onReset = { activity.writeConfig { it.copy(bends = it.bends.copy(rotation = BendsConfig().rotation)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(bends = b.copy(rotation = v.roundToInt()))) },
                                onChange = { v -> activity.writeConfig { it.copy(bends = it.bends.copy(rotation = v.roundToInt())) } },
                            )
                            MiuixSliderRow(
                                label = "Scale",
                                valueText = { "×%.1f".format(it) },
                                value = b.scale,
                                range = 0.2f..5f,
                                isModified = kotlin.math.abs(b.scale - BendsConfig().scale) > 0.01f,
                                onReset = { activity.writeConfig { it.copy(bends = it.bends.copy(scale = BendsConfig().scale)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(bends = b.copy(scale = (v * 10f).roundToInt() / 10f))) },
                                onChange = { v -> activity.writeConfig { it.copy(bends = it.bends.copy(scale = (v * 10f).roundToInt() / 10f)) } },
                            )
                            MiuixSliderRow(
                                label = "Frequency",
                                valueText = { "×%.1f".format(it) },
                                value = b.frequency,
                                range = 0.1f..5f,
                                isModified = kotlin.math.abs(b.frequency - BendsConfig().frequency) > 0.01f,
                                onReset = { activity.writeConfig { it.copy(bends = it.bends.copy(frequency = BendsConfig().frequency)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(bends = b.copy(frequency = (v * 10f).roundToInt() / 10f))) },
                                onChange = { v -> activity.writeConfig { it.copy(bends = it.bends.copy(frequency = (v * 10f).roundToInt() / 10f)) } },
                            )
                            MiuixSliderRow(
                                label = "Band width",
                                valueText = { "%.1f".format(it) },
                                value = b.bandWidth,
                                range = 1f..20f,
                                isModified = kotlin.math.abs(b.bandWidth - BendsConfig().bandWidth) > 0.01f,
                                onReset = { activity.writeConfig { it.copy(bends = it.bends.copy(bandWidth = BendsConfig().bandWidth)) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(bends = b.copy(bandWidth = (v * 10f).roundToInt() / 10f))) },
                                onChange = { v -> activity.writeConfig { it.copy(bends = it.bends.copy(bandWidth = (v * 10f).roundToInt() / 10f)) } },
                            )
                        }
                        else -> {
                            MiuixColorRow("Color", config.shaderColor) {
                                activity.openColorPicker(config.shaderColor) { c ->
                                    activity.writeConfig { it.copy(shaderColor = c) }
                                }
                            }
                            MiuixColorRow("Second color", config.shaderColor2) {
                                activity.openColorPicker(config.shaderColor2) { c ->
                                    activity.writeConfig { it.copy(shaderColor2 = c) }
                                }
                            }
                            val own = Silk.SCALE
                            MiuixSliderRow(
                                label = "Repetition",
                                valueText = { "×%.2f".format(it / own) },
                                value = config.shaderScale.coerceIn(0.65f, 2f),
                                range = 0.65f..2f,
                                isModified = kotlin.math.abs(config.shaderScale - PanelConfig().shaderScale) > 0.01f,
                                onReset = { activity.writeConfig { it.copy(shaderScale = PanelConfig().shaderScale) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(shaderScale = (v * 20f).roundToInt() / 20f)) },
                                onChange = { v -> activity.writeConfig { it.copy(shaderScale = (v * 20f).roundToInt() / 20f) } },
                            )
                            MiuixSliderRow(
                                label = "Rotation",
                                valueText = { "${it.roundToInt()}°" },
                                value = config.shaderRotation.toFloat(),
                                range = 0f..360f,
                                isModified = config.shaderRotation != PanelConfig().shaderRotation,
                                onReset = { activity.writeConfig { it.copy(shaderRotation = PanelConfig().shaderRotation) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(shaderRotation = v.roundToInt())) },
                                onChange = { v -> activity.writeConfig { it.copy(shaderRotation = v.roundToInt()) } },
                            )
                        }
                    }
                }
            }

            if (kind != BackdropKind.COLOR) {
                MiuixSwitchRow(
                    title = "Tilt parallax",
                    checked = config.parallaxTilt,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(parallaxTilt = on) } },
                )
                if (config.parallaxTilt && kind == BackdropKind.VIDEO && config.video.margin <= 0f) {
                    Text(
                        text = "This clip was cut without a margin, so parallax enlarges it slightly. Edit video, then Use it, to keep it sharp.",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            val weatherIndex = when (config.weather) {
                Weather.RAIN -> 1
                Weather.STORM -> 2
                Weather.SNOW -> 3
                else -> 0
            }
            MiuixPillsRow(
                label = "Background effects",
                options = listOf("None", "Rain", "Storm", "Snow"),
                selectedIndex = weatherIndex,
                onSelect = { i ->
                    if (i == 2) com.newrearui.launcher.rear.Lightning.demoIn(500L)
                    activity.writeConfig {
                        it.copy(
                            weather = when (i) {
                                1 -> Weather.RAIN
                                2 -> Weather.STORM
                                3 -> Weather.SNOW
                                else -> Weather.OFF
                            },
                        )
                    }
                },
            )
        }
    }

    item(key = "general_weather") {
        val geocoding = activity.uiGeocodingPlace.value
        MiuixSectionCard(title = "Weather") {
            MiuixSwitchRow(
                title = "Use the phone's location",
                summary = "Fetch local weather automatically",
                checked = config.weatherUseDevice,
                onCheckedChange = { on -> activity.onLocationToggle(on) },
            )

            AnimatedVisibility(
                visible = !config.weatherUseDevice,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                var placeText by remember { mutableStateOf(config.weatherPlace) }
                var placeFocused by remember { mutableStateOf(false) }
                var pendingPlace by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(config.weatherPlace, placeFocused, geocoding, pendingPlace) {
                    if (!placeFocused && pendingPlace == null && config.weatherPlace != placeText && !geocoding) {
                        placeText = config.weatherPlace
                    }
                }
                LaunchedEffect(pendingPlace) {
                    val text = pendingPlace ?: return@LaunchedEffect
                    delay(300)
                    pendingPlace = null
                    activity.onPlaceTyped(text.trim())
                }
                DisposableEffect(Unit) {
                    onDispose {
                        val text = pendingPlace
                        pendingPlace = null
                        if (text != null) activity.onPlaceTyped(text.trim())
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextField(
                        value = placeText,
                        onValueChange = { typed ->
                            val capped = typed.take(40)
                            placeText = capped
                            pendingPlace = capped
                        },
                        label = "Place",
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                val wasFocused = placeFocused
                                placeFocused = state.isFocused
                                if (wasFocused && !state.isFocused) {
                                    val text = pendingPlace
                                    if (text != null) {
                                        pendingPlace = null
                                        activity.onPlaceTyped(text.trim())
                                    }
                                }
                            },
                    )
                    val statusPrefix = when {
                        geocoding -> "Finding place… · "
                        config.weatherPlaceLabel.isNotEmpty() -> "Weather for ${config.weatherPlaceLabel} · "
                        config.weatherPlace.isNotBlank() -> "Not found · "
                        else -> ""
                    }
                    Text(
                        text = statusPrefix + "Open-Meteo lookup (place name is sent there to search)",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            val units = listOf(TemperatureUnit.CELSIUS, TemperatureUnit.FAHRENHEIT)
            MiuixPillsRow(
                label = "Temperature",
                options = listOf("°C", "°F"),
                selectedIndex = if (config.temperatureUnit == TemperatureUnit.FAHRENHEIT) 1 else 0,
                onSelect = { i -> activity.writeConfig { it.copy(temperatureUnit = units[i]) } },
            )
        }
    }

    item(key = "general_notifications") {
        val hasAccess = activity.uiHasNotificationAccess.value
        MiuixSectionCard(title = "Notifications") {
            if (!hasAccess) {
                MiuixArrowRow("Allow notification access") {
                    activity.discloseNotificationAccessPub()
                }
            }
            MiuixColorRow(
                title = "Title color",
                summary = if (config.notificationColor != null) "Custom headline color (tap to edit or reset)" else "Default white headline",
                color = config.notificationTint,
                isModified = config.notificationColor != null,
                onReset = { activity.writeConfig { it.copy(notificationColor = null) } },
                onClick = {
                    activity.openColorPicker(config.notificationTint) { c ->
                        activity.writeConfig { it.copy(notificationColor = c) }
                    }
                },
            )
            val bodyColor = config.notificationBodyTint
                ?: RearThemeLook.noticeBodyInk(config.theme, config.materialYouColors, config.notificationTint)
            MiuixColorRow(
                title = "Message text color",
                summary = if (config.notificationBodyColor != null) "Custom message body color (tap to edit or reset)" else "Default white message text",
                color = bodyColor,
                isModified = config.notificationBodyColor != null,
                onReset = { activity.writeConfig { it.copy(notificationBodyColor = null) } },
                onClick = {
                    activity.openColorPicker(bodyColor) { c ->
                        activity.writeConfig { it.copy(notificationBodyColor = c) }
                    }
                },
            )
            MiuixSwitchRow(
                title = "Include message text",
                checked = config.showNotificationText,
                onCheckedChange = { on -> activity.writeConfig { it.copy(showNotificationText = on) } },
            )
            MiuixSwitchRow(
                title = "Show details when locked",
                summary = "Show notification title and text while the rear screen is locked",
                checked = config.lockedNoticeText,
                onCheckedChange = { on -> activity.writeConfig { it.copy(lockedNoticeText = on) } },
            )
            MiuixArrowRow(
                title = "Muted apps",
                summary = if (config.mutedNotificationPackages.isEmpty()) {
                    "None muted"
                } else {
                    "${config.mutedNotificationPackages.size} muted from the rear display"
                },
                onClick = {
                    activity.activeDialog.value = ActiveDialog.AppFilterPicker(
                        title = "Mute notifications from apps",
                        initial = config.mutedNotificationPackages,
                        onSave = { pkgs -> activity.writeConfig { it.copy(mutedNotificationPackages = pkgs) } },
                    )
                },
            )
            MiuixArrowRow(
                title = "Hide text for apps",
                summary = if (config.privateNotificationPackages.isEmpty()) {
                    "Follows Include message text setting"
                } else {
                    "${config.privateNotificationPackages.size} showing title only"
                },
                onClick = {
                    activity.activeDialog.value = ActiveDialog.AppFilterPicker(
                        title = "Hide message text for apps",
                        initial = config.privateNotificationPackages,
                        onSave = { pkgs -> activity.writeConfig { it.copy(privateNotificationPackages = pkgs) } },
                    )
                },
            )
            MiuixSwitchRow(
                title = "Pop-up banners",
                summary = "Show a banner on the back as notifications arrive",
                checked = config.noticesOverApps,
                onCheckedChange = { on -> activity.writeConfig { it.copy(noticesOverApps = on) } },
            )
            AnimatedVisibility(
                visible = config.noticesOverApps,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val lo = BannerTime.MIN_SECONDS
                val hi = BannerTime.MAX_SECONDS
                MiuixSliderRow(
                    label = "Banner duration",
                    valueText = { "${it.roundToInt()} s" },
                    value = config.noticeBannerSeconds.coerceIn(lo, hi).toFloat(),
                    range = lo.toFloat()..hi.toFloat(),
                    isModified = config.noticeBannerSeconds != PanelConfig().noticeBannerSeconds,
                    onReset = { activity.writeConfig { it.copy(noticeBannerSeconds = PanelConfig().noticeBannerSeconds) } },
                    onChangeFinished = { v ->
                        activity.writeConfig { it.copy(noticeBannerSeconds = v.roundToInt().coerceIn(lo, hi)) }
                    },
                    onPreviewChange = { v ->
                        activity.previewConfig(config.copy(noticeBannerSeconds = v.roundToInt().coerceIn(lo, hi)))
                    },
                )
            }
            MiuixSwitchRow(
                title = "Sync with front notifications",
                summary = "Dismissing on one screen clears the other",
                checked = config.matchFrontNotifications,
                onCheckedChange = { on ->
                    activity.writeConfig { it.copy(matchFrontNotifications = on) }
                    if (on) {
                        activity.sendBroadcast(
                            Intent(RearActivity.ACTION_NOTIFICATIONS_SYNC).setPackage(activity.packageName),
                        )
                    }
                },
            )
        }
    }

    item(key = "general_behavior") {
        MiuixSectionCard(title = "Gestures & Control Center") {
            MiuixArrowRow(
                title = "Primary quick tile",
                summary = when (config.primaryQuickTile) {
                    PanelConfig.QUICK_TILE_TORCH -> "Flashlight (torch)"
                    PanelConfig.QUICK_TILE_DND -> "Do Not Disturb"
                    else -> "Silent ringer"
                },
                onClick = {
                    val modes = listOf(PanelConfig.QUICK_TILE_SILENT, PanelConfig.QUICK_TILE_DND, PanelConfig.QUICK_TILE_TORCH)
                    val labels = listOf("Silent ringer", "Do Not Disturb", "Flashlight (torch)")
                    val selected = modes.indexOf(config.primaryQuickTile).coerceAtLeast(0)
                    activity.activeDialog.value = ActiveDialog.ChoicePicker(
                        title = "Primary Quick Settings tile",
                        options = labels,
                        selected = selected,
                        onSelect = { idx ->
                            val chosen = modes.getOrElse(idx) { PanelConfig.QUICK_TILE_SILENT }
                            activity.writeConfig { it.copy(primaryQuickTile = chosen) }
                            activity.flashPreviewControlCenter()
                        },
                    )
                },
            )
            MiuixSwitchRow(
                title = "Swap top pull sides",
                summary = if (config.swapTopPulls)
                    "Top-left: Control Center · Top-right: Notifications"
                else
                    "Top-left: Notifications · Top-right: Control Center",
                checked = config.swapTopPulls,
                onCheckedChange = { on -> activity.writeConfig { it.copy(swapTopPulls = on) } },
            )
            MiuixSwitchRow(
                title = "Rear Moments",
                summary = "Swipe up with three fingers on the front screen to crop and send a moment to the back (swipe from right on clock when added)",
                checked = config.frontSwipe,
                onCheckedChange = { on ->
                    activity.writeConfig { it.copy(frontSwipe = on) }
                    activity.graphPub.bridge.setFrontSwipe(on)
                },
            )
        }
    }

    if (BuildConfig.DEBUG) {
        item(key = "general_debug") {
            MiuixDebugCard(activity)
        }
    }
}

@Composable
private fun MiuixDebugCard(activity: MainActivity) {
    MiuixSectionCard(title = "Developer") {
        MiuixArrowRow("Send fake notifications") {
            activity.sendFakeNotificationsPub()
        }
    }
}

// ─── MAIN SCREENS TAB ─────────────────────────────────────────────────────────

@Composable
internal fun MiuixFitnessColorPresetsRow(
    activePreset: Int,
    onSelectPreset: (Int) -> Unit,
) {
    val presets = remember {
        listOf(
            "Amber" to Color(0xFF6B280A),
            "Green" to Color(0xFF2E6B27),
            "Purple" to Color(0xFF7D40D9),
            "Blue" to Color(0xFF1F57C4),
        )
    }
    val safeIndex = activePreset.coerceIn(0, presets.lastIndex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Mi Fitness color",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = presets[safeIndex].first,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.primary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            presets.forEachIndexed { idx, (name, col) ->
                val selected = safeIndex == idx
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(miuixShape(12.dp))
                        .background(
                            if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                            else MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f),
                        )
                        .border(
                            width = if (selected) 1.5.dp else 0.8.dp,
                            color = if (selected) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.5f),
                            shape = miuixShape(12.dp),
                        )
                        .clickable { onSelectPreset(idx) }
                        .padding(vertical = 8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(col)
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    )
                    Text(
                        text = name,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

private fun LazyListScope.screensTabItems(
    activity: MainActivity,
    onOpenClockTab: () -> Unit,
    onOpenWeatherSettings: () -> Unit,
) {
    val config = activity.uiConfigState.value
    val allScreens = listOf(
        Triple(PanelConfig.MAIN_SCREEN_CLOCK, "Clock", "Main clock face, glass & wallpaper"),
        Triple(PanelConfig.MAIN_SCREEN_MI_FITNESS, "Mi Fitness", "Step count, activity dot-matrix & live clock"),
        Triple(PanelConfig.MAIN_SCREEN_WEATHER, "Weather", "Dynamic sky & 4-hour forecast"),
    )

    item(key = "screens_active") {
        val dark = isSystemInDarkTheme()
        val accentBlue = Color(0xFF3482FF)
        val idleBubbleBg = if (dark) Color(0xFF121215) else Color(0xFFF0F2F7)
        val activeBubbleBg = if (dark) Color(0xFF121215) else Color(0xFFE7F0FF)
        val bubbleShape = remember { RoundedCornerShape(16.dp) }
        MiuixSectionCard(title = "Active Main Screen") {
            Text(
                text = "Hold on the clock screen for 0.4s, then swipe left or right to switch screens.",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((id, title, subtitle) in allScreens) {
                    val active = config.activeMainScreen == id
                    val rowBg by animateColorAsState(
                        targetValue = if (active) activeBubbleBg else idleBubbleBg,
                        animationSpec = tween(durationMillis = 180),
                        label = "activeScreenBg_$id",
                    )
                    val borderCol by animateColorAsState(
                        targetValue = if (active) accentBlue.copy(alpha = 0.65f)
                        else if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
                        animationSpec = tween(durationMillis = 180),
                        label = "activeScreenBorder_$id",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(bubbleShape)
                            .background(rowBg)
                            .border(1.dp, borderCol, bubbleShape)
                            .clickable {
                                activity.writeConfig { cur ->
                                    val enabled = if (id in cur.enabledMainScreens) cur.enabledMainScreens
                                    else cur.enabledMainScreens + id
                                    cur.copy(activeMainScreen = id, enabledMainScreens = enabled)
                                }
                                if (id == PanelConfig.MAIN_SCREEN_MI_FITNESS && !activity.uiHasActivityPermission.value) {
                                    activity.requestActivityRecognition()
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = title,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = subtitle,
                                fontSize = 12.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (active) accentBlue
                                    else if (dark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.07f),
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (active) "Active" else "Use",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }

    item(key = "screens_switcher") {
        MiuixSectionCard(title = "Selected Screen Behaviour") {
            AnimatedVisibility(
                visible = config.activeMainScreen == PanelConfig.MAIN_SCREEN_CLOCK,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixArrowRow(
                    title = "Clock settings",
                    summary = "Your settings for the clock are here",
                    onClick = onOpenClockTab,
                )
            }
            AnimatedVisibility(
                visible = config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    MiuixFitnessColorPresetsRow(
                        activePreset = config.fitnessColorPreset,
                        onSelectPreset = { idx ->
                            activity.writeConfig { cur ->
                                cur.copy(
                                    fitnessColorPreset = idx,
                                    widgets = cur.widgets.copy(fitness = cur.widgets.fitness.copy(colorPreset = idx)),
                                )
                            }
                        },
                    )
                    MiuixArrowRow(
                        title = "Mi Fitness font",
                        summary = config.fitnessMainScreenFont?.name
                            ?: "Match panel font (${config.font?.name ?: "Theme default"})",
                        onClick = { activity.openMiFitnessFontPickerPub() },
                    )
                    val hasStepPerm = activity.uiHasActivityPermission.value
                    BasicComponent(
                        title = "Mi Fitness step source",
                        summary = if (hasStepPerm) {
                            "${config.fitnessSteps} steps recorded today by phone sensor"
                        } else {
                            "Grant physical activity permission to count live phone steps"
                        },
                        onClick = { activity.requestActivityRecognition() },
                        endActions = {
                            Text(
                                text = if (hasStepPerm) "Sync" else "Grant",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        },
                    )
                    MiuixSliderRow(
                        label = "Mi Fitness daily step goal",
                        valueText = { "${it.roundToInt()} steps" },
                        value = config.fitnessStepsGoal.toFloat(),
                        range = 2000f..20000f,
                        onChangeFinished = { v -> activity.writeConfig { it.copy(fitnessStepsGoal = v.roundToInt()) } },
                        onPreviewChange = { v -> activity.previewConfig(activity.previewConfigForUi().copy(fitnessStepsGoal = v.roundToInt())) },
                    )
                }
            }
            AnimatedVisibility(
                visible = config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    val tempUnits = listOf(com.newrearui.launcher.data.TemperatureUnit.CELSIUS, com.newrearui.launcher.data.TemperatureUnit.FAHRENHEIT)
                    MiuixPillsRow(
                        label = "Temperature unit",
                        options = listOf("°C", "°F"),
                        selectedIndex = tempUnits.indexOf(config.temperatureUnit).coerceAtLeast(0),
                        onSelect = { idx -> activity.writeConfig { it.copy(temperatureUnit = tempUnits[idx]) } },
                    )
                    MiuixSwitchRow(
                        title = "Auto-detect phone location",
                        summary = "Use the phone’s location first, then the saved city if unavailable",
                        checked = config.weatherUseDevice,
                        onCheckedChange = activity::onLocationToggle,
                    )
                    MiuixArrowRow(
                        title = "Weather location & options",
                        summary = when {
                            config.weatherUseDevice -> "Using phone location"
                            config.weatherPlaceLabel.isNotEmpty() -> config.weatherPlaceLabel
                            else -> "Configure city in General → Weather"
                        },
                        onClick = onOpenWeatherSettings,
                    )
                }
            }
        }
    }
}

// ─── GLASS TAB ────────────────────────────────────────────────────────────────

private fun LazyListScope.glassTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value

    if (!config.theme.isGlass) {
        item(key = "glass_inactive") {
            MiuixSectionCard(title = "Glass design is off") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Switch Design to Glass to enable refracting liquid glass across the rear display.",
                        fontSize = 14.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    MiuixButton(
                        text = "Switch to Glass",
                        primary = true,
                        onClick = {
                            activity.writeConfig { RearThemeLook.applyThemePreset(activity, it, PanelTheme.GLASS) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        return
    }

    val style = config.glassStyle ?: GlassStyle.DEFAULT

    item(key = "glass_style") {
        val presets = remember {
            listOf(
                Triple("Clear", GlassStyle.DEFAULT, PanelConfig.CLOCK_GLASS_TINT),
                Triple("Frost", GlassStyle(blur = 28f, refraction = 0.8f, dispersion = 0.4f, intensity = 0.60f, opaqueness = GlassStyle.DEFAULT_OPAQUENESS), 0.40f),
                Triple("Prism", GlassStyle(blur = 4f, refraction = 2.2f, dispersion = 2.2f, intensity = 0.30f, opaqueness = GlassStyle.DEFAULT_OPAQUENESS), 0.20f),
                Triple("Smoked", GlassStyle(blur = 18f, refraction = 1.1f, dispersion = 0.6f, intensity = 0.82f, color = 0xFF141824.toInt(), opaqueness = GlassStyle.DEFAULT_OPAQUENESS, opaqueColor = 0xFF0A0C12.toInt()), 0.55f),
                Triple("Bubble", GlassStyle(blur = 0f, refraction = 2.6f, dispersion = 1.6f, intensity = 0f, color = 0xFFFFFFFF.toInt(), opaqueness = 0.10f, opaqueColor = 0xFFFFFFFF.toInt()), 0f),
            )
        }
        val activePreset = presets.indexOfFirst { (_, p, presetTint) ->
            kotlin.math.abs(style.blur - p.blur) < 0.5f &&
                kotlin.math.abs(style.refraction - p.refraction) < 0.05f &&
                kotlin.math.abs(style.dispersion - p.dispersion) < 0.05f &&
                kotlin.math.abs(config.clockGlassTint - presetTint) < 0.02f &&
                style.color == p.color &&
                kotlin.math.abs(style.opaqueness - p.opaqueness) < 0.01f &&
                style.opaqueColor == p.opaqueColor &&
                kotlin.math.abs(style.outline - p.outline) < 0.05f &&
                style.outlineColor == p.outlineColor &&
                kotlin.math.abs(style.intensity - p.intensity) < 0.02f &&
                style.reactivity == p.reactivity
        }
        MiuixSectionCard(title = "Glass material") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Preset",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    if (activePreset < 0) {
                        Text(
                            text = "Custom",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    presets.forEachIndexed { idx, (name, picked, presetTint) ->
                        val active = idx == activePreset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(miuixShape(10.dp))
                                .background(
                                    if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    else MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f),
                                )
                                .border(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                                    shape = miuixShape(10.dp),
                                )
                                .clickable {
                                    activity.writeConfig {
                                        it.copy(
                                            glassStyle = picked,
                                            clockGlassTint = presetTint,
                                            glassSeeThrough = if (name == "Bubble") true else it.glassSeeThrough,
                                            glassWallpaperAuto = false,
                                            glassWallpaperOpaqueColor = null,
                                        )
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = name,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            MiuixSliderRow(
                label = "Glass tint",
                valueText = { "${it.roundToInt()}%" },
                value = (config.clockGlassTint * 100f).coerceIn(0f, 100f),
                range = 0f..100f,
                isModified = kotlin.math.abs(config.clockGlassTint - PanelConfig.CLOCK_GLASS_TINT) > 0.005f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(
                            clockGlassTint = PanelConfig.CLOCK_GLASS_TINT,
                            glassStyle = cur.copy(intensity = GlassStyle.DEFAULT_INTENSITY),
                        )
                    }
                },
                onPreviewChange = { p ->
                    val t = (p.roundToInt() / 100f).coerceIn(0f, 1f)
                    activity.previewConfig(
                        config.copy(
                            clockGlassTint = t,
                            glassStyle = style.copy(intensity = (t * 1.5f).coerceIn(0f, 2f)),
                        ),
                    )
                },
                onChangeFinished = { p ->
                    val t = (p.roundToInt() / 100f).coerceIn(0f, 1f)
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(
                            clockGlassTint = t,
                            glassStyle = cur.copy(intensity = (t * 1.5f).coerceIn(0f, 2f)),
                        )
                    }
                },
            )
            MiuixSliderRow(
                label = "Blur",
                valueText = { "${it.roundToInt()} px" },
                value = style.blur.coerceIn(0f, 64f),
                range = 0f..64f,
                isModified = kotlin.math.abs(style.blur - GlassStyle.DEFAULT.blur) > 0.25f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(blur = GlassStyle.DEFAULT.blur))
                    }
                },
                onPreviewChange = { b ->
                    activity.previewConfig(config.copy(glassStyle = style.copy(blur = b.roundToInt().toFloat().coerceIn(0f, 64f))))
                },
                onChangeFinished = { b ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(blur = b.roundToInt().toFloat().coerceIn(0f, 64f)))
                    }
                },
            )
            MiuixSliderRow(
                label = "Curve",
                valueText = { "${it.roundToInt()}%" },
                value = (style.refraction * 100f).coerceIn(0f, 400f),
                range = 0f..400f,
                isModified = kotlin.math.abs(style.refraction - GlassStyle.DEFAULT.refraction) > 0.02f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(refraction = GlassStyle.DEFAULT.refraction))
                    }
                },
                onPreviewChange = { p ->
                    activity.previewConfig(config.copy(glassStyle = style.copy(refraction = (p.roundToInt() / 100f).coerceIn(0f, 4f))))
                },
                onChangeFinished = { p ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(refraction = (p.roundToInt() / 100f).coerceIn(0f, 4f)))
                    }
                },
            )
            MiuixSliderRow(
                label = "Prism",
                valueText = { "${it.roundToInt()}%" },
                value = (style.dispersion * 100f).coerceIn(0f, 250f),
                range = 0f..250f,
                isModified = kotlin.math.abs(style.dispersion - GlassStyle.DEFAULT.dispersion) > 0.02f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(dispersion = GlassStyle.DEFAULT.dispersion))
                    }
                },
                onPreviewChange = { p ->
                    activity.previewConfig(config.copy(glassStyle = style.copy(dispersion = (p.roundToInt() / 100f).coerceIn(0f, 2.5f))))
                },
                onChangeFinished = { p ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(dispersion = (p.roundToInt() / 100f).coerceIn(0f, 2.5f)))
                    }
                },
            )
            MiuixColorRow("Tint color", style.color) {
                activity.openColorPicker(style.color) { c ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(color = c or (0xFF shl 24)))
                    }
                }
            }
            MiuixSliderRow(
                label = "Opaqueness",
                valueText = { "${it.roundToInt()}%" },
                value = (style.opaqueness * 100f).coerceIn(0f, 100f),
                range = 0f..100f,
                isModified = kotlin.math.abs(style.opaqueness - GlassStyle.DEFAULT.opaqueness) > 0.005f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(opaqueness = GlassStyle.DEFAULT.opaqueness))
                    }
                },
                onPreviewChange = { p ->
                    activity.previewConfig(config.copy(glassStyle = style.copy(opaqueness = (p / 100f).coerceIn(0f, 1f))))
                },
                onChangeFinished = { p ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(opaqueness = (p / 100f).coerceIn(0f, 1f)))
                    }
                },
            )
            MiuixColorRow("Opaque color", style.opaqueColor) {
                activity.openColorPicker(style.opaqueColor) { c ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(
                            glassWallpaperAuto = false,
                            glassWallpaperOpaqueColor = null,
                            glassStyle = cur.copy(opaqueColor = c or (0xFF shl 24)),
                        )
                    }
                }
            }
            MiuixSliderRow(
                label = "Edge highlight",
                valueText = { "${it.roundToInt()}%" },
                value = (style.outline * 100f).coerceIn(0f, 200f),
                range = 0f..200f,
                isModified = kotlin.math.abs(style.outline - GlassStyle.DEFAULT.outline) > 0.02f,
                onReset = {
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(outline = GlassStyle.DEFAULT.outline))
                    }
                },
                onPreviewChange = { p ->
                    activity.previewConfig(config.copy(glassStyle = style.copy(outline = (p.roundToInt() / 100f).coerceIn(0f, 2f))))
                },
                onChangeFinished = { p ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(outline = (p.roundToInt() / 100f).coerceIn(0f, 2f)))
                    }
                },
            )
            MiuixColorRow("Edge highlight color", style.outlineColor) {
                activity.openColorPicker(style.outlineColor) { c ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(outlineColor = c or (0xFF shl 24)))
                    }
                }
            }
            MiuixPillsRow(
                label = "Backdrop reactivity",
                options = listOf("Off", "Whole panel", "Per element"),
                selectedIndex = GlassReactivity.entries.indexOf(style.reactivity).coerceAtLeast(0),
                onSelect = { idx ->
                    activity.writeConfig {
                        val cur = it.glassStyle ?: GlassStyle.DEFAULT
                        it.copy(glassStyle = cur.copy(reactivity = GlassReactivity.entries[idx]))
                    }
                },
            )
            MiuixSwitchRow(
                title = "See-through over blur",
                summary = if (config.glassSeeThrough) {
                    "Glass sees sharp through blurred Control Center & shade backgrounds"
                } else {
                    "Glass refracts softly blurred background (less blur than shade)"
                },
                checked = config.glassSeeThrough,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassSeeThrough = on) } },
            )
        }
    }

    item(key = "glass_per_clock_info") {
        val keys = remember { listOf(GlassElementKey.CLOCK, GlassElementKey.DATE, GlassElementKey.BATTERY, GlassElementKey.WEATHER_LINE) }
        val disabledReason = clockMainScreenDisabledReason(config)
        MiuixSectionCard(
            title = "Per-element · Clock & info",
            disabledReason = disabledReason,
            onSwitchToClock = { activity.writeConfig { it.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK) } },
        ) {
            GlassElementOverrideRow(activity, config, GlassElementKey.CLOCK, "Clock", config.glassOnClock, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.DATE, "Date", config.glassOnDateBattery, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.BATTERY, "Battery", config.glassOnDateBattery, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.WEATHER_LINE, "Weather line", config.glassOnDateBattery, keys)
        }
    }

    item(key = "glass_per_cc") {
        val keys = remember {
            listOf(
                GlassElementKey.QS_BRIGHTNESS, GlassElementKey.QS_AUTO, GlassElementKey.QS_TILE_0,
                GlassElementKey.QS_TILE_1, GlassElementKey.QS_TILE_2, GlassElementKey.QS_TILE_3,
                GlassElementKey.QS_SHOT, GlassElementKey.QS_RECORD,
            )
        }
        MiuixSectionCard(title = "Per-element · Control Center") {
            MiuixSwitchRow(
                title = "HyperOS control center",
                summary = if (config.glassHyperOsControlCenter) {
                    "Classic HyperOS tiles and colored icons instead of glass"
                } else {
                    "Glass tiles; enabled buttons stay HyperOS style"
                },
                checked = config.glassHyperOsControlCenter,
                onCheckedChange = { on ->
                    activity.setGlassPreviewTarget(GlassElementKey.QS_BRIGHTNESS)
                    activity.writeConfig { it.copy(glassHyperOsControlCenter = on) }
                },
            )
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_BRIGHTNESS, "Brightness slider", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_AUTO, "Auto-brightness button", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_TILE_0, "Primary tile (Silent / DND / Torch)", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_TILE_1, "Bluetooth tile", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_TILE_2, "Mobile data tile", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_TILE_3, "Wi-Fi tile", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_SHOT, "Screenshot tile", config.glassOnControlCenter, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.QS_RECORD, "Screen record tile", config.glassOnControlCenter, keys)
        }
    }

    item(key = "glass_per_notifs") {
        val keys = remember {
            listOf(
                GlassElementKey.NOTIF_1, GlassElementKey.NOTIF_2, GlassElementKey.NOTIF_3,
                GlassElementKey.NOTIF_4, GlassElementKey.NOTIF_CLEAR, GlassElementKey.NOTIF_BANNER,
            )
        }
        MiuixSectionCard(title = "Per-element · Notifications") {
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_1, "Notification #1", config.glassOnNotifications, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_2, "Notification #2", config.glassOnNotifications, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_3, "Notification #3", config.glassOnNotifications, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_4, "Notification #4", config.glassOnNotifications, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_CLEAR, "Clear all button", config.glassOnNotifications, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.NOTIF_BANNER, "Pop-up banner", config.glassOnNotifications, keys)
        }
    }

    item(key = "glass_per_portal") {
        val keys = remember {
            listOf(
                GlassElementKey.PORTAL_PANEL, GlassElementKey.PORTAL_FRONT,
                GlassElementKey.PORTAL_CLOSE, GlassElementKey.PORTAL_SLIDER,
            )
        }
        MiuixSectionCard(title = "Per-element · Apps") {
            GlassElementOverrideRow(activity, config, GlassElementKey.PORTAL_PANEL, "Panel / Resume button", config.glassOnPortal, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.PORTAL_FRONT, "Front button", config.glassOnPortal, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.PORTAL_CLOSE, "Close button", config.glassOnPortal, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.PORTAL_SLIDER, "DPI & width sliders", config.glassOnPortal, keys)
        }
    }

    item(key = "glass_per_other") {
        val keys = remember {
            listOf(
                GlassElementKey.WIDGETS, GlassElementKey.MEDIA_RINGS,
                GlassElementKey.LOCK_SLIDER, GlassElementKey.RECORD_PILL,
            )
        }
        MiuixSectionCard(title = "Per-element · Other") {
            GlassElementOverrideRow(activity, config, GlassElementKey.WIDGETS, "Widgets", config.glassOnWidgets, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.MEDIA_RINGS, "Media & rings", config.glassOnMedia, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.LOCK_SLIDER, "Lock slider", config.glassOnSliders, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.RECORD_PILL, "Recording pill", true, keys)
            AnimatedVisibility(
                visible = config.glassElements.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    MiuixButton(
                        text = "Reset all per-element overrides",
                        primary = false,
                        onClick = {
                            activity.writeConfig { it.copy(glassElements = emptyMap()) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassElementOverrideRow(
    activity: MainActivity,
    config: PanelConfig,
    key: String,
    title: String,
    groupEnabled: Boolean,
    groupKeys: List<String> = emptyList(),
) {
    val ov = config.glassElements[key] ?: GlassElementOverride()
    var expanded by remember(key) { mutableStateOf(false) }
    val globalStyle = config.glassStyleFor(key).takeUnless { ov.custom } ?: (config.glassStyle ?: GlassStyle.DEFAULT)
    val effectiveStyle = if (ov.custom) ov.style else globalStyle
    val effectiveTint = if (ov.custom) ov.tintStrength else config.clockGlassTint

    fun updatedMap(
        base: PanelConfig,
        transform: (GlassElementOverride) -> GlassElementOverride,
    ): Map<String, GlassElementOverride> {
        val next = transform(base.glassElements[key] ?: GlassElementOverride()).sanitized()
        val m = base.glassElements.toMutableMap()
        if (next.enabled && !next.custom) {
            m.remove(key)
        } else {
            m[key] = next
        }
        return m
    }

    fun previewOverride(transform: (GlassElementOverride) -> GlassElementOverride) {
        activity.previewConfig(config.copy(glassElements = updatedMap(config, transform)))
    }

    fun writeOverride(transform: (GlassElementOverride) -> GlassElementOverride) {
        activity.writeConfig { it.copy(glassElements = updatedMap(it, transform)) }
    }

    val summary = when {
        !groupEnabled -> "Group toggle is off"
        !ov.enabled -> "Glass off"
        ov.custom -> "Custom · ${(ov.style.opaqueness * 100f).roundToInt()}% opq · ${ov.style.blur.roundToInt()}px blur"
        else -> "Using global glass"
    }

    val sectionEnabled = LocalSettingsEnabled.current

    Column(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = title,
            summary = summary,
            enabled = sectionEnabled,
            endActions = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (expanded && sectionEnabled) "Hide" else "Tune",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if ((ov.custom || expanded) && sectionEnabled) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Switch(
                        checked = groupEnabled && ov.enabled,
                        enabled = groupEnabled && sectionEnabled,
                        onCheckedChange = { on ->
                            activity.setGlassPreviewTarget(key)
                            writeOverride { it.copy(enabled = on) }
                        },
                    )
                }
            },
            onClick = {
                if (!sectionEnabled) return@BasicComponent
                expanded = !expanded
                activity.setGlassPreviewTarget(if (expanded) key else null)
            },
        )

        AnimatedVisibility(
            visible = expanded && sectionEnabled,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .clip(miuixShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.40f))
                    .border(
                        width = 1.dp,
                        color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.65f),
                        shape = miuixShape(14.dp),
                    )
                    .padding(vertical = 4.dp),
            ) {
                MiuixSwitchRow(
                    title = "Custom values",
                    summary = "Override global tint, blur, curve, prism, opaqueness & highlight",
                    checked = ov.custom,
                    onCheckedChange = { on ->
                        writeOverride { cur ->
                            if (on && !cur.custom) {
                                cur.copy(
                                    custom = true,
                                    style = config.glassStyleFor(key) ?: GlassStyle.DEFAULT,
                                    tintStrength = config.clockGlassTint,
                                )
                            } else {
                                cur.copy(custom = on)
                            }
                        }
                    },
                )

                AnimatedVisibility(
                    visible = ov.custom,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                    MiuixSliderRow(
                        label = "Glass tint",
                        valueText = { "${it.roundToInt()}%" },
                        value = (effectiveTint * 100f).coerceIn(0f, 100f),
                        range = 0f..100f,
                        isModified = kotlin.math.abs(effectiveTint - config.clockGlassTint) > 0.005f,
                        onReset = {
                            writeOverride { cur ->
                                cur.copy(
                                    tintStrength = config.clockGlassTint,
                                    style = cur.style.copy(intensity = globalStyle.intensity),
                                )
                            }
                        },
                        onPreviewChange = { p ->
                            val t = (p.roundToInt() / 100f).coerceIn(0f, 1f)
                            previewOverride { cur ->
                                cur.copy(
                                    custom = true,
                                    tintStrength = t,
                                    style = cur.style.copy(intensity = (t * 1.5f).coerceIn(0f, 2f)),
                                )
                            }
                        },
                        onChangeFinished = { p ->
                            val t = (p.roundToInt() / 100f).coerceIn(0f, 1f)
                            writeOverride { cur ->
                                cur.copy(
                                    custom = true,
                                    tintStrength = t,
                                    style = cur.style.copy(intensity = (t * 1.5f).coerceIn(0f, 2f)),
                                )
                            }
                        },
                    )
                    MiuixSliderRow(
                        label = "Blur",
                        valueText = { "${it.roundToInt()} px" },
                        value = effectiveStyle.blur.coerceIn(0f, 64f),
                        range = 0f..64f,
                        isModified = kotlin.math.abs(effectiveStyle.blur - globalStyle.blur) > 0.25f,
                        onReset = {
                            writeOverride { cur -> cur.copy(style = cur.style.copy(blur = globalStyle.blur)) }
                        },
                        onPreviewChange = { b ->
                            val v = b.roundToInt().toFloat().coerceIn(0f, 64f)
                            previewOverride { cur -> cur.copy(custom = true, style = cur.style.copy(blur = v)) }
                        },
                        onChangeFinished = { b ->
                            val v = b.roundToInt().toFloat().coerceIn(0f, 64f)
                            writeOverride { cur -> cur.copy(custom = true, style = cur.style.copy(blur = v)) }
                        },
                    )
                    MiuixSliderRow(
                        label = "Curve",
                        valueText = { "${it.roundToInt()}%" },
                        value = (effectiveStyle.refraction * 100f).coerceIn(0f, 400f),
                        range = 0f..400f,
                        isModified = kotlin.math.abs(effectiveStyle.refraction - globalStyle.refraction) > 0.02f,
                        onReset = {
                            writeOverride { cur -> cur.copy(style = cur.style.copy(refraction = globalStyle.refraction)) }
                        },
                        onPreviewChange = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 4f)
                            previewOverride { cur -> cur.copy(custom = true, style = cur.style.copy(refraction = v)) }
                        },
                        onChangeFinished = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 4f)
                            writeOverride { cur -> cur.copy(custom = true, style = cur.style.copy(refraction = v)) }
                        },
                    )
                    MiuixSliderRow(
                        label = "Prism",
                        valueText = { "${it.roundToInt()}%" },
                        value = (effectiveStyle.dispersion * 100f).coerceIn(0f, 250f),
                        range = 0f..250f,
                        isModified = kotlin.math.abs(effectiveStyle.dispersion - globalStyle.dispersion) > 0.02f,
                        onReset = {
                            writeOverride { cur -> cur.copy(style = cur.style.copy(dispersion = globalStyle.dispersion)) }
                        },
                        onPreviewChange = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 2.5f)
                            previewOverride { cur -> cur.copy(custom = true, style = cur.style.copy(dispersion = v)) }
                        },
                        onChangeFinished = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 2.5f)
                            writeOverride { cur -> cur.copy(custom = true, style = cur.style.copy(dispersion = v)) }
                        },
                    )
                    MiuixColorRow("Tint color", effectiveStyle.color) {
                        activity.openColorPicker(effectiveStyle.color) { c ->
                            writeOverride { cur ->
                                cur.copy(custom = true, style = cur.style.copy(color = c or (0xFF shl 24)))
                            }
                        }
                    }
                    MiuixSliderRow(
                        label = "Opaqueness",
                        valueText = { "${it.roundToInt()}%" },
                        value = (effectiveStyle.opaqueness * 100f).coerceIn(0f, 100f),
                        range = 0f..100f,
                        isModified = kotlin.math.abs(effectiveStyle.opaqueness - globalStyle.opaqueness) > 0.005f,
                        onReset = {
                            writeOverride { cur -> cur.copy(style = cur.style.copy(opaqueness = globalStyle.opaqueness)) }
                        },
                        onPreviewChange = { p ->
                            val v = (p / 100f).coerceIn(0f, 1f)
                            previewOverride { cur -> cur.copy(custom = true, style = cur.style.copy(opaqueness = v)) }
                        },
                        onChangeFinished = { p ->
                            val v = (p / 100f).coerceIn(0f, 1f)
                            writeOverride { cur -> cur.copy(custom = true, style = cur.style.copy(opaqueness = v)) }
                        },
                    )
                    MiuixColorRow("Opaque color", effectiveStyle.opaqueColor) {
                        activity.openColorPicker(effectiveStyle.opaqueColor) { c ->
                            writeOverride { cur ->
                                cur.copy(custom = true, style = cur.style.copy(opaqueColor = c or (0xFF shl 24)))
                            }
                        }
                    }
                    MiuixSliderRow(
                        label = "Edge highlight",
                        valueText = { "${it.roundToInt()}%" },
                        value = (effectiveStyle.outline * 100f).coerceIn(0f, 200f),
                        range = 0f..200f,
                        isModified = kotlin.math.abs(effectiveStyle.outline - globalStyle.outline) > 0.02f,
                        onReset = {
                            writeOverride { cur -> cur.copy(style = cur.style.copy(outline = globalStyle.outline)) }
                        },
                        onPreviewChange = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 2f)
                            previewOverride { cur -> cur.copy(custom = true, style = cur.style.copy(outline = v)) }
                        },
                        onChangeFinished = { p ->
                            val v = (p.roundToInt() / 100f).coerceIn(0f, 2f)
                            writeOverride { cur -> cur.copy(custom = true, style = cur.style.copy(outline = v)) }
                        },
                    )
                    MiuixColorRow("Edge highlight color", effectiveStyle.outlineColor) {
                        activity.openColorPicker(effectiveStyle.outlineColor) { c ->
                            writeOverride { cur ->
                                cur.copy(custom = true, style = cur.style.copy(outlineColor = c or (0xFF shl 24)))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (groupKeys.size > 1) {
                            MiuixButton(
                                text = "Apply to group",
                                primary = false,
                                onClick = {
                                    activity.writeConfig { cur ->
                                        val m = cur.glassElements.toMutableMap()
                                        val src = (cur.glassElements[key] ?: ov).sanitized()
                                        for (k in groupKeys) {
                                            m[k] = src
                                        }
                                        cur.copy(glassElements = m)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        MiuixButton(
                            text = "Reset to global",
                            primary = false,
                            onClick = {
                                writeOverride { GlassElementOverride() }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    }
                }
            }
        }
    }
}

// ─── CLOCK TAB ────────────────────────────────────────────────────────────────

private fun LazyListScope.clockTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value
    val noReadout = true
    val disabledReason = clockMainScreenDisabledReason(config)
    val switchToClock: () -> Unit = {
        activity.writeConfig { it.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK) }
    }

    item(key = "clock_profiles") {
        MiuixClockProfiles(activity, config)
    }

    item(key = "clock_page") {
        MiuixSectionCard(
            title = "Clock face",
            disabledReason = disabledReason,
            onSwitchToClock = switchToClock,
        ) {
            MiuixSwitchWithColorRow(
                title = "Time",
                checked = config.infoClockOn,
                color = config.infoClockTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(infoClock = on) } },
                onPickColor = {
                    activity.openColorPicker(config.infoClockTint) { c ->
                        activity.writeConfig { it.copy(infoClockColor = c) }
                    }
                },
            )
            AnimatedVisibility(
                visible = config.infoClockOn,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    MiuixClockStyleRow(
                        label = "Style",
                        selectedFace = config.clockFace,
                        onSelectFace = { face ->
                            activity.writeConfig { it.copy(clockFace = face, aodClockFace = null) }
                        },
                    )
                    AnimatedVisibility(
                        visible = config.clockFace == PanelConfig.FACE_DIGITAL,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column {
                            MiuixPillsRow(
                                label = "Layout",
                                options = listOf("Horizontal", "Vertical"),
                                selectedIndex = if (config.clockVertical) 1 else 0,
                                onSelect = { i -> activity.writeConfig { it.copy(clockVertical = i == 1) } },
                            )
                            AnimatedVisibility(
                                visible = config.clockVertical,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut(),
                            ) {
                                MiuixSliderRow(
                                    label = "Vertical clock position",
                                    valueText = { v ->
                                        when {
                                            v < 0.2f -> "Left"
                                            v > 0.8f -> "Right"
                                            kotlin.math.abs(v - 0.5f) < 0.05f -> "Center"
                                            else -> "${(v * 100f).roundToInt()}%"
                                        }
                                    },
                                    value = config.verticalClockX,
                                    range = 0f..1f,
                                    isModified = kotlin.math.abs(config.verticalClockX - 0.5f) > 0.02f,
                                    onReset = { activity.writeConfig { it.copy(verticalClockX = 0.5f) } },
                                    onPreviewChange = { v -> activity.previewConfig(activity.previewConfigForUi().copy(verticalClockX = v)) },
                                    onChangeFinished = { v -> activity.writeConfig { it.copy(verticalClockX = v) } },
                                )
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = config.clockFace == PanelConfig.FACE_DUAL &&
                            config.theme.isGlass &&
                            config.isGlassEnabledFor(GlassElementKey.CLOCK, config.glassOnClock),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        MiuixSliderRow(
                            label = "Minutes opaqueness",
                            valueText = { v -> "${(v * 100f).roundToInt()}%" },
                            value = config.clockDualGlassOpacity,
                            range = 0.05f..1.0f,
                            isModified = kotlin.math.abs(config.clockDualGlassOpacity - 0.30f) > 0.01f,
                            onReset = { activity.writeConfig { it.copy(clockDualGlassOpacity = 0.30f) } },
                            onPreviewChange = { v -> activity.previewConfig(activity.previewConfigForUi().copy(clockDualGlassOpacity = v)) },
                            onChangeFinished = { v -> activity.writeConfig { it.copy(clockDualGlassOpacity = v) } },
                        )
                    }
                    AnimatedVisibility(
                        visible = !config.analogClock,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        MiuixPillsRow(
                            label = "Hours",
                            options = listOf("24-hour", "12-hour"),
                            selectedIndex = if (config.twelveHour(DateFormat.is24HourFormat(activity))) 1 else 0,
                            onSelect = { i -> activity.writeConfig { it.copy(clock12h = i == 1) } },
                        )
                    }
                    MiuixSwitchRow(
                        title = "Seconds",
                        checked = config.clockSeconds,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(clockSeconds = on) } },
                    )
                    MiuixElementTransformSliders(
                        activity = activity,
                        sizeLabel = "Clock size",
                        prefix = "",
                        minOffsetX = PanelConfig.CLOCK_OFFSET_X_MIN,
                        maxOffsetX = PanelConfig.CLOCK_OFFSET_X_MAX,
                        minOffsetY = PanelConfig.CLOCK_OFFSET_Y_MIN,
                        maxOffsetY = PanelConfig.CLOCK_OFFSET_Y_MAX,
                        scale = config.clockScale,
                        offsetX = config.clockOffsetX,
                        offsetY = config.clockOffsetY,
                        rotation = config.clockRotation,
                        onUpdateScale = { cfg, s -> cfg.copy(clockScale = s) },
                        onUpdateOffsetX = { cfg, ox -> cfg.copy(clockOffsetX = ox) },
                        onUpdateOffsetY = { cfg, oy -> cfg.copy(clockOffsetY = oy) },
                        onUpdateRotation = { cfg, r -> cfg.copy(clockRotation = r) },
                    )
                }
            }
        }
    }

    item(key = "clock_battery") {
        MiuixSectionCard(
            title = "Battery icon",
            disabledReason = disabledReason,
            onSwitchToClock = switchToClock,
        ) {
            MiuixSwitchWithColorRow(
                title = "Show battery icon",
                checked = config.infoBatteryOn(noReadout),
                color = config.infoBatteryTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(infoBattery = on) } },
                onPickColor = {
                    activity.openColorPicker(config.infoBatteryTint) { c ->
                        activity.writeConfig { it.copy(infoBatteryColor = c) }
                    }
                },
            )
            AnimatedVisibility(
                visible = config.infoBatteryOn(noReadout),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixElementTransformSliders(
                    activity = activity,
                    prefix = "Battery",
                    minOffsetX = PanelConfig.BATTERY_OFFSET_X_MIN,
                    maxOffsetX = PanelConfig.BATTERY_OFFSET_X_MAX,
                    minOffsetY = PanelConfig.BATTERY_OFFSET_Y_MIN,
                    maxOffsetY = PanelConfig.BATTERY_OFFSET_Y_MAX,
                    scale = config.batteryScale,
                    offsetX = config.batteryOffsetX,
                    offsetY = config.batteryOffsetY,
                    rotation = config.batteryRotation,
                    onUpdateScale = { cfg, s -> cfg.copy(batteryScale = s) },
                    onUpdateOffsetX = { cfg, ox -> cfg.copy(batteryOffsetX = ox) },
                    onUpdateOffsetY = { cfg, oy -> cfg.copy(batteryOffsetY = oy) },
                    onUpdateRotation = { cfg, r -> cfg.copy(batteryRotation = r) },
                )
            }
        }
    }

    item(key = "clock_battery_percent") {
        AnimatedVisibility(
            visible = config.infoBatteryOn(noReadout),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            MiuixSectionCard(
                title = "Battery percentage",
                disabledReason = disabledReason,
                onSwitchToClock = switchToClock,
            ) {
                MiuixSwitchRow(
                    title = "Percentage outside battery",
                    checked = config.batteryPercentExternal,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(batteryPercentExternal = on) } },
                )
                AnimatedVisibility(
                    visible = config.batteryPercentExternal,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    MiuixElementTransformSliders(
                        activity = activity,
                        prefix = "Percentage",
                        minOffsetX = PanelConfig.BATTERY_PCT_OFFSET_X_MIN,
                        maxOffsetX = PanelConfig.BATTERY_PCT_OFFSET_X_MAX,
                        minOffsetY = PanelConfig.BATTERY_PCT_OFFSET_Y_MIN,
                        maxOffsetY = PanelConfig.BATTERY_PCT_OFFSET_Y_MAX,
                        scale = config.batteryPctScale,
                        offsetX = config.batteryPctOffsetX,
                        offsetY = config.batteryPctOffsetY,
                        rotation = config.batteryPctRotation,
                        onUpdateScale = { cfg, s -> cfg.copy(batteryPctScale = s) },
                        onUpdateOffsetX = { cfg, ox -> cfg.copy(batteryPctOffsetX = ox) },
                        onUpdateOffsetY = { cfg, oy -> cfg.copy(batteryPctOffsetY = oy) },
                        onUpdateRotation = { cfg, r -> cfg.copy(batteryPctRotation = r) },
                    )
                }
            }
        }
    }

    item(key = "clock_date") {
        AnimatedVisibility(
            visible = config.clockFace != PanelConfig.FACE_SPLIT && config.clockFace != PanelConfig.FACE_CORNER,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            MiuixSectionCard(
                title = "Date",
                disabledReason = disabledReason,
                onSwitchToClock = switchToClock,
            ) {
                MiuixSwitchWithColorRow(
                    title = "Show date",
                    checked = config.infoDateOn,
                    color = config.infoDateTint,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(infoDate = on) } },
                    onPickColor = {
                        activity.openColorPicker(config.infoDateTint) { c ->
                            activity.writeConfig { it.copy(infoDateColor = c) }
                        }
                    },
                )
                AnimatedVisibility(
                    visible = config.infoDateOn,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    MiuixElementTransformSliders(
                        activity = activity,
                        prefix = "Date",
                        minOffsetX = PanelConfig.DATE_OFFSET_X_MIN,
                        maxOffsetX = PanelConfig.DATE_OFFSET_X_MAX,
                        minOffsetY = PanelConfig.DATE_OFFSET_Y_MIN,
                        maxOffsetY = PanelConfig.DATE_OFFSET_Y_MAX,
                        scale = config.dateScale,
                        offsetX = config.dateOffsetX,
                        offsetY = config.dateOffsetY,
                        rotation = config.dateRotation,
                        onUpdateScale = { cfg, s -> cfg.copy(dateScale = s) },
                        onUpdateOffsetX = { cfg, ox -> cfg.copy(dateOffsetX = ox) },
                        onUpdateOffsetY = { cfg, oy -> cfg.copy(dateOffsetY = oy) },
                        onUpdateRotation = { cfg, r -> cfg.copy(dateRotation = r) },
                    )
                }
            }
        }
    }

}

@Composable
private fun MiuixElementTransformSliders(
    activity: MainActivity,
    prefix: String,
    sizeLabel: String = if (prefix.isEmpty()) "Size" else "$prefix size",
    minOffsetX: Float,
    maxOffsetX: Float,
    minOffsetY: Float,
    maxOffsetY: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    rotation: Float,
    onUpdateScale: (PanelConfig, Float) -> PanelConfig,
    onUpdateOffsetX: (PanelConfig, Float) -> PanelConfig,
    onUpdateOffsetY: (PanelConfig, Float) -> PanelConfig,
    onUpdateRotation: (PanelConfig, Float) -> PanelConfig,
) {
    val oxLabel = if (prefix.isEmpty()) "Horizontal offset" else "$prefix horizontal offset"
    val oyLabel = if (prefix.isEmpty()) "Vertical offset" else "$prefix vertical offset"
    val rotLabel = if (prefix.isEmpty()) "Rotation" else "$prefix rotation"
    Column {
        MiuixSliderRow(
            label = sizeLabel,
            valueText = { "${(it * 100f).roundToInt()}%" },
            value = scale.coerceIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX),
            range = PanelConfig.ELEMENT_SCALE_MIN..PanelConfig.ELEMENT_SCALE_MAX,
            isModified = kotlin.math.abs(scale - 1f) > 0.01f,
            onReset = { activity.writeConfig { onUpdateScale(it, 1f) } },
            onPreviewChange = { v ->
                activity.previewConfig(activity.previewConfigForUi().let { onUpdateScale(it, v) })
            },
            onChangeFinished = { v ->
                activity.writeConfig { onUpdateScale(it, v) }
            },
        )
        MiuixSliderRow(
            label = oxLabel,
            valueText = { v ->
                val d = v.roundToInt()
                if (d == 0) "0 dp" else "${if (d > 0) "+$d" else "$d"} dp"
            },
            value = offsetX.coerceIn(minOffsetX, maxOffsetX),
            range = minOffsetX..maxOffsetX,
            isModified = kotlin.math.abs(offsetX) > 0.5f,
            onReset = { activity.writeConfig { onUpdateOffsetX(it, 0f) } },
            onPreviewChange = { v ->
                activity.previewConfig(activity.previewConfigForUi().let { onUpdateOffsetX(it, v) })
            },
            onChangeFinished = { v ->
                activity.writeConfig { onUpdateOffsetX(it, v) }
            },
        )
        MiuixSliderRow(
            label = oyLabel,
            valueText = { v ->
                val d = v.roundToInt()
                if (d == 0) "0 dp" else "${if (d > 0) "+$d" else "$d"} dp"
            },
            value = offsetY.coerceIn(minOffsetY, maxOffsetY),
            range = minOffsetY..maxOffsetY,
            isModified = kotlin.math.abs(offsetY) > 0.5f,
            onReset = { activity.writeConfig { onUpdateOffsetY(it, 0f) } },
            onPreviewChange = { v ->
                activity.previewConfig(activity.previewConfigForUi().let { onUpdateOffsetY(it, v) })
            },
            onChangeFinished = { v ->
                activity.writeConfig { onUpdateOffsetY(it, v) }
            },
        )
        MiuixSliderRow(
            label = rotLabel,
            valueText = { v ->
                val d = v.roundToInt()
                if (d == 0) "0°" else "${if (d > 0) "+$d" else "$d"}°"
            },
            value = rotation.coerceIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX),
            range = -PanelConfig.ELEMENT_ROTATION_MAX..PanelConfig.ELEMENT_ROTATION_MAX,
            isModified = kotlin.math.abs(rotation) > 0.5f,
            onReset = { activity.writeConfig { onUpdateRotation(it, 0f) } },
            onPreviewChange = { v ->
                activity.previewConfig(activity.previewConfigForUi().let { onUpdateRotation(it, v) })
            },
            onChangeFinished = { v ->
                activity.writeConfig { onUpdateRotation(it, v) }
            },
        )
    }
}

// ─── MEDIA TAB ────────────────────────────────────────────────────────────────

private fun LazyListScope.mediaTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value
    val hasAccess = activity.uiHasNotificationAccess.value

    item(key = "media_page") {
        MiuixSectionCard(title = "Playback & controls") {
            MiuixSwitchRow(
                title = "Media controls",
                summary = "Show album art, playback and volume rings on the media page",
                checked = config.showMedia,
                onCheckedChange = { on ->
                    activity.writeConfig { it.copy(showMedia = on) }
                    if (on) {
                        activity.askNotificationAccessPub("Media controls") {
                            activity.writeConfig { it.copy(showMedia = false) }
                        }
                    }
                },
            )
            AnimatedVisibility(
                visible = config.showMedia,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    if (!hasAccess) {
                        MiuixArrowRow("Allow notification access") {
                            activity.discloseNotificationAccessPub()
                        }
                    }
                    MiuixPillsRow(
                        label = "Cover",
                        options = listOf("Square", "Vinyl"),
                        selectedIndex = config.mediaArt.ordinal,
                        onSelect = { i -> activity.writeConfig { it.copy(mediaArt = MediaArt.entries[i]) } },
                    )
                    if (config.mediaArt == MediaArt.SQUARE) {
                        MiuixPillsRow(
                            label = "Icon shape",
                            options = listOf("Stock", "Soft corners"),
                            selectedIndex = if (config.mediaCoverRounded) 1 else 0,
                            onSelect = { index -> activity.writeConfig { it.copy(mediaCoverRounded = index == 1) } },
                        )
                        if (config.mediaCoverRounded) {
                            MiuixSliderRow(
                                label = "Corner radius",
                                valueText = { "${it.roundToInt()}%" },
                                value = config.mediaCoverRadius,
                                range = 0f..50f,
                                stepSize = 1f,
                                isModified = config.mediaCoverRadius != 16f,
                                onReset = { activity.writeConfig { it.copy(mediaCoverRadius = 16f) } },
                                onPreviewChange = { v -> activity.previewConfig(config.copy(mediaCoverRadius = v)) },
                                onChangeFinished = { v -> activity.writeConfig { it.copy(mediaCoverRadius = v) } },
                            )
                        }
                    }
                    MiuixSwitchRow(
                        title = "Artwork color background",
                        summary = "Use the cover's dominant color during playback",
                        checked = config.mediaColorBackground,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(mediaColorBackground = on) } },
                    )
                    MiuixSwitchRow(
                        title = "Auto-switch on playback",
                        summary = "Slide to the media page when playback starts without an active readout",
                        checked = config.autoSwitchToMedia,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(autoSwitchToMedia = on) } },
                    )
                    MiuixSwitchWithColorRow(
                        title = "Lyrics",
                        summary = if (config.showLyrics) {
                            "Sends each track's name, artist, album and length to lrclib.net."
                        } else {
                            "Off: nothing about what you play leaves the phone."
                        },
                        checked = config.showLyrics,
                        color = config.mediaLyricsTint,
                        onCheckedChange = { on ->
                            if (!on) {
                                val dir = java.io.File(activity.applicationContext.filesDir, "lyrics")
                                Thread { LyricsCache(dir).clear() }.apply { isDaemon = true }.start()
                            }
                            activity.writeConfig { it.copy(showLyrics = on) }
                        },
                        onPickColor = {
                            activity.openColorPicker(config.mediaLyricsTint) { c ->
                                activity.writeConfig { it.copy(mediaLyricsColor = c) }
                            }
                        },
                    )
                    MiuixArrowRow("How to use the media page") {
                        activity.activeDialog.value = ActiveDialog.MediaHelp
                    }
                }
            }
        }
    }

    if (config.showMedia) {
        item(key = "media_colors") {
            MiuixSectionCard(title = "Colors") {
                MiuixColorRow("Playback ring", config.mediaPlaybackTint) {
                    activity.openColorPicker(config.mediaPlaybackTint) { c ->
                        activity.writeConfig { it.copy(mediaPlaybackColor = c) }
                    }
                }
                MiuixColorRow("Volume ring", config.mediaVolumeTint) {
                    activity.openColorPicker(config.mediaVolumeTint) { c ->
                        activity.writeConfig { it.copy(mediaVolumeColor = c) }
                    }
                }
                MiuixColorRow("Buttons", config.mediaButtonsTint) {
                    activity.openColorPicker(config.mediaButtonsTint) { c ->
                        activity.writeConfig { it.copy(mediaButtonsColor = c) }
                    }
                }
                MiuixColorRow("Title", config.mediaTitleTint) {
                    activity.openColorPicker(config.mediaTitleTint) { c ->
                        activity.writeConfig { it.copy(mediaTitleColor = c) }
                    }
                }
                MiuixColorRow("Artist", config.mediaArtistTint) {
                    activity.openColorPicker(config.mediaArtistTint) { c ->
                        activity.writeConfig { it.copy(mediaArtistColor = c) }
                    }
                }
            }
        }
    }
}

// ─── PORTAL TAB ───────────────────────────────────────────────────────────────

private fun LazyListScope.portalTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value

    item(key = "portal_settings") {
        MiuixSectionCard(title = "Apps") {
            MiuixPillsRow(
                label = "Apps shown",
                subtitle = if (config.portalOnlySelected) {
                    "Only your selected apps appear in the rear app drawer"
                } else {
                    "Pinned apps appear first, followed by all other apps"
                },
                options = listOf("All apps", "Selected only"),
                selectedIndex = if (config.portalOnlySelected) 1 else 0,
                onSelect = { i -> activity.writeConfig { it.copy(portalOnlySelected = i == 1) } },
            )
            val pinnedCount = config.portalApps.size
            val pinnedSummary = when {
                config.portalOnlySelected && pinnedCount == 0 -> "No apps selected yet · tap to choose apps"
                config.portalOnlySelected && pinnedCount == 1 -> "1 app selected for the rear app drawer"
                config.portalOnlySelected -> "$pinnedCount apps selected for the rear app drawer"
                pinnedCount == 0 -> "All apps shown alphabetically"
                pinnedCount == 1 -> "1 pinned first · all other apps follow"
                else -> "$pinnedCount pinned first · all other apps follow"
            }
            MiuixArrowRow(
                title = if (config.portalOnlySelected) "Selected apps" else "Pinned apps",
                summary = pinnedSummary,
                onClick = { activity.openAppPickerPub() },
            )
            MiuixPillsRow(
                label = "Style",
                options = listOf("Grid", "Dome"),
                selectedIndex = if (config.portalDome) 1 else 0,
                onSelect = { i -> activity.writeConfig { it.copy(portalDome = i == 1) } },
            )
            AnimatedVisibility(
                visible = config.portalDome,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixSliderRow(
                    label = "Dome spacing",
                    valueText = { String.format("%.2fx", it) },
                    value = config.domeScale.coerceIn(PanelConfig.DOME_SCALE_MIN, PanelConfig.DOME_SCALE_MAX),
                    range = PanelConfig.DOME_SCALE_MIN..PanelConfig.DOME_SCALE_MAX,
                    isModified = kotlin.math.abs(config.domeScale - 1.0f) > 0.01f,
                    onReset = { activity.writeConfig { it.copy(domeScale = 1.0f) } },
                    onChangeFinished = { v -> activity.writeConfig { it.copy(domeScale = v) } },
                    onPreviewChange = { v -> activity.previewConfig(config.copy(domeScale = v)) },
                )
            }
            AnimatedVisibility(
                visible = !config.portalDome,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixSwitchRow(
                    title = "Show app names",
                    checked = config.portalAppNames,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(portalAppNames = on) } },
                )
            }
            MiuixColorRow(
                title = "Text color",
                summary = if (config.portalTextColor != 0xFFFFFFFF.toInt()) "Custom app drawer text color (tap to edit or reset)" else "Default white labels",
                color = config.portalTextColor,
                isModified = config.portalTextColor != 0xFFFFFFFF.toInt(),
                onReset = { activity.writeConfig { it.copy(portalTextColor = 0xFFFFFFFF.toInt()) } },
                onClick = {
                    activity.openColorPicker(config.portalTextColor) { col ->
                        activity.writeConfig { it.copy(portalTextColor = col) }
                    }
                },
            )
            if (!config.portalTileAdded) {
                MiuixArrowRow(
                    title = "Add “Send to back” QS tile",
                    summary = "Send the current front app straight to the rear display",
                    onClick = { activity.askPortalTilePub() },
                )
            }
        }
    }
}

// ─── ALWAYS-ON TAB ────────────────────────────────────────────────────────────

private fun LazyListScope.aodTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value

    item(key = "aod_power") {
        MiuixSectionCard(title = "Power & wake") {
            MiuixSwitchRow(
                title = "Always-on display",
                summary = "Show a dim clock, date and badges while idle",
                checked = config.alwaysOn,
                onCheckedChange = { on -> activity.writeConfig { it.copy(alwaysOn = on) } },
            )
            MiuixSwitchRow(
                title = "Flex Mode (AON)",
                summary = if (config.alwaysOn) {
                    "Keep rear screen in AOD whether locked or unlocked; only turns off in a pocket"
                } else {
                    "Requires Always-on display"
                },
                checked = config.alwaysOn && config.aodFlexMode,
                enabled = config.alwaysOn,
                onCheckedChange = { on -> activity.writeConfig { it.copy(aodFlexMode = on) } },
            )
            MiuixSwitchRow(
                title = "Flip-to-peek",
                summary = if (config.alwaysOn) {
                    "Only available when Always-on display is off"
                } else {
                    "Flip face-down (front covered, rear open) to peek AOD for ${config.flipToPeekSeconds}s; turns off immediately when flipped back"
                },
                checked = !config.alwaysOn && config.flipToPeek,
                enabled = !config.alwaysOn,
                onCheckedChange = { on -> activity.writeConfig { it.copy(flipToPeek = on) } },
            )
            AnimatedVisibility(
                visible = !config.alwaysOn && config.flipToPeek,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixSliderRow(
                    label = "Flip-to-peek duration",
                    valueText = { "${PanelConfig.normalizeFlipToPeekSeconds(it.roundToInt())} s" },
                    value = PanelConfig.normalizeFlipToPeekSeconds(config.flipToPeekSeconds).toFloat(),
                    range = 5f..30f,
                    stepSize = 5f,
                    isModified = config.flipToPeekSeconds != PanelConfig.FLIP_TO_PEEK_DEFAULT_SECONDS,
                    onReset = {
                        activity.writeConfig { it.copy(flipToPeekSeconds = PanelConfig.FLIP_TO_PEEK_DEFAULT_SECONDS) }
                    },
                    onChangeFinished = { v ->
                        val secs = PanelConfig.normalizeFlipToPeekSeconds(v.roundToInt())
                        activity.writeConfig { it.copy(flipToPeekSeconds = secs) }
                    },
                )
            }
            MiuixArrowRow(
                title = "Rear screen timeout",
                summary = RearTimeout.summary(config.rearTimeoutSeconds),
                onClick = {
                    val selected = RearTimeout.OPTIONS
                        .indexOf(RearTimeout.sanitize(config.rearTimeoutSeconds))
                        .coerceAtLeast(0)
                    activity.activeDialog.value = ActiveDialog.ChoicePicker(
                        title = "Rear screen timeout",
                        options = RearTimeout.OPTIONS.map { RearTimeout.label(it) },
                        selected = selected,
                        onSelect = { idx ->
                            val chosen = RearTimeout.OPTIONS.getOrElse(idx) { RearTimeout.DEFAULT_SECONDS }
                            if (chosen == RearTimeout.NEVER) {
                                activity.activeDialog.value = ActiveDialog.ConfirmNeverTimeout
                            } else {
                                activity.writeConfig { it.copy(rearTimeoutSeconds = chosen) }
                            }
                        },
                    )
                },
            )
            MiuixSwitchRow(
                title = "Show unlock slider",
                summary = "When off, waking from AOD or double-tap sleep opens the main screen directly",
                checked = !config.skipWakeSlider,
                onCheckedChange = { show -> activity.writeConfig { it.copy(skipWakeSlider = !show) } },
            )
            AnimatedVisibility(
                visible = !config.skipWakeSlider,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    val sliderColor = config.lockSliderColor ?: config.clockTint
                    MiuixColorRow(
                        title = "Unlock slider color",
                        summary = if (config.lockSliderColor != null) "Custom knob & highlight tint (tap to edit or reset)" else "Following clock/theme accent",
                        color = sliderColor,
                        isModified = config.lockSliderColor != null,
                        onReset = { activity.writeConfig { it.copy(lockSliderColor = null) } },
                        onClick = {
                            activity.openColorPicker(sliderColor) { col ->
                                activity.writeConfig { it.copy(lockSliderColor = col) }
                            }
                        },
                    )
                    val labelColor = config.lockTextColor ?: 0xFFFFFFFF.toInt()
                    MiuixColorRow(
                        title = "Unlock text color",
                        summary = if (config.lockTextColor != null) "Custom unlock hint text color (tap to edit or reset)" else "Default white hint text",
                        color = labelColor,
                        isModified = config.lockTextColor != null,
                        onReset = { activity.writeConfig { it.copy(lockTextColor = null) } },
                        onClick = {
                            activity.openColorPicker(labelColor) { col ->
                                activity.writeConfig { it.copy(lockTextColor = col) }
                            }
                        },
                    )
                }
            }
        }
    }

    if (config.alwaysOn || config.flipToPeek) {
        item(key = "aod_items") {
            MiuixSectionCard(title = "Shown in always-on") {
                MiuixSwitchRow(
                    title = "Notification badges",
                    checked = config.aodNotices,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodNotices = on) } },
                )
                AnimatedVisibility(
                    visible = config.aodNotices,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    val positions = listOf("cameras", "above_clock", "top", "bottom")
                    MiuixArrowRow(
                        title = "Notification icon position",
                        summary = listOf("Around cameras", "Above clock", "Top", "Bottom")[positions.indexOf(config.aodNoticePlacement).coerceAtLeast(0)],
                        onClick = {
                            activity.activeDialog.value = ActiveDialog.ChoicePicker(
                                title = "Notification icon position",
                                options = listOf("Around cameras", "Above clock", "Top", "Bottom"),
                                selected = positions.indexOf(config.aodNoticePlacement).coerceAtLeast(0),
                                onSelect = { index -> activity.writeConfig { it.copy(aodNoticePlacement = positions[index]) } },
                            )
                        },
                    )
                }
                AnimatedVisibility(
                    visible = config.aodNotices && config.aodNoticePlacement != "cameras",
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column {
                        MiuixPillsRow(
                            label = "Notification icon size",
                            options = listOf("Small", "Medium", "Big asf"),
                            selectedIndex = config.aodNoticeSize.coerceIn(0, 2),
                            onSelect = { index -> activity.writeConfig { it.copy(aodNoticeSize = index) } },
                        )
                        MiuixSliderRow(
                            label = "Move left / right",
                            valueText = { value -> "${value.roundToInt()} dp" },
                            value = config.aodNoticeOffsetX.toFloat(), range = -200f..200f,
                            isModified = config.aodNoticeOffsetX != 0,
                            onReset = { activity.writeConfig { it.copy(aodNoticeOffsetX = 0) } },
                            onChangeFinished = { value -> activity.writeConfig { it.copy(aodNoticeOffsetX = value.roundToInt()) } },
                            onPreviewChange = { value -> activity.previewConfig(config.copy(aodNoticeOffsetX = value.roundToInt())) },
                        )
                        MiuixSliderRow(
                            label = "Move up / down",
                            valueText = { value -> "${value.roundToInt()} dp" },
                            value = config.aodNoticeOffsetY.toFloat(), range = -200f..200f,
                            isModified = config.aodNoticeOffsetY != 0,
                            onReset = { activity.writeConfig { it.copy(aodNoticeOffsetY = 0) } },
                            onChangeFinished = { value -> activity.writeConfig { it.copy(aodNoticeOffsetY = value.roundToInt()) } },
                            onPreviewChange = { value -> activity.previewConfig(config.copy(aodNoticeOffsetY = value.roundToInt())) },
                        )
                    }
                }
                MiuixSwitchRow(
                    title = "Margin notification glow",
                    summary = "Briefly glow screen edges when a notification arrives",
                    checked = config.aodNoticeGlow,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodNoticeGlow = on) } },
                )
            }
        }
    }

    item(key = "aod_automation") {
        MiuixSectionCard(title = "Battery care & schedule") {
            val cutoffOptions = listOf(0, 10, 15, 20, 25, 30)
            MiuixArrowRow(
                title = "Low-battery AOD & timeout cutoff",
                summary = if (config.lowBatteryAodCutoff <= 0) {
                    "Off"
                } else {
                    "Pause AOD and cap timeout to 10s at or below ${config.lowBatteryAodCutoff}% unplugged"
                },
                onClick = {
                    val labels = cutoffOptions.map { if (it == 0) "Off" else "$it%" }
                    val selected = cutoffOptions.indexOf(config.lowBatteryAodCutoff).coerceAtLeast(0)
                    activity.activeDialog.value = ActiveDialog.ChoicePicker(
                        title = "Low-battery cutoff",
                        options = labels,
                        selected = selected,
                        onSelect = { idx ->
                            val chosen = cutoffOptions.getOrElse(idx) { 0 }
                            activity.writeConfig { it.copy(lowBatteryAodCutoff = chosen) }
                        },
                    )
                },
            )
            AnimatedVisibility(
                visible = config.alwaysOn,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    MiuixSwitchRow(
                        title = "Pause AOD during Do Not Disturb",
                        summary = "Turn off always-on while Android DND is active",
                        checked = config.aodPauseOnDnd,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(aodPauseOnDnd = on) } },
                    )
                    MiuixSwitchRow(
                        title = "Quiet hours schedule",
                        summary = if (config.aodScheduleEnabled) {
                            "Paused ${PowerSchedule.formatMinutes(config.aodScheduleStartMin)} – ${PowerSchedule.formatMinutes(config.aodScheduleEndMin)}"
                        } else {
                            "Automatically pause AOD overnight or during quiet hours"
                        },
                        checked = config.aodScheduleEnabled,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(aodScheduleEnabled = on) } },
                    )
                    AnimatedVisibility(
                        visible = config.aodScheduleEnabled,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column {
                            val is24h = DateFormat.is24HourFormat(activity)
                            MiuixArrowRow(
                                title = "Quiet start",
                                summary = PowerSchedule.formatMinutes(config.aodScheduleStartMin),
                                onClick = {
                                    android.app.TimePickerDialog(
                                        activity,
                                        { _, h, m -> activity.writeConfig { it.copy(aodScheduleStartMin = h * 60 + m) } },
                                        config.aodScheduleStartMin / 60,
                                        config.aodScheduleStartMin % 60,
                                        is24h,
                                    ).show()
                                },
                            )
                            MiuixArrowRow(
                                title = "Quiet end",
                                summary = PowerSchedule.formatMinutes(config.aodScheduleEndMin),
                                onClick = {
                                    android.app.TimePickerDialog(
                                        activity,
                                        { _, h, m -> activity.writeConfig { it.copy(aodScheduleEndMin = h * 60 + m) } },
                                        config.aodScheduleEndMin / 60,
                                        config.aodScheduleEndMin % 60,
                                        is24h,
                                    ).show()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ─── WIDGETS TAB ──────────────────────────────────────────────────────────────

private fun LazyListScope.widgetsTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value

    rearWidgetConfigItems(activity, config)
}

// ─── Reusable MiuiX UI building blocks ────────────────────────────────────────

private val LocalSettingsEnabled = compositionLocalOf { true }

private fun clockMainScreenDisabledReason(config: PanelConfig): String? = when (config.activeMainScreen) {
    PanelConfig.MAIN_SCREEN_MI_FITNESS -> "Disabled while Mi Fitness is main screen"
    PanelConfig.MAIN_SCREEN_WEATHER -> "Disabled while Weather is main screen"
    else -> null
}

@Composable
internal fun MiuixButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
) {
    val effectiveEnabled = enabled && LocalSettingsEnabled.current
    Button(
        onClick = onClick,
        enabled = effectiveEnabled,
        cornerRadius = 26.dp,
        colors = when {
            danger -> ButtonDefaults.buttonColors(
                color = Color(0xFFD9383A),
                contentColor = Color.White,
            )
            primary -> ButtonDefaults.buttonColorsPrimary()
            else -> ButtonDefaults.buttonColors(
                color = MiuixTheme.colorScheme.surfaceContainerHigh,
                contentColor = MiuixTheme.colorScheme.onSurface,
            )
        },
        modifier = modifier,
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MiuixSectionCard(
    title: String,
    disabledReason: String? = null,
    onSwitchToClock: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f),
            modifier = Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                if (disabledReason != null) {
                    var reasonFontSp by remember(disabledReason) { mutableStateOf(11.6f) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                            .clip(miuixShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = disabledReason,
                            fontSize = reasonFontSp.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { result ->
                                if (result.didOverflowWidth && reasonFontSp > 9.0f) {
                                    reasonFontSp = (reasonFontSp - 0.4f).coerceAtLeast(9.0f)
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (onSwitchToClock != null) {
                            Surface(
                                onClick = onSwitchToClock,
                                shape = CircleShape,
                                color = MiuixTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = "Use Clock",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    CompositionLocalProvider(LocalSettingsEnabled provides false) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            content = content,
                        )
                    }
                } else {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun MiuixSwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    SuperSwitch(
        checked = checked,
        onCheckedChange = {
            RearHaptics.play(context, HapticCue.CLICK)
            onCheckedChange(it)
        },
        title = title,
        summary = summary,
        enabled = enabled && LocalSettingsEnabled.current,
    )
}

@Composable
internal fun MiuixSwitchWithColorRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    color: Int,
    onCheckedChange: (Boolean) -> Unit,
    onPickColor: () -> Unit,
) {
    val enabled = LocalSettingsEnabled.current
    val context = androidx.compose.ui.platform.LocalContext.current
    BasicComponent(
        title = title,
        summary = summary,
        enabled = enabled,
        endActions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixColorDot(color = color, enabled = enabled, onClick = onPickColor)
                Switch(
                    checked = checked,
                    enabled = enabled,
                    onCheckedChange = {
                        RearHaptics.play(context, HapticCue.CLICK)
                        onCheckedChange(it)
                    },
                )
            }
        },
        onClick = {
            if (enabled) {
                RearHaptics.play(context, HapticCue.CLICK)
                onCheckedChange(!checked)
            }
        },
    )
}

@Composable
internal fun MiuixArrowRow(
    title: String,
    summary: String? = null,
    onClick: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    SuperArrow(
        title = title,
        summary = summary,
        enabled = LocalSettingsEnabled.current,
        onClick = {
            RearHaptics.play(context, HapticCue.CLICK)
            onClick()
        },
    )
}

@Composable
internal fun MiuixChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    onClick: () -> Unit,
) {
    val label = options.getOrElse(selected.coerceIn(0, (options.size - 1).coerceAtLeast(0))) { "" }
    MiuixArrowRow(title = title, summary = label, onClick = onClick)
}

@Composable
internal fun MiuixColorRow(
    title: String,
    color: Int,
    summary: String? = null,
    isModified: Boolean = false,
    onReset: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val enabled = LocalSettingsEnabled.current
    BasicComponent(
        title = title,
        summary = summary,
        enabled = enabled,
        endActions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isModified && onReset != null) {
                    Surface(
                        onClick = onReset,
                        enabled = enabled,
                        shape = CircleShape,
                        color = MiuixTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = "Reset",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                MiuixColorDot(color = color, enabled = enabled, onClick = onClick)
            }
        },
        onClick = { if (enabled) onClick() },
    )
}

@Composable
internal fun MiuixColorDot(
    color: Int,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(color).let { if (enabled) it else it.copy(alpha = it.alpha * 0.4f) })
            .border(1.dp, MiuixTheme.colorScheme.dividerLine, CircleShape)
            .clickable(enabled = enabled) {
                RearHaptics.play(context, HapticCue.CLICK)
                onClick()
            },
    )
}

@Composable
internal fun MiuixPillsRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    subtitle: String? = null,
    enabled: Boolean = LocalSettingsEnabled.current,
    onSelect: (Int) -> Unit,
) {
    if (options.isEmpty()) return
    val dark = isSystemInDarkTheme()
    val safeIndex = selectedIndex.coerceIn(0, options.size - 1)
    val dimAlpha = if (enabled) 1f else 0.42f
    val trackBg = (if (dark) Color(0xFF121215) else Color(0xFFECEEF3)).copy(alpha = dimAlpha)
    val pillBg = MiuixTheme.colorScheme.secondary.copy(alpha = dimAlpha)
    val pillBorder = if (dark) Color.White.copy(alpha = 0.08f * dimAlpha) else Color.Black.copy(alpha = 0.06f * dimAlpha)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha),
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = dimAlpha),
                )
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(CircleShape)
                .background(trackBg)
                .padding(4.dp),
        ) {
            val slotWidth = maxWidth / options.size
            val thumbOffset by animateDpAsState(
                targetValue = slotWidth * safeIndex,
                animationSpec = spring(
                    stiffness = Spring.StiffnessMediumLow,
                    dampingRatio = Spring.DampingRatioNoBouncy,
                ),
                label = "hyperOsPillOffset",
            )
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(pillBg)
                    .border(1.dp, pillBorder, CircleShape),
            )
            val pillContext = androidx.compose.ui.platform.LocalContext.current
            Row(modifier = Modifier.fillMaxSize()) {
                options.forEachIndexed { i, title ->
                    val selected = i == safeIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(enabled = enabled) {
                                if (!selected) RearHaptics.play(pillContext, HapticCue.TICK)
                                onSelect(i)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = title,
                            fontSize = if (options.size >= 5 || options.any { it.length >= 8 }) 12.5.sp else 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha)
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = dimAlpha),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

internal val CLOCK_STYLE_OPTIONS = listOf(
    PanelConfig.FACE_DIGITAL to "Digital",
    PanelConfig.FACE_MAGAZINE to "Magazine",
    PanelConfig.FACE_DIAL to "Minimal Dial",
    PanelConfig.FACE_BOLD_STACK to "Bold Stack",
    PanelConfig.FACE_CONDENSED to "Condensed",
    PanelConfig.FACE_EASTERN to "Eastern",
    PanelConfig.FACE_SPLIT to "Split",
    PanelConfig.FACE_CORNER to "Corner",
    PanelConfig.FACE_DUAL to "Dual",
)

@Composable
internal fun MiuixClockStyleRow(
    label: String,
    selectedFace: String,
    subtitle: String? = null,
    enabled: Boolean = LocalSettingsEnabled.current,
    onSelectFace: (String) -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val dimAlpha = if (enabled) 1f else 0.42f
    val trackBg = (if (dark) Color(0xFF121215) else Color(0xFFECEEF3)).copy(alpha = dimAlpha)
    val selectedBg = MiuixTheme.colorScheme.secondary.copy(alpha = dimAlpha)
    val selectedBorder = if (dark) Color.White.copy(alpha = 0.08f * dimAlpha) else Color.Black.copy(alpha = 0.06f * dimAlpha)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha),
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = dimAlpha),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(trackBg)
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CLOCK_STYLE_OPTIONS.chunked(3).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    rowOptions.forEach { (faceId, title) ->
                        val selected = selectedFace == faceId ||
                            (faceId == PanelConfig.FACE_DIGITAL && selectedFace !in PanelConfig.CLOCK_FACES)
                        val cellBg by animateColorAsState(
                            targetValue = if (selected) selectedBg else Color.Transparent,
                            animationSpec = tween(durationMillis = 180),
                            label = "clockFaceBg_$faceId",
                        )
                        val cellBorder by animateColorAsState(
                            targetValue = if (selected) selectedBorder else Color.Transparent,
                            animationSpec = tween(durationMillis = 180),
                            label = "clockFaceBorder_$faceId",
                        )
                        val faceContext = androidx.compose.ui.platform.LocalContext.current
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(cellBg)
                                .border(0.75.dp, cellBorder, RoundedCornerShape(12.dp))
                                .clickable(enabled = enabled) {
                                    if (!selected) RearHaptics.play(faceContext, HapticCue.TICK)
                                    onSelectFace(faceId)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = title,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha)
                                else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = dimAlpha),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiuixSliderRow(
    label: String,
    valueText: (Float) -> String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    stepSize: Float? = null,
    isModified: Boolean = false,
    onReset: (() -> Unit)? = null,
    onChange: ((Float) -> Unit)? = null,
    onChangeFinished: ((Float) -> Unit)? = null,
    onPreviewChange: ((Float) -> Unit)? = null,
) {
    val enabled = LocalSettingsEnabled.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val clamped = value.coerceIn(range.start, range.endInclusive)
    var live by remember { mutableFloatStateOf(clamped) }
    var dragging by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var resetRunId by remember { mutableIntStateOf(0) }
    var resetStart by remember { mutableFloatStateOf(clamped) }
    val stepTracker = remember { RearHaptics.StepTracker() }
    val latestClamped by rememberUpdatedState(clamped)
    LaunchedEffect(clamped, dragging, resetting) {
        if (!dragging && !resetting) live = clamped
    }
    LaunchedEffect(resetRunId) {
        if (resetRunId == 0) return@LaunchedEffect
        val target = latestClamped
        if (kotlin.math.abs(target - resetStart) > 0.0005f) {
            val anim = Animatable(resetStart)
            anim.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 280, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
            ) {
                if (!dragging) live = this.value
            }
        }
        if (!dragging) live = target
        resetting = false
    }
    val dimAlpha = if (enabled) 1f else 0.42f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha),
                modifier = Modifier.weight(1f),
            )
            AnimatedVisibility(
                visible = isModified && onReset != null,
                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                exit = fadeOut() + scaleOut(targetScale = 0.85f),
            ) {
                Surface(
                    onClick = {
                        RearHaptics.play(context, HapticCue.CLICK)
                        resetStart = live
                        resetting = true
                        onReset?.invoke()
                        resetRunId += 1
                    },
                    enabled = enabled,
                    shape = CircleShape,
                    color = MiuixTheme.colorScheme.secondaryContainer.copy(alpha = dimAlpha),
                    modifier = Modifier.padding(end = 4.dp),
                ) {
                    Text(
                        text = "Reset",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = dimAlpha),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            Text(
                text = valueText(live),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.primary.copy(alpha = dimAlpha),
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 48.dp),
            )
        }
        Slider(
            value = live,
            enabled = enabled,
            onValueChange = { next ->
                val snapped = if (stepSize != null && stepSize > 0f) {
                    (range.start + ((next - range.start) / stepSize).roundToInt() * stepSize)
                        .coerceIn(range.start, range.endInclusive)
                } else next
                val tick = if (stepSize != null && stepSize > 0f) {
                    stepTracker.crossedValue(snapped - range.start, stepSize)
                } else {
                    val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
                    stepTracker.crossedFraction((snapped - range.start) / span, steps = 12)
                }
                if (tick) RearHaptics.play(context, HapticCue.TICK)
                resetting = false
                dragging = true
                live = snapped
                onPreviewChange?.invoke(snapped)
            },
            valueRange = range,
            onValueChangeFinished = {
                dragging = false
                stepTracker.reset()
                (onChangeFinished ?: onChange)?.invoke(live)
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
