package com.grindrplus.utils

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K

/**
 * Turns a Retrofit web-address annotation's class name into its HTTP verb, reading the four annotation
 * names (GET, POST, PUT, DELETE) from the installed name table. On 26.0.1 those names are the real
 * `retrofit2.http.*` classes; on newer Grindr they are obfuscated and told apart by the paths they carry.
 *
 * Returns null for anything that is not one of the four (and when the table has no name for a verb), so a
 * lookup from inside a service proxy never throws. Plain Kotlin (no Xposed), so it is unit-testable.
 */
object RetrofitNames {
    fun verbOf(annotationClassName: String): String? {
        if (matches(K.LIB_RETROFIT_GET, annotationClassName)) return "GET"
        if (matches(K.LIB_RETROFIT_POST, annotationClassName)) return "POST"
        if (matches(K.LIB_RETROFIT_PUT, annotationClassName)) return "PUT"
        if (matches(K.LIB_RETROFIT_DELETE, annotationClassName)) return "DELETE"
        return null
    }

    private fun matches(key: String, name: String): Boolean =
        GrindrNames.has(key) && GrindrNames.name(key) == name
}
