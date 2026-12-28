package com.newrearui.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PortalGrid
import com.newrearui.launcher.rear.PanelType
import com.newrearui.launcher.rear.PortalSheet
import com.newrearui.launcher.rear.PortalSheetPainter
import com.newrearui.launcher.rear.RearGeometry
import com.newrearui.launcher.rear.SheetTint
import com.newrearui.launcher.rear.ShellOverlay

/**
 * The App Portal's sheet as the back shows it, over the preview's panel while the Portal
 * tab is chosen (PanelPreviewView.portal): the sheet's dim, the pinned apps fully open on
 * their first page, and the portal border over them.
 *
 * DRAWN BY THE SHELL'S OWN CODE — PortalSheetPainter for the sheet, PortalFrame's Renderer
 * for the border — for the reason PanelPreviewView holds a real RearDialView: a second
 * drawing of it would drift. The blur under it is the preview's (a RenderEffect on the
 * panel), as SurfaceFlinger's is under the shell's layer.
 *
 * No guest: the front has none to show, so no buttons and no slider. The border animates
 * as the frame does on the back, a frame at a time while it is shown.
 *
 * Laid out at the panel's 904x572 and scaled with it; everything is in panel pixels. It
 * draws on the main thread, as the preview's panel does — the painters there share Glass's
 * shaders one at a time.
 */
internal class PortalSheetPreview(context: Context) : View(context) {

    /** The panel's config: the grid, the names, the theme, the font, the glass, the border and its colour. */
    var config: PanelConfig = PanelConfig.DEFAULT
        set(value) {
            val domeTurnOff = field.portalDome && !value.portalDome
            field = value
            painter.theme = value.theme
            painter.palette = value.materialYouColors
            painter.glassStyle = value.glassStyle
            painter.glassEnabled = value.glassOnPortal
            painter.elementOverrides = value.glassElements
            painter.ink = value.portalTextColor
            painter.appNameInk = value.portalAppNameColor
            painter.face = PanelType.face(resources, value.theme, value.font)
            painter.domeScale = value.domeScale
            if (domeTurnOff) {
                draggingDome = false
                domePose = com.newrearui.launcher.rear.PortalDome.Pose(0f, 0f)
            }
            invalidate()
        }

    private var domePose = com.newrearui.launcher.rear.PortalDome.Pose(0f, 0f)
    private var draggingDome = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    /** When true, renders the guest action buttons (Panel/Front/Close) and DPI/Width sliders in preview. */
    var showGuestControls: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            laid = null
            invalidate()
        }

    /** How far open, 0 shut to 1 open, as the back's sheet is under the finger or settling (PanelPreviewView.portal). */
    var progress = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var labels: List<String> = emptyList()
    private var icons: List<Bitmap?> = emptyList()
    private var pinnedCount = 0

    /** The pinned apps as the back has them (PortalAppsLoader.shown), in grid order. */
    fun apps(labels: List<String>, icons: List<Bitmap?>, pinnedCount: Int) {
        val pinned = pinnedCount.coerceIn(0, labels.size)
        if (this.labels.size != labels.size || this.pinnedCount != pinned) laid = null
        this.labels = labels
        this.icons = icons
        this.pinnedCount = pinned
        invalidate()
    }

    private val painter = PortalSheetPainter(config.theme, PanelType.face(resources, config.theme, config.font)).apply {
        palette = config.materialYouColors
        glassStyle = config.glassStyle
        ink = config.portalTextColor
        appNameInk = config.portalAppNameColor
        // As the shell's: no picture behind to react to, so clear glass over a middling ground.
        paneTint = { SheetTint.of(config.theme.isGlass, config.glassStyle) }
    }
    /** This phone's rear in panel units: where its lenses end for the sheet. */
    private val rear = RearGeometry.of(context).inPanelUnits()
    private val dim = Paint().apply { color = ShellOverlay.dimColor(1f) }

    /** The last layout and what it was made for, so a frame of the border does not lay the sheet out again. */
    private var laid: PortalSheet.Layout? = null
    private val sampleDpi = PortalSheetPainter.SliderLook(0.45f, "380 dpi")
    private val sampleWidth = PortalSheetPainter.SliderLook(0.6f, "Compact")

    override fun onDraw(canvas: Canvas) {
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        // The dim comes in with the sheet, as the back's (ShellOverlay.dimColor).
        val dimAlpha = dim.alpha
        dim.alpha = Math.round(dimAlpha * progress)
        canvas.drawRect(0f, 0f, w, h, dim)
        dim.alpha = dimAlpha
        val layout = laid ?: PortalSheet.layout(
            PortalGrid.R3C3, labels.size,
            guestOnTop = if (showGuestControls) true else null,
            lensRight = rear.cutoutPx.toFloat(),
            pinnedCount = pinnedCount,
        ).also { laid = it }
        painter.dome = if (config.portalDome) domePose else null
        painter.domeScale = config.domeScale
        painter.draw(
            canvas,
            progress = progress,
            scroll = if (showGuestControls) PortalSheet.STRIP else 0f,
            layout = layout,
            page = 0f,
            icons = icons,
            labels = labels,
            guestOnTop = showGuestControls,
            slider = if (showGuestControls) sampleDpi else null,
            names = config.portalAppNames,
            width = if (showGuestControls) sampleWidth else null,
        )
        if (painter.isNamesAnimating) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!config.portalDome || progress < 0.5f || width <= 0 || height <= 0) return false
        val px = event.x * Panel.WIDTH / width.toFloat()
        val py = event.y * Panel.HEIGHT / height.toFloat()
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                draggingDome = true
                lastTouchX = px
                lastTouchY = py
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> if (draggingDome) {
                domePose = com.newrearui.launcher.rear.PortalDome.Pose(
                    domePose.x - (px - lastTouchX),
                    domePose.y - (py - lastTouchY),
                )
                lastTouchX = px
                lastTouchY = py
                invalidate()
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                draggingDome = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return false
    }
}
