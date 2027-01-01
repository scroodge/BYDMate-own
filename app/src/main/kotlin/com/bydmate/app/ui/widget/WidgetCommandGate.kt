package com.bydmate.app.ui.widget

import androidx.compose.runtime.mutableStateOf

/** Main-thread command lifetime; popup visibility cannot release this gate. */
internal class WidgetCommandGate {
    private val pendingState = mutableStateOf(false)
    val pending: Boolean get() = pendingState.value
    var revision: Long = 0
        private set

    fun begin(): Long? {
        if (pending) return null
        pendingState.value = true
        return ++revision
    }

    fun finish(token: Long): Boolean {
        if (!pending || token != revision) return false
        pendingState.value = false
        return true
    }

    fun cancelScope() {
        revision++
        pendingState.value = false
    }

    fun canApplyRead(token: Long): Boolean = !pending && token == revision
}
