package com.sharedlist.shopping.domain

import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.PendingOp
import com.sharedlist.shopping.data.ShoppingItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListLogicTest {
    private val catalog = listOf(
        CatalogEntry("Milk", "Dairy & Eggs", "2", timesAdded = 9, lastAdded = "2026-12-01"),
        CatalogEntry("Mild cheddar", "Dairy & Eggs", timesAdded = 2),
        CatalogEntry("Almond milk", "Dairy & Eggs", timesAdded = 1),
        CatalogEntry("Bread", "Bakery", timesAdded = 5),
        CatalogEntry("Bananas", "Fruit & Veg", timesAdded = 0),
    )

    @Test
    fun `empty query suggests usuals by popularity, excluding items already on the list`() {
        val onList = listOf(ShoppingItem(id = "1", item = "milk"))
        val result = suggest("", catalog, onList).map { it.item }
        assertEquals(listOf("Bread", "Mild cheddar", "Almond milk"), result)
    }

    @Test
    fun `typed query ranks prefix matches above word and substring matches`() {
        val result = suggest("mil", catalog, emptyList()).map { it.item }
        assertEquals(listOf("Milk", "Mild cheddar", "Almond milk"), result)
    }

    @Test
    fun `ticked items are suggested again`() {
        val onList = listOf(ShoppingItem(id = "1", item = "Milk", done = true))
        assertEquals("Milk", suggest("mi", catalog, onList).first().item)
    }

    @Test
    fun `quick entry parsing`() {
        assertEquals(QuickEntry("milk", "2"), parseQuickEntry("2 milk"))
        assertEquals(QuickEntry("eggs", "12"), parseQuickEntry("eggs x12"))
        assertEquals(QuickEntry("flour", "500g"), parseQuickEntry("500g flour"))
        assertEquals(QuickEntry("chopped tomatoes", "3 tins"), parseQuickEntry("3 tins chopped tomatoes"))
        assertEquals(QuickEntry("lemons", "2"), parseQuickEntry("2x lemons"))
        assertEquals(QuickEntry("Bread"), parseQuickEntry("  Bread "))
        assertNull(parseQuickEntry("   "))
    }

    @Test
    fun `shared recipe text becomes entries`() {
        val text = "Ingredients:\n- 2 onions\n- 400g chickpeas\n\n• garlic, ginger"
        val items = parseSharedText(text).map { it.item }
        assertEquals(listOf("onions", "chickpeas", "garlic", "ginger"), items)
    }

    @Test
    fun `add op appends with catalog spelling and category`() {
        val list = emptyList<ShoppingItem>().applyOp(PendingOp.Add("op", "id1", "milk", by = "Sam"), catalog)
        assertEquals(1, list.size)
        assertEquals("Milk", list[0].item)
        assertEquals("Dairy & Eggs", list[0].category)
        assertEquals("Sam", list[0].addedBy)
    }

    @Test
    fun `add op merges into an unticked item with the same name`() {
        val start = listOf(ShoppingItem(id = "a", item = "Eggs", notes = "large"))
        val list = start.applyOp(PendingOp.Add("op", "b", " EGGS ", quantity = "12", notes = "free range"))
        assertEquals(1, list.size)
        assertEquals("12", list[0].quantity)
        assertEquals("large; free range", list[0].notes)
    }

    @Test
    fun `add op is idempotent by id`() {
        val start = listOf(ShoppingItem(id = "a", item = "Eggs", done = true))
        assertEquals(start, start.applyOp(PendingOp.Add("op", "a", "Eggs")))
    }

    @Test
    fun `update, delete and clearDone ops`() {
        val start = listOf(
            ShoppingItem(id = "a", item = "Eggs"),
            ShoppingItem(id = "b", item = "Milk"),
            ShoppingItem(id = "c", item = "Tea"),
        )
        val ops = listOf(
            PendingOp.Update("1", "a", done = true),
            PendingOp.Update("2", "b", quantity = "2"),
            PendingOp.Delete("3", "c"),
        )
        val after = start.applyOps(ops)
        assertEquals(listOf("a" to true, "b" to false), after.map { it.id to it.done })
        assertEquals("2", after[1].quantity)
        assertEquals(listOf("b"), after.applyOp(PendingOp.ClearDone("4")).map { it.id })
    }

    @Test
    fun `remapping ids after a server-side merge`() {
        val ops = listOf(PendingOp.Update("1", "client", done = true), PendingOp.Delete("2", "client"), PendingOp.Delete("3", "other"))
        val remapped = ops.remapId("client", "server")
        assertEquals(listOf("server", "server", "other"), remapped.map { (it as? PendingOp.Update)?.id ?: (it as PendingOp.Delete).id })
    }

    @Test
    fun `forget removes from local catalog`() {
        val result = applyPending(emptyList(), catalog, listOf(PendingOp.Forget("1", "milk"))).second
        assertTrue(result.none { it.item == "Milk" })
    }

    @Test
    fun `a new item autocompletes immediately and after it is ticked off and cleared`() {
        val ops = listOf(
            PendingOp.Add("1", "d1", "  dragon   fruit ", quantity = "2", category = "Fruit & Veg"),
            PendingOp.Update("2", "d1", done = true),
        )
        val (items, learned) = applyPending(emptyList(), catalog, ops)
        assertEquals("Dragon fruit", items.single().item)
        val entry = learned.single { it.item == "Dragon fruit" }
        assertEquals(listOf("Fruit & Veg", "2"), listOf(entry.category, entry.defaultQuantity))
        assertEquals(1, entry.timesAdded)
        // Ticked: suggested again when typing.
        assertEquals("Dragon fruit", suggest("drag", learned, items).single().item)
        // Cleared: still in the catalog.
        val (afterClear, catalogAfterClear) = applyPending(items, learned, listOf(PendingOp.ClearDone("3")))
        assertTrue(afterClear.isEmpty())
        assertEquals("Dragon fruit", suggest("drag", catalogAfterClear, afterClear).single().item)
        // And it shows up among the usuals (times_added > 0).
        assertTrue(suggest("", catalogAfterClear, afterClear, limit = 10).any { it.item == "Dragon fruit" })
    }

    @Test
    fun `re-adding a known item bumps its count, merging into an open one does not`() {
        val once = applyPending(emptyList(), catalog, listOf(PendingOp.Add("1", "a", "bread"))).second
        assertEquals(6, once.single { it.item == "Bread" }.timesAdded)
        val open = listOf(ShoppingItem(id = "x", item = "Bread"))
        val merged = applyPending(open, catalog, listOf(PendingOp.Add("1", "a", "bread", quantity = "2"))).second
        assertEquals(5, merged.single { it.item == "Bread" }.timesAdded)
    }

    @Test
    fun `renaming an item learns the new name`() {
        val start = listOf(ShoppingItem(id = "a", item = "Milk", category = "Dairy & Eggs"))
        val (items, learned) = applyPending(start, catalog, listOf(PendingOp.Update("1", "a", item = "oat milk")))
        assertEquals("Oat milk", items.single().item)
        assertEquals("Dairy & Eggs", learned.single { it.item == "Oat milk" }.category)
        // Renaming to a known item adopts its spelling; a case-only change isn't a rename.
        val (items2, learned2) = applyPending(start, catalog, listOf(PendingOp.Update("1", "a", item = "almond MILK")))
        assertEquals("Almond milk", items2.single().item)
        assertEquals(2, learned2.single { it.item == "Almond milk" }.timesAdded)
        val (_, learned3) = applyPending(start, catalog, listOf(PendingOp.Update("1", "a", item = "MILK")))
        assertEquals(catalog, learned3)
    }

    @Test
    fun `grouping puts Other last and ticked items separately`() {
        val items = listOf(
            ShoppingItem(id = "1", item = "Zucchini", category = "Fruit & Veg"),
            ShoppingItem(id = "2", item = "Thing"),
            ShoppingItem(id = "3", item = "Apples", category = "Fruit & Veg"),
            ShoppingItem(id = "4", item = "Bread", category = "Bakery"),
            ShoppingItem(id = "5", item = "Milk", category = "Dairy", done = true),
        )
        val (groups, done) = groupForDisplay(items)
        assertEquals(listOf("Bakery", "Fruit & Veg", OTHER_CATEGORY), groups.map { it.first })
        assertEquals(listOf("Apples", "Zucchini"), groups[1].second.map { it.item })
        assertEquals(listOf("5"), done.map { it.id })
    }
}
