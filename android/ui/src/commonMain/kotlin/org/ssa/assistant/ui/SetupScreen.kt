package org.ssa.assistant.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Button
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.RadioButton
import androidx.compose.material.Switch
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.ssa.assistant.core.CivilDate
import org.ssa.assistant.core.I18n
import org.ssa.assistant.core.app.AppController
import org.ssa.assistant.core.turn.TurnController

/**
 * Setup: the optional PIN, the read-back choice, the two switches, and Start
 * or Resume.
 *
 * Without a PIN the session is kept under the phone's own key where the phone
 * has one, and the screen says so in the catalogue's words. Resume is offered
 * only when a saved session exists; whether its PIN is needed is
 * [SessionGate](core)'s decision, not the screen's.
 *
 * It takes the screen language rather than a `UiState`: it is drawn before a
 * session starts, when there is no state to read.
 */
@Composable
internal fun SetupScreen(
    lang: String,
    i18n: I18n,
    actions: UiActions,
    controller: AppController,
    scope: CoroutineScope,
) {
    var pin by remember { mutableStateOf("") }
    // spoken | screen | off, the same three choices and order as the web.
    var readback by remember { mutableStateOf("spoken") }
    var showNumbers by remember { mutableStateOf(false) }
    // The phones' one-switch stand-in for the web's three-way mode group: they
    // always show both the answer field and Talk, so "text" would change
    // nothing. On by default because the owner's users cannot hold Talk.
    var handsFree by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }
    val savedAt = remember(actions.stateRevision.value) { actions.savedSessionAt() }
    val protection = remember(actions.stateRevision.value) { actions.savedSessionProtection() }
    val deviceKey = remember { actions.deviceKeyAvailable() }

    Heading(label(i18n, "Disability Forms Assistant", lang), lang)

    Body(
        label(
            i18n,
            "This tool fills in the forms for you to review, sign and send yourself. Nothing you say leaves this phone.",
            lang,
        ),
        lang,
    )

    if (savedAt != null) {
        val whenText = i18n.formatDate(CivilDate.ofEpochMillis(savedAt.toLong()).iso(), lang)
        val locked = if (protection == "pin") message(i18n, "saved_locked", lang) else ""
        Body(message(i18n, "saved_session_from", lang, mapOf("when" to whenText)) + locked, lang)
    }

    Gap()
    // Shown, not spoken: the field's description already says "PIN,
    // optional", and VoiceOver read it twice in a row.
    Text(
        label(i18n, "PIN (optional)", lang),
        modifier = Modifier.padding(bottom = 4.dp).clearAndSetSemantics {},
    )
    OutlinedTextField(
        value = pin,
        onValueChange = { pin = it },
        // The field's description is its spoken name; the visible label is
        // not read again after it ("…, PIN").
        label = { Text(label(i18n, "PIN", lang), modifier = Modifier.clearAndSetSemantics {}) },
        singleLine = true,
        // SSNs and PINs never go through the predictive keyboard.
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label(i18n, "PIN, optional. With a PIN your answers are saved encrypted on this phone.", lang)
        },
    )
    Body(label(i18n, "A PIN needs at least 4 characters. Longer is safer.", lang), lang)

    Gap()
    SwitchRow(
        text = label(i18n, "Listen automatically after each question", lang),
        checked = handsFree,
        onCheckedChange = { handsFree = it },
    )
    Body(label(i18n, "Checking each answer", lang), lang)
    RadioRow(
        text = label(i18n, "Read each answer back and wait for me to confirm it", lang),
        selected = readback == "spoken",
        onSelect = { readback = "spoken" },
    )
    RadioRow(
        text = label(
            i18n,
            "Show each answer on screen and wait for me to confirm it, without reading it aloud",
            lang,
        ),
        selected = readback == "screen",
        onSelect = { readback = "screen" },
    )
    RadioRow(
        text = label(i18n, "Don't stop to check each answer", lang),
        selected = readback == "off",
        onSelect = { readback = "off" },
    )
    Body(
        label(
            i18n,
            "Your Social Security number, bank numbers and dates are always read aloud and " +
                "confirmed, whichever you choose, because a wrong digit there is costly.",
            lang,
        ),
        lang,
    )
    SwitchRow(
        text = label(i18n, "Show Social Security and bank numbers as I type them", lang),
        checked = showNumbers,
        onCheckedChange = { showNumbers = it },
    )

    if (pin.isEmpty()) {
        Body(message(i18n, if (deviceKey) "device_key_note" else "no_pin_warning", lang), lang)
    }

    if (status.isNotEmpty()) {
        Body(status, lang)
    }

    Gap()
    Button(
        onClick = {
            status = ""
            actions.openSession(
                resume = false,
                pin = pin,
                onProgress = { status = it },
                done = { saved, error -> onOpened(scope, controller, error, saved, readback, showNumbers, handsFree) { status = it } },
            )
        },
        modifier = Modifier.fillMaxWidth().described(label(i18n, "Start", lang)),
    ) {
        ButtonLabel(label(i18n, "Start", lang))
    }

    if (savedAt != null) {
        TextButton(
            onClick = {
                status = ""
                actions.openSession(
                    resume = true,
                    pin = pin,
                    onProgress = { status = it },
                    done = { saved, error -> onOpened(scope, controller, error, saved, readback, showNumbers, handsFree) { status = it } },
                )
            },
            modifier = Modifier.fillMaxWidth().described(label(i18n, "Resume", lang)),
        ) {
            ButtonLabel(label(i18n, "Resume my saved session", lang))
        }
    }
}

private fun onOpened(
    scope: CoroutineScope,
    controller: AppController,
    error: String?,
    saved: TurnController.SavedSession?,
    readback: String,
    showNumbers: Boolean,
    handsFree: Boolean,
    setStatus: (String) -> Unit,
) {
    if (error != null) {
        setStatus(error)
        return
    }
    scope.launch {
        controller.start(
            TurnController.StartOptions(
                mode = if (handsFree) "handsfree" else "voice",
                confirm = readback != "off",
                readback = readback,
                reveal = showNumbers,
                saved = saved,
            )
        )
    }
}

/**
 * One control, not two: the whole row is the switch, so VoiceOver reads its
 * text once with its state, and a double-tap anywhere on it toggles it. Before,
 * the text and the switch were separate elements with the same words.
 */
@Composable
private fun SwitchRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = text },
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        // Cleared, as in ButtonLabel: on iOS Compose still exposed the merged
        // text as its own element (UI test on the iPhone, 2026-11-28).
        Text(text, modifier = Modifier.weight(1f).padding(end = 12.dp).clearAndSetSemantics {})
        // The row handles the toggle; the switch only shows its state.
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * One control, not two: the whole row selects the radio, so a screen reader
 * reads its text once with its selected state, and a double-tap anywhere on
 * the row chooses it.
 */
@Composable
private fun RadioRow(text: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = text },
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        // The row handles the choice; the radio only shows its state.
        RadioButton(selected = selected, onClick = null)
        Text(text, modifier = Modifier.weight(1f).padding(start = 8.dp).clearAndSetSemantics {})
    }
}
