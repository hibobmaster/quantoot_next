package com.quanquan.quantoot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.quanquan.quantoot.data.*
import com.quanquan.quantoot.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal enum class HomeTimeline(val source: Timeline) {
    Home(Timeline.Home),
    Local(Timeline.Public(true)),
    Federated(Timeline.Public(false));

    companion object {
        val publicFeeds = listOf(Local, Federated)

        fun initial(signedIn: Boolean, publicTimelines: List<HomeTimeline> = publicFeeds) =
            if (signedIn) Home else publicTimelines.firstOrNull() ?: Home
    }
}

@Composable
internal fun HomeScreen(
    ui: UiContext,
    selection: HomeTimeline,
    reselected: SharedFlow<Unit>,
    publicTimelines: List<HomeTimeline>,
    onSelect: (HomeTimeline) -> Unit,
) {
    Column {
        if (publicTimelines.isNotEmpty()) {
            val timelines = listOf(HomeTimeline.Home) + publicTimelines
            val labels = timelines.map {
                when (it) {
                    HomeTimeline.Home -> tr("mastodon_home")
                    HomeTimeline.Local -> tr("mastodon_local")
                    HomeTimeline.Federated -> tr("mastodon_federated")
                }
            }
            HomeTimelineSelector(labels, timelines.indexOf(selection)) { onSelect(timelines[it]) }
        }
        key(selection) {
            if (selection == HomeTimeline.Home && ui.me == null) {
                com.quanquan.quantoot.LoginPrompt(ui, "mastodon_home_timeline_login_title",
                    "mastodon_home_timeline_login_message", Icons.Default.Home)
            } else FeedScreen(ui, selection.source, reselected = reselected)
        }
    }
}

@Composable
private fun HomeTimelineSelector(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val style = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().zIndex(1f).background(MaterialTheme.colorScheme.surface)) {
        val available = with(density) { (maxWidth / labels.size - 24.dp).roundToPx() }
        val scrollable = labels.any {
            measurer.measure(AnnotatedString(it), style = style.copy(fontWeight = FontWeight.Bold),
                softWrap = false).size.width > available
        }
        if (scrollable) {
            PrimaryScrollableTabRow(
                selected, modifier = Modifier.heightIn(min = 48.dp), edgePadding = 0.dp, minTabWidth = 88.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                indicator = {}, divider = { HorizontalDivider(thickness = Dp.Hairline) },
            ) {
                labels.forEachIndexed { index, label ->
                    HomeTab(label, selected == index, Modifier, onClick = { onSelect(index) })
                }
            }
        } else {
            HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = Dp.Hairline)
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                labels.forEachIndexed { index, label ->
                    HomeTab(label, selected == index, Modifier.weight(1f), onClick = { onSelect(index) })
                }
            }
        }
    }
}

