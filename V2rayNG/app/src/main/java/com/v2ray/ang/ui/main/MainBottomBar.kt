package com.v2ray.ang.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R

internal enum class MainTab(val label: Int, val icon: Int) {
    Home(R.string.dashboard_home, R.drawable.ic_dashboard_home),
    Subscriptions(R.string.dashboard_subscriptions, R.drawable.ic_subscriptions_24dp),
    Settings(R.string.title_settings, R.drawable.ic_settings_24dp)
}

@Composable
internal fun MainBottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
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
            Row(Modifier.selectableGroup().padding(horizontal = 7.dp, vertical = 6.dp)) {
                MainTab.entries.forEach { tab ->
                    val active = tab == current
                    val indicator by animateColorAsState(
                        if (active) colors.primaryContainer else Color.Transparent, label = "indicator"
                    )
                    Column(
                        Modifier.weight(1f).clip(CircleShape)
                            .selectable(active, role = Role.Tab, onClick = { onSelect(tab) })
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(Modifier.size(54.dp, 30.dp).background(indicator, CircleShape), Alignment.Center) {
                            Icon(painterResource(tab.icon), null, Modifier.size(22.dp),
                                tint = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant)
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
