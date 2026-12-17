package com.grindrplus.manager.utils

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Helper class for installing APK files using the PackageInstaller API
 */
class SessionInstaller {
    companion object {
        private const val TAG = "SessionInstaller"
        private const val ACTION_INSTALL_COMPLETE = "com.grindrplus.INSTALL_COMPLETE"
        private const val DEFAULT_BUFFER_SIZE = 8192

        /** How long to wait for the install to finish, including the user's confirmation. */
        private const val INSTALL_TIMEOUT_MS = 10 * 60 * 1000L
    }

    /**
     * Install multiple APK files (split APKs) using PackageInstaller
     *
     * @param context Any context; the application context is used for the result receiver
     * @param apks List of APK files to install
     * @param silent Whether to install silently (requires privileged permissions)
     * @param callback Optional callback to report success/failure
     * @return True if installation was successful, false otherwise
     */
    suspend fun installApks(
        context: Context,
        apks: List<File>,
        silent: Boolean = false,
        callback: ((success: Boolean, message: String) -> Unit)? = null,
        log: (String) -> Unit,
    ): Boolean {
        val result = withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
            awaitInstall(context.applicationContext, apks, silent, callback, log)
        }
        if (result == null) {
            val message = "Install timed out: no answer from the system installer"
            Timber.tag(TAG).e(message)
            log("ERROR: $message")
            callback?.invoke(false, message)
            throw IOException(message)
        }
        return result
    }

    private suspend fun awaitInstall(
        context: Context,
        apks: List<File>,
        silent: Boolean,
        callback: ((success: Boolean, message: String) -> Unit)?,
        log: (String) -> Unit,
    ): Boolean = suspendCancellableCoroutine { continuation ->
        if (apks.isEmpty()) {
            val message = "No APK files provided."
            Timber.tag(TAG).e(message)
            callback?.invoke(false, message)
            continuation.resumeWithException(IOException(message))
            return@suspendCancellableCoroutine
        }

        // Validate all APK files exist
        val missingApks = apks.filter { !it.exists() || it.length() <= 0 }
        if (missingApks.isNotEmpty()) {
            val message =
                "Missing or empty APK files: ${missingApks.joinToString { it.absolutePath }}"
            Timber.tag(TAG).e(message)
            log("ERROR: $message")
            callback?.invoke(false, message)
            continuation.resumeWithException(IOException(message))
            return@suspendCancellableCoroutine
        }

        val packageInstaller = context.packageManager.packageInstaller

        // Create installation session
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

        // Create the session
        val sessionId = try {
            packageInstaller.createSession(params)
        } catch (e: IOException) {
            val message = "Failed to create install session: ${e.message}"
            Timber.tag(TAG).e(e, message)
            log("ERROR: $message")
            callback?.invoke(false, message)
            continuation.resumeWithException(e)
            return@suspendCancellableCoroutine
        }

        val finished = AtomicBoolean(false)

        // Process for completion
        val installCompleteReceiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                // Ignore results for any other session.
                val resultSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (resultSessionId != sessionId) {
                    Timber.tag(TAG).w("Ignoring install result for session $resultSessionId")
                    return
                }

                fun finish(success: Boolean, message: String) {
                    if (!finished.compareAndSet(false, true)) return
                    unregisterQuietly(context, this)
                    callback?.invoke(success, message)
                    resumeOnce(continuation, success, message)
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
                            finish(true, "Installation successful")
                        }

                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            Timber.tag(TAG).d("Installation requires user confirmation")
                            log("DEBUG: Installation requires user confirmation")
                            val confirmationIntent =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    intent.getParcelableExtra(
                                        Intent.EXTRA_INTENT,
                                        Intent::class.java
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                                }
                            if (confirmationIntent == null) {
                                val errorMsg = "Missing confirmation intent"
                                log("ERROR: $errorMsg")
                                Timber.tag(TAG).e(errorMsg)
                                finish(false, errorMsg)
                                return
                            }

                            val installer = systemInstallerFor(context, confirmationIntent)
                            if (installer == null) {
                                val errorMsg = "The install prompt is not from the system installer"
                                log("ERROR: $errorMsg")
                                Timber.tag(TAG).e(errorMsg)
                                finish(false, errorMsg)
                                return
                            }

                            confirmationIntent.component = installer
                            confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            try {
                                context.startActivity(confirmationIntent)
                                // Don't complete the coroutine yet - wait for final result
                            } catch (e: Exception) {
                                val errorMsg = "Failed to start installer activity: ${e.message}"
                                log("ERROR: $errorMsg")
                                Timber.tag(TAG).e(e, errorMsg)
                                finish(false, errorMsg)
                            }
                        }

                        PackageInstaller.STATUS_FAILURE,
                        PackageInstaller.STATUS_FAILURE_ABORTED,
                        PackageInstaller.STATUS_FAILURE_BLOCKED,
                        PackageInstaller.STATUS_FAILURE_CONFLICT,
                        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
                        PackageInstaller.STATUS_FAILURE_INVALID,
                        PackageInstaller.STATUS_FAILURE_STORAGE,
                            -> {
                            val errorMsg = "Installation failed: $message (code: $status)"
                            Timber.tag(TAG).e(errorMsg)
                            finish(false, errorMsg)
                        }

                        else -> {
                            val errorMsg = "Unknown status code: $status - $message"
                            Timber.tag(TAG).e(errorMsg)
                            finish(false, errorMsg)
                        }
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in broadcast receiver")
                    finish(false, "Error processing installation result: ${e.message}")
                }
            }
        }

        continuation.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                unregisterQuietly(context, installCompleteReceiver)
                try {
                    packageInstaller.abandonSession(sessionId)
                } catch (_: Exception) {
                }
            }
        }

        try {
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

            ContextCompat.registerReceiver(
                context,
                installCompleteReceiver,
                IntentFilter(ACTION_INSTALL_COMPLETE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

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
        } catch (e: Exception) {
            if (!finished.compareAndSet(false, true)) return@suspendCancellableCoroutine

            try {
                packageInstaller.abandonSession(sessionId)
            } catch (_: Exception) {
            }

            unregisterQuietly(context, installCompleteReceiver)

            val message = "Installation failed: ${e.message}"
            Timber.tag(TAG).e(e, message)
            callback?.invoke(false, message)
            continuation.resumeWithException(e)
        }
    }

    private fun resumeOnce(
        continuation: CancellableContinuation<Boolean>,
        success: Boolean,
        message: String
    ) {
        if (!continuation.isActive) return
        if (success) continuation.resume(true) else continuation.resumeWithException(IOException(message))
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
    private fun systemInstallerFor(context: Context, intent: Intent): android.content.ComponentName? {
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
