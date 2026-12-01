package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import org.ssa.assistant.core.app.BackPolicy
import org.ssa.assistant.core.app.BackStep

/**
 * One case per branch of [BackPolicy]: what the system Back button (or the iOS
 * escape gesture) means in each state. `canQuit` is false on iOS, which cannot
 * finish its own process, so those Backs are ignored.
 */
class BackPolicyTest {
    private fun step(
        started: Boolean = true,
        panel: String? = "interview",
        exportOpen: Boolean = false,
        starting: Boolean = false,
        readbackOpen: Boolean = false,
        canBack: Boolean = true,
        canQuit: Boolean = true,
    ) = BackPolicy.step(started, panel, exportOpen, starting, readbackOpen, canBack, canQuit)

    @Test
    fun setupIsTheSystemsOwnBack() {
        assertEquals(BackStep.Exit, step(started = false, panel = "setup"))
        assertEquals(BackStep.Exit, step(panel = "setup"))
        assertEquals(BackStep.Ignore, step(panel = "setup", canQuit = false))
        assertEquals(BackStep.Ignore, step(started = false, panel = null, canQuit = false))
    }

    @Test
    fun reviewWithAnExportOpenClosesTheExport() {
        assertEquals(BackStep.CloseExport, step(panel = "review", exportOpen = true))
    }

    @Test
    fun reviewGoesBackToTheInterview() {
        assertEquals(BackStep.PreviousScreen, step(panel = "review", canBack = false))
    }

    @Test
    fun duringTheIntroItOffersSaveAndQuit() {
        assertEquals(BackStep.ConfirmQuit, step(starting = true))
        assertEquals(BackStep.Ignore, step(starting = true, canQuit = false))
    }

    @Test
    fun anOpenReadBackIsRejected() {
        assertEquals(BackStep.RejectReadBack, step(readbackOpen = true))
    }

    @Test
    fun midInterviewGoesBackOneQuestion() {
        assertEquals(BackStep.PreviousQuestion, step())
    }

    @Test
    fun theFirstQuestionIsWhereSaveAndQuitLives() {
        assertEquals(BackStep.ConfirmQuit, step(canBack = false))
        assertEquals(BackStep.Ignore, step(canBack = false, canQuit = false))
    }
}
