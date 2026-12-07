package com.sharedlist.shopping.data

import com.sharedlist.shopping.domain.applyPending
import com.sharedlist.shopping.domain.remapId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/** Outcome of a sync, for the UI. */
/** [offline]: the phone couldn't reach Supabase at all (normal in a shop), as opposed to a real problem. */
data class SyncResult(val error: String? = null, val rejected: List<String> = emptyList(), val offline: Boolean = false)

/**
 * Single source of truth for the list on this phone.
 *
 * The screen shows: last list fetched from Supabase + queued local changes applied on top.
 * Local changes go into an outbox (persisted to disk) and are sent in order by [sync]; the
 * server treats them idempotently, so retrying after a dropped connection is safe.
 */
class ShoppingRepository(
    private val stateFile: File,
    private val backend: Backend,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val stateLock = Mutex()
    private val syncLock = Mutex()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<LocalState> = _state.asStateFlow()

    private fun load(): LocalState = runCatching {
        if (stateFile.exists()) AppJson.decodeFromString<LocalState>(stateFile.readText()) else LocalState()
    }.getOrDefault(LocalState())

    private suspend fun persist(s: LocalState) = withContext(Dispatchers.IO) {
        val tmp = File(stateFile.parentFile, stateFile.name + ".tmp")
        tmp.writeText(AppJson.encodeToString(s))
        if (!tmp.renameTo(stateFile)) {
            stateFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private suspend fun mutate(block: (LocalState) -> LocalState) = stateLock.withLock {
        val next = block(_state.value)
        _state.value = next
        persist(next)
    }

    suspend fun enqueue(op: PendingOp) = mutate { it.copy(outbox = it.outbox + op) }

    fun newId(): String = UUID.randomUUID().toString()

    /** The list as the user should see it right now. */
    fun visibleItems(s: LocalState = _state.value): List<ShoppingItem> =
        applyPending(s.serverItems, s.catalog, s.outbox).first

    /** The catalog including items learned from changes not yet synced, so they autocomplete at once. */
    fun visibleCatalog(s: LocalState = _state.value): List<CatalogEntry> =
        applyPending(s.serverItems, s.catalog, s.outbox).second

    /** Sends queued changes in order, then fetches the latest list. Safe to call concurrently. */
    suspend fun sync(): SyncResult = syncLock.withLock {
        val rejected = mutableListOf<String>()
        while (true) {
            val op = _state.value.outbox.firstOrNull() ?: break
            try {
                val res = backend.send(op)
                val serverId = res.item?.id
                mutate { s ->
                    var outbox = s.outbox.filterNot { it.opId == op.opId }
                    if (op is PendingOp.Add && serverId != null) outbox = outbox.remapId(op.id, serverId)
                    // Fold the confirmed change into our copy of the sheet straight away, so nothing
                    // flickers out of view between now and the next list fetch.
                    var (items, catalog) = applyPending(s.serverItems, s.catalog, listOf(op))
                    val confirmed = res.item?.takeIf { it.id.isNotBlank() }
                    if (confirmed != null) {
                        val localId = when (op) {
                            is PendingOp.Add -> op.id
                            is PendingOp.Update -> op.id
                            else -> null
                        }
                        items = items.filterNot { it.id == localId || it.id == confirmed.id } + confirmed
                    }
                    s.copy(outbox = outbox, serverItems = items, catalog = catalog)
                }
            } catch (e: ApiException.Rejected) {
                // A change the server refuses (e.g. the item was deleted on another phone) — drop it.
                rejected += e.message.orEmpty()
                mutate { s -> s.copy(outbox = s.outbox.filterNot { it.opId == op.opId }) }
            } catch (e: ApiException.Retryable) {
                return SyncResult(error = e.message, rejected = rejected, offline = e.offline)
            }
        }

        return try {
            val list = backend.list()
            mutate { it.copy(serverItems = list.items, catalog = list.catalog, lastSyncMillis = clock()) }
            SyncResult(rejected = rejected)
        } catch (e: ApiException) {
            SyncResult(error = e.message, rejected = rejected, offline = (e as? ApiException.Retryable)?.offline == true)
        }
    }

    /** Forget cached data (used when switching to a different sheet). */
    suspend fun reset() = mutate { LocalState() }
}
