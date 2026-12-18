/*
 * Recipe conditions: the exact JSON shapes (recipe writers, read this).
 *
 * A recipe's "where" list holds conditions; every one must hold. Each condition is an object with exactly one
 * field. T is a type: a Java name as the scanner writes it ("java.lang.String", "int", "byte[]", "a.b$c") or
 * {"key": "<class key>"} for the class found for that key. A name in "returnsField", "readsField", "readBy", "calls"
 * "calledBy" and "storedToField" is the key of a field or method recipe. Kinds: C = class (and readable), M = method,
 * F = field, A = arg (a method input).
 *
 *   {"string": "text"}                       C M  the code holds exactly this text
 *   {"stringPrefix": "text"}                 C M  the code holds a text starting with this
 *   {"name": "exact"}                        C M F  exactly this name (a class's full dotted name)
 *   {"inPackage": "a.b"}                     C    directly in this package (not a sub-package)
 *   {"extends": T}                           C    the direct superclass is T
 *   {"implements": T}                        C    the class itself lists interface T
 *   {"hasFieldType": T}                      C    declares a field of type T
 *   {"hasMethod": {"returns": T, "params": [T, ...]}}
 *                                            C    declares a method with this return and/or these inputs
 *   {"hasMethodAnnotation": {"type": T, "value": "text"}}
 *                                            C    some method of the class carries annotation T ("value" is
 *                                                 optional; when given, the annotation's value must be exactly it,
 *                                                 e.g. a Retrofit {"type": "retrofit2.http.GET", "value": "v3/me/prefs"})
 *   {"usedAsMethodAnnotationValue": "text"}  C    some method anywhere in the app carries an annotation whose type
 *                                                 is this class and whose value is exactly the text (finds an
 *                                                 annotation class by use, e.g. Retrofit's GET by "v1/albums")
 *   {"annotation": {"type": T, "value": "text"}}
 *                                            C M  the class or method itself carries annotation T ("value" optional)
 *   {"calls": "<method key>"}                C M  calls the method found for that key; a text holding "#" is a
 *                                                 written-out call instead: "java.lang.String#length()int"
 *   {"calledBy": {"method": "<method key>", "paramCount": n, "returns": T}}
 *                                            C M  the method found for that key calls this method directly
 *                                                 (C: calls some method of this class); "paramCount" and "returns"
 *                                                 are optional and filter the called method. A plain text is short
 *                                                 for {"method": text}. The call must name this class itself (a
 *                                                 call made through a parent class or an interface doesn't count)
 *   {"returns": T}                           M    returns T
 *   {"params": [T, ...]}                     M    takes exactly these inputs, in this order
 *   {"paramCount": n}                        M    takes n inputs
 *   {"returnsField": "<field key>"}          M    getter shape: the whole body reads that field of this class from
 *                                                 `this` and returns it (nothing else)
 *   {"readsField": "<field key>"}            M    reads that field somewhere in its code
 *   {"readBy": "<method key>"}               F    the method found for that key reads this field: directly, or by
 *                                                 calling a one-line getter of this field's class that returns it
 *                                                 (the call may name the class or an interface the class lists)
 *   {"toStringLabel": "label="}              C F A  C: toString() prints this label; F: the field printed right
 *                                                 after it; A: the constructor input stored into that field (*)
 *   {"type": T}                              F A  the field's or the input's type is T
 *   {"storedFromParam": {"index": n, "params": [T, ...]}}
 *                                            F    the constructor with exactly these inputs stores its input n
 *                                                 (0-based, `this` not counted) into this field, and no other
 *                                                 input. "params" may be left out only if every constructor
 *                                                 that stores an input into this field stores input n. (*)
 *   {"storedByConstructor": true}            F    some constructor stores one of its inputs into this field. (*)
 *                                                 Only `true` is allowed. Be careful with "not" around it: a
 *                                                 field stored in a way the scanner can't see counts as "not
 *                                                 stored", so "not" can match a field a constructor does fill.
 *   {"storedToField": "<field key>"}         A    the constructor stores this input into that field (*)
 *   {"position": n}                          A    the input is input n (0-based). Only as safe as the method
 *                                                 match: use it with a method found by stable anchors.
 *   {"paramName": "x"}                       A    Kotlin's Intrinsics.checkNotNullParameter(input, "x") names
 *                                                 this input (some builds strip these checks; then nothing matches)
 *   {"not": <condition>}                     any  the inner condition does not hold (allowed where the inner one is)
 *
 * (*) These see only the stores the scanner can see: an input put into a field of the class straight from the
 * start of the constructor, before any branch or jump target, and only the first field each input goes to (an
 * input stored into two fields shows only the first). A store it can't see is simply missing: those conditions
 * then fail for that field, and "not" of them holds.
 *
 * A recipe runs only when every key it names (its owner, its method, and every key in its conditions, inside
 * "not" too) was found; otherwise its key stays unresolved ("Recipe needs X"). It resolves only when exactly one
 * candidate meets every condition. An unknown condition, a wrong shape, or a condition the recipe's kind can't
 * use is an error that names the file and the recipe key.
 */
