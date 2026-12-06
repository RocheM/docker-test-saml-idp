package com.sharedlist.shopping.domain

import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.PendingOp
import com.sharedlist.shopping.data.ShoppingItem

/** Same rule as the server: case- and whitespace-insensitive. */
fun normalizeName(name: String): String = name.trim().lowercase().replace(Regex("\\s+"), " ")

/**
 * Applies a not-yet-sent change to the list, mirroring what the server will do, so the screen
 * updates instantly and still looks right while offline.
 */
fun List<ShoppingItem>.applyOp(op: PendingOp, catalog: List<CatalogEntry> = emptyList()): List<ShoppingItem> = when (op) {
    is PendingOp.Add -> {
        val open = firstOrNull { !it.done && normalizeName(it.item) == normalizeName(op.item) }
        when {
            any { it.id == op.id } -> this
            open != null -> map {
                if (it.id != open.id) it else it.copy(
                    quantity = op.quantity.ifBlank { it.quantity },
                    category = op.category.ifBlank { it.category },
                    notes = when {
                        op.notes.isBlank() -> it.notes
                        it.notes.isBlank() || it.notes == op.notes -> op.notes
                        else -> "${it.notes}; ${op.notes}"
                    },
                )
            }
            else -> {
                val known = catalog.firstOrNull { normalizeName(it.item) == normalizeName(op.item) }
                this + ShoppingItem(
                    id = op.id,
                    item = known?.item ?: op.item.trim(),
                    quantity = op.quantity,
                    category = op.category.ifBlank { known?.category.orEmpty() },
                    notes = op.notes,
                    addedBy = op.by,
                )
            }
        }
    }
    is PendingOp.Update -> map {
        if (it.id != op.id) it else it.copy(
            item = op.item ?: it.item,
            quantity = op.quantity ?: it.quantity,
            category = op.category ?: it.category,
            notes = op.notes ?: it.notes,
            done = op.done ?: it.done,
        )
    }
    is PendingOp.Delete -> filterNot { it.id == op.id }
    is PendingOp.ClearDone -> filterNot { it.done }
    is PendingOp.Forget -> this
}

fun List<ShoppingItem>.applyOps(ops: List<PendingOp>, catalog: List<CatalogEntry> = emptyList()): List<ShoppingItem> =
    ops.fold(this) { acc, op -> acc.applyOp(op, catalog) }

/** After the server merges an add into an existing item, later queued ops must point at that item. */
fun List<PendingOp>.remapId(from: String, to: String): List<PendingOp> = if (from == to) this else map { op ->
    when (op) {
        is PendingOp.Update -> if (op.id == from) op.copy(id = to) else op
        is PendingOp.Delete -> if (op.id == from) op.copy(id = to) else op
        else -> op
    }
}

/** Mirrors local catalog changes (forget) so suggestions update without waiting for a sync. */
fun List<CatalogEntry>.applyOps(ops: List<PendingOp>): List<CatalogEntry> = ops.fold(this) { acc, op ->
    if (op is PendingOp.Forget) acc.filterNot { normalizeName(it.item) == normalizeName(op.item) } else acc
}

/**
 * Autocomplete / prefill. With an empty query this returns the household's "usuals" (most
 * often bought), otherwise matches ranked by how well they match and then by popularity.
 * Items already on the list (unticked) are left out.
 */
fun suggest(
    query: String,
    catalog: List<CatalogEntry>,
    onList: Collection<ShoppingItem>,
    limit: Int = 8,
): List<CatalogEntry> {
    val open = onList.filterNot { it.done }.map { normalizeName(it.item) }.toSet()
    val q = normalizeName(query)
    val candidates = catalog.filter { it.item.isNotBlank() && normalizeName(it.item) !in open }
    if (q.isEmpty()) {
        return candidates
            .filter { it.timesAdded > 0 }
            .sortedWith(compareByDescending<CatalogEntry> { it.timesAdded }.thenByDescending { it.lastAdded }.thenBy { it.item })
            .take(limit)
    }
    return candidates
        .mapNotNull { e ->
            val name = normalizeName(e.item)
            val score = when {
                name == q -> 4
                name.startsWith(q) -> 3
                name.split(' ').any { it.startsWith(q) } -> 2
                name.contains(q) -> 1
                else -> 0
            }
            if (score == 0) null else e to score
        }
        .sortedWith(
            compareByDescending<Pair<CatalogEntry, Int>> { it.second }
                .thenByDescending { it.first.timesAdded }
                .thenBy { it.first.item.length }
                .thenBy { it.first.item },
        )
        .take(limit)
        .map { it.first }
}

data class QuickEntry(val item: String, val quantity: String = "")

private val leadingQty = Regex(
    "^(\\d+(?:[.,]\\d+)?\\s*(?:x|kg|g|l|ml|pk|pack|packs|pcs|tins?|cans?|bottles?)?)\\s+(.+)$",
    RegexOption.IGNORE_CASE,
)
private val trailingQty = Regex("^(.+?)\\s+x\\s*(\\d+)$", RegexOption.IGNORE_CASE)

/** "2 milk" / "milk x2" / "500g flour" → item + quantity. Same rules as the server's addMany. */
fun parseQuickEntry(text: String): QuickEntry? {
    val s = text.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim()
    if (s.isEmpty()) return null
    leadingQty.find(s)?.let { m ->
        return QuickEntry(item = m.groupValues[2].trim(), quantity = m.groupValues[1].replace(Regex("\\s*x$", RegexOption.IGNORE_CASE), "").trim())
    }
    trailingQty.find(s)?.let { m -> return QuickEntry(item = m.groupValues[1].trim(), quantity = m.groupValues[2]) }
    return QuickEntry(item = s)
}

/** Splits shared text (a recipe, a message) into entries: one per line or comma. */
fun parseSharedText(text: String): List<QuickEntry> =
    text.split('\n', ',', ';')
        .mapNotNull { parseQuickEntry(it) }
        .filter { it.item.length <= 80 && !it.item.endsWith(":") } // skip headings like "Ingredients:"

const val OTHER_CATEGORY = "Other"

/** Groups unticked items by category (alphabetical, "Other" last); ticked items are returned separately. */
fun groupForDisplay(items: List<ShoppingItem>): Pair<List<Pair<String, List<ShoppingItem>>>, List<ShoppingItem>> {
    val (done, open) = items.partition { it.done }
    val groups = open
        .groupBy { it.category.ifBlank { OTHER_CATEGORY } }
        .toList()
        .sortedWith(compareBy<Pair<String, List<ShoppingItem>>> { it.first == OTHER_CATEGORY }.thenBy { it.first.lowercase() })
        .map { (cat, list) -> cat to list.sortedBy { it.item.lowercase() } }
    return groups to done.sortedByDescending { it.doneAt }
}

/** Distinct categories known from the list and catalog, for the category picker. */
fun knownCategories(items: List<ShoppingItem>, catalog: List<CatalogEntry>): List<String> =
    (items.map { it.category } + catalog.map { it.category })
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }
        .sortedBy { it.lowercase() }
