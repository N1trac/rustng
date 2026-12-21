package com.v2ray.ang.ui.main

sealed interface StartIssue {
    data object Timeout : StartIssue
    data object Permission : StartIssue
    data class Failed(val detail: String?) : StartIssue
}

internal val MainUiState.canRetryStart: Boolean
    get() = startIssue != null && !connecting && !isRunning && !selectedGuid.isNullOrBlank()

internal fun MainUiState.withSelection(guid: String?) =
    if (guid == selectedGuid) this else copy(selectedGuid = guid, startIssue = null, connecting = false)

internal fun MainUiState.beginStart() = copy(connecting = !isRunning, startIssue = null)

internal fun MainUiState.expireStart(guid: String?) =
    if (!connecting || isRunning || selectedGuid != guid) this
    else copy(connecting = false, startIssue = StartIssue.Timeout)

// Preserve an explanation across the stop callback that can follow a failed start.
internal fun MainUiState.serviceResult(running: Boolean, issue: StartIssue? = null) = copy(
    isRunning = running,
    connecting = false,
    startIssue = if (running) null else issue ?: startIssue,
)
