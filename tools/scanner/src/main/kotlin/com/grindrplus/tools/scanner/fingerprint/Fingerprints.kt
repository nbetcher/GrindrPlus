package com.grindrplus.tools.scanner.fingerprint

import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.scanner.dex.ClassInfo
import com.grindrplus.tools.scanner.dex.FieldInfo
import com.grindrplus.tools.scanner.dex.MethodInfo
import com.grindrplus.tools.scanner.dex.toStringLabels
import com.grindrplus.tools.scanner.io.readJson
import com.grindrplus.tools.scanner.io.requireSchemaOne
import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Path
import java.security.MessageDigest
import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet

/**
 * What a found class, method, field or method input looked like, so a later Grindr version can find it again when
 * its recipe fails. A shape is a name or signature with obfuscated names replaced by `*` ([Shapes]). Texts from
 * the code are kept only as short hashes ([FingerprintMaker.hashText]): the file holds no Grindr strings.
 *
 * - class: [strings] its code texts; [shape] its name; [superShape] superclass and interfaces;
 *   [fieldTypes] its field types (sorted); [calleeShapes] everything its methods call.
 * - method: [strings] its code texts and annotations; [shape] `name(params)returns`; [calleeShapes] what it calls.
 * - field: [strings] the `toString()` labels printed before it; [shape] its name; [fieldTypes] its type;
 *   [calleeShapes] the constructor inputs stored into it (`<init>@2`).
 * - arg: [strings] the `toString()` labels of the field it is stored into; [shape] its type;
 *   [superShape] its method's `name(params)returns`; [calleeShapes] `stored:<field>` when a constructor stores it.
 */
data class Fingerprint(
    val strings: SortedSet<String>,
    val shape: String,
    val superShape: String,
    val fieldTypes: List<String>,
    val calleeShapes: SortedSet<String>,
)

/** All fingerprints of one scan: `fingerprints.json` = `{ "fingerprints": { key: {...} }, "schema": 1 }`. */
class Fingerprints(val byKey: SortedMap<String, Fingerprint>) {

    fun toJson(): String {
        val all = TreeMap<String, Any?>()
        for ((key, f) in byKey) {
            all[key] = mapOf(
                "calleeShapes" to f.calleeShapes.toList(),
                "fieldTypes" to f.fieldTypes,
                "shape" to f.shape,
                "strings" to f.strings.toList(),
                "superShape" to f.superShape,
            )
        }
        return CanonicalJson.write(mapOf("fingerprints" to all, "schema" to 1))
    }

    companion object {
        /** Reads a `fingerprints.json`. Bad content throws [IllegalArgumentException] with a plain message. */
        fun read(path: Path): Fingerprints {
            val root = readJson(path)
            requireSchemaOne(root, path)
            val file = path.fileName.toString()
            val all = root.opt("fingerprints") as? JSONObject
                ?: throw IllegalArgumentException("$file has no \"fingerprints\" object")
            val out = TreeMap<String, Fingerprint>()
            for (key in all.keySet().sorted()) {
                val o = all.opt(key) as? JSONObject ?: throw IllegalArgumentException("$file: $key is not an object")
                val at = "$file: $key"
                out[key] = Fingerprint(
                    strings = texts(o, "strings", at).toSortedSet(),
                    shape = text(o, "shape", at),
                    superShape = text(o, "superShape", at),
                    fieldTypes = texts(o, "fieldTypes", at),
                    calleeShapes = texts(o, "calleeShapes", at).toSortedSet(),
                )
            }
            return Fingerprints(out)
        }

        private fun text(o: JSONObject, field: String, at: String): String =
            o.opt(field) as? String ?: throw IllegalArgumentException("$at has no \"$field\" text")

        private fun texts(o: JSONObject, field: String, at: String): List<String> {
            val list = o.opt(field) as? JSONArray ?: throw IllegalArgumentException("$at has no \"$field\" list")
            return (0 until list.length()).map {
                list.opt(it) as? String ?: throw IllegalArgumentException("$at: \"$field\" holds something that is not text")
            }
        }
    }
}

