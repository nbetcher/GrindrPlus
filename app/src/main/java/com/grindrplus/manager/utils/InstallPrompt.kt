package com.grindrplus.manager.utils

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.grindrplus.R
import com.grindrplus.manager.MainActivity
import java.lang.ref.WeakReference

/**
 * Opens Android's install prompt. Android silently drops it when this app isn't on screen, and patching takes
 * minutes, so the user is often elsewhere by then. The prompt then waits: a notification says so, and it opens
 * as soon as the manager is on screen again.
 *
 * Only used on the main thread, except [clear].
 */
internal object InstallPrompt : Application.ActivityLifecycleCallbacks {
    private const val CHANNEL_ID = "install_prompt"
    private const val NOTIFICATION_ID = 1002

    private class Waiting(val intent: Intent, val onError: (Exception) -> Unit)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var watching = false
    private var onScreen = WeakReference<Activity>(null)
    private var waiting: Waiting? = null

    /** Starts following whether the manager is on screen. Call it from the page that starts installs. */
    fun watch(activity: Activity) {
        if (watching) return
        watching = true
        activity.application.registerActivityLifecycleCallbacks(this)
        val resumed = (activity as? LifecycleOwner)?.lifecycle?.currentState
            ?.isAtLeast(Lifecycle.State.RESUMED) ?: true
        if (resumed) onScreen = WeakReference(activity)
    }

    /** Opens [intent] now, or once the manager is on screen. [onError] hears about a failed start. */
    fun show(context: Context, intent: Intent, onError: (Exception) -> Unit) {
        val prompt = Waiting(intent, onError)
        val activity = onScreen.get()
        if (activity != null) {
            open(activity, prompt)
        } else {
            waiting = prompt
            showNotification(context)
        }
    }

    /** Forgets a prompt that is still waiting: its install is over. */
    fun clear(context: Context) {
        mainHandler.post {
            waiting = null
            cancelNotification(context)
        }
    }

    private fun open(activity: Activity, prompt: Waiting) {
        try {
            activity.startActivity(prompt.intent)
        } catch (e: Exception) {
            prompt.onError(e)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        onScreen = WeakReference(activity)
        val prompt = waiting ?: return
        // Forgotten first: closing the prompt brings the manager back, which must not open it again.
        waiting = null
        cancelNotification(activity)
        open(activity, prompt)
    }

    override fun onActivityPaused(activity: Activity) {
        if (onScreen.get() === activity) onScreen.clear()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}

    private fun manager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun cancelNotification(context: Context) = manager(context).cancel(NOTIFICATION_ID)

    /** Android ignores it without the notification permission; the prompt still opens on returning. */
    private fun showNotification(context: Context) {
        val notifications = manager(context)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Installs", NotificationManager.IMPORTANCE_HIGH)
        )
        // The launch intent follows whichever launcher entry is enabled (the camouflage alias
        // disables MainActivity's own one).
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Ready to install")
            .setContentText("Tap to continue.")
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notifications.notify(NOTIFICATION_ID, notification)
    }
}
