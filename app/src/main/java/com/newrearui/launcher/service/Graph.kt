package com.newrearui.launcher.service

import android.content.Context
import com.newrearui.launcher.data.PanelRepository
import com.newrearui.launcher.data.WeatherApi
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.rear.DpiEdits
import com.newrearui.launcher.rear.ShizukuBridge
import com.newrearui.launcher.ui.PortalGuide
import okhttp3.OkHttpClient

/**
 * Hand-rolled singleton graph — the app is far too small for a DI framework.
 *
 * Constructed from whatever Context first calls [of]; only `context.applicationContext`
 * is ever retained (by [bridge]), so it makes no difference whether the
 * first caller passes an Activity or the Service itself — nothing here can leak one.
 */
class Graph private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val http = OkHttpClient()
    val weatherApi = WeatherApi(http)
    val repository = PanelRepository()
    val bridge = ShizukuBridge(appContext).also { b ->
        // the onboarding decides whether the panel may be placed at all (Setup.panelAllowed)
        b.gate = { status -> com.newrearui.launcher.ui.Setup.panelAllowed(appContext, status) }
        // An app's DPI set on the back: saved as the front's own rows save it, and the
        // payload pushed, so the shell sees its value come back (DpiEdits).
        b.onPortalDpi = { pkg, dpi ->
            val next = ConfigStore(appContext).update { config ->
                config.copy(portalDpi = DpiEdits.applied(config.portalDpi, pkg, dpi))
            }
            if (!b.calibrating) b.update(WeatherPoll.payload(repository.state.value, next))
        }
        // "Keep right of the cameras" switched on the back, for the guest whichever way it got
        // there.
        b.onPortalConfined = { pkg, on ->
            val next = ConfigStore(appContext).update { config ->
                config.copy(portalConfined = if (on) config.portalConfined + pkg else config.portalConfined - pkg)
            }
            if (!b.calibrating) b.update(WeatherPoll.payload(repository.state.value, next))
        }
        // An app's width set on the back: saved as its DPI is, pinned or not.
        b.onPortalWidth = { pkg, width ->
            val next = ConfigStore(appContext).update { config ->
                config.copy(portalWidth = if (width <= 0) config.portalWidth - pkg else config.portalWidth + (pkg to width))
            }
            if (!b.calibrating) b.update(WeatherPoll.payload(repository.state.value, next))
        }
        b.onPortalRotation = { pkg, turns ->
            val next = ConfigStore(appContext).update { config ->
                config.copy(portalRotation = if (turns == 0) config.portalRotation - pkg else config.portalRotation + (pkg to turns))
            }
            if (!b.calibrating) b.update(WeatherPoll.payload(repository.state.value, next))
        }
        // An app pinned or unpinned on the back's quick-app sidebar: the same edit the front's
        // picker makes, so the front's list and the sidebar agree.
        b.onPortalPinned = { pkg, pinned ->
            val next = ConfigStore(appContext).update { config ->
                val apps = com.newrearui.launcher.data.PortalApps.pinned(config.portalApps, pkg, pinned)
                if (apps == config.portalApps) {
                    config
                } else if (pinned) {
                    config.copy(portalApps = apps)
                } else {
                    config.copy(
                        portalApps = apps,
                        portalDpi = config.portalDpi - pkg,
                        portalRotation = config.portalRotation - pkg,
                        portalWidth = config.portalWidth - pkg,
                        portalConfined = config.portalConfined - pkg,
                    )
                }
            }
            if (!b.calibrating) b.update(WeatherPoll.payload(repository.state.value, next))
        }
        // The sheet opened on the back: the Portal tab's last step ticks. The front's alone —
        // nothing on the back reads it, so no payload goes.
        b.onPortalOpened = {
            ConfigStore(appContext).update { config ->
                if (!config.portalSheetSeen) PortalGuide.settled(config.copy(portalSheetSeen = true)) else config
            }
        }
    }

    companion object {
        @Volatile private var instance: Graph? = null
        fun of(context: Context): Graph =
            instance ?: synchronized(this) { instance ?: Graph(context).also { instance = it } }
    }
}
