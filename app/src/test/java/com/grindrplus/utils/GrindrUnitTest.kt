package com.grindrplus.utils

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class GrindrUnitTest {
    @Test
    fun findsUnitByShape() {
        // The test's own class loader sees the test's Kotlin, so the answer is that Kotlin's Unit.
        assertSame(Unit, grindrUnit(GrindrUnitTest::class.java.classLoader!!))
    }

    @Test
    fun noKotlinGivesNull() {
        // A class loader with no parent and no classes of its own: kotlin.Unit can't be loaded through it.
        val empty = object : ClassLoader(null) {}
        assertNull(grindrUnit(empty))
    }
}
