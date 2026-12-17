package com.grindrplus.tools.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class CliTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun run(vararg args: String): Pair<Int, String> {
        val err = ByteArrayOutputStream()
        val code = Cli.run(arrayOf(*args), PrintStream(ByteArrayOutputStream()), PrintStream(err, true, "UTF-8"))
        return code to err.toString("UTF-8")
    }

    private fun assertOnePlainLine(text: String) {
        assertEquals(1, text.trimEnd().lines().size)
        assertTrue(!text.contains("Exception"))
    }

    @Test
    fun unknownOptionExitsTwo() {
        val (code, err) = run("show", "--bundle", "x.apk", "--colour", "red")
        assertEquals(2, code)
        assertOnePlainLine(err)
    }

    @Test
    fun missingClassExitsTwo() {
        val (code, err) = run("show", "--bundle", "x.apk")
        assertEquals(2, code)
        assertTrue(err.contains("--class"))
    }

    @Test
    fun badRevisionExitsTwo() {
        val catalog = tmp.newFile("keys.json").absolutePath
        val recipes = tmp.newFolder("recipes").absolutePath
        val out = tmp.newFolder("out").absolutePath
        val (code, err) = run(
            "scan", "--bundle", "x.apk", "--catalog", catalog, "--recipes", recipes, "--out", out, "--revision", "zero",
        )
        assertEquals(2, code)
        assertTrue(err.contains("--revision"))
    }
}
