package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.sources.AdbSource
import com.grindrplus.tools.bundler.sources.ApkeepSource
import com.grindrplus.tools.bundler.sources.BundleSource
import com.grindrplus.tools.bundler.sources.FileSource
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import org.json.JSONObject
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
    "prepare" to Command(setOf("version", "table", "out", "in"), ::prepareCommand),
    "index-add" to Command(setOf("index", "entry", "out"), ::indexAddCommand),
    "index-sign" to Command(setOf("index", "key-env", "out"), ::indexSignCommand),
    "index-verify" to Command(setOf("index", "sig", "pub", "files"), ::indexVerifyCommand),
)

/** Reads an environment variable. Only `index-sign` uses it (for the private key); tests swap it. */
var readEnv: (String) -> String? = { System.getenv(it) }

private const val USAGE = """Usage:
  bundler fetch --version <name> --out <zip> [--abi <abi>]
  bundler phone --out <zip> [--abi <abi>]
  bundler file --in <path> --out <zip> [--abi <abi>]
  bundler latest
  bundler prepare --table <table.json> --out <dir> [--version <name>] [--in <bundle file>]
  bundler index-add --index <index.json|none> --entry <entry.json> --out <index.json>
  bundler index-sign --index <index.json> --key-env <VARIABLE> --out <index.sig.json>
  bundler index-verify --index <index.json> --sig <index.sig.json> --pub <public.pem> [--files <dir>]"""

fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), System.out, System.err))
}

fun runCli(args: List<String>, out: PrintStream, err: PrintStream): Int {
    val name = args.firstOrNull()
    if (name == "help" || name == "--help") {
        out.println(USAGE)
        return EXIT_OK
    }
    val command = name?.let { COMMANDS[it] }
    if (command == null) {
        val known = COMMANDS.keys.joinToString(", ")
        err.println(if (name == null) "No command given; use one of: $known" else "Unknown command: $name; use one of: $known")
        return EXIT_ERROR
    }
    return try {
        command.run(Options.parse(args.drop(1), command.options), out)
        out.flush()
        EXIT_OK
    } catch (e: BundleRejected) {
        err.println(oneLine(e.message ?: "Refused"))
        EXIT_REFUSED
    } catch (e: UsageError) {
        // One line, like every other failure; `bundler help` shows the full usage.
        err.println("${e.message} (see: bundler help)")
        EXIT_ERROR
    } catch (e: IllegalStateException) {
        err.println(oneLine(e.message ?: "Something went wrong"))
        EXIT_ERROR
    } catch (e: Exception) {
        err.println(oneLine("Something went wrong: ${e.message ?: e.javaClass.simpleName}"))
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

/**
 * Prints the new download's index entry: {file, sha256, size, tableRevision, versionCode, versionName}.
 * Grindr comes from APKPure, or with `--in` from a bundle file already on this computer (same checks either way).
 * `--version` defaults to the version the table is for.
 */
fun prepareCommand(options: Options, out: PrintStream) {
    val table = inputFile(options, "table")
    val version = options.get("version") ?: NameTableCheck.check(table.readBytes(), table.name).versionName
    if (!VERSION_NAME.matches(version)) throw UsageError("--version must look like 26.0.1")
    val source = options.get("in")?.let { FileSource(inputFile(options, "in")) } ?: ApkeepSource(version)
    val entry = Prepare.prepare(source, version, table, File(options.require("out")))
    out.print(entry.toJson())
}

/** `--index none` starts a new index (the very first publish). */
fun indexAddCommand(options: Options, out: PrintStream) {
    val indexArg = options.require("index")
    val current = if (indexArg == "none") null else inputFile(options, "index").readText(Charsets.UTF_8)
    val entry = Index.readEntry(inputFile(options, "entry").readText(Charsets.UTF_8))
    val updated = Index.add(current, entry)
    writeAtomically(File(options.require("out")), updated.toByteArray(Charsets.UTF_8))
    out.print(CanonicalJson.write(mapOf("versionCode" to entry.versionCode, "versions" to Index.read(updated).size)))
}

/** The private key comes only from the environment variable named by `--key-env`; it is never printed. */
fun indexSignCommand(options: Options, out: PrintStream) {
    val variable = options.require("key-env")
    if (!ENV_NAME.matches(variable)) throw UsageError("--key-env must be the name of an environment variable")
    val index = inputFile(options, "index").readBytes()
    Index.read(String(index, Charsets.UTF_8)) // never sign something that isn't a readable index
    val pem = readEnv(variable)?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("$variable is not set")
    val sig = IndexSigning.sign(index, pem, variable)
    writeAtomically(File(options.require("out")), sig.toByteArray(Charsets.UTF_8))
    out.print(CanonicalJson.write(mapOf("keyId" to JSONObject(sig).getString("keyId"))))
}

/**
 * Exit 2 when the signature doesn't match (or the signed index isn't a readable index).
 * With `--files <dir>`, every file in that folder must also be a download listed in the signed index with the
 * same size and SHA-256 (anything else in the folder is refused): the upload job's last check before uploading.
 */
fun indexVerifyCommand(options: Options, out: PrintStream) {
    val pem = inputFile(options, "pub").readText(Charsets.UTF_8)
    val rawPublic = IndexSigning.rawPublicFromPem(pem)
    val index = inputFile(options, "index").readBytes()
    IndexSigning.verify(index, inputFile(options, "sig").readText(Charsets.UTF_8), pem)
    val versions = try {
        Index.read(String(index, Charsets.UTF_8))
    } catch (e: IllegalStateException) {
        throw BundleRejected(e.message ?: "The index can't be read")
    }
    val result = mutableMapOf<String, Any>("keyId" to IndexSigning.keyId(rawPublic), "versions" to versions.size)
    options.get("files")?.let { dir ->
        val folder = File(dir)
        if (!folder.isDirectory) throw UsageError("No such folder: ${folder.path}")
        result["files"] = Index.checkFiles(versions, folder)
    }
    out.print(CanonicalJson.write(result))
}

/** Messages are one line: a multi-line message (from a tool's output, say) is cut at its first line break. */
private fun oneLine(message: String): String = message.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: message.trim()

private val VERSION_NAME = Regex("""\d+(\.\d+)+""")
private val ENV_NAME = Regex("[A-Z_][A-Z0-9_]*")

private fun inputFile(options: Options, name: String): File {
    val file = File(options.require(name))
    if (!file.isFile) throw UsageError("No such file: ${file.path}")
    return file
}

/** Written to `<file>.part` first and moved into place, so [file] is never left half-written. */
private fun writeAtomically(file: File, bytes: ByteArray) {
    file.absoluteFile.parentFile?.mkdirs()
    val partial = File(file.absoluteFile.parentFile, file.name + ".part")
    try {
        partial.writeBytes(bytes)
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
        partial.delete()
    }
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
