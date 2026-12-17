package com.grindrplus.tools.scanner.dex

/**
 * A class as read from DEX. Names are dotted with `$` for inner classes (`q30.f$a`);
 * types are Java style (`java.lang.String`, `int`, `byte[]`).
 */
data class ClassInfo(
    val name: String,
    val superName: String?,
    val interfaces: List<String>,
    val fields: List<FieldInfo>,
    val methods: List<MethodInfo>,
    /** Every const-string in every method of the class. */
    val strings: Set<String>,
    val annotations: List<AnnotationInfo>,
)

data class FieldInfo(val name: String, val type: String)

data class MethodInfo(
    val name: String,
    val params: List<String>,
    val returns: String,
    /** Every const-string in the method body. */
    val strings: Set<String>,
    val annotations: List<AnnotationInfo>,
    /** Every call target, as `owner#name(param1,param2)returns`, e.g. `a.b#<init>(int,java.lang.String)void`. */
    val invokes: Set<String>,
    /** Constructors only: parameter index (0-based, `this` not counted) → name of the field of this class it is stored into. */
    val paramStores: Map<Int, String>,
    /** `toString()` only: (`"label="`, field of this class appended right after that label), in the order found. */
    internal val toStringPairs: List<Pair<String, String>> = emptyList(),
)

/** A call target in the form [MethodInfo.invokes] uses: `owner#name(param1,param2)returns`, Java-style names. */
fun callKey(owner: String, name: String, params: List<String>, returns: String): String =
    owner + "#" + name + params.joinToString(",", "(", ")") + returns

/**
 * An annotation. [value] is its `value` element: a string as is, a type as its Java name,
 * an enum as its constant name, an array as its items joined with `,`; null when absent or not one of those.
 */
data class AnnotationInfo(val type: String, val value: String?)

/**
 * Labels from the class's `toString()`: `"viewableUntil="` → the field appended right after that text.
 * A label that pairs with two different fields is unsure and left out.
 */
fun ClassInfo.toStringLabels(): Map<String, String> {
    val method = methods.firstOrNull { it.name == "toString" && it.params.isEmpty() && it.returns == "java.lang.String" }
        ?: return emptyMap()
    val fields = LinkedHashMap<String, MutableSet<String>>()
    for ((label, field) in method.toStringPairs) fields.getOrPut(label) { LinkedHashSet() } += field
    val out = LinkedHashMap<String, String>()
    for ((label, names) in fields) if (names.size == 1) out[label] = names.single()
    return out
}
