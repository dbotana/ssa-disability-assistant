package org.ssa.assistant.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.AlertDialog
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.ssa.assistant.core.I18n
import org.ssa.assistant.core.app.AppController
import org.ssa.assistant.core.app.BackPolicy
import org.ssa.assistant.core.app.BackStep
import org.ssa.assistant.core.schema.SchemaLoader

/**
 * The shared Compose Multiplatform app: Setup, Interview, Review and Export,
 * drawn only from `UiState` and driven only through [AppController]'s
 * commands (plan, Phase B2).
 *
 * The screen redraws whenever the shell bumps [UiActions.stateRevision], which
 * it does from `PlatformServices.onState` — the same callback the web app
 * renders from. Nothing here decides anything: the panel, the controls, the
 * question and the answers all come from the state machine in `core`.
 *
 * Setup comes first, and it needs no state: before `start()` the controller
 * has no engine, so `AppController.state()` would read a snapshot that needs
 * one. [AppController.isStarted] is the gate, and `stateRevision` makes it
 * re-evaluate after `start()` emits.
 *
 * **System Back.** Both shells turn their own way back into a bump of
 * [UiActions.backRequests]: [onExit] is the system's own leave (Android), and
 * [BackPolicy] decides what each press means. [onQuit] finishes the app after
 * the Save and quit dialog; iOS passes neither, because it cannot quit itself,
 * so its escape gesture never closes the app.
 */
@Composable
fun UiRoot(
    controller: AppController,
    actions: UiActions,
    onExit: (() -> Unit)? = null,
    onQuit: (() -> Unit)? = null,
) {
    val schema = remember { SchemaLoader.load() }
    val i18n = remember(schema) { I18n(schema) }
    val revision = actions.stateRevision.value
    val started = controller.isStarted()
    val state = remember(revision, started) { if (started) controller.state() else null }
    val scope = rememberCoroutineScope()

    var exportOpen by remember { mutableStateOf(false) }
    var quitOpen by remember { mutableStateOf(false) }
    // Leaving Review (for example after "change an answer") closes the export
    // screen, so the interview is what the user hears next.
    LaunchedEffect(state?.panel) {
        if (state?.panel != "review") exportOpen = false
    }

    // Back, from the shell's counter. The first read remembers the count so a
    // recomposition does not replay a press.
    val backs = actions.backRequests.value
    var handledBacks by remember { mutableStateOf(backs) }
    LaunchedEffect(backs) {
        if (backs == handledBacks) return@LaunchedEffect
        handledBacks = backs
        if (quitOpen) { quitOpen = false; return@LaunchedEffect }
        val s = state
        when (BackPolicy.step(
            started = started,
            panel = s?.panel,
            exportOpen = exportOpen,
            starting = s?.starting == true,
            readbackOpen = s?.readbackOpen == true,
            canBack = s?.controls?.back == true,
            canQuit = onQuit != null,
        )) {
            BackStep.Exit -> onExit?.invoke()
            BackStep.CloseExport -> exportOpen = false
            BackStep.PreviousScreen, BackStep.PreviousQuestion -> scope.launch { controller.runCommand("back") }
            BackStep.RejectReadBack -> scope.launch { controller.rejectReadBack() }
            BackStep.ConfirmQuit -> quitOpen = true
            BackStep.Ignore -> Unit
        }
    }

    // Keep the screen awake for as long as an interview is open: the phone's
    // 30-second screen timeout paused the activity during the first phone run.
    val awake = started && state != null && state.panel != "setup"
    DisposableEffect(awake) {
        actions.keepAwake(awake)
        onDispose { actions.keepAwake(false) }
    }

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colors.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                val current = state
                when {
                    // Before a session starts — and again after Erase, which
                    // puts the panel back to setup — there is nothing to say.
                    current == null || current.panel == "setup" ->
                        SetupScreen(lang = "en", i18n = i18n, actions = actions, controller = controller, scope = scope)
                    current.panel == "review" && !exportOpen ->
                        ReviewScreen(
                            state = current,
                            i18n = i18n,
                            actions = actions,
                            schema = schema,
                            controller = controller,
                            scope = scope,
                            onExport = { exportOpen = true },
                        )
                    current.panel == "review" ->
                        ExportScreen(
                            state = current,
                            i18n = i18n,
                            actions = actions,
                            schema = schema,
                            controller = controller,
                            scope = scope,
                            onBack = { exportOpen = false },
                        )
                    else -> InterviewScreen(current, i18n, controller, scope)
                }
            }
        }
    }

    // Save and quit: reached by Back at the first question or during the intro.
    // Android only; see [BackPolicy].
    if (quitOpen && onQuit != null) {
        AlertDialog(
            onDismissRequest = { quitOpen = false },
            title = { Text(label(i18n, "Save and quit?", "en")) },
            text = {
                Text(label(i18n, "Your answers are saved on this phone, and you can resume where you stopped.", "en"))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        quitOpen = false
                        scope.launch { controller.saveAndQuit(); onQuit() }
                    },
                    modifier = Modifier.described(label(i18n, "Save and quit", "en")),
                ) {
                    ButtonLabel(label(i18n, "Save and quit", "en"))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { quitOpen = false },
                    modifier = Modifier.described(label(i18n, "Keep going", "en")),
                ) {
                    ButtonLabel(label(i18n, "Keep going", "en"))
                }
            },
        )
    }
}
