package com.grindrplus.tools.scanner.dex

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.Annotation
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.iface.value.ArrayEncodedValue
import com.android.tools.smali.dexlib2.iface.value.EncodedValue
import com.android.tools.smali.dexlib2.iface.value.EnumEncodedValue
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.iface.value.TypeEncodedValue
import com.grindrplus.tools.common.BundleFile
import java.util.TreeMap
import java.util.TreeSet
import java.util.zip.ZipFile

/** Every class of an app's DEX files, read into [ClassInfo]. */
class DexIndex(dexFiles: List<ByteArray>) {

    /** All classes, sorted by name. When two DEX files define the same class, the first one wins. */
    val classes: List<ClassInfo>

    private val byName: Map<String, ClassInfo>

    /** Annotation type → every value a method annotation of that type carries, over all classes. */
    private val methodAnnotationValues: Map<String, Set<String>>

    init {
        // null: the instruction list that fits each file's own format version. A fixed list would misread newer ones.
        val dexes = dexFiles.map { DexBackedDexFile(null, it) }
        // first pass: shared-append helpers, so toString() can follow calls into other classes
        val helpers = HashMap<String, Method>()
        for (dex in dexes) for (def in dex.classes) for (m in def.methods) {
            if (isAppendHelper(m)) helpers.putIfAbsent(invokeKey(m), m)
        }
        val map = TreeMap<String, ClassInfo>()
        for (dex in dexes) {
            for (def in dex.classes) {
                val name = javaName(def.type)
                if (name !in map) map[name] = readClass(def, helpers)
            }
        }
        byName = map
        classes = map.values.toList()
        val values = HashMap<String, MutableSet<String>>()
        for (c in classes) for (m in c.methods) for (a in m.annotations) {
            val v = a.value ?: continue
            values.getOrPut(a.type) { TreeSet() } += v
        }
        methodAnnotationValues = values
    }

    fun byName(name: String): ClassInfo? = byName[name]

    /**
     * Every value that a method annotation of type [type] carries, anywhere in the app (empty when none). Values are
     * as [AnnotationInfo.value] gives them; annotations without one are left out.
     */
    fun methodAnnotationValues(type: String): Set<String> = methodAnnotationValues[type] ?: emptySet()

    companion object {
        private val DEX_NAME = Regex("classes(\\d*)\\.dex")

        /** Reads every `classes*.dex` of the bundle's main APK, in order (classes.dex, classes2.dex, ...). */
        fun fromBundle(b: BundleFile): DexIndex {
            val dexes = ZipFile(b.base()).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && DEX_NAME.matches(it.name) }
                    .sortedBy { DEX_NAME.matchEntire(it.name)!!.groupValues[1].ifEmpty { "1" }.toInt() }
                    .map { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                    .toList()
            }
            return DexIndex(dexes)
        }

        /** `Lq30/f$a;` → `q30.f$a`, `[I` → `int[]`, `V` → `void`. */
        fun javaName(descriptor: String): String {
            var dims = 0
            while (dims < descriptor.length && descriptor[dims] == '[') dims++
            val base = descriptor.substring(dims)
            val name = when (base) {
                "V" -> "void"
                "Z" -> "boolean"
                "B" -> "byte"
                "S" -> "short"
                "C" -> "char"
                "I" -> "int"
                "J" -> "long"
                "F" -> "float"
                "D" -> "double"
                else -> if (base.startsWith("L") && base.endsWith(";")) {
                    base.substring(1, base.length - 1).replace('/', '.')
                } else {
                    base
                }
            }
            return name + "[]".repeat(dims)
        }

        private fun readClass(def: ClassDef, helpers: Map<String, Method>): ClassInfo {
            val self = javaName(def.type)
            val methods = def.methods.map { readMethod(it, def.type, helpers) }
            return ClassInfo(
                name = self,
                superName = def.superclass?.let(::javaName),
                interfaces = def.interfaces.map(::javaName),
                fields = def.fields.map { FieldInfo(it.name, javaName(it.type)) },
                methods = methods,
                strings = methods.flatMapTo(LinkedHashSet()) { it.strings },
                annotations = readAnnotations(def.annotations),
            )
        }

