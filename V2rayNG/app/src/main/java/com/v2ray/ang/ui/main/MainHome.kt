package com.v2ray.ang.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.extension.toSpeedString
import com.v2ray.ang.extension.toTrafficString

@Composable
internal fun MainHome(
    state: MainUiState,
    model: MainViewModel,
    onAction: (MainAction) -> Unit,
    openProfiles: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val stats = if (state.isRunning) {
        val sample by model.dashboard.collectAsStateWithLifecycle()
        sample
    } else DashboardStats()
    val statusText = stringResource(when {
        state.isRunning -> R.string.dashboard_on
        state.connecting -> R.string.dashboard_connecting
        else -> R.string.dashboard_off
    })
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val diameter = (maxHeight * 0.36f).coerceIn(156.dp, 246.dp).coerceAtMost(maxWidth * 0.76f)
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxHeight().fillMaxWidth()
                .verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold)
            Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
                val accent by animateColorAsState(
                    if (state.isRunning) colors.primary else colors.primaryContainer, label = "power"
                )
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.minDimension / 2
                    drawCircle(colors.primary.copy(alpha = 0.07f), radius * 0.9f)
                    repeat(60) { index ->
                        rotate(index * 6f) {
                            val major = index % 5 == 0
                            drawLine(
                                if (state.isRunning && index <= stats.seconds % 60) colors.primary
                                else colors.outlineVariant,
                                Offset(center.x, center.y - radius * 0.98f),
                                Offset(center.x, center.y - radius * if (major) 0.9f else 0.94f),
                                2.dp.toPx(), StrokeCap.Round
                            )
                        }
                    }
                }
                if (state.connecting) CircularProgressIndicator(Modifier.fillMaxSize(0.84f), strokeWidth = 3.dp)
                Surface(
                    onClick = {
                        if (!state.isRunning && state.selectedGuid.isNullOrBlank()) openProfiles()
                        else onAction(MainAction.ToggleService)
                    },
                    enabled = !state.connecting,
                    shape = CircleShape,
                    color = accent,
                    shadowElevation = if (state.isRunning) 5.dp else 1.dp,
                    modifier = Modifier.fillMaxSize(0.74f).semantics { stateDescription = statusText }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_dashboard_power),
                            stringResource(when {
                                state.isRunning -> R.string.acc_stop
                                state.selectedGuid.isNullOrBlank() -> R.string.title_file_chooser
                                else -> R.string.acc_start
                            }),
                            Modifier.fillMaxSize(0.45f),
                            tint = if (state.isRunning) colors.onPrimary else colors.onPrimaryContainer)
                    }
                }
            }
            Text(statusText, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                color = if (state.isRunning) colors.primary else colors.onSurface)
            Row(
                Modifier.background(colors.surfaceContainerHigh, CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_dashboard_clock), stringResource(R.string.dashboard_duration),
                    Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                Text(stats.timer, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TrafficCard(Modifier.weight(1f).fillMaxHeight(), true, stats.download, stats.received)
                TrafficCard(Modifier.weight(1f).fillMaxHeight(), false, stats.upload, stats.sent)
            }
            Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(26.dp)) {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                .clickable(role = Role.Button, onClick = openProfiles).padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(painterResource(R.drawable.ic_dashboard_globe), null,
                                Modifier.size(40.dp).background(colors.secondaryContainer, CircleShape).padding(9.dp),
                                tint = colors.onSecondaryContainer)
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.title_server), style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant)
                                Text(state.serverName.ifBlank { stringResource(R.string.title_file_chooser) },
                                    style = MaterialTheme.typography.titleSmall, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                        val delay = (state.status as? MainStatus.ConnectionTest)?.result?.delayMillis
                        FilledTonalButton(
                            onClick = { onAction(MainAction.TestCurrentServer) },
                            enabled = state.isRunning && !state.isTesting,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.widthIn(max = 132.dp)
                        ) {
                            Icon(painterResource(R.drawable.ic_dashboard_signal), stringResource(R.string.connection_test_pending),
                                Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (delay != null && delay >= 0) stringResource(R.string.server_test_delay_value, delay)
                                else stringResource(R.string.dashboard_ping), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (state.status !is MainStatus.Disconnected && state.status !is MainStatus.Connected) {
                        Text(model.formatStatus(state.status), Modifier.padding(8.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficCard(modifier: Modifier, incoming: Boolean, speed: Long?, total: Long?) {
    val colors = MaterialTheme.colorScheme
    val tint = if (incoming) colors.primary else colors.tertiary
    Surface(modifier, shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerLow) {
        Column(Modifier.padding(15.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_dashboard_transfer), null,
                    Modifier.size(22.dp).rotate(if (incoming) 0f else 180f)
                        .background(tint.copy(alpha = 0.12f), CircleShape).padding(3.dp), tint = tint)
                Text(stringResource(if (incoming) R.string.dashboard_download else R.string.dashboard_upload),
                    style = MaterialTheme.typography.labelLarge, color = tint)
            }
            Text(speed?.toSpeedString() ?: "—", style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold)
            Text(stringResource(if (incoming) R.string.dashboard_received else R.string.dashboard_sent) +
                "  " + (total?.toTrafficString() ?: "—"), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
    }
}
