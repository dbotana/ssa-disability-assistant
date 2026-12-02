package org.ssa.assistant.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hands-free on an Android phone: Setup's switch is on by default, the
 * microphone opens by itself once the question has been spoken, a key in the
 * answer field closes and discards it, and sending the typed answer brings
 * listening back for the next question.
 *
 * Read-backs are turned off so the typed answer leads straight to the next
 * question; this test is about the microphone, not the yes-or-no lane (the
 * turn scenarios cover that).
 *
 * The microphone is granted here instead of through the system dialog, as in
 * [TalkHoldUiTest]. Runs only against the debug build:
 * `TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug`
 */
@RunWith(AndroidJUnit4::class)
class HandsFreeUiTest {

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
    fun listensAfterTheQuestionAndTypingStopsIt() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission("org.ssa.assistant.app", android.Manifest.permission.RECORD_AUDIO)

        val listening = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Listening…")
        waitFor(hasContentDescription("Start"), 20_000, "Setup")
        compose.onNode(hasContentDescription("Listen automatically after each question"))
            .performScrollTo().assertIsOn()
        // No read-back: the typed answer goes straight to the next question.
        compose.onNode(hasContentDescription("Read each answer back before it is kept"))
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription("Start").performClick()

        val kit = hasContentDescription("Adult Disability Starter Kit")
        waitFor(kit, 120_000, "the form choice")
        val field = hasContentDescription("Your answer", substring = true) and hasSetTextAction()
        // Focus the answer field, then answer by tapping an option. Core clears
        // its typing hold when the option is submitted; the screen must not
        // remember one of its own, or the next keystroke would not cancel the
        // hands-free capture that opens on the next question.
        compose.onNode(field).performScrollTo().performClick()
        compose.onNode(kit).performScrollTo().performClick()
        waitFor(hasText("legal first name", substring = true), 60_000, "the first name question")
        waitFor(listening, 30_000, "listening after the question")

        compose.onNode(field).performTextInput("Ada")
        try {
            compose.waitUntil(5_000) { !compose.exists(listening) }
        } catch (e: Throwable) {
            throw AssertionError("typing did not close the microphone", e)
        }
        Thread.sleep(2_000)
        compose.waitForIdle()
        check(!compose.exists(listening)) { "listening came back while the user was typing" }

        compose.onNode(hasContentDescription("Send answer")).performClick()
        waitFor(hasText("legal last name", substring = true), 30_000, "the question after the typed answer")
        waitFor(listening, 30_000, "listening after the typed answer was sent")

        // The field keeps focus after a tap, and a tapped button does not take
        // focus away. A key makes the empty-field hold real (a click alone is
        // a no-op when Send left the field focused); Skip must end that hold
        // too, or hands-free never comes back after a user touches the box and
        // then answers some other way.
        compose.onNode(field).performTextInput("x")
        try {
            compose.waitUntil(5_000) { !compose.exists(listening) }
        } catch (e: Throwable) {
            throw AssertionError("typing did not close the microphone", e)
        }
        compose.onNode(field).performTextClearance()
        Thread.sleep(2_000)
        compose.waitForIdle()
        check(!compose.exists(listening)) { "listening came back with the empty field focused" }
        compose.onNode(hasContentDescription("Skip this — leave it blank and move on"))
            .performScrollTo().performClick()
        waitFor(hasText("date of birth", substring = true), 30_000, "the question after Skip")
        waitFor(listening, 30_000, "listening after Skip with the empty field focused")
    }
}
