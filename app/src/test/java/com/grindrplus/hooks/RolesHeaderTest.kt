package com.grindrplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The roles-header substitution (Enable unlimited on newer Grindr) must REPLACE the L-Grindr-Roles header, never
 * ADD it: a request Grindr sends without that header stays unchanged, and other headers are never touched.
 */
class RolesHeaderTest {
    @Test
    fun rewritesOnlyWhenPresent() {
        // Present -> rewritten to the empty-roles text.
        assertEquals("[]", RolesHeader.rewrittenValue("Plus,Xtra,Unlimited"))
        assertEquals("[]", RolesHeader.rewrittenValue(""))
        // Absent -> leave the request alone.
        assertNull(RolesHeader.rewrittenValue(null))
    }

    @Test
    fun presentHeaderBecomesEmptyAndOthersUntouched() {
        val before = mapOf(
            "Authorization" to "Bearer token",
            RolesHeader.NAME to "Plus,Xtra",
            "L-Device-Info" to "device"
        )
        val after = RolesHeader.apply(before)
        assertEquals("[]", after[RolesHeader.NAME])
        assertEquals("Bearer token", after["Authorization"])
        assertEquals("device", after["L-Device-Info"])
        assertEquals(before.size, after.size)
    }

    @Test
    fun absentHeaderLeavesEveryHeaderUntouched() {
        val before = mapOf(
            "Authorization" to "Bearer token",
            "L-Device-Info" to "device"
        )
        assertEquals(before, RolesHeader.apply(before))
    }
}
