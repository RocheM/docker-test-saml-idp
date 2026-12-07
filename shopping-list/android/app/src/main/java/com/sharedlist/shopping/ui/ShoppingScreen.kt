package com.sharedlist.shopping.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.ShoppingItem
import com.sharedlist.shopping.domain.QuickEntry
import com.sharedlist.shopping.domain.groupForDisplay
import com.sharedlist.shopping.domain.knownCategories
import com.sharedlist.shopping.domain.normalizeName
import com.sharedlist.shopping.domain.parseQuickEntry
import com.sharedlist.shopping.domain.suggest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_INTERVAL_MS = 60_000L

/** What the list shows, in order; built once so scrolling to an item can find its position. */
private sealed interface Entry {
    val key: String

    data class Problem(val message: String) : Entry { override val key get() = "problem" }
    data object Empty : Entry { override val key get() = "empty" }
    data class AllDone(val count: Int) : Entry { override val key get() = "all-done" }
    data class Header(val title: String, val count: Int, val basket: Boolean = false) : Entry {
        override val key get() = "h-$title"
    }
    data class Item(val item: ShoppingItem) : Entry { override val key get() = item.id }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ShoppingScreen(state: UiState, vm: ShoppingViewModel, onOpenSettings: () -> Unit) {
    // Keep the list fresh while the app is on screen, so changes from your partner or an agent show up at once.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Live updates from Supabase Realtime; the slow poll below is only a safety net.
            launch { vm.followLiveChanges() }
            while (true) {
                vm.refresh()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(state.message) {
        state.message?.let {
            vm.consumeMessage()
            snackbar.showSnackbar(it)
        }
    }

    var userRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(state.syncing) { if (!state.syncing) userRefreshing = false }

    var editing by remember { mutableStateOf<ShoppingItem?>(null) }
    var addingDetailed by remember { mutableStateOf<ItemDraft?>(null) }
    var forgetting by remember { mutableStateOf<CatalogEntry?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var basketOpen by rememberSaveable { mutableStateOf(true) }
    // Items removed on screen but not yet deleted, while their "Undo" snackbar is showing.
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    // Name just added (normalised): once it's on the list, scroll to it and briefly highlight it.
    var justAdded by remember { mutableStateOf<String?>(null) }
    var highlighted by remember { mutableStateOf<String?>(null) }

    val visible = remember(state.items, hidden) { state.items.filterNot { it.id in hidden } }
    val categories = remember(state.items, state.catalog) { knownCategories(state.items, state.catalog) }
    val (groups, done) = remember(visible) { groupForDisplay(visible) }
    val toBuy = groups.sumOf { it.second.size }

    val entries = remember(groups, done, basketOpen, state.error) {
        buildList {
            state.error?.let { add(Entry.Problem(it)) }
            when {
                groups.isEmpty() && done.isEmpty() -> add(Entry.Empty)
                groups.isEmpty() -> add(Entry.AllDone(done.size))
            }
            groups.forEach { (category, list) ->
                add(Entry.Header(category, list.size))
                list.forEach { add(Entry.Item(it)) }
            }
            if (done.isNotEmpty()) {
                add(Entry.Header("In the basket", done.size, basket = true))
                if (basketOpen) done.forEach { add(Entry.Item(it)) }
            }
        }
    }

    /** Takes items off the screen at once, and deletes them unless "Undo" is tapped in time. */
    fun removeWithUndo(items: List<ShoppingItem>, message: String) {
        if (items.isEmpty()) return
        val ids = items.map { it.id }.toSet()
        hidden = hidden + ids
        snackbar.currentSnackbarData?.dismiss() // commits any earlier removal straight away
        scope.launch {
            var undone = false
            try {
                undone = snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Short) ==
                    SnackbarResult.ActionPerformed
            } finally {
                if (undone) hidden = hidden - ids else vm.deleteAll(ids)
            }
        }
    }

    fun clearBasket() = removeWithUndo(done, if (done.size == 1) "Cleared 1 item" else "Cleared ${done.size} items")

    fun add(entry: QuickEntry, category: String = "", notes: String = "") {
        vm.add(entry, category, notes)
        justAdded = normalizeName(entry.item)
    }

    val listState = rememberLazyListState()
    val headerPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    LaunchedEffect(entries, justAdded) {
        val target = justAdded ?: return@LaunchedEffect
        val entry = entries.firstOrNull { it is Entry.Item && !it.item.done && normalizeName(it.item.item) == target }
            ?: return@LaunchedEffect // not on screen yet; this runs again when the list changes
        justAdded = null
        highlighted = entry.key
    }
    val currentEntries by rememberUpdatedState(entries)
    LaunchedEffect(highlighted) {
        val key = highlighted ?: return@LaunchedEffect
        val index = currentEntries.indexOfFirst { it.key == key }
        if (index >= 0) {
            val info = listState.layoutInfo
            val shown = info.visibleItemsInfo.any {
                it.index == index && it.offset >= headerPx && it.offset + it.size <= info.viewportEndOffset
            }
            if (!shown) listState.animateScrollToItem((index - 1).coerceAtLeast(0))
        }
        delay(1_200)
        highlighted = null
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val view = LocalView.current

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        val (status, attention) = statusLine(state, toBuy)
                        Text("Shopping list", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            status,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (attention) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Share list") },
                                enabled = groups.isNotEmpty(),
                                onClick = { menuOpen = false; shareList(context, groups) },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear basket") },
                                enabled = done.isNotEmpty(),
                                onClick = { menuOpen = false; clearBasket() },
                            )
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                onClick = { menuOpen = false; onOpenSettings() },
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            AddBar(
                catalog = state.catalog,
                items = visible,
                onAdd = { add(it) },
                onAddDetailed = { draft -> addingDetailed = draft },
                onForget = { forgetting = it },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = userRefreshing && state.syncing,
            onRefresh = { userRefreshing = true; vm.refresh() },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize().testTag("list"),
            ) {
                entries.forEach { entry ->
                    when (entry) {
                        is Entry.Problem -> item(key = entry.key) {
                            ProblemBanner(entry.message, onDismiss = vm::dismissError, onSettings = onOpenSettings)
                        }
                        Entry.Empty -> item(key = entry.key) { EmptyState() }
                        is Entry.AllDone -> item(key = entry.key) { AllDoneState(onClear = ::clearBasket) }
                        is Entry.Header -> stickyHeader(key = entry.key, contentType = "header") {
                            if (entry.basket) {
                                BasketHeader(entry.count, open = basketOpen, onToggle = { basketOpen = !basketOpen }, onClear = ::clearBasket)
                            } else {
                                SectionHeader(entry.title, entry.count)
                            }
                        }
                        is Entry.Item -> item(key = entry.key, contentType = "item") {
                            val item = entry.item
                            ItemRow(
                                item = item,
                                me = state.settings.userName,
                                highlighted = highlighted == item.id,
                                onToggle = {
                                    view.performHapticFeedback(
                                        if (!item.done && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                            HapticFeedbackConstants.CONFIRM
                                        } else {
                                            HapticFeedbackConstants.CLOCK_TICK
                                        },
                                    )
                                    vm.toggle(item)
                                },
                                onEdit = { editing = item },
                                onDelete = { removeWithUndo(listOf(item), "Deleted ${item.item}") },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }

    editing?.let { item ->
        ItemSheet(
            title = "Edit item",
            initial = ItemDraft(item.item, item.quantity, item.category, item.notes),
            categories = categories,
            confirmLabel = "Save",
            onConfirm = { d -> vm.edit(item, d.name, d.quantity, d.category, d.notes); editing = null },
            onDismiss = { editing = null },
            onDelete = { editing = null; removeWithUndo(listOf(item), "Deleted ${item.item}") },
        )
    }
    addingDetailed?.let { draft ->
        ItemSheet(
            title = "Add item",
            initial = draft,
            categories = categories,
            confirmLabel = "Add",
            onConfirm = { d -> add(QuickEntry(d.name, d.quantity), d.category, d.notes); addingDetailed = null },
            onDismiss = { addingDetailed = null },
        )
    }
    forgetting?.let { entry ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Stop suggesting \"${entry.item}\"?") },
            text = { Text("It will be removed from the suggestions for everyone. Adding it again later will bring it back.") },
            confirmButton = { TextButton(onClick = { vm.forget(entry); forgetting = null }) { Text("Stop suggesting") } },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
}

/**
 * "7 items", plus sync trouble only when there is some: "7 items · Offline, 2 changes to send".
 * The flag says whether the trouble part is there (it's shown in an accent colour).
 */
private fun statusLine(state: UiState, toBuy: Int): Pair<String, Boolean> {
    val count = when (toBuy) {
        0 -> "Nothing to buy"
        1 -> "1 item"
        else -> "$toBuy items"
    }
    val waiting = state.pendingCount.let { n -> if (n == 1) "1 change to send" else "$n changes to send" }
    val sync = when {
        state.offline && state.pendingCount > 0 -> "Offline, $waiting"
        state.offline && state.lastSyncMillis > 0 &&
            System.currentTimeMillis() - state.lastSyncMillis > 5 * DateUtils.MINUTE_IN_MILLIS ->
            "Offline, updated " + DateUtils.getRelativeTimeSpanString(
                state.lastSyncMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
            )
        state.offline -> "Offline"
        // Changes normally go out within a second; only mention them once sending has failed.
        state.pendingCount > 0 && state.error != null -> waiting.replaceFirstChar { it.uppercase() }
        else -> null
    }
    return listOfNotNull(count, sync).joinToString(" · ") to (sync != null)
}

private fun shareList(context: Context, groups: List<Pair<String, List<ShoppingItem>>>) {
    val text = buildString {
        append("Shopping list\n")
        groups.forEach { (category, list) ->
            append("\n").append(category).append('\n')
            list.forEach { i ->
                append("• ").append(i.item)
                if (i.quantity.isNotBlank()) append(" (").append(i.quantity).append(')')
                if (i.notes.isNotBlank()) append(" – ").append(i.notes)
                append('\n')
            }
        }
    }.trimEnd()
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddBar(
    catalog: List<CatalogEntry>,
    items: List<ShoppingItem>,
    onAdd: (QuickEntry) -> Unit,
    onAddDetailed: (ItemDraft) -> Unit,
    onForget: (CatalogEntry) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val parsed = parseQuickEntry(text)
    val suggestions = remember(text, catalog, items) { suggest(parsed?.item.orEmpty(), catalog, items) }

    fun submit() {
        parsed?.let(onAdd)
        text = ""
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(vertical = 10.dp),
        ) {
            if (suggestions.isNotEmpty()) {
                if (text.isBlank()) {
                    Text(
                        "Your usuals",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
                    )
                }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    items(suggestions, key = { it.item }) { entry ->
                        // Prefill: a quantity typed now wins, otherwise the household's usual quantity.
                        val qty = parsed?.quantity?.ifBlank { null } ?: entry.defaultQuantity
                        SuggestionChip(
                            name = entry.item,
                            quantity = qty,
                            onClick = { onAdd(QuickEntry(entry.item, qty)); text = "" },
                            onLongClick = { onForget(entry) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Add an item, e.g. 2 milk") },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    // Adding keeps the keyboard up, so several items can go in one after another.
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = if (text.isNotBlank()) {
                        {
                            IconButton(onClick = {
                                val p = parsed ?: QuickEntry(text)
                                val known = catalog.firstOrNull { normalizeName(it.item) == normalizeName(p.item) }
                                onAddDetailed(
                                    ItemDraft(
                                        name = known?.item ?: p.item,
                                        quantity = p.quantity.ifBlank { known?.defaultQuantity.orEmpty() },
                                        category = known?.category.orEmpty(),
                                    ),
                                )
                                text = ""
                            }) { Icon(Icons.Outlined.Edit, contentDescription = "Add with details") }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(onClick = { submit() }, enabled = text.isNotBlank(), modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = "Add")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SuggestionChip(
    name: String,
    quantity: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .heightIn(min = 36.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Stop suggesting"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(name, style = MaterialTheme.typography.labelLarge)
            if (quantity.isNotBlank()) {
                Text(
                    "  $quantity",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ItemRow(
    item: ShoppingItem,
    me: String,
    highlighted: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Deliberately not saved/restored (unlike rememberSwipeToDismissBoxState): a row brought back by
    // "Undo" must start un-swiped, not reappear swiped away and delete itself again.
    val density = LocalDensity.current
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, density, positionalThreshold = threshold) }
    LaunchedEffect(swipe.currentValue) {
        when (swipe.currentValue) {
            // Swipe left deletes (with Undo); the row leaves the list.
            SwipeToDismissBoxValue.EndToStart -> onDelete()
            // Swipe right ticks it off (or puts it back), then the row slides back into place.
            SwipeToDismissBoxValue.StartToEnd -> {
                onToggle()
                swipe.reset()
            }
            SwipeToDismissBoxValue.Settled -> Unit
        }
    }

    // Your own name is noise on your own items; show who added it only when it was someone else.
    val by = item.addedBy.trim().takeIf { it.isNotEmpty() && !it.equals(me.trim(), ignoreCase = true) }
    val supporting = if (item.done) null else listOfNotNull(item.notes.ifBlank { null }, by?.let { "by $it" })
        .joinToString(" · ").ifEmpty { null }
    val background by animateColorAsState(
        if (highlighted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        animationSpec = tween(durationMillis = 500),
        label = "highlight",
    )

    SwipeToDismissBox(
        state = swipe,
        modifier = modifier,
        backgroundContent = {
            val deleting = swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart
            val (container, content) = when {
                deleting -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd -> tickColors()
                else -> Color.Transparent to Color.Transparent
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(container)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (deleting) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                when {
                    deleting -> Icon(Icons.Outlined.Delete, contentDescription = null, tint = content)
                    swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (item.done) Icons.Filled.Add else Icons.Filled.Check, contentDescription = null, tint = content)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (item.done) "Put back" else "Got it",
                            style = MaterialTheme.typography.labelLarge,
                            color = content,
                        )
                    }
                }
            }
        },
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = background),
            modifier = Modifier
                .combinedClickable(
                    role = Role.Checkbox,
                    onClickLabel = if (item.done) "Put back on the list" else "Tick off",
                    onLongClickLabel = "Edit",
                    onLongClick = onEdit,
                    onClick = onToggle,
                )
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Edit") { onEdit(); true },
                        CustomAccessibilityAction("Delete") { onDelete(); true },
                    )
                },
            leadingContent = { Checkbox(checked = item.done, onCheckedChange = null) },
            headlineContent = {
                Text(
                    item.item,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = supporting?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            trailingContent = if (item.quantity.isNotBlank()) {
                {
                    Text(
                        item.quantity,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            } else {
                null
            },
        )
    }
}

/** Green for "got it", readable in light and dark themes whatever the dynamic colours are. */
@Composable
private fun tickColors(): Pair<Color, Color> =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
        Color(0xFF1E4620) to Color(0xFFA5D6A7)
    } else {
        Color(0xFFC8E6C9) to Color(0xFF1B5E20)
    }

@Composable
private fun SectionHeader(title: String, count: Int) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BasketHeader(count: Int, open: Boolean, onToggle: () -> Unit, onClear: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClickLabel = if (open) "Hide basket" else "Show basket", onClick = onToggle)
                .padding(start = 16.dp, end = 4.dp, top = 6.dp),
        ) {
            Text("In the basket", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp).size(20.dp),
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClear) { Text("Clear") }
        }
    }
}

@Composable
private fun ProblemBanner(message: String, onDismiss: () -> Unit, onSettings: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(start = 16.dp, top = 12.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.padding(top = 0.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        TextButton(onClick = onSettings, modifier = Modifier.align(Alignment.End).padding(end = 8.dp)) { Text("Open settings") }
    }
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.ShoppingCart,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Text("Nothing on the list", style = MaterialTheme.typography.titleLarge)
        Text(
            "Type below or tap one of your usuals. Anything your partner or an assistant adds appears here straight away.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun AllDoneState(onClear: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Text("All done", style = MaterialTheme.typography.titleLarge)
        Text(
            "Everything's in the basket.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onClear) { Text("Clear basket") }
    }
}
