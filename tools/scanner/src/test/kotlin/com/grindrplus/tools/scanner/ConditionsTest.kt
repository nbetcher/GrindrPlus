package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.io.ResolvedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The recipe conditions added for real Grindr code: storedFromParam, storedByConstructor, returnsField, ... */
class ConditionsTest {

    /**
     * Class `c.t`: fields `a`, `b` (both stored by constructors) and `n` (never stored). Constructor
     * `(String, String)` stores input 0 in `a` and input 1 in `b`; constructor `(String)` stores input 0 in `b`.
     * `getA`/`getB` are plain getters; `describe` reads `a` but does more; `send(url, token)` null-checks its
     * inputs the Kotlin way.
     */
    private val holder = """
        .class public Lc/t;
        .super Ljava/lang/Object;

        .field public final a:Ljava/lang/String;
        .field public final b:Ljava/lang/String;
        .field public n:Ljava/lang/String;

        .method public constructor <init>(Ljava/lang/String;Ljava/lang/String;)V
            .registers 3
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            iput-object p1, p0, Lc/t;->a:Ljava/lang/String;
            iput-object p2, p0, Lc/t;->b:Ljava/lang/String;
            return-void
        .end method

        .method public constructor <init>(Ljava/lang/String;)V
            .registers 2
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            iput-object p1, p0, Lc/t;->b:Ljava/lang/String;
            return-void
        .end method

        .method public getA()Ljava/lang/String;
            .registers 2
            iget-object v0, p0, Lc/t;->a:Ljava/lang/String;
            return-object v0
        .end method

        .method public getB()Ljava/lang/String;
            .registers 2
            iget-object v0, p0, Lc/t;->b:Ljava/lang/String;
            return-object v0
        .end method

        .method public describe()Ljava/lang/String;
            .registers 2
            iget-object v0, p0, Lc/t;->a:Ljava/lang/String;
            invoke-virtual {v0}, Ljava/lang/String;->trim()Ljava/lang/String;
            move-result-object v0
            return-object v0
        .end method

        .method public send(Ljava/lang/String;Ljava/lang/String;)V
            .registers 4
            const-string v0, "url"
            invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            const-string v0, "token"
            invoke-static {p2, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            return-void
        .end method
    """.trimIndent()

    /** Two Retrofit-style interfaces whose methods carry `@GET` paths. */
    private val apis = listOf(
        """
            .class public interface abstract Lc/api;
            .super Ljava/lang/Object;

            .method public abstract prefs()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/GET;
                    value = "v3/me/prefs"
                .end annotation
            .end method
        """.trimIndent(),
        """
            .class public interface abstract Lc/other;
            .super Ljava/lang/Object;

            .method public abstract albums()Ljava/lang/Object;
                .annotation runtime Lretrofit2/http/GET;
                    value = "v2/albums"
                .end annotation
            .end method
        """.trimIndent(),
    )

    private val index = EngineFixtures.index(holder, *apis.toTypedArray())

    private val holderRecipe = """{"key": "k.t", "kind": "class", "where": [{"name": "c.t"}]}"""

    /** Runs [recipes] (plus the `k.t` class recipe) for catalog [keys] and returns the entries by key. */
    private fun resolve(keys: List<Pair<String, String>>, vararg recipes: String): Map<String, ResolvedEntry> {
        val catalog = EngineFixtures.catalog("k.t" to "class", *keys.toTypedArray())
        return EngineFixtures.run(index, catalog, EngineFixtures.recipes(holderRecipe, *recipes)).entries
    }

    private fun found(kind: String, value: String) = ResolvedEntry(kind, value, "resolved", "recipe")

    @Test
    fun modelReadsGettersFieldReadsAndParamNames() {
        val t = index.byName("c.t")!!
        assertEquals("a", t.methods.single { it.name == "getA" }.returnsOwnField)
        assertNull(t.methods.single { it.name == "describe" }.returnsOwnField)
        assertTrue(t.methods.single { it.name == "describe" }.fieldReads.contains("c.t#a"))
        assertEquals(mapOf(0 to "url", 1 to "token"), t.methods.single { it.name == "send" }.paramNames)
    }

