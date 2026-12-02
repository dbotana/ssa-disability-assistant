package org.ssa.assistant.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Talk button's Galaxy S22 follow-up: a finger that drifts inside the
 * scrolling screen keeps the hold. Before, the scroll container consumed the
 * move past touch slop, `detectTapGestures` treated the press as cancelled,
 * and the capture ended mid-answer.
 *
 * The microphone is granted here instead of through the system dialog, so this
 * adds no test dependency (`GrantPermissionRule` would).
 */
@RunWith(AndroidJUnit4::class)
class TalkHoldUiTest {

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

    @Test
    fun aDriftingHoldKeepsRecording() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission("org.ssa.assistant.app", android.Manifest.permission.RECORD_AUDIO)

        waitFor(hasContentDescription("Start"), 20_000, "Setup")
        // Hands-free off: this test drives the Talk button, not the microphone.
        val handsFree = hasContentDescription("Listen automatically after each question")
        compose.onNode(handsFree).performScrollTo().assertIsOn()
        compose.onNode(handsFree).performClick()
        compose.onNode(handsFree).assertIsOff()
        compose.onNodeWithContentDescription("Start").performClick()

        val kit = hasContentDescription("Adult Disability Starter Kit")
        waitFor(kit, 120_000, "the form choice")
        compose.onNode(kit).performClick()
        waitFor(hasText("legal first name", substring = true), 60_000, "the first name question")

        val talk = hasContentDescription(
            "Talk. Hold to answer, or double-tap with TalkBack to start and stop.",
        )
        waitFor(talk, 30_000, "the Talk button")

        // Two moves past touch slop, both inside the button: the scroll must
        // not take them, and the press must not end.
        compose.onNode(talk).performTouchInput {
            down(center)
            moveBy(Offset(0f, 120f))
            moveBy(Offset(0f, 120f))
        }
        try {
            compose.waitUntil(5_000) {
                compose.exists(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Listening…"))
            }
        } catch (e: Throwable) {
            throw AssertionError("a drifting finger ended the hold", e)
        }

        compose.onNode(talk).performTouchInput { up() }
        // The screen is still the interview, whatever the room noise transcribed to.
        check(compose.exists(hasContentDescription("Your answer", substring = true))) {
            "the interview screen went away after the hold"
        }
    }
}
