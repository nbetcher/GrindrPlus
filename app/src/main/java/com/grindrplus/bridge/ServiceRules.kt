package com.grindrplus.bridge

import org.json.JSONObject

/** What asks for the background service to be started. */
internal enum class StartTrigger { BOOT, UPDATE, CHECK, MANAGER_OPENED }

/** One of Android's notes on why a manager process ended, without the Android type. */
internal data class ExitRecord(val time: Long, val reason: Int, val importance: Int, val text: String)

/** [ORDINARY] is the fallback for when Android doesn't allow [EXACT]. */
internal enum class AlarmKind { EXACT, ORDINARY }

/**
 * Decides when [BridgeService] should run and how its end is explained in the log. Only plain
 * values go in and out, so the rules can be tested without a phone.
 */
internal object ServiceRules {
    const val CHECK_EVERY_MS = 15 * 60_000L
    const val SWITCH_KEY = "keep_service_running"

    /** For the phone's count of its restarts, when it can't be read or wasn't saved. */
    const val UNKNOWN_BOOT = -1

    /** Android's `ApplicationExitInfo.REASON_USER_REQUESTED`. */
    private const val REASON_USER_REQUESTED = 10

    /** Keeps the log readable after a night with many short-lived processes. */
    private const val MAX_LOGGED_EXITS = 5

    /**
     * Android 15 and newer also send the boot message when an app leaves the force-stopped state,
     * for example because Grindr connected to it. So a [StartTrigger.BOOT] is only a check when the
     * phone hasn't restarted since a stop was last cleared. If in doubt, it did restart.
     */
    fun realTrigger(trigger: StartTrigger, clearedInBoot: Int, currentBoot: Int): StartTrigger {
        val sameBoot = currentBoot != UNKNOWN_BOOT && clearedInBoot == currentBoot
        return if (trigger == StartTrigger.BOOT && sameBoot) StartTrigger.CHECK else trigger
    }

    /**
     * After "Stop" the service stays off until the phone restarts or the user opens the app; the
     * regular check and an update are not the user asking for it.
     */
    fun shouldStart(
        trigger: StartTrigger,
        keepRunning: Boolean,
        inForeground: Boolean,
        stoppedByUser: Boolean
    ): Boolean {
        if (!keepRunning || inForeground) return false
        return when (trigger) {
            StartTrigger.BOOT, StartTrigger.MANAGER_OPENED -> true
            StartTrigger.UPDATE, StartTrigger.CHECK -> !stoppedByUser
        }
    }

    /** With the switch off, a bind enters the foreground as it did before the switch existed. */
    fun foregroundOnBind(keepRunning: Boolean, stoppedByUser: Boolean): Boolean =
        !keepRunning || !stoppedByUser

    /**
     * Only an explicit `false` turns it off: right after a boot the settings may not be readable
     * yet, and that must not keep the service from starting.
     */
    fun keepRunning(settingsText: String?): Boolean {
        if (settingsText.isNullOrBlank()) return true
        return runCatching { JSONObject(settingsText).opt(SWITCH_KEY) != false }.getOrDefault(true)
    }

    /**
     * The "Stop" button in Android's list of active apps, or a Force Stop. Android uses the same
     * reason for other things, such as swiping the app away, so its text has to match too.
     */
    fun isUserStop(record: ExitRecord): Boolean =
        record.reason == REASON_USER_REQUESTED &&
                (record.text.contains("fully stop", ignoreCase = true) || isForceStop(record))

    /**
     * Android writes "stop com.grindrplus due to from pid 1234"; for an update or a removal
     * something else follows "due to". A phone maker's app killer can look the same.
     */
    private fun isForceStop(record: ExitRecord): Boolean =
        record.reason == REASON_USER_REQUESTED &&
                record.text.contains("due to from pid", ignoreCase = true)

    /**
     * [alreadyMarked] keeps a "Stop" known after Android has dropped its record, because Android
     * only keeps the latest few. Records up to [clearedAt] no longer count.
     */
    fun stoppedByUser(alreadyMarked: Boolean, clearedAt: Long, records: List<ExitRecord>): Boolean =
        alreadyMarked || records.any { it.time > clearedAt && isUserStop(it) }

    /**
     * The newest exits that aren't in the log yet, oldest first. After the clock was set back,
     * a [lastLogged] later than [now] doesn't count, and records later than [now] wait until the
     * clock has passed them; otherwise they would be logged again every time.
     */
    fun toLog(records: List<ExitRecord>, lastLogged: Long, now: Long): List<ExitRecord> {
        val after = if (lastLogged > now) 0L else lastLogged
        return records
            .filter { it.time > after && it.time <= now }
            .sortedBy { it.time }
            .takeLast(MAX_LOGGED_EXITS)
    }

    /** The log line for [record]; [time] is its time, already written out for the reader. */
    fun exitLine(record: ExitRecord, time: String): String =
        "Service ended $time: ${exitWords(record)} (reason ${record.reason}, importance ${record.importance})"

    /** The numbers are the `REASON_` values of Android's `ApplicationExitInfo`. */
    private fun exitWords(record: ExitRecord): String = when (record.reason) {
        1 -> "it closed itself"
        2 -> "Android or the phone maker ended it"
        3 -> "Android needed memory"
        4, 5 -> "it crashed"
        6 -> "it stopped responding"
        7 -> "it failed to start"
        8 -> "a permission was changed"
        9 -> "it used too much battery or processor time"
        REASON_USER_REQUESTED -> when {
            isForceStop(record) -> "Force Stop, by the user or the phone"
            isUserStop(record) -> "stopped by the user"
            else -> "closed on request"
        }
        11 -> "the phone's user was switched off"
        12 -> "something it needs ended"
        13 -> "Android ended it"
        14 -> "it was frozen"
        16 -> "the app was updated"
        else -> "unknown"
    }

    fun alarmKind(mayBeExact: Boolean): AlarmKind =
        if (mayBeExact) AlarmKind.EXACT else AlarmKind.ORDINARY

    /** Title and text of the permanent notification, which must not give the disguise away. */
    fun notificationText(disguised: Boolean): Pair<String, String> =
        if (disguised) {
            "CalculatorPlus" to "Running in the background"
        } else {
            "GrindrPlus" to "Background service active"
        }
}
