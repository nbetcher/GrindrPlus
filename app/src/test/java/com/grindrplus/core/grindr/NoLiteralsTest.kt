package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K

/**
 * No Grindr name may be written into the mod's code: every one goes through [GrindrNames] and a [K]
 * key. Reads the Kotlin sources of the mod (unit tests run with the `app` module folder as working
 * directory) and lists every string literal that looks like an obfuscated Grindr class, every
 * `com.grindrapp.android.` class name, every one- or two-letter name given to a reflection call
 * and every short name without a package given to a class look-up.
 */
class NoLiteralsTest {
    private val sourceRoot = File("src/main/java/com/grindrplus")
    private val scannedFolders = setOf("hooks", "core", "utils", "commands", "persistence", "ui", "tasks")
    private val scannedFiles = setOf("GrindrPlus.kt")

    /** Left alone on purpose: SignatureSpoofer runs before the name table is loaded; K holds the keys. */
    private val allowed = setOf("hooks/SignatureSpoofer.kt", "core/grindr/K.kt")

    /** A class name such as `tk.a`, `g10.a$b` or `mo.b1$a`. */
    private val obfuscatedClass =
        Regex("^[a-z][a-z0-9]{0,3}(\\.[a-zA-Z0-9]{1,4})+(\\$[a-zA-Z0-9]{1,4})*$")

    /** The calls that look a class up by name. */
    private val classLookUps = setOf("findClass", "loadClass")

    /** The reflection calls whose name argument must not be a short literal. */
    private val reflectionCall = Regex(
        "\\b(hook|callMethod|callStaticMethod|getObjectField|setObjectField|findField|" +
            "getBooleanField|getLongField|getIntField|findMethodExact|getDeclaredMethod|getDeclaredField|" +
            classLookUps.joinToString("|") + ")\\s*\\("
    )

    private val shortLiteral = Regex("^\"([A-Za-z]{1,2})\"$")

    /** A class without a package, as newer Grindr versions name them: `wq6`, `zcz`. */
    private val shortClassLiteral = Regex("^\"([a-z][a-z0-9]{0,3})\"$")

    /** The finder must look through nested calls in the first argument, not only plain names. */
    @Test
    fun shortNameFinderSeesNestedParentheses() {
        fun found(code: String) = findShortNameArguments(code).map { it.second }

        assertEquals(listOf("x"), found("callMethod(a.b().c(), \"x\")"))
        assertEquals(listOf("xy"), found("callMethod(a(b(c)), \"xy\")"))
        assertEquals(listOf("q"), found("getObjectField(f(g(1, 2), h()), \"q\")"))
        assertEquals(listOf("a"), found("x.hook(\"a\", HookStage.AFTER)"))
        assertEquals(listOf("e"), found("setObjectField(obj.get(\"long(\"), \"e\", 1)"))
        assertEquals(emptyList<String>(), found("callMethod(a.b().c(), \"value\")"))
        assertEquals(emptyList<String>(), found("getObjectField(f(g(\"q\")), name)"))
        assertEquals(emptyList<String>(), found("hook(\"create\", HookStage.AFTER)"))
        assertEquals(emptyList<String>(), found("callMethod(a, lookup(key))"))
    }

    @Test
    fun shortNameFinderCoversClassLookUpsAndTypedFields() {
        fun found(code: String) = findShortNameArguments(code).map { it.second }

        assertEquals(listOf("wq6"), found("findClass(\"wq6\")"))
        assertEquals(listOf("zcz"), found("GrindrPlus.loadClass(\"zcz\")"))
        assertEquals(listOf("a"), found("getBooleanField(x, \"a\")"))
        assertEquals(listOf("b"), found("getLongField(x, \"b\")"))
        assertEquals(listOf("c"), found("getIntField(x, \"c\")"))
        assertEquals(listOf("d"), found("findMethodExact(cls, \"d\", String::class.java)"))
        assertEquals(listOf("e"), found("cls.getDeclaredMethod(\"e\")"))
        assertEquals(listOf("f"), found("cls.getDeclaredField(\"f\")"))
        assertEquals(emptyList<String>(), found("findClass(\"kotlin.Unit\")"))
        assertEquals(emptyList<String>(), found("cls.getDeclaredField(\"map\")"))
    }

    private class Literal(val line: Int, val value: String)

    private class Scanned(val code: String, val literals: List<Literal>)

    @Test
    fun noGrindrNamesLeftInCode() {
        assertTrue("Source folder not found at ${sourceRoot.absolutePath}", sourceRoot.isDirectory)

        val problems = ArrayList<String>()
        var scanned = 0
        sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relative = file.relativeTo(sourceRoot).invariantSeparatorsPath
                val inScope = relative in scannedFiles || relative.substringBefore('/') in scannedFolders
                if (!inScope || relative in allowed) return@forEach
                scanned++

                val result = scan(file.readText(Charsets.UTF_8))
                for (literal in result.literals) {
                    when {
                        obfuscatedClass.matches(literal.value) ->
                            problems.add("$relative:${literal.line}: \"${literal.value}\" looks like an obfuscated Grindr class")
                        literal.value.startsWith("com.grindrapp.android.") ->
                            problems.add("$relative:${literal.line}: \"${literal.value}\" is a Grindr class name")
                    }
                }
                for ((offset, name) in findShortNameArguments(result.code)) {
                    val line = result.code.substring(0, offset).count { it == '\n' } + 1
                    problems.add("$relative:$line: \"$name\" is a short name given to a reflection call")
                }
            }

