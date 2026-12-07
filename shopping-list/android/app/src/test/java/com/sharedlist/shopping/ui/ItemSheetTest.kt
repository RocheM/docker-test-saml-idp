package com.sharedlist.shopping.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ItemSheetTest {
    @Test
    fun `quantity stepper counts whole numbers and leaves measures alone`() {
        assertEquals("3", stepQuantity("2", +1))
        assertEquals("1", stepQuantity("2", -1))
        assertNull(stepQuantity("1", -1)) // can't go below one
        assertEquals("2", stepQuantity("", +1)) // blank means one
        assertNull(stepQuantity("", -1))
        assertEquals("3 tins", stepQuantity("2 tins", +1))
        assertEquals("1 pack", stepQuantity("2 pack", -1))
        assertNull(stepQuantity("500g", +1)) // a measure, not a count
        assertNull(stepQuantity("1.5kg", +1))
        assertNull(stepQuantity("half", +1))
    }
}
