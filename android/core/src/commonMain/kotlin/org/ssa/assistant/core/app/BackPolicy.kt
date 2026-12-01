package org.ssa.assistant.core.app

/** What one press of the system Back button (or the iOS escape gesture) means. Pure, so :core:jvmTest covers it. */
enum class BackStep { Exit, CloseExport, PreviousScreen, PreviousQuestion, RejectReadBack, ConfirmQuit, Ignore }

/**
 * The system's own way back, decided once for both shells.
 *
 * The android shell turns a Back press into a counter bump; the iOS shell does
 * the same with its escape gesture. UiRoot reads the counter and asks this what
 * it meant. A phone that can quit the app (`canQuit`) is offered Save and quit
 * at the first question; one that cannot (iOS) ignores that Back, because the
 * spoken "save and quit" command is its way out.
 */
object BackPolicy {
    fun step(
        started: Boolean,
        panel: String?,
        exportOpen: Boolean,
        starting: Boolean,
        readbackOpen: Boolean,
        canBack: Boolean,
        canQuit: Boolean,
    ): BackStep = when {
        !started || panel == null || panel == "setup" -> if (canQuit) BackStep.Exit else BackStep.Ignore
        panel == "review" && exportOpen -> BackStep.CloseExport
        panel == "review" -> BackStep.PreviousScreen
        starting -> if (canQuit) BackStep.ConfirmQuit else BackStep.Ignore
        readbackOpen -> BackStep.RejectReadBack
        canBack -> BackStep.PreviousQuestion
        canQuit -> BackStep.ConfirmQuit
        else -> BackStep.Ignore
    }
}
