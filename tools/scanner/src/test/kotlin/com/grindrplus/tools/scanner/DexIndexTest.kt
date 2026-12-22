package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.dex.FieldInfo
import com.grindrplus.tools.scanner.dex.toStringLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DexIndexTest {
    private val index = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_B, TestDex.CLASS_D)))

    @Test
    fun readsStringsFieldsAndToStringLabels() {
        val b = index.byName("a.b")!!
        assertEquals("viewableUntil=", b.toStringLabels().keys.single())
        assertEquals("c", b.toStringLabels()["viewableUntil="])
        assertTrue(b.strings.contains("v1/albums/red-dot"))
        assertEquals(listOf(FieldInfo("c", "java.lang.Long")), b.fields)
        assertEquals("java.lang.Object", b.superName)
        assertEquals("a.b", index.byName("a.d")!!.superName)
        assertNull(index.byName("a.zzz"))

        val toString = b.methods.single { it.name == "toString" }
        assertTrue(toString.invokes.contains("java.lang.StringBuilder#append(java.lang.Object)java.lang.StringBuilder"))
    }

    @Test
    fun constructorParamStores() {
        val init = index.byName("a.b")!!.methods.single { it.name == "<init>" }
        assertEquals(listOf("int", "java.lang.String", "java.lang.Long"), init.params)
        assertEquals("void", init.returns)
        assertEquals("c", init.paramStores[2])
        assertEquals(1, init.paramStores.size)
    }

    @Test
    fun textsAroundANewerInstructionAreRead() {
        // invoke-polymorphic came with Android 8 and is longer than what older instruction lists expect there
        val dex = TestDex.assemble(
            """
            .class public La/n;
            .super Ljava/lang/Object;

            .method public static run(Ljava/lang/invoke/MethodHandle;)V
                .registers 2
                const-string v0, "before the call"
                invoke-polymorphic {p0, v0}, Ljava/lang/invoke/MethodHandle;->invokeExact([Ljava/lang/Object;)Ljava/lang/Object;, (Ljava/lang/String;)V
                const-string v0, "after the call"
                return-void
            .end method
            """.trimIndent(),
            api = 28,
        )
        val run = DexIndex(listOf(dex)).byName("a.n")!!.methods.single { it.name == "run" }
        assertEquals(setOf("before the call", "after the call"), run.strings)
    }

    @Test
    fun classesSortedByName() {
        // a.d comes first in the input; the index still lists a.b first
        val split = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_D), TestDex.assemble(TestDex.CLASS_B)))
        assertEquals(listOf("a.b", "a.d"), split.classes.map { it.name })
        assertNotNull(split.byName("a.d"))
    }

    @Test
    fun javaNamesFromDescriptors() {
        assertEquals("q30.f\$a", DexIndex.javaName("Lq30/f\$a;"))
        assertEquals("int[]", DexIndex.javaName("[I"))
        assertEquals("java.lang.String[][]", DexIndex.javaName("[[Ljava/lang/String;"))
        assertEquals("void", DexIndex.javaName("V"))
    }

    @Test
    fun toStringLabelsWhenFieldsAreReadFirst() {
        val e = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_E, TestDex.CLASS_H))).byName("a.e")!!
        assertEquals(mapOf("x=" to "x", "y=" to "y", "z=" to "z"), e.toStringLabels())
    }

    @Test
    fun constructorWithLongParam() {
        val e = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_E, TestDex.CLASS_H))).byName("a.e")!!
        val init = e.methods.single { it.name == "<init>" }
        assertEquals(listOf("long", "java.lang.String", "int"), init.params)
        assertEquals(mapOf(0 to "x", 1 to "y", 2 to "z"), init.paramStores)
    }

    @Test
    fun constructorStoreAfterBranchIsLeftOut() {
        val f = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_F))).byName("a.f")!!
        assertEquals(emptyMap<Int, String>(), f.methods.single { it.name == "<init>" }.paramStores)
    }

    @Test
    fun sameClassInTwoDexFilesFirstWins() {
        val first = TestDex.assemble(TestDex.CLASS_D)
        val second = TestDex.assemble(TestDex.CLASS_D_OTHER)
        assertEquals("a.b", DexIndex(listOf(first, second)).byName("a.d")!!.superName)
        assertEquals("java.lang.Object", DexIndex(listOf(second, first)).byName("a.d")!!.superName)
        assertEquals(1, DexIndex(listOf(first, second)).classes.size)
    }

    @Test
    fun toStringLabelsThroughHelperWithLongArgument() {
        val k = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_K, TestDex.CLASS_H))).byName("a.k")!!
        assertEquals(mapOf("w=" to "w"), k.toStringLabels())
    }

    @Test
    fun labelAndFieldOnDifferentBuildersDoNotPair() {
        val m = DexIndex(listOf(TestDex.assemble(TestDex.CLASS_M))).byName("a.m")!!
        assertEquals(emptyMap<String, String>(), m.toStringLabels())
    }

    @Test
    fun methodAnnotationValuesGroupsByType() {
        val api = """
            .class public interface abstract Lx/api;
            .super Ljava/lang/Object;

            .annotation runtime Lretrofit2/http/POST;
                value = "class/level"
            .end annotation

            .method public abstract one()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/GET;
                    value = "v1/albums"
                .end annotation
            .end method

            .method public abstract two()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/GET;
                    value = "v3/me/prefs"
                .end annotation
                .annotation runtime Lx/Mark;
                .end annotation
            .end method

            .method public abstract three()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/POST;
                    value = "v3/me/prefs/phrases"
                .end annotation
            .end method
        """.trimIndent()
        val other = """
            .class public interface abstract Lx/other;
            .super Ljava/lang/Object;

            .method public abstract four()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/GET;
                    value = "v1/albums"
                .end annotation
            .end method
        """.trimIndent()
        val index = DexIndex(listOf(TestDex.assemble(api, other)))

        // values from every class, grouped by the annotation's type, each once
        assertEquals(setOf("v1/albums", "v3/me/prefs"), index.methodAnnotationValues("retrofit2.http.GET"))
        // a class's own annotation is not a method annotation
        assertEquals(setOf("v3/me/prefs/phrases"), index.methodAnnotationValues("retrofit2.http.POST"))
        // an annotation without a value, and a type no method uses, give nothing
        assertEquals(emptySet<String>(), index.methodAnnotationValues("x.Mark"))
        assertEquals(emptySet<String>(), index.methodAnnotationValues("retrofit2.http.PUT"))
    }
}
