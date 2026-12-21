package com.feurstagram.patches.privacy

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val PERMISSION_PROMPTS = "Lcom/feurstagram/extension/PermissionPrompts;"

private fun Method.hasString(value: String): Boolean =
    implementation?.instructions?.any { insn ->
        ((insn as? ReferenceInstruction)?.reference as? StringReference)?.string == value
    } == true

private fun ClassDef.method(name: String): Method? = methods.firstOrNull { it.name == name }

/**
 * The full-screen "Allow access to contacts to find people to follow" step of
 * Instagram's sign-up and new-device flows (module "find_friends_addressbook").
 * The class is obfuscated, so it is found by what it logs and reads: its module
 * name, the flow's "PREV_STEP_SKIPPED" argument and the contacts permission.
 */
private object ContactsStepStartFingerprint : Fingerprint(
    name = "onStart",
    parameters = emptyList(),
    returnType = "V",
    custom = { _, classDef ->
        classDef.method("getModuleName")?.hasString("find_friends_addressbook") == true &&
            classDef.method("onCreate")?.hasString("PREV_STEP_SKIPPED") == true &&
            classDef.method("onCreateView")?.hasString("android.permission.READ_CONTACTS") == true
    },
)

/**
 * Skips that contacts step while "Stop location and contacts requests" is on and
 * contacts are not granted, exactly as tapping its Skip does: every Skip and
 * close button of the screen calls one static method of the class, which moves
 * the flow to its next step. That method is passed by name to the extension,
 * which calls it once the screen has started.
 */
@Suppress("unused")
val contactsStepPatch = bytecodePatch(
    name = "Contacts step",
    description = "Skips Instagram's \"Allow access to contacts\" setup screen while the " +
        "\"Stop location and contacts requests\" setting is on.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        val onStart = ContactsStepStartFingerprint.method
        val classDef = ContactsStepStartFingerprint.classDef
        val skip = classDef.methods.firstOrNull { method ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.returnType == "V" &&
                method.parameterTypes.map { it.toString() } == listOf(classDef.type) &&
                method.hasString("registrationFlow")
        } ?: throw PatchException("Contacts step: no skip method found")

        val registers = onStart.implementation?.registerCount
            ?: throw PatchException("Contacts step: onStart has no implementation")
        // onStart takes only `this`, the highest register; v0 is free at entry.
        if (registers < 2) throw PatchException("Contacts step: onStart has no free register")

        onStart.addInstructions(
            0,
            """
                const-string v0, "${skip.name}"
                invoke-static { p0, v0 }, $PERMISSION_PROMPTS->skipContactsStep(Ljava/lang/Object;Ljava/lang/String;)V
            """,
        )
        println("Contacts step: ${classDef.type}->${skip.name} skips the screen")
    }
}
