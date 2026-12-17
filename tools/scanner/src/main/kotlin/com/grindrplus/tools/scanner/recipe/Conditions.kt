package com.grindrplus.tools.scanner.recipe

import com.grindrplus.tools.scanner.dex.ClassInfo
import com.grindrplus.tools.scanner.dex.FieldInfo
import com.grindrplus.tools.scanner.dex.MethodInfo
import com.grindrplus.tools.scanner.dex.toStringLabels
import org.json.JSONArray
import org.json.JSONObject
import java.util.SortedSet
import java.util.TreeSet

/** The method name of constructors; an arg recipe with `"method": "<init>"` searches the owner's constructors. */
internal const val CONSTRUCTOR = "<init>"

/** A type named in a recipe: written out ([JavaType]) or the class found for another key ([KeyType]). */
sealed interface TypeRef

/** A Java type name as the model writes it: `java.lang.String`, `int`, `byte[]`, `a.b$c`. */
data class JavaType(val name: String) : TypeRef

/** `{"key": "<class key>"}`: the class found for that key. */
data class KeyType(val key: String) : TypeRef

/**
 * One entry of a recipe's `where` list; all of them must hold. Which recipe kinds may use which condition is
 * checked when the file is read (see [notAllowedIn]).
 */
sealed interface Condition

/** `{"string": s}`: the code of the class (any of its methods) or of the method holds exactly this text. */
data class HasString(val text: String) : Condition

/** `{"stringPrefix": s}`: the code of the class or method holds a text starting with this. */
data class HasStringPrefix(val prefix: String) : Condition

/** `{"name": exact}`: the class, method or field has exactly this name. */
data class NameIs(val name: String) : Condition

/** `{"inPackage": p}`: the class is directly in package p (not in a sub-package). */
data class InPackage(val pkg: String) : Condition

/** `{"extends": T}`: the class's direct superclass is T. */
data class Extends(val type: TypeRef) : Condition

/** `{"implements": T}`: the class itself lists interface T. */
data class Implements(val type: TypeRef) : Condition

/** `{"hasFieldType": T}`: the class declares a field of type T. */
data class HasFieldType(val type: TypeRef) : Condition

/** `{"hasMethod": {"returns": T, "params": [T]}}`: the class declares a method with this return and/or these inputs. */
data class HasMethod(val returns: TypeRef?, val params: List<TypeRef>?) : Condition

/** `{"returns": T}`: the method returns T. */
data class Returns(val type: TypeRef) : Condition

/** `{"params": [T]}`: the method takes exactly these inputs, in this order. */
data class Params(val types: List<TypeRef>) : Condition

/** `{"paramCount": n}`: the method takes n inputs. */
data class ParamCount(val count: Int) : Condition

/** `{"annotation": {"type": T, "value": s}}`: the class or method carries annotation T (with this value, if given). */
data class HasAnnotation(val type: TypeRef, val value: String?) : Condition

/**
 * `{"calls": methodKey}`: the method (or any method of the class) calls the method found for that key.
 * A text holding `#` is taken as a written-out call instead, e.g. `java.lang.String#length()int`.
 */
data class Calls(val method: String) : Condition

/**
 * `{"toStringLabel": "viewableUntil="}`: a class whose `toString()` prints this label; a field printed right after
 * it; or a constructor input stored into that field.
 */
data class HasToStringLabel(val label: String) : Condition

/** `{"type": T}`: the field's type, or the input's type, is T. */
data class TypeIs(val type: TypeRef) : Condition

/** `{"storedToField": fieldKey}`: the constructor stores this input into the field found for that key. */
data class StoredToField(val field: String) : Condition

/** `{"not": condition}`: the inner condition does not hold. */
data class Not(val condition: Condition) : Condition

/** What a condition is tested on. */
internal sealed interface Subject
internal class ClassSubject(val cls: ClassInfo) : Subject
internal class MethodSubject(val cls: ClassInfo, val method: MethodInfo) : Subject
internal class FieldSubject(val cls: ClassInfo, val field: FieldInfo) : Subject
internal class ArgSubject(val cls: ClassInfo, val method: MethodInfo, val index: Int) : Subject

