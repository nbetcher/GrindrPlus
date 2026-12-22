package com.grindrplus.core

import com.grindrplus.core.Utils.bmiFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BmiTest {
    @Test
    fun metricInAnyLanguage() {
        assertEquals(22.86, bmiFrom("70 kg", "175 cm")!!, 0.01)
        assertEquals(22.86, bmiFrom("70 \u043A\u0433", "175 \u0441\u043C")!!, 0.01)
        // Arabic digits.
        assertEquals(22.86, bmiFrom("\u0667\u0660", "\u0661\u0667\u0665")!!, 0.01)
    }

    @Test
    fun feetAndInches() {
        assertEquals(22.74, bmiFrom("154 lb", "5'9\"")!!, 0.01)
        assertEquals(22.74, bmiFrom("154 lbs", "5'9\"")!!, 0.01)
        assertEquals(30.07, bmiFrom("154 lbs", "5'")!!, 0.01)
    }

    @Test
    fun nothingToReadGivesNothing() {
        assertNull(bmiFrom("", "175 cm"))
        assertNull(bmiFrom("70 kg", ""))
        assertNull(bmiFrom("70 kg", "0 cm"))
    }
}