package com.grindrplus.tools.scanner.recipe

import com.grindrplus.tools.scanner.dex.ClassInfo
import com.grindrplus.tools.scanner.dex.FieldInfo
import com.grindrplus.tools.scanner.dex.MethodInfo
import com.grindrplus.tools.scanner.dex.callKey
import com.grindrplus.tools.scanner.dex.fieldKey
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
 * `{"calledBy": {"method": methodKey, "paramCount": n, "returns": T}}`: the method(s) found for that key call this
 * method directly (for a class: some method of the class). [paramCount] and [returns], when given, filter the called
 * method. Only calls that name this class itself count, not calls made through a parent class or an interface.
 */
data class CalledBy(val method: String, val paramCount: Int?, val returns: TypeRef?) : Condition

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

/**
 * `{"storedFromParam": {"index": n, "params": [T]}}`: the constructor taking exactly [params] stores its input
 * [index] (and no other input) into the field. Without [params], every constructor that stores an input into the
 * field must store input [index], and at least one must. Only stores [MethodInfo.paramStores] sees count (straight
 * from the start of the constructor, before any branch; the first field each input goes to).
 */
data class StoredFromParam(val index: Int, val params: List<TypeRef>?) : Condition

/**
 * `{"storedByConstructor": true}`: some constructor stores one of its inputs into the field, as far as
 * [MethodInfo.paramStores] sees (see [StoredFromParam]); a store it can't see counts as none.
 */
data object StoredByConstructor : Condition

/** `{"returnsField": fieldKey}`: the method is a plain getter of that field of its own class. */
data class ReturnsField(val field: String) : Condition

/** `{"readsField": fieldKey}`: the method reads that field. */
data class ReadsField(val field: String) : Condition

/**
 * `{"readBy": methodKey}`: the method found for that key reads this field, either directly or by calling a plain
 * getter of the field's class that returns it ([MethodInfo.returnsOwnField]); the call may name the class itself or
 * an interface the class lists.
 */
data class ReadBy(val method: String) : Condition

/**
 * `{"usedAsMethodAnnotationValue": s}`: some method anywhere in the app carries an annotation whose type is this
 * class and whose value is exactly s. Tells annotation classes that look the same apart by how they are used.
 */
data class UsedAsMethodAnnotationValue(val value: String) : Condition

/** `{"position": n}`: the input is input n (0-based). */
data class Position(val index: Int) : Condition

/** `{"paramName": "x"}`: Kotlin's `Intrinsics.checkNotNullParameter(input, "x")` names the input. */
data class ParamName(val name: String) : Condition

/** `{"hasMethodAnnotation": {"type": T, "value": s}}`: some method of the class carries annotation T (with this value, if given). */
data class HasMethodAnnotation(val type: TypeRef, val value: String?) : Condition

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

    /** The method(s) found for a method key. */
    fun methodInfos(key: String): List<MethodInfo>?

    /** Every value some method annotation of type [className] carries, anywhere in the app (empty when none). */
    fun methodAnnotationValues(className: String): Set<String>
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
        is StoredFromParam -> "storedFromParam"
        is StoredByConstructor -> "storedByConstructor"
        is ReturnsField -> "returnsField"
        is ReadsField -> "readsField"
        is Position -> "position"
        is ParamName -> "paramName"
        is HasMethodAnnotation -> "hasMethodAnnotation"
        is ReadBy -> "readBy"
        is UsedAsMethodAnnotationValue -> "usedAsMethodAnnotationValue"
        is CalledBy -> "calledBy"
    }

