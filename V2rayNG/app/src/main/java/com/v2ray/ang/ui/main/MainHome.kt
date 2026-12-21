package com.v2ray.ang.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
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
    onNavigate: (MainDestination) -> Unit,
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
        val diameter = (maxHeight * 0.30f).coerceIn(148.dp, 220.dp).coerceAtMost(maxWidth * 0.72f)
        val scannerHeight = 56.dp
        if (colors.background != Color.Black) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                colors.secondaryContainer.copy(alpha = 0.38f), Color.Transparent, Color.Transparent
            ))))
        }
        FilledTonalIconButton(
            onClick = { onAction(MainAction.ImportQRcode) },
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 12.dp)
        ) {
            Icon(painterResource(R.drawable.ic_scan_24dp), stringResource(R.string.menu_item_import_config_qrcode))
        }
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxHeight().fillMaxWidth()
                .padding(top = scannerHeight)
                .verticalScroll(rememberScrollState()).heightIn(min = (maxHeight - scannerHeight).coerceAtLeast(0.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
        ) {
            Box(Modifier.fillMaxWidth().height(diameter), contentAlignment = Alignment.Center) {
                SakuraSky(Modifier.fillMaxSize())
                Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val buttonScale = animateFloatAsState(
                        targetValue = when {
                            pressed -> 0.91f
                            state.connecting -> 0.95f
                            state.isRunning -> 1f
                            else -> 0.98f
                        },
                        animationSpec = spring(dampingRatio = 0.63f, stiffness = 520f),
                        label = "Power button press"
                    )
                    // Initial composition of an already active connection must not replay the pulse.
                    val pulse = remember { Animatable(if (state.isRunning) 1f else 0f) }
                    LaunchedEffect(state.isRunning) {
                        if (!state.isRunning) pulse.snapTo(0f)
                        else if (pulse.value < 1f) pulse.animateTo(1f, tween(720))
                    }
                    val accent by animateColorAsState(
                        if (state.isRunning) colors.primary else colors.primaryContainer,
                        animationSpec = tween(260), label = "power"
                    )
                    val powerTint by animateColorAsState(
                        if (state.isRunning) colors.onPrimary else colors.onPrimaryContainer,
                        animationSpec = tween(260), label = "Power icon"
                    )
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = size.minDimension / 2
                        drawCircle(colors.primary.copy(alpha = 0.07f), radius * 0.9f)
                        if (state.isRunning && pulse.value < 1f) {
                            drawCircle(
                                colors.primary.copy(alpha = 0.42f * (1f - pulse.value)),
                                radius * (0.74f + 0.24f * pulse.value),
                                style = Stroke(5.dp.toPx() * (1f - pulse.value) + 1.dp.toPx())
                            )
                        }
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
                        interactionSource = interaction,
                        shape = CircleShape,
                        color = accent,
                        shadowElevation = if (state.isRunning) 5.dp else 1.dp,
                        modifier = Modifier.fillMaxSize(0.74f).graphicsLayer {
                            scaleX = buttonScale.value
                            scaleY = buttonScale.value
                        }.semantics { stateDescription = statusText }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            val face = when {
                                state.isRunning -> R.drawable.sakura_awake
                                state.connecting -> R.drawable.sakura_wink
                                else -> R.drawable.rustng_mark
                            }
                            Crossfade(face, animationSpec = tween(220), label = "Mascot") { drawable ->
                                Image(painterResource(drawable), null,
                                    Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = 1.28f
                                        scaleY = 1.28f
                                        translationY = -size.height * 0.075f
                                    })
                            }
                            Icon(painterResource(R.drawable.ic_dashboard_power),
                                stringResource(when {
                                    state.isRunning -> R.string.acc_stop
                                    state.selectedGuid.isNullOrBlank() -> R.string.rust_choose
                                    else -> R.string.acc_start
                                }),
                                Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).fillMaxSize(0.20f),
                                tint = powerTint)
                        }
                    }
                }
            }
            if (state.canRetryStart) {
                state.startIssue?.let { issue ->
                    StartupMessage(issue) { onAction(MainAction.RetryStart) }
                }
            }
            Crossfade(statusText, animationSpec = tween(180), label = "Connection status") { text ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                        color = if (state.isRunning) colors.primary else colors.onSurface)
                }
            }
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
                TrafficCard(Modifier.weight(1f).fillMaxHeight(), true, stats.download, stats.received, stats.downloads)
                TrafficCard(Modifier.weight(1f).fillMaxHeight(), false, stats.upload, stats.sent, stats.uploads)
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
                                Text(state.serverDetails.ifBlank { stringResource(R.string.title_server) },
                                    style = MaterialTheme.typography.labelMedium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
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
                    state.groups.firstOrNull { it.id == state.activeSubscriptionId }?.usageInfo?.let { info ->
                        if (info.total > 0 || info.expire > 0 || info.used > 0) {
                            val usage = remember(info) { buildSubscriptionInfoUiModel(info, System.currentTimeMillis()) }
                            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SubscriptionStatsRow(usage)
                                usage.trafficFraction?.let { fraction ->
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = if (usage.trafficLow) colors.error else colors.primary
                                    )
                                }
                            }
                        }
                    }
                    if (state.status !is MainStatus.Disconnected && state.status !is MainStatus.Connected) {
                        Text(model.formatStatus(state.status), Modifier.padding(8.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (destination in listOf(MainDestination.Routing, MainDestination.PerAppProxy)) {
                    Surface(
                        onClick = { onNavigate(destination) },
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 54.dp),
                        color = colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(painterResource(destination.iconRes), null, Modifier.size(20.dp), tint = colors.primary)
                            Text(stringResource(destination.labelRes), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficCard(modifier: Modifier, incoming: Boolean, speed: Long?, total: Long?, history: List<Long>) {
    val colors = MaterialTheme.colorScheme
    val tint = if (incoming) colors.primary else colors.secondary
    Surface(modifier, shape = RoundedCornerShape(26.dp), color = lerp(
        colors.surfaceContainerLow, if (incoming) colors.primaryContainer else colors.secondaryContainer, 0.36f
    )) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_dashboard_transfer), null,
                    Modifier.size(22.dp).rotate(if (incoming) 0f else 180f)
                        .background(tint.copy(alpha = 0.12f), CircleShape).padding(3.dp), tint = tint)
                Text(stringResource(if (incoming) R.string.dashboard_download else R.string.dashboard_upload),
                    style = MaterialTheme.typography.labelLarge, color = tint)
            }
            Text(speed?.toSpeedString() ?: "—", style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold)
            val peak = history.maxOrNull()
            TrafficGraph(history, peak, tint)
            Text(stringResource(R.string.dashboard_peak, peak?.toSpeedString() ?: "—"),
                style = MaterialTheme.typography.bodySmall, color = tint)
            Text(stringResource(if (incoming) R.string.dashboard_received else R.string.dashboard_sent) +
                "  " + (total?.toTrafficString() ?: "—"), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun TrafficGraph(history: List<Long>, peak: Long?, tint: Color) {
    val scroll = remember(history) { Animatable(if (history.size > 1) 0f else 1f) }
    LaunchedEffect(scroll) {
        if (scroll.value < 1f) scroll.animateTo(1f, tween(340))
    }
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val bottom = size.height - 2.dp.toPx()
        val step = size.width / (HISTORY_SIZE - 1)
        drawLine(tint.copy(alpha = 0.24f), Offset(0f, bottom), Offset(size.width, bottom), 1.dp.toPx())
        if (history.isEmpty()) return@Canvas
        val scale = (peak ?: 0L).coerceAtLeast(1L).toFloat()
        val progress = scroll.value
        val start = size.width - (history.size - 2 + progress) * step
        val line = Path()
        var endY = bottom
        history.forEachIndexed { index, value ->
            val y = bottom - (bottom - 3.dp.toPx()) * (value / scale)
            if (index == history.lastIndex && index > 0) {
                endY += (y - endY) * progress
                line.lineTo(size.width, endY)
            } else {
                endY = y
                if (index == 0) line.moveTo(start, endY) else line.lineTo(start + index * step, endY)
            }
        }
        drawPath(line, tint, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        line.lineTo(size.width, bottom)
        line.lineTo(start, bottom)
        line.close()
        drawPath(line, Brush.verticalGradient(listOf(tint.copy(alpha = 0.30f), Color.Transparent)))
        drawCircle(tint, 2.5.dp.toPx(), Offset(size.width, endY))
    }
}

@Composable
private fun SakuraSky(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier) {
        // Keep the decorative petals outside the clock and its connection pulse.
        val margin = (size.width - size.height) / 2f
        if (margin < 32.dp.toPx()) return@Canvas
        fun sparkle(x: Float, y: Float, radius: Float) {
            val center = Offset(x, y * size.height)
            val path = Path().apply {
                moveTo(x, center.y - radius)
                quadraticTo(x, center.y, x + radius * 0.72f, center.y)
                quadraticTo(x, center.y, x, center.y + radius)
                quadraticTo(x, center.y, x - radius * 0.72f, center.y)
                quadraticTo(x, center.y, x, center.y - radius)
                close()
            }
            drawPath(path, colors.primary.copy(alpha = 0.55f))
        }
        sparkle(margin * 0.64f, 0.28f, 10.dp.toPx())
        sparkle(margin * 0.35f, 0.37f, 4.dp.toPx())
        sparkle(size.width - margin * 0.58f, 0.7f, 8.dp.toPx())
        val petal = Path().apply {
            val r = 9.dp.toPx()
            moveTo(0f, r)
            cubicTo(-r, 0f, -r, -r, 0f, -r * 0.55f)
            cubicTo(r * 0.7f, -r, r, 0f, 0f, r)
        }
        fun flower(x: Float, y: Float, angle: Float) {
            val pivot = Offset(x, size.height * y)
            rotate(angle, pivot) {
                petal.translate(pivot)
                drawPath(petal, colors.secondary.copy(alpha = 0.42f))
                petal.translate(-pivot)
            }
        }
        flower(margin * 0.49f, 0.76f, 50f)
        flower(size.width - margin * 0.38f, 0.23f, -44f)
        flower(size.width - margin * 0.71f, 0.36f, 18f)
    }
}

@Composable
private fun StartupMessage(issue: StartIssue, retry: () -> Unit) {
    val message = when (issue) {
        StartIssue.Timeout -> stringResource(R.string.dashboard_start_timeout)
        StartIssue.Permission -> stringResource(R.string.dashboard_permission_required)
        is StartIssue.Failed -> issue.detail ?: stringResource(R.string.toast_services_failure)
    }
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(onClick = retry, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.dashboard_retry))
            }
        }
    }
}