/** Names and signatures with obfuscated parts replaced by `*`, so they can be compared across versions. */
object Shapes {
    private val PRIMITIVES = setOf("void", "boolean", "byte", "short", "char", "int", "long", "float", "double")

    /** Android and Java classes: never renamed by an app's build, so always kept as they are. */
    private val PLATFORM = listOf("java.", "javax.", "android.", "dalvik.", "org.json.", "org.w3c.", "org.xml.")

    /** A class name whose every dotted part is this short (or shorter) counts as obfuscated. */
    private const val SHORT_PART = 4

    /** A member name this short (or shorter) counts as obfuscated. */
    private const val SHORT_MEMBER = 2

    /**
     * `tk.a` → `*`; `com.grindrapp.android.ui.browse.v$g` → `com.grindrapp.android.ui.browse.*$*` (a readable
     * package keeps its name, short parts of the class name become `*`); `java.util.List`, `int` and other
     * platform types stay as they are; arrays keep their `[]`.
     */
    fun type(name: String): String {
        if (name.isEmpty()) return ""
        if (name.endsWith("[]")) return type(name.removeSuffix("[]")) + "[]"
        if (name in PRIMITIVES || PLATFORM.any { name.startsWith(it) }) return name
        val parts = name.split('.')
        if (parts.all { it.length <= SHORT_PART }) return "*"
        val simple = parts.last().split('$').joinToString("$") { if (it.length <= SHORT_PART) "*" else it }
        return if (parts.size == 1) simple else name.substringBeforeLast('.') + "." + simple
    }

    /** A method or field name: kept for platform classes, constructors and names longer than two characters. */
    fun member(name: String, owner: String): String =
        if (name.startsWith("<") || name.length > SHORT_MEMBER || PLATFORM.any { owner.startsWith(it) }) name else "*"

    /** `name(params)returns` with every part shaped. */
    fun signature(name: String, owner: String, params: List<String>, returns: String): String =
        member(name, owner) + params.joinToString(",", "(", ")") { type(it) } + type(returns)

    /** A call target as the model writes it (`owner#name(p1,p2)returns`), shaped. */
    fun callee(invoke: String): String {
        val hash = invoke.indexOf('#')
        val open = invoke.indexOf('(', hash + 1)
        val close = invoke.lastIndexOf(')')
        if (hash < 0 || open < 0 || close < open) return invoke
        val owner = invoke.substring(0, hash)
        val inside = invoke.substring(open + 1, close)
        val params = if (inside.isEmpty()) emptyList() else inside.split(',')
        return type(owner) + "#" + signature(invoke.substring(hash + 1, open), owner, params, invoke.substring(close + 1))
    }
}

/**
 * A similarity as an exact fraction (shared items / all items of both), so comparisons never depend on
 * rounding. Comparing two scores compares their values.
 */
class Score private constructor(val shared: Int, val total: Int) : Comparable<Score> {
    override fun compareTo(other: Score): Int =
        (shared.toLong() * other.total).compareTo(other.shared.toLong() * total)

    fun atLeast(percent: Int): Boolean = shared * 100L >= percent.toLong() * total

    /** True when this score is ahead of [other] by at least [percent] points. */
    fun leads(other: Score, percent: Int): Boolean =
        100L * (shared.toLong() * other.total - other.shared.toLong() * total) >= percent.toLong() * total * other.total

    /** Whole percent, rounded down. */
    fun percent(): Int = (shared * 100L / total).toInt()

    companion object {
        val ZERO = Score(0, 1)

        /** Jaccard similarity of two item sets; two empty sets score zero. */
        fun of(a: Set<String>, b: Set<String>): Score {
            val small = if (a.size <= b.size) a else b
            val large = if (small === a) b else a
            var shared = 0
            for (x in small) if (x in large) shared++
            val total = a.size + b.size - shared
            return if (total == 0) ZERO else Score(shared, total)
        }
    }
}

