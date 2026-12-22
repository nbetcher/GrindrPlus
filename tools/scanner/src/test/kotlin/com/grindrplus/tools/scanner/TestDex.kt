package com.grindrplus.tools.scanner

import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import java.io.File
import java.nio.file.Files

/** Builds small DEX files from smali text for tests. */
object TestDex {

    /** Class `a.b`: a string, a `Long c` field, a `toString` printing `viewableUntil=` + c, a constructor storing param 2 in c. */
    val CLASS_B = """
        .class public La/b;
        .super Ljava/lang/Object;

        .field public final c:Ljava/lang/Long;

        .method public constructor <init>(ILjava/lang/String;Ljava/lang/Long;)V
            .registers 5
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            move-object v0, p3
            iput-object v0, p0, La/b;->c:Ljava/lang/Long;
            return-void
        .end method

        .method public path()Ljava/lang/String;
            .registers 2
            const-string v0, "v1/albums/red-dot"
            return-object v0
        .end method

        .method public toString()Ljava/lang/String;
            .registers 3
            new-instance v0, Ljava/lang/StringBuilder;
            const-string v1, "Album(viewableUntil="
            invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
            iget-object v1, p0, La/b;->c:Ljava/lang/Long;
            invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/Object;)Ljava/lang/StringBuilder;
            const-string v1, ")"
            invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object v0
            return-object v0
        .end method
    """.trimIndent()

    /** Class `a.d` extending `a.b`. */
    val CLASS_D = """
        .class public La/d;
        .super La/b;
    """.trimIndent()

    /** `a.d` again but extending Object, to check that the first DEX file wins. */
    val CLASS_D_OTHER = """
        .class public La/d;
        .super Ljava/lang/Object;
    """.trimIndent()

    /**
     * Class `a.e` in the shape real builds use: `toString` reads every field first, then builds the text,
     * and hands part of the work to the shared helper `a.h.a`. Its constructor takes a long.
     */
    val CLASS_E = """
        .class public La/e;
        .super Ljava/lang/Object;

        .field public final x:J
        .field public final y:Ljava/lang/String;
        .field public final z:I

        .method public constructor <init>(JLjava/lang/String;I)V
            .registers 5
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            iput-wide p1, p0, La/e;->x:J
            iput-object p3, p0, La/e;->y:Ljava/lang/String;
            iput p4, p0, La/e;->z:I
            return-void
        .end method

        .method public toString()Ljava/lang/String;
            .registers 8
            iget-wide v0, p0, La/e;->x:J
            iget-object v2, p0, La/e;->y:Ljava/lang/String;
            iget v3, p0, La/e;->z:I
            new-instance v4, Ljava/lang/StringBuilder;
            const-string v5, "E(x="
            invoke-direct {v4, v5}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
            invoke-virtual {v4, v0, v1}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;
            const-string v5, ", y="
            const-string v6, ", z="
            invoke-static {v4, v5, v2, v6}, La/h;->a(Ljava/lang/StringBuilder;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V
            invoke-virtual {v4, v3}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;
            const-string v5, ")"
            invoke-virtual {v4, v5}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {v4}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object v0
            return-object v0
        .end method
    """.trimIndent()

    /** The shared helper: appends its three texts in order. */
    val CLASS_H = """
        .class public La/h;
        .super Ljava/lang/Object;

        .method public static a(Ljava/lang/StringBuilder;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V
            .registers 4
            invoke-virtual {p0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {p0, p2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {p0, p3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            return-void
        .end method

        .method public static b(JLjava/lang/StringBuilder;Ljava/lang/String;Ljava/lang/String;)V
            .registers 5
            invoke-virtual {p2, p3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {p2, p4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            return-void
        .end method
    """.trimIndent()

    /** Class `a.k`: `toString` passes a long ahead of the builder, label and field to the helper `a.h.b`. */
    val CLASS_K = """
        .class public La/k;
        .super Ljava/lang/Object;

        .field public final w:Ljava/lang/String;

        .method public toString()Ljava/lang/String;
            .registers 7
            iget-object v0, p0, La/k;->w:Ljava/lang/String;
            new-instance v1, Ljava/lang/StringBuilder;
            invoke-direct {v1}, Ljava/lang/StringBuilder;-><init>()V
            const-wide/16 v2, 0x7
            const-string v4, "K(w="
            invoke-static {v2, v3, v1, v4, v0}, La/h;->b(JLjava/lang/StringBuilder;Ljava/lang/String;Ljava/lang/String;)V
            invoke-virtual {v1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object v5
            return-object v5
        .end method
    """.trimIndent()

    /** Class `a.m`: the label goes to one builder and the field to another, so they must not pair. */
    val CLASS_M = """
        .class public La/m;
        .super Ljava/lang/Object;

        .field public final p:Ljava/lang/String;

        .method public toString()Ljava/lang/String;
            .registers 5
            new-instance v0, Ljava/lang/StringBuilder;
            invoke-direct {v0}, Ljava/lang/StringBuilder;-><init>()V
            new-instance v1, Ljava/lang/StringBuilder;
            invoke-direct {v1}, Ljava/lang/StringBuilder;-><init>()V
            const-string v2, "M(p="
            invoke-virtual {v0, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            iget-object v3, p0, La/m;->p:Ljava/lang/String;
            invoke-virtual {v1, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
            invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
            move-result-object v0
            return-object v0
        .end method
    """.trimIndent()

    /** Class `a.f`: the constructor stores `p1 ?: p2`, so which parameter lands in `s` is not certain. */
    val CLASS_F = """
        .class public La/f;
        .super Ljava/lang/Object;

        .field public final s:Ljava/lang/String;

        .method public constructor <init>(Ljava/lang/String;Ljava/lang/String;)V
            .registers 3
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            if-nez p1, :keep
            move-object p1, p2
            :keep
            iput-object p1, p0, La/f;->s:Ljava/lang/String;
            return-void
        .end method
    """.trimIndent()

    /** Assembles the given smali class texts into one DEX file. */
    fun assemble(vararg classes: String, api: Int = 26): ByteArray {
        val dir = Files.createTempDirectory("testdex").toFile()
        try {
            val inputs = classes.mapIndexed { i, text ->
                File(dir, "c$i.smali").apply { writeText(text + "\n", Charsets.UTF_8) }.absolutePath
            }
            val out = File(dir, "out.dex")
            val options = SmaliOptions().apply {
                outputDexFile = out.absolutePath
                apiLevel = api
                jobs = 1
            }
            check(Smali.assemble(options, inputs)) { "smali could not assemble the test classes" }
            return out.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }
}
