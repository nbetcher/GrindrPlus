package com.grindrplus.tools.scanner.dex

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.SwitchPayload
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * A method body split into "stretches": a new stretch starts after every branch and at every
 * place code can jump to (branch targets, switch cases, catch handlers). Inside one stretch the
 * code runs straight, so a value set earlier in the same stretch is certain.
 */
internal class CodeFlow(impl: MethodImplementation) {
    val instructions: List<Instruction> = impl.instructions.toList()

    /** Stretch number of each instruction. */
    val stretch: IntArray = IntArray(instructions.size)

    /** Registers written somewhere in the body (a parameter register not in here keeps its value everywhere). */
    val written: Set<Int>

    init {
        val addresses = IntArray(instructions.size)
        var addr = 0
        for ((i, insn) in instructions.withIndex()) {
            addresses[i] = addr
            addr += insn.codeUnits
        }
        val targets = HashSet<Int>()
        val switchAt = HashMap<Int, Int>() // payload address -> switch instruction address
        for ((i, insn) in instructions.withIndex()) {
            if (insn !is OffsetInstruction || insn.opcode == Opcode.FILL_ARRAY_DATA) continue
            val target = addresses[i] + insn.codeOffset
            if (insn.opcode == Opcode.PACKED_SWITCH || insn.opcode == Opcode.SPARSE_SWITCH) switchAt[target] = addresses[i]
            else targets += target
        }
        for ((i, insn) in instructions.withIndex()) {
            if (insn !is SwitchPayload) continue
            val base = switchAt[addresses[i]] ?: continue
            for (e in insn.switchElements) targets += base + e.offset
        }
        for (block in impl.tryBlocks) for (h in block.exceptionHandlers) targets += h.handlerCodeAddress

        var current = 0
        var afterBranch = false
        for ((i, insn) in instructions.withIndex()) {
            if (afterBranch || addresses[i] in targets) current++
            stretch[i] = current
            afterBranch = insn is OffsetInstruction && insn.opcode != Opcode.FILL_ARRAY_DATA
        }

        val w = HashSet<Int>()
        for (insn in instructions) {
            if (insn.opcode.setsRegister() && insn is OneRegisterInstruction) {
                w += insn.registerA
                if (insn.opcode.setsWideRegister()) w += insn.registerA + 1
            }
        }
        written = w
    }

    companion object {
        fun isWide(descriptor: String) = descriptor == "J" || descriptor == "D"

        /** The registers an invoke passes, in order (a wide value takes two). */
        fun argRegisters(insn: Instruction): List<Int> = when (insn) {
            is FiveRegisterInstruction -> listOf(insn.registerC, insn.registerD, insn.registerE, insn.registerF, insn.registerG)
                .take(insn.registerCount)
            is RegisterRangeInstruction -> (insn.startRegister until insn.startRegister + insn.registerCount).toList()
            else -> emptyList()
        }

        /** Register of each parameter (by word position) at method entry: `this` (if any) first. */
        fun entryRegisters(registerCount: Int, paramTypes: List<String>, isStatic: Boolean): List<Int>? {
            var words = if (isStatic) 0 else 1
            for (t in paramTypes) words += if (isWide(t)) 2 else 1
            val first = registerCount - words
            if (first < 0) return null
            val out = mutableListOf<Int>()
            var reg = first
            if (!isStatic) { out += reg; reg++ }
            for (t in paramTypes) { out += reg; reg += if (isWide(t)) 2 else 1 }
            return out
        }

        val MOVES = setOf(
            Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16,
            Opcode.MOVE_WIDE, Opcode.MOVE_WIDE_FROM16, Opcode.MOVE_WIDE_16,
            Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16,
        )

        val IGETS = setOf(
            Opcode.IGET, Opcode.IGET_WIDE, Opcode.IGET_OBJECT, Opcode.IGET_BOOLEAN, Opcode.IGET_BYTE,
            Opcode.IGET_CHAR, Opcode.IGET_SHORT, Opcode.IGET_VOLATILE, Opcode.IGET_WIDE_VOLATILE,
            Opcode.IGET_OBJECT_VOLATILE,
        )

        val IPUTS = setOf(
            Opcode.IPUT, Opcode.IPUT_WIDE, Opcode.IPUT_OBJECT, Opcode.IPUT_BOOLEAN, Opcode.IPUT_BYTE,
            Opcode.IPUT_CHAR, Opcode.IPUT_SHORT, Opcode.IPUT_VOLATILE, Opcode.IPUT_WIDE_VOLATILE,
            Opcode.IPUT_OBJECT_VOLATILE,
        )

        fun isConstString(op: Opcode) = op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO
    }
}