/** The fingerprint as one set of tagged items: each text, the shape, the super shape, each field type, each call. */
internal fun Fingerprint.items(): Set<String> {
    val out = HashSet<String>()
    for (s in strings) out += "s:$s"
    if (shape.isNotEmpty()) out += "shape:$shape"
    if (superShape.isNotEmpty()) out += "super:$superShape"
    val seen = HashMap<String, Int>()
    for (t in fieldTypes) {
        val n = (seen[t] ?: 0) + 1
        seen[t] = n
        out += "field:$t#$n"
    }
    for (c in calleeShapes) out += "call:$c"
    return out
}

/**
 * [items] without the ones that carry the shape rule 5 compares: a method's signature, a field's type, an input's
 * type and its method's signature. A shape change can't lower this score, so it can tell "the same thing, changed"
 * from "something else". Classes have no such shape: all items are kept.
 */
internal fun Fingerprint.itemsWithoutShape(kind: String): Set<String> {
    val dropped = when (kind) {
        "method" -> listOf("shape:")
        "field" -> listOf("field:")
        "arg" -> listOf("shape:", "super:")
        else -> return items()
    }
    return items().filterTo(HashSet()) { item -> dropped.none { item.startsWith(it) } }
}

/**
 * What changed between an earlier fingerprint and its look-alike, in plain words, or null when nothing that matters
 * changed: for a method its number of inputs or its return type, for a field its type, for an input its type or
 * the number of inputs of its method.
 */
internal fun describeShapeChange(kind: String, before: Fingerprint, now: Fingerprint): String? = when (kind) {
    "method" -> signatureChange(before.shape, now.shape, "it")
    "field" -> if (before.fieldTypes != now.fieldTypes) {
        "its type is now ${plain(now.fieldTypes.joinToString())} instead of ${plain(before.fieldTypes.joinToString())}"
    } else {
        null
    }
    "arg" -> if (before.shape != now.shape) {
        "its type is now ${plain(now.shape)} instead of ${plain(before.shape)}"
    } else {
        signatureChange(before.superShape, now.superShape, "its method")
    }
    else -> null
}

private fun signatureChange(before: String, now: String, who: String): String? {
    val a = parseSignature(before) ?: return null
    val b = parseSignature(now) ?: return null
    if (a.first.size != b.first.size) return "$who now takes ${b.first.size} inputs instead of ${a.first.size}"
    if (a.second != b.second) return "$who now gives back ${plain(b.second)} instead of ${plain(a.second)}"
    return null
}

/** `name(p1,p2)returns` → (inputs, returns); null when the text is not a signature. */
private fun parseSignature(shape: String): Pair<List<String>, String>? {
    val open = shape.indexOf('(')
    val close = shape.lastIndexOf(')')
    if (open < 0 || close < open) return null
    val inside = shape.substring(open + 1, close)
    return (if (inside.isEmpty()) emptyList() else inside.split(',')) to shape.substring(close + 1)
}

private fun plain(type: String): String = if (type == "*") "a class with a scrambled name" else type

/** Builds fingerprints from the DEX model. Reuses one digest, so one maker must not be shared between threads. */
class FingerprintMaker {
    private val digest = MessageDigest.getInstance("SHA-256")

    /** A class and its score against an earlier fingerprint. */
    class ClassMatch(val cls: ClassInfo, val fingerprint: Fingerprint, val score: Score)