private val CLASS_KINDS = setOf("class", "readable")

/** The first condition (looking inside `not`) that a recipe of [kind] can't use, or null when all are fine. */
internal fun Condition.notAllowedIn(kind: String): Condition? =
    if (this is Not) condition.notAllowedIn(kind) else if (allowedIn(kind)) null else this

private fun Condition.allowedIn(kind: String): Boolean = when (this) {
    is HasString, is HasStringPrefix, is HasAnnotation, is Calls, is CalledBy -> kind in CLASS_KINDS || kind == "method"
    is NameIs -> kind != "arg"
    is InPackage, is Extends, is Implements, is HasFieldType, is HasMethod -> kind in CLASS_KINDS
    is Returns, is Params, is ParamCount -> kind == "method"
    is HasToStringLabel -> kind != "method"
    is TypeIs -> kind == "field" || kind == "arg"
    is StoredToField, is Position, is ParamName -> kind == "arg"
    is StoredFromParam, is StoredByConstructor -> kind == "field"
    is ReturnsField, is ReadsField -> kind == "method"
    is HasMethodAnnotation, is UsedAsMethodAnnotationValue -> kind in CLASS_KINDS
    is ReadBy -> kind == "field"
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
        is StoredFromParam -> params?.forEach { it.addRef(into) }
        is ReturnsField -> into.fields += field
        is ReadsField -> into.fields += field
        is HasMethodAnnotation -> type.addRef(into)
        is ReadBy -> into.methods += method
        is CalledBy -> {
            into.methods += method
            returns?.addRef(into)
        }
        is HasString, is HasStringPrefix, is NameIs, is InPackage, is ParamCount, is HasToStringLabel,
        is StoredByConstructor, is Position, is ParamName, is UsedAsMethodAnnotationValue -> Unit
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
    is StoredFromParam -> s is FieldSubject && matches(s, keys)
    is StoredByConstructor -> s is FieldSubject && s.cls.methods.any { it.name == CONSTRUCTOR && inputsStoredInto(it, s.field).isNotEmpty() }
    is ReturnsField -> s is MethodSubject && keys.fieldOf(field).let { f ->
        f != null && f.first == s.cls.name && s.method.returnsOwnField == f.second
    }
    is ReadsField -> s is MethodSubject && keys.fieldOf(field).let { f -> f != null && fieldKey(f.first, f.second) in s.method.fieldReads }
    is Position -> s is ArgSubject && s.index == index
    is ParamName -> s is ArgSubject && s.method.paramNames[s.index] == name
    is HasMethodAnnotation -> s is ClassSubject && type.resolve(keys).let { t ->
        t != null && s.cls.methods.any { m -> m.annotations.any { it.type == t && (value == null || it.value == value) } }
    }
    is ReadBy -> s is FieldSubject && matches(s, keys)
    is UsedAsMethodAnnotationValue -> s is ClassSubject && value in keys.methodAnnotationValues(s.cls.name)
    is CalledBy -> matches(s, keys)
}

/**
 * The method(s) found for [CalledBy.method] call this method (or, for a class, some method of it) directly, and
 * that called method passes the optional input-count and return filters.
 */
private fun CalledBy.matches(s: Subject, keys: KeyLookup): Boolean {
    val callers = keys.methodInfos(method) ?: return false
    val called = callers.flatMapTo(HashSet()) { it.invokes }
    val r = returns?.let { it.resolve(keys) ?: return false }
    fun ok(cls: ClassInfo, m: MethodInfo) = callKey(cls.name, m.name, m.params, m.returns) in called &&
        (paramCount == null || m.params.size == paramCount) && (r == null || m.returns == r)
    return when (s) {
        is ClassSubject -> s.cls.methods.any { ok(s.cls, it) }
        is MethodSubject -> ok(s.cls, s.method)
        else -> false
    }
}

