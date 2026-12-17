package com.feurstagram.patches.privacy

import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val ACTIVITY = "Landroid/app/Activity;"
private const val PERMISSION_PROMPTS = "Lcom/feurstagram/extension/PermissionPrompts;"
private const val HOOK = "$PERMISSION_PROMPTS->requestPermissions($ACTIVITY[Ljava/lang/String;I)V"

/**
 * Reroutes every runtime permission request in the app through
 * PermissionPrompts.requestPermissions, which answers precise location and
 * contacts "denied" without a dialog while the "Stop location and contacts
 * requests" setting is on.
 *
 * Activity.requestPermissions(String[], int) is final framework API: every path
 * (ActivityCompat, androidx's permission launchers, fragments, Instagram's own
 * helpers) ends in a call to it, so rewriting those call sites covers them all
 * without fingerprinting obfuscated code. A call may name an Activity subclass
 * as its owner, so the owner's superclass chain is walked to confirm it.
 */
@Suppress("unused")
val permissionPromptsPatch = bytecodePatch(
    name = "Permission prompts",
    description = "Lets the \"Stop location and contacts requests\" setting answer Instagram's " +
        "precise location and contacts requests without showing a dialog.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        val activityCache = HashMap<String, Boolean>()
        var rewritten = 0
        fun isActivity(type: String): Boolean {
            activityCache[type]?.let { return it }
            var current: String? = type
            var result = false
            var depth = 0
            while (current != null && depth < 32) {
                if (current == ACTIVITY) { result = true; break }
                current = classDefByOrNull(current)?.superclass
                depth++
            }
            activityCache[type] = result
            return result
        }

        fun Instruction.isRequestPermissions(): Boolean {
            if (opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE) return false
            val ref = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return false
            return ref.name == "requestPermissions" &&
                ref.returnType == "V" &&
                ref.parameterTypes.map { it.toString() } == listOf("[Ljava/lang/String;", "I") &&
                isActivity(ref.definingClass)
        }

        classDefForEach classes@{ classDef ->
            if (classDef.type.startsWith("Lcom/feurstagram/extension/")) return@classes

            val touches = classDef.methods.any { method ->
                method.implementation?.instructions?.any { it.isRequestPermissions() } == true
            }
            if (!touches) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods
                val targets = method.instructions.withIndex()
                    .filter { (_, insn) -> insn.isRequestPermissions() }
                    .map { it.index }
                for (index in targets) {
                    val insn = method.instructions[index]
                    val replacement = when (insn) {
                        is FiveRegisterInstruction ->
                            "invoke-static { v${insn.registerC}, v${insn.registerD}, v${insn.registerE} }, $HOOK"
                        is RegisterRangeInstruction -> {
                            val first = insn.startRegister
                            "invoke-static/range { v$first .. v${first + insn.registerCount - 1} }, $HOOK"
                        }
                        else -> continue
                    }
                    method.replaceInstruction(index, replacement)
                    rewritten++
                }
            }
        }

        // Zero would mean Instagram stopped calling it directly: fail loudly
        // rather than ship a setting that silently does nothing.
        if (rewritten == 0) throw PatchException("No Activity.requestPermissions call found")
        println("Permission prompts: rerouted $rewritten requestPermissions calls")
    }
}