        assertTrue("No source files were scanned under ${sourceRoot.absolutePath}", scanned > 0)
        assertTrue(
            "Grindr names left in the code (use GrindrNames.name(K.X) instead):\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    /**
     * Finds calls of [reflectionCall] in [code] whose first or second argument is a one- or two-letter
     * string literal (for a class look-up: up to four characters); returns the offset of each call and the
     * literal. Arguments are split at commas outside nested parentheses, brackets, braces and strings, so any
     * call can be used as an argument.
     */
    private fun findShortNameArguments(code: String): List<Pair<Int, String>> {
        val found = ArrayList<Pair<Int, String>>()
        for (match in reflectionCall.findAll(code)) {
            val arguments = ArrayList<String>()
            val current = StringBuilder()
            var depth = 1
            var p = match.range.last + 1
            while (p < code.length && depth > 0) {
                val ch = code[p]
                when {
                    ch == '"' -> {
                        // Copy the whole string; an escaped quote does not end it.
                        current.append(ch); p++
                        while (p < code.length && code[p] != '"') {
                            if (code[p] == '\\' && p + 1 < code.length) { current.append(code[p]); p++ }
                            current.append(code[p]); p++
                        }
                        if (p < code.length) current.append(code[p])
                    }
                    ch == '(' || ch == '[' || ch == '{' -> { depth++; current.append(ch) }
                    ch == ')' || ch == ']' || ch == '}' -> {
                        depth--
                        if (depth > 0) current.append(ch)
                    }
                    ch == ',' && depth == 1 -> { arguments.add(current.toString()); current.setLength(0) }
                    else -> current.append(ch)
                }
                p++
            }
            arguments.add(current.toString())
            val literal = if (match.groupValues[1] in classLookUps) shortClassLiteral else shortLiteral
            for (argument in arguments.take(2)) {
                literal.find(argument.trim())?.let { found.add(match.range.first to it.groupValues[1]) }
            }
        }
        return found
    }

    /**
     * Reads Kotlin source and returns its string literals (with line numbers, escapes undone) plus the
     * code with comments blanked out. Raw `"""` strings are copied into the code but not listed.
     */
    private fun scan(text: String): Scanned {
        val code = StringBuilder(text.length)
        val literals = ArrayList<Literal>()
        var line = 1
        var i = 0

        fun keep(ch: Char) {
            code.append(ch)
            if (ch == '\n') line++
        }

        fun blank(ch: Char) {
            code.append(if (ch == '\n') '\n' else ' ')
            if (ch == '\n') line++
        }

        /** Reads a regular string whose opening quote is at [start]; returns the index after the closing quote. */
        fun readString(start: Int, out: StringBuilder, keepText: Boolean): Int {
            var p = start + 1
            if (keepText) keep('"')
            while (p < text.length) {
                val ch = text[p]
                when {
                    ch == '\\' && p + 1 < text.length -> {
                        val next = text[p + 1]
                        if (next == '$' || next == '"' || next == '\\' || next == '\'') {
                            out.append(next)
                        } else {
                            out.append('\\').append(next)
                        }
                        if (keepText) { keep(ch); keep(next) }
                        p += 2
                    }
                    ch == '"' -> {
                        if (keepText) keep('"')
                        return p + 1
                    }
                    ch == '$' && p + 1 < text.length && text[p + 1] == '{' -> {
                        // A template expression: skip to its matching brace, listing literals inside it.
                        out.append("\${}")
                        var depth = 0
                        while (p < text.length) {
                            val inner = text[p]
                            if (inner == '"') {
                                val nested = StringBuilder()
                                val nestedLine = line
                                p = readString(p, nested, keepText)
                                literals.add(Literal(nestedLine, nested.toString()))
                                continue
                            }
                            if (keepText) keep(inner)
                            if (inner == '{') depth++
                            if (inner == '}') {
                                depth--
                                if (depth == 0) { p++; break }
                            }
                            p++
                        }
                    }
                    else -> {
                        out.append(ch)
                        if (keepText) keep(ch)
                        p++
                    }
                }
            }
            return p
        }

        while (i < text.length) {
            val c = text[i]
            when {
                text.startsWith("//", i) -> {
                    while (i < text.length && text[i] != '\n') { blank(text[i]); i++ }
                }
                text.startsWith("/*", i) -> {
                    var depth = 0
                    while (i < text.length) {
                        if (text.startsWith("/*", i)) { depth++; blank('/'); blank('*'); i += 2; continue }
                        if (text.startsWith("*/", i)) {
                            depth--; blank('*'); blank('/'); i += 2
                            if (depth == 0) break
                            continue
                        }
                        blank(text[i]); i++
                    }
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                    while (i < end) { keep(text[i]); i++ }
                }
                c == '"' -> {
                    val value = StringBuilder()
                    val startLine = line
                    i = readString(i, value, keepText = true)
                    literals.add(Literal(startLine, value.toString()))
                }
                c == '\'' -> {
                    // A character literal such as '"' must not be mistaken for the start of a string.
                    keep(c); i++
                    while (i < text.length && text[i] != '\'') {
                        if (text[i] == '\\' && i + 1 < text.length) { keep(text[i]); i++ }
                        keep(text[i]); i++
                    }
                    if (i < text.length) { keep(text[i]); i++ }
                }
                else -> {
                    keep(c); i++
                }
            }
        }
        return Scanned(code.toString(), literals)
    }
}
