package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.io.Pin
import com.grindrplus.tools.scanner.io.ResolvedEntry
import com.grindrplus.tools.scanner.recipe.EngineResult
import com.grindrplus.tools.scanner.recipe.Recipe
import com.grindrplus.tools.scanner.recipe.RecipeEngine
import com.grindrplus.tools.scanner.recipe.Recipes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Small helpers shared by the recipe engine, fingerprint and scan tests. */
internal object EngineFixtures {
    /** Class `p.x`: one method holding the text "shared/path". */
    val SHARED_X = """
        .class public Lp/x;
        .super Ljava/lang/Object;

        .method public a()Ljava/lang/String;
            .registers 2
            const-string v0, "shared/path"
            return-object v0
        .end method
    """.trimIndent()

    /** Class `p.y`: the same text as `p.x`, so a recipe on that text matches both. */
    val SHARED_Y = """
        .class public Lp/y;
        .super Ljava/lang/Object;

        .method public a()Ljava/lang/String;
            .registers 2
            const-string v0, "shared/path"
            return-object v0
        .end method
    """.trimIndent()

    /** `albums.service` = the class holding "v1/albums/red-dot" (`a.b` in [TestDex.CLASS_B]). */
    const val ALBUM_SERVICE = """{"key": "albums.service", "kind": "class", "where": [{"string": "v1/albums/red-dot"}]}"""

    fun index(vararg classes: String): DexIndex = DexIndex(listOf(TestDex.assemble(*classes)))

    fun catalog(vararg keys: Pair<String, String>): List<CatalogKey> =
        keys.map { (key, kind) -> CatalogKey(key, kind, listOf("Test feature"), "") }

    fun recipes(vararg recipes: String): List<Recipe> =
        Recipes.parse("{\"schema\": 1, \"recipes\": [" + recipes.joinToString(",") + "]}", "test.json")

    fun pin(key: String, value: String) = Pin(key, value, "test", "test")

    fun run(
        index: DexIndex,
        catalog: List<CatalogKey>,
        recipes: List<Recipe>,
        pins: List<Pin> = emptyList(),
        previous: Fingerprints? = null,
    ): EngineResult = RecipeEngine(index, recipes, pins, previous).run(catalog)
}

class RecipeEngineTest {
    private val albumIndex = EngineFixtures.index(TestDex.CLASS_B, TestDex.CLASS_D)

    @Test
    fun uniqueMatchResolves() {
        val result = EngineFixtures.run(
            albumIndex,
            EngineFixtures.catalog("albums.service" to "class"),
            EngineFixtures.recipes(EngineFixtures.ALBUM_SERVICE),
        )
        assertEquals(ResolvedEntry("class", "a.b", "resolved", "recipe"), result.entries["albums.service"])
        assertTrue(result.events.isEmpty())
        assertTrue(result.fingerprints.byKey.containsKey("albums.service"))
    }

    @Test
    fun sharedMethodNameIsReported() {
        val twoNamedB = """
            .class public Lp/two;
            .super Ljava/lang/Object;

            .method public b(I)V
                .registers 2
                return-void
            .end method

            .method public b(J)V
                .registers 3
                return-void
            .end method

            .method public c(Z)V
                .registers 2
                return-void
            .end method
        """.trimIndent()
        val result = EngineFixtures.run(
            EngineFixtures.index(twoNamedB),
            EngineFixtures.catalog("k.two" to "class", "k.two.b" to "method", "k.two.c" to "method"),
            EngineFixtures.recipes(
                """{"key": "k.two", "kind": "class", "where": [{"name": "p.two"}]}""",
                """{"key": "k.two.b", "kind": "method", "owner": "k.two", "where": [{"params": ["int"]}]}""",
                """{"key": "k.two.c", "kind": "method", "owner": "k.two", "where": [{"params": ["boolean"]}]}""",
            ),
        )
        assertEquals(ResolvedEntry("method", "b", "resolved", "recipe"), result.entries["k.two.b"])
        assertEquals(listOf("k.two.b: p.two has 2 methods named b; a hook by name attaches to all of them"), result.events)
    }

    @Test
    fun twoMatchesAreUnresolved() {
        val result = EngineFixtures.run(
            EngineFixtures.index(EngineFixtures.SHARED_X, EngineFixtures.SHARED_Y),
            EngineFixtures.catalog("k.shared" to "class"),
            EngineFixtures.recipes("""{"key": "k.shared", "kind": "class", "where": [{"string": "shared/path"}]}"""),
        )
        assertEquals(
            ResolvedEntry("class", "", "unresolved", "recipe", "Recipe matched 2 classes"),
            result.entries["k.shared"],
        )
    }

