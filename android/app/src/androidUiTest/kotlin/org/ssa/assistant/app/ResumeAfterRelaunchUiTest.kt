package org.ssa.assistant.app

import android.view.WindowManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Save and resume across a real process boundary.
 *
 * Under `connectedDebugAndroidTest` both tests run in one process, so a2 reads
 * the file a1's ViewModel wrote. Run separately through `am instrument` (see
 * TODO.md's Verification), the app process dies between them: that is the
 * kill-and-relaunch test. a2 alone, with no prior a1, fails by design.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ResumeAfterRelaunchUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun SemanticsNodeInteractionsProvider.exists(matcher: SemanticsMatcher): Boolean =
        onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long, what: String) {
        try {
            compose.waitUntil(timeoutMs) { compose.exists(matcher) }
        } catch (e: Throwable) {
            throw AssertionError("$what did not appear within $timeoutMs ms", e)
        }
    }

    /** Whether the activity's window holds the screen awake. */
    private fun keepScreenOn(): Boolean {
        var on = false
        compose.activityRule.scenario.onActivity { activity ->
            on = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        }
        return on
    }

    @Test
    fun a1_leaveMidInterview() {
        waitFor(hasContentDescription("Start"), 20_000, "Setup")
        check(!keepScreenOn()) { "Setup must let the screen sleep" }
        // This test types and taps; hands-free would open the microphone too.
        val handsFree = hasContentDescription("Listen automatically after each question")
        compose.onNode(handsFree).performScrollTo().assertIsOn()
        compose.onNode(handsFree).performClick()
        compose.onNode(handsFree).assertIsOff()
        compose.onNodeWithContentDescription("Start").performClick()

        // The interview screen goes up at once; the choice appears when the
        // intro has been spoken, and the screen must stay awake for it.
        val kit = hasContentDescription("Adult Disability Starter Kit")
        waitFor(kit, 120_000, "the form choice")
        check(keepScreenOn()) { "an open interview must keep the screen awake" }

        // Back at the first question asks before it quits.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasText("Save and quit?", substring = true), 10_000, "the Save and quit dialog")
        compose.onNodeWithContentDescription("Keep going").performClick()
        waitFor(kit, 10_000, "the form choice after Keep going")

        compose.onNode(kit).performClick()
        waitFor(hasText("legal first name", substring = true), 60_000, "the first name question")

        // A second question behind it: Back is the previous question, not a
        // dialog, and the form choice is what it returns to.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasText("Which form are we filling out today", substring = true), 30_000, "the previous question")
        compose.onNode(kit).performClick()
        waitFor(hasText("legal first name", substring = true), 60_000, "the first name question again")

        val field = hasContentDescription("Your answer", substring = true) and hasSetTextAction()
        val send = hasContentDescription("Send answer")
        val yes = hasContentDescription("Yes")
        for (answer in listOf("Ada", "Lovelace")) {
            waitFor(field, 30_000, "the answer field")
            compose.onNode(field).performTextInput(answer)
            compose.onNode(send).performClick()
            try {
                compose.waitUntil(20_000) { compose.exists(yes) }
                compose.onNode(yes).performClick()
                compose.waitUntil(20_000) { !compose.exists(yes) }
            } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
                // no read-back for this answer
            }
        }
        waitFor(hasText("date of birth", substring = true), 30_000, "the date of birth question")

        // Leave like a Home press: onStop saves, closes the microphone and
        // stops the speech.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    }

    @Test
    fun a2_resumeAfterRelaunch() {
        val resume = hasContentDescription("Resume")
        waitFor(resume, 20_000, "Setup with a saved session")
        check(!keepScreenOn()) { "Setup must let the screen sleep" }
        check(!compose.exists(hasText("You did not set a PIN, so nothing is being saved", substring = true))) {
            "a session without a PIN is now saved under the device key"
        }

        // The switch is back on after a relaunch; this test types.
        val handsFree = hasContentDescription("Listen automatically after each question")
        compose.onNode(handsFree).performScrollTo().assertIsOn()
        compose.onNode(handsFree).performClick()
        compose.onNode(handsFree).assertIsOff()

        compose.onNode(resume).performScrollTo().performClick()
        waitFor(hasText("What is your date of birth", substring = true), 120_000, "the date of birth question")
    }
}
