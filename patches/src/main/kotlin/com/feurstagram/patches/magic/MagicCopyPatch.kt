package com.feurstagram.patches.magic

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

private const val CLIPBOARD = "Landroid/content/ClipboardManager;"
private const val CLIP_DATA = "Landroid/content/ClipData;"
private const val HOOK =
    "Lcom/feurstagram/extension/MagicTools;->setPrimaryClip($CLIPBOARD$CLIP_DATA)V"

/**
 * Magic tools: reroutes Instagram's ClipboardManager.setPrimaryClip calls through
 * MagicTools.setPrimaryClip, which copies the clip unchanged and then, for a copied
 * post, reel or story link, offers to download that media.
 *
 * ClipboardManager is framework API, so the call sites are found by their method
 * reference, with no fingerprint on obfuscated code.
 */
@Suppress("unused")
val magicCopyPatch = bytecodePatch(
    name = "Magic tools",
    description = "Download stories, posts and reels, see story mentions and who follows you back.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        var rewritten = 0

        fun Instruction.isSetPrimaryClip(): Boolean {
            if (opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE) return false
            val ref = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return false
            return ref.definingClass == CLIPBOARD &&
                ref.name == "setPrimaryClip" &&
                ref.returnType == "V" &&
                ref.parameterTypes.map { it.toString() } == listOf(CLIP_DATA)
        }

        classDefForEach classes@{ classDef ->
            if (classDef.type.startsWith("Lcom/feurstagram/extension/")) return@classes

            val touches = classDef.methods.any { method ->
                method.implementation?.instructions?.any { it.isSetPrimaryClip() } == true
            }
            if (!touches) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods
                val targets = method.instructions.withIndex()
                    .filter { (_, insn) -> insn.isSetPrimaryClip() }
                    .map { it.index }
                for (index in targets) {
                    val insn = method.instructions[index]
                    val replacement = when (insn) {
                        is FiveRegisterInstruction ->
                            "invoke-static { v${insn.registerC}, v${insn.registerD} }, $HOOK"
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

        if (rewritten == 0) throw PatchException("No ClipboardManager.setPrimaryClip call found")
        println("Magic tools: rerouted $rewritten setPrimaryClip calls")
    }
}