    @Test
    fun methodMustBelongToOwnerClass() {
        val result = EngineFixtures.run(
            EngineFixtures.index(TestDex.CLASS_B, EngineFixtures.SHARED_X),
            EngineFixtures.catalog(
                "k.album" to "class",
                "k.album.path" to "method",
                "k.other" to "class",
                "k.other.path" to "method",
                "k.other.pinned" to "method",
            ),
            EngineFixtures.recipes(
                """{"key": "k.album", "kind": "class", "where": [{"string": "v1/albums/red-dot"}]}""",
                """{"key": "k.album.path", "kind": "method", "owner": "k.album", "where": [{"name": "path"}]}""",
                """{"key": "k.other", "kind": "class", "where": [{"string": "shared/path"}]}""",
                """{"key": "k.other.path", "kind": "method", "owner": "k.other", "where": [{"name": "path"}]}""",
            ),
            listOf(EngineFixtures.pin("k.other.pinned", "path")),
        )
        // a.b has path(); p.x does not, so the same recipe finds nothing there
        assertEquals(ResolvedEntry("method", "path", "resolved", "recipe"), result.entries["k.album.path"])
        assertEquals(
            ResolvedEntry("method", "", "unresolved", "recipe", "Recipe matched 0 methods"),
            result.entries["k.other.path"],
        )
        // a pin is checked against the class of the key it is named under
        assertEquals(
            ResolvedEntry("method", "", "unresolved", "manual", "A person set this name, but it failed a check: p.x has no method named path"),
            result.entries["k.other.pinned"],
        )
    }

    @Test
    fun pinWinsOverRecipeAndConflictIsReported() {
        val result = EngineFixtures.run(
            albumIndex,
            EngineFixtures.catalog("albums.service" to "class"),
            EngineFixtures.recipes(EngineFixtures.ALBUM_SERVICE),
            listOf(EngineFixtures.pin("albums.service", "a.d")),
        )
        assertEquals(ResolvedEntry("class", "a.d", "resolved", "manual"), result.entries["albums.service"])
        assertEquals(listOf("Conflict on albums.service: the recipe says a.b, the pin says a.d"), result.events)
    }

    @Test
    fun failingPinIsNotApplied() {
        val result = EngineFixtures.run(
            albumIndex,
            EngineFixtures.catalog("albums.service" to "class"),
            EngineFixtures.recipes(EngineFixtures.ALBUM_SERVICE),
            listOf(EngineFixtures.pin("albums.service", "a.zzz")),
        )
        assertEquals(
            ResolvedEntry("class", "", "unresolved", "manual", "A person set this name, but it failed a check: there is no class named a.zzz"),
            result.entries["albums.service"],
        )
        // the recipe's answer is not used in its place either
        assertFalse(result.fingerprints.byKey.containsKey("albums.service"))
    }

    @Test
    fun argIndexFromStoredToField() {
        val result = EngineFixtures.run(
            EngineFixtures.index(TestDex.CLASS_B),
            EngineFixtures.catalog(
                "x.album" to "class",
                "x.album.viewableUntil" to "field",
                "ctor.album.viewableUntil" to "arg",
            ),
            EngineFixtures.recipes(
                """{"key": "x.album", "kind": "class", "where": [{"string": "v1/albums/red-dot"}]}""",
                """{"key": "x.album.viewableUntil", "kind": "field", "owner": "x.album", "where": [{"toStringLabel": "viewableUntil="}]}""",
                """{"key": "ctor.album.viewableUntil", "kind": "arg", "owner": "x.album", "method": "<init>", "where": [{"storedToField": "x.album.viewableUntil"}]}""",
            ),
        )
        assertEquals(ResolvedEntry("field", "c", "resolved", "recipe"), result.entries["x.album.viewableUntil"])
        assertEquals(ResolvedEntry("arg", "2", "resolved", "recipe"), result.entries["ctor.album.viewableUntil"])
    }

