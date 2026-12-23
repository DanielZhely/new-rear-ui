package com.newrearui.launcher.data

/** Body-text policy shared by notification production and both rear renderers. */
internal object NoticePrivacy {
    fun allowsBody(config: PanelConfig, pkg: String): Boolean =
        config.showNotificationText && pkg !in config.privateNotificationPackages
}
