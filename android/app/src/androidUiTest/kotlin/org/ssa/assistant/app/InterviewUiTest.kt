package org.ssa.assistant.app

import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Android twin of the iOS app's `InterviewUITests.testTypedInterviewThenOneExport`
 * (mirror plan, the English pilot's block A, step 4): Setup without a PIN,
 * the form question by tapping, three typed answers with their read-backs,
 * Review, and one export through the real PdfBox writer and self-check, which
 * must offer the finished file.
 *
 * Runs only against the debug build:
 * `TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug`
 * (app/build.gradle.kts adds this source folder only then).
 *
 * This test covers the typed lane and turns hands-free off; `HandsFreeUiTest`
 * covers listening.
 */
@RunWith(AndroidJUnit4::class)
class InterviewUiTest {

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
    fun typedInterviewThenOneExport() {
        // Setup, with no PIN: the session is kept under the device key.
        val start = hasContentDescription("Start")
        waitFor(start, 20_000, "Setup")
        // The typed lane does not want the microphone opening by itself.
        val handsFree = hasContentDescription("Listen automatically after each question")
        compose.onNode(handsFree).performScrollTo().assertIsOn()
        compose.onNode(handsFree).performClick()
        compose.onNode(handsFree).assertIsOff()
        compose.onNodeWithContentDescription("Start").performClick()

        // The interview screen replaces Setup at once; its controls appear once
        // the intro and the question have been spoken (the snapshot's `starting`).
        waitFor(hasText("Which form are we filling out today", substring = true), 10_000, "the first question")
        val kit = hasContentDescription("Adult Disability Starter Kit")
        waitFor(kit, 120_000, "the form choice")
        compose.onNode(kit).performClick()

        // On-screen Back and Skip are the spoken commands. Skip leaves the
        // first name blank and moves on; Back returns and discards the skip,
        // so the typed answers below land exactly as before.
        val skip = hasContentDescription("Skip this — leave it blank and move on")
        val back = hasContentDescription("Go back — return to the previous question")
        waitFor(skip, 30_000, "the Skip button")
        check(compose.exists(back)) { "the Go back button is missing" }
        compose.onNode(skip).performScrollTo().performClick()
        waitFor(hasText("legal last name", substring = true), 30_000, "the question after Skip")
        compose.onNode(back).performScrollTo().performClick()
        waitFor(hasText("legal first name", substring = true), 30_000, "the question after Go back")

        val field = hasContentDescription("Your answer", substring = true) and hasSetTextAction()
        val send = hasContentDescription("Send answer")
        val yes = hasContentDescription("Yes")
        for (answer in listOf("Ada", "Lovelace", "1979-03-03")) {
            waitFor(field, 30_000, "the answer field")
            compose.onNode(field).performTextInput(answer)
            compose.onNode(send).performClick()
            // Read-backs are on by default, but not every answer opens one.
            try {
                compose.waitUntil(20_000) { compose.exists(yes) }
                compose.onNode(yes).performClick()
                compose.waitUntil(20_000) { !compose.exists(yes) }
            } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
                // no read-back for this answer
            }
        }

        // "finish" is a command: it opens Review.
        waitFor(field, 30_000, "the answer field")
        compose.onNode(field).performTextInput("finish")
        compose.onNode(send).performClick()

        val exportMine = hasContentDescription("Export my forms")
        waitFor(exportMine, 120_000, "Review")
        compose.onNode(exportMine).performScrollTo().performClick()

        // One button per chosen form, "Export <form title>"; then the file.
        val exportForm = hasContentDescription("Export Adult Disability Starter Kit", substring = true)
        waitFor(exportForm, 10_000, "the export button")
        compose.onNode(exportForm).performScrollTo().performClick()
        waitFor(hasContentDescription("Save or share", substring = true), 60_000, "the exported file")

        // The system Back closes the export screen first, then returns to the
        // interview: one screen per press, as on every other app.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        val review = hasContentDescription("Export my forms")
        waitFor(review, 30_000, "Review after Back")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasContentDescription("Go back — return to the previous question"), 30_000, "the interview after Back")
    }
}
