package com.grindrplus.tools.bundler

import java.io.File
import java.io.IOException

/**
 * Runs an outside program and returns what it printed. Errors name the program and its exit code only,
 * never the full command line (it may hold secrets one day).
 */
open class Exec {
    open fun run(vararg cmd: String, dir: File? = null): String {
        require(cmd.isNotEmpty()) { "No program to run" }
        val program = File(cmd[0]).name
        val builder = ProcessBuilder(*cmd).redirectError(ProcessBuilder.Redirect.INHERIT)
        if (dir != null) builder.directory(dir)
        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw IllegalStateException("Could not start $program. Is it installed?")
        }
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        if (code != 0) throw IllegalStateException("$program stopped with exit code $code")
        return output
    }
}