@Composable
private fun HomeTab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.selectable(selected, role = Role.Tab, onClick = onClick).heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleSmall, softWrap = false,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        if (selected) {
            Box(Modifier.align(Alignment.BottomCenter).size(width = 32.dp, height = 3.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}

private const val FEED_FOOTER_KEY = "feed:footer"

internal interface FeedViewport {
    val emptyPosition: FeedPosition
    fun position(): FeedPosition
    fun readingOlder(): Boolean
    fun isSettledAtTop(): Boolean
    fun requestTop()
    fun nearEnd(rowCount: Int): Boolean
    suspend fun restore(position: FeedPosition)
    suspend fun revealFirstStatus()
}

internal class FeedVisit<T> {
    var snapshot: FeedSnapshot<T>? = null
}

private class ListFeedViewport(private val list: LazyListState) : FeedViewport {
    override val emptyPosition = FeedPosition.Status(0, 0)
    private val rowCount: Int
        get() = (list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)

    private fun visiblePosition() = FeedPosition.Status(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)

    override fun position(): FeedPosition {
        val visible = visiblePosition()
        return when {
            rowCount == 0 -> emptyPosition
            visible.index >= rowCount -> FeedPosition.Status(rowCount - 1, 0)
            else -> visible
        }
    }

    override fun readingOlder(): Boolean = rowCount > 0 && !isSettledAtTop()

    override fun isSettledAtTop(): Boolean =
        list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && !list.isScrollInProgress

    override fun requestTop() = list.requestScrollToItem(0)

    override fun nearEnd(rowCount: Int) = feedNeedsMore(list.layoutInfo.visibleItemsInfo.map { it.index }, rowCount, hasLeading = false)

    override suspend fun restore(position: FeedPosition) {
        when (position) {
            is FeedPosition.Leading -> list.scrollToItem(0)
            is FeedPosition.Status -> list.scrollToItem(position.index, position.offset)
        }
    }

    override suspend fun revealFirstStatus() = list.scrollToItem(0)
}

@Composable
private fun <T> rememberFeedPager(
    ui: UiContext,
    identity: String,
    cache: FeedCacheSession<T>,
    viewport: FeedViewport,
    isActive: Boolean,
    id: (T) -> String,
    project: (T) -> T?,
    displayedCount: (List<T>) -> Int = { it.size },
    visit: FeedVisit<T>? = null,
    retainForSession: Boolean = false,
    autoRefresh: Boolean = true,
    fetch: suspend (String?) -> Page<T>,
): FeedPager<T> {
    return key(cache, identity, viewport) {
        val scope = rememberCoroutineScope()
        var restored by remember { mutableStateOf(false) }
        var attachment by remember { mutableStateOf<FeedCacheSession<T>.Attachment?>(null) }
        val autoRefreshEnabled by rememberUpdatedState(autoRefresh)
        val pager = remember {
            FeedPager(scope, id, project, onClose = { pager ->
                try {
                    val snapshot = if (restored && pager.ready)
                        pager.snapshot(viewport.position(), viewport.emptyPosition, id)
                    else null
                    if (snapshot != null) visit?.snapshot = snapshot
                    attachment?.close(snapshot)
                } finally {
                    scope.cancel()
                }
            }, beforeReplace = { resetToTop ->
                if (restored && (resetToTop || viewport.isSettledAtTop())) viewport.requestTop()
            }, requireOverlapForDeferredRefresh = { !autoRefreshEnabled }, onRefresh = { pager ->
                // Include the first page in the reading batch even when the saved position is below it.
                if (!autoRefreshEnabled && pager.pending.isNotEmpty()) pager.reveal()
                if (retainForSession) attachment?.recordRefresh(
                    pager.snapshot(viewport.position(), viewport.emptyPosition, id),
                    shareFromOtherPane = !autoRefreshEnabled,
                )
            }, fetch = fetch)
        }
        suspend fun adoptNewerBatch(current: FeedCacheSession<T>.Attachment) {
            if (pager.busy) return
            val saved = current.readNewerBatch() ?: return
            val position = pager.snapshot(viewport.position(), viewport.emptyPosition, id)
            pager.restore(saved)
            viewport.restore(position.restoredPosition(pager.rows, id, viewport.emptyPosition is FeedPosition.Leading))
        }
        DisposableEffect(pager) {
            val current = cache.attach(identity, retainForSession)
            attachment = current
            scope.launch {
                val savedVisit = visit?.snapshot
                val saved = savedVisit ?: current.read(useSessionSnapshot = !autoRefreshEnabled)
                ensureActive()
                if (!current.isAttached) return@launch
                pager.restore(saved)
                val readingPosition = if (visit == null) saved else savedVisit
                viewport.restore(
                    readingPosition?.restoredPosition(pager.rows, id, viewport.emptyPosition is FeedPosition.Leading)
                        ?: viewport.emptyPosition,
                )
                ensureActive()
                if (!current.isAttached) return@launch
                restored = true
                snapshotFlow {
                    if (pager.ready) pager.snapshot(viewport.position(), viewport.emptyPosition, id) else null
                }.collect { snapshot -> snapshot?.let(current::checkpoint) }
            }
            onDispose { pager.close() }
        }
        val foreground by ui.platform.foreground.collectAsState()
        DisposableEffect(pager, isActive, foreground, autoRefresh) {
            val job = if (isActive && foreground) scope.launch {
                snapshotFlow { restored }.first { it }
                val current = checkNotNull(attachment)
                if (autoRefresh) {
                    launch { pager.revealWhenAtTop(viewport::isSettledAtTop) }
                    pager.load(defer = viewport.readingOlder())
                    launch {
                        while (currentCoroutineContext().isActive) {
                            delay(20_000)
                            if (!pager.busy) pager.load(defer = viewport.readingOlder())
                        }
                    }
                } else {
                    pager.discardPending()
                    current.refreshOnce {
                        if (!pager.busy) pager.load(
                            defer = viewport.readingOlder(), acceptResponse = { !current.refreshed },
                        )?.join()
                    }
                    adoptNewerBatch(current)
                    launch {
                        snapshotFlow { current.isCurrent && current.hasNewerBatch && !pager.busy }
                            .collect { if (it) adoptNewerBatch(current) }
                    }
                }
                snapshotFlow {
                    !pager.busy && pager.ready && pager.error == null && !pager.exhausted &&
                        (autoRefresh || !current.isCurrent || !current.hasNewerBatch) &&
                        viewport.nearEnd(displayedCount(pager.rows))
                }.collect { shouldLoad -> if (shouldLoad) pager.load(more = true) }
            } else null
            onDispose {
                job?.cancel()
                pager.cancelLoad()
            }
        }
        pager
    }
}

@Composable
internal fun rememberStatusPager(
    ui: UiContext,
    source: Timeline,
    viewport: FeedViewport,
    isActive: Boolean = true,
    visit: FeedVisit<Status>? = null,
): FeedPager<Status> {
    val isHomeOrPublic = source == Timeline.Home || source is Timeline.Public
    val settings by ui.store.state.collectAsState()
    val autoRefresh = !isHomeOrPublic || settings.autoRefreshTimelines
    val pager = rememberFeedPager(
        ui, source.toString(), ui.statusFeedCache, viewport, isActive, { it.id }, ui.statuses::project,
        visit = visit,
        retainForSession = isHomeOrPublic,
        autoRefresh = autoRefresh,
    ) { cursor ->
        ui.statuses.read({ ui.api.timeline(source, maxId = cursor) }) { it.items }
    }
    val foreground by ui.platform.foreground.collectAsState()
    val streamSource = source.streamSource()
    DisposableEffect(pager, streamSource, foreground, isActive, autoRefresh) {
        val job = if (isActive && foreground) pager.scope.launch {
            if (ui.me != null && streamSource != null && streamSource != StreamSource.User)
                launch { ui.api.events(streamSource).collect { ui.ingest(it) } }
            ui.events.collect { event ->
                pager.apply(event, streamSource, defer = viewport.readingOlder(), active = true, autoRefresh = autoRefresh)
            }
        } else null
        onDispose { job?.cancel() }
    }
    DisposableEffect(pager, pager.rows.firstOrNull()?.id, isActive, foreground) {
        val job = if (isActive && foreground && source == Timeline.Home && ui.me != null) pager.scope.launch {
            pager.rows.firstOrNull()?.let { status ->
                try {
                    ui.api.markRead("home", status.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
            }
        } else null
        onDispose { job?.cancel() }
    }
    return pager
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedScreen(
    ui: UiContext,
    source: Timeline,
    isActive: Boolean = true,
    reselected: SharedFlow<Unit>? = null,
    visit: FeedVisit<Status>? = null,
) {
    val identity = source.toString()
    key(ui.api, ui.store.state.value.activeKey, identity) {
        val listState = rememberLazyListState()
        val viewport = remember(listState) { ListFeedViewport(listState) }
        val scope = rememberCoroutineScope()
        val pager = rememberStatusPager(ui, source, viewport, isActive, visit)
        if (reselected != null) LaunchedEffect(pager, reselected) {
            reselected.collect {
                pager.reveal()
                viewport.revealFirstStatus()
            }
        }
        Column {
            ErrorNotice(pager.error) {
                pager.load(more = pager.failedMore, defer = viewport.readingOlder())
            }
            PullToRefreshBox(
                isRefreshing = pager.refreshing,
                onRefresh = { pager.load() },
                modifier = Modifier.weight(1f).clipToBounds(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    items(
                        pager.rows,
                        key = { "status:${it.id}" },
                    ) { status ->
                        StatusCard(ui, status, filterContext = if (source == Timeline.Home) "home" else "public")
                    }
                    item(key = FEED_FOOTER_KEY) {
                        when {
                            pager.refreshing -> Unit
                            pager.busy || !pager.ready -> Loading()
                            pager.rows.isEmpty() && pager.error == null -> Empty()
                            pager.error == null && !pager.exhausted && pager.rows.isNotEmpty() ->
                                OutlinedButton(
                                    onClick = { pager.load(true) },
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                ) {
                                    Text(tr("mastodon_posts"))
                                }
                        }
                    }
                }
                if (pager.pending.isNotEmpty()) {
                    NewPostsButton(pager.pending.size, Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                        pager.reveal()
                        scope.launch { viewport.revealFirstStatus() }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(ui: UiContext, isActive: Boolean = true) {
    key(ui.api, ui.store.state.value.activeKey) {
        val listState = rememberLazyListState()
        val viewport = remember(listState) { ListFeedViewport(listState) }
        val scope = rememberCoroutineScope()
        val pager =
            rememberFeedPager(
                ui,
                "notifications",
                ui.notificationFeedCache,
                viewport,
                isActive,
                { it.id },
                { notification ->
                    if (notification.status == null) notification
                    else ui.statuses.project(notification.status)?.let { notification.copy(status = it) }
                },
                displayedCount = { groupFeedNotifications(it).size },
            ) { cursor ->
                ui.statuses.read({ ui.api.notifications(cursor) }) { items -> items.mapNotNull { it.status } }
                    .let { items -> Page(items, items.lastOrNull()?.id) }
            }
        val groups = groupFeedNotifications(pager.rows)
        val handling = remember { mutableStateListOf<String>() }
        val foreground by ui.platform.foreground.collectAsState()
        DisposableEffect(pager, isActive, foreground) {
            val job = if (isActive && foreground) pager.scope.launch {
                ui.events.collect { event ->
                    if (event is StreamEvent.Notify && event.source == StreamSource.User)
                        pager.created(event.notification, defer = viewport.readingOlder())
                    if (event is StreamEvent.Deleted || event is StreamEvent.Edited) pager.prune()
                    if (event is StreamEvent.Reconnected && event.source == StreamSource.User)
                        pager.load(defer = viewport.readingOlder())
                }
            } else null
            onDispose { job?.cancel() }
        }
        DisposableEffect(pager, pager.rows.firstOrNull()?.id, isActive, foreground) {
            val job = if (isActive && foreground) pager.scope.launch {
                pager.rows.firstOrNull()?.let {
                    try {
                        ui.api.markRead("notifications", it.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                }
            } else null
            onDispose { job?.cancel() }
        }
        Column {
            ErrorNotice(pager.error) {
                pager.load(more = pager.failedMore, defer = viewport.readingOlder())
            }
            PullToRefreshBox(
                isRefreshing = pager.refreshing,
                onRefresh = { pager.load() },
                modifier = Modifier.weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    items(groups, key = { it.first().id }) { group ->
                        val notification = group.first()
                        NotificationItem(ui, group, handling = notification.id in handling) { approve ->
                            handling.add(notification.id)
                            scope.launch {
                                try {
                                    ui.api.followRequest(notification.account.id, approve)
                                    pager.remove { it.id == notification.id }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    ui.error = e.message
                                } finally {
                                    handling.remove(notification.id)
                                }
                            }
                        }
                    }
                    item {
                        if (pager.refreshing) return@item
                        if (pager.busy || !pager.ready) Loading()
                        else if (groups.isEmpty() && pager.error == null)
                            Empty(tr("mastodon_empty_notifications"))
                        else if (!pager.exhausted)
                            TextButton(onClick = { pager.load(true) }) {
                                Text(
                                    tr(
                                        if (pager.error != null) "mastodon_retry"
                                        else "mastodon_posts"
                                    )
                                )
                            }
                    }
                }
                if (pager.pending.isNotEmpty()) {
                    NewPostsButton(pager.pending.size, Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                        pager.reveal()
                        scope.launch { viewport.revealFirstStatus() }
                    }
                }
            }
        }
    }
}


@Composable
private fun NewPostsButton(count: Int, modifier: Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)) {
        Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text("${tr("mastodon_new_posts")} ($count)")
    }
}
