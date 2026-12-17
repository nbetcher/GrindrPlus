package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.bundler.Exec
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.Grindr
import java.io.File

/** Copies the installed Grindr (main APK and every split) from a USB-connected phone with adb. */
class AdbSource(val exec: Exec = Exec()) : BundleSource {

    override fun fetch(workDir: File): BundleFile {
        val output = exec.run("adb", "shell", "pm", "path", Grindr.PACKAGE)
        val remotePaths = output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (remotePaths.isEmpty()) throw BundleRejected("Grindr is not installed on the phone")

        val pullDir = File(workDir, "phone").apply { mkdirs() }
        val used = mutableSetOf<String>()
        val files = remotePaths.mapIndexed { i, remote ->
            val fileName = remote.substringAfterLast('/')
            if (!fileName.endsWith(".apk", ignoreCase = true)) {
                throw BundleRejected("The phone listed a Grindr file that is not an app file")
            }
            // Two files with the same name in different folders get a number in front so neither is lost.
            val localName = if (fileName !in used) fileName else "${i}_$fileName"
            used += localName
            val local = File(pullDir, localName)
            exec.run("adb", "pull", remote, local.path)
            if (!local.isFile) throw BundleRejected("Could not copy Grindr from the phone")
            local
        }
        return BundleFile(files.sortedBy { it.name })
    }
}
