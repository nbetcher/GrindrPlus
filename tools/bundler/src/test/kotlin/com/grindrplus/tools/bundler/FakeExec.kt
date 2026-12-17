package com.grindrplus.tools.bundler

import java.io.File

/** Records each command and answers with [respond] instead of starting a program. */
class FakeExec(private val respond: (List<String>) -> String) : Exec() {
    val calls = mutableListOf<List<String>>()

    override fun run(vararg cmd: String, dir: File?): String {
        val command = cmd.toList()
        calls += command
        return respond(command)
    }
}
