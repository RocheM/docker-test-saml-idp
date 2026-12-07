package com.sharedlist.shopping.ui

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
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

    val categories = remember(state.items, state.catalog) { knownCategories(state.items, state.catalog) }
    val (groups, done) = remember(state.items) { groupForDisplay(state.items) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Shopping list")
                        Text(
                            syncStatus(state),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { userRefreshing = true; vm.refresh() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Clear ticked items") },
                                enabled = done.isNotEmpty(),
                                onClick = { menuOpen = false; vm.clearDone() },
                            )
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                onClick = { menuOpen = false; onOpenSettings() },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            AddBar(
                catalog = state.catalog,
                items = state.items,
                onAdd = { vm.add(it) },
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
            LazyColumn(Modifier.fillMaxSize().testTag("list"), contentPadding = PaddingValues(bottom = 16.dp)) {
                state.error?.let { err ->
                    item(key = "error") { ErrorBanner(err, onDismiss = vm::dismissError, onSettings = onOpenSettings) }
                }
                if (groups.isEmpty() && done.isEmpty()) {
                    item(key = "empty") { EmptyState() }
                }
                groups.forEach { (category, list) ->
                    stickyHeader(key = "h-$category") { SectionHeader("$category (${list.size})") }
                    items(list, key = { it.id }) { item ->
                        ItemRow(item, onToggle = { vm.toggle(item) }, onEdit = { editing = item }, modifier = Modifier.animateItem())
                    }
                }
                if (done.isNotEmpty()) {
                    stickyHeader(key = "h-done") {
                        SectionHeader("In the basket (${done.size})", action = "Clear", onAction = vm::clearDone)
                    }
                    items(done, key = { it.id }) { item ->
                        ItemRow(item, onToggle = { vm.toggle(item) }, onEdit = { editing = item }, modifier = Modifier.animateItem())
                    }
                }
            }
        }
    }

    editing?.let { item ->
        ItemDialog(
            title = "Edit item",
            initial = ItemDraft(item.item, item.quantity, item.category, item.notes),
            categories = categories,
            confirmLabel = "Save",
            onConfirm = { d -> vm.edit(item, d.name, d.quantity, d.category, d.notes); editing = null },
            onDismiss = { editing = null },
            onDelete = { vm.delete(item); editing = null },
        )
    }
    addingDetailed?.let { draft ->
        ItemDialog(
            title = "Add item",
            initial = draft,
            categories = categories,
            confirmLabel = "Add",
            onConfirm = { d -> vm.add(QuickEntry(d.name, d.quantity), d.category, d.notes); addingDetailed = null },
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

private fun syncStatus(state: UiState): String = when {
    state.pendingCount > 0 && !state.syncing ->
        "${state.pendingCount} change${if (state.pendingCount == 1) "" else "s"} waiting to sync"
    state.syncing -> "Syncing…"
    state.lastSyncMillis == 0L -> "Not synced yet"
    System.currentTimeMillis() - state.lastSyncMillis < DateUtils.MINUTE_IN_MILLIS -> "Synced just now"
    else -> "Synced " + DateUtils.getRelativeTimeSpanString(
        state.lastSyncMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
    )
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

    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Column(
            Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (suggestions.isNotEmpty()) {
                Text(
                    if (text.isBlank()) "Usuals — tap to add" else "Suggestions",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    items(suggestions, key = { it.item }) { entry ->
                        // Prefill: a quantity typed now wins, otherwise the household's usual quantity.
                        val qty = parsed?.quantity?.ifBlank { null } ?: entry.defaultQuantity
                        SuggestionPill(
                            label = if (qty.isBlank()) entry.item else "${entry.item} · $qty",
                            onClick = { onAdd(QuickEntry(entry.item, qty)); text = "" },
                            onLongClick = { onForget(entry) },
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Add an item, e.g. \"2 milk\"") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = {
                        if (text.isNotBlank()) {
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
                            }) { Icon(Icons.Filled.Edit, contentDescription = "Add with details") }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(onClick = { submit() }, enabled = text.isNotBlank()) {
                    Icon(Icons.Filled.Add, contentDescription = "Add")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SuggestionPill(label: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(item: ShoppingItem, onToggle: () -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val supporting = listOfNotNull(
        item.notes.ifBlank { null },
        item.addedBy.ifBlank { null }?.let { "added by $it" },
    ).joinToString(" · ")
    Column(modifier) {
        ListItem(
            modifier = Modifier.combinedClickable(onClick = onToggle, onLongClick = onEdit),
            leadingContent = { Checkbox(checked = item.done, onCheckedChange = { onToggle() }) },
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.item,
                        style = MaterialTheme.typography.bodyLarge,
                        textDecoration = if (item.done) TextDecoration.LineThrough else null,
                        color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.quantity.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            item.quantity,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            },
            supportingContent = if (supporting.isNotEmpty()) {
                { Text(supporting, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            } else {
                null
            },
            trailingContent = {
                IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Edit ${item.item}") }
            },
        )
        HorizontalDivider()
    }
}

@Composable
private fun SectionHeader(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 8.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            if (action != null && onAction != null) {
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit, onSettings: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(12.dp),
            )
            TextButton(onClick = onSettings) { Text("Settings") }
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dismiss") }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("The list is empty", style = MaterialTheme.typography.titleMedium)
        Text(
            "Add something below, tap one of your usuals, or ask your AI assistant to add things for you.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
