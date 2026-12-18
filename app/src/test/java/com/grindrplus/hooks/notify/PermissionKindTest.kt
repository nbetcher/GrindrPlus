package com.grindrplus.hooks.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionKindTest {
    private enum class Kind { NOTIFICATIONS, LOCATION, CAMERA }

    @Test
    fun onlyNotificationsIsAnswered() {
        assertTrue(PermissionKind.isNotifications(Kind.NOTIFICATIONS))
        assertFalse(PermissionKind.isNotifications(Kind.LOCATION))
        assertFalse(PermissionKind.isNotifications(Kind.CAMERA))
    }

    @Test
    fun nullOrOtherTypeIsNotAnswered() {
        assertFalse(PermissionKind.isNotifications(null))
        assertFalse(PermissionKind.isNotifications("NOTIFICATIONS"))
        assertFalse(PermissionKind.isNotifications(42))
    }
}
