package com.grindrplus.core

/** What to do about the "Reset local database on next start" switch. */
enum class ResetStep { RUN, ONLY_SWITCH_OFF, NOTHING }

/**
 * One wish, one reset. [request] is the number the manager stored when the switch was turned on;
 * [started] is the last number a reset was started for, as written down on this phone (null: never).
 *
 * Only live settings count: the saved copy may still say "on" long after the reset was done or the
 * user changed their mind.
 */
fun resetStep(source: SettingsSource, switchedOn: Boolean, request: Long, started: String?): ResetStep = when {
    source != SettingsSource.LIVE || !switchedOn -> ResetStep.NOTHING
    // Done before, only turning the switch off got lost.
    started?.trim() == request.toString() -> ResetStep.ONLY_SWITCH_OFF
    else -> ResetStep.RUN
}
