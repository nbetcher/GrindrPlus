package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.scanner.dex.ClassInfo
import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.dex.toStringLabels
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

private const val USAGE =
    "Usage: scanner scan --bundle <file> --catalog <keys.json> --recipes <folder> --out <folder> " +
        "[--pins <file>] [--previous <folder>] [--revision <n>] [--keys <k1,k2>] | " +
        "scanner show --bundle <file> --class <name> | scanner find --bundle <file> --string <text>"

fun main(args: Array<String>) {
    exitProcess(Cli.run(args, System.out, System.err))
}

/**
 * The command line. Returns the exit code: 0 done, 2 bad input, 1 anything else that went wrong. Every failure ends
 * as one plain line on the error output, never a stack trace.
 */
object Cli {
    private class BadInput(message: String) : Exception(message)

    const val OUT_OF_MEMORY = "Not enough memory to finish the scan; run the scanner with JAVA_OPTS=-Xmx4g"

    fun run(args: Array<String>, out: PrintStream, err: PrintStream): Int = guarded(err) {
        if (args.isEmpty()) throw BadInput(USAGE)
        val command = args[0]
        val options = parseOptions(args.drop(1))
        when (command) {
            "scan" -> scan(options)
            "show" -> show(options, out)
            "find" -> find(options, out)
            else -> throw BadInput("Unknown command \"$command\". $USAGE")
        }
    }

    /** Runs [block] and returns the exit code; a failure is written to [err] as one plain line. */
    internal fun guarded(err: PrintStream, block: () -> Unit): Int {
        return try {
            block()
            0
        } catch (e: BadInput) {
            err.println(oneLine(e.message)); 2
        } catch (e: BundleRejected) {
            err.println(oneLine(e.message)); 2
        } catch (e: IllegalArgumentException) {
            err.println(oneLine(e.message ?: "Bad input")); 2
        } catch (e: IOException) {
            err.println(oneLine("Could not read a file: ${e.message}")); 2
        } catch (e: OutOfMemoryError) {
            err.println(OUT_OF_MEMORY); 1
        } catch (e: Throwable) {
            // IllegalStateException, StackOverflowError and the like: a fault in the scanner, not in the input.
            err.println(oneLine("Something went wrong: ${e.message ?: e.javaClass.simpleName}")); 1
        }
    }

    private fun oneLine(text: String?): String = text.orEmpty().replace('\r', ' ').replace('\n', ' ')

    private fun parseOptions(rest: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var i = 0
        while (i < rest.size) {
            val name = rest[i]
            if (!name.startsWith("--") || name.length < 3) throw BadInput("Unexpected \"$name\". $USAGE")
            if (i + 1 >= rest.size) throw BadInput("$name needs a value")
            if (map.put(name.substring(2), rest[i + 1]) != null) throw BadInput("$name is given twice")
            i += 2
        }
        return map
    }

    private fun Map<String, String>.allowOnly(vararg names: String) {
        for (k in keys) if (k !in names) throw BadInput("Unknown option --$k")
    }

    private fun Map<String, String>.need(name: String): String = this[name] ?: throw BadInput("Missing --$name")

    private fun <T> withBundle(path: String, block: (BundleFile) -> T): T {
        val work = Files.createTempDirectory("scanner")
        try {
            return block(BundleFile.open(File(path), work.toFile()))
        } finally {
            work.toFile().deleteRecursively()
        }
    }

    private fun scan(o: Map<String, String>) {
        o.allowOnly("bundle", "catalog", "recipes", "out", "pins", "previous", "revision", "keys")
        val bundle = o.need("bundle")
        val catalog = existingFile(o.need("catalog"))
        val recipes = existingFolder(o.need("recipes"))
        val out = Paths.get(o.need("out"))
        val pins = o["pins"]?.let(::existingFile)
        val previous = o["previous"]?.let(::existingFolder)
        val revision = o["revision"]?.let {
            it.toIntOrNull()?.takeIf { n -> n >= 1 } ?: throw BadInput("--revision must be a whole number of 1 or more")
        } ?: 1
        val keys = o["keys"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSortedSet()
        if (keys != null && keys.isEmpty()) throw BadInput("--keys lists no keys")
        withBundle(bundle) { b -> Scan.run(b, catalog, recipes, pins, previous, revision, out, keys) }
    }

    private fun show(o: Map<String, String>, out: PrintStream) {
        o.allowOnly("bundle", "class")
        val name = o.need("class")
        val info = withBundle(o.need("bundle")) { readIndex(it).byName(name) }
            ?: throw BadInput("No class named $name in this bundle")
        out.print(describe(info))
    }

    private fun find(o: Map<String, String>, out: PrintStream) {
        o.allowOnly("bundle", "string")
        val text = o.need("string")
        val hits = withBundle(o.need("bundle")) { b ->
            val found = sortedSetOf<String>()
            for (c in readIndex(b).classes) {
                if (c.annotations.any { it.value?.contains(text) == true }) found += c.name
                for (m in c.methods) {
                    val inCode = m.strings.any { it.contains(text) }
                    val inAnnotation = m.annotations.any { it.value?.contains(text) == true }
                    if (inCode || inAnnotation) found += "${c.name}#${m.name}"
                }
            }
            found
        }
        for (h in hits) out.println(h)
    }

    /** Reads the app code; a broken app file ends as one plain line instead of a stack trace. */
    private fun readIndex(b: BundleFile): DexIndex = try {
        DexIndex.fromBundle(b)
    } catch (e: BundleRejected) {
        throw e
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw BadInput("The app code in this bundle could not be read")
    }

    private fun existingFile(p: String): Path {
        val path = Paths.get(p)
        if (!Files.isRegularFile(path)) throw BadInput("File not found: $p")
        return path
    }

    private fun existingFolder(p: String): Path {
        val path = Paths.get(p)
        if (!Files.isDirectory(path)) throw BadInput("Folder not found: $p")
        return path
    }

    /** Plain-text view of a class for `show`. */
    fun describe(c: ClassInfo): String = buildString {
        append("class ").append(c.name).append('\n')
        c.superName?.let { append("  extends ").append(it).append('\n') }
        for (i in c.interfaces) append("  implements ").append(i).append('\n')
        for (a in c.annotations) append("  @").append(a.type).append(a.value?.let { "(\"$it\")" } ?: "").append('\n')
        for (f in c.fields) append("  field ").append(f.name).append(": ").append(f.type).append('\n')
        for (m in c.methods) {
            append("  method ").append(m.name).append(m.params.joinToString(", ", "(", ")"))
                .append(": ").append(m.returns).append('\n')
            for (a in m.annotations) append("    @").append(a.type).append(a.value?.let { "(\"$it\")" } ?: "").append('\n')
            for ((index, field) in m.paramStores) append("    stores param ").append(index).append(" in ").append(field).append('\n')
            for ((index, name) in m.paramNames) append("    param ").append(index).append(" named \"").append(name).append("\"\n")
            m.returnsOwnField?.let { append("    returns field ").append(it).append('\n') }
            for (s in m.strings.sorted()) append("    string \"").append(s).append("\"\n")
        }
        for ((label, field) in c.toStringLabels()) {
            append("  toString ").append(label).append(" -> ").append(field).append('\n')
        }
    }
}
