package com.grindrplus.manager.utils

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Helper class for installing APK files using the PackageInstaller API
 */
class SessionInstaller {
    companion object {
        private const val TAG = "SessionInstaller"
        private const val ACTION_INSTALL_COMPLETE = "com.grindrplus.INSTALL_COMPLETE"
        private const val DEFAULT_BUFFER_SIZE = 8192

        /** How long to wait for the install to finish, including the user's confirmation. */
        private const val INSTALL_TIMEOUT_MS = 30 * 60 * 1000L

        /** How long to listen on after giving up: an install that was already running still finishes. */
        private const val LATE_ANSWER_MS = 30 * 1000L
    }

    /** How the install ended. */
    private class Answer(val status: Int, val message: String) {
        val success get() = status == PackageInstaller.STATUS_SUCCESS
    }

    /**
     * Install multiple APK files (split APKs) using PackageInstaller
     *
     * @param context Any context; the application context is used for the result receiver
     * @param apks List of APK files to install
     * @param silent Whether to install silently (requires privileged permissions)
     * @param callback Optional callback to report success/failure
     * @return True if installation was successful; a failure is thrown as an [IOException]
     */
    suspend fun installApks(
        context: Context,
        apks: List<File>,
        silent: Boolean = false,
        callback: ((success: Boolean, message: String) -> Unit)? = null,
        log: (String) -> Unit,
    ): Boolean {
        try {
            install(context.applicationContext, apks, silent, log)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            Timber.tag(TAG).e(e, message)
            log("ERROR: $message")
            callback?.invoke(false, message)
            throw e
        }
        callback?.invoke(true, "Installation successful")
        return true
    }

    /** Returns once Android has installed [apks]; throws when it didn't. */
    private suspend fun install(
        context: Context,
        apks: List<File>,
        silent: Boolean,
        log: (String) -> Unit,
    ) {
        if (apks.isEmpty()) throw IOException("No APK files provided.")

        val missingApks = apks.filter { !it.exists() || it.length() <= 0 }
        if (missingApks.isNotEmpty()) {
            throw IOException(
                "Missing or empty APK files: ${missingApks.joinToString { it.absolutePath }}"
            )
        }

        val packageInstaller = context.packageManager.packageInstaller

        // This app never has two installs at once, so any session still there was cut off. Each one
        // keeps a full copy of the files.
        packageInstaller.mySessions.forEach { abandonQuietly(packageInstaller, it.sessionId) }

        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setInstallReason(PackageManager.INSTALL_REASON_USER)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setInstallScenario(PackageManager.INSTALL_SCENARIO_FAST)
                    if (silent) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
            }

        val sessionId = try {
            packageInstaller.createSession(params)
        } catch (e: IOException) {
            throw IOException("Failed to create install session: ${e.message}", e)
        }

