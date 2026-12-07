package com.sharedlist.shopping.domain

import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.PendingOp
import com.sharedlist.shopping.data.ShoppingItem

/** Same rule as the server: case- and whitespace-insensitive. */
fun normalizeName(name: String): String = name.trim().lowercase().replace(Regex("\\s+"), " ")

/** Same rule as the server: "  dragon   fruit" -> "Dragon fruit". */
fun tidyName(name: String): String =
    name.trim().replace(Regex("\\s+"), " ").replaceFirstChar { it.uppercaseChar() }

private fun List<CatalogEntry>.find(name: String): CatalogEntry? =
    firstOrNull { normalizeName(it.item) == normalizeName(name) }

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
                val known = catalog.find(op.item)
                this + ShoppingItem(
                    id = op.id,
                    item = known?.item ?: tidyName(op.item),
                    quantity = op.quantity,
                    category = op.category.ifBlank { known?.category.orEmpty() },
                    notes = op.notes,
                    addedBy = op.by,
                )
            }
        }
    }
    is PendingOp.Update -> map {
        if (it.id != op.id) return@map it
        val renamed = isRename(op, it)
        val known = if (renamed) catalog.find(op.item!!) else null
        it.copy(
            item = when {
                renamed -> known?.item ?: tidyName(op.item!!)
                else -> op.item?.trim()?.ifBlank { null } ?: it.item
            },
            quantity = op.quantity ?: it.quantity,
            category = op.category ?: it.category.ifBlank { known?.category.orEmpty() },
            notes = op.notes ?: it.notes,
            done = op.done ?: it.done,
        )
    }
    is PendingOp.Delete -> filterNot { it.id == op.id }
    is PendingOp.ClearDone -> filterNot { it.done }
    is PendingOp.Forget -> this
}

private fun isRename(op: PendingOp.Update, current: ShoppingItem): Boolean =
    !op.item.isNullOrBlank() && normalizeName(op.item) != normalizeName(current.item)

/**
 * The list and the catalog as they will be once the queued changes reach the sheet. Anything
 * added (or renamed to) is learned into the catalog right away, so it autocompletes immediately,
 * offline too, and keeps doing so after it's ticked off or cleared.
 */
fun applyPending(
    items: List<ShoppingItem>,
    catalog: List<CatalogEntry>,
    ops: List<PendingOp>,
): Pair<List<ShoppingItem>, List<CatalogEntry>> =
    ops.fold(items to catalog) { (i, c), op -> i.applyOp(op, c) to c.learnFrom(op, i) }

fun List<ShoppingItem>.applyOps(ops: List<PendingOp>, catalog: List<CatalogEntry> = emptyList()): List<ShoppingItem> =
    applyPending(this, catalog, ops).first

/** Mirrors the server's catalog learning for one queued change (`itemsBefore` = list before it). */
fun List<CatalogEntry>.learnFrom(op: PendingOp, itemsBefore: List<ShoppingItem>): List<CatalogEntry> = when (op) {
    is PendingOp.Add -> {
        val alreadyListed = itemsBefore.any { it.id == op.id } ||
            itemsBefore.any { !it.done && normalizeName(it.item) == normalizeName(op.item) }
        // Like the server: an add that just updates an item already on the list isn't counted again.
        if (alreadyListed || op.item.isBlank()) this else learn(op.item, op.category, op.quantity)
    }
    is PendingOp.Update -> {
        val current = itemsBefore.firstOrNull { it.id == op.id }
        if (current == null || !isRename(op, current)) this
        else learn(op.item!!, op.category ?: current.category, op.quantity ?: current.quantity)
    }
    is PendingOp.Forget -> filterNot { normalizeName(it.item) == normalizeName(op.item) }
    else -> this
}

private fun List<CatalogEntry>.learn(name: String, category: String, quantity: String): List<CatalogEntry> {
    val existing = find(name) ?: return this + CatalogEntry(
        item = tidyName(name),
        category = category.trim(),
        defaultQuantity = quantity.trim(),
        timesAdded = 1,
    )
    return map {
        if (it !== existing) it else it.copy(
            timesAdded = it.timesAdded + 1,
            category = category.trim().ifBlank { it.category },
            defaultQuantity = quantity.trim().ifBlank { it.defaultQuantity },
        )
    }
}

/** After the server merges an add into an existing item, later queued ops must point at that item. */
fun List<PendingOp>.remapId(from: String, to: String): List<PendingOp> = if (from == to) this else map { op ->
    when (op) {
        is PendingOp.Update -> if (op.id == from) op.copy(id = to) else op
        is PendingOp.Delete -> if (op.id == from) op.copy(id = to) else op
        else -> op
    }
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
