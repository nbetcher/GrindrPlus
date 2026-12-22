package com.grindrplus.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.grindrplus.core.Constants
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.KeyStoreUtils
import timber.log.Timber
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides who may talk to the manager's [BridgeService]: the manager itself, Grindr, and the
 * clones the manager made, and only when they are signed with the manager's own key (patched
 * installs and clones) or Grindr's official certificate (Play Store Grindr under LSPosed), or
 * when this manager is their installer of record (its key may since have been lost; their
 * certificate is then recorded as trusted).
 */
object CallerGate {
    private const val TAG = "CallerGate"
    private const val GRINDR_OFFICIAL_CERT_SHA1 = "823f5a17c33b16b4775480b31607e7df35d67af8"
    private const val DECISION_TTL_MS = 60_000L

    private data class Decision(val allowed: Boolean, val atMs: Long)

    private val decisions = ConcurrentHashMap<Int, Decision>()

    /**
     * Pure rule. Certificate fingerprints are lowercase hex SHA-1 without colons.
     * [installedByManager]: one of the caller's allowed packages was installed by this manager.
     */
    fun isAllowed(
        isOwnUid: Boolean,
        callerPackages: List<String>,
        callerCertSha1s: Set<String>,
        allowedPackages: Set<String>,
        trustedCertSha1s: Set<String>,
        installedByManager: Boolean = false
    ): Boolean {
        if (isOwnUid) return true
        if (callerPackages.none { it in allowedPackages }) return false
        if (installedByManager) return true
        return callerCertSha1s.any { it in trustedCertSha1s }
    }

    /**
     * Checks the current binder caller and throws [SecurityException] if it isn't allowed.
     * With [ownUidOnly], only the manager's own process passes. When the check itself fails it
     * throws [IllegalStateException] instead ("try again"), and nothing is remembered.
     */
    fun enforce(context: Context, ownUidOnly: Boolean = false) {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return
        if (ownUidOnly) {
            throw SecurityException("Only the GrindrPlus manager may do this (uid $uid)")
        }

        val now = SystemClock.elapsedRealtime()
        val cached = decisions[uid]
        val allowed = if (cached != null && now - cached.atMs < DECISION_TTL_MS) {
            cached.allowed
        } else {
            val identity = Binder.clearCallingIdentity()
            val decision = try {
                decide(context, uid)
            } finally {
                Binder.restoreCallingIdentity(identity)
            } ?: throw IllegalStateException("Couldn't check the caller, try again")
            decisions[uid] = Decision(decision, now)
            decision
        }

        if (!allowed) {
            throw SecurityException("Caller uid $uid is not allowed to use the GrindrPlus bridge")
        }
    }

    /** The packages owned by the current binder caller (empty for the manager's own calls). */
    fun callerPackages(context: Context): List<String> {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return emptyList()
        return context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
    }

    /** `null` when it couldn't be checked: that must not count as a refusal. */
    private fun decide(context: Context, uid: Int): Boolean? {
        return try {
            val pm = context.packageManager
            val packages = pm.getPackagesForUid(uid)?.toList().orEmpty()
            if (packages.isEmpty()) return null
            val certsByPackage = packages.associateWith { certSha1s(pm, it) }
            val certs = certsByPackage.values.flatMap { it.orEmpty() }.toSet()
            val allowedPackages = setOf(Constants.GRINDR_PACKAGE_NAME) +
                    AppCloneUtils.getExistingClones(context)
            val keyStore = KeyStoreUtils(context)
            val trusted = buildSet {
                add(GRINDR_OFFICIAL_CERT_SHA1)
                addAll(keyStore.knownCertificateSha1s())
            }
            val installedByManager = packages.any { pkg ->
                pkg in allowedPackages && installerOf(pm, pkg) == context.packageName
            }

            if (!installedByManager &&
                packages.any { it in allowedPackages && certsByPackage[it] == null }
            ) {
                Timber.tag(TAG).w("Could not read the certificates of caller uid=$uid")
                return null
            }

            isAllowed(false, packages, certs, allowedPackages, trusted, installedByManager).also { allowed ->
                if (!allowed) {
                    Timber.tag(TAG).w("Refused caller uid=$uid packages=$packages")
                } else if (installedByManager && certs.none { it in trusted }) {
                    // This manager installed it: remember its key so it stays trusted.
                    keyStore.recordCertificateSha1s(certs)
                    Timber.tag(TAG).i("Trusted caller uid=$uid installed by this manager; recorded its certificate")
                }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Could not check caller uid=$uid")
            null
        }
    }

    /** The installer of record of [packageName], or `null` when unknown. */
    @Suppress("DEPRECATION")
    private fun installerOf(pm: PackageManager, packageName: String): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val info = pm.getInstallSourceInfo(packageName)
            info.installingPackageName ?: info.initiatingPackageName
        } else {
            pm.getInstallerPackageName(packageName)
        }
    } catch (_: Exception) {
        null
    }

    /** `null` when they can't be read. */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    internal fun certSha1s(pm: PackageManager, packageName: String): List<String>? {
        return try {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo ?: return null
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
            }
            signatures.orEmpty().map { sha1Hex(it.toByteArray()) }
        } catch (_: Exception) {
            null
        }
    }

    internal fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}