/** What conditions need to know about keys found earlier. Each returns null when the key has no such result. */
internal interface KeyLookup {
    /** The class found for a class key. */
    fun className(key: String): String?

    /** The method(s) found for a method key, as `owner#name(params)returns`. */
    fun invokeKeys(key: String): Set<String>?

    /** The class name and field name found for a field key. */
    fun fieldOf(key: String): Pair<String, String>?
}

/** Keys a recipe reads, by what it needs from them. */
internal class KeyRefs {
    val classes: SortedSet<String> = TreeSet()
    val methods: SortedSet<String> = TreeSet()
    val fields: SortedSet<String> = TreeSet()

    val all: SortedSet<String>
        get() = TreeSet<String>().apply { addAll(classes); addAll(methods); addAll(fields) }
}

internal fun isWrittenOutCall(text: String) = '#' in text

/** The JSON name of a condition, for messages. */
internal val Condition.jsonName: String
    get() = when (this) {
        is HasString -> "string"
        is HasStringPrefix -> "stringPrefix"
        is NameIs -> "name"
        is InPackage -> "inPackage"
        is Extends -> "extends"
        is Implements -> "implements"
        is HasFieldType -> "hasFieldType"
        is HasMethod -> "hasMethod"
        is Returns -> "returns"
        is Params -> "params"
        is ParamCount -> "paramCount"
        is HasAnnotation -> "annotation"
        is Calls -> "calls"
        is HasToStringLabel -> "toStringLabel"
        is TypeIs -> "type"
        is StoredToField -> "storedToField"
        is Not -> "not"
    }

private val CLASS_KINDS = setOf("class", "readable")

/** The first condition (looking inside `not`) that a recipe of [kind] can't use, or null when all are fine. */
internal fun Condition.notAllowedIn(kind: String): Condition? =
    if (this is Not) condition.notAllowedIn(kind) else if (allowedIn(kind)) null else this

private fun Condition.allowedIn(kind: String): Boolean = when (this) {
    is HasString, is HasStringPrefix, is HasAnnotation, is Calls -> kind in CLASS_KINDS || kind == "method"
    is NameIs -> kind != "arg"
    is InPackage, is Extends, is Implements, is HasFieldType, is HasMethod -> kind in CLASS_KINDS
    is Returns, is Params, is ParamCount -> kind == "method"
    is HasToStringLabel -> kind != "method"
    is TypeIs -> kind == "field" || kind == "arg"
    is StoredToField -> kind == "arg"
    is Not -> condition.allowedIn(kind)
}

/** Adds the keys this condition reads to [into]. */
internal fun Condition.addRefs(into: KeyRefs) {
    when (this) {
        is Extends -> type.addRef(into)
        is Implements -> type.addRef(into)
        is HasFieldType -> type.addRef(into)
        is HasMethod -> {
            returns?.addRef(into)
            params?.forEach { it.addRef(into) }
        }
        is Returns -> type.addRef(into)
        is Params -> types.forEach { it.addRef(into) }
        is HasAnnotation -> type.addRef(into)
        is Calls -> if (!isWrittenOutCall(method)) into.methods += method
        is TypeIs -> type.addRef(into)
        is StoredToField -> into.fields += field
        is Not -> condition.addRefs(into)
        is HasString, is HasStringPrefix, is NameIs, is InPackage, is ParamCount, is HasToStringLabel -> Unit
    }
}

private fun TypeRef.addRef(into: KeyRefs) {
    if (this is KeyType) into.classes += key
}

/** The type's Java name, or null when it names a key that has no class. */
internal fun TypeRef.resolve(keys: KeyLookup): String? = when (this) {
    is JavaType -> name
    is KeyType -> keys.className(key)
}

