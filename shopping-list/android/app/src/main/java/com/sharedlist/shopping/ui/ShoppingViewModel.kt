package com.sharedlist.shopping.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import com.sharedlist.shopping.ShoppingApp
import com.sharedlist.shopping.data.ApiException
import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.RealtimeClient
import com.sharedlist.shopping.data.SupabaseAuth
import com.sharedlist.shopping.data.PendingOp
import com.sharedlist.shopping.data.Settings
import com.sharedlist.shopping.data.SettingsStore
import com.sharedlist.shopping.data.ShoppingItem
import com.sharedlist.shopping.data.ShoppingRepository
import com.sharedlist.shopping.domain.QuickEntry
import com.sharedlist.shopping.domain.normalizeName
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val loaded: Boolean = false,
    val settings: Settings = Settings(),
    val items: List<ShoppingItem> = emptyList(),
    val catalog: List<CatalogEntry> = emptyList(),
    val pendingCount: Int = 0,
    val lastSyncMillis: Long = 0L,
    val syncing: Boolean = false,
    /** Couldn't reach Supabase: shown quietly, since it's expected in a shop with no signal. */
    val offline: Boolean = false,
    /** A problem the user may need to act on (signed out, database not set up, ...). */
    val error: String? = null,
    val message: String? = null,
    val signingIn: Boolean = false,
    val signInError: String? = null,
)

private data class Transient(
    val syncing: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val signingIn: Boolean = false,
    val signInError: String? = null,
)

class ShoppingViewModel(
    private val repo: ShoppingRepository,
    private val settingsStore: SettingsStore,
    private val auth: SupabaseAuth,
    private val realtime: RealtimeClient,
) : ViewModel() {

    private val transient = MutableStateFlow(Transient())

    val ui: StateFlow<UiState> = combine(repo.state, settingsStore.settings, transient) { s, settings, t ->
        UiState(
            loaded = true,
            settings = settings,
            items = repo.visibleItems(s),
            catalog = repo.visibleCatalog(s),
            pendingCount = s.outbox.size,
            lastSyncMillis = s.lastSyncMillis,
            syncing = t.syncing,
            offline = t.offline,
            error = t.error,
            message = t.message,
            signingIn = t.signingIn,
            signInError = t.signInError,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UiState())

    fun refresh() {
        viewModelScope.launch {
            transient.update { it.copy(syncing = true) }
            val result = repo.sync()
            transient.update {
                it.copy(
                    syncing = false,
                    offline = result.offline,
                    error = result.error.takeUnless { result.offline },
                    message = result.rejected.takeIf { r -> r.isNotEmpty() }?.let { r ->
                        "Some changes were refused: ${r.joinToString()}"
                    } ?: it.message,
                )
            }
        }
    }

    private fun enqueue(op: PendingOp) {
        viewModelScope.launch {
            repo.enqueue(op)
            refresh()
        }
    }

    private val me: String get() = ui.value.settings.userName.ifBlank { "Android" }

    private fun addOp(entry: QuickEntry, category: String = "", notes: String = ""): PendingOp.Add? {
        val name = entry.item.trim()
        if (name.isEmpty()) return null
        val known = ui.value.catalog.firstOrNull { normalizeName(it.item) == normalizeName(name) }
        return PendingOp.Add(
            opId = repo.newId(),
            id = repo.newId(),
            item = known?.item ?: name,
            quantity = entry.quantity,
            // Prefill: an item the household has bought before keeps its category.
            category = category.ifBlank { known?.category.orEmpty() },
            notes = notes,
            by = me,
        )
    }

    fun add(entry: QuickEntry, category: String = "", notes: String = "") {
        addOp(entry, category, notes)?.let(::enqueue)
    }

    /** Adds several items at once (e.g. a recipe shared into the app) with a single sync. */
    fun addAll(entries: List<QuickEntry>) {
        val ops = entries.mapNotNull { addOp(it) }
        if (ops.isEmpty()) return
        viewModelScope.launch {
            ops.forEach { repo.enqueue(it) }
            toast("Added ${ops.size} item${if (ops.size == 1) "" else "s"}")
            refresh()
        }
    }

    fun toggle(item: ShoppingItem) =
        enqueue(PendingOp.Update(opId = repo.newId(), id = item.id, done = !item.done))

    fun edit(item: ShoppingItem, name: String, quantity: String, category: String, notes: String) {
        val op = PendingOp.Update(
            opId = repo.newId(),
            id = item.id,
            item = name.trim().takeIf { it != item.item && it.isNotEmpty() },
            quantity = quantity.trim().takeIf { it != item.quantity },
            category = category.trim().takeIf { it != item.category },
            notes = notes.trim().takeIf { it != item.notes },
        )
        if (listOf(op.item, op.quantity, op.category, op.notes).any { it != null }) enqueue(op)
    }

    fun delete(item: ShoppingItem) = enqueue(PendingOp.Delete(opId = repo.newId(), id = item.id))

    fun clearDone() = enqueue(PendingOp.ClearDone(opId = repo.newId()))

    /** Deletes several items with one sync (used once an "Undo" snackbar has gone). */
    fun deleteAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { repo.enqueue(PendingOp.Delete(opId = repo.newId(), id = it)) }
            refresh()
        }
    }

    fun forget(entry: CatalogEntry) {
        enqueue(PendingOp.Forget(opId = repo.newId(), item = entry.item))
        toast("\"${entry.item}\" won't be suggested any more")
    }

    /** Collects live change notifications (Supabase Realtime) and refreshes on each; runs until cancelled. */
    @OptIn(FlowPreview::class)
    suspend fun followLiveChanges() {
        realtime.changes().debounce(300).collect { refresh() }
    }

    fun signIn(url: String, apiKey: String, email: String, password: String, name: String, onDone: () -> Unit) {
        viewModelScope.launch {
            transient.update { it.copy(signingIn = true, signInError = null) }
            val projectUrl = Settings.normalizeUrl(url)
            try {
                val session = auth.signIn(projectUrl, apiKey.trim(), email, password)
                val old = ui.value.settings
                settingsStore.save(
                    Settings(
                        supabaseUrl = projectUrl,
                        apiKey = apiKey.trim(),
                        email = email.trim(),
                        userName = name.trim(),
                        accessToken = session.accessToken,
                        refreshToken = session.refreshToken,
                        accessExpiresAtMillis = System.currentTimeMillis() + session.expiresIn * 1000,
                    ),
                )
                // A different project means a different list: drop the cached one (and its queue).
                if (Settings.normalizeUrl(old.supabaseUrl) != projectUrl) repo.reset()
                transient.update { it.copy(signingIn = false) }
                onDone()
                refresh()
            } catch (e: ApiException) {
                transient.update { it.copy(signingIn = false, signInError = e.message) }
            }
        }
    }

    fun saveName(name: String, onDone: () -> Unit) {
        viewModelScope.launch {
            settingsStore.save(ui.value.settings.copy(userName = name.trim()))
            onDone()
        }
    }

    fun signOut() {
        viewModelScope.launch {
            settingsStore.signOut()
            transient.update { it.copy(error = null) }
        }
    }

    fun toast(message: String) = transient.update { it.copy(message = message) }

    fun consumeMessage() = transient.update { it.copy(message = null) }

    fun dismissError() = transient.update { it.copy(error = null) }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as ShoppingApp
                ShoppingViewModel(app.repository, app.settingsStore, app.auth, app.realtime)
            }
        }
    }
}
