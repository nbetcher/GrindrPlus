package com.grindrplus.manager

import android.content.Context
import com.grindrplus.GrindrPlus
import com.grindrplus.bridge.BridgeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Things that live as long as the manager process, not as long as one screen.
 * A screen is recreated on rotation or a dark-mode switch; these are not.
 */
internal object ManagerProcess {
    /**
     * Install, clone and clean-up work. Never cancelled, so recreating the screen can't
     * stop an install halfway or leave the buttons stuck.
     */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var client: BridgeClient? = null

    /** The one [BridgeClient] for this process, bound with the application context. */
    fun bridgeClient(context: Context): BridgeClient {
        client?.let { return it }
        return synchronized(this) {
            val current = client
                ?: existingClient()
                ?: BridgeClient(context.applicationContext).also { GrindrPlus.bridgeClient = it }
            client = current
            current
        }
    }

    private fun existingClient(): BridgeClient? = try {
        GrindrPlus.bridgeClient
    } catch (_: UninitializedPropertyAccessException) {
        null
    }
}
