package com.feurstagram.patches.magic

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val USER_SESSION = "Lcom/instagram/common/session/UserSession;"
private const val REEL_ITEM = "Lcom/instagram/model/reels/ReelItem;"
private const val PREF_KEY = "disable_story_autoplay"
private const val HOOK = "Lcom/feurstagram/extension/AutoAdvance;->allowAutoplay(Z)Z"

// Instagram's internal preferences class registers each setting by key in its
// constructor and stores the delegate in a field right after.
internal object StoryAutoplayPrefFingerprint : Fingerprint(
    name = "<init>",
    strings = listOf(PREF_KEY, "show_story_touch_distance_debug_overlay"),
)

/**
 * "Don't auto-advance stories": the story viewer asks one method, taking the session
 * and the story item, whether a story should autoplay; it answers false when the
 * internal disable_story_autoplay setting is on. Every return of that method is
 * passed through AutoAdvance.allowAutoplay, so the Hinsta switch can say no too.
 * The method is found by the setting's field it reads, never by an obfuscated name.
 */
@Suppress("unused")
val autoAdvancePatch = bytecodePatch(
    name = "Don't auto-advance stories",
    description = "Lets a story stay on screen when its time runs out, behind a runtime switch.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        val field = StoryAutoplayPrefFingerprint.method.run {
            val insns = instructions.toList()
            val keyIndex = insns.indexOfFirst {
                (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
                    it.getReference<StringReference>()?.string == PREF_KEY
            }
            if (keyIndex < 0) throw PatchException("$PREF_KEY not found")
            insns.drop(keyIndex).first { it.opcode == Opcode.IPUT_OBJECT }
                .getReference<FieldReference>()!!
        }

        var patched = 0
        classDefForEach classes@{ classDef ->
            if (classDef.type.startsWith("Lcom/feurstagram/")) return@classes
            fun matches(m: com.android.tools.smali.dexlib2.iface.Method): Boolean =
                m.returnType == "Z" &&
                    m.parameterTypes.map { it.toString() } == listOf(USER_SESSION, REEL_ITEM) &&
                    m.implementation?.instructions?.any { insn ->
                        insn.opcode == Opcode.IGET_OBJECT &&
                            insn.getReference<FieldReference>()?.let {
                                it.definingClass == field.definingClass && it.name == field.name
                            } == true
                    } == true
            if (classDef.methods.none(::matches)) return@classes

            mutableClassDefBy(classDef).methods.filter(::matches).forEach { method ->
                val returns = method.instructions.withIndex()
                    .filter { it.value.opcode == Opcode.RETURN }
                    .map { it.index }
                    .sortedDescending()
                for (index in returns) {
                    val register = (method.instructions[index] as OneRegisterInstruction).registerA
                    // Replace in place so branches that target the return reach the hook.
                    method.replaceInstruction(index, "invoke-static { v$register }, $HOOK")
                    method.addInstructions(index + 1, "move-result v$register\nreturn v$register")
                }
                patched++
            }
        }

        if (patched == 0) throw PatchException("Story autoplay check not found")
        println("Don't auto-advance stories: hooked $patched autoplay check(s) via ${field.definingClass}.${field.name}")
    }
}
