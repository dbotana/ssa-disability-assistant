package org.ssa.assistant.app

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import org.ssa.assistant.core.turn.TurnController

/**
 * `TurnController.SpeechPort` over Android's [TextToSpeech] (mirror plan,
 * Step 5: "Read-back voice, English: TextToSpeech, offline voices only").
 *
 * Only a voice that needs no network is used: [configure] picks an installed
 * English voice whose `isNetworkConnectionRequired` is false. If the phone has
 * none, nothing is spoken and every [speak] returns at once; the words are
 * still on screen and TalkBack still reads them. The TTS engine is a separate
 * app (usually Google's), so this is the one place text leaves this process;
 * an offline voice keeps it on the phone.
 *
 * English only (the pilot, D15): `lang` is not used to pick a voice yet.
 *
 * Each [speak] suspends until its utterance has finished, been stopped by a
 * later `interrupt`, or failed, as `IosSpeechPort` does over
 * `AVSpeechSynthesizer`.
 */
class AndroidSpeech(context: Context) : TurnController.SpeechPort {

    private val ready = CompletableDeferred<Boolean>()
    private val waiting = ConcurrentHashMap<String, CancellableContinuation<Unit>>()
    private var next = 0
    private val tts: TextToSpeech
    private val main = Handler(Looper.getMainLooper())

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready.complete(status == TextToSpeech.SUCCESS && configure())
        }
        // The engine reports progress on one of its binder threads. Resuming the
        // waiting `speak` there runs the core code after it, and whatever it
        // changes on screen, off the main thread: a coroutine context that does
        // not dispatch (the Compose test rule's) carries on in the thread that
        // resumed it, and the Recomposer then refuses the snapshot change from a
        // second thread. So every completion is handed to the main thread first.
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finishOnMain(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finishOnMain(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finishOnMain(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finishOnMain(utteranceId)
        })
    }

    /** True once a usable offline voice is set; false when there is none. */
    suspend fun isAvailable(): Boolean = ready.await()

    override suspend fun speak(text: String, interrupt: Boolean, lang: String) {
        if (!ready.await() || text.isBlank()) return
        val id = "u${next++}"
        suspendCancellableCoroutine<Unit> { cont ->
            waiting[id] = cont
            cont.invokeOnCancellation { waiting.remove(id) }
            val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (tts.speak(text, mode, Bundle(), id) != TextToSpeech.SUCCESS) finish(id)
        }
    }

    override fun cancel() {
        if (ready.isCompleted) tts.stop()
        // stop() reports onStop for the utterance in progress, but not always
        // for those still queued; release every waiter so no turn hangs.
        for (id in waiting.keys.toList()) finish(id)
    }

    /** The voice in use, or null before setup or when there is none. For the instrumented test. */
    fun selectedVoice(): Voice? = if (ready.isCompleted) tts.voice else null

    /** True while an utterance is playing: the half-duplex rule in [AndroidAudio]. */
    fun isSpeaking(): Boolean = ready.isCompleted && tts.isSpeaking

    fun shutdown() {
        cancel()
        tts.shutdown()
    }

    private fun finishOnMain(id: String?) {
        main.post { finish(id) }
    }

    // Called directly only from the caller's own thread: `speak`'s failure path
    // and `cancel`.
    private fun finish(id: String?) {
        val cont = waiting.remove(id ?: return) ?: return
        if (cont.isActive) cont.resume(Unit)
    }

    private fun configure(): Boolean {
        val voices: Set<Voice> = try {
            tts.voices
        } catch (e: Exception) {
            null
        } ?: return false
        val offline = voices.filter { voice ->
            !voice.isNetworkConnectionRequired &&
                isEnglish(voice.locale) &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features
        }
        val best = offline.firstOrNull { isUnitedStates(it.locale) } ?: offline.firstOrNull() ?: return false
        return tts.setVoice(best) == TextToSpeech.SUCCESS
    }

    // Engines differ in how they name a voice's locale: Google's reports `en`/`US`,
    // Samsung's (`com.samsung.SMT`, the default on Galaxy phones) reports the
    // ISO-3 codes `eng`/`USA`. Compare ISO-3 codes so both match.
    private fun isEnglish(locale: java.util.Locale): Boolean =
        locale.language == "en" || runCatching { locale.isO3Language }.getOrNull() == "eng"

    private fun isUnitedStates(locale: java.util.Locale): Boolean =
        locale.country == "US" || locale.country == "USA" ||
            runCatching { locale.isO3Country }.getOrNull() == "USA"
}
