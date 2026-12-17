package com.grindrplus.tools.bundler.sources

import com.grindrplus.tools.common.BundleFile
import java.io.File

/** Somewhere a Grindr bundle comes from. Files it produces go under [workDir]. */
interface BundleSource {
    fun fetch(workDir: File): BundleFile
}
