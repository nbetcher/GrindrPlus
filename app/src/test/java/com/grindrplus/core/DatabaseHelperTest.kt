package com.grindrplus.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseHelperTest {
    @Test fun walHeader_onlyWhenBothVersionsAreTwo() {
        assertTrue(DatabaseHelper.isWalHeader(2, 2))
        assertFalse(DatabaseHelper.isWalHeader(1, 1))
        assertFalse(DatabaseHelper.isWalHeader(2, 1))
        assertFalse(DatabaseHelper.isWalHeader(-1, -1))
    }
}
