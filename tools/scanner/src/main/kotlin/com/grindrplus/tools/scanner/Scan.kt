package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.BundleFile
import java.nio.file.Path

object Scan {
    fun run(
        bundle: BundleFile,
        catalog: Path,
        recipesDir: Path,
        pins: Path?,
        previous: Path?,
        revision: Int,
        out: Path,
        onlyKeys: Set<String>? = null,
    ): Unit = TODO("S2")
}
