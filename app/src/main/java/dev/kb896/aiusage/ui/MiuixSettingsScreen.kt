package dev.kb896.aiusage.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import dev.kb896.aiusage.BuildConfig
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.R
import dev.kb896.aiusage.data.*
import dev.kb896.aiusage.rear.BannerTime
import dev.kb896.aiusage.rear.RearActivity
import dev.kb896.aiusage.rear.RearThemeLook
import dev.kb896.aiusage.rear.Weather
import dev.kb896.aiusage.service.UpdateCheck
import dev.kb896.aiusage.ui.glass.Silk
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
            )
        }
        var selectedTab by remember { mutableIntStateOf(TAB_GENERAL) }
        val listState = rememberLazyListState()
        val backdrop = rememberLayerBackdrop()

        LaunchedEffect(selectedTab) {
            activity.onTabChanged(selectedTab)
            listState.scrollToItem(0)
        }

        // Mirror notification / live-activity / glass surface peeks onto the preview while scrolling.
        LaunchedEffect(selectedTab, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
            val visibleKeys = listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
            when (selectedTab) {
                TAB_GENERAL -> {
                    val seeLive = "general_live" in visibleKeys
                    val seeNotice = "general_notifications" in visibleKeys
                    activity.setPreviewPeek(
                        notice = seeNotice && !seeLive,
                        live = seeLive,
                    )
                }
                TAB_GLASS -> {
                    activity.setPreviewPeek(notice = false, live = false)
                }
                else -> activity.setPreviewPeek(notice = false, live = false)
            }
        }

        Scaffold(
            bottomBar = {
                HyperOsCapsuleTabBar(
                    tabs = tabs,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    backdrop = backdrop,
                )
            },
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
                    .background(MiuixTheme.colorScheme.surface)
                    .padding(top = paddingValues.calculateTopPadding()),
            ) {
                MiuixPinnedHeader(activity = activity)

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        top = 12.dp,
                        end = 16.dp,
                        bottom = paddingValues.calculateBottomPadding() + 16.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    recoveryStatusItems(activity)

                    when (selectedTab) {
                        TAB_GENERAL -> {
                            creditsAndUpdateItems(activity)
                            generalTabItems(activity, onOpenGlassTab = { selectedTab = TAB_GLASS })
                        }
                        TAB_SCREENS -> screensTabItems(activity)
                        TAB_GLASS -> glassTabItems(activity)
                        TAB_CLOCK -> clockTabItems(activity)
                        TAB_MEDIA -> mediaTabItems(activity)
                        TAB_PORTAL -> portalTabItems(activity)
                        TAB_AOD -> aodTabItems(activity)
                        TAB_WIDGETS -> widgetsTabItems(activity)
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
                                val cur = manualShift ?: targetAutoShift
                                manualShift = cur.roundToInt().toFloat().coerceIn(0f, maxShift)
                            },
                            onDragCancel = { manualShift = null },
                        ) { change, dragAmount ->
                            change.consume()
                            val cur = manualShift ?: targetAutoShift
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
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .alpha(visibleFraction)
                                .clip(CircleShape)
                                .clickable(enabled = visibleFraction > 0.15f) {
                                    manualShift = null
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
private fun MiuixPinnedHeader(activity: MainActivity) {
    val previewConfig = activity.previewConfigForUi()
    val appIcon = remember(activity) {
        runCatching {
            activity.packageManager.getApplicationIcon(activity.applicationInfo)
                .toBitmap(96, 96)
                .asImageBitmap()
        }.getOrNull()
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
            if (appIcon != null) {
                Image(
                    bitmap = appIcon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(miuixShape(9.dp)),
                )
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

        AndroidView(
            factory = { ctx ->
                activity.obtainPreviewView(ctx).also { view ->
                    (view.parent as? ViewGroup)?.removeView(view)
                }
            },
            update = { preview ->
                if (preview.config != previewConfig) preview.config = previewConfig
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

// ─── Top status cards (Credits & Updates on General; Shizuku Recovery everywhere) ─

private fun LazyListScope.creditsAndUpdateItems(activity: MainActivity) {
    val update = activity.uiUpdateState.value
    val release = update.release
    val hasUpdate = release?.let { UpdateCheck.newer(it.tag, UpdateCheck.version(activity)) } == true
    val installedVersion = UpdateCheck.version(activity)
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
        hasUpdate -> "Version ${release!!.tag} available. You have $installedVersion."
        release != null -> "Latest is ${release.tag}. You have $installedVersion."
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
                            title = "New Rear UI ${currentRelease.name}",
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
                                        text = "Latest is ${currentRelease.tag}",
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
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MiuixButton(
                text = label,
                primary = label != "Hide",
                onClick = { activity.onShowHideClicked() },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "Test notif" to { activity.sendFakeNotificationsPub() },
                    "Test charge" to { activity.flashPreviewCharging() },
                    "Backup JSON" to { activity.activeDialog.value = ActiveDialog.ConfigTransfer },
                ).forEach { (actionLabel, onClick) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(miuixShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f))
                            .border(
                                width = 1.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                                shape = miuixShape(12.dp),
                            )
                            .clickable(onClick = onClick)
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = actionLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    item(key = "general_look") {
        MiuixSectionCard(title = "Appearance") {
            val themes = listOf(PanelTheme.GLASS, PanelTheme.MATERIAL_YOU, PanelTheme.MIUIX)
            MiuixPillsRow(
                label = "Design",
                options = listOf("Glass", "Material", "HyperOS"),
                selectedIndex = themes.indexOf(config.theme).coerceAtLeast(0),
                onSelect = { idx ->
                    activity.writeConfig { RearThemeLook.applyThemePreset(activity, it, themes[idx]) }
                },
            )
            AnimatedVisibility(
                visible = config.theme.isGlass,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixArrowRow(
                    title = "Customize Glass",
                    summary = "Presets, blur, curve, opaqueness & per-element toggles",
                    onClick = onOpenGlassTab,
                )
            }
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
                                val resolved = remember(preset.id) {
                                    RearThemeLook.resolveMaterialYou(activity, preset.id)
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
        }
    }

    item(key = "general_backdrop") {
        val kinds = BackdropKind.entries
        val kind = config.effectiveBackdrop
        MiuixSectionCard(title = "Background") {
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
                            if (dev.kb896.aiusage.ui.video.VideoFiles.canOpen(activity, uri)) {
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
                    if (i == 2) dev.kb896.aiusage.rear.Lightning.demoIn(500L)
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
                summary = if (config.weatherUseDevice && config.weatherPlaceLabel.isNotEmpty()) {
                    "Auto-detected: ${config.weatherPlaceLabel}"
                } else {
                    "Fetch local weather automatically"
                },
                checked = config.weatherUseDevice,
                onCheckedChange = { on -> activity.onLocationToggle(on) },
            )

            AnimatedVisibility(
                visible = !config.weatherUseDevice,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                var placeText by remember { mutableStateOf(config.weatherPlace) }
                LaunchedEffect(config.weatherPlace) {
                    if (config.weatherPlace != placeText && !geocoding) {
                        placeText = config.weatherPlace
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
                            activity.onPlaceTyped(capped.trim())
                        },
                        label = "Place",
                        modifier = Modifier.fillMaxWidth(),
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
            MiuixColorRow("Color", config.notificationTint) {
                activity.openColorPicker(config.notificationTint) { c ->
                    activity.writeConfig { it.copy(notificationColor = c) }
                }
            }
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
            if (config.noticesOverApps) {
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
            MiuixSwitchRow(
                title = "Swap top pull sides",
                summary = if (config.swapTopPulls)
                    "Top-left: Control Center · Top-right: Notifications"
                else
                    "Top-left: Notifications · Top-right: Control Center",
                checked = config.swapTopPulls,
                onCheckedChange = { on -> activity.writeConfig { it.copy(swapTopPulls = on) } },
            )
        }
    }

    item(key = "general_live") {
        MiuixSectionCard(title = "Live activities") {
            Text(
                text = "Rides, navigation, deliveries and timers on their own page: swipe in from the right edge of the back.",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            MiuixSwitchRow(
                title = "Show live activities",
                checked = config.liveActivities,
                onCheckedChange = { on ->
                    activity.writeConfig { it.copy(liveActivities = on) }
                    if (on) {
                        activity.askNotificationAccessPub("Live activities on the back") {
                            activity.writeConfig { it.copy(liveActivities = false) }
                        }
                    }
                },
            )
            if (config.liveActivities) {
                MiuixSwitchRow(
                    title = "Keep the back awake on live activities",
                    summary = "Prevent the rear screen from sleeping or entering always-on while showing live activities.",
                    checked = config.liveKeepAwake,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(liveKeepAwake = on) } },
                )
            }
        }
    }

    item(key = "general_behavior") {
        MiuixSectionCard(title = "Gestures & power") {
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
                title = "Pocket mode",
                summary = "Turn the rear screen off when covered in a pocket or bag",
                checked = config.pocketMode,
                onCheckedChange = { on -> activity.writeConfig { it.copy(pocketMode = on) } },
            )
            MiuixSwitchRow(
                title = "Flip-to-peek",
                summary = "Turning the phone face-down briefly wakes AOD or extends timeout",
                checked = config.flipToPeek,
                onCheckedChange = { on -> activity.writeConfig { it.copy(flipToPeek = on) } },
            )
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
                title = "Show charging wattage",
                summary = "Show live charging power alongside battery percentage",
                checked = config.showChargeSpeed,
                onCheckedChange = { on ->
                    activity.writeConfig { it.copy(showChargeSpeed = on) }
                    activity.flashPreviewCharging()
                },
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

    item(key = "general_about") {
        MiuixSectionCard(title = "System & About") {
            MiuixArrowRow("Setup & permissions", "Check Shizuku, battery optimization and autostart") {
                activity.activeDialog.value = ActiveDialog.SetupChecklist
            }
            MiuixArrowRow("Export / Import settings", "Copy or restore your configuration as JSON") {
                activity.activeDialog.value = ActiveDialog.ConfigTransfer
            }
            MiuixArrowRow("Troubleshooting & reset") { activity.activeDialog.value = ActiveDialog.Advanced }
        }
    }

    if (BuildConfig.DEBUG) {
        item(key = "general_debug") {
            MiuixDebugCard(activity = activity, config = config)
        }
    }
}

@Composable
private fun MiuixDebugCard(activity: MainActivity, config: PanelConfig) {
    var debugOpen by remember { mutableStateOf(false) }
    MiuixSectionCard(title = "Developer") {
        MiuixSwitchRow(
            title = "Demo mode",
            checked = config.demoMode,
            onCheckedChange = { on -> activity.writeConfig { it.copy(demoMode = on) } },
        )
        MiuixArrowRow("Send fake notifications") {
            activity.sendFakeNotificationsPub()
        }
        MiuixSwitchRow(
            title = "Debug inspector",
            checked = debugOpen,
            onCheckedChange = { debugOpen = it },
        )
        if (debugOpen) {
            val payload = remember(config) {
                val raw = StatePayload.encode(DashboardState.EMPTY, config)
                try {
                    val pretty = Json { prettyPrint = true }
                    pretty.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(raw))
                } catch (_: Exception) {
                    raw
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Payload",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(payload, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
    }
}

// ─── MAIN SCREENS TAB ─────────────────────────────────────────────────────────

private fun LazyListScope.screensTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value

    item(key = "screens_active") {
        val allScreens = remember {
            listOf(
                Triple(PanelConfig.MAIN_SCREEN_CLOCK, "Clock", "Main clock face, glass & wallpaper"),
                Triple(PanelConfig.MAIN_SCREEN_MI_FITNESS, "Mi Fitness", "Step count, activity dot-matrix & live clock"),
                Triple(PanelConfig.MAIN_SCREEN_WEATHER, "Weather", "Dynamic sky & 4-hour forecast"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MiuixSectionCard(title = "Active Main Screen") {
                Text(
                    text = "Hold on the clock screen for 0.4s, then swipe left or right to switch screens.",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                for ((id, title, subtitle) in allScreens) {
                    val active = config.activeMainScreen == id
                    BasicComponent(
                        title = title,
                        summary = subtitle,
                        onClick = {
                            activity.writeConfig { cur ->
                                val enabled = if (id in cur.enabledMainScreens) cur.enabledMainScreens
                                else cur.enabledMainScreens + id
                                cur.copy(activeMainScreen = id, enabledMainScreens = enabled)
                            }
                            if (id == PanelConfig.MAIN_SCREEN_MI_FITNESS && !activity.uiHasActivityPermission.value) {
                                activity.requestActivityRecognition()
                            }
                        },
                        endActions = {
                            Text(
                                text = if (active) "Active" else "Use",
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) MiuixTheme.colorScheme.primary
                                else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        },
                    )
                }
            }

            MiuixSectionCard(title = "Switcher Behaviour") {
                MiuixSwitchRow(
                    title = "Preview screen switcher",
                    summary = "Show the hold-on-clock switcher live above",
                    checked = activity.uiPreviewSelector.value,
                    onCheckedChange = { on -> activity.setPreviewSelector(on) },
                )
                for ((id, title, _) in allScreens) {
                    val included = id in config.enabledMainScreens
                    val isClock = id == PanelConfig.MAIN_SCREEN_CLOCK
                    MiuixSwitchRow(
                        title = "Include $title",
                        summary = if (isClock) "Default clock screen" else "Available in hold-on-clock carousel",
                        checked = included,
                        onCheckedChange = { on ->
                            activity.writeConfig { cur ->
                                val next = if (on) {
                                    (cur.enabledMainScreens + id).distinct()
                                } else {
                                    val filtered = cur.enabledMainScreens.filter { it != id }
                                    if (filtered.isEmpty()) listOf(PanelConfig.MAIN_SCREEN_CLOCK) else filtered
                                }
                                val nextActive = if (cur.activeMainScreen in next) cur.activeMainScreen else next.first()
                                cur.copy(enabledMainScreens = next, activeMainScreen = nextActive)
                            }
                        },
                    )
                }
            }

            MiuixSectionCard(title = "Screen Behaviour") {
                MiuixPillsRow(
                    label = "Clock style",
                    options = listOf("Digital", "Analog"),
                    selectedIndex = if (config.analogClock) 1 else 0,
                    onSelect = { i ->
                        activity.writeConfig {
                            it.copy(clockFace = if (i == 1) PanelConfig.FACE_ANALOG else PanelConfig.FACE_DIGITAL)
                        }
                    },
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
                BasicComponent(
                    title = "Weather forecast",
                    summary = when {
                        config.weatherUseDevice && config.weatherPlaceLabel.isNotEmpty() ->
                            "Auto-detected: ${config.weatherPlaceLabel}"
                        config.weatherUseDevice -> "Auto-detecting phone location"
                        config.weatherPlaceLabel.isNotEmpty() -> "City: ${config.weatherPlaceLabel}"
                        else -> "Using location estimate (configure in General → Weather)"
                    },
                    onClick = { dev.kb896.aiusage.service.WeatherPoll.nudge() },
                    endActions = {
                        Text(
                            text = "Refresh",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    },
                )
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
                Triple("Bubble", GlassStyle(blur = 10f, refraction = 2.6f, dispersion = 1.6f, intensity = 0.52f, color = 0xFF7DD3FC.toInt(), opaqueness = GlassStyle.DEFAULT_OPAQUENESS, opaqueColor = 0xFF38BDF8.toInt()), 0.35f),
            )
        }
        val activePreset = presets.indexOfFirst { (_, p, presetTint) ->
            kotlin.math.abs(style.blur - p.blur) < 0.5f &&
                kotlin.math.abs(style.refraction - p.refraction) < 0.05f &&
                kotlin.math.abs(style.dispersion - p.dispersion) < 0.05f &&
                kotlin.math.abs(config.clockGlassTint - presetTint) < 0.02f &&
                style.color == p.color &&
                kotlin.math.abs(style.opaqueness - p.opaqueness) < 0.01f &&
                style.opaqueColor == p.opaqueColor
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
                        it.copy(glassStyle = cur.copy(opaqueColor = c or (0xFF shl 24)))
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

    item(key = "glass_elements") {
        MiuixSectionCard(title = "Glass elements") {
            MiuixSwitchRow(
                title = "Clock",
                summary = "Digital digits and analog hands",
                checked = config.glassOnClock,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnClock = on) } },
            )
            MiuixSwitchRow(
                title = "Date & battery",
                summary = "Date, battery icon & percentage, and weather line",
                checked = config.glassOnDateBattery,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnDateBattery = on) } },
            )
            MiuixSwitchRow(
                title = "Notifications",
                summary = "Notification shade bubbles and pop-up banners",
                checked = config.glassOnNotifications,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnNotifications = on) } },
            )
            MiuixSwitchRow(
                title = "Control Center",
                summary = "Quick tiles and brightness slider",
                checked = config.glassOnControlCenter,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnControlCenter = on) } },
            )
            MiuixSwitchRow(
                title = "App Drawer",
                summary = "App Drawer action buttons and sliders",
                checked = config.glassOnPortal,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnPortal = on) } },
            )
            MiuixSwitchRow(
                title = "Widgets",
                summary = "Glass-style rear widget cards",
                checked = config.glassOnWidgets,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnWidgets = on) } },
            )
            MiuixSwitchRow(
                title = "Media & rings",
                summary = "Media transport controls and glass rings",
                checked = config.glassOnMedia,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnMedia = on) } },
            )
            MiuixSwitchRow(
                title = "Lock & live sliders",
                summary = "Unlock slider and Live Activities controls",
                checked = config.glassOnSliders,
                onCheckedChange = { on -> activity.writeConfig { it.copy(glassOnSliders = on) } },
            )
        }
    }

    item(key = "glass_per_clock_info") {
        val keys = remember { listOf(GlassElementKey.CLOCK, GlassElementKey.DATE, GlassElementKey.BATTERY, GlassElementKey.WEATHER_LINE) }
        MiuixSectionCard(title = "Per-element · Clock & info") {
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
                GlassElementKey.LOCK_SLIDER, GlassElementKey.LIVE_ACTIVITIES, GlassElementKey.RECORD_PILL,
            )
        }
        MiuixSectionCard(title = "Per-element · Other") {
            GlassElementOverrideRow(activity, config, GlassElementKey.WIDGETS, "Widgets", config.glassOnWidgets, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.MEDIA_RINGS, "Media & rings", config.glassOnMedia, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.LOCK_SLIDER, "Lock slider", config.glassOnSliders, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.LIVE_ACTIVITIES, "Live Activities", config.glassOnSliders, keys)
            GlassElementOverrideRow(activity, config, GlassElementKey.RECORD_PILL, "Recording pill", config.glassOnControlCenter, keys)
            if (config.glassElements.isNotEmpty()) {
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
    val globalStyle = config.glassStyle ?: GlassStyle.DEFAULT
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

    Column(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = title,
            summary = summary,
            endActions = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (expanded) "Hide" else "Tune",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (ov.custom || expanded) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Switch(
                        checked = groupEnabled && ov.enabled,
                        onCheckedChange = { on ->
                            activity.setGlassPreviewTarget(key)
                            writeOverride { it.copy(enabled = on) }
                        },
                    )
                }
            },
            onClick = {
                expanded = !expanded
                if (expanded) activity.setGlassPreviewTarget(key)
            },
        )

        AnimatedVisibility(
            visible = expanded,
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
                                    style = config.glassStyle ?: GlassStyle.DEFAULT,
                                    tintStrength = config.clockGlassTint,
                                )
                            } else {
                                cur.copy(custom = on)
                            }
                        }
                    },
                )

                if (ov.custom) {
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

// ─── CLOCK TAB ────────────────────────────────────────────────────────────────

private fun LazyListScope.clockTabItems(activity: MainActivity) {
    val config = activity.uiConfigState.value
    val noReadout = true

    item(key = "clock_page") {
        MiuixSectionCard(title = "Clock face") {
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
                    MiuixPillsRow(
                        label = "Style",
                        options = listOf("Digital", "Analog"),
                        selectedIndex = if (config.analogClock) 1 else 0,
                        onSelect = { i ->
                            activity.writeConfig {
                                it.copy(clockFace = if (i == 1) PanelConfig.FACE_ANALOG else PanelConfig.FACE_DIGITAL)
                            }
                        },
                    )
                    AnimatedVisibility(
                        visible = !config.analogClock,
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
                            MiuixPillsRow(
                                label = "Hours",
                                options = listOf("24-hour", "12-hour"),
                                selectedIndex = if (config.twelveHour(DateFormat.is24HourFormat(activity))) 1 else 0,
                                onSelect = { i -> activity.writeConfig { it.copy(clock12h = i == 1) } },
                            )
                        }
                    }
                    MiuixSwitchRow(
                        title = "Seconds",
                        checked = config.clockSeconds,
                        onCheckedChange = { on -> activity.writeConfig { it.copy(clockSeconds = on) } },
                    )
                }
            }
        }
    }

    item(key = "clock_details") {
        MiuixSectionCard(title = "Details & shortcuts") {
            MiuixSwitchWithColorRow(
                title = "Date",
                checked = config.infoDateOn,
                color = config.infoDateTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(infoDate = on) } },
                onPickColor = {
                    activity.openColorPicker(config.infoDateTint) { c ->
                        activity.writeConfig { it.copy(infoDateColor = c) }
                    }
                },
            )
            MiuixSwitchWithColorRow(
                title = "Battery",
                checked = config.infoBatteryOn(noReadout),
                color = config.infoBatteryTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(infoBattery = on) } },
                onPickColor = {
                    activity.openColorPicker(config.infoBatteryTint) { c ->
                        activity.writeConfig { it.copy(infoBatteryColor = c) }
                    }
                },
            )
            MiuixSwitchRow(
                title = "Percentage outside battery",
                checked = config.batteryPercentExternal,
                onCheckedChange = { on -> activity.writeConfig { it.copy(batteryPercentExternal = on) } },
            )
            MiuixSwitchWithColorRow(
                title = "Weather line",
                checked = config.showWeatherLine,
                color = config.weatherTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(showWeatherLine = on) } },
                onPickColor = {
                    activity.openColorPicker(config.weatherTint) { c ->
                        activity.writeConfig { it.copy(weatherColor = c) }
                    }
                },
            )
            MiuixSwitchWithColorRow(
                title = "Camera launch button",
                checked = config.showCameraInfo,
                color = config.cameraInfoTint,
                onCheckedChange = { on -> activity.writeConfig { it.copy(showCameraInfo = on) } },
                onPickColor = {
                    activity.openColorPicker(config.cameraInfoTint) { c ->
                        activity.writeConfig { it.copy(cameraInfoColor = c) }
                    }
                },
            )
        }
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
                            if (!on) LyricsCache(java.io.File(activity.filesDir, "lyrics")).clear()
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

    item(key = "media_colors") {
        AnimatedVisibility(
            visible = config.showMedia,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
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
            val pinnedCount = config.portalApps.size
            val pinnedSummary = when (pinnedCount) {
                0 -> "All apps shown alphabetically"
                1 -> "1 pinned first · all other apps follow"
                else -> "$pinnedCount pinned first · all other apps follow"
            }
            MiuixArrowRow(
                title = "Pinned apps",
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
                title = "Show unlock slider",
                summary = "When off, waking from AOD or double-tap sleep opens the main screen directly",
                checked = !config.skipWakeSlider,
                onCheckedChange = { show -> activity.writeConfig { it.copy(skipWakeSlider = !show) } },
            )
        }
    }

    item(key = "aod_items") {
        AnimatedVisibility(
            visible = config.alwaysOn,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            MiuixSectionCard(title = "Shown in always-on") {
                MiuixSwitchRow(
                    title = "Clock",
                    checked = config.aodClock,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodClock = on) } },
                )
                AnimatedVisibility(
                    visible = config.aodClock,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    MiuixPillsRow(
                        label = "Style",
                        options = listOf("Digital", "Analog"),
                        selectedIndex = if (config.aodAnalogClock) 1 else 0,
                        onSelect = { i ->
                            activity.writeConfig {
                                it.copy(aodClockFace = if (i == 1) PanelConfig.FACE_ANALOG else PanelConfig.FACE_DIGITAL)
                            }
                        },
                    )
                }
                MiuixSwitchRow(
                    title = "Date",
                    checked = config.aodDate,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodDate = on) } },
                )
                MiuixSwitchRow(
                    title = "Battery",
                    checked = config.aodBattery,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodBattery = on) } },
                )
                MiuixSwitchRow(
                    title = "Weather line",
                    checked = config.aodWeather,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodWeather = on) } },
                )
                MiuixSwitchRow(
                    title = "Notification badges",
                    checked = config.aodNotices,
                    onCheckedChange = { on -> activity.writeConfig { it.copy(aodNotices = on) } },
                )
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

