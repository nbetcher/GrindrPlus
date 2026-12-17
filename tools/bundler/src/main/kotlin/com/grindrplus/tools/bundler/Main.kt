package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.remote.Remote
import com.grindrplus.tools.bundler.remote.SftpRemote
import com.grindrplus.tools.bundler.sources.AdbSource
import com.grindrplus.tools.bundler.sources.ApkeepSource
import com.grindrplus.tools.bundler.sources.BundleSource
import com.grindrplus.tools.bundler.sources.FileSource
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Exit codes: 0 done; 1 the job could not be done (bad command, download or adb failed, file can't be written,
 * anything else); 2 the bundle was refused (not Grindr, wrong version, missing part, damaged).
 * Every failure ends as one plain line on stderr, never a stack trace.
 */
const val EXIT_OK = 0
const val EXIT_ERROR = 1
const val EXIT_REFUSED = 2

/** Command-line options as `--name value` pairs. */
class Options(private val values: Map<String, String>) {
    fun get(name: String): String? = values[name]
    fun require(name: String): String = values[name] ?: throw UsageError("Missing --$name")

    companion object {
        /** Parses `--name value` pairs; any name not in [allowed], or given twice, is a usage error. */
        fun parse(args: List<String>, allowed: Set<String>): Options {
            val values = mutableMapOf<String, String>()
            var i = 0
            while (i < args.size) {
                val arg = args[i]
                if (!arg.startsWith("--") || arg.length <= 2) throw UsageError("Unexpected: $arg")
                val name = arg.removePrefix("--")
                if (name !in allowed) throw UsageError("Unknown option: $arg")
                if (name in values) throw UsageError("$arg is given twice")
                val value = args.getOrNull(i + 1) ?: throw UsageError("Missing a value after $arg")
                values[name] = value
                i += 2
            }
            return Options(values)
        }
    }
}

class UsageError(message: String) : Exception(message)

/** A command: the options it accepts and the function that runs it. */
class Command(val options: Set<String>, val run: (Options, PrintStream) -> Unit)

/** One function per command. Add new commands here. */
val COMMANDS: Map<String, Command> = mapOf(
    "fetch" to Command(setOf("version", "out", "abi"), ::fetchCommand),
    "phone" to Command(setOf("out", "abi"), ::phoneCommand),
    "file" to Command(setOf("in", "out", "abi"), ::fileCommand),
    "latest" to Command(setOf("abi"), ::latestCommand),
    "stage" to Command(setOf("zip", "version-code"), ::stageCommand),
    "publish" to Command(setOf("version-code", "table"), ::publishCommand),
)

/**
 * Opens the server for `stage` and `publish`. Settings come from GRINDR_SFTP_* environment variables; tests swap this.
 */
var openRemote: () -> Remote = { SftpRemote.fromEnv() }

private const val USAGE = """Usage:
  bundler fetch --version <name> --out <zip> [--abi <abi>]
  bundler phone --out <zip> [--abi <abi>]
  bundler file --in <path> --out <zip> [--abi <abi>]
  bundler latest
  bundler stage --zip <zip> --version-code <n>
  bundler publish --version-code <n> --table <json>"""

fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), System.out, System.err))
}

fun runCli(args: List<String>, out: PrintStream, err: PrintStream): Int {
    val command = args.firstOrNull()?.let { COMMANDS[it] }
    if (command == null) {
        err.println(USAGE)
        return EXIT_ERROR
    }
    return try {
        command.run(Options.parse(args.drop(1), command.options), out)
        out.flush()
        EXIT_OK
    } catch (e: BundleRejected) {
        err.println(e.message)
        EXIT_REFUSED
    } catch (e: UsageError) {
        err.println(e.message)
        err.println(USAGE)
        EXIT_ERROR
    } catch (e: IllegalStateException) {
        err.println(e.message ?: "Something went wrong")
        EXIT_ERROR
    } catch (e: Exception) {
        err.println("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
        EXIT_ERROR
    }
}

fun fetchCommand(options: Options, out: PrintStream) {
    val version = options.require("version")
    bundleFrom(ApkeepSource(version), expectVersionName = version, options = options, out = out)
}

fun phoneCommand(options: Options, out: PrintStream) {
    bundleFrom(AdbSource(), expectVersionName = null, options = options, out = out)
}

fun fileCommand(options: Options, out: PrintStream) {
    bundleFrom(FileSource(File(options.require("in"))), expectVersionName = null, options = options, out = out)
}

fun latestCommand(options: Options, out: PrintStream) {
    out.print(CanonicalJson.write(mapOf("versionName" to ApkeepSource.latestVersionName())))
}

fun stageCommand(options: Options, out: PrintStream) {
    val zip = File(options.require("zip"))
    val versionCode = versionCodeOption(options)
    if (!zip.isFile) throw UsageError("No such file: ${zip.path}")
    openRemote().use { remote -> Publish.stage(remote, zip, versionCode) }
    out.print(CanonicalJson.write(mapOf("versionCode" to versionCode)))
}

fun publishCommand(options: Options, out: PrintStream) {
    val versionCode = versionCodeOption(options)
    val table = File(options.require("table"))
    if (!table.isFile) throw UsageError("No such file: ${table.path}")
    val workDir = Files.createTempDirectory("grindr-publish").toFile()
    try {
        openRemote().use { remote -> Publish.publish(remote, versionCode, table, workDir) }
    } finally {
        workDir.deleteRecursively()
    }
    out.print(CanonicalJson.write(mapOf("versionCode" to versionCode)))
}

private fun versionCodeOption(options: Options): Long =
    options.require("version-code").toLongOrNull()?.takeIf { it > 0 } ?: throw UsageError("--version-code must be a number")

/** Get a bundle, check it, repack it to `--out`, then print its version as JSON. */
private fun bundleFrom(source: BundleSource, expectVersionName: String?, options: Options, out: PrintStream) {
    val target = File(options.require("out"))
    val abi = options.get("abi") ?: "arm64-v8a"
    val workDir = Files.createTempDirectory("grindr-bundler").toFile()
    try {
        val bundle = source.fetch(workDir)
        val facts = BundleCheck.verify(bundle, expectVersionName, requiredAbi = abi)
        Repacker.repack(bundle, facts, target)
        out.print(CanonicalJson.write(mapOf("versionCode" to facts.versionCode, "versionName" to facts.versionName)))
    } finally {
        workDir.deleteRecursively()
    }
}
