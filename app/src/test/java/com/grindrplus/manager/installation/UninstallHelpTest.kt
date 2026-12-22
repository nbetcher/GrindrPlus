package com.grindrplus.manager.installation

import com.grindrplus.manager.UninstallReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UninstallHelpTest {
    @Test
    fun knowsWhenUninstallingGrindrHelps() {
        assertEquals(
            UninstallReason.NEWER_VERSION,
            uninstallReasonFor("Installation failed: INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected (code: 4)"),
        )
        assertEquals(
            UninstallReason.SIGNATURE,
            uninstallReasonFor("Installation failed: INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match"),
        )
        assertNull(uninstallReasonFor("Installation failed: INSTALL_FAILED_INSUFFICIENT_STORAGE"))
    }
}
