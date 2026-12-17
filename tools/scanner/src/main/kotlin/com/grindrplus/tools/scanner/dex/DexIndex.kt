package com.grindrplus.tools.scanner.dex

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcodes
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
import com.android.tools.smali.dexlib2.iface.value.ArrayEncodedValue
import com.android.tools.smali.dexlib2.iface.value.EncodedValue
import com.android.tools.smali.dexlib2.iface.value.EnumEncodedValue
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.iface.value.TypeEncodedValue
import com.grindrplus.tools.common.BundleFile
import java.util.TreeMap
import java.util.zip.ZipFile

/** Every class of an app's DEX files, read into [ClassInfo]. */
class DexIndex(dexFiles: List<ByteArray>) {

    /** All classes, sorted by name. When two DEX files define the same class, the first one wins. */
    val classes: List<ClassInfo>

    private val byName: Map<String, ClassInfo>

    init {
        val dexes = dexFiles.map { DexBackedDexFile(Opcodes.getDefault(), it) }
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
    }

    fun byName(name: String): ClassInfo? = byName[name]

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
            val impl = m.implementation
            val flow = impl?.let(::CodeFlow)
            for (insn in flow?.instructions ?: emptyList()) {
                val ref = (insn as? ReferenceInstruction)?.reference ?: continue
                when {
                    ref is StringReference && CodeFlow.isConstString(insn.opcode) -> strings += ref.string
                    ref is MethodReference -> invokes += invokeKey(ref)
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
                paramStores = if (m.name == "<init>" && flow != null && impl != null) {
                    paramStores(m, impl.registerCount, flow, ownerDescriptor)
                } else {
                    emptyMap()
                },
                toStringPairs = toStringPairs,
            )
        }

        private fun isStatic(m: Method) = (m.accessFlags and AccessFlags.STATIC.value) != 0

        /** `owner#name(p1,p2)returns` with Java-style names. */
        internal fun invokeKey(ref: MethodReference): String =
            javaName(ref.definingClass) + "#" + ref.name +
                ref.parameterTypes.joinToString(",", "(", ")") { javaName(it.toString()) } +
                javaName(ref.returnType)

        /** Static methods taking or returning a StringBuilder: the shared-append helpers R8 makes for toString(). */
        private fun isAppendHelper(m: Method) =
            isStatic(m) && m.implementation != null &&
                (m.returnType == "Ljava/lang/StringBuilder;" || m.parameterTypes.any { it.toString() == "Ljava/lang/StringBuilder;" })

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
