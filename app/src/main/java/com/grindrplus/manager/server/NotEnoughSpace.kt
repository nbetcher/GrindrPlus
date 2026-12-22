package com.grindrplus.manager.server

import java.io.IOException

/** The phone has no room left. The message is plain language and is shown as is. */
class NotEnoughSpace(
    message: String = "Not enough free space. Free up some space and try again."
) : IOException(message)

/** True when [error], or something that caused it, says the storage is full: Android writes "ENOSPC" then. */
internal fun isStorageFull(error: Throwable): Boolean =
    generateSequence(error) { it.cause }
        .take(10)
        .any { it is IOException && it.message?.contains("ENOSPC") == true }