        private fun readMethod(m: Method, ownerDescriptor: String, helpers: Map<String, Method>): MethodInfo {
            val strings = LinkedHashSet<String>()
            val invokes = LinkedHashSet<String>()
            val fieldReads = LinkedHashSet<String>()
            val impl = m.implementation
            val flow = impl?.let(::CodeFlow)
            for (insn in flow?.instructions ?: emptyList()) {
                val ref = (insn as? ReferenceInstruction)?.reference ?: continue
                when {
                    ref is StringReference && CodeFlow.isConstString(insn.opcode) -> strings += ref.string
                    ref is MethodReference -> invokes += invokeKey(ref)
                    ref is FieldReference && (insn.opcode in CodeFlow.IGETS || insn.opcode in CodeFlow.SGETS) ->
                        fieldReads += fieldKey(javaName(ref.definingClass), ref.name)
                }
            }
            val isToString = m.name == "toString" && m.parameterTypes.isEmpty() && m.returnType == "Ljava/lang/String;" &&
                !isStatic(m)
            val toStringPairs = if (isToString) {
                ToStringWalker(ownerDescriptor, helpers).also { it.walkToString(m) }.pairs.toList()
            } else {
                emptyList()
            }
            return MethodInfo(
                name = m.name,
                params = m.parameterTypes.map { javaName(it.toString()) },
                returns = javaName(m.returnType),
                strings = strings,
                annotations = readAnnotations(m.annotations),
                invokes = invokes,
                paramStores = if (m.name == "<init>" && flow != null) {
                    paramStores(m, impl.registerCount, flow, ownerDescriptor)
                } else {
                    emptyMap()
                },
                toStringPairs = toStringPairs,
                fieldReads = fieldReads,
                returnsOwnField = if (flow != null) ownFieldReturned(m, impl.registerCount, flow, ownerDescriptor) else null,
                paramNames = if (flow != null) paramNames(m, impl.registerCount, flow) else emptyMap(),
            )
        }

        /**
         * The field of this class a getter returns: the body is exactly `iget vA, this, <field of this class>` and
         * `return vA`. Null for anything else.
         */
        private fun ownFieldReturned(m: Method, registerCount: Int, flow: CodeFlow, owner: String): String? {
            if (isStatic(m) || flow.instructions.size != 2) return null
            val (get, ret) = flow.instructions
            if (get.opcode !in CodeFlow.IGETS || get !is TwoRegisterInstruction || get !is ReferenceInstruction) return null
            val field = get.reference as? FieldReference ?: return null
            if (field.definingClass != owner) return null
            val self = CodeFlow.entryRegisters(registerCount, m.parameterTypes.map { it.toString() }, isStatic = false)
                ?.firstOrNull() ?: return null
            if (get.registerB != self) return null
            if (ret.opcode !in RETURNS_VALUE || ret !is OneRegisterInstruction || ret.registerA != get.registerA) return null
            return field.name
        }

        private val RETURNS_VALUE = setOf(Opcode.RETURN, Opcode.RETURN_WIDE, Opcode.RETURN_OBJECT)

        private val NULL_CHECKS = setOf("checkNotNullParameter", "checkParameterIsNotNull")

        /**
         * Inputs named by `Intrinsics.checkNotNullParameter(input, "name")`. The input must still be in its own
         * register from method entry ([CodeFlow.entryValueHolds], not yet written in code order) and the name a
         * text loaded in the same stretch. An input given two different names is left out.
         */
        private fun paramNames(m: Method, registerCount: Int, flow: CodeFlow): Map<Int, String> {
            val types = m.parameterTypes.map { it.toString() }
            if (types.isEmpty() || flow.entryIsTarget) return emptyMap()
            val static = isStatic(m)
            val entry = CodeFlow.entryRegisters(registerCount, types, static) ?: return emptyMap()
            val first = if (static) 0 else 1
            // register → input index, while the register still holds that input
            val input = HashMap<Int, Int>()
            for (i in types.indices) input[entry[i + first]] = i
            // register → (text, stretch it was loaded in)
            val texts = HashMap<Int, Pair<String, Int>>()
            val found = TreeMap<Int, MutableSet<String>>()
            for ((i, insn) in flow.instructions.withIndex()) {
                val op = insn.opcode
                val ref = (insn as? ReferenceInstruction)?.reference
                if (ref is MethodReference && ref.definingClass == INTRINSICS && ref.name in NULL_CHECKS && ref.parameterTypes.size == 2) {
                    val args = CodeFlow.argRegisters(insn)
                    if (args.size == 2) {
                        val index = input[args[0]]?.takeIf { flow.entryValueHolds(args[0], i) }
                        val name = texts[args[1]]?.takeIf { it.second == flow.stretch[i] }?.first
                        if (index != null && name != null) found.getOrPut(index) { TreeSet() } += name
                    }
                    continue
                }
                if (op.setsRegister() && insn is OneRegisterInstruction) {
                    val a = insn.registerA
                    input.remove(a)
                    texts.remove(a)
                    if (op.setsWideRegister()) {
                        input.remove(a + 1)
                        texts.remove(a + 1)
                    }
                    if (ref is StringReference && CodeFlow.isConstString(op)) texts[a] = ref.string to flow.stretch[i]
                }
            }
            val out = TreeMap<Int, String>()
            for ((index, names) in found) if (names.size == 1) out[index] = names.single()
            return out
        }