    /**
     * Class `c.w`: a long field `w` with an instance getter, a static method with the same body (not a getter of
     * `this`), a static getter of a static field, and `check`, whose null checks name only its last input:
     * input 0's register is overwritten before its check, input 1's name is loaded before a branch, input 2 is
     * given two names. Class `c.u`: its constructor `(c.w, int)` stores input 0 in `v` and input 1 in `n`.
     */
    private val wide = """
        .class public Lc/w;
        .super Ljava/lang/Object;

        .field public final w:J
        .field public static s:Ljava/lang/String;

        .method public getW()J
            .registers 3
            iget-wide v0, p0, Lc/w;->w:J
            return-wide v0
        .end method

        .method public static peek(Lc/w;)J
            .registers 3
            iget-wide v0, p0, Lc/w;->w:J
            return-wide v0
        .end method

        .method public static getS()Ljava/lang/String;
            .registers 1
            sget-object v0, Lc/w;->s:Ljava/lang/String;
            return-object v0
        .end method

        .method public static check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V
            .registers 5
            const-string p0, "replaced"
            const-string v0, "first"
            invoke-static {p0, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            const-string v0, "second"
            if-eqz p1, :checked
            :checked
            invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            const-string v0, "third"
            invoke-static {p2, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            const-string v0, "other"
            invoke-static {p2, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            const-string v0, "fourth"
            invoke-static {p3, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V
            return-void
        .end method
    """.trimIndent()

    private val user = """
        .class public Lc/u;
        .super Ljava/lang/Object;

        .field public final v:Lc/w;
        .field public final n:I

        .method public constructor <init>(Lc/w;I)V
            .registers 3
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            iput-object p1, p0, Lc/u;->v:Lc/w;
            iput p2, p0, Lc/u;->n:I
            return-void
        .end method
    """.trimIndent()

    private val wideIndex = EngineFixtures.index(wide, user)

    @Test
    fun getterOnlyForAnInstanceMethodReturningItsOwnField() {
        val w = wideIndex.byName("c.w")!!
        // a long field read and returned with the wide instructions
        assertEquals("w", w.methods.single { it.name == "getW" }.returnsOwnField)
        // the same body in a static method reads some other object's field, not this one's
        assertNull(w.methods.single { it.name == "peek" }.returnsOwnField)
        // a static field: read (sget) but no getter of `this`
        assertNull(w.methods.single { it.name == "getS" }.returnsOwnField)
        assertTrue(w.methods.single { it.name == "getS" }.fieldReads.contains("c.w#s"))

        val result = EngineFixtures.run(
            wideIndex,
            EngineFixtures.catalog("k.w" to "class", "k.w.w" to "field", "k.w.getter" to "method"),
            EngineFixtures.recipes(
                """{"key": "k.w", "kind": "class", "where": [{"name": "c.w"}]}""",
                """{"key": "k.w.w", "kind": "field", "owner": "k.w", "where": [{"name": "w"}]}""",
                """{"key": "k.w.getter", "kind": "method", "owner": "k.w", "where": [{"returnsField": "k.w.w"}]}""",
            ),
        ).entries
        assertEquals(found("method", "getW"), result["k.w.getter"])
    }

    @Test
    fun paramNamesOnlyWhenCertain() {
        val check = wideIndex.byName("c.w")!!.methods.single { it.name == "check" }
        // 0: its register no longer holds the input; 1: the name was loaded before a branch; 2: two names
        assertEquals(mapOf(3 to "fourth"), check.paramNames)
    }

