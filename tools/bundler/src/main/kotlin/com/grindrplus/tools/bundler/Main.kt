package com.grindrplus.tools.bundler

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

/** Exit codes: 0 done, 1 something went wrong (bad command, missing program), 2 the bundle was refused. */
const val EXIT_OK = 0
const val EXIT_ERROR = 1
const val EXIT_REFUSED = 2

/** Command-line options as `--name value` pairs. */
class Options(private val values: Map<String, String>) {
    fun get(name: String): String? = values[name]
    fun require(name: String): String = values[name] ?: throw UsageError("Missing --$name")

    companion object {
        fun parse(args: List<String>): Options {
            val values = mutableMapOf<String, String>()
            var i = 0
            while (i < args.size) {
                val arg = args[i]
                if (!arg.startsWith("--") || arg.length <= 2) throw UsageError("Unexpected: $arg")
                val value = args.getOrNull(i + 1) ?: throw UsageError("Missing a value after $arg")
                values[arg.removePrefix("--")] = value
                i += 2
            }
            return Options(values)
        }
    }
}

class UsageError(message: String) : Exception(message)

/** One function per command. Add new commands here. */
val COMMANDS: Map<String, (Options, PrintStream) -> Unit> = mapOf(
    "fetch" to ::fetchCommand,
    "phone" to ::phoneCommand,
    "file" to ::fileCommand,
    "latest" to ::latestCommand,
)

private const val USAGE = """Usage:
  bundler fetch --version <name> --out <zip> [--abi <abi>]
  bundler phone --out <zip> [--abi <abi>]
  bundler file --in <path> --out <zip> [--abi <abi>]
  bundler latest"""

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
        command(Options.parse(args.drop(1)), out)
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
        err.println(e.message)
        EXIT_ERROR
    } catch (e: IllegalArgumentException) {
        err.println(e.message)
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