/**
 * The method(s) found for [ReadBy.method] read the field directly, or call a plain getter of the field's class
 * that returns it, named on the class or on an interface the class lists.
 */
private fun ReadBy.matches(s: FieldSubject, keys: KeyLookup): Boolean {
    val readers = keys.methodInfos(method) ?: return false
    val direct = fieldKey(s.cls.name, s.field.name)
    val owners = listOf(s.cls.name) + s.cls.interfaces
    val getterCalls = s.cls.methods.filter { it.returnsOwnField == s.field.name }
        .flatMap { g -> owners.map { o -> callKey(o, g.name, g.params, g.returns) } }
    return readers.any { m -> direct in m.fieldReads || getterCalls.any { it in m.invokes } }
}

/** The inputs of constructor [ctor] that it stores into [field] (by [MethodInfo.paramStores]). */
private fun inputsStoredInto(ctor: MethodInfo, field: FieldInfo): Set<Int> =
    ctor.paramStores.filterValues { it == field.name }.keys

private fun StoredFromParam.matches(s: FieldSubject, keys: KeyLookup): Boolean {
    val constructors = s.cls.methods.filter { it.name == CONSTRUCTOR }
    val wanted = setOf(index)
    if (params != null) {
        val types = resolveAll(params, keys) ?: return false
        if (index >= types.size) return false
        return constructors.any { it.params == types && inputsStoredInto(it, s.field) == wanted }
    }
    // without a list of inputs, every constructor that fills the field must agree on which input it is
    val storing = constructors.map { inputsStoredInto(it, s.field) }.filter { it.isNotEmpty() }
    return storing.isNotEmpty() && storing.all { it == wanted }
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
        "storedFromParam" -> storedFromParam(v, what)
        "storedByConstructor" -> {
            if (v != true) {
                throw IllegalArgumentException(
                    "$what must be true. There is no \"false\": the scanner can't be sure a field is never stored",
                )
            }
            StoredByConstructor
        }
        "returnsField" -> ReturnsField(text(v, what))
        "readsField" -> ReadsField(text(v, what))
        "position" -> Position(count(v, what))
        "paramName" -> ParamName(text(v, what))
        "hasMethodAnnotation" -> annotation(v, what).let { HasMethodAnnotation(it.type, it.value) }
        "readBy" -> ReadBy(text(v, what))
        "usedAsMethodAnnotationValue" -> UsedAsMethodAnnotationValue(text(v, what))
        "calledBy" -> calledBy(v, what)
        else -> throw IllegalArgumentException("$at has an unknown condition \"$name\"")
    }
}

private fun storedFromParam(v: Any?, what: String): StoredFromParam {
    val o = v as? JSONObject ?: throw IllegalArgumentException("$what needs an object with \"index\" and maybe \"params\"")
    for (field in o.keySet().sorted()) {
        if (field != "index" && field != "params") throw IllegalArgumentException("$what has an unknown field \"$field\"")
    }
    if (!o.has("index")) throw IllegalArgumentException("$what needs an \"index\" (the input number, counting from 0)")
    val index = count(o.opt("index"), what)
    val params = if (o.has("params")) typeList(o.opt("params"), what) else null
    if (params != null && index >= params.size) {
        throw IllegalArgumentException("$what: input $index is not in a list of ${params.size} inputs")
    }
    return StoredFromParam(index, params)
}

private fun calledBy(v: Any?, what: String): CalledBy {
    if (v is String) return CalledBy(text(v, what), null, null)
    val o = v as? JSONObject
        ?: throw IllegalArgumentException("$what needs a method key, or an object with \"method\" and maybe \"paramCount\" and \"returns\"")
    for (field in o.keySet().sorted()) {
        if (field != "method" && field != "paramCount" && field != "returns") {
            throw IllegalArgumentException("$what has an unknown field \"$field\"")
        }
    }
    if (!o.has("method")) throw IllegalArgumentException("$what needs a \"method\" (the key of a method recipe)")
    val method = text(o.opt("method"), what)
    val paramCount = if (o.has("paramCount")) count(o.opt("paramCount"), what) else null
    val returns = if (o.has("returns")) typeRef(o.opt("returns"), what) else null
    return CalledBy(method, paramCount, returns)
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
