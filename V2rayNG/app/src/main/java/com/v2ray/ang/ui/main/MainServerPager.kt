package com.v2ray.ang.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.ui.compose.reorderableDragHandle
import com.v2ray.ang.ui.compose.verticalScrollbar
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.abs

@Composable
fun GroupPagerPage(
    groupId: String,
    mainViewModel: MainViewModel,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    doubleColumnDisplay: Boolean,
    searchQuery: String,
    lazyListStates: MutableMap<String, LazyListState>,
    lazyGridStates: MutableMap<String, LazyGridState>,
    onSelectServer: (String) -> Unit,
    onEditServer: (String, ProfileItem) -> Unit,
    onShareServer: (String, ProfileItem) -> Unit,
    onMoreServer: (String, ProfileItem) -> Unit,
    onRemoveServer: (String, String) -> Unit,
    usageInfo: SubscriptionUsageInfo?,
    groupTitle: String,
    onOpenLink: (String) -> Unit,
    contentPadding: PaddingValues
) {
    val rowsFlow = remember(groupId, mainViewModel) { mainViewModel.visibleServers(groupId) }
    val visible by rowsFlow.collectAsStateWithLifecycle(initialValue = null)
    val groupState = visible ?: return
    val display = groupState.display
    val canReorder = groupId.isNotEmpty() && searchQuery.isEmpty() &&
        display.order == ServerOrder.Manual && !display.compact
    val actions = remember(
        onSelectServer,
        onEditServer,
        onShareServer,
        onMoreServer,
        onRemoveServer,
    ) {
        ServerRowActions(
            favorite = { mainViewModel.onAction(MainAction.ToggleFavorite(it)) },
            select = onSelectServer,
            edit = onEditServer,
            share = onShareServer,
            more = onMoreServer,
            remove = onRemoveServer,
        )
    }
    // The box floats over the list (the list scrolls underneath it), so the list is padded by the box height.
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    var infoHeightPx by remember { mutableIntStateOf(0) }
    val listPadding = if (usageInfo == null) {
        contentPadding
    } else {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = contentPadding.calculateTopPadding() + with(density) { infoHeightPx.toDp() },
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = contentPadding.calculateBottomPadding()
        )
    }

    Box(Modifier.fillMaxSize()) {
        if (groupState.rows.isEmpty()) {
            Text(stringResource(if (searchQuery.isBlank()) R.string.dashboard_empty else R.string.rust_none), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
        }
        ServerListPage(
            rows = groupState.rows,
            display = display,
            selectedGuid = selectedGuid,
            locateTarget = locateTarget?.takeIf { it.groupId == groupId },
            canReorder = canReorder,
            doubleColumnDisplay = doubleColumnDisplay,
            groupId = groupId,
            lazyListStates = lazyListStates,
            lazyGridStates = lazyGridStates,
            actions = actions,
            onLocateHandled = { mainViewModel.onAction(MainAction.LocateHandled) },
            onMoveServer = { fromIndex, toIndex ->
                mainViewModel.moveServer(groupId, fromIndex, toIndex)
            },
            contentPadding = listPadding
        )
        if (usageInfo != null) {
            SubscriptionInfoCard(
                info = usageInfo,
                fallbackTitle = groupTitle,
                onOpenLink = onOpenLink,
                onRefresh = { mainViewModel.onAction(MainAction.UpdateGroupSubscription(groupId)) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .onSizeChanged { infoHeightPx = it.height }
            )
        }
    }
}

private class ServerRowActions(
    val favorite: (String) -> Unit,
    val select: (String) -> Unit,
    val edit: (String, ProfileItem) -> Unit,
    val share: (String, ProfileItem) -> Unit,
    val more: (String, ProfileItem) -> Unit,
    val remove: (String, String) -> Unit,
)

@Composable
private fun ServerListPage(
    display: ServerDisplay,
    rows: List<ServerRowUiModel>,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    canReorder: Boolean,
    doubleColumnDisplay: Boolean,
    groupId: String,
    lazyListStates: MutableMap<String, LazyListState>,
    lazyGridStates: MutableMap<String, LazyGridState>,
    actions: ServerRowActions,
    onLocateHandled: () -> Unit,
    onMoveServer: (Int, Int) -> Unit,
    contentPadding: PaddingValues
) {
    if (doubleColumnDisplay && !display.compact) {
        val gridState = remember(groupId) {
            lazyGridStates.getOrPut(groupId) { LazyGridState() }
        }
        val reorderableGridState = if (canReorder) {
            rememberReorderableLazyGridState(gridState) { from, to ->
                onMoveServer(from.index, to.index)
            }
        } else null

        LocateTargetEffect(locateTarget, rows, gridState, onLocateHandled)

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(gridState),
            contentPadding = contentPadding
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { _, row ->
                if (reorderableGridState != null) {
                    ReorderableItem(reorderableGridState, key = row.guid) { dragging ->
                        ServerListItem(row, display, row.guid == selectedGuid, true, actions, reorderableDragHandle(), dragging)
                    }
                } else {
                    ServerListItem(row, display, row.guid == selectedGuid, true, actions)
                }
            }
        }
    } else {
        val listState = remember(groupId) {
            lazyListStates.getOrPut(groupId) { LazyListState() }
        }
        val reorderableState = if (canReorder) {
            rememberReorderableLazyListState(listState) { from, to ->
                onMoveServer(from.index, to.index)
            }
        } else null

        LocateTargetEffect(locateTarget, rows, listState, onLocateHandled)

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(listState),
            contentPadding = contentPadding
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { _, row ->
                if (reorderableState != null) {
                    ReorderableItem(reorderableState, key = row.guid) { dragging ->
                        ServerListItem(row, display, row.guid == selectedGuid, false, actions, reorderableDragHandle(), dragging)
                    }
                } else {
                    ServerListItem(row, display, row.guid == selectedGuid, false, actions)
                }
            }
        }
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyListState,
    onHandled: () -> Unit,
) {
    if (target == null) return
    LaunchedEffect(target, rows) {
        val index = rows.indexOfFirst { it.guid == target.serverGuid }
        if (index < 0) return@LaunchedEffect
        state.scrollToItem(index, -state.layoutInfo.viewportSize.height / 3)
        onHandled()
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyGridState,
    onHandled: () -> Unit,
) {
    if (target == null) return
    LaunchedEffect(target, rows) {
        val index = rows.indexOfFirst { it.guid == target.serverGuid }
        if (index < 0) return@LaunchedEffect
        state.scrollToItem(index, -state.layoutInfo.viewportSize.height / 3)
        onHandled()
    }
}

@Composable
private fun ServerAction(icon: Int, label: Int, onClick: () -> Unit) {
    Icon(
        painterResource(icon),
        stringResource(label),
        Modifier.size(36.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick).padding(6.dp)
    )
}

@Composable
private fun ServerListItem(
    row: ServerRowUiModel,
    display: ServerDisplay,
    isSelected: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
) {
    val testResult = if (row.testDelayMillis == 0L) {
        ""
    } else {
        val delay = stringResource(R.string.server_test_delay_value, row.testDelayMillis)
        if (row.delayCached) stringResource(R.string.ping_cached) + " · " + delay else delay
    }
    val colors = MaterialTheme.colorScheme
    val pinned = row.guid in display.favorites
    val latencyColor = when {
        row.testDelayMillis < 0 -> colors.error
        row.testDelayMillis < 150 -> colors.primary
        row.testDelayMillis < 350 -> colors.tertiary
        else -> colors.error
    }
    val shape = RoundedCornerShape(if (doubleColumnDisplay || display.compact) 20.dp else 24.dp)
    Column(
        modifier = modifier.fillMaxWidth()
            .then(if (dragging) Modifier.shadow(4.dp, shape) else Modifier.clip(shape))
            .background(if (isSelected) colors.primaryContainer else colors.surfaceContainerLow)
            .then(if (isSelected) Modifier.border(1.5.dp, colors.primary, shape) else Modifier)
            .semantics { selected = isSelected }
            .clickable { actions.select(row.guid) }
            .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = if (display.compact) 6.dp else 12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (isSelected && !doubleColumnDisplay) {
                Icon(painterResource(R.drawable.ic_sakura_paw), null,
                    Modifier.padding(end = 8.dp).size(18.dp), tint = colors.onPrimaryContainer)
            }
            Text(row.remarks, Modifier.weight(1f),
                style = if (display.compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                maxLines = if (display.compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (display.compact && testResult.isNotEmpty()) {
                Text(testResult, style = MaterialTheme.typography.labelMedium, color = latencyColor)
            }
            if (!doubleColumnDisplay || display.compact) FavoriteAction(pinned) { actions.favorite(row.guid) }
            if (doubleColumnDisplay || display.compact) {
                ServerAction(R.drawable.ic_more_vert_24dp, R.string.acc_more) { actions.more(row.guid, row.profile) }
            } else {
                ServerAction(R.drawable.ic_share_24dp, R.string.title_configuration_share) { actions.share(row.guid, row.profile) }
                ServerAction(R.drawable.ic_edit_24dp, R.string.acc_edit) { actions.edit(row.guid, row.profile) }
                ServerAction(R.drawable.ic_delete_24dp, R.string.acc_delete) { actions.remove(row.guid, row.remarks) }
            }
        }
        if (display.compact) return@Column
        Spacer(modifier = Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (row.subscriptionBadge.isNotBlank()) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)), Alignment.Center
                ) {
                    Text(row.subscriptionBadge.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                row.statistics,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.typeDescription,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodySmall,
                color = if (isSelected) colors.onPrimaryContainer else colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (testResult.isNotEmpty()) Text(
                testResult,
                style = MaterialTheme.typography.bodySmall,
                color = latencyColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (doubleColumnDisplay) FavoriteAction(pinned) { actions.favorite(row.guid) }
        }
    }
}

@Composable
private fun FavoriteAction(pinned: Boolean, onClick: () -> Unit) {
    Icon(
        painterResource(if (pinned) R.drawable.rust_star_on else R.drawable.rust_star),
        stringResource(if (pinned) R.string.rust_unpin else R.string.rust_pin),
        Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(8.dp),
        tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

internal suspend fun PagerState.navigateToPageOptimized(
    targetPage: Int,
    animateAdjacentPage: Boolean = true
) {
    if (pageCount <= 0) return
    val target = targetPage.coerceIn(0, pageCount - 1)
    val current = settledPage.coerceIn(0, pageCount - 1)
    if (target == current) return

    if (abs(target - current) == 1 && animateAdjacentPage) {
        animateScrollToPage(target)
    } else {
        scrollToPage(target)
    }
}
