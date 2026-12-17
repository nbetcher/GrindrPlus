package com.grindrplus.tools.bundler.remote

import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts
import net.schmizz.sshj.xfer.FileSystemFile
import java.io.File
import java.io.StringReader
import java.security.PublicKey
import java.util.EnumSet

/**
 * The server folder over SFTP (sshj), key login only.
 *
 * Secrets stay secret: the private key is read from memory and never written to disk; the server is trusted only
 * if its host key is one of the keys in [knownHostsLine]; and no message ever holds a setting's value (host, port,
 * user, key, host key line or root folder), only the setting's name. Messages name paths relative to the root only.
 */
class SftpRemote(
    host: String,
    port: Int,
    user: String,
    privateKey: String,
    knownHostsLine: String,
    private val root: String,
) : Remote {
    private val ssh = SSHClient(DefaultConfig())
    private val sftp: SFTPClient = open(host, port, user, privateKey, knownHostsLine)

    private fun open(host: String, port: Int, user: String, privateKey: String, knownHosts: String): SFTPClient {
        try {
            val verifier = PinnedHostKey(knownHosts)
            ssh.addHostKeyVerifier(verifier)
            ssh.connectTimeout = 30_000
            ssh.timeout = 120_000
            try {
                ssh.connect(host, port)
            } catch (e: Exception) {
                if (verifier.refused) error("The server's host key does not match GRINDR_SFTP_KNOWN_HOSTS")
                error("Could not connect to the server in GRINDR_SFTP_HOST and GRINDR_SFTP_PORT (${e.javaClass.simpleName})")
            }
            val keys = try {
                // Content, not a file name: the three-argument form reads the key text itself.
                ssh.loadKeys(privateKey, null, null).also { it.getPrivate(); it.getPublic() }
            } catch (e: Exception) {
                error("Could not read the private key in GRINDR_SFTP_KEY (it must have no passphrase)")
            }
            try {
                ssh.authPublickey(user, keys)
            } catch (e: Exception) {
                error("The server did not accept the key in GRINDR_SFTP_KEY for the user in GRINDR_SFTP_USER")
            }
            val client = try {
                ssh.newSFTPClient()
            } catch (e: Exception) {
                error("The server did not start a file transfer (SFTP) session")
            }
            // Don't copy local file modes: temp files are owner-only, and the web server must be able to read uploads.
            client.fileTransfer.preserveAttributes = false
            return client
        } catch (e: Exception) {
            runCatching { ssh.disconnect() }
            throw e
        }
    }

    override fun exists(path: String): Boolean = io("check $path") { sftp.statExistence(full(path)) != null }

    override fun download(path: String, to: File) = io("download $path") {
        sftp.get(full(path), FileSystemFile(to))
    }

    override fun upload(from: File, path: String) = io("upload $path") {
        val folder = full(path).substringBeforeLast('/', "")
        if (folder.isNotEmpty() && sftp.statExistence(folder) == null) sftp.mkdirs(folder)
        sftp.put(FileSystemFile(from), full(path))
    }

    override fun rename(from: String, to: String) = io("move $from to $to") {
        val target = full(to)
        if (sftp.statExistence(target) == null) {
            sftp.rename(full(from), target)
        } else {
            // Plain SFTP rename refuses an existing target; OpenSSH's posix-rename replaces it in one step.
            if (!sftp.sftpEngine.supportsServerExtension("posix-rename", "openssh.com")) {
                error("The server can't replace $to in one step (it needs OpenSSH's posix-rename)")
            }
            sftp.rename(full(from), target, EnumSet.of(RenameFlags.OVERWRITE))
        }
    }

    override fun delete(path: String) = io("delete $path") { sftp.rm(full(path)) }

    override fun close() {
        runCatching { sftp.close() }
        runCatching { ssh.disconnect() }
    }

    private fun full(path: String): String {
        require(path.isNotEmpty() && !path.startsWith("/") && path.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "Bad server path: $path"
        }
        return if (root.endsWith("/")) root + path else "$root/$path"
    }

    /** Runs one server step; a failure becomes one plain line that names the step, never a setting's value. */
    private inline fun <T> io(what: String, block: () -> T): T = try {
        block()
    } catch (e: IllegalStateException) {
        throw e
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: SFTPException) {
        val reason = e.statusCode?.name?.lowercase()?.replace('_', ' ') ?: "refused"
        error("Could not $what on the server ($reason)")
    } catch (e: Exception) {
        error("Could not $what on the server (${e.javaClass.simpleName})")
    }

    /**
     * Trusts the server only if it shows one of the keys in the pinned known_hosts text. The host name part of the
     * line is not used: the text is pinned for exactly this connection, so the key is what matters.
     * `@revoked` and `@cert-authority` lines are ignored, never trusted.
     */
    private class PinnedHostKey(knownHosts: String) : HostKeyVerifier {
        private val entries: List<OpenSSHKnownHosts.KnownHostEntry> = knownHosts.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("@") }
            .flatMap { line -> runCatching { OpenSSHKnownHosts(StringReader(line)).entries() }.getOrDefault(emptyList()) }
            .filter { it is OpenSSHKnownHosts.HostEntry && it.type != KeyType.UNKNOWN }

        /** Set when the server showed a key that is not pinned. */
        @Volatile var refused = false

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

    companion object {
        const val HOST = "GRINDR_SFTP_HOST"
        const val PORT = "GRINDR_SFTP_PORT"
        const val USER = "GRINDR_SFTP_USER"
        const val KEY = "GRINDR_SFTP_KEY"
        const val KNOWN_HOSTS = "GRINDR_SFTP_KNOWN_HOSTS"
        const val ROOT = "GRINDR_SFTP_ROOT"

        /** Connects with the settings in [env]. A missing or blank one is named; its value never appears. */
        fun fromEnv(env: Map<String, String> = System.getenv()): SftpRemote {
            fun setting(name: String): String = env[name]?.takeIf { it.isNotBlank() } ?: error("Missing setting $name")
            val host = setting(HOST).trim()
            val port = setting(PORT).trim().toIntOrNull()?.takeIf { it in 1..65535 }
                ?: error("$PORT is not a port number")
            val user = setting(USER).trim()
            val key = setting(KEY)
            val knownHosts = setting(KNOWN_HOSTS)
            val root = setting(ROOT).trim()
            return SftpRemote(host, port, user, key, knownHosts, root)
        }
    }
}
