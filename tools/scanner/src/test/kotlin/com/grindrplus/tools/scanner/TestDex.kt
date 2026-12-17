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

    /** Assembles the given smali class texts into one DEX file. */
    fun assemble(vararg classes: String): ByteArray {
        val dir = Files.createTempDirectory("testdex").toFile()
        try {
            val inputs = classes.mapIndexed { i, text ->
                File(dir, "c$i.smali").apply { writeText(text + "\n", Charsets.UTF_8) }.absolutePath
            }
            val out = File(dir, "out.dex")
            val options = SmaliOptions().apply {
                outputDexFile = out.absolutePath
                apiLevel = 26
                jobs = 1
            }
            check(Smali.assemble(options, inputs)) { "smali could not assemble the test classes" }
            return out.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }
}