    /** The first 16 hex digits of the text's SHA-256. */
    fun hashText(text: String): String {
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until 8) {
            val b = bytes[i].toInt() and 0xff
            sb.append(HEX[b ushr 4]).append(HEX[b and 15])
        }
        return sb.toString()
    }

    fun ofClass(c: ClassInfo): Fingerprint {
        val calls = TreeSet<String>()
        for (m in c.methods) for (call in m.invokes) calls += Shapes.callee(call)
        return Fingerprint(
            strings = c.strings.mapTo(TreeSet()) { hashText(it) },
            shape = Shapes.type(c.name),
            superShape = superShape(c),
            fieldTypes = c.fields.map { Shapes.type(it.type) }.sorted(),
            calleeShapes = calls,
        )
    }

    fun ofMethod(c: ClassInfo, m: MethodInfo): Fingerprint {
        val texts = TreeSet<String>()
        for (s in m.strings) texts += hashText(s)
        for (a in m.annotations) {
            if (!a.type.startsWith("dalvik.annotation.")) texts += hashText("@" + Shapes.type(a.type) + "=" + (a.value ?: ""))
        }
        return Fingerprint(
            strings = texts,
            shape = Shapes.signature(m.name, c.name, m.params, m.returns),
            superShape = "",
            fieldTypes = emptyList(),
            calleeShapes = m.invokes.mapTo(TreeSet()) { Shapes.callee(it) },
        )
    }

    fun ofField(c: ClassInfo, f: FieldInfo): Fingerprint {
        val labels = TreeSet<String>()
        for ((label, field) in c.toStringLabels()) if (field == f.name) labels += hashText(label)
        val stores = TreeSet<String>()
        for (m in c.methods) {
            if (m.name != CONSTRUCTOR) continue
            for ((i, field) in m.paramStores) if (field == f.name) stores += "$CONSTRUCTOR@$i"
        }
        return Fingerprint(labels, Shapes.member(f.name, c.name), "", listOf(Shapes.type(f.type)), stores)
    }

    fun ofArg(c: ClassInfo, m: MethodInfo, index: Int): Fingerprint {
        val stored = if (m.name == CONSTRUCTOR) m.paramStores[index] else null
        val labels = TreeSet<String>()
        val stores = TreeSet<String>()
        if (stored != null) {
            for ((label, field) in c.toStringLabels()) if (field == stored) labels += hashText(label)
            stores += "stored:" + Shapes.member(stored, c.name)
        }
        return Fingerprint(
            strings = labels,
            shape = Shapes.type(m.params[index]),
            superShape = Shapes.signature(m.name, c.name, m.params, m.returns),
            fieldTypes = emptyList(),
            calleeShapes = stores,
        )
    }

    /**
     * Scores every class against [before]. A class that can't reach [floorPercent] is skipped after a cheap
     * bound (its texts, name, super shape and fields counted exactly, its calls counted as if all matched), so
     * only likely look-alikes get a full fingerprint. Every class at or above the floor is returned.
     */
    fun scoreClasses(classes: List<ClassInfo>, before: Fingerprint, floorPercent: Int): List<ClassMatch> {
        val beforeItems = before.items()
        val beforeFields = countTypes(before.fieldTypes)
        val out = ArrayList<ClassMatch>()
        for (c in classes) {
            var shared = 0
            for (s in c.strings) if (hashText(s) in before.strings) shared++
            if (Shapes.type(c.name) == before.shape) shared++
            val sup = superShape(c)
            if (sup.isNotEmpty() && sup == before.superShape) shared++
            for ((t, n) in countTypes(c.fields.map { Shapes.type(it.type) })) shared += minOf(n, beforeFields[t] ?: 0)
            var calls = 0
            for (m in c.methods) calls += m.invokes.size
            val cheapSize = c.strings.size + 1 + (if (sup.isNotEmpty()) 1 else 0) + c.fields.size
            val maxShared = shared + minOf(calls, before.calleeShapes.size)
            val minTotal = beforeItems.size + cheapSize - shared
            if (maxShared * 100L < floorPercent.toLong() * minTotal) continue
            val fp = ofClass(c)
            val score = Score.of(beforeItems, fp.items())
            if (score.atLeast(floorPercent)) out += ClassMatch(c, fp, score)
        }
        return out
    }

    private fun superShape(c: ClassInfo): String {
        val parts = ArrayList<String>()
        c.superName?.let { parts += Shapes.type(it) }
        parts += c.interfaces.map { Shapes.type(it) }.sorted()
        return parts.joinToString(" + ")
    }

    private fun countTypes(types: List<String>): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (t in types) out[t] = (out[t] ?: 0) + 1
        return out
    }

    private companion object {
        const val CONSTRUCTOR = "<init>"
        val HEX = "0123456789abcdef".toCharArray()
    }
}
