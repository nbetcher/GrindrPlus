package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.bundler.Exec
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.Grindr
import java.io.File

/** Copies the installed Grindr (main APK and every split) from a USB-connected phone with adb. */
class AdbSource(val exec: Exec = Exec()) : BundleSource {

    override fun fetch(workDir: File): BundleFile {
        // `pm list packages` exits 0 even when nothing matches (unlike `pm path`), so this gives the plain message.
        val installed = exec.run("adb", "shell", "pm", "list", "packages", Grindr.PACKAGE)
            .lineSequence()
            .any { it.trim() == "package:${Grindr.PACKAGE}" }
        if (!installed) throw IllegalStateException("Grindr is not installed on the phone")

        val output = exec.run("adb", "shell", "pm", "path", Grindr.PACKAGE)
        val remotePaths = output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (remotePaths.isEmpty()) throw IllegalStateException("Grindr is not installed on the phone")

        val pullDir = File(workDir, "phone").apply { mkdirs() }
        val used = mutableSetOf<String>()
        val files = remotePaths.mapIndexed { i, remote ->
            val fileName = remote.substringAfterLast('/')
            if (!fileName.endsWith(".apk", ignoreCase = true)) {
                throw IllegalStateException("The phone listed a Grindr file that is not an app file")
            }
            // Two files with the same name in different folders get a number in front so neither is lost.
            val localName = if (fileName !in used) fileName else "${i}_$fileName"
            used += localName
            val local = File(pullDir, localName)
            exec.run("adb", "pull", remote, local.path)
            if (!local.isFile) throw IllegalStateException("Could not copy Grindr from the phone")
            local
        }
        return BundleFile(files.sortedBy { it.name })
    }
}
