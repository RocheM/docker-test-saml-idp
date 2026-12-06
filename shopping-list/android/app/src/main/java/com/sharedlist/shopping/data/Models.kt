package com.sharedlist.shopping.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ShoppingItem(
    val id: String,
    val item: String,
    val quantity: String = "",
    val category: String = "",
    val notes: String = "",
    @SerialName("added_by") val addedBy: String = "",
    @SerialName("added_at") val addedAt: String = "",
    val done: Boolean = false,
    @SerialName("done_at") val doneAt: String = "",
)

@Serializable
data class CatalogEntry(
    val item: String,
    val category: String = "",
    @SerialName("default_quantity") val defaultQuantity: String = "",
    @SerialName("times_added") val timesAdded: Int = 0,
    @SerialName("last_added") val lastAdded: String = "",
)

/** Response of `action=list`. */
@Serializable
data class ListResponse(
    val ok: Boolean,
    val code: String? = null,
    val error: String? = null,
    val items: List<ShoppingItem> = emptyList(),
    val catalog: List<CatalogEntry> = emptyList(),
)

/** Response of a write action (add/update/delete/...). */
@Serializable
data class OpResponse(
    val ok: Boolean,
    val code: String? = null,
    val error: String? = null,
    val item: ShoppingItem? = null,
    val merged: Boolean = false,
)

/**
 * A change made on this phone that still has to reach the sheet. Kept in an outbox so the
 * app works with no signal (e.g. in the back of a supermarket) and catches up later.
 */
@Serializable
sealed interface PendingOp {
    val opId: String

    @Serializable
    @SerialName("add")
    data class Add(
        override val opId: String,
        val id: String,
        val item: String,
        val quantity: String = "",
        val category: String = "",
        val notes: String = "",
        val by: String = "",
    ) : PendingOp

    @Serializable
    @SerialName("update")
    data class Update(
        override val opId: String,
        val id: String,
        val item: String? = null,
        val quantity: String? = null,
        val category: String? = null,
        val notes: String? = null,
        val done: Boolean? = null,
    ) : PendingOp

    @Serializable
    @SerialName("delete")
    data class Delete(override val opId: String, val id: String) : PendingOp

    @Serializable
    @SerialName("clearDone")
    data class ClearDone(override val opId: String) : PendingOp

    @Serializable
    @SerialName("forget")
    data class Forget(override val opId: String, val item: String) : PendingOp
}

/** Everything persisted on the phone between launches. */
@Serializable
data class LocalState(
    val serverItems: List<ShoppingItem> = emptyList(),
    val catalog: List<CatalogEntry> = emptyList(),
    val outbox: List<PendingOp> = emptyList(),
    val lastSyncMillis: Long = 0L,
)

val AppJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}
