package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import java.io.File
import java.io.IOException

/** Somewhere a Grindr bundle comes from. Files it produces go under [workDir]. */
interface BundleSource {
    fun fetch(workDir: File): BundleFile
}

/** Opens a bundle file; a file that can't be read as an archive is refused as damaged. */
internal fun openBundle(file: File, workDir: File): BundleFile = try {
    BundleFile.open(file, workDir)
} catch (e: IOException) {
    throw BundleRejected("${file.name} is damaged")
}
