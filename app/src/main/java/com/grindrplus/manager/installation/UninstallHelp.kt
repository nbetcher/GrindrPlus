package com.grindrplus.manager.installation

import com.grindrplus.manager.UninstallReason

/** Whether uninstalling Grindr would help after a failed install, going by Android's error name in [message]. */
internal fun uninstallReasonFor(message: String): UninstallReason? = when {
    message.contains("VERSION_DOWNGRADE") -> UninstallReason.NEWER_VERSION
    message.contains("INCOMPATIBLE") -> UninstallReason.SIGNATURE
    else -> null
}
