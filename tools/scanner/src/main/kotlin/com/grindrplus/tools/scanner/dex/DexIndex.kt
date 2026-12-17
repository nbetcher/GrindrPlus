package com.grindrplus.tools.scanner.dex

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.Annotation
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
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
        val map = TreeMap<String, ClassInfo>()
        for (bytes in dexFiles) {
            val dex = DexBackedDexFile(Opcodes.getDefault(), bytes)
            for (def in dex.classes) {
                val name = javaName(def.type)
                if (name !in map) map[name] = readClass(def)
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

        private val LABEL = Regex("([A-Za-z_$][A-Za-z0-9_$]*=)$")

        private fun readClass(def: ClassDef): ClassInfo {
            val self = javaName(def.type)
            val methods = def.methods.map { readMethod(it, def.type) }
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

        private fun readMethod(m: Method, ownerDescriptor: String): MethodInfo {
            val strings = LinkedHashSet<String>()
            val invokes = LinkedHashSet<String>()
            val instructions: List<Instruction> = m.implementation?.instructions?.toList() ?: emptyList()
            for (insn in instructions) {
                val ref = (insn as? ReferenceInstruction)?.reference ?: continue
                when {
                    ref is StringReference && isConstString(insn.opcode) -> strings += ref.string
                    ref is MethodReference -> invokes += invokeKey(ref)
                }
            }
            val isToString = m.name == "toString" && m.parameterTypes.isEmpty() && m.returnType == "Ljava/lang/String;"
            return MethodInfo(
                name = m.name,
                params = m.parameterTypes.map { javaName(it.toString()) },
                returns = javaName(m.returnType),
                strings = strings,
                annotations = readAnnotations(m.annotations),
                invokes = invokes,
                paramStores = if (m.name == "<init>") paramStores(m, instructions, ownerDescriptor) else emptyMap(),
                toStringPairs = if (isToString) toStringPairs(instructions, ownerDescriptor) else emptyList(),
            )
        }

        private fun isConstString(op: Opcode) = op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO

        private fun invokeKey(ref: MethodReference): String =
            javaName(ref.definingClass) + "#" + ref.name +
                ref.parameterTypes.joinToString(",", "(", ")") { javaName(it.toString()) } +
                javaName(ref.returnType)

        /**
         * Best effort: follows plain register moves from the parameter registers and records
         * `iput param, this, <field of this class>`. The first field a parameter is stored into wins.
         */
        private fun paramStores(m: Method, instructions: List<Instruction>, owner: String): Map<Int, String> {
            val impl = m.implementation ?: return emptyMap()
            val types = m.parameterTypes.map { it.toString() }
            var paramWords = 1
            for (t in types) paramWords += if (t == "J" || t == "D") 2 else 1
            val thisRegister: Int = impl.registerCount - paramWords
            if (thisRegister < 0) return emptyMap()
            // register → parameter index; THIS marks the `this` register
            val alias = HashMap<Int, Int>()
            alias[thisRegister] = THIS
            var reg = thisRegister + 1
            types.forEachIndexed { i, t ->
                alias[reg] = i
                reg += if (t == "J" || t == "D") 2 else 1
            }
            val out = TreeMap<Int, String>()
            for (insn in instructions) {
                val op = insn.opcode
                if (op in IPUTS && insn is ReferenceInstruction && insn is TwoRegisterInstruction) {
                    val field = insn.reference as? FieldReference ?: continue
                    val value = alias[insn.registerA]
                    if (field.definingClass == owner && alias[insn.registerB] == THIS && value != null && value != THIS) {
                        out.putIfAbsent(value, field.name)
                    }
                    continue
                }
                if (isPlainMove(op) && insn is TwoRegisterInstruction) {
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

        private val IGETS = setOf(
            Opcode.IGET, Opcode.IGET_WIDE, Opcode.IGET_OBJECT, Opcode.IGET_BOOLEAN, Opcode.IGET_BYTE,
            Opcode.IGET_CHAR, Opcode.IGET_SHORT, Opcode.IGET_VOLATILE, Opcode.IGET_WIDE_VOLATILE,
            Opcode.IGET_OBJECT_VOLATILE,
        )

        private val IPUTS = setOf(
            Opcode.IPUT, Opcode.IPUT_WIDE, Opcode.IPUT_OBJECT, Opcode.IPUT_BOOLEAN, Opcode.IPUT_BYTE,
            Opcode.IPUT_CHAR, Opcode.IPUT_SHORT, Opcode.IPUT_VOLATILE, Opcode.IPUT_WIDE_VOLATILE,
            Opcode.IPUT_OBJECT_VOLATILE,
        )

        private fun isPlainMove(op: Opcode) = when (op) {
            Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16,
            Opcode.MOVE_WIDE, Opcode.MOVE_WIDE_FROM16, Opcode.MOVE_WIDE_16,
            Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16 -> true
            else -> false
        }

        /**
         * In instruction order: a const-string ending in `label=` followed by an iget of a field of
         * this class gives (label, field). Any other const-string or an iget of another class drops the label.
         */
        private fun toStringPairs(instructions: List<Instruction>, owner: String): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            var pending: String? = null
            for (insn in instructions) {
                val op = insn.opcode
                val ref = (insn as? ReferenceInstruction)?.reference ?: continue
                if (ref is StringReference && isConstString(op)) {
                    pending = LABEL.find(ref.string)?.groupValues?.get(1)
                } else if (ref is FieldReference && op in IGETS) {
                    val label = pending
                    if (label != null && ref.definingClass == owner) out += label to ref.name
                    pending = null
                }
            }
            return out
        }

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
