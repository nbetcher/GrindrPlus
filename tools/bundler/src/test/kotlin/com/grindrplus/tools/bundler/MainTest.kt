package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.TestApks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class MainTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Result(val code: Int, val out: String, val err: String)

    private fun cli(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = PrintStream(out, true, "UTF-8").use { o ->
            PrintStream(err, true, "UTF-8").use { e -> runCli(args.toList(), o, e) }
        }
        return Result(code, out.toString("UTF-8"), err.toString("UTF-8"))
    }

    @Test
    fun prepareFromAFileChecksItLikeADownload() {
        // No --version: it comes from the table. The file gets the same checks as an APKPure download.
        val table = File("../../app/src/main/resources/grindrplus/tables/149389.json")
        val apk = TestApks.build(tmp.newFolder("in"), "base.apk")
        val out = tmp.newFolder("out")
        val result = cli("prepare", "--table", table.path, "--in", apk.path, "--out", out.path)
        assertEquals(EXIT_REFUSED, result.code)
        assertEquals("Not signed by Grindr: base.apk", result.err.trim())
        assertTrue(out.list()!!.isEmpty())
    }

    @Test
    fun prepareFromAMissingFileIsAUsageError() {
        val table = File("../../app/src/main/resources/grindrplus/tables/149389.json")
        val result = cli("prepare", "--table", table.path, "--in", File(tmp.root, "nope.apkm").path, "--out", tmp.root.path)
        assertEquals(EXIT_ERROR, result.code)
        assertTrue(result.err, result.err.startsWith("No such file"))
    }

    @Test
    fun refusalExitsWith2AndSaysWhy() {
        // Signed with a test key, not Grindr's real one, so the real check refuses it.
        val apk = TestApks.build(tmp.newFolder("in"), "base.apk")
        val zip = File(tmp.root, "out.zip")
        val result = cli("file", "--in", apk.path, "--out", zip.path)
        assertEquals(EXIT_REFUSED, result.code)
        assertEquals("Not signed by Grindr: base.apk", result.err.trim())
        assertEquals("", result.out)
        assertFalse(zip.exists())
    }

    @Test
    fun damagedFileIsRefused() {
        val bad = File(tmp.root, "broken.apkm").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val result = cli("file", "--in", bad.path, "--out", File(tmp.root, "out.zip").path)
        assertEquals(EXIT_REFUSED, result.code)
        assertEquals("broken.apkm is damaged", result.err.trim())
    }

    @Test
    fun unknownOptionIsAUsageError() {
        val apk = TestApks.build(tmp.newFolder("in"), "base.apk")
        val result = cli("file", "--in", apk.path, "--out", File(tmp.root, "out.zip").path, "--version", "26.0.1")
        assertEquals(EXIT_ERROR, result.code)
        assertTrue(result.err, result.err.startsWith("Unknown option: --version"))
    }

    @Test
    fun everyFailureIsOneLine() {
        val none = cli()
        assertEquals(EXIT_ERROR, none.code)
        assertEquals(1, none.err.trim().lines().size)

        val unknown = cli("publish", "--version-code", "1")
        assertEquals(EXIT_ERROR, unknown.code)
        assertEquals(1, unknown.err.trim().lines().size)
        assertTrue(unknown.err, unknown.err.startsWith("Unknown command: publish"))

        val missing = cli("index-add", "--index", "none")
        assertEquals(EXIT_ERROR, missing.code)
        assertEquals(1, missing.err.trim().lines().size)
    }

    @Test
    fun helpShowsUsage() {
        val help = cli("help")
        assertEquals(EXIT_OK, help.code)
        assertTrue(help.out, help.out.contains("bundler index-verify"))
    }
}
