package com.grindrplus.bridge

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.grindrplus.core.LogLevel
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps [BridgeService] running in the manager: starts it, sets the regular check that brings it
 * back, and logs why it ended. What to do is decided by [ServiceRules]. Nothing here throws.
 */
internal object ServiceKeeper {
    private const val TAG = "ServiceKeeper"
    private const val STOPPED = "stopped"
    private const val CLEARED_AT = "cleared_at"
    private const val LAST_LOGGED = "last_logged"

    /**
     * Held while the saved state is read and changed: the service, the receivers and the screen
     * can all come at once. Never call [BridgeService] while holding it, that has its own locks.
     */
    private val stateLock = Any()

    private val ordinaryAlarmLogged = AtomicBoolean(false)

    /** Starts the service if it should run now, and sets the next check. */
    fun react(context: Context, trigger: StartTrigger): Unit =
        react(context, trigger, keepRunning(context))

    /** [on] is passed along because the settings file may not have the new value yet. */
    fun switchChanged(context: Context, on: Boolean) {
        if (on) react(context, StartTrigger.MANAGER_OPENED, keepRunning = true) else cancelCheck(context)
    }

    private fun react(context: Context, trigger: StartTrigger, keepRunning: Boolean) {
        try {
            if (trigger == StartTrigger.BOOT) clearStopped(context)
            // Asked every time, also when the answer changes nothing now: Android soon drops the
            // record of a "Stop", so it has to be noted while it is there.
            val stopped = stoppedByUser(context)
            if (ServiceRules.shouldStart(trigger, keepRunning, BridgeService.isInForeground, stopped)) {
                start(context)
            }
        } catch (e: Exception) {
            log(context, LogLevel.WARNING, "Background service not checked: ${e.javaClass.simpleName}")
        } finally {
            // Whatever happened above: each check sets the next one.
            updateCheck(context, keepRunning)
        }
    }

    /** Also makes a running service post its notification again. Android may refuse the start. */
    fun start(context: Context) {
        try {
            ContextCompat.startForegroundService(context, Intent(context, BridgeService::class.java))
        } catch (e: Exception) {
            log(context, LogLevel.WARNING, "Background service not started: ${e.javaClass.simpleName}")
        }
    }

    /** Answered on the main thread, so the settings file is only read after a "Stop". */
    fun foregroundOnBind(context: Context): Boolean = try {
        val stopped = stoppedByUser(context)
        ServiceRules.foregroundOnBind(!stopped || keepRunning(context), stopped)
    } catch (e: Exception) {
        Timber.tag(TAG).w(e, "Couldn't tell whether the user stopped the service")
        true
    }

    /** The service was asked to start: after a "Stop" that means the user is back. */
    fun startCommandReceived(context: Context) {
        try {
            clearStopped(context)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Couldn't save that the service was started")
        }
        updateCheck(context, keepRunning(context))
    }

    /** Logs why the manager's process ended, for each time that isn't in the log yet. */
    fun logExits(context: Context) {
        try {
            val exits = synchronized(stateLock) {
                val state = state(context)
                val found = ServiceRules.toLog(
                    exitRecords(context), state.getLong(LAST_LOGGED, 0L), System.currentTimeMillis()
                )
                if (found.isNotEmpty()) {
                    state.edit(commit = true) { putLong(LAST_LOGGED, found.last().time) }
                }
                found
            }
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            exits.forEach {
                log(context, LogLevel.INFO, ServiceRules.exitLine(it, format.format(Date(it.time))))
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Couldn't log why the service ended")
        }
    }

    private fun keepRunning(context: Context): Boolean =
        ServiceRules.keepRunning(BridgeService.settingsText(context))

    private fun state(context: Context): SharedPreferences =
        context.getSharedPreferences("service_keeper", Context.MODE_PRIVATE)

    private fun clearStopped(context: Context) = synchronized(stateLock) {
        state(context).edit(commit = true) {
            putBoolean(STOPPED, false)
            putLong(CLEARED_AT, System.currentTimeMillis())
        }
    }

    private fun stoppedByUser(context: Context): Boolean = synchronized(stateLock) {
        val state = state(context)
        val now = System.currentTimeMillis()
        var clearedAt = state.getLong(CLEARED_AT, 0L)
        if (clearedAt > now) {
            // The clock was set back: a "Stop" from now on must count again.
            clearedAt = now
            state.edit { putLong(CLEARED_AT, now) }
        }

        val marked = state.getBoolean(STOPPED, false)
        // Records from before the clock was set back lie in the future and say nothing.
        val records = if (marked) emptyList() else exitRecords(context).filter { it.time <= now }
        val stopped = ServiceRules.stoppedByUser(marked, clearedAt, records)
        if (stopped && !marked) state.edit(commit = true) { putBoolean(STOPPED, true) }
        stopped
    }

    /** Android keeps these from version 11 on. */
    private fun exitRecords(context: Context): List<ExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return try {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, 0)
                .map { ExitRecord(it.timestamp, it.reason, it.importance, it.description.orEmpty()) }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Couldn't read why the process ended")
            emptyList()
        }
    }

    private fun updateCheck(context: Context, keepRunning: Boolean) =
        if (keepRunning) setCheck(context) else cancelCheck(context)

    /** Replaces the check already set, if any. Doesn't wake a sleeping phone. */
    private fun setCheck(context: Context) {
        try {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val at = SystemClock.elapsedRealtime() + ServiceRules.CHECK_EVERY_MS
            val check = checkIntent(context)
            val exact = ServiceRules.alarmKind(mayBeExact(alarms)) == AlarmKind.EXACT &&
                    setExact(alarms, at, check)
            if (exact) return

            alarms.set(AlarmManager.ELAPSED_REALTIME, at, check)
            if (ordinaryAlarmLogged.compareAndSet(false, true)) {
                log(
                    context, LogLevel.WARNING,
                    "Exact alarms not allowed: the service may not come back by itself"
                )
            }
        } catch (e: Exception) {
            log(context, LogLevel.WARNING, "Next service check not set: ${e.javaClass.simpleName}")
        }
    }

    /** `false` when Android refuses after all. */
    private fun setExact(alarms: AlarmManager, at: Long, check: PendingIntent): Boolean = try {
        alarms.setExact(AlarmManager.ELAPSED_REALTIME, at, check)
        true
    } catch (_: SecurityException) {
        false
    }

    private fun mayBeExact(alarms: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    private fun cancelCheck(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java).cancel(checkIntent(context))
        } catch (e: Exception) {
            log(context, LogLevel.WARNING, "Service check not cancelled: ${e.javaClass.simpleName}")
        }
    }

    private fun checkIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, ServiceCheckReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Not through `Logger`: that only reaches the log file once a screen was opened. */
    private fun log(context: Context, level: LogLevel, message: String) =
        BridgeService.writeToLog(context, level, message)
}