private fun resolveAll(types: List<TypeRef>, keys: KeyLookup): List<String>? {
    val out = ArrayList<String>(types.size)
    for (t in types) out += t.resolve(keys) ?: return null
    return out
}

/** True when this condition holds for [s]. A key with no result makes the condition fail (`not` then holds). */
internal fun Condition.holds(s: Subject, keys: KeyLookup): Boolean = when (this) {
    is HasString -> codeTexts(s)?.contains(text) == true
    is HasStringPrefix -> codeTexts(s)?.any { it.startsWith(prefix) } == true
    is NameIs -> when (s) {
        is ClassSubject -> s.cls.name == name
        is MethodSubject -> s.method.name == name
        is FieldSubject -> s.field.name == name
        is ArgSubject -> false
    }
    is InPackage -> s is ClassSubject && s.cls.name.substringBeforeLast('.', "") == pkg
    is Extends -> s is ClassSubject && s.cls.superName != null && type.resolve(keys) == s.cls.superName
    is Implements -> s is ClassSubject && type.resolve(keys).let { t -> t != null && t in s.cls.interfaces }
    is HasFieldType -> s is ClassSubject && type.resolve(keys).let { t -> t != null && s.cls.fields.any { it.type == t } }
    is HasMethod -> s is ClassSubject && matchesIn(s.cls, keys)
    is Returns -> s is MethodSubject && type.resolve(keys).let { t -> t != null && t == s.method.returns }
    is Params -> s is MethodSubject && resolveAll(types, keys).let { t -> t != null && t == s.method.params }
    is ParamCount -> s is MethodSubject && s.method.params.size == count
    is HasAnnotation -> matches(s, keys)
    is Calls -> matches(s, keys)
    is HasToStringLabel -> matches(s)
    is TypeIs -> type.resolve(keys).let { t ->
        t != null && when (s) {
            is FieldSubject -> s.field.type == t
            is ArgSubject -> s.method.params[s.index] == t
            else -> false
        }
    }
    is StoredToField -> s is ArgSubject && s.method.name == CONSTRUCTOR && keys.fieldOf(field).let { f ->
        f != null && f.first == s.cls.name && s.method.paramStores[s.index] == f.second
    }
    is Not -> !condition.holds(s, keys)
}

private fun codeTexts(s: Subject): Set<String>? = when (s) {
    is ClassSubject -> s.cls.strings
    is MethodSubject -> s.method.strings
    else -> null
}

private fun HasMethod.matchesIn(cls: ClassInfo, keys: KeyLookup): Boolean {
    val r = returns?.let { it.resolve(keys) ?: return false }
    val p = params?.let { resolveAll(it, keys) ?: return false }
    return cls.methods.any { m -> (r == null || m.returns == r) && (p == null || m.params == p) }
}

private fun HasAnnotation.matches(s: Subject, keys: KeyLookup): Boolean {
    val list = when (s) {
        is ClassSubject -> s.cls.annotations
        is MethodSubject -> s.method.annotations
        else -> return false
    }
    val t = type.resolve(keys) ?: return false
    return list.any { it.type == t && (value == null || it.value == value) }
}

private fun Calls.matches(s: Subject, keys: KeyLookup): Boolean {
    val targets = if (isWrittenOutCall(method)) setOf(method) else keys.invokeKeys(method) ?: return false
    return when (s) {
        is ClassSubject -> s.cls.methods.any { m -> targets.any { it in m.invokes } }
        is MethodSubject -> targets.any { it in s.method.invokes }
        else -> false
    }
}

private fun HasToStringLabel.matches(s: Subject): Boolean = when (s) {
    is ClassSubject -> label in s.cls.toStringLabels()
    is FieldSubject -> s.cls.toStringLabels()[label] == s.field.name
    is ArgSubject -> s.method.name == CONSTRUCTOR && s.method.paramStores[s.index].let { stored ->
        stored != null && s.cls.toStringLabels()[label] == stored
    }
    is MethodSubject -> false
}

