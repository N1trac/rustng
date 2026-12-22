package com.v2ray.ang.ui.main

sealed interface StartIssue {
    data object Timeout : StartIssue
    data object Permission : StartIssue
    data class Failed(val detail: String?) : StartIssue
}

internal val MainUiState.canRetryStart: Boolean
    get() = startIssue != null && !connecting && !isRunning && !selectedGuid.isNullOrBlank()

internal fun MainUiState.withSelection(guid: String?, bulkTesting: Boolean = false): MainUiState {
    if (guid == selectedGuid) return this
    return copy(
        selectedGuid = guid, startIssue = null, connecting = false,
        serverName = "", serverDetails = "", activeSubscriptionId = null,
        isTesting = bulkTesting,
        status = when {
            bulkTesting -> if (status is MainStatus.TestProgress) status else MainStatus.Testing
            isRunning -> MainStatus.Connected
            else -> MainStatus.Disconnected
        }
    )
}

internal fun MainUiState.beginStart(accepted: Boolean = true) = copy(
    connecting = accepted && !isRunning,
    startIssue = if (accepted || isRunning) null else StartIssue.Failed(null)
)

internal fun MainUiState.expireStart(guid: String?) =
    if (!connecting || isRunning || selectedGuid != guid) this
    else copy(connecting = false, startIssue = StartIssue.Timeout)

// Preserve an explanation across the stop callback that can follow a failed start.
internal fun MainUiState.serviceResult(running: Boolean, issue: StartIssue? = null) = copy(
    isRunning = running,
    connecting = false,
    startIssue = if (running) null else issue ?: startIssue,
)
