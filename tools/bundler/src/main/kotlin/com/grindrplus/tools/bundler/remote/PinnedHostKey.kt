package com.grindrplus.tools.bundler.remote

import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts
import java.io.StringReader
import java.security.PublicKey

/**
 * Trusts the server only if it shows one of the keys in the pinned known_hosts text (GRINDR_SFTP_KNOWN_HOSTS).
 * The host name part of a line is not used: the text is pinned for exactly this connection, so the key is what
 * matters. Comments, `@revoked` and `@cert-authority` lines, and lines that can't be read are never trusted.
 */
internal class PinnedHostKey(knownHosts: String) : HostKeyVerifier {
    private val entries: List<OpenSSHKnownHosts.KnownHostEntry> = knownHosts.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("@") }
        .flatMap { line -> runCatching { OpenSSHKnownHosts(StringReader(line)).entries() }.getOrDefault(emptyList()) }
        .filter { it is OpenSSHKnownHosts.HostEntry && it.type != KeyType.UNKNOWN }

    /** Set when the server showed a key that is not pinned. */
    @Volatile var refused = false
        private set

    init {
        if (entries.isEmpty()) error("GRINDR_SFTP_KNOWN_HOSTS has no usable host key line")
    }

    override fun verify(hostname: String?, port: Int, key: PublicKey?): Boolean {
        val ok = key != null && entries.any { runCatching { it.verify(key) }.getOrDefault(false) }
        if (!ok) refused = true
        return ok
    }

    /** Ask the server for the pinned key types, so it doesn't offer one we can't check. */
    override fun findExistingAlgorithms(hostname: String?, port: Int): List<String> =
        entries.map { it.type.toString() }.distinct()
}
