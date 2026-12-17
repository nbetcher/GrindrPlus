package com.grindrplus.tools.bundler.remote

import java.io.File

/**
 * The server folder the bundles live in. Paths are relative to that folder and use `/`
 * (`staging/grindr-149389.zip`, `published/index.json`).
 */
interface Remote : AutoCloseable {
    fun exists(path: String): Boolean

    /** Copies the file at [path] to [to], replacing [to]. */
    fun download(path: String, to: File)

    /** Copies [from] to [path], creating its folder if needed and replacing what is there. */
    fun upload(from: File, path: String)

    /** Moves [from] to [to] in one step; an existing [to] is replaced. */
    fun rename(from: String, to: String)

    fun delete(path: String)
}