/**
 * Finds `"label="` → field pairs in a `toString()` body by following values, not instruction order:
 * registers hold either a label text, a field of the class, or `this`. The StringBuilder calls are walked
 * in order: appending a label sets it as pending, appending a field right after records the pair, any other
 * append drops the pending label. Static helpers that take the StringBuilder (R8 shares repeated appends that
 * way) are followed by mapping the call's argument registers onto the helper's parameters.
 * Anything unsure (values crossing a branch, helpers that end with different pending labels) gives no pair.
 */
internal class ToStringWalker(
    private val ownerDescriptor: String,
    /** Static methods taking a StringBuilder, by `DexIndex.invokeKey`. */
    private val helpers: Map<String, Method>,
) {
    private sealed interface Value
    private data class Label(val text: String) : Value
    private data class Field(val name: String) : Value
    private object This : Value

    /** A value and the stretch it was set in; [ENTRY] means "set at method entry". */
    private class Slot(val value: Value, val stretch: Int)

    val pairs = mutableListOf<Pair<String, String>>()

    fun walkToString(m: Method) {
        val impl = m.implementation ?: return
        val regs = CodeFlow.entryRegisters(impl.registerCount, emptyList(), isStatic = false) ?: return
        walk(impl, mapOf(regs[0] to This), null, 0, setOf())
    }

    /** Returns the label still pending when the method returns, or null. */
    private fun walk(impl: MethodImplementation, entry: Map<Int, Value>, pendingIn: String?, depth: Int, stack: Set<String>): String? {
        val flow = CodeFlow(impl)
        val regs = HashMap<Int, Slot>()
        for ((r, v) in entry) regs[r] = Slot(v, ENTRY)
        var pending: String? = pendingIn
        var pendingStretch = if (pendingIn != null) ENTRY else -2
        val exits = mutableListOf<String?>()

        fun valueOf(reg: Int, stretch: Int): Value? {
            val slot = regs[reg] ?: return null
            if (slot.stretch == ENTRY) return if (reg in flow.written) null else slot.value
            return if (slot.stretch == stretch) slot.value else null
        }

        fun pendingAt(stretch: Int): String? = when {
            pending == null -> null
            pendingStretch == ENTRY -> if (stretch == flow.stretch.firstOrNull()) pending else null
            pendingStretch == stretch -> pending
            else -> null
        }

        fun setPending(label: String?, stretch: Int) { pending = label; pendingStretch = stretch }

        for ((i, insn) in flow.instructions.withIndex()) {
            val st = flow.stretch[i]
            val op = insn.opcode
            val ref = (insn as? ReferenceInstruction)?.reference

            when {
                ref is StringReference && CodeFlow.isConstString(op) && insn is OneRegisterInstruction -> {
                    val label = LABEL.find(ref.string)?.groupValues?.get(1)
                    if (label != null) regs[insn.registerA] = Slot(Label(label), st) else regs.remove(insn.registerA)
                    continue
                }
                ref is FieldReference && op in CodeFlow.IGETS && insn is TwoRegisterInstruction -> {
                    val own = depth == 0 && ref.definingClass == ownerDescriptor && valueOf(insn.registerB, st) == This
                    if (own) regs[insn.registerA] = Slot(Field(ref.name), st) else regs.remove(insn.registerA)
                    if (op.setsWideRegister()) regs.remove(insn.registerA + 1)
                    continue
                }
                op in CodeFlow.MOVES && insn is TwoRegisterInstruction -> {
                    val v = valueOf(insn.registerB, st)
                    if (v != null) regs[insn.registerA] = Slot(v, st) else regs.remove(insn.registerA)
                    if (op.setsWideRegister()) regs.remove(insn.registerA + 1)
                    continue
                }
                ref is MethodReference -> {
                    handleInvoke(insn, ref, st, depth, stack, ::valueOf, ::pendingAt, ::setPending)
                    continue
                }
                op == Opcode.RETURN_VOID || op == Opcode.RETURN || op == Opcode.RETURN_OBJECT || op == Opcode.RETURN_WIDE ->
                    exits += pendingAt(st)
            }
            if (op.setsRegister() && insn is OneRegisterInstruction) {
                regs.remove(insn.registerA)
                if (op.setsWideRegister()) regs.remove(insn.registerA + 1)
            }
        }
        return if (exits.isNotEmpty() && exits.all { it == exits[0] }) exits[0] else null
    }

    private fun handleInvoke(
        insn: Instruction,
        ref: MethodReference,
        st: Int,
        depth: Int,
        stack: Set<String>,
        valueOf: (Int, Int) -> Value?,
        pendingAt: (Int) -> String?,
        setPending: (String?, Int) -> Unit,
    ) {
        val args = CodeFlow.argRegisters(insn)
        val params = ref.parameterTypes.map { it.toString() }
        when {
            ref.definingClass == STRING_BUILDER && ref.name == "<init>" -> {
                val v = if (params.size == 1 && args.size >= 2) valueOf(args[1], st) else null
                setPending((v as? Label)?.text, st)
            }
            ref.definingClass == STRING_BUILDER && ref.name == "append" && params.size == 1 && args.size >= 2 -> {
                when (val v = valueOf(args[1], st)) {
                    is Label -> setPending(v.text, st)
                    is Field -> {
                        val label = pendingAt(st)
                        if (label != null) pairs += label to v.name
                        setPending(null, st)
                    }
                    else -> setPending(null, st)
                }
            }
            ref.definingClass == STRING_BUILDER -> setPending(null, st)
            ref.definingClass == INTRINSICS && ref.name == "stringPlus" && args.size == 2 -> {
                val a = valueOf(args[0], st)
                val b = valueOf(args[1], st)
                if (a is Label && b is Field) pairs += a.text to b.name
            }
            else -> {
                val key = DexIndex.invokeKey(ref)
                val helper = helpers[key]
                if (helper == null) {
                    // A call that is given the StringBuilder but cannot be followed: its appends are unknown.
                    if (params.any { it == STRING_BUILDER }) setPending(null, st)
                    return
                }
                val impl = helper.implementation
                if (depth >= MAX_DEPTH || key in stack || impl == null) { setPending(null, st); return }
                val calleeRegs = CodeFlow.entryRegisters(impl.registerCount, params, isStatic = true)
                if (calleeRegs == null) { setPending(null, st); return }
                // argument word positions line up with parameter word positions
                val entry = HashMap<Int, Value>()
                var word = 0
                params.forEachIndexed { p, t ->
                    if (word < args.size) valueOf(args[word], st)?.let { entry[calleeRegs[p]] = it }
                    word += if (CodeFlow.isWide(t)) 2 else 1
                }
                val out = walk(impl, entry, pendingAt(st), depth + 1, stack + key)
                setPending(out, st)
            }
        }
    }

    private companion object {
        const val ENTRY = -1
        const val MAX_DEPTH = 3
        const val STRING_BUILDER = "Ljava/lang/StringBuilder;"
        const val INTRINSICS = "Lkotlin/jvm/internal/Intrinsics;"
        val LABEL = Regex("([A-Za-z_$][A-Za-z0-9_$]*=)$")
    }
}
