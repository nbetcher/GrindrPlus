package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.common.BundleFile
import java.io.File

/** A bundle (or single APK) already on disk. */
class FileSource(val path: File) : BundleSource {
    override fun fetch(workDir: File): BundleFile {
        if (!path.isFile) throw IllegalStateException("File not found: ${path.name}")
        return openBundle(path, workDir)
    }
}