@Composable
internal fun MiuixButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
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
                content = content,
            )
        }
    }
}

@Composable
internal fun MiuixSwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SuperSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = title,
        summary = summary,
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
    BasicComponent(
        title = title,
        summary = summary,
        endActions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixColorDot(color = color, onClick = onPickColor)
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                )
            }
        },
        onClick = { onCheckedChange(!checked) },
    )
}

@Composable
internal fun MiuixArrowRow(
    title: String,
    summary: String? = null,
    onClick: () -> Unit,
) {
    SuperArrow(
        title = title,
        summary = summary,
        onClick = onClick,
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
    onClick: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        endActions = {
            MiuixColorDot(color = color, onClick = onClick)
        },
        onClick = onClick,
    )
}

@Composable
internal fun MiuixColorDot(
    color: Int,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(color))
            .border(1.dp, MiuixTheme.colorScheme.dividerLine, CircleShape)
            .clickable(onClick = onClick),
    )
}

@Composable
internal fun MiuixPillsRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    if (options.isEmpty()) return
    val dark = isSystemInDarkTheme()
    val safeIndex = selectedIndex.coerceIn(0, options.size - 1)
    val trackBg = if (dark) Color(0xFF121215) else Color(0xFFECEEF3)
    val pillBg = MiuixTheme.colorScheme.secondary
    val pillBorder = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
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
            Row(modifier = Modifier.fillMaxSize()) {
                options.forEachIndexed { i, title ->
                    val selected = i == safeIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable { onSelect(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = title,
                            fontSize = if (options.size >= 5 || options.any { it.length >= 8 }) 12.5.sp else 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MiuixTheme.colorScheme.onSurface
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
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

@Composable
internal fun MiuixSliderRow(
    label: String,
    valueText: (Float) -> String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    isModified: Boolean = false,
    onReset: (() -> Unit)? = null,
    onChange: ((Float) -> Unit)? = null,
    onChangeFinished: ((Float) -> Unit)? = null,
    onPreviewChange: ((Float) -> Unit)? = null,
) {
    val clamped = value.coerceIn(range.start, range.endInclusive)
    var live by remember { mutableFloatStateOf(clamped) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(clamped) {
        if (!dragging) live = clamped
    }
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
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            AnimatedVisibility(
                visible = isModified && onReset != null,
                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                exit = fadeOut() + scaleOut(targetScale = 0.85f),
            ) {
                Surface(
                    onClick = { onReset?.invoke() },
                    shape = CircleShape,
                    color = MiuixTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(end = 10.dp),
                ) {
                    Text(
                        text = "Reset",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = valueText(live),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.primary,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 48.dp),
            )
        }
        Slider(
            value = live,
            onValueChange = { next ->
                dragging = true
                live = next
                onPreviewChange?.invoke(next)
            },
            valueRange = range,
            onValueChangeFinished = {
                dragging = false
                (onChangeFinished ?: onChange)?.invoke(live)
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