        private const val INTRINSICS = "Lkotlin/jvm/internal/Intrinsics;"

        private fun isStatic(m: Method) = (m.accessFlags and AccessFlags.STATIC.value) != 0

        /** `owner#name(p1,p2)returns` with Java-style names. */
        internal fun invokeKey(ref: MethodReference): String =
            callKey(javaName(ref.definingClass), ref.name, ref.parameterTypes.map { javaName(it.toString()) }, javaName(ref.returnType))

        /**
         * The shared-append helpers R8 makes for toString(): static methods that take or return a StringBuilder, or
         * that return a String and make a StringBuilder of their own (`"AlbumsList(albums=" + list + ")"` as one call).
         */
        private fun isAppendHelper(m: Method): Boolean {
            if (!isStatic(m)) return false
            val impl = m.implementation ?: return false
            if (m.returnType == STRING_BUILDER || m.parameterTypes.any { it.toString() == STRING_BUILDER }) return true
            return m.returnType == "Ljava/lang/String;" && impl.instructions.any { insn ->
                insn.opcode == Opcode.NEW_INSTANCE && ((insn as? ReferenceInstruction)?.reference as? TypeReference)?.type == STRING_BUILDER
            }
        }

        private const val STRING_BUILDER = "Ljava/lang/StringBuilder;"

        /**
         * Follows plain register moves from the parameter registers and records `iput param, this, <field of this
         * class>`. A store counts only when no branch and no jump target lies between the parameter's value being
         * set (method entry, or the move that copied it) and the iput; otherwise that parameter is left out.
         * The first field a parameter is stored into wins.
         */
        private fun paramStores(m: Method, registerCount: Int, flow: CodeFlow, owner: String): Map<Int, String> {
            val types = m.parameterTypes.map { it.toString() }
            val entry = CodeFlow.entryRegisters(registerCount, types, isStatic = false) ?: return emptyMap()
            // values at entry are only certain when nothing jumps back to the first instruction
            if (flow.entryIsTarget) return emptyMap()
            val firstStretch = flow.stretch.firstOrNull() ?: return emptyMap()
            // register → (parameter index or THIS, stretch where that value was set)
            val alias = HashMap<Int, Pair<Int, Int>>()
            alias[entry[0]] = THIS to firstStretch
            for (i in types.indices) alias[entry[i + 1]] = i to firstStretch
            val out = TreeMap<Int, String>()
            for ((i, insn) in flow.instructions.withIndex()) {
                val op = insn.opcode
                val st = flow.stretch[i]
                if (op in CodeFlow.IPUTS && insn is ReferenceInstruction && insn is TwoRegisterInstruction) {
                    val field = insn.reference as? FieldReference ?: continue
                    val value = alias[insn.registerA]
                    val target = alias[insn.registerB]
                    if (field.definingClass == owner && value != null && target != null &&
                        target.first == THIS && value.first != THIS && value.second == st && target.second == st
                    ) {
                        out.putIfAbsent(value.first, field.name)
                    }
                    continue
                }
                if (op in CodeFlow.MOVES && insn is TwoRegisterInstruction) {
                    val from = alias[insn.registerB]
                    if (from != null) alias[insn.registerA] = from else alias.remove(insn.registerA)
                    if (op.setsWideRegister()) alias.remove(insn.registerA + 1)
                    continue
                }
                if (op.setsRegister() && insn is OneRegisterInstruction) {
                    alias.remove(insn.registerA)
                    if (op.setsWideRegister()) alias.remove(insn.registerA + 1)
                }
            }
            return out
        }

        private const val THIS = -1

        private fun readAnnotations(set: Set<Annotation>): List<AnnotationInfo> =
            set.map { a ->
                val value = a.elements.firstOrNull { it.name == "value" }?.value
                AnnotationInfo(javaName(a.type), value?.let(::valueText))
            }.sortedWith(compareBy<AnnotationInfo> { it.type }.thenBy { it.value ?: "" })

        private fun valueText(v: EncodedValue): String? = when (v) {
            is StringEncodedValue -> v.value
            is TypeEncodedValue -> javaName(v.value)
            is EnumEncodedValue -> v.value.name
            is ArrayEncodedValue -> v.value.mapNotNull(::valueText).joinToString(",")
            else -> null
        }
    }
}