        val answer = CompletableDeferred<Answer>()
        val receiver = ResultReceiver(context, sessionId, answer, log)
        var installed = false
        try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(ACTION_INSTALL_COMPLETE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

            commit(context, packageInstaller, sessionId, apks)

            val result = withTimeoutOrNull(INSTALL_TIMEOUT_MS) { answer.await() }
                ?: run {
                    InstallPrompt.clear(context)
                    lateAnswer(packageInstaller, sessionId, answer)
                }
            if (!result.success) throw IOException(result.message)
            installed = true
        } finally {
            unregisterQuietly(context, receiver)
            InstallPrompt.clear(context)
            // Otherwise Android keeps its copy of the files for days.
            if (!installed) abandonQuietly(packageInstaller, sessionId)
        }
    }

    /** Copies [apks] into the session and hands it to Android. */
    private fun commit(
        context: Context,
        packageInstaller: PackageInstaller,
        sessionId: Int,
        apks: List<File>,
    ) {
        // The installer answers through a PendingIntent owned by this app, so the
        // broadcast arrives as this app and the receiver does not need to be exported.
        val intent = Intent(ACTION_INSTALL_COMPLETE).apply {
            setPackage(context.packageName)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, sessionId, intent, flags)

        packageInstaller.openSession(sessionId).use { session ->
            for (apk in apks) {
                Timber.tag(TAG)
                    .d("Writing APK to session: ${apk.name} (${apk.length()} bytes)")

                apk.inputStream().use { inputStream ->
                    session.openWrite(apk.name, 0, apk.length()).use { outputStream ->
                        inputStream.copyTo(outputStream, DEFAULT_BUFFER_SIZE)
                        session.fsync(outputStream)
                    }
                }
            }

            Timber.tag(TAG).d("Committing installation session...")
            session.commit(pendingIntent.intentSender)
        }
    }

    /**
     * Gives up on the session. Android doesn't cut off an install that is already running, so its answer
     * still counts for a short while.
     */
    private suspend fun lateAnswer(
        packageInstaller: PackageInstaller,
        sessionId: Int,
        answer: CompletableDeferred<Answer>,
    ): Answer {
        abandonQuietly(packageInstaller, sessionId)
        val late = withTimeoutOrNull(LATE_ANSWER_MS) { answer.await() }
        // "Aborted" is only the answer to giving up.
        return late?.takeIf { it.status != PackageInstaller.STATUS_FAILURE_ABORTED }
            ?: Answer(
                PackageInstaller.STATUS_FAILURE,
                "Install timed out: no answer from the system installer"
            )
    }

    /** Hears from Android about session [sessionId], opens its prompt, and passes the result to [answer]. */
    private inner class ResultReceiver(
        private val context: Context,
        private val sessionId: Int,
        private val answer: CompletableDeferred<Answer>,
        private val log: (String) -> Unit,
    ) : BroadcastReceiver() {
        private fun fail(message: String) {
            answer.complete(Answer(PackageInstaller.STATUS_FAILURE, message))
        }

        override fun onReceive(receiverContext: Context, intent: Intent) {
            // Ignore results for any other session.
            val resultSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            if (resultSessionId != sessionId) {
                Timber.tag(TAG).w("Ignoring install result for session $resultSessionId")
                return
            }

            try {
                val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE
                )

                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: "Unknown status"

                Timber.tag(TAG).d("Installation status: $status, message: $message")
                log("DEBUG: $message")

                when (status) {
                    PackageInstaller.STATUS_SUCCESS -> {
                        log("Installed!")
                        answer.complete(Answer(status, "Installation successful"))
                    }

                    PackageInstaller.STATUS_PENDING_USER_ACTION -> askUser(intent)

                    else -> answer.complete(
                        Answer(status, "Installation failed: $message (code: $status)")
                    )
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in broadcast receiver")
                fail("Error processing installation result: ${e.message}")
            }
        }

        private fun askUser(intent: Intent) {
            log("DEBUG: Installation requires user confirmation")
            val confirmationIntent =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
            if (confirmationIntent == null) {
                fail("Missing confirmation intent")
                return
            }

            val installer = systemInstallerFor(context, confirmationIntent)
            if (installer == null) {
                fail("The install prompt is not from the system installer")
                return
            }

            confirmationIntent.component = installer
            confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Not the end yet: the final result comes in another broadcast.
            InstallPrompt.show(context, confirmationIntent) { e ->
                fail("Failed to start installer activity: ${e.message}")
            }
        }
    }

    /** Drops a session and its copy of the files. Does nothing when it has already ended. */
    private fun abandonQuietly(packageInstaller: PackageInstaller, sessionId: Int) {
        try {
            packageInstaller.abandonSession(sessionId)
        } catch (_: Exception) {
        }
    }

    private fun unregisterQuietly(context: Context, receiver: BroadcastReceiver) {
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
    }

    /**
     * Returns the activity [intent] opens, but only when it belongs to a system app
     * (the phone's own package installer). Anything else is refused.
     */
    private fun systemInstallerFor(context: Context, intent: Intent): ComponentName? {
        val pm = context.packageManager
        val component = intent.resolveActivity(pm) ?: return null
        return try {
            val info = pm.getApplicationInfo(component.packageName, 0)
            if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0) component else null
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
