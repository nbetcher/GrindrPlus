package com.grindrplus.utils

/**
 * Runs one step that must never stop what comes after it, such as an early hook set up before the mod has
 * attached to Grindr. Plain Kotlin (no Xposed), so it can be tested on its own.
 */
object Guard {
    /**
     * Runs [block]. If it throws anything at all, writes "Skipped [label]: <reason>" through [log] and returns
     * false; otherwise returns true. A [log] that throws is ignored too, so nothing ever leaves this call.
     */
    fun step(label: String, log: (String) -> Unit, block: () -> Unit): Boolean =
        try {
            block()
            true
        } catch (t: Throwable) {
            try {
                log("Skipped $label: ${reason(t)}")
            } catch (_: Throwable) {
                // nothing more can be done; the caller must still go on
            }
            false
        }

    /** A short reason for logs: the error's message, or its type when it has none. */
    private fun reason(t: Throwable): String {
        val message = try {
            t.message
        } catch (_: Throwable) {
            null
        }
        return message?.takeIf { it.isNotBlank() }?.take(200) ?: t.javaClass.simpleName
    }
}
