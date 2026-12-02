package org.ssa.assistant.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.ssa.assistant.core.CivilDate
import org.ssa.assistant.core.I18n
import org.ssa.assistant.core.LanguageSettings
import org.ssa.assistant.core.app.AppController
import org.ssa.assistant.core.app.AppPorts
import org.ssa.assistant.core.app.BufferedStt
import org.ssa.assistant.core.app.CaptureBuffer
import org.ssa.assistant.core.app.ExportJob
import org.ssa.assistant.core.app.PlatformServices
import org.ssa.assistant.core.app.SessionGate
import org.ssa.assistant.core.app.Summary
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.model.Transcriber
import org.ssa.assistant.core.pdf.FormVersions
import org.ssa.assistant.core.schema.Schema
import org.ssa.assistant.core.schema.SchemaLoader
import org.ssa.assistant.core.store.SessionStore
import org.ssa.assistant.core.turn.TurnController
import org.ssa.assistant.pdf.PdfBoxPdfReadPort
import org.ssa.assistant.pdf.TemplateLoader
import org.ssa.assistant.ui.UiActions

/**
 * What only the activity can do: ask for the microphone, show the Save
 * dialog, post an announcement on its window, and hold the screen awake.
 * Attached in `onCreate`, detached in `onDestroy`; the [ShellViewModel]
 * outlives both.
 */
interface ShellHost {
    fun requestMicrophone()
    fun saveDocument(fileName: String)
    fun announce(text: String)
    fun setKeepScreenOn(on: Boolean)
}

/**
 * The Android shell's wiring, the twin of `IosBridge` in
 * `android/ui/src/iosMain/.../MainViewController.kt` (mirror plan, the English
 * pilot's block A). Everything that decides something is `core`'s: this class
 * builds the production ports ([AppPorts], [SessionStore], [SessionGate],
 * [ExportJob], Whisper) from the Android adapters, and bumps the UI revision
 * on every state change.
 *
 * A [androidx.lifecycle.ViewModel], so a rotation or a theme change does not
 * restart the interview. Every answer is saved, under the user's PIN or else
 * the Keystore device key, and going to the background saves too, so process
 * death loses nothing. Resume stays behind Setup's Resume button.
 */
class ShellViewModel(application: Application) : AndroidViewModel(application), UiActions {

    private val app: Application = application
    private val schema: Schema = SchemaLoader.load()
    private val i18n = I18n(schema)
    private val scope = viewModelScope
    private val buffer = CaptureBuffer()
    private val speech = AndroidSpeech(application)
    private val audio = AndroidAudio(
        speech = speech,
        buffer = buffer,
        hasPermission = {
            ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        },
        requestPermission = { wait -> askForMicrophone(wait) },
        scope = scope,
    )
    private val files = NoBackupFileStore(application.noBackupFilesDir)
    private val store = SessionStore(schema, AndroidCrypto(), files) { clockMs() / 1000.0 }
    private val gate = SessionGate(schema, store, i18n)
    private val transcriber: Transcriber = LazyTranscriber { WhisperAssets.transcriber(app) }
    private val stt = BufferedStt(buffer, transcriber)
    private val timers = AndroidTimers(scope)
    private val templates = TemplateLoader(application)

    private val revision = mutableStateOf(0)
    private val backs = mutableStateOf(0)
    private val exportedState = mutableStateOf<List<ExportJob.Ready>>(emptyList())
    private val failedState = mutableStateOf<List<ExportJob.Failed>>(emptyList())

    /** The activity, while one is attached. */
    var host: ShellHost? = null

    /** The file the Save dialog is open for; its bytes stay in memory only. */
    private var pendingSave: ExportJob.Ready? = null

    /** A hands-free capture waiting for the microphone dialog's answer. */
    private var micAnswer: CompletableDeferred<Boolean>? = null

    override val stateRevision: State<Int> get() = revision
    override val backRequests: State<Int> get() = backs
    override val exported: State<List<ExportJob.Ready>> get() = exportedState
    override val exportFailed: State<List<ExportJob.Failed>> get() = failedState

    /** Called by the activity's Back callback; UiRoot decides what the press means. */
    fun requestBack() {
        backs.value = backs.value + 1
    }

    override fun keepAwake(on: Boolean) {
        host?.setKeepScreenOn(on)
    }

    override fun savedSessionProtection(): String? = store.savedProtection()

    override fun deviceKeyAvailable(): Boolean = store.deviceKeySupported()

    private fun clockMs(): Long = System.currentTimeMillis()

    private val platform: PlatformServices = object : PlatformServices {
        override val store: TurnController.StorePort get() = this@ShellViewModel.store
        override val speech: TurnController.SpeechPort get() = this@ShellViewModel.speech
        override val audio: TurnController.AudioPort get() = this@ShellViewModel.audio
        override val stt: TurnController.SttPort get() = this@ShellViewModel.stt
        override val timers: TurnController.TimersPort get() = this@ShellViewModel.timers
        override val clock: () -> Long = { clockMs() }
        override fun localDate(epochMs: Long): CivilDate = localDateAt(epochMs)
        override val announce: (String, Boolean) -> Unit = { text, _ -> host?.announce(text) }
        override val onState: (Json.Obj) -> Unit = { revision.value = revision.value + 1 }
        override val onExport: suspend (List<String>, Json.Obj, LanguageSettings) -> Unit =
            { forms, answers, languages -> export(forms, answers, languages) }
        override val onReadBack: suspend (Json.Obj) -> Unit = { answers ->
            val lang = controller.state().languages.output
            // Not masked: the user asked to hear their own answers (src/summary.js).
            speech.speak(Summary.summaryText(schema, answers, lang, i18n), interrupt = true, lang = lang)
        }
    }

