package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.dex.toStringLabels
import org.junit.Assert.assertEquals
import org.junit.Test

/** `toString()` shapes from real builds (26.0.1 and 26.28.0), and the cases that must stay unpaired. */
class ToStringShapesTest {

    /** Shared helpers in the shapes R8 makes. */
    private val helpers = """
        .class public Ls/h;
        .super Ljava/lang/Object;

        # the last label and the closing text, then the text of the builder (writes p0 at the end)
        .method public static a(Ljava/lang/String;Ljava/lang/String;Ljava/lang/StringBuilder;ZZ)Ljava/lang/String;
            .registers 5
            invoke-virtual {p2, p3}, Ljava/lang/StringBuilder;->append(Z)Ljava/lang/StringBuilder;
            invoke-virtual {p2, p0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {p2, p4}, Ljava/lang/StringBuilder;->append(Z)Ljava/lang/StringBuilder;
            invoke-virtual {p2, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {p2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object p0
            return-object p0
        .end method

        # a whole one-field toString: neither takes nor returns a builder
        .method public static b(Ljava/lang/String;Ljava/lang/String;Ljava/util/List;)Ljava/lang/String;
            .registers 4
            new-instance v0, Ljava/lang/StringBuilder;
            invoke-direct {v0, p0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
            invoke-virtual {v0, p2}, Ljava/lang/StringBuilder;->append(Ljava/lang/Object;)Ljava/lang/StringBuilder;
            invoke-virtual {v0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object p1
            return-object p1
        .end method

        # makes the builder: first label, a long, the next label
        .method public static c(JLjava/lang/String;Ljava/lang/String;)Ljava/lang/StringBuilder;
            .registers 5
            new-instance v0, Ljava/lang/StringBuilder;
            invoke-direct {v0, p2}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
            invoke-virtual {v0, p0, p1}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;
            invoke-virtual {v0, p3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            return-object v0
        .end method
    """.trimIndent()

    /** A Kotlin value class (like Compose `Color`): its static `toString-impl` prints its own label. */
    private val valueClass = """
        .class public final Ls/c;
        .super Ljava/lang/Object;

        .method public static toString-impl(J)Ljava/lang/String;
            .registers 4
            new-instance v0, Ljava/lang/StringBuilder;
            const-string v1, "Color(value="
            invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
            invoke-virtual {v0, p0, p1}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;
            invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object v0
            return-object v0
        .end method
    """.trimIndent()

    private fun labelsOf(name: String, vararg classes: String): Map<String, String> =
        DexIndex(listOf(TestDex.assemble(*classes))).byName(name)!!.toStringLabels()

    @Test
    fun lastLabelInsideHelperThatReturnsText() {
        val shuffle = """
            .class public Ls/v;
            .super Ljava/lang/Object;

            .field public final i:Z
            .field public final j:Z

            .method public toString()Ljava/lang/String;
                .registers 6
                new-instance v0, Ljava/lang/StringBuilder;
                const-string v1, "V(first="
                invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                const-string v1, ", last="
                const-string v2, ")"
                iget-boolean v3, p0, Ls/v;->i:Z
                iget-boolean v4, p0, Ls/v;->j:Z
                invoke-static {v1, v2, v0, v3, v4}, Ls/h;->a(Ljava/lang/String;Ljava/lang/String;Ljava/lang/StringBuilder;ZZ)Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        assertEquals(mapOf("first=" to "i", "last=" to "j"), labelsOf("s.v", shuffle, helpers))
    }

    @Test
    fun oneFieldToStringThroughTextHelper() {
        val albumsList = """
            .class public Ls/l;
            .super Ljava/lang/Object;

            .field private albums:Ljava/util/List;

            .method public toString()Ljava/lang/String;
                .registers 4
                iget-object v0, p0, Ls/l;->albums:Ljava/util/List;
                const-string v1, "AlbumsList(albums="
                const-string v2, ")"
                invoke-static {v1, v2, v0}, Ls/h;->b(Ljava/lang/String;Ljava/lang/String;Ljava/util/List;)Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        assertEquals(mapOf("albums=" to "albums"), labelsOf("s.l", albumsList, helpers))
    }

    @Test
    fun thisRegisterReusedForTheLastFieldAndValueClassText() {
        // 26.28.0: the last field is read into the register that held `this`; a value class field prints via
        // its toString-impl
        val album = """
            .class public Ls/a;
            .super Ljava/lang/Object;

            .field public final a:J
            .field public final b:J
            .field public final c:Ljava/util/List;

            .method public toString()Ljava/lang/String;
                .registers 6
                const-string v0, "Album(albumId="
                const-string v1, ", color="
                iget-wide v2, p0, Ls/a;->a:J
                invoke-static {v2, v3, v0, v1}, Ls/h;->c(JLjava/lang/String;Ljava/lang/String;)Ljava/lang/StringBuilder;
                move-result-object v0
                iget-wide v1, p0, Ls/a;->b:J
                invoke-static {v1, v2}, Ls/c;->toString-impl(J)Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ", sharedWithProfileIds="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object p0, p0, Ls/a;->c:Ljava/util/List;
                invoke-virtual {v0, p0}, Ljava/lang/StringBuilder;->append(Ljava/lang/Object;)Ljava/lang/StringBuilder;
                const-string p0, ")"
                invoke-virtual {v0, p0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object p0
                return-object p0
            .end method
        """.trimIndent()
        // the value class's own "value=" is not a label of this class
        assertEquals(
            mapOf("albumId=" to "a", "color=" to "b", "sharedWithProfileIds=" to "c"),
            labelsOf("s.a", album, helpers, valueClass),
        )
    }

