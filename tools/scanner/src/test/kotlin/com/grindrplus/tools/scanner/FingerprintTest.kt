package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.fingerprint.Shapes
import com.grindrplus.tools.scanner.io.ResolvedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class FingerprintTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * A class with one int field and one method [method] taking [params] (JVM letters, `I` per int) that holds
     * ten texts. The same texts under another class name play "the same class, renamed in a new version".
     */
    private fun lookAlike(className: String, method: String, params: String): String {
        val registers = 2 + params.length
        val texts = (1..10).joinToString("\n") { "    const-string v0, \"fp/text-$it\"" }
        return ".class public L$className;\n" +
            ".super Ljava/lang/Object;\n\n" +
            ".field public f:I\n\n" +
            ".method public $method($params)V\n" +
            "    .registers $registers\n" +
            texts + "\n" +
            "    return-void\n" +
            ".end method\n"
    }

    private val classCatalog = EngineFixtures.catalog("k.thing" to "class")

    /** Version 1: `k.thing` set by a person to `q.a`, which gives its fingerprint. */
    private fun version1(): Fingerprints {
        val v1 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("q/a", "m", "I")),
            classCatalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.a")),
        )
        assertTrue(v1.fingerprints.byKey.containsKey("k.thing"))
        return v1.fingerprints
    }

    @Test
    fun fallbackAcceptsClearWinner() {
        val empty = ".class public Lr/z;\n.super Ljava/lang/Object;\n"
        val v2 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("r/b", "m", "I"), empty),
            classCatalog,
            emptyList(),
            previous = version1(),
        )
        assertEquals(ResolvedEntry("class", "r.b", "resolved", "fingerprint"), v2.entries["k.thing"])
        assertTrue(v2.events.toString(), v2.events.single().startsWith("Found k.thing by similarity (100% alike): r.b"))
        // the new version's fingerprint is kept for the next one
        assertTrue(v2.fingerprints.byKey.containsKey("k.thing"))
    }

    @Test
    fun fallbackNeedsClearMargin() {
        val v2 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("r/b", "m", "I"), lookAlike("r/c", "m", "I")),
            classCatalog,
            emptyList(),
            previous = version1(),
        )
        val entry = v2.entries.getValue("k.thing")
        assertEquals("unresolved", entry.status)
        assertEquals("", entry.value)
        assertEquals("fingerprint", entry.via)
        assertTrue(entry.note, entry.note.contains("too close to tell apart"))
        assertTrue(v2.events.isEmpty())
    }

    @Test
    fun shapeChangeMarksChanged() {
        val catalog = EngineFixtures.catalog("k.thing" to "class", "k.thing.run" to "method")
        val v1 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("q/a", "m", "I")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.a"), EngineFixtures.pin("k.thing.run", "m")),
        )
        assertTrue(v1.fingerprints.byKey.containsKey("k.thing.run"))

        // same texts, but the method now takes two ints
        val v2 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("r/d", "n", "II")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "r.d")),
            v1.fingerprints,
        )
        val entry = v2.entries.getValue("k.thing.run")
        assertEquals("changed", entry.status)
        assertEquals("", entry.value)
        assertEquals("fingerprint", entry.via)
        assertTrue(entry.note, entry.note.contains("now takes 2 inputs instead of 1"))
        // still flagged next time: the earlier fingerprint is carried on, not replaced by the changed one
        assertEquals(v1.fingerprints.byKey["k.thing.run"], v2.fingerprints.byKey["k.thing.run"])
    }

    @Test
    fun fingerprintsSurviveTheFile() {
        val before = version1()
        val file = tmp.newFolder().toPath().resolve("fingerprints.json")
        Files.write(file, before.toJson().toByteArray(Charsets.UTF_8))
        val after = Fingerprints.read(file)
        assertEquals(before.byKey, after.byKey)
        assertEquals(before.toJson(), after.toJson())
        // the file holds hashes, not the texts from the code
        assertTrue(!before.toJson().contains("fp/text-1"))
    }

    @Test
    fun shapesHideObfuscatedNames() {
        assertEquals("*", Shapes.type("q30.f\$a"))
        assertEquals("com.grindrapp.android.ui.browse.*\$*", Shapes.type("com.grindrapp.android.ui.browse.v\$g"))
        assertEquals("com.grindrapp.android.chat.domain.model.Album", Shapes.type("com.grindrapp.android.chat.domain.model.Album"))
        assertEquals("java.util.List", Shapes.type("java.util.List"))
        assertEquals("*[]", Shapes.type("tk.a[]"))
        assertEquals("int", Shapes.type("int"))
        assertEquals("*#*(int,java.lang.String)*", Shapes.callee("tk.a#b(int,java.lang.String)q30.f"))
    }
}