    val controller: AppController =
        AppController(schema, TurnController(AppPorts(schema, platform), schema))

    private suspend fun export(forms: List<String>, answers: Json.Obj, languages: LanguageSettings) {
        val job = ExportJob(
            schema = schema,
            today = localDateAt(clockMs()),
            i18n = i18n,
            templateFor = { formId -> templateBytes(formId) },
            documentFill = PdfBoxDocumentFill(),
            read = PdfBoxPdfReadPort,
        )
        val outcome = job.export(
            forms = forms,
            answers = answers,
            overlay = FormVersions.Overlay(),
            lang = languages.fill,
        )
        exportedState.value = outcome.ready
        failedState.value = outcome.failed
        // Core speaks `downloaded` after this returns, or `pdf_failed` when it
        // throws: an export that produced nothing is a failure.
        if (outcome.ready.isEmpty()) throw IllegalStateException("no form could be exported")
    }

    /** The pinned template, checked against `forms/SHA256SUMS` by [TemplateLoader]. */
    private fun templateBytes(formId: String): ByteArray {
        val spec = schema.formSpecs[formId] ?: throw IllegalArgumentException("unknown form $formId")
        return templates.bytes(spec.template)
    }

    override fun openSession(
        resume: Boolean,
        pin: String,
        onProgress: (String) -> Unit,
        done: (TurnController.SavedSession?, String?) -> Unit,
    ) {
        scope.launch {
            // PBKDF2 at 600,000 rounds takes a moment, so the gate runs off the
            // main thread, as on iOS. Progress and the result come back to it.
            val outcome: Result<TurnController.SavedSession?> = withContext(Dispatchers.Default) {
                try {
                    Result.success(
                        gate.open(
                            resume = resume,
                            pin = pin,
                            onProgress = { text -> scope.launch { onProgress(text) } },
                        ).saved,
                    )
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            outcome.fold(
                onSuccess = { done(it, null) },
                onFailure = { done(null, SessionGate.messageFor(it, i18n)) },
            )
        }
    }

    /**
     * Save one finished PDF. The Export screen's button says "Save or share";
     * on Android this opens the system Save dialog (SAF `CreateDocument`).
     * Sharing through an in-memory provider is not built yet.
     */
    override fun share(file: ExportJob.Ready) {
        val activity = host ?: return
        pendingSave = file
        activity.saveDocument(file.fileName)
    }

    /** The Save dialog's answer: write the pending file to [output], or forget it. */
    fun finishSave(output: java.io.OutputStream?) {
        val file = pendingSave ?: return
        pendingSave = null
        if (output == null) return
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    output.use { it.write(file.bytes) }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            host?.announce(i18n.translate(if (saved) "Saved." else "The file could not be saved.", "en"))
        }
    }

    override fun eraseEverything() {
        store.clearState()
        store.forgetKey()
        store.forgetDeviceKey()
        exportedState.value = emptyList()
        failedState.value = emptyList()
        pendingSave = null
        revision.value = revision.value + 1
    }

    override fun savedSessionAt(): Double? = store.savedSessionInfo()

    /** `onStop`: save, close the microphone and go quiet. Also fired by the Save picker. */
    fun appBackgrounded() {
        scope.launch { controller.onBackground() }
    }

    /**
     * `onStart`: say where the user is when they were away a while. `onForeground`
     * itself ignores a brief return, so the Save picker's round trip says nothing.
     */
    fun appForegrounded() {
        scope.launch { controller.onForeground() }
    }

    /**
     * Before the system's microphone dialog, which is in the phone's language,
     * say why it is about to appear (mirror plan 4.2, "Before the microphone
     * prompt"). A Talk press hears nothing; the next Talk records. A hands-free
     * capture passes [wait] and gets the dialog's answer below.
     */
    private suspend fun askForMicrophone(wait: Boolean): Boolean {
        speech.speak(
            i18n.translate(
                "To answer by voice, allow the microphone. Nothing you say leaves this phone.",
                "en",
            ),
            interrupt = true,
        )
        val host = host ?: return false
        val answer = if (wait) CompletableDeferred<Boolean>().also { micAnswer = it } else null
        host.requestMicrophone()
        return answer?.await() ?: false
    }

    /** The microphone dialog's answer. True when a hands-free capture was waiting for it. */
    fun microphoneAnswered(granted: Boolean): Boolean {
        val waiting = micAnswer ?: return false
        micAnswer = null
        waiting.complete(granted)
        return true
    }

    override fun onCleared() {
        timers.cancelAll()
        audio.cancelRecording()
        speech.shutdown()
        super.onCleared()
    }
}

/**
 * Builds the transcriber once, off the main thread, on first use (as the iOS
 * `LazyTranscriber`). A failure is retried on the next answer; `BufferedStt`
 * turns it into the catalogue's error, never a crash.
 */
class LazyTranscriber(private val build: () -> Transcriber) : Transcriber {
    private var delegate: Transcriber? = null
    private val lock = Mutex()

    override suspend fun transcribe(samples: FloatArray, lang: String): String {
        val transcriber = lock.withLock {
            delegate ?: withContext(Dispatchers.Default) { build() }.also { delegate = it }
        }
        return transcriber.transcribe(samples, lang)
    }
}
