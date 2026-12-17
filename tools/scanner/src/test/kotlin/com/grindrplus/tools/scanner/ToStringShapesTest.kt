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

    @Test
    fun thisIsNotTrustedPastAJumpBackOnceItsRegisterIsWritten() {
        // after the loop goes round, p0 holds `next`, not `this`
        val node = """
            .class public Ls/q;
            .super Ljava/lang/Object;

            .field public final x:Ljava/lang/String;
            .field public final next:Ls/q;

            .method public toString()Ljava/lang/String;
                .registers 4
                new-instance v0, Ljava/lang/StringBuilder;
                invoke-direct {v0}, Ljava/lang/StringBuilder;-><init>()V
                :loop
                const-string v1, "Q(x="
                invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object v2, p0, Ls/q;->x:Ljava/lang/String;
                invoke-virtual {v0, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                iget-object p0, p0, Ls/q;->next:Ls/q;
                if-nez p0, :loop
                invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()
        assertEquals(emptyMap<String, String>(), labelsOf("s.q", node))
    }
}
