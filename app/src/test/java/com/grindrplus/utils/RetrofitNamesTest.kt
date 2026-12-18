package com.grindrplus.utils

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.grindr.NameEntry
import com.grindrplus.core.grindr.NameTable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetrofitNamesTest {
    @After
    fun tearDown() {
        GrindrNames.resetForTest()
    }

    private fun install(get: String, post: String, put: String, delete: String) {
        fun entry(value: String) = NameEntry(kind = "class", value = value, status = "resolved", via = "recipe")
        GrindrNames.install(
            NameTable(
                versionName = "test",
                versionCode = 0,
                certSha1 = "",
                revision = 1,
                entries = mapOf(
                    K.LIB_RETROFIT_GET to entry(get),
                    K.LIB_RETROFIT_POST to entry(post),
                    K.LIB_RETROFIT_PUT to entry(put),
                    K.LIB_RETROFIT_DELETE to entry(delete),
                ),
                features = emptyMap(),
            )
        )
    }

    @Test
    fun verbsComeFromTable() {
        // Newer Grindr: the annotation classes are obfuscated; the table knows which is which.
        install(get = "o5e", post = "qhm", put = "shm", delete = "p79")
        assertEquals("GET", RetrofitNames.verbOf("o5e"))
        assertEquals("POST", RetrofitNames.verbOf("qhm"))
        assertEquals("PUT", RetrofitNames.verbOf("shm"))
        assertEquals("DELETE", RetrofitNames.verbOf("p79"))
        // The old literal names are not what this version uses, so they are not a verb here.
        assertNull(RetrofitNames.verbOf("retrofit2.http.POST"))
        assertNull(RetrofitNames.verbOf("some.other.Annotation"))

        // 26.0.1: the table holds the real retrofit2.http.* names.
        install(
            get = "retrofit2.http.GET",
            post = "retrofit2.http.POST",
            put = "retrofit2.http.PUT",
            delete = "retrofit2.http.DELETE",
        )
        assertEquals("GET", RetrofitNames.verbOf("retrofit2.http.GET"))
        assertEquals("POST", RetrofitNames.verbOf("retrofit2.http.POST"))
        assertEquals("PUT", RetrofitNames.verbOf("retrofit2.http.PUT"))
        assertEquals("DELETE", RetrofitNames.verbOf("retrofit2.http.DELETE"))
        assertNull(RetrofitNames.verbOf("o5e"))
    }

    @Test
    fun noTableMeansNullNotAThrow() {
        // No name installed (or a verb unresolved): a lookup from inside a service proxy must not throw.
        GrindrNames.resetForTest()
        assertNull(RetrofitNames.verbOf("retrofit2.http.GET"))
        assertNull(RetrofitNames.verbOf("o5e"))
    }
}
