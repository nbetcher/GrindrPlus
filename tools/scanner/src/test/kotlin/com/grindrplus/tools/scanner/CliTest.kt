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

    private fun guarded(failure: Throwable): Pair<Int, String> {
        val err = ByteArrayOutputStream()
        val code = Cli.guarded(PrintStream(err, true, "UTF-8")) { throw failure }
        return code to err.toString("UTF-8")
    }

    @Test
    fun unexpectedFailureIsOnePlainLineAndExitsOne() {
        for (failure in listOf(IllegalStateException("Broken\nstate"), StackOverflowError(), NullPointerException())) {
            val (code, err) = guarded(failure)
            assertEquals(1, code)
            // One line; it may name the kind of failure (e.g. NullPointerException) when there is no message.
            assertEquals(err, 1, err.trimEnd().lines().size)
            assertTrue(err, err.startsWith("Something went wrong: "))
            assertTrue(err, !err.contains("\tat "))
        }
    }

    @Test
    fun outOfMemoryKeepsItsHint() {
        val (code, err) = guarded(OutOfMemoryError("Java heap space"))
        assertEquals(1, code)
        assertOnePlainLine(err)
        assertTrue(err, err.contains("JAVA_OPTS=-Xmx4g"))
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
