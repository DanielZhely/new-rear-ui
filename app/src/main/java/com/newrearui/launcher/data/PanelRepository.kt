package com.newrearui.launcher.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local panel state. Weather, media and widgets have their own device data sources. */
class PanelRepository {
    private val mutableState = MutableStateFlow(PanelState.EMPTY)
    val state = mutableState.asStateFlow()
    @Volatile var onFetchCompleted: (() -> Unit)? = null

    /** Keep the timestamp when upgrading, while dropping obsolete account data. */
    fun restore(cached: PanelState) {
        mutableState.value = PanelState(cached.fetchedAt)
    }

    fun refresh() {
        mutableState.value = PanelState(System.currentTimeMillis())
        onFetchCompleted?.invoke()
    }
}