    @Test
    fun textOfOneFieldStandsForTheField() {
        // String.valueOf, Arrays.toString, Arrays.deepToString and toString() on the field itself
        val texts = """
            .class public Ls/t;
            .super Ljava/lang/Object;

            .field public final a:I
            .field public final b:[I
            .field public final c:[[Ljava/lang/String;
            .field public final d:Ljava/lang/Object;

            .method public toString()Ljava/lang/String;
                .registers 4
                new-instance v0, Ljava/lang/StringBuilder;
                const-string v1, "T(a="
                invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                iget v1, p0, Ls/t;->a:I
                invoke-static {v1}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ", b="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object v1, p0, Ls/t;->b:[I
                invoke-static {v1}, Ljava/util/Arrays;->toString([I)Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ", c="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object v1, p0, Ls/t;->c:[[Ljava/lang/String;
                invoke-static {v1}, Ljava/util/Arrays;->deepToString([Ljava/lang/Object;)Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ", d="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object v1, p0, Ls/t;->d:Ljava/lang/Object;
                invoke-virtual {v1}, Ljava/lang/Object;->toString()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                const-string v1, ")"
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        assertEquals(mapOf("a=" to "a", "b=" to "b", "c=" to "c", "d=" to "d"), labelsOf("s.t", texts))
    }

    @Test
    fun helpersOwnLabelTextIsNotThisClasssLabel() {
        // a helper (not a known text-of call) that prints "PointerId(value=" + its input: neither "value=" nor
        // "id=" may pair with the field
        val pointer = """
            .class public Ls/p;
            .super Ljava/lang/Object;

            .method public static a(J)Ljava/lang/String;
                .registers 4
                new-instance v0, Ljava/lang/StringBuilder;
                const-string v1, "PointerId(value="
                invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                invoke-virtual {v0, p0, p1}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        val change = """
            .class public Ls/e;
            .super Ljava/lang/Object;

            .field public final id:J

            .method public toString()Ljava/lang/String;
                .registers 5
                new-instance v0, Ljava/lang/StringBuilder;
                const-string v1, "Change(id="
                invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                iget-wide v1, p0, Ls/e;->id:J
                invoke-static {v1, v2}, Ls/p;->a(J)Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        assertEquals(emptyMap<String, String>(), labelsOf("s.e", change, pointer))
    }

    /**
     * Class `s.q`. Its toString makes a builder, appends "Q(x=" and then field `x` read through the `this`
     * register (p0), all in one straight stretch. After that it overwrites p0 with `next`. [head] goes between a
     * first plain instruction and that body, [tail] right after it, and [payload] after the return. Whether the pair
     * may form is decided only by where code can go from [tail]: on and out, or back to the body, where p0 might
     * hold `next` instead of `this`.
     */
    private fun node(head: List<String>, tail: List<String>, payload: List<String> = emptyList()): String =
        (
            listOf(
                ".class public Ls/q;",
                ".super Ljava/lang/Object;",
                ".field public final x:Ljava/lang/String;",
                ".field public final next:Ls/q;",
                ".method public toString()Ljava/lang/String;",
                ".registers 4",
                // a first plain instruction, so the method's start is never a jump target
                "const/4 v2, 0",
            ) + head + listOf(
                "new-instance v0, Ljava/lang/StringBuilder;",
                "const-string v1, \"Q(x=\"",
                "invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V",
                "iget-object v2, p0, Ls/q;->x:Ljava/lang/String;",
                "invoke-virtual {v0, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;",
                "iget-object p0, p0, Ls/q;->next:Ls/q;",
            ) + tail + listOf(
                "invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;",
                "move-result-object v0",
                "return-object v0",
            ) + payload + ".end method"
            ).joinToString("\n")

    @Test
    fun thisIsTrustedUntilItsRegisterIsWrittenWhenCodeOnlyRunsForward() {
        // the same body with forward branches only: p0 is still `this` when x is read, so the pair forms
        val forward = node(
            head = listOf("if-eqz v2, :body", ":body"),
            tail = listOf("if-nez p0, :done", ":done"),
        )
        assertEquals(mapOf("x=" to "x"), labelsOf("s.q", forward))
    }

    @Test
    fun thisIsNotTrustedPastAJumpBackOnceItsRegisterIsWritten() {
        // Each of these lets code come back to the body after p0 = next, so `x` may be next's field. Every other
        // value (builder, label, field read) is set in the body's own stretch: only the `this` rule stops the pair.
        val loop = node(
            head = listOf(":loop"),
            tail = listOf("if-nez p0, :loop"),
        )
        assertEquals(emptyMap<String, String>(), labelsOf("s.q", loop))

        // a catch handler ahead of the end of its try range: a throw in the body runs the body again
        val handler = node(
            head = listOf("goto :start", ":handler", "move-exception v1", ":start", ":try_start"),
            tail = listOf(":try_end", ".catchall {:try_start .. :try_end} :handler"),
        )
        assertEquals(emptyMap<String, String>(), labelsOf("s.q", handler))

        // a switch case that jumps back to the body
        val switch = node(
            head = listOf(":loop"),
            tail = listOf("const/4 v1, 0", "packed-switch v1, :cases"),
            payload = listOf(":cases", ".packed-switch 0x0", ":loop", ".end packed-switch"),
        )
        assertEquals(emptyMap<String, String>(), labelsOf("s.q", switch))
    }
}
