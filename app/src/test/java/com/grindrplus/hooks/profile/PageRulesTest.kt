package com.grindrplus.hooks.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class PageRulesTest {
    private fun check(
        stillBound: Boolean = true,
        filledId: String? = null,
        attached: Boolean = true,
        looks: Int = 1
    ) = checkPage(stillBound, "1", filledId, attached, looks)

    @Test
    fun anEmptyPageOnScreenIsReported() {
        assertEquals(PageCheck.REPORT, check())
        assertEquals(PageCheck.REPORT, check(filledId = "2")) // still shows the profile before it
    }

    @Test
    fun aFilledPageIsFine() {
        assertEquals(PageCheck.FORGET, check(filledId = "1"))
    }

    @Test
    fun aPageBoundToSomeoneElseIsForgotten() {
        assertEquals(PageCheck.FORGET, check(stillBound = false))
    }

    @Test
    fun aPageNotOnScreenIsLookedAtAgainForAWhile() {
        assertEquals(PageCheck.LOOK_AGAIN, check(attached = false))
        assertEquals(PageCheck.LOOK_AGAIN, check(attached = false, looks = PAGE_MAX_LOOKS - 1))
        assertEquals(PageCheck.FORGET, check(attached = false, looks = PAGE_MAX_LOOKS))
    }

    @Test
    fun stepsHaveNames() {
        assertEquals("not known", pageStepName(null))
        assertEquals("1 (genders)", pageStepName(1))
        assertEquals("3 (explicit-images setting)", pageStepName(3))
        assertEquals("6 (insights)", pageStepName(6))
        assertEquals("3 (explicit-images setting)", pageStepName(3 or Int.MIN_VALUE)) // marked as being resumed
        assertEquals("42", pageStepName(42))
    }
}
