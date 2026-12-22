package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.fingerprint.Score
import com.grindrplus.tools.scanner.fingerprint.Shapes
import com.grindrplus.tools.scanner.io.ResolvedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
     * [texts] texts (`fp/text-1` up to `fp/text-<texts>`). The same texts under another class name play "the same
     * class, renamed in a new version"; fewer of them play a class that changed a little.
     */
    private fun lookAlike(
        className: String,
        method: String,
        params: String,
        texts: Int = 10,
        superClass: String = "java/lang/Object",
    ): String {
        val registers = 2 + params.length
        val lines = (1..texts).joinToString("\n") { "    const-string v0, \"fp/text-$it\"" }
        return ".class public L$className;\n" +
            ".super L$superClass;\n\n" +
            ".field public f:I\n\n" +
            ".method public $method($params)V\n" +
            "    .registers $registers\n" +
            lines + "\n" +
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

    /**
     * Class [className] with field `a` ([type], printed as "count=", stored from constructor input 0) and field `b`
     * (a String, printed as "name=", stored from input 1).
     */
    private fun counted(className: String, type: String): String {
        val wide = type == "J" || type == "D"
        val put = if (wide) "iput-wide" else "iput"
        val get = if (wide) "iget-wide" else "iget"
        val ctorRegisters = if (wide) 4 else 3
        val textInput = if (wide) "p3" else "p2"
        val appendArgs = if (wide) "{v0, v1, v2}" else "{v0, v1}"
        val toStringRegisters = if (wide) 4 else 3
        return """
            .class public L$className;
            .super Ljava/lang/Object;

            .field public final a:$type
            .field public final b:Ljava/lang/String;

            .method public constructor <init>(${type}Ljava/lang/String;)V
                .registers $ctorRegisters
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                $put p1, p0, L$className;->a:$type
                iput-object $textInput, p0, L$className;->b:Ljava/lang/String;
                return-void
            .end method

            .method public toString()Ljava/lang/String;
                .registers $toStringRegisters
                new-instance v0, Ljava/lang/StringBuilder;
                const-string v1, "Thing(count="
                invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                $get v1, p0, L$className;->a:$type
                invoke-virtual $appendArgs, Ljava/lang/StringBuilder;->append($type)Ljava/lang/StringBuilder;
                const-string v1, ", name="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object v1, p0, L$className;->b:Ljava/lang/String;
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ")"
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
    }

    @Test
    fun fieldTypeChangeMarksChanged() {
        val catalog = EngineFixtures.catalog("k.thing" to "class", "k.thing.count" to "field")
        val v1 = EngineFixtures.run(
            EngineFixtures.index(counted("q/f", "I")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.f"), EngineFixtures.pin("k.thing.count", "a")),
        )
        // same label, same constructor input, but the field is now a long: 3 of 5 items (60%) with the type,
        // 3 of 3 without it
        val v2 = EngineFixtures.run(
            EngineFixtures.index(counted("r/g", "J")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "r.g")),
            v1.fingerprints,
        )
        val entry = v2.entries.getValue("k.thing.count")
        assertEquals("changed", entry.status)
        assertEquals("", entry.value)
        assertEquals("fingerprint", entry.via)
        assertTrue(entry.note, entry.note.contains("its type is now long instead of int"))
    }

    /** A class with nothing but one field, which has no toString label and no constructor store. */
    private fun holder(className: String, type: String, field: String = "f") =
        ".class public L$className;\n.super Ljava/lang/Object;\n\n.field public $field:$type\n"

    /** `k.thing.member` in version 2, after version 1 pinned it to [name] in [before]. */
    private fun memberInVersion2(kind: String, before: String, name: String, after: String): ResolvedEntry {
        val catalog = EngineFixtures.catalog("k.thing" to "class", "k.thing.member" to kind)
        val v1 = EngineFixtures.run(
            EngineFixtures.index(before),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.h"), EngineFixtures.pin("k.thing.member", name)),
        )
        assertTrue(v1.fingerprints.byKey.containsKey("k.thing.member"))
        return EngineFixtures.run(
            EngineFixtures.index(after),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "r.h")),
            v1.fingerprints,
        ).entries.getValue("k.thing.member")
    }

    @Test
    fun scrambledFieldWithOnlyItsTypeIsNotFound() {
        // the only int field of the new class: 100% alike, but it could mean anything
        val entry = memberInVersion2("field", holder("q/h", "I"), "f", holder("r/h", "I"))
        assertEquals("unresolved", entry.status)
        assertEquals("", entry.value)
        assertTrue(entry.note, entry.note.contains("only its type matches"))
    }

    @Test
    fun scrambledMethodWithOnlyItsSignatureIsNotFound() {
        val entry = memberInVersion2("method", lookAlike("q/h", "m", "I", texts = 0), "m", lookAlike("r/h", "n", "I", texts = 0))
        assertEquals("unresolved", entry.status)
        assertTrue(entry.note, entry.note.contains("only its type matches"))
    }

    @Test
    fun readableFieldNameIsStillEvidence() {
        val entry = memberInVersion2("field", holder("q/h", "I", "albumId"), "albumId", holder("r/h", "I", "albumId"))
        assertEquals(ResolvedEntry("field", "albumId", "resolved", "fingerprint"), entry)
    }

    @Test
    fun fieldWithOnlyItsNameLeftIsNotChanged() {
        // apart from its type, only the field's scrambled name shape (`*`) is left, which proves nothing
        val catalog = EngineFixtures.catalog("k.thing" to "class", "k.thing.value" to "field")
        val v1 = EngineFixtures.run(
            EngineFixtures.index(holder("q/h", "I")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.h"), EngineFixtures.pin("k.thing.value", "f")),
        )
        assertTrue(v1.fingerprints.byKey.containsKey("k.thing.value"))
        val v2 = EngineFixtures.run(
            EngineFixtures.index(holder("r/h", "J")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "r.h")),
            v1.fingerprints,
        )
        val entry = v2.entries.getValue("k.thing.value")
        assertEquals("unresolved", entry.status)
        assertTrue(entry.note, entry.note.contains("no close look-alike was found"))
    }

    @Test
    fun methodWithOneTextAndAddedInputIsChanged() {
        val catalog = EngineFixtures.catalog("k.thing" to "class", "k.thing.run" to "method")
        val v1 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("q/a", "m", "I", texts = 1)),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.a"), EngineFixtures.pin("k.thing.run", "m")),
        )
        // the full score is 1 of 3 (33%); without the signature it is 1 of 1
        val v2 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("r/d", "n", "II", texts = 1)),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "r.d")),
            v1.fingerprints,
        )
        val entry = v2.entries.getValue("k.thing.run")
        assertEquals("changed", entry.status)
        assertEquals("", entry.value)
        assertTrue(entry.note, entry.note.contains("it now takes 2 inputs instead of 1"))
    }

    @Test
    fun classLookAlikeMustAgreeWithLinkedKeys() {
        val catalog = EngineFixtures.catalog("k.base" to "class", "k.thing" to "class")
        val v1 = EngineFixtures.run(
            EngineFixtures.index(lookAlike("q/a", "m", "I")),
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.thing", "q.a")),
        )
        // the recipe finds nothing, so the look-alike decides; the recipe also says the class extends k.base
        val recipes = EngineFixtures.recipes(
            """{"key": "k.thing", "kind": "class", "where": [{"string": "fp/missing"}, {"extends": {"key": "k.base"}}]}""",
        )
        val base = ".class public Lr/base;\n.super Ljava/lang/Object;\n"
        val pins = listOf(EngineFixtures.pin("k.base", "r.base"))

        val disagrees = EngineFixtures.run(
            EngineFixtures.index(base, lookAlike("r/b", "m", "I")),
            catalog,
            recipes,
            pins,
            v1.fingerprints,
        ).entries.getValue("k.thing")
        assertEquals("unresolved", disagrees.status)
        assertTrue(disagrees.note, disagrees.note.contains("it does not agree with k.base"))

        // 12 of 14 items (85%): only the super shape differs
        val agrees = EngineFixtures.run(
            EngineFixtures.index(base, lookAlike("r/b", "m", "I", superClass = "r/base")),
            catalog,
            recipes,
            pins,
            v1.fingerprints,
        ).entries.getValue("k.thing")
        assertEquals(ResolvedEntry("class", "r.b", "resolved", "fingerprint"), agrees)
    }

    /** Version 1 for the boundary tests: `k.thing` = `q.a` with 37 texts, so its fingerprint has 40 items. */
    private fun version1With37Texts(): Fingerprints = EngineFixtures.run(
        EngineFixtures.index(lookAlike("q/a", "m", "I", texts = 37)),
        classCatalog,
        emptyList(),
        listOf(EngineFixtures.pin("k.thing", "q.a")),
    ).fingerprints

    private fun thingInVersion2(before: Fingerprints, vararg classes: String): ResolvedEntry =
        EngineFixtures.run(EngineFixtures.index(*classes), classCatalog, emptyList(), previous = before)
            .entries.getValue("k.thing")

    @Test
    fun acceptLineIsEightyPercent() {
        val before = version1With37Texts()
        // 29 of the texts: 32 of 40 items = exactly 80%
        assertEquals(
            ResolvedEntry("class", "r.b", "resolved", "fingerprint"),
            thingInVersion2(before, lookAlike("r/b", "m", "I", texts = 29)),
        )
        // 28 of the texts: 31 of 40 = 77.5%
        val under = thingInVersion2(before, lookAlike("r/b", "m", "I", texts = 28))
        assertEquals("unresolved", under.status)
        assertTrue(under.note, under.note.contains("only 77% alike (needs 80%)"))
    }

    @Test
    fun marginLineIsFifteenPoints() {
        val before = version1With37Texts()
        // 100% against 34 of 40 = 85%: exactly 15 points ahead
        assertEquals(
            ResolvedEntry("class", "r.b", "resolved", "fingerprint"),
            thingInVersion2(before, lookAlike("r/b", "m", "I", texts = 37), lookAlike("r/c", "m", "I", texts = 31)),
        )
        // 100% against 35 of 40 = 87.5%: 12.5 points ahead, not a tie, still too close
        val close = thingInVersion2(before, lookAlike("r/b", "m", "I", texts = 37), lookAlike("r/c", "m", "I", texts = 32))
        assertEquals("unresolved", close.status)
        assertTrue(close.note, close.note.contains("too close to tell apart (100% and 87%)"))
    }

    @Test
    fun scoreArithmeticAtTheLines() {
        fun score(shared: Int, total: Int): Score {
            val both = (0 until shared).map { "x$it" }
            val onlyA = (0 until total - shared).map { "a$it" }
            return Score.of((both + onlyA).toSet(), both.toSet())
        }
        assertTrue(score(80, 100).atLeast(80))
        assertFalse(score(79, 100).atLeast(80))
        assertTrue(score(95, 100).leads(score(80, 100), 15))
        assertFalse(score(95, 100).leads(score(81, 100), 15))
        assertEquals(79, score(799, 1000).percent())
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