    @Test
    fun dependencyCycleIsAnError() {
        val recipes = EngineFixtures.recipes(
            """{"key": "k.a", "kind": "class", "where": [{"extends": {"key": "k.b"}}]}""",
            """{"key": "k.b", "kind": "class", "where": [{"extends": {"key": "k.a"}}]}""",
        )
        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.run(albumIndex, EngineFixtures.catalog("k.a" to "class", "k.b" to "class"), recipes)
        }
        assertTrue(e.message, e.message!!.contains("k.a -> k.b -> k.a"))
    }

    @Test
    fun pinOnlyKeyNeedsAPerson() {
        val catalog = listOf(CatalogKey("ads.event", "readable", listOf("Test feature"), "pin-only: part of a class name"))
        val withoutPin = EngineFixtures.run(albumIndex, catalog, emptyList())
        assertEquals(
            ResolvedEntry("readable", "", "unresolved", "manual", "A person must set this name"),
            withoutPin.entries["ads.event"],
        )
        val withPin = EngineFixtures.run(albumIndex, catalog, emptyList(), listOf(EngineFixtures.pin("ads.event", "a.b")))
        assertEquals(ResolvedEntry("readable", "a.b", "resolved", "manual"), withPin.entries["ads.event"])
        assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.run(
                albumIndex,
                catalog,
                EngineFixtures.recipes("""{"key": "ads.event", "kind": "class", "where": [{"name": "a.b"}]}"""),
            )
        }
    }

    @Test
    fun anchorResolvesButStaysOutOfTheTable() {
        val result = EngineFixtures.run(
            EngineFixtures.index(TestDex.CLASS_B),
            EngineFixtures.catalog("x.album.viewableUntil" to "field"),
            EngineFixtures.recipes(
                """{"key": "anchor.album", "kind": "class", "where": [{"string": "v1/albums/red-dot"}]}""",
                """{"key": "x.album.viewableUntil", "kind": "field", "owner": "anchor.album", "where": [{"toStringLabel": "viewableUntil="}]}""",
            ),
        )
        assertEquals(setOf("x.album.viewableUntil"), result.entries.keys)
        assertEquals("c", result.entries.getValue("x.album.viewableUntil").value)
        assertEquals(ResolvedEntry("class", "a.b", "resolved", "recipe"), result.anchors["anchor.album"])
        assertTrue(result.fingerprints.byKey.containsKey("anchor.album"))
    }

    @Test
    fun recipeForKeyOutsideCatalogIsAnError() {
        val recipes = EngineFixtures.recipes("""{"key": "albums.other", "kind": "class", "where": [{"string": "v1/albums/red-dot"}]}""")
        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.run(albumIndex, EngineFixtures.catalog("albums.service" to "class"), recipes)
        }
        assertTrue(e.message, e.message!!.contains("albums.other"))
    }

    @Test
    fun unlinkedPinIsOnlyPartlyChecked() {
        // "k.loose" is no key, so nothing links these pins to a class
        val catalog = EngineFixtures.catalog("k.loose.path" to "method", "k.loose.gone" to "method")
        val result = EngineFixtures.run(
            albumIndex,
            catalog,
            emptyList(),
            listOf(EngineFixtures.pin("k.loose.path", "path"), EngineFixtures.pin("k.loose.gone", "nope")),
        )
        assertEquals(ResolvedEntry("method", "path", "resolved", "manual"), result.entries["k.loose.path"])
        assertEquals(setOf("k.loose.path"), result.partlyChecked)
        assertTrue(result.events.toString(), result.events.any { it.startsWith("The name a person set for k.loose.path was only partly checked") })
        assertEquals(
            ResolvedEntry("method", "", "unresolved", "manual", "A person set this name, but it failed a check: no class has a method named nope"),
            result.entries["k.loose.gone"],
        )
    }

    @Test
    fun inheritedPinsLinkToTheDeclaringClass() {
        // q.sub declares nothing: send() is inherited from q.base, but q.base's constructor is not q.sub's
        val base = """
            .class public Lq/base;
            .super Ljava/lang/Object;

            .method public constructor <init>(ILjava/lang/Long;)V
                .registers 3
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                return-void
            .end method

            .method public send(Ljava/lang/String;Ljava/lang/Long;)V
                .registers 3
                return-void
            .end method
        """.trimIndent()
        val sub = ".class public Lq/sub;\n.super Lq/base;\n"
        val result = EngineFixtures.run(
            EngineFixtures.index(base, sub),
            EngineFixtures.catalog(
                "k.base" to "class",
                "k.base.make" to "method",
                "k.d" to "class",
                "k.d.make" to "method",
                "k.d.make.until" to "arg",
                "k.d.send" to "method",
                "k.d.send.until" to "arg",
                "k.d.viaBase" to "arg",
            ),
            EngineFixtures.recipes(
                """{"key": "k.base.make", "kind": "method", "owner": "k.base", "where": [{"name": "<init>"}]}""",
                """{"key": "k.d.make.until", "kind": "arg", "owner": "k.d", "method": "k.d.make", "where": [{"type": "java.lang.Long"}]}""",
                """{"key": "k.d.send.until", "kind": "arg", "owner": "k.d", "method": "k.d.send", "where": [{"type": "java.lang.Long"}]}""",
                """{"key": "k.d.viaBase", "kind": "arg", "owner": "k.d", "method": "k.base.make", "where": [{"type": "java.lang.Long"}]}""",
            ),
            listOf(
                EngineFixtures.pin("k.base", "q.base"),
                EngineFixtures.pin("k.d", "q.sub"),
                EngineFixtures.pin("k.d.make", "<init>"),
                EngineFixtures.pin("k.d.send", "send"),
            ),
        )
        // an ordinary inherited method links to the class that declares it
        assertEquals(ResolvedEntry("method", "send", "resolved", "manual"), result.entries["k.d.send"])
        assertEquals(ResolvedEntry("arg", "1", "resolved", "recipe"), result.entries["k.d.send.until"])
        // constructors are not inherited: the pin fails, and its input stays unresolved
        assertEquals(
            ResolvedEntry("method", "", "unresolved", "manual", "A person set this name, but it failed a check: q.sub has no method named <init>"),
            result.entries["k.d.make"],
        )
        assertEquals(
            ResolvedEntry("arg", "", "unresolved", "recipe", "Recipe needs k.d.make, which was not found"),
            result.entries["k.d.make.until"],
        )
        // the parent's constructor, found by its own recipe, is not a constructor of the child either
        assertEquals(ResolvedEntry("method", "<init>", "resolved", "recipe"), result.entries["k.base.make"])
        val viaBase = result.entries.getValue("k.d.viaBase")
        assertEquals("unresolved", viaBase.status)
        assertTrue(viaBase.note, viaBase.note.contains("is a constructor of q.base, not of q.sub"))
        assertTrue(result.partlyChecked.isEmpty())
    }

    @Test
    fun unknownConditionNamesFileAndKey() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.recipes("""{"key": "albums.service", "kind": "class", "where": [{"strng": "v1"}]}""")
        }
        assertTrue(e.message, e.message!!.contains("test.json"))
        assertTrue(e.message, e.message!!.contains("albums.service"))
        assertTrue(e.message, e.message!!.contains("strng"))
    }

    /** A hand-set text name, as the catalog allows it: kind `text`, hint starting with "pin-only: ". */
    private val textCatalog = listOf(CatalogKey("db.userFile", "text", listOf("Test feature"), "pin-only: a file name", optional = true))

    @Test
    fun textPinMustBeInCode() {
        // only part of a text the code holds ("v1/albums/red-dot") is not enough: it must be exactly that text
        val result = EngineFixtures.run(albumIndex, textCatalog, emptyList(), listOf(EngineFixtures.pin("db.userFile", "v1/albums")))
        assertEquals(
            ResolvedEntry("text", "", "unresolved", "manual", "A person set this name, but it failed a check: the app's code holds no text \"v1/albums\""),
            result.entries["db.userFile"],
        )
        // with no pin a text name is simply not set
        assertEquals(
            ResolvedEntry("text", "", "unresolved", "manual", "A person must set this name"),
            EngineFixtures.run(albumIndex, textCatalog, emptyList()).entries["db.userFile"],
        )
        // and it can never have a recipe
        val e = assertThrows(IllegalArgumentException::class.java) {
            EngineFixtures.recipes("""{"key": "db.userFile", "kind": "text", "where": [{"string": "v1/albums/red-dot"}]}""")
        }
        assertTrue(e.message, e.message!!.contains("unknown kind \"text\""))
    }

    @Test
    fun textPinFoundResolves() {
        val result = EngineFixtures.run(albumIndex, textCatalog, emptyList(), listOf(EngineFixtures.pin("db.userFile", "v1/albums/red-dot")))
        assertEquals(ResolvedEntry("text", "v1/albums/red-dot", "resolved", "manual"), result.entries["db.userFile"])
        assertTrue(result.events.isEmpty())
        // a text has no place in the code to compare later versions with
        assertFalse(result.fingerprints.byKey.containsKey("db.userFile"))
    }
}