    @Test
    fun storedFromParamWithAKeyType() {
        val result = EngineFixtures.run(
            wideIndex,
            EngineFixtures.catalog("k.w" to "class", "k.u" to "class", "k.u.v" to "field", "k.u.none" to "field"),
            EngineFixtures.recipes(
                """{"key": "k.w", "kind": "class", "where": [{"name": "c.w"}]}""",
                """{"key": "k.u", "kind": "class", "where": [{"name": "c.u"}]}""",
                """{"key": "k.u.v", "kind": "field", "owner": "k.u", "where": [{"storedFromParam": {"index": 0, "params": [{"key": "k.w"}, "int"]}}]}""",
                // no constructor takes (c.w, long)
                """{"key": "k.u.none", "kind": "field", "owner": "k.u", "where": [{"storedFromParam": {"index": 0, "params": [{"key": "k.w"}, "long"]}}]}""",
            ),
        ).entries
        assertEquals(found("field", "v"), result["k.u.v"])
        assertEquals(ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 0 fields"), result["k.u.none"])
    }

    @Test
    fun storedFromParamWithAndWithoutInputs() {
        val two = """["java.lang.String", "java.lang.String"]"""
        val result = resolve(
            listOf("k.t.first" to "field", "k.t.second" to "field", "k.t.single" to "field", "k.t.agreed" to "field", "k.t.disputed" to "field"),
            """{"key": "k.t.first", "kind": "field", "owner": "k.t", "where": [{"storedFromParam": {"index": 0, "params": $two}}]}""",
            """{"key": "k.t.second", "kind": "field", "owner": "k.t", "where": [{"storedFromParam": {"index": 1, "params": $two}}]}""",
            """{"key": "k.t.single", "kind": "field", "owner": "k.t", "where": [{"storedFromParam": {"index": 0, "params": ["java.lang.String"]}}]}""",
            // without inputs every constructor must agree: a is always input 0 ...
            """{"key": "k.t.agreed", "kind": "field", "owner": "k.t", "where": [{"storedFromParam": {"index": 0}}]}""",
            // ... but b is input 1 in one constructor and input 0 in the other, so nothing is input 1 everywhere
            """{"key": "k.t.disputed", "kind": "field", "owner": "k.t", "where": [{"storedFromParam": {"index": 1}}]}""",
        )
        assertEquals(found("field", "a"), result["k.t.first"])
        assertEquals(found("field", "b"), result["k.t.second"])
        assertEquals(found("field", "b"), result["k.t.single"])
        assertEquals(found("field", "a"), result["k.t.agreed"])
        assertEquals(ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 0 fields"), result["k.t.disputed"])
    }

    @Test
    fun storedByConstructor() {
        val result = resolve(
            listOf("k.t.stored" to "field", "k.t.notStored" to "field"),
            """{"key": "k.t.stored", "kind": "field", "owner": "k.t", "where": [{"storedByConstructor": true}]}""",
            """{"key": "k.t.notStored", "kind": "field", "owner": "k.t", "where": [{"not": {"storedByConstructor": true}}]}""",
        )
        assertEquals(ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 2 fields"), result["k.t.stored"])
        assertEquals(found("field", "n"), result["k.t.notStored"])
    }

    @Test
    fun returnsFieldAndReadsField() {
        val result = resolve(
            listOf("k.t.a" to "field", "k.t.getter" to "method", "k.t.readers" to "method", "k.t.notGetter" to "method"),
            """{"key": "k.t.a", "kind": "field", "owner": "k.t", "where": [{"name": "a"}]}""",
            """{"key": "k.t.getter", "kind": "method", "owner": "k.t", "where": [{"returnsField": "k.t.a"}]}""",
            // getA and describe both read a
            """{"key": "k.t.readers", "kind": "method", "owner": "k.t", "where": [{"readsField": "k.t.a"}]}""",
            """{"key": "k.t.notGetter", "kind": "method", "owner": "k.t", "where": [{"readsField": "k.t.a"}, {"not": {"returnsField": "k.t.a"}}]}""",
        )
        assertEquals(found("method", "getA"), result["k.t.getter"])
        assertEquals(ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 2 methods"), result["k.t.readers"])
        assertEquals(found("method", "describe"), result["k.t.notGetter"])
    }

    @Test
    fun positionAndParamName() {
        val result = resolve(
            listOf("k.t.send" to "method", "k.t.send.second" to "arg", "k.t.send.url" to "arg", "k.t.send.token" to "arg"),
            """{"key": "k.t.send", "kind": "method", "owner": "k.t", "where": [{"name": "send"}]}""",
            """{"key": "k.t.send.second", "kind": "arg", "method": "k.t.send", "where": [{"position": 1}, {"type": "java.lang.String"}]}""",
            """{"key": "k.t.send.url", "kind": "arg", "method": "k.t.send", "where": [{"paramName": "url"}]}""",
            """{"key": "k.t.send.token", "kind": "arg", "method": "k.t.send", "where": [{"paramName": "token"}]}""",
        )
        assertEquals(found("arg", "1"), result["k.t.send.second"])
        assertEquals(found("arg", "0"), result["k.t.send.url"])
        assertEquals(found("arg", "1"), result["k.t.send.token"])
    }

    @Test
    fun hasMethodAnnotation() {
        val result = resolve(
            listOf("k.prefs" to "class", "k.anyGet" to "class"),
            """{"key": "k.prefs", "kind": "class", "where": [{"hasMethodAnnotation": {"type": "retrofit2.http.GET", "value": "v3/me/prefs"}}]}""",
            // without a value both interfaces match
            """{"key": "k.anyGet", "kind": "class", "where": [{"hasMethodAnnotation": {"type": "retrofit2.http.GET"}}]}""",
        )
        assertEquals(found("class", "c.api"), result["k.prefs"])
        assertEquals(ResolvedEntry("class", "", "unresolved", "recipe", "Recipe matched 2 classes"), result["k.anyGet"])
    }

    @Test
    fun badShapesAreErrorsNamingFileAndKey() {
        fun error(condition: String, kind: String = "field"): String {
            val owner = if (kind == "class") "" else """"owner": "k.t", """
            val method = if (kind == "arg") """"method": "<init>", """ else ""
            val e = assertThrows(IllegalArgumentException::class.java) {
                EngineFixtures.recipes("""{"key": "k.t.x", "kind": "$kind", $owner$method"where": [$condition]}""")
            }
            assertTrue(e.message, e.message!!.contains("test.json"))
            assertTrue(e.message, e.message!!.contains("k.t.x"))
            return e.message!!
        }
        assertTrue(error("""{"storedByConstructor": false}""").contains("must be true"))
        assertTrue(error("""{"storedFromParam": {"index": 0, "type": "int"}}""").contains("unknown field \"type\""))
        assertTrue(error("""{"storedFromParam": {"params": ["int"]}}""").contains("needs an \"index\""))
        assertTrue(error("""{"storedFromParam": {"index": 1, "params": ["int"]}}""").contains("input 1 is not in a list of 1 inputs"))
        assertTrue(error("""{"position": 0}""").contains("a field recipe can't use \"position\""))
        assertTrue(error("""{"returnsField": "k.t.a"}""", kind = "arg").contains("recipe can't use \"returnsField\""))
        assertTrue(error("""{"hasMethodAnnotation": {"type": "retrofit2.http.GET"}}""").contains("recipe can't use \"hasMethodAnnotation\""))
        assertTrue(error("""{"hasMethodAnnotation": {"value": "v3/me/prefs"}}""", kind = "class").contains("needs a \"type\""))
        assertTrue(error("""{"paramName": ""}""", kind = "arg").contains("needs text"))
    }

    // ---- readBy ----

    /**
     * Session class `r.s` (lists interface `r.i`) with fields of different types: `a` String (read directly by the
     * header code), `b` Integer (read through the getter `getB`, called on `r.s`), `c` Long (read through the getter
     * `getC`, called on the interface `r.i`), `d` Double (read only by `describeD`, which does more than return it),
     * and `e` String (never read by the header code). Header class `r.h` has the one reading method `add`.
     */
    private val session = """
        .class public Lr/s;
        .super Ljava/lang/Object;
        .implements Lr/i;

        .field public a:Ljava/lang/String;
        .field public b:Ljava/lang/Integer;
        .field public c:Ljava/lang/Long;
        .field public d:Ljava/lang/Double;
        .field public e:Ljava/lang/String;

        .method public getB()Ljava/lang/Integer;
            .registers 2
            iget-object v0, p0, Lr/s;->b:Ljava/lang/Integer;
            return-object v0
        .end method

        .method public getC()Ljava/lang/Long;
            .registers 2
            iget-object v0, p0, Lr/s;->c:Ljava/lang/Long;
            return-object v0
        .end method

        .method public describeD()Ljava/lang/Double;
            .registers 2
            iget-object v0, p0, Lr/s;->d:Ljava/lang/Double;
            invoke-static {v0}, Ljava/util/Objects;->requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;
            return-object v0
        .end method
    """.trimIndent()

    private val sessionInterface = """
        .class public interface abstract Lr/i;
        .super Ljava/lang/Object;

        .method public abstract getC()Ljava/lang/Long;
        .end method

        .method public abstract describeD()Ljava/lang/Double;
        .end method
    """.trimIndent()

    private val header = """
        .class public Lr/h;
        .super Ljava/lang/Object;

        .method public add(Lr/s;Lr/i;)V
            .registers 4
            iget-object v0, p1, Lr/s;->a:Ljava/lang/String;
            invoke-virtual {p1}, Lr/s;->getB()Ljava/lang/Integer;
            invoke-interface {p2}, Lr/i;->getC()Ljava/lang/Long;
            invoke-interface {p2}, Lr/i;->describeD()Ljava/lang/Double;
            return-void
        .end method
    """.trimIndent()

    private val readIndex = EngineFixtures.index(session, sessionInterface, header)

    /** Resolves field key `k.s.x` with `readBy` the header's `add` plus [more] conditions. */
    private fun readBy(vararg more: String): ResolvedEntry? {
        val where = (listOf("""{"readBy": "k.h.add"}""") + more).joinToString(", ")
        return EngineFixtures.run(
            readIndex,
            EngineFixtures.catalog("k.s" to "class", "k.h" to "class", "k.h.add" to "method", "k.s.x" to "field"),
            EngineFixtures.recipes(
                """{"key": "k.s", "kind": "class", "where": [{"name": "r.s"}]}""",
                """{"key": "k.h", "kind": "class", "where": [{"name": "r.h"}]}""",
                """{"key": "k.h.add", "kind": "method", "owner": "k.h", "where": [{"name": "add"}]}""",
                """{"key": "k.s.x", "kind": "field", "owner": "k.s", "where": [$where]}""",
            ),
        ).entries["k.s.x"]
    }

    @Test
    fun readByDirectFieldRead() {
        // a and e are both Strings, but only a is read by the header code
        assertEquals(found("field", "a"), readBy("""{"type": "java.lang.String"}"""))
        // a, b and c are read (directly or through a plain getter); d and e are not
        assertEquals(ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 3 fields"), readBy())
    }

    @Test
    fun readByThroughGetterOnClass() {
        assertEquals(found("field", "b"), readBy("""{"type": "java.lang.Integer"}"""))
    }

    @Test
    fun readByThroughGetterOnInterface() {
        assertEquals(found("field", "c"), readBy("""{"type": "java.lang.Long"}"""))
    }

    @Test
    fun readByIgnoresNonPureGetter() {
        assertEquals(ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 0 fields"), readBy("""{"type": "java.lang.Double"}"""))
    }

    @Test
    fun readByIsForFieldsOnly() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.recipes("""{"key": "k.t.x", "kind": "method", "owner": "k.t", "where": [{"readBy": "k.h.add"}]}""")
        }
        assertTrue(e.message, e.message!!.contains("a method recipe can't use \"readBy\""))
    }

    // ---- usedAsMethodAnnotationValue ----

    /**
     * Two annotation classes that look the same (`n.get`, `n.post`), told apart only by use: `n.get` is on a method
     * with "v1/albums", `n.post` on one with "v3/me/prefs/phrases". `n.post` is also on the class `n.api` itself
     * with "v1/albums", which must not count (only method annotations do).
     */
    private fun annotationClass(name: String) = """
        .class public interface abstract annotation Ln/$name;
        .super Ljava/lang/Object;
        .implements Ljava/lang/annotation/Annotation;

        .method public abstract value()Ljava/lang/String;
        .end method
    """.trimIndent()

    private val annotatedApi = """
        .class public interface abstract Ln/api;
        .super Ljava/lang/Object;

        .annotation runtime Ln/post;
            value = "v1/albums"
        .end annotation

        .method public abstract albums()Ljava/lang/Object;
            .annotation runtime Ln/get;
                value = "v1/albums"
            .end annotation
        .end method

        .method public abstract phrases()Ljava/lang/Object;
            .annotation runtime Ln/post;
                value = "v3/me/prefs/phrases"
            .end annotation
        .end method
    """.trimIndent()

    @Test
    fun usedAsMethodAnnotationValueMatchesOnlyThatType() {
        val index = EngineFixtures.index(annotationClass("get"), annotationClass("post"), annotatedApi)
        fun recipe(key: String, path: String) =
            """{"key": "$key", "kind": "class", "where": [{"implements": "java.lang.annotation.Annotation"}, {"usedAsMethodAnnotationValue": "$path"}]}"""
        val result = EngineFixtures.run(
            index,
            EngineFixtures.catalog("k.get" to "class", "k.post" to "class", "k.none" to "class"),
            EngineFixtures.recipes(
                recipe("k.get", "v1/albums"),
                recipe("k.post", "v3/me/prefs/phrases"),
                recipe("k.none", "v9/nothing"),
            ),
        ).entries
        assertEquals(found("class", "n.get"), result["k.get"])
        assertEquals(found("class", "n.post"), result["k.post"])
        assertEquals(ResolvedEntry("class", "", "unresolved", "recipe", "Recipe matched 0 classes"), result["k.none"])

        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.recipes("""{"key": "k.t.x", "kind": "field", "owner": "k.t", "where": [{"usedAsMethodAnnotationValue": "v1/albums"}]}""")
        }
        assertTrue(e.message, e.message!!.contains("a field recipe can't use \"usedAsMethodAnnotationValue\""))
    }

    // ---- calledBy ----

    /**
     * Caller `v.c` with the one method `run`, which calls `v.callee.check(String, int, Object)` (returns Object),
     * `v.callee.other()` and `v.side.log(String)`. `v.callee` also has `notCalled`, with the same shape as `check`
     * but never called. `v.idle` has a method with that shape too, and nobody calls it.
     */
    private val caller = """
        .class public Lv/c;
        .super Ljava/lang/Object;

        .method public run(Lv/callee;)V
            .registers 5
            const-string v0, "x"
            const/4 v1, 0x0
            const/4 v2, 0x0
            invoke-virtual {p1, v0, v1, v2}, Lv/callee;->check(Ljava/lang/String;ILjava/lang/Object;)Ljava/lang/Object;
            invoke-virtual {p1}, Lv/callee;->other()V
            invoke-static {v0}, Lv/side;->log(Ljava/lang/String;)V
            return-void
        .end method
    """.trimIndent()

    private val callee = """
        .class public Lv/callee;
        .super Ljava/lang/Object;

        .method public check(Ljava/lang/String;ILjava/lang/Object;)Ljava/lang/Object;
            .registers 5
            return-object p3
        .end method

        .method public other()V
            .registers 1
            return-void
        .end method

        .method public notCalled(Ljava/lang/String;ILjava/lang/Object;)Ljava/lang/Object;
            .registers 5
            return-object p3
        .end method
    """.trimIndent()

    private val side = """
        .class public Lv/side;
        .super Ljava/lang/Object;

        .method public static log(Ljava/lang/String;)V
            .registers 1
            return-void
        .end method
    """.trimIndent()

    private val idle = """
        .class public Lv/idle;
        .super Ljava/lang/Object;

        .method public check(Ljava/lang/String;ILjava/lang/Object;)Ljava/lang/Object;
            .registers 5
            return-object p3
        .end method
    """.trimIndent()

    private val callIndex = EngineFixtures.index(caller, callee, side, idle)

    /**
     * Runs the caller recipes (`k.c` = `v.c`, `k.c.run` found by [runName]) and the class recipe `k.callee`
     * (`v.callee`) plus [recipes] for the extra catalog [keys]; returns the entries by key.
     */
    private fun called(keys: List<Pair<String, String>>, vararg recipes: String, runName: String = "run"): Map<String, ResolvedEntry> {
        val catalog = EngineFixtures.catalog("k.c" to "class", "k.c.run" to "method", "k.callee" to "class", *keys.toTypedArray())
        return EngineFixtures.run(
            callIndex,
            catalog,
            EngineFixtures.recipes(
                """{"key": "k.c", "kind": "class", "where": [{"name": "v.c"}]}""",
                """{"key": "k.c.run", "kind": "method", "owner": "k.c", "where": [{"name": "$runName"}]}""",
                """{"key": "k.callee", "kind": "class", "where": [{"name": "v.callee"}]}""",
                *recipes,
            ),
        ).entries
    }

    @Test
    fun calledByClassForm() {
        val result = called(
            listOf("k.any" to "class", "k.side" to "class", "k.idle" to "class"),
            // run calls methods of v.callee and v.side
            """{"key": "k.any", "kind": "class", "where": [{"calledBy": "k.c.run"}]}""",
            """{"key": "k.side", "kind": "class", "where": [{"calledBy": "k.c.run"}, {"name": "v.side"}]}""",
            // v.idle has the same shape as check, but run never calls it
            """{"key": "k.idle", "kind": "class", "where": [{"calledBy": "k.c.run"}, {"name": "v.idle"}]}""",
        )
        assertEquals(ResolvedEntry("class", "", "unresolved", "recipe", "Recipe matched 2 classes"), result["k.any"])
        assertEquals(found("class", "v.side"), result["k.side"])
        assertEquals(ResolvedEntry("class", "", "unresolved", "recipe", "Recipe matched 0 classes"), result["k.idle"])
    }

    @Test
    fun calledByMethodForm() {
        val result = called(
            listOf("k.callee.called" to "method", "k.callee.other" to "method", "k.callee.notCalled" to "method"),
            // check and other are called; notCalled is not
            """{"key": "k.callee.called", "kind": "method", "owner": "k.callee", "where": [{"calledBy": {"method": "k.c.run"}}]}""",
            """{"key": "k.callee.other", "kind": "method", "owner": "k.callee", "where": [{"calledBy": "k.c.run"}, {"paramCount": 0}]}""",
            """{"key": "k.callee.notCalled", "kind": "method", "owner": "k.callee", "where": [{"calledBy": "k.c.run"}, {"name": "notCalled"}]}""",
        )
        assertEquals(ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 2 methods"), result["k.callee.called"])
        assertEquals(found("method", "other"), result["k.callee.other"])
        assertEquals(ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 0 methods"), result["k.callee.notCalled"])
    }

    @Test
    fun calledByShapeFilterDropsOtherCallee() {
        val result = called(
            listOf(
                "k.byCount" to "method", "k.byReturn" to "method", "k.byVoid" to "method",
                "k.classByShape" to "class", "k.noneByShape" to "method",
            ),
            """{"key": "k.byCount", "kind": "method", "owner": "k.callee", "where": [{"calledBy": {"method": "k.c.run", "paramCount": 3}}]}""",
            """{"key": "k.byReturn", "kind": "method", "owner": "k.callee", "where": [{"calledBy": {"method": "k.c.run", "returns": "java.lang.Object"}}]}""",
            """{"key": "k.byVoid", "kind": "method", "owner": "k.callee", "where": [{"calledBy": {"method": "k.c.run", "returns": "void"}}]}""",
            // class form: of the two called classes only v.callee has a called method with 3 inputs returning Object
            """{"key": "k.classByShape", "kind": "class", "where": [{"calledBy": {"method": "k.c.run", "paramCount": 3, "returns": "java.lang.Object"}}]}""",
            // no called method has 2 inputs
            """{"key": "k.noneByShape", "kind": "method", "owner": "k.callee", "where": [{"calledBy": {"method": "k.c.run", "paramCount": 2}}]}""",
        )
        assertEquals(found("method", "check"), result["k.byCount"])
        assertEquals(found("method", "check"), result["k.byReturn"])
        assertEquals(found("method", "other"), result["k.byVoid"])
        assertEquals(found("class", "v.callee"), result["k.classByShape"])
        assertEquals(ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 0 methods"), result["k.noneByShape"])
    }

    @Test
    fun calledByMissingCallerFails() {
        // the caller key finds nothing, so the recipe that needs it waits instead of matching
        val result = called(
            listOf("k.check" to "class"),
            """{"key": "k.check", "kind": "class", "where": [{"calledBy": "k.c.run"}]}""",
            runName = "nothing",
        )
        assertEquals(ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 0 methods"), result["k.c.run"])
        assertEquals(
            ResolvedEntry("class", "", "unresolved", "recipe", "Recipe needs k.c.run, which was not found"),
            result["k.check"],
        )
    }

    @Test
    fun calledByBadShapeIsAnError() {
        fun error(condition: String, kind: String = "method"): String {
            val owner = if (kind == "class") "" else """"owner": "k.t", """
            val e = assertThrows(IllegalArgumentException::class.java) {
                EngineFixtures.recipes("""{"key": "k.t.x", "kind": "$kind", $owner"where": [$condition]}""")
            }
            assertTrue(e.message, e.message!!.contains("test.json"))
            assertTrue(e.message, e.message!!.contains("k.t.x"))
            return e.message!!
        }
        assertTrue(error("""{"calledBy": {"method": "k.c.run", "inputs": 3}}""").contains("unknown field \"inputs\""))
        assertTrue(error("""{"calledBy": {"paramCount": 3}}""", kind = "class").contains("needs a \"method\""))
        assertTrue(error("""{"calledBy": 5}""").contains("needs a method key"))
        assertTrue(error("""{"calledBy": ""}""").contains("needs text"))
        assertTrue(error("""{"calledBy": {"method": 5}}""").contains("needs text"))
        assertTrue(error("""{"calledBy": {"method": "k.c.run", "paramCount": "3"}}""").contains("whole number"))
        assertTrue(error("""{"calledBy": {"method": "k.c.run", "returns": 5}}""").contains("needs a type name"))
        assertTrue(error("""{"calledBy": "k.c.run"}""", kind = "field").contains("a field recipe can't use \"calledBy\""))
    }
}
