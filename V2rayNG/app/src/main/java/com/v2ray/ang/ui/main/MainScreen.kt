package com.v2ray.ang.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.compose.QRCodeDialog
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    val groups = uiState.groups
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val selectedGuid = uiState.selectedGuid
    val doubleColumnDisplay = uiState.doubleColumnDisplay
    val confirmRemove = uiState.confirmRemove
    val shareQRCodeBitmap = uiState.shareQRCodeBitmap

    var tab by rememberSaveable { mutableStateOf(MainTab.Home) }
    val scope = rememberCoroutineScope()
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    val removeServer: (String, String) -> Unit = { guid, profileName ->
        if (confirmRemove) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName)
        } else {
            onAction(MainAction.RemoveServer(guid))
        }
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { groups.size.coerceAtLeast(1) }
    )

    val lazyListStates = remember { mutableStateMapOf<String, LazyListState>() }
    val lazyGridStates = remember { mutableStateMapOf<String, LazyGridState>() }

    LaunchedEffect(groups) {
        val validGroupIds = groups.map { it.id }.toSet()
        lazyListStates.keys.retainAll(validGroupIds)
        lazyGridStates.keys.retainAll(validGroupIds)
    }

    LaunchedEffect(groups, uiState.selectedGroupId, tab) {
        if (tab != MainTab.Subscriptions || groups.isEmpty()) return@LaunchedEffect
        val selectedIndex = groups.indexOfFirst { it.id == uiState.selectedGroupId }
            .takeIf { it >= 0 } ?: 0
        if (!pagerState.isScrollInProgress && pagerState.settledPage != selectedIndex) {
            pagerState.scrollToPage(selectedIndex)
        }
    }

    val latestGroups by rememberUpdatedState(groups)

    LaunchedEffect(pagerState, tab) {
        if (tab != MainTab.Subscriptions) return@LaunchedEffect
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .drop(1)
            .collect { page ->
                val currentGroups = latestGroups
                if (page in currentGroups.indices) {
                    onAction(MainAction.SelectGroup(currentGroups[page].id))
                }
            }
    }

    MainDialogs(
        showDelAllConfirm = showDelAllConfirm,
        onDismissDelAll = { showDelAllConfirm = false },
        onConfirmDelAll = { showDelAllConfirm = false; onAction(MainAction.RemoveAllServers) },
        showDelDuplicateConfirm = showDelDuplicateConfirm,
        onDismissDelDuplicate = { showDelDuplicateConfirm = false },
        onConfirmDelDuplicate = { showDelDuplicateConfirm = false; onAction(MainAction.RemoveDuplicateServers) },
        showDelInvalidConfirm = showDelInvalidConfirm,
        onDismissDelInvalid = { showDelInvalidConfirm = false },
        onConfirmDelInvalid = { showDelInvalidConfirm = false; onAction(MainAction.RemoveInvalidServers) },
        showRemoveConfirm = showRemoveConfirm,
        onDismissRemove = { showRemoveConfirm = null },
        onConfirmRemove = { guid -> showRemoveConfirm = null; onAction(MainAction.RemoveServer(guid)) }
    )

    if (shareTarget != null) {
        val (guid, profile, more) = shareTarget!!
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
        )
    }
    if (shareQRCodeBitmap != null) {
        QRCodeDialog(bitmap = shareQRCodeBitmap, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
    }

    val closeSearch = {
        searchQuery = ""
        onAction(MainAction.Search(""))
        showSearch = false
    }
    BackHandler(enabled = tab != MainTab.Home) {
        if (showSearch) closeSearch() else tab = MainTab.Home
    }

    val subscriptionsBar: @Composable () -> Unit = {
        MainTopBar(
            isLoading = isLoading,
            showSearch = showSearch,
            searchQuery = searchQuery,
            onSearchQueryChange = { query: String ->
                searchQuery = query
                onAction(MainAction.Search(query))
            },
            onSearchClose = closeSearch,
            onSearchToggle = { show: Boolean -> showSearch = show },
            onAction = onAction,
            onMoreMenuAction = { action ->
                when (action) {
                    MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                    MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                    MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                    MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                    MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                    MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
                    MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                    MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                    MainMoreMenuAction.TestAllFresh -> onAction(MainAction.TestAllFresh)
                    MainMoreMenuAction.TestAllSmart -> onAction(MainAction.TestAllSmart)
                    MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
                    MainMoreMenuAction.UpdateSubscriptions -> onAction(MainAction.UpdateSubscriptions)
                }
            }
        )
    }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
        bottomBar = {
            MainBottomBar(tab) { target ->
                if (target != tab && showSearch) closeSearch()
                tab = target
            }
        }
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()) {
            TabTransition(tab) { destination ->
                when (destination) {
                    MainTab.Home -> MainHome(uiState, mainViewModel, onAction, onNavigate) { tab = MainTab.Subscriptions }
                    MainTab.Settings -> MainNavigationMenu(onNavigate)
                    MainTab.Subscriptions -> Column(Modifier.fillMaxSize()) {
                        subscriptionsBar()
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onNavigate(MainDestination.Subscriptions) }, modifier = Modifier.weight(1f)) {
                                    Icon(painterResource(R.drawable.ic_subscriptions_24dp), null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.title_sub_setting))
                                }
                                val display by mainViewModel.display.collectAsStateWithLifecycle()
                            ServerDisplayMenu(display, onAction)
                            IconButton(onClick = { onAction(MainAction.UpdateSubscriptions) }, enabled = !isLoading) {
                                    Icon(painterResource(R.drawable.ic_refresh_24dp), stringResource(R.string.acc_update_subscriptions))
                                }
                            }
                        }
                        if (uiState.isTesting) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(mainViewModel.formatStatus(uiState.status), modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { onAction(MainAction.CancelTesting) }) {
                                    Text(stringResource(R.string.action_cancel))
                                }
                            }
                        } else {
                            uiState.pingReport?.takeIf { it.groupId == uiState.selectedGroupId }?.let { report ->
                                Text(
                                    stringResource(R.string.ping_report, report.success, report.failed, report.timeout,
                                        report.skipped, report.cached),
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (groups.isEmpty() && !isLoading) {
                            Text(stringResource(R.string.dashboard_empty), modifier = Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
                        }
                        if (groups.size > 1) {
                            GroupTabBar(
                                groups = groups,
                                selectedTabIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex),
                                mainViewModel = mainViewModel,
                                onTabClick = { targetIndex ->
                                    scope.launch {
                                        pagerState.navigateToPageOptimized(
                                            targetPage = targetIndex,
                                            animateAdjacentPage = true
                                        )
                                    }
                                }
                            )
                        }

                        if (groups.isNotEmpty()) HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            userScrollEnabled = true,
                            key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
                        ) { page ->
                            val group = groups.getOrNull(page) ?: return@HorizontalPager

                            GroupPagerPage(
                                groupId = group.id,
                                mainViewModel = mainViewModel,
                                selectedGuid = selectedGuid,
                                locateTarget = uiState.locateTarget,
                                doubleColumnDisplay = doubleColumnDisplay,
                                searchQuery = searchQuery,
                                lazyListStates = lazyListStates,
                                lazyGridStates = lazyGridStates,
                                onSelectServer = { guid -> onAction(MainAction.SelectServer(guid)) },
                                onEditServer = { guid, profile -> onAction(MainAction.EditServer(guid, profile)) },
                                onShareServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, false)
                                },
                                onMoreServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, true)
                                },
                                onRemoveServer = removeServer,
                                usageInfo = group.usageInfo,
                                groupTitle = group.remarks,
                                onOpenLink = { url -> onAction(MainAction.OpenSubscriptionLink(url)) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerDisplayMenu(display: ServerDisplay, onAction: (MainAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_outline_filter_alt_24), stringResource(R.string.rust_display),
                tint = if (display.compact || display.order != ServerOrder.Manual)
                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSecondaryContainer)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ServerOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = { Text(stringResource(order.label)) },
                    leadingIcon = { RadioButton(selected = display.order == order, onClick = null) },
                    onClick = {
                        open = false
                        onAction(MainAction.SetServerOrder(order))
                    }
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rust_compact)) },
                leadingIcon = { Checkbox(checked = display.compact, onCheckedChange = null) },
                onClick = {
                    open = false
                    onAction(MainAction.ToggleCompact)
                }
            )
        }
    }
}

@Composable
private fun TabTransition(tab: MainTab, content: @Composable (MainTab) -> Unit) {
    val screenStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedContent(
        targetState = tab,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        transitionSpec = {
            val sign = if (targetState.ordinal > initialState.ordinal) direction else -direction
            val enter = fadeIn(tween(190, delayMillis = 45)) +
                slideInHorizontally(tween(265)) { sign * it / 10 }
            val exit = fadeOut(tween(110)) +
                slideOutHorizontally(tween(170)) { -sign * it / 16 }
            enter togetherWith exit
        },
        label = "Main screen"
    ) { page ->
        screenStates.SaveableStateProvider(page.name) { content(page) }
    }
}
