package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.remote.Remote
import java.io.File
import java.io.IOException

/**
 * An in-memory server folder. Can be told to fail on the Nth upload or rename (counted from 1, from when it is
 * set); a failed upload stores nothing and a failed rename moves nothing. Every change is logged in [changes].
 */
class FakeRemote : Remote {
    val files = sortedMapOf<String, ByteArray>()
    val changes = mutableListOf<String>()

    private var uploadsLeft: Int? = null
    private var renamesLeft: Int? = null

    fun failOnUpload(n: Int) { uploadsLeft = n }
    fun failOnRename(n: Int) { renamesLeft = n }

    /** A copy of every file's bytes, for before/after comparisons. */
    fun snapshot(): Map<String, List<Byte>> = files.mapValues { it.value.toList() }

    override fun exists(path: String): Boolean = path in files

    override fun download(path: String, to: File) {
        val bytes = files[path] ?: throw IOException("no such file: $path")
        to.absoluteFile.parentFile?.mkdirs()
        to.writeBytes(bytes)
    }

    override fun upload(from: File, path: String) {
        uploadsLeft = uploadsLeft?.minus(1)
        if (uploadsLeft == 0) { uploadsLeft = null; throw IOException("upload broke: $path") }
        files[path] = from.readBytes()
        changes += "upload $path"
    }

    override fun rename(from: String, to: String) {
        renamesLeft = renamesLeft?.minus(1)
        if (renamesLeft == 0) { renamesLeft = null; throw IOException("rename broke: $from") }
        val bytes = files.remove(from) ?: throw IOException("no such file: $from")
        files[to] = bytes
        changes += "rename $from $to"
    }

    override fun delete(path: String) {
        files.remove(path) ?: throw IOException("no such file: $path")
        changes += "delete $path"
    }

    override fun close() {}
}
