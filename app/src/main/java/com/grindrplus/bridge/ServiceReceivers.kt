package com.grindrplus.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/** Starts the background service with the phone and after an update of GrindrPlus. */
class ServiceStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trigger = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> StartTrigger.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> StartTrigger.UPDATE
            else -> return
        }
        reactInBackground(context, trigger)
    }
}

/** The regular check, set as an alarm by [ServiceKeeper]. */
class ServiceCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        reactInBackground(context, StartTrigger.CHECK)
}

/** Off the main thread, because it reads files. Android allows 10 seconds, far more than it needs. */
private fun BroadcastReceiver.reactInBackground(context: Context, trigger: StartTrigger) {
    val pending = goAsync()
    thread(name = "ServiceKeeper") {
        try {
            ServiceKeeper.react(context, trigger)
        } finally {
            pending.finish()
        }
    }
}
