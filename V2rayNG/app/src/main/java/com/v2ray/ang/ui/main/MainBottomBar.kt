package com.v2ray.ang.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.v2ray.ang.R

internal enum class MainTab(val label: Int, val icon: Int) {
    Home(R.string.dashboard_home, R.drawable.ic_dashboard_home),
    Subscriptions(R.string.dashboard_subscriptions, R.drawable.ic_subscriptions_24dp),
    Settings(R.string.title_settings, R.drawable.ic_settings_24dp)
}

@Composable
internal fun MainBottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val position = animateFloatAsState(
        targetValue = current.ordinal.toFloat(),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 520f),
        label = "Active tab position"
    )
    Box(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 344.dp).fillMaxWidth(0.86f),
            shape = CircleShape,
            shadowElevation = 6.dp,
            color = colors.surfaceContainer
        ) {
            Row(Modifier.selectableGroup().padding(horizontal = 7.dp, vertical = 6.dp).drawBehind {
                val slot = size.width / MainTab.entries.size
                val center = (position.value + 0.5f) * slot
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
                val width = minOf(slot, 54.dp.toPx())
                drawRoundRect(
                    color = colors.primaryContainer,
                    topLeft = Offset(x - width / 2f, 3.dp.toPx()),
                    size = Size(width, 30.dp.toPx()),
                    cornerRadius = CornerRadius(15.dp.toPx())
                )
            }) {
                MainTab.entries.forEach { tab ->
                    val active = tab == current
                    val tint by animateColorAsState(
                        if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        animationSpec = tween(180), label = "Tab icon tint"
                    )
                    val scale = animateFloatAsState(
                        if (active) 1.08f else 0.96f,
                        animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f), label = "Tab icon size"
                    )
                    Column(
                        Modifier.weight(1f).clip(CircleShape)
                            .selectable(active, role = Role.Tab, onClick = { onSelect(tab) })
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(Modifier.size(54.dp, 30.dp), Alignment.Center) {
                            Icon(painterResource(tab.icon), null, Modifier.size(22.dp).graphicsLayer {
                                scaleX = scale.value
                                scaleY = scale.value
                            }, tint = tint)
                        }
                        Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) colors.primary else colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
