package com.feurstagram.patches.magic

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val HOOK = "Lcom/feurstagram/extension/AlwaysFullscreen;->keep(Ljava/lang/Object;)Z"

// The Reels viewer's "full screen" mode (long-press > Full screen) is left by one
// static method, which logs a "fullscreen_view_dismiss" event with its action source.
internal object ReelsFullscreenDismissFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("fullscreen_view_dismiss", "action_source"),
)

/**
 * "Always full screen in Reels": swiping to the next reel makes Instagram leave full
 * screen with the action source REELS_VIEWER_SWIPE_OR_EXIT. Each object parameter of
 * the dismiss method is handed to AlwaysFullscreen.keep, which says to stay in full
 * screen for that source while the Hinsta switch is on. Tapping out still works.
 */
@Suppress("unused")
val reelsFullscreenPatch = bytecodePatch(
    name = "Always full screen in Reels",
    description = "Keeps Reels in full screen from one video to the next, behind a runtime switch.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        ReelsFullscreenDismissFingerprint.method.apply {
            if (!AccessFlags.STATIC.isSet(accessFlags)) throw PatchException("dismiss method is not static")
            val objectParams = parameterTypes.withIndex()
                .filter { it.value.startsWith("L") || it.value.startsWith("[") }
                .map { it.index }
            if (objectParams.isEmpty()) throw PatchException("dismiss method has no object parameters")
            val checks = objectParams.joinToString("\n") { i ->
                """
                    invoke-static { p$i }, $HOOK
                    move-result v0
                    if-nez v0, :hinsta_keep
                """.trimIndent()
            }
            addInstructionsWithLabels(
                0,
                """
                    $checks
                    goto :hinsta_go
                    :hinsta_keep
                    return-void
                """.trimIndent(),
                ExternalLabel("hinsta_go", getInstruction(0)),
            )
            println("Always full screen in Reels: hooked ${definingClass}->${name} (${objectParams.size} params)")
        }
    }
}
