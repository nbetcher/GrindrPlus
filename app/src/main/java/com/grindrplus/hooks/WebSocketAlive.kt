package com.grindrplus.hooks

import android.app.AlarmManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers.callMethod

/**
 * Holds back Grindr's own "the app went to the background" step until the chosen time is up, then lets
 * it run. Until then Grindr looks after its connection exactly as it does in front (login, network
 * loss, reconnecting), and at the end it disconnects once, its own way. Nothing else is touched.
 *
 * Grindr calls that step on the main thread; the timers and the clean-up run there too, so the state
 * needs no locks.
 */
class WebSocketAlive : Hook(
    "Keep Alive WebSocket",
    "Keep the connection alive for a while after Grindr loses focus so messages still arrive. Uses more battery.",
    defaultOn = false,
) {
    companion object {
        const val KEEP_ALIVE_MINUTES_KEY = "websocket_keep_alive_minutes"
        const val DEFAULT_KEEP_ALIVE_MINUTES = 30
        const val MAX_KEEP_ALIVE_MINUTES = 1440 // 24h: keeps the hold battery-bounded
        const val KEEP_ALIVE_MAX_FRACTION = 0.10
        const val KEEP_ALIVE_PLACE = "webSocket.keepAlive"
        private const val ALARM_TAG = "grindrplus.keepAlive"

        // Android stretches shorter windows to this anyway.
        private const val ALARM_WINDOW_MS = 600_000L

        /** True while the mod itself runs the held step. Shared, so a reloaded hook lets it through too. */
        private var letThrough = false
    }

    private class Held(val observer: Any, val owner: Any?)

    private val window = KeepAliveWindow()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var held: Held? = null
    private var unhooks: List<XC_MethodHook.Unhook> = emptyList()

    private val timer = Runnable { checkDeadline() }
    private val alarm = AlarmManager.OnAlarmListener { checkDeadline() }

    private fun now() = SystemClock.elapsedRealtime()

    override fun init() {
        val observer = findClass(GrindrNames.name(K.NETWORK_WEB_SOCKET_APP_OBSERVER))

        val onStop = observer.hook("onStop", HookStage.BEFORE) { param ->
            if (letThrough || !isHookEnabled()) return@hook
            hold(param.thisObject() as Any, param.args().getOrNull(0))
            param.setResult(null)
        }
        val onStart = observer.hook("onStart", HookStage.BEFORE) { release() }
        unhooks = onStop.toList() + onStart
    }

    override fun cleanup() {
        // May be called from another thread.
        mainHandler.post {
            unhooks.forEach { it.unhook() }
            unhooks = emptyList()
            endHold()
        }
    }

    private fun hold(observer: Any, owner: Any?) {
        held = Held(observer, owner)
        // Already holding: the first deadline stands.
        if (window.isOpen(now())) return

        val minutes = (Config.get(KEEP_ALIVE_MINUTES_KEY, DEFAULT_KEEP_ALIVE_MINUTES) as? Number ?: DEFAULT_KEEP_ALIVE_MINUTES)
            .toInt().coerceIn(1, MAX_KEEP_ALIVE_MINUTES)
        // Within 10% of the chosen minutes, off the hidden install seed, fresh each time.
        val durationMs = HumanDelay.jitterWithin(KEEP_ALIVE_PLACE, minutes * 60_000L, KEEP_ALIVE_MAX_FRACTION)
        val start = now()
        window.openFor(start, durationMs)
        mainHandler.removeCallbacks(timer)
        mainHandler.postDelayed(timer, durationMs)
        setAlarm(start + durationMs)
        logd("Keep alive: holding the connection (about $minutes min)")
    }

    /** The handler's clock stands still while the phone sleeps; the alarm's doesn't. */
    private fun setAlarm(deadlineMs: Long) {
        try {
            alarmManager()?.setWindow(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, deadlineMs, ALARM_WINDOW_MS, ALARM_TAG, alarm, mainHandler
            )
        } catch (t: Throwable) {
            logw("Keep alive: no alarm, the hold can end late while the phone sleeps: ${t.message}")
        }
    }

    private fun alarmManager(): AlarmManager? = GrindrPlus.context.getSystemService(AlarmManager::class.java)

    /** Forgets the held step and stops both timers. */
    private fun release() {
        held = null
        window.close()
        mainHandler.removeCallbacks(timer)
        try {
            alarmManager()?.cancel(alarm)
        } catch (t: Throwable) {
            logw("Keep alive: couldn't cancel the alarm: ${t.message}")
        }
    }

    private fun checkDeadline() {
        if (held == null) return
        val left = window.remaining(now())
        if (left > 0) {
            mainHandler.removeCallbacks(timer)
            mainHandler.postDelayed(timer, left)
        } else {
            endHold()
        }
    }

    /** Runs the held step now: Grindr sees it is in the background and disconnects by itself. */
    private fun endHold() {
        val step = held ?: return
        release()
        letThrough = true
        try {
            callMethod(step.observer, "onStop", step.owner)
            logd("Keep alive: time is up, Grindr disconnects")
        } catch (t: Throwable) {
            loge("Keep alive: couldn't end the hold: ${t.message}")
        } finally {
            letThrough = false
        }
    }
}