/** Reads one condition object of a `where` list; [at] names the file and recipe in messages. */
internal fun parseCondition(value: Any?, at: String): Condition {
    val o = value as? JSONObject ?: throw IllegalArgumentException("$at has a condition that is not an object")
    if (o.length() != 1) {
        throw IllegalArgumentException("$at has a condition with ${o.length()} fields; each condition needs exactly one")
    }
    val name = o.keys().next()
    val v = o.opt(name)
    val what = "$at, condition \"$name\""
    return when (name) {
        "string" -> HasString(text(v, what))
        "stringPrefix" -> HasStringPrefix(text(v, what))
        "name" -> NameIs(text(v, what))
        "inPackage" -> InPackage(text(v, what))
        "extends" -> Extends(typeRef(v, what))
        "implements" -> Implements(typeRef(v, what))
        "hasFieldType" -> HasFieldType(typeRef(v, what))
        "hasMethod" -> hasMethod(v, what)
        "returns" -> Returns(typeRef(v, what))
        "params" -> Params(typeList(v, what))
        "paramCount" -> ParamCount(count(v, what))
        "annotation" -> annotation(v, what)
        "calls" -> Calls(text(v, what))
        "toStringLabel" -> {
            val label = text(v, what)
            if (!label.endsWith("=")) throw IllegalArgumentException("$what: the label must end with \"=\", like \"viewableUntil=\"")
            HasToStringLabel(label)
        }
        "type" -> TypeIs(typeRef(v, what))
        "storedToField" -> StoredToField(text(v, what))
        "not" -> Not(parseCondition(v, at))
        else -> throw IllegalArgumentException("$at has an unknown condition \"$name\"")
    }
}

private fun text(v: Any?, what: String): String =
    (v as? String)?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("$what needs text")

private fun typeRef(v: Any?, what: String): TypeRef {
    if (v is String && v.isNotEmpty()) return JavaType(v)
    if (v is JSONObject && v.length() == 1 && v.has("key")) {
        val key = v.opt("key")
        if (key is String && key.isNotEmpty()) return KeyType(key)
    }
    throw IllegalArgumentException("$what needs a type name or {\"key\": \"<class key>\"}")
}

private fun typeList(v: Any?, what: String): List<TypeRef> {
    val list = v as? JSONArray ?: throw IllegalArgumentException("$what needs a list of types")
    return (0 until list.length()).map { typeRef(list.opt(it), what) }
}

private fun count(v: Any?, what: String): Int {
    val n = when (v) {
        is Int -> v
        is Long -> if (v in 0L..255L) v.toInt() else -1
        else -> -1
    }
    if (n < 0) throw IllegalArgumentException("$what needs a whole number of 0 or more")
    return n
}

private fun hasMethod(v: Any?, what: String): HasMethod {
    val o = v as? JSONObject ?: throw IllegalArgumentException("$what needs an object with \"returns\" and/or \"params\"")
    for (field in o.keySet().sorted()) {
        if (field != "returns" && field != "params") throw IllegalArgumentException("$what has an unknown field \"$field\"")
    }
    if (o.length() == 0) throw IllegalArgumentException("$what needs \"returns\" and/or \"params\"")
    val returns = if (o.has("returns")) typeRef(o.opt("returns"), what) else null
    val params = if (o.has("params")) typeList(o.opt("params"), what) else null
    return HasMethod(returns, params)
}

private fun annotation(v: Any?, what: String): HasAnnotation {
    val o = v as? JSONObject ?: throw IllegalArgumentException("$what needs an object with \"type\" and maybe \"value\"")
    for (field in o.keySet().sorted()) {
        if (field != "type" && field != "value") throw IllegalArgumentException("$what has an unknown field \"$field\"")
    }
    if (!o.has("type")) throw IllegalArgumentException("$what needs a \"type\"")
    val value = if (o.has("value")) {
        o.opt("value") as? String ?: throw IllegalArgumentException("$what: \"value\" must be text")
    } else {
        null
    }
    return HasAnnotation(typeRef(o.opt("type"), what), value)
}
