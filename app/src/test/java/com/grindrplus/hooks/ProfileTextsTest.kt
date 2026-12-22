package com.grindrplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The texts "Profile details" writes into Grindr's profiles. */
class ProfileTextsTest {
    @Test
    fun blockedName_getsTheIdOnce() {
        assertEquals("Tom (123)", BlockedNames.withId("Tom", "123"))
        assertEquals("Tom (123)", BlockedNames.withId("Tom (123)", "123"))
        assertEquals("Tom (25) (123)", BlockedNames.withId("Tom (25)", "123"))
    }

    @Test
    fun blockedName_withoutANameIsTheId() {
        assertEquals("123", BlockedNames.withId(null, "123"))
        assertEquals("123", BlockedNames.withId("", "123"))
        assertEquals("123", BlockedNames.withId("123", "123"))
    }

    @Test
    fun blockedName_idIsReadFromTheEnd() {
        assertEquals("123456789", BlockedNames.idFrom("Tom (25) (123456789)"))
        assertEquals("123456789", BlockedNames.idFrom("123456789"))
        assertNull(BlockedNames.idFrom("Tom (he)"))
        assertNull(BlockedNames.idFrom(""))
    }

    @Test
    fun boosting_isMarkedOnce() {
        assertEquals("Online (Boosting)", withBoostingMark("Online"))
        assertEquals("Online (Boosting)", withBoostingMark("Online (Boosting)"))
        assertEquals("Boosting", withBoostingMark(null))
        assertEquals("Boosting", withBoostingMark(" "))
        assertEquals("Boosting", withBoostingMark("Boosting"))
    }

    @Test
    fun bmi_labelsChangeAtTheUsualLimits() {
        assertEquals("Underweight", bmiLabel(18.4))
        assertEquals("Normal weight", bmiLabel(18.5))
        assertEquals("Normal weight", bmiLabel(24.95))
        assertEquals("Overweight", bmiLabel(25.0))
        assertEquals("Obese", bmiLabel(30.0))
        assertNull(bmiLabel(Double.POSITIVE_INFINITY))
        assertNull(bmiLabel(Double.NaN))
    }

    @Test
    fun emptyStandIn_hasNoNameOfItsOwn() {
        assertTrue(isEmptyProfile(null, "123"))
        assertTrue(isEmptyProfile("", "123"))
        assertTrue(isEmptyProfile("123", "123")) // the ID was put there when the page was drawn before
        assertFalse(isEmptyProfile("Tom", "123"))
    }
}
