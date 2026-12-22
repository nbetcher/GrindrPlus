package com.grindrplus.hooks.okhttp

/** Makes an answer of Grindr's server fit for the log, which users share. Plain Kotlin, so it is unit-tested. */
internal object DumpText {
    /**
     * A JSON name that sounds private, and its text, number or simple list. Works on the raw text, so a broken or cut
     * answer is covered too. The value parts never step back (`++`, `*+`), so a long value can't overflow the stack.
     */
    private val privateValue = Regex(
        "(\"[^\"]*(?:token|session|password|secret|email|phone)[^\"]*\"\\s*:\\s*)" +
            "(?:\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"?|-?\\d[\\d.eE+-]*+|\\[[^\\[\\]\\{\\}]*+\\]?)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun withoutSecrets(text: String): String = privateValue.replace(text) { "${it.groupValues[1]}\"***\"" }
}
