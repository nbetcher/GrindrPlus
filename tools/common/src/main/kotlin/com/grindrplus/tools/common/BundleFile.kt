package com.grindrplus.tools.common

import java.io.File
import java.util.zip.ZipFile

/**
 * A Grindr bundle opened on disk: the APK files it holds, sorted by file name.
 * Accepts a zip of APKs (.zip, .apkm, .aspk, .xapk, .apks) or a single .apk.
 */
class BundleFile(val apks: List<File>) {

    /** The main APK: the one whose manifest has no `split` attribute. */
    fun base(): File {
        val mains = apks.filter { ApkFacts.of(it).split == null }
        return when (mains.size) {
            1 -> mains.single()
            0 -> throw BundleRejected("This bundle has no main APK")
            else -> throw BundleRejected("This bundle has more than one main APK")
        }
    }

    companion object {
        fun open(path: File, workDir: File): BundleFile {
            if (!path.isFile) throw BundleRejected("File not found: ${path.name}")
            if (path.name.endsWith(".apk", ignoreCase = true)) return BundleFile(listOf(path))
            workDir.mkdirs()
            val out = mutableListOf<File>()
            ZipFile(path).use { zip ->
                for (entry in zip.entries().asSequence().sortedBy { it.name }) {
                    val name = entry.name
                    if (entry.isDirectory || name.contains('/') || name.contains('\\')) continue
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    val target = File(workDir, name)
                    zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
                    out += target
                }
            }
            if (out.isEmpty()) throw BundleRejected("${path.name} holds no APK files")
            return BundleFile(out.sortedBy { it.name })
        }
    }
}
