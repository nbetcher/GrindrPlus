package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.bundler.Exec
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.Grindr
import java.io.File

/** Downloads one Grindr version from APKPure with apkeep. */
class ApkeepSource(val versionName: String, val exec: Exec = Exec()) : BundleSource {

    override fun fetch(workDir: File): BundleFile {
        val downloadDir = File(workDir, "download").apply { mkdirs() }
        val before = downloadDir.listFiles().orEmpty().map { it.name }.toSet()
        // apkeep downloads from APKPure only with this acknowledgement (APKPure has been caught altering apps).
        // That is the risk BundleCheck exists for: every downloaded APK must be signed only with Grindr's own
        // certificate, or nothing is made from it.
        val said = exec.run("apkeep", "-a", "${Grindr.PACKAGE}@$versionName", "-d", SOURCE, "-o", ACKNOWLEDGE, downloadDir.path)
        val downloaded = downloadDir.listFiles().orEmpty().filter { it.isFile && it.name !in before }
        val file = when (downloaded.size) {
            1 -> downloaded.single()
            0 -> throw IllegalStateException("Grindr $versionName could not be downloaded: " + whyNothing(said))
            else -> throw IllegalStateException("The download gave more than one file")
        }
        return openBundle(file, File(workDir, "unpacked"))
    }

    /**
     * One line saying why apkeep saved nothing: which versions APKPure lists when this one isn't among them,
     * otherwise the last thing apkeep printed.
     */
    private fun whyNothing(said: String): String {
        val listed = try {
            parseVersions(exec.run("apkeep", "-l", "-a", Grindr.PACKAGE, "-d", SOURCE))
        } catch (e: Exception) {
            emptyList()
        }
        if (listed.isNotEmpty() && versionName !in listed) {
            val newest = listed.distinct().sortedWith { a, b -> compareVersions(b, a) }.take(5)
            return "APKPure doesn't list it (its newest: ${newest.joinToString(", ")})"
        }
        val last = said.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList().takeLast(2)
        return if (last.isEmpty()) "apkeep saved no file and printed nothing" else "apkeep said: ${last.joinToString(" / ")}"
    }

    companion object {
        private const val SOURCE = "apk-pure"
        private const val ACKNOWLEDGE = "acknowledge_dangers=true"
        private val VERSION = Regex("""\d+(\.\d+)+""")

        /** The newest Grindr version APKPure offers, by numeric dotted compare. */
        fun latestVersionName(exec: Exec = Exec()): String {
            val output = exec.run("apkeep", "-l", "-a", Grindr.PACKAGE, "-d", SOURCE)
            return parseVersions(output).maxWithOrNull(Comparator { a, b -> compareVersions(a, b) })
                ?: throw IllegalStateException("No Grindr versions were found on APKPure")
        }

        /** Every token in [output] that is a dotted version number (other text is ignored). */
        fun parseVersions(output: String): List<String> =
            output.lineSequence()
                .flatMap { it.split(Regex("""[\s,|;]+""")).asSequence() }
                .map { it.trim() }
                .filter { VERSION.matches(it) }
                .toList()

        /** Compares "26.10.0" and "26.9.1" part by part as numbers; missing parts count as 0. */
        fun compareVersions(a: String, b: String): Int {
            val x = a.split('.')
            val y = b.split('.')
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrNull(i)?.toBigInteger() ?: java.math.BigInteger.ZERO
                val q = y.getOrNull(i)?.toBigInteger() ?: java.math.BigInteger.ZERO
                val c = p.compareTo(q)
                if (c != 0) return c
            }
            return 0
        }
    }
}
