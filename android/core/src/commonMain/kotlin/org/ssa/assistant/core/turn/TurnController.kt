package org.ssa.assistant.core.turn

import org.ssa.assistant.core.store.repairWithheldList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.ssa.assistant.core.CivilDate
import org.ssa.assistant.core.I18n
import org.ssa.assistant.core.js.jsRound
import org.ssa.assistant.core.KEY_COMMANDS
import org.ssa.assistant.core.LanguageSettings
import org.ssa.assistant.core.MedicalMatch
import org.ssa.assistant.core.Option
import org.ssa.assistant.core.Phrases
import org.ssa.assistant.core.Question
import org.ssa.assistant.core.applyMatch
import org.ssa.assistant.core.applySpelling
import org.ssa.assistant.core.keptWord
import org.ssa.assistant.core.matchMedical
import org.ssa.assistant.core.parseSpelling
import org.ssa.assistant.core.spellLetters
import org.ssa.assistant.core.spellWord
import org.ssa.assistant.core.spelledValue
import org.ssa.assistant.core.engine.Engine
import org.ssa.assistant.core.js.js
import org.ssa.assistant.core.js.jsTrim
import org.ssa.assistant.core.js.test
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.asArray
import org.ssa.assistant.core.json.asObject
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.core.localCommand
import org.ssa.assistant.core.parse.Correct
import org.ssa.assistant.core.parse.Target
import org.ssa.assistant.core.parse.ParsedValue
import org.ssa.assistant.core.schema.Node
import org.ssa.assistant.core.schema.Schema
import org.ssa.assistant.core.schema.flatten
import org.ssa.assistant.core.validate.Normalized

/**
 * Port of src/turn.js: ask -> listen -> transcribe -> interpret -> confirm
 * once -> commit -> advance, as a pure state machine over injected ports.
 *
 * The turn is interpret-first: a voice answer is transcribed, gated, parsed
 * and validated, and the *parsed value* is read back once — never the raw
 * transcript and then the value. One confirmation, whatever produced the
 * value. State is a base mode plus at most one open overlay, held in nullable
 * fields exactly as turn.js holds them; the plan's sealed-state refactor
 * lands with M4-M8.
 */
class TurnController(private val ports: Ports, schema: Schema) {

    interface Ports {
        val say: Phrases
        val correct: Correct
        /** The shared catalogue and formatters the four channels read from. */
        val i18n: I18n
        val store: StorePort
        val speech: SpeechPort
        val audio: AudioPort
        val stt: SttPort
        val timers: TimersPort
        /** Milliseconds, as Date.now — every reader of the time goes through it. */
        val clock: () -> Long
        /** The local calendar date at [epochMs] of [clock], in the device's zone. */
        fun localDate(epochMs: Long): CivilDate
        val announce: (String, Boolean) -> Unit
        val onState: (Json.Obj) -> Unit
        val onExport: suspend (List<String>, Json.Obj, LanguageSettings) -> Unit
        val onReadBack: suspend (Json.Obj) -> Unit
        fun createEngine(saved: Json.Obj?, now: () -> Double): Engine
        fun parseLocal(question: Question, transcript: String, typed: Boolean, now: CivilDate, lang: String, readBack: Boolean): ParsedValue?
        fun normalize(result: ParsedValue?, question: Question): Normalized
        fun speakable(value: Any?, type: String, options: List<Option>?, lang: String): String
        fun formatTimeRemaining(seconds: Int?, lang: String): String?
    }

    interface StorePort {
        fun saveState(state: Json.Obj): Boolean
        suspend fun flush()
        fun markWithheld(fields: List<Json.Obj>)
        fun sensitiveAnswers(state: Json.Obj): List<Json.Obj>
        fun isPersisting(): Boolean
        /** How the session is kept: "pin", "device" (the phone's own key) or "none". */
        fun protection(): String = if (isPersisting()) "pin" else "none"
        fun clearState()
        fun forgetKey()
        /** After a loop item is deleted: the same repair for the carried withheld list. */
        fun repairWithheld(loopId: String, removedIndex: Int) {}
    }

    interface SpeechPort {
        suspend fun speak(text: String, interrupt: Boolean, lang: String = "en")
        fun cancel()
    }

    data class Blob(val size: Int, val text: String?)

    interface AudioPort {
        suspend fun startRecording(options: CaptureOptions)
        suspend fun stopRecording(): Blob
        fun cancelRecording()
        fun isRecording(): Boolean
        fun lastCaptureDurationMs(): Int
        fun lastCaptureHadSpeech(): Boolean
        fun lastCapturePeak(): Double
        fun releaseMic()
        fun earcon(name: String)
    }

    interface SttPort {
        suspend fun transcribe(blob: Blob): String
    }

    interface TimersPort {
        fun setTimeout(fn: suspend () -> Unit, ms: Long): String
        fun clearTimeout(id: String?)
    }

    class SttError(val kind: String) : Exception(kind)

    companion object {
        const val MIN_CAPTURE_MS = 350
        const val QUIET_PEAK = 0.05
        const val DIGIT_SILENCE_MS = 3000
        /** Whisper's window: no hands-free capture may run longer (CaptureBuffer refuses more). */
        const val MAX_CAPTURE_MS = 30_000
        /** The ordinary end-of-answer silence; digit fields use DIGIT_SILENCE_MS. */
        const val HANDSFREE_SILENCE_MS = 1_200
        const val IDLE_LOCK_MS = 15 * 60 * 1000L
        /** Coming back sooner than this says nothing: a brief step away is not a resume. */
        const val BACKGROUND_READ_MS = 5_000L

        // What a transcriber tends to emit when handed silence or room tone.
        private val FILLER_TRANSCRIPTS = setOf(
            "you", "thank you", "thanks", "thanks for watching", "thank you for watching",
            "bye", "okay", "ok", "uh", "um", "hmm", "mm", "oh", "the"
        )

        private val ACCURATE_DIGIT_TYPES = setOf("ssn", "routing", "account", "phone")

        // JS /[\p{L}\p{N}]/u: a letter or any number (Nd, Nl, No), over code
        // points. A plain Regex (not JsRegex), so supplementary characters count
        // as the one code point they are. Written as the three number
        // categories because Kotlin/Native's Regex rejects `\p{N}`.
        private val LETTER_OR_DIGIT = Regex("[\\p{L}\\p{Nd}\\p{Nl}\\p{No}]")

        /** Is this transcript empty, punctuation, or silence-filler from a quiet mic? */
        fun isEmptyTranscript(text: String?, peak: Double): Boolean {
            val s = jsTrim(text ?: "")
            if (s.isEmpty()) return true
            // Nothing but punctuation, dashes, quotes or ellipses.
            if (!LETTER_OR_DIGIT.containsMatchIn(s)) return true
            val bare = jsTrim(s.lowercase().replaceFirst(js("[.!?,\\s]+$"), ""))
            return FILLER_TRANSCRIPTS.contains(bare) && peak < QUIET_PEAK
        }
    }

    private val sensitiveTypes: Set<String> = schema.sensitiveTypes.toSet()
    private val schemaNodes: List<Node> = flatten(schema.sections)
    private val medicalTerms = schema.medicalTerms

    // -- languages ---------------------------------------------------------------
    //
    // Four channels, resolved independently (D2). `languages` is set on start;
    // until then English keeps every path exactly as it was.
    private var languages = LanguageSettings()

    /** Language settings as set on start (input, output, screen, fill). */
    fun languageSettings(): LanguageSettings = languages

    /** i18n port, as injected at construction. */
    fun i18n(): I18n = ports.i18n

    private fun screen(text: String?): String = ports.i18n.translate(text, languages.screen)
    private fun out(text: String?): String = ports.i18n.translate(text, languages.output)
    private fun msg(key: String, vars: Map<String, Any?> = emptyMap(), channel: String = "output"): String =
        ports.i18n.message(key, vars, languages.langFor(channel))
    private fun inputLang(): String = languages.input
    private fun outputLang(): String = languages.output

    private fun speakValue(value: Any?, type: String, options: List<Option>?): String =
        ports.speakable(value, type, options, outputLang())
    private fun screenValue(value: Any?, type: String, options: List<Option>?): String =
        ports.speakable(value, type, options, languages.screen)

    /** A message pair for text that is both spoken and shown (review notes). */
    private data class Note(val spoken: String, val shown: String)

    private fun pair(
        key: String,
        vars: Map<String, Any?>,
        screenVars: Map<String, Any?> = vars,
    ): Note = Note(msg(key, vars), msg(key, screenVars, "screen"))

    private fun sayPair(text: String): Note = Note(out(text), screen(text))

    /** One fixed phrase from the schema's tables, still in English. */
    private fun say(table: String, key: String): String =
        ports.say.table(table)[key] ?: throw IllegalArgumentException("no phrase $table.$key")

    private fun command(text: String?): String? = localCommand(text, inputLang(), ports.i18n)

    // -- state -----------------------------------------------------------------

    private var mode = "voice"              // voice | handsfree | text
    private var voiceDisabled = false
    private var lastInputWasText = false
    private var busy = false
    private var readbackStyle = "spoken"     // spoken | screen | off
    private var spellHintsSpoken = 0         // the first two read-backs say "say spell it"
    private var revealSensitive = false

    // The one overlay a value read-back opens, awaiting yes or no.
    // { question, value, proposal?, typed?, spelling? }, where spelling is
    // { spelled, confirm } while the user spells the answer by voice. Keeping
    // it inside `pending` means every existing `pending = null` also ends a
    // spelling.
    private var pending: Pending? = null
    private class Spelling(var spelled: String = "", var confirm: String? = null)
    private data class Pending(
        val question: Question,
        val value: Any?,
        val proposal: MedicalMatch? = null,
        val typed: Boolean = false,
        var spelling: Spelling? = null,
    )

    // Correction state. Exactly one of these is active at a time.
    private var correcting: Correction? = null
    private data class Correction(val target: Target, val question: Question, val restore: Json.Obj)
    private var choosing: List<Target>? = null
    private var choosingItem: ChoosingItem? = null
    private data class ChoosingItem(
        val loopId: String,
        val itemLabel: String,
        val candidates: List<Correct.ItemDescription>
    )
    private var confirmingDelete: ConfirmingDelete? = null
    private data class ConfirmingDelete(val loopId: String, val item: Correct.ItemDescription)
    private var adding: Adding? = null
    private data class Adding(val loopId: String, val itemLabel: String, val startCount: Int)
    private var resumeAfterPrompt = false
    private var awaitingFieldName = false

    private var withheld = mutableListOf<Json.Obj>()   // [{ id, loopId?, loopIndex?, idle? }]
    // The end-of-interview pass over skipped questions, when one is running.
    private data class Revisit(val targets: List<Target>, var index: Int = 0)
    private var revisit: Revisit? = null
    private var lastSpoken = ""
    private var lastSegments = mutableListOf<String>()
    private var lastSection: String? = null
    private var lastSpokenEstimate: String? = null
    private var idleTimer: String? = null
    private var panel = "interview"          // interview | review

    private var sectionLabel = ""
    private var statusText = ""
    private var questionTextContent = ""
    private var hintTextContent = ""
    private var reviewIntro = ""

    private var engine: Engine? = null

    private val isSensitive = { q: Question? -> sensitiveTypes.contains(q?.type) }

    // -- background --------------------------------------------------------------
    //
    // The app being away is turn behaviour, not a screen detail: nothing may be
    // spoken while the phone is in a pocket, the microphone must close, and the
    // session is saved. The shell calls onBackground()/onForeground().
    private var backgrounded = false
    private var backgroundedAt = 0L
    private var pendingNotice: String? = null
    private var captureKind: String? = null   // "handsfree" | "talk" while a capture is open
    private var speaking = 0                  // utterances of ours in progress
    private var typingHold = false            // the answer field is in use: do not listen

    // -- small helpers -----------------------------------------------------------

    /** The question whatever is on screen right now is about. */
    fun displayQuestion(): Question? =
        pending?.question ?: correcting?.question ?: engine?.current()

    fun readBackOpen(): Boolean = pending != null

    private data class FieldRef(val id: String, val loopId: String?, val loopIndex: Int?)

    private fun sameField(a: FieldRef, b: FieldRef): Boolean =
        a.id == b.id && a.loopId == b.loopId && (a.loopIndex ?: 0) == (b.loopIndex ?: 0)

    private fun fieldOf(f: Json.Obj): FieldRef = FieldRef(
        id = f["id"]?.asString() ?: "",
        loopId = f["loopId"]?.asString(),
        loopIndex = (f["loopIndex"] as? Json.Num)?.value?.toInt()
    )

    private fun fieldOf(t: Target): FieldRef = FieldRef(t.id, t.loopId, t.loopIndex)

    /** Where an answer lives, as `withheld` and the store record it: the
     *  value dropped, loopIndex defaulted to 0, exactly as fieldOf() in
     *  turn.js builds it. */
    private fun withheldShape(h: Json.Obj): Json.Obj = Json.Obj().also { o ->
        o["id"] = h["id"] ?: Json.Null
        val loopId = h["loopId"]?.asString()
        if (loopId != null) {
            o["loopId"] = h["loopId"]!!
            o["loopIndex"] = Json.Num((h["loopIndex"] as? Json.Num)?.value ?: 0.0)
        }
    }

    private fun withheldShape(f: FieldRef): Json.Obj = Json.Obj().also { o ->
        o["id"] = Json.Str(f.id)
        if (f.loopId != null) {
            o["loopId"] = Json.Str(f.loopId)
            o["loopIndex"] = Json.Num((f.loopIndex ?: 0).toDouble())
        }
    }

    private fun isAnswered(f: FieldRef): Boolean {
        val answers = engine!!.answers()
        val v = if (f.loopId != null) {
            (answers[f.loopId] as? Json.Arr)?.items?.getOrNull(f.loopIndex ?: 0)?.asObject()?.get(f.id)
        } else answers[f.id]
        return v != null && v !== Json.Null && !(v is Json.Str && v.value.isEmpty())
    }

    private fun saveSession(): Boolean =
        ports.store.saveState(engine!!.getState(correcting?.restore))

    /** Every fixed spoken line goes through here, so a backgrounded app is silent. */
    private suspend fun speakOut(text: String, interrupt: Boolean, lang: String = outputLang()) {
        if (backgrounded) return
        // Half-duplex: never record our own voice. A Talk capture is left alone,
        // so a user can still talk over the app.
        if (captureKind == "handsfree") cancelListening()
        speaking += 1
        try { ports.speech.speak(text, interrupt, lang) } finally { speaking -= 1 }
    }

    /** How the session is kept on disk: "pin", "device" (a phone's own key) or "none". */
    private fun protection(): String = ports.store.protection()

    private fun touchActivity() {
        ports.timers.clearTimeout(idleTimer)
        idleTimer = ports.timers.setTimeout({ lockSensitive() }, IDLE_LOCK_MS)
    }

    private fun isFirstFieldOfItem(q: Question?): Boolean {
        if (q?.loopId == null) return false
        val node = schemaNodes.firstOrNull { it.id == q.loopId }
        return node?.fields?.getOrNull(0)?.get("id")?.asString() == q.id
    }

    // -- the ask ------------------------------------------------------------------

    private suspend fun askCurrent(announceSection: Boolean = false, prefix: String = "") {
        val segments = showCurrent(announceSection, prefix)
        if (segments == null) { awaitFinishInterview(); return }
        awaitSpeakSegments(segments)

        resumeListening()
    }

    /**
     * Put the current question on screen and return what asking it says, or
     * null when there is no question left. Nothing is spoken or emitted here.
     *
     * From the second item of a loop on, the short prompt is what is spoken;
     * the screen always shows the full one. `full` makes a repeat, a
     * correction, the skipped pass and a withheld re-ask speak the full prompt.
     */
    private fun showCurrent(
        announceSection: Boolean = false,
        prefix: String = "",
        full: Boolean = false,
    ): List<String>? {
        pending = null
        val q = engine!!.current() ?: return null

        val segments = mutableListOf<String>()
        if (revisit != null) {
            sectionLabel = msg(
                "skipped_pass_label",
                mapOf("number" to revisit!!.index + 1, "count" to revisit!!.targets.size),
                "screen",
            )
        } else if (correcting != null) {
            sectionLabel = msg("changing_answer", mapOf("section" to screen(q.sectionTitle)), "screen")
        } else if (adding != null) {
            sectionLabel = msg(
                "adding_item",
                mapOf("item" to screen(adding!!.itemLabel), "section" to screen(q.sectionTitle)),
                "screen",
            )
        } else if (announceSection || q.section != lastSection) {
            val p = engine!!.progress()
            if (p.sectionCount != null) {
                segments.add(msg("section_of", mapOf("number" to p.sectionNumber, "count" to p.sectionCount)))
                segments.add("${out(q.sectionTitle)}.")
                sectionLabel = msg(
                    "section_label_with_count",
                    mapOf("number" to p.sectionNumber, "count" to p.sectionCount, "title" to screen(q.sectionTitle)),
                    "screen",
                )
            } else {
                segments.add("${out(q.sectionTitle)}.")
                sectionLabel = screen(q.sectionTitle)
            }
            lastSection = q.section
            val left = ports.formatTimeRemaining(p.secondsRemaining, outputLang())
            if (left != null && left != lastSpokenEstimate) {
                segments.add(msg("time_left", mapOf("time" to left)))
                lastSpokenEstimate = left
            }
        }
        if (q.warn != null && correcting == null) segments.add(out(q.warn))
        if (correcting == null && q.loopPhase == "field" && (q.itemNumber ?: 0) > 1 && isFirstFieldOfItem(q)) {
            segments.add(msg(
                "item_number",
                mapOf("item" to out(titleCase(q.itemLabel ?: "")), "number" to q.itemNumber),
            ))
        }
        // A reuse question says what it would copy, in the same voice and with
        // the same values it would write.
        val reuse = q.reuseFrom
        var shownReuse = ""
        if (!reuse?.label.isNullOrEmpty()) {
            val node = schemaNodes.firstOrNull { it.id == q.loopId }
            fun typeOf(id: String): String =
                node?.fields?.firstOrNull { it["id"]?.asString() == id }?.get("type")?.asString() ?: "text"
            fun details(format: (Any?, String, List<Option>?) -> String): String =
                reuse.values.entries
                    .filter { (_, v) -> v != null && v != "" }
                    .joinToString(", ") { (id, v) -> format(v, typeOf(id), null) }
            segments.add(msg(
                "reuse_from",
                mapOf("name" to out(reuse.label), "details" to details(::speakValue)),
            ))
            shownReuse = msg(
                "reuse_from",
                mapOf("name" to screen(reuse.label), "details" to details(::screenValue)),
                "screen",
            )
        }
        if (prefix.isNotEmpty()) segments.add(prefix)

        val useShort = !full && correcting == null && revisit == null &&
            q.loopPhase == "field" && (q.itemNumber ?: 0) > 1 && q.shortPrompt != null
        segments.add(out(if (useShort) q.shortPrompt else q.prompt))

        questionTextContent = if (shownReuse.isNotEmpty()) {
            "$shownReuse ${screen(q.prompt)}"
        } else {
            screen(q.prompt)
        }
        hintTextContent = q.hint?.let { screen(it) } ?: ""
        reviewIntro = ""
        return segments
    }

    private suspend fun awaitSpeakSegments(segments: List<String>) {
        lastSegments = segments.filter { it.isNotEmpty() }.toMutableList()
        lastSpoken = lastSegments.joinToString(" ")
        for ((i, text) in lastSegments.withIndex()) {
            speakOut(text, interrupt = i == 0, lang = outputLang())
        }
    }

    /** Where the user is, as the "where am I" command says it. */
    private fun whereLine(): String {
        val p = engine!!.progress()
        val left = ports.formatTimeRemaining(p.secondsRemaining, outputLang())
        val where = if (p.sectionCount != null)
            msg(
                "where_section",
                mapOf(
                    "number" to p.sectionNumber,
                    "count" to p.sectionCount,
                    "title" to out(p.sectionTitle),
                ),
            )
        else msg("where_start")
        return if (left != null) {
            msg("where_done_left", mapOf("where" to where, "percent" to p.percent, "time" to left))
        } else {
            msg("where_done", mapOf("where" to where, "percent" to p.percent))
        }
    }

    private fun progressText(): String {
        val p = engine!!.progress()
        val left = ports.formatTimeRemaining(p.secondsRemaining, languages.screen)
        return if (left != null) {
            msg("progress_line", mapOf("percent" to p.percent, "time" to left), "screen")
        } else {
            msg("progress_only", mapOf("percent" to p.percent), "screen")
        }
    }

    private fun resumeListening() {
        // The screen must show the new question even while the microphone is
        // about to open: a hands-free answer commits without any other emit.
        if (mode == "handsfree" && !voiceDisabled && !typingHold) queueListen()
        emit()
    }

    private fun queueListen(attempt: Int = 0) {
        if (attempt > 1200 || typingHold || voiceDisabled || mode != "handsfree") return
        ports.timers.setTimeout({
            if (typingHold || voiceDisabled || mode != "handsfree") return@setTimeout
            if (busy || speaking > 0) { queueListen(attempt + 1); return@setTimeout }
            listenHandsFree()
        }, 60)
    }

    private fun cancelListening() {
        if (ports.audio.isRecording()) ports.audio.cancelRecording()
        captureKind = null
    }

    // -- the medical dictionary offer ---------------------------------------------
    //
    // On a medication, condition, allergy or DS-diagnosis answer the transcript
    // is matched against the pinned dictionary by sound and spelling. A match is
    // offered in the read-back and never substituted: "yes" commits the
    // dictionary spelling, "no" keeps what was said. Dictionary offers are
    // English-only, because the list is English (TODO.md).

    private fun medicalOffer(q: Question, value: Any?): MedicalMatch? {
        val kind = q.medical ?: return null
        val text = value as? String ?: return null
        if (inputLang() != "en") return null
        return matchMedical(text, kind, medicalTerms)
    }

    /**
     * Open the offer read-back. It opens even when confirm-each-answer is off and
     * on a typed question without `confirm`: an offer must never be silent.
     */
    private suspend fun openOffer(q: Question, value: Any?, offer: MedicalMatch, typed: Boolean) {
        pending = Pending(q, value, offer, typed)
        speakReadBack()
    }

    /**
     * Spelling a word by voice is offered only on a medical question, only in
     * English, and only while a read-back is open (so there is a word to spell).
     */
    private fun canSpell(q: Question?): Boolean = q?.medical != null && inputLang() == "en"

    /**
     * Speak and show the open read-back: the offer when there is one, otherwise
     * the parsed value (with the kept word spelled, on a medical question). The
     * `spell_hint` goes on the end when the read-back has a word to spell.
     */
    private suspend fun speakReadBack(prefix: String? = null) {
        val p = pending ?: return
        val q = p.question
        val value = p.value
        val proposal = p.proposal
        val typed = p.typed
        val spoken: String
        if (proposal != null) {
            // Every word of the term is spelled: it is exactly what "yes" writes.
            fun vars(style: String) = mapOf(
                "heard" to proposal.heard,
                "term" to proposal.term,
                "spelled" to spellWord(proposal.term, style)
            )
            val key = if (typed) "readback_suggest_typed" else "readback_suggest"
            spoken = msg(key, vars("speech"))
            questionTextContent = msg(key, vars("screen"), "screen")
        } else {
            val word = if (q.medical != null) keptWord(value as? String) else null
            val key = when {
                typed && word != null -> "readback_typed_spelled"
                typed -> "readback_typed"
                word != null -> "readback_heard_spelled"
                else -> "readback_heard"
            }
            fun vars(style: String, format: (Any?, String, List<Option>?) -> String) = if (word != null) mapOf(
                "value" to format(value, q.type, q.options),
                "word" to word,
                "spelled" to spellWord(word, style),
            ) else mapOf("value" to format(value, q.type, q.options))
            spoken = msg(key, vars("speech", ::speakValue))
            questionTextContent = msg(key, vars("screen", ::screenValue), "screen")
        }
        val spellHint = if (canSpell(q) && (proposal != null || keptWord(value as? String) != null)) {
            msg("spell_hint")
        } else {
            null
        }
        hintTextContent = if (spellHint != null) {
            "${msg("accept_hint", emptyMap(), "screen")} ${msg("spell_hint", emptyMap(), "screen")}"
        } else {
            msg("accept_hint", emptyMap(), "screen")
        }
        // The hint is spoken on the first two read-backs that carry it; after
        // that it is shown only. The screen copy above never changes.
        var hint: String? = null
        if (spellHint != null && spellHintsSpoken < 2) {
            hint = spellHint
            spellHintsSpoken += 1
        }
        ports.announce(if (prefix != null) "$prefix $spoken" else spoken, false)
        // The screen style shows and announces the read-back but does not speak
        // it. `repeat` replays exactly what would have been said.
        if (readbackStyle == "screen" && !q.confirm) {
            lastSegments = listOfNotNull(prefix, spoken, hint).filter { it.isNotEmpty() }.toMutableList()
            lastSpoken = lastSegments.joinToString(" ")
            emit()
            resumeListening()
            return
        }
        awaitSpeakSegments(listOfNotNull(prefix, spoken, hint))
        emit()
        resumeListening()
    }

    // -- spelling a word by voice ------------------------------------------------
    //
    // Starts only from an open read-back on a medical question with English
    // input: "spell", "spell it", "spell that", "spell the word" or "letter by
    // letter". Every utterance is applied to the spelling and the whole spelling
    // so far is read back. Nothing is written until "yes" on the confirm line;
    // the spelled value then replaces the whole answer. "No", "cancel", the No
    // button, the N key and Back all discard it and re-read the original
    // read-back, where any dictionary offer is still open. While spelling,
    // "done" ends the letters and never finishes the interview.

    private suspend fun startSpelling() {
        val p = pending ?: return
        p.spelling = Spelling()
        questionTextContent = msg("spell_empty", emptyMap(), "screen")
        hintTextContent = msg("spell_start", emptyMap(), "screen")
        ports.announce(msg("spell_start"), false)
        awaitSpeakSegments(listOf(msg("spell_start")))
        resumeListening()
    }

    private suspend fun showSpelled() {
        val spelled = pending?.spelling?.spelled ?: return
        val any = spelled.trim().isNotEmpty()
        val spoken = if (any) spellLetters(spelled, "speech") else msg("spell_empty")
        questionTextContent = if (any) spellLetters(spelled, "screen") else msg("spell_empty", emptyMap(), "screen")
        hintTextContent = msg("spell_start", emptyMap(), "screen")
        ports.announce(spoken, false)
        awaitSpeakSegments(listOf(spoken))
        resumeListening()
    }

    private suspend fun finishLetters() {
        val p = pending ?: return
        val sp = p.spelling ?: return
        val value = spelledValue(sp.spelled)
        if (value == null) { showSpelled(); return }
        sp.confirm = value
        val spoken = msg("spell_confirm", mapOf("spelled" to spellLetters(value, "speech")))
        questionTextContent = msg(
            "spell_confirm",
            mapOf("spelled" to spellLetters(value, "screen")),
            "screen",
        )
        hintTextContent = msg("accept_hint", emptyMap(), "screen")
        ports.announce(spoken, false)
        awaitSpeakSegments(listOf(spoken))
        resumeListening()
    }

    private suspend fun commitSpelling() {
        val value = pending?.spelling?.confirm ?: return
        cancelListening()
        pending = null
        // No dictionary match is run again: the user confirmed exact letters.
        commit(value)
    }

    private suspend fun cancelSpelling() {
        cancelListening()
        pending?.spelling = null
        speakReadBack(msg("spell_cancelled"))
    }

    private suspend fun spellingCommand(cmd: String) {
        when (cmd) {
            "back" -> { cancelSpelling(); return }
            "spell" -> { startSpelling(); return }
            "help" -> {
                ports.announce(msg("spell_start"), false)
                awaitSpeakSegments(listOf(msg("spell_start")))
                resumeListening()
                return
            }
        }
        // `repeat` replays the last spelling line; anything else closes the
        // read-back as today.
        runCommand(cmd)
    }

    private suspend fun handleSpelling(text: String) {
        val p = pending ?: return
        val sp = p.spelling ?: return
        val ops = parseSpelling(text)
        val end = ops.firstOrNull { it.t == "done" || it.t == "cancel" }?.t
        if (sp.confirm != null) {
            val yn = parse(p.question.copy(type = "yesno", prompt = "Is that correct?"), text, readBack = true)
            if (yn?.value == true) { commitSpelling(); return }
            if (yn?.value == false || end == "cancel") { cancelSpelling(); return }
            val cmd = command(text)
            if (cmd != null) { spellingCommand(cmd); return }
            reask(out(say("REASK", "yesno")))
            return
        }
        // Control words win over commands: "done" here is not the finish command.
        if (end == null) {
            val cmd = command(text)
            if (cmd != null) { spellingCommand(cmd); return }
        }
        if (ops.isEmpty()) { reask(msg("spell_unclear")); return }
        sp.spelled = applySpelling(sp.spelled, ops)
        if (end == "cancel") { cancelSpelling(); return }
        if (end == "done") { finishLetters(); return }
        showSpelled()
    }

    // -- starting ------------------------------------------------------------------

    // A second start while the first is still under way — a double press of
    // Start or Resume while the intro is being spoken — joins the first rather
    // than running over it.
    private var starting: Job? = null

    // True from the first emit of a start until its first question has been
    // spoken. The interview screen is up by then, but it takes no input yet:
    // an answer given during the intro would race the question start() is
    // about to ask.
    private var introducing = false

    suspend fun start(opts: StartOptions = StartOptions()) {
        val inFlight = starting
        if (inFlight != null) { inFlight.join(); return }
        val job = CoroutineScope(currentCoroutineContext()).launch {
            try {
                startNow(opts)
            } finally {
                starting = null
            }
        }
        starting = job
        job.join()
    }

    data class StartOptions(
        val mode: String = "voice",
        val confirm: Boolean = true,
        /** "spoken", "screen" or "off"; absent, `confirm` means what it always did. */
        val readback: String? = null,
        val reveal: Boolean = false,
        val saved: SavedSession? = null,
        val withheldFrom: List<Json.Obj>? = null,
        val languages: LanguageSettings? = null,
    )

    data class SavedSession(val state: Json.Obj?, val withheld: List<Json.Obj>?)

    private suspend fun startNow(opts: StartOptions) {
        mode = opts.mode
        typingHold = false
        captureKind = null
        languages = (opts.languages ?: LanguageSettings()).normalize()
        // Existing callers only pass `confirm`; a scenario or the Setup screen
        // may name the style outright. Absent, the old yes/no means what it
        // always did.
        readbackStyle = if (opts.readback in listOf("spoken", "screen", "off")) {
            opts.readback!!
        } else if (opts.confirm) {
            "spoken"
        } else {
            "off"
        }
        spellHintsSpoken = 0
        revealSensitive = opts.reveal
        engine = ports.createEngine(opts.saved?.state, { ports.clock() / 1000.0 })
        // The numbers a resumed session did not save. `withheldFrom` overrides
        // the saved list only when a caller passes one: defaulting it to []
        // would throw the saved list away, and a resumed session would never
        // ask for the Social Security and bank numbers again.
        val list = opts.withheldFrom ?: opts.saved?.withheld ?: emptyList<Json.Obj>()
        withheld = list.filter { w -> !isAnswered(fieldOf(w)) }.toMutableList()
        revisit = null
        if (opts.saved != null) saveSession()
        panel = "interview"
        lastInputWasText = mode == "text"

        // A language whose speech pack is not installed keeps typed answers and
        // closes the voice lane, with an explanation (D5/decision 1). The input,
        // screen and output languages remain independent even here.
        val sttMissing = !ports.i18n.sttInstalled(languages.input) && mode != "text"
        if (sttMissing) {
            voiceDisabled = true
            mode = "text"
            lastInputWasText = true
        }

        // The interview screen goes up now, with the first question on it, and
        // not once the intro, the warnings and the question have been spoken:
        // that kept Setup on screen for over half a minute after Start. It
        // takes no input until the question has been asked (`introducing`).
        val first = showCurrent(announceSection = true)
        if (first == null) { sectionLabel = ""; questionTextContent = ""; hintTextContent = "" }
        introducing = true
        try {
            emit()
            if (sttMissing) {
                val unavailable = msg("stt_unavailable")
                ports.announce(unavailable, true)
                speakOut(unavailable, interrupt = false, lang = outputLang())
            }
            // A resumed session hears where it is instead of the long intro: the
            // user does not need the tour again, and it is a minute of speech.
            speakOut(if (opts.saved != null) whereLine() else out(introFor(mode)), interrupt = true, lang = outputLang())
            val kind = protection()
            if (kind != "pin") {
                val noPin = msg(if (kind == "device") "device_key_note" else "no_pin_warning")
                ports.announce(noPin, true)
                speakOut(noPin, interrupt = false, lang = outputLang())
            }
            if (withheld.isNotEmpty()) {
                val message = msg("withheld_warning")
                ports.announce(message, true)
                speakOut(message, interrupt = false, lang = outputLang())
            }
            touchActivity()
            if (first != null) awaitSpeakSegments(first)
        } finally {
            introducing = false
        }
        if (first != null) resumeListening() else awaitFinishInterview()
        emit()
    }

    private fun introFor(m: String): String =
        ports.say.table("INTRO")[m] ?: ports.say.table("INTRO")["voice"]!!

    // -- input: voice ----------------------------------------------------------------

    suspend fun onTalkDown(): Boolean {
        if (introducing || busy || voiceDisabled || backgrounded || ports.audio.isRecording()) return false
        // A deliberate press is activity even when the capture hears nothing.
        touchActivity()
        lastInputWasText = false
        statusText = msg("listening", emptyMap(), "screen")
        emit()
        try {
            ports.audio.startRecording(CaptureOptions())
            captureKind = "talk"
            return true
        } catch (e: Exception) {
            ports.announce(msg("microphone_unavailable"), true)
            disableVoice()
            return false
        }
    }

    suspend fun onTalkUp() {
        if (!ports.audio.isRecording()) return
        captureKind = null
        val blob = ports.audio.stopRecording()
        sendAudio(blob)
    }

    private suspend fun listenHandsFree() {
        if (introducing || busy || voiceDisabled || backgrounded || typingHold
            || mode != "handsfree" || ports.audio.isRecording()) return
        statusText = msg("listening", emptyMap(), "screen")
        emit()
        // Nobody reads out nine digits without breathing. Digit fields get a
        // silence window long enough to group them in.
        val digits = needsAccurateDigits(askedQuestion())
        try {
            ports.audio.startRecording(CaptureOptions(
                autoStop = true,
                silenceMs = if (digits) DIGIT_SILENCE_MS else HANDSFREE_SILENCE_MS,
                maxMs = MAX_CAPTURE_MS,
                onAutoStop = {
                    if (ports.audio.isRecording()) {   // a cancel won the race
                        captureKind = null
                        sendAudio(ports.audio.stopRecording())
                    }
                },
            ))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ports.announce(msg("microphone_unavailable"), true)
            disableVoice()
            return
        }
        // Opening may have waited (a permission prompt). Whatever happened meanwhile wins.
        if (typingHold || backgrounded || mode != "handsfree") { cancelListening(); return }
        if (ports.audio.isRecording()) captureKind = "handsfree"
        emit()   // the shells read isRecording() for the Talk button's state
    }

    /** The question a capture starting right now would be answering. */
    private fun askedQuestion(): Question? {
        val q = displayQuestion() ?: return null
        return pending?.let { q.copy(type = "yesno") } ?: q
    }

    suspend fun sendAudio(blob: Blob) {
        if (introducing) return
        // Four cheap filters before transcribing: nothing recorded, a bumped
        // button, or a capture of only room tone. All end the same way — ask
        // again — because the one thing that must not happen is the form
        // moving on from a question the user never answered. None of them is
        // activity: a hands-free capture that ends on silence in a quiet room
        // must let the idle lock run, or it would re-arm itself every 30 s
        // forever.
        if (blob.size < 800
            || ports.audio.lastCaptureDurationMs() < MIN_CAPTURE_MS
            || !ports.audio.lastCaptureHadSpeech()) {
            reask(out(say("REASK", "nothingHeard")))
            return
        }
        busy = true
        statusText = msg("transcribing", emptyMap(), "screen")
        emit()
        try {
            val asked = askedQuestion()
            if (asked == null) return

            val transcript = ports.stt.transcribe(blob)

            // A transcriber handed near-silence does not return nothing; it
            // returns a short plausible phrase. Reject those rather than
            // record them.
            if (isEmptyTranscript(transcript, ports.audio.lastCapturePeak())) {
                reask(out(say("REASK", "nothingHeard")))
                return
            }

            // A real capture with something audible in it: this resets the idle lock.
            touchActivity()

            // These are the fields where a misread digit does lasting damage.
            if (needsAccurateDigits(asked) && command(transcript) == null
                && !namesSomethingToDelete(transcript)
                && !digitsSurviveNormalize(asked, transcript)) {
                statusText = msg("you_said", mapOf("text" to transcript), "screen")
                emit()
                reask(out(say("REASK", "unsure")))
                return
            }

            statusText = msg("you_said", mapOf("text" to transcript), "screen")
            emit()
            handleTranscript(transcript)
        } catch (err: SttError) {
            if (err.kind == "empty") { reask(out(say("REASK", "nothingHeard"))); return }
            handleSttError(err)
        } finally {
            busy = false
        }
    }

    private val needsAccurateDigits = { q: Question? -> ACCURATE_DIGIT_TYPES.contains(q?.type) }

    private fun digitsSurviveNormalize(question: Question, transcript: String): Boolean {
        val local = parse(question, transcript) ?: return false
        // Seven digits is a phone number without its area code: let normalize()
        // ask for it by name rather than "not sure I heard that".
        if (question.type == "phone" && (local.value as? String)?.matches(js("^\\d{7}$")) == true) return true
        return !ports.normalize(local, question).needsClarification
    }

    private fun parse(
        question: Question,
        text: String,
        typed: Boolean = false,
        readBack: Boolean = false,
    ): ParsedValue? =
        ports.parseLocal(question, text, typed, parseNow(), inputLang(), readBack)

    /** The parser's "now", as JS derives it from a Date: the local date. */
    private fun parseNow(): CivilDate = ports.localDate(ports.clock())

    /**
     * Handle one answer: extract, validate, confirm once, commit.
     */
    private suspend fun handleTranscript(transcript: String) {
        // While the user spells a medical answer, every word belongs to the
        // spelling, including "done" (which is also the finish command).
        if (pending?.spelling != null) { handleSpelling(transcript); return }

        // "Which answer would you like to change?" is matched by correct.js,
        // not by the answer parser.
        if (inCorrectionPrompt()) { statusText = ""; handleFieldName(transcript); return }

        // "Remove that last provider" mid-interview is a command, not an answer.
        if (pending == null && namesSomethingToDelete(transcript)) {
            statusText = ""
            deleteMidInterview(transcript)
            return
        }

        // Navigation words are matched on the voice path too, not only when typed.
        if (pending == null) {
            val cmd = command(transcript)
            if (cmd != null) { statusText = ""; runCommand(cmd); return }
        }

        val q = pending?.question ?: engine!!.current()
        if (q == null) return

        // A confirmation read-back is a yes/no question about the value just
        // heard. Yes and no are matched first — "correct" is both a way to say
        // yes and the name of the change-an-answer command, and here it plainly
        // means the first. Otherwise a command still wins.
        if (pending != null) {
            val yn = parse(q.copy(type = "yesno", prompt = "Is that correct?"), transcript, readBack = true)
            if (yn?.value == true) { acceptReadBack(); return }
            if (yn?.value == false) { rejectReadBack(); return }
            val cmd = command(transcript)
            if (cmd != null) { statusText = ""; runCommand(cmd); return }
            reask(out(say("REASK", "yesno")))
            return
        }

        val local = parse(q, transcript)
        if (local == null) {
            reask(if (q.hint != null) "${out(say("REASK", "generic"))} ${out(q.hint)}" else out(say("REASK", "generic")))
            return
        }
        val result = ports.normalize(local, q)

        if (result.command != null) { runCommand(result.command); return }

        if (result.needsClarification || result.value == null) {
            reask(result.clarifyPrompt?.let { out(it) } ?: out(say("REASK", "generic")))
            return
        }

        // A known-sounding medical word gets its dictionary spelling offered
        // before the ordinary read-back, and offered even when confirmation is off.
        val offer = medicalOffer(q, result.value)
        if (offer != null) { openOffer(q, result.value, offer, typed = false); return }

        // One confirmation, for everything the user spoke (or for the fields
        // that demand it). The read-back speaks the parsed value, digit by
        // digit where that is how a misheard digit is caught.
        if (q.confirm || readbackStyle != "off") {
            pending = Pending(q, result.value, typed = false)
            speakReadBack()
            return
        }

        commit(result.value)
    }

    private suspend fun commit(value: Any?) {
        touchActivity()
        val asked = correcting?.question ?: engine!!.current()
        statusText = if (readbackStyle == "off" && asked != null && value != null)
            msg(
                "recorded",
                mapOf("value" to screenValue(value, asked.type, asked.options)),
                "screen",
            ) else ""
        if (correcting != null) { finishCorrection(value); return }
        engine!!.submit(value)
        saveSession()
        if (adding != null && !stillAdding()) { finishAddition(); return }
        askCurrent()
    }

    private fun stillAdding(): Boolean {
        val a = adding ?: return false
        return engine!!.current()?.loopId == a.loopId
    }

    private suspend fun reask(message: String) {
        val q = engine!!.current()
        val hint = if (q?.hint != null) " ${out(q.hint)}" else ""
        ports.announce(message + hint, true)
        speakOut(message + hint, interrupt = false, lang = outputLang())
        resumeListening()
    }

    suspend fun acceptReadBack() {
        if (!readBackOpen()) return
        val sp = pending!!.spelling
        if (sp != null) {
            if (sp.confirm != null) commitSpelling() else finishLetters()
            return
        }
        cancelListening()
        val p = pending!!
        pending = null
        commit(if (p.proposal != null) applyMatch(p.value as String, p.proposal) else p.value)
    }

    suspend fun rejectReadBack() {
        if (!readBackOpen()) return
        if (pending!!.spelling != null) { cancelSpelling(); return }
        cancelListening()
        val p = pending!!
        if (p.proposal != null) {
            // "Keep what was said if the user says no" (TODO.md): the answer is
            // kept, not re-asked, and the user is told how to fix it later.
            pending = null
            val kept = msg("readback_kept_heard", mapOf("value" to speakValue(p.value, "text", null)))
            ports.announce(kept, true)
            speakOut(kept, interrupt = false, lang = outputLang())
            commit(p.value)
            return
        }
        val q = p.question
        pending = null
        // The same question reopens without its prompt being read again. The
        // user heard it a moment ago and is only fixing what was heard.
        questionTextContent = screen(q.prompt)
        hintTextContent = q.hint?.let { screen(it) } ?: ""
        ports.announce(out(ports.say.text("ANSWER_AGAIN")), true)
        awaitSpeakSegments(listOf(out(ports.say.text("ANSWER_AGAIN"))))
        lastSegments = mutableListOf(out(q.prompt))
        lastSpoken = out(q.prompt)
        resumeListening()
    }

    // -- input: typing -----------------------------------------------------------------

    /** The answer field got focus or a key: drop an open capture, listen no more. */
    fun onTypingStarted() {
        if (engine == null || panel != "interview" || typingHold) return
        typingHold = true
        if (ports.audio.isRecording()) {
            cancelListening()
            statusText = msg("cancelled", emptyMap(), "screen")
        }
        emit()
    }

    /** The field was left empty: listening may come back. */
    fun onTypingEnded() {
        if (!typingHold) return
        typingHold = false
        resumeListening()
    }

    suspend fun submitTyped(text: String?) {
        val t = jsTrim(text ?: "")
        if (t.isEmpty() || introducing) return
        typingHold = false
        cancelListening()
        lastInputWasText = true
        busy = true
        try {
            if (pending != null) {
                if (pending!!.spelling != null) { handleSpelling(t); return }
                val yn = parse(pending!!.question.copy(type = "yesno", prompt = "Is that correct?"), t, readBack = true)
                if (yn?.value == true) { acceptReadBack(); return }
                if (yn?.value == false) { rejectReadBack(); return }
                // As on the spoken path: a command still wins over the read-back.
                val cmd = command(t)
                if (cmd != null) { runCommand(cmd); return }
                reask(out(say("REASK", "yesno")))
                return
            }

            // While naming a field to correct, the words are a field name, not
            // a navigation command.
            if (inCorrectionPrompt()) { handleFieldName(t); return }

            handleTypedDirect(t)
        } finally {
            busy = false
        }
    }

    /** A typed answer: parsed locally, or taken as written for free text. */
    private suspend fun handleTypedDirect(text: String) {
        if (pending?.spelling != null) { handleSpelling(text); return }

        val cmd = command(text)
        if (cmd != null) { runCommand(cmd); return }

        if (pending == null && namesSomethingToDelete(text)) {
            deleteMidInterview(text)
            return
        }

        val q = pending?.question ?: engine!!.current()
        if (q == null) return

        if (pending != null) {
            val yn = parse(q.copy(type = "yesno", prompt = "Is that correct?"), text, readBack = true)
            if (yn?.value == true) { acceptReadBack(); return }
            if (yn?.value == false) { rejectReadBack(); return }
            reask(out(say("REASK", "yesno")))
            return
        }

        // Through the local parser first, the same way a spoken answer goes.
        // Free text is the exception: `typed` keeps it exactly as written.
        val local = parse(q, text, typed = true)
        val result = ports.normalize(
            local ?: ParsedValue(text, 1.0),
            q
        )
        if (result.command != null) { runCommand(result.command); return }
        if (result.needsClarification || result.value == null) {
            reask(result.clarifyPrompt?.let { out(it) } ?: out(say("REASK", "notRight")))
            return
        }
        val offer = medicalOffer(q, result.value)
        if (offer != null) { openOffer(q, result.value, offer, typed = true); return }
        if (q.confirm) {
            pending = Pending(q, result.value, typed = true)
            speakReadBack()
            return
        }
        commit(result.value)
    }

    // -- commands -----------------------------------------------------------------

    private val KEEPS_CORRECTION = setOf("repeat", "help", "where", "readback", "save_quit")

    suspend fun runCommand(cmd: String) {
        if (introducing) return
        if (cmd == "repeat" && readBackOpen()) {
            ports.announce(lastSpoken, false)
            awaitSpeakSegments(if (lastSegments.isNotEmpty()) lastSegments else listOf(lastSpoken))
            resumeListening()
            return
        }

        if (cmd == "spell") {
            if (pending != null && canSpell(pending!!.question)) startSpelling()
            else reask(msg("spell_not_here"))
            return
        }

        pending = null

        val r = revisit
        if (r != null) {
            when {
                cmd == "skip" -> { advanceRevisit(); return }
                cmd == "back" -> { askRevisit(maxOf(0, r.index - 1)); return }
                cmd == "finish" -> { revisit = null; clearCorrectionState(); goToReview(); return }
                !KEEPS_CORRECTION.contains(cmd) -> revisit = null
            }
        }

        if (correcting != null && (cmd == "back" || cmd == "skip")) {
            returnToReview(sayPair(ports.say.text("UNCHANGED")))
            return
        }
        if ((correcting != null || inCorrectionPrompt()) && !KEEPS_CORRECTION.contains(cmd)) {
            clearCorrectionState()
        }

        when (cmd) {
            "repeat" -> {
                // A short prompt is a convenience for a question asked a moment
                // ago; "repeat that" gets the full one. Only when that short
                // prompt is what was said last: over "which answer?" or Review,
                // the question under the cursor is not the one being asked, and
                // repeat replays what was said instead, as it did before short
                // prompts.
                val q = engine!!.current()
                val usedShort = q != null && correcting == null && revisit == null && !inCorrectionPrompt() &&
                    q.loopPhase == "field" && (q.itemNumber ?: 0) > 1 && q.shortPrompt != null &&
                    lastSpoken.endsWith(out(q.shortPrompt))
                if (usedShort) {
                    val segments = showCurrent(full = true) ?: emptyList()
                    ports.announce(segments.joinToString(" "), false)
                    awaitSpeakSegments(segments)
                } else {
                    ports.announce(lastSpoken, false)
                    awaitSpeakSegments(if (lastSegments.isNotEmpty()) lastSegments else listOf(lastSpoken))
                }
                if (mode == "handsfree") queueListen()
            }
            "back" -> {
                panel = "interview"
                engine!!.back()
                saveSession()
                if (adding != null && !stillAdding()) { finishAddition(); return }
                askCurrent(prefix = out(ports.say.text("GOING_BACK")))
            }
            "skip" -> {
                engine!!.skip()
                saveSession()
                if (adding != null && !stillAdding()) { finishAddition(); return }
                askCurrent()
            }
            "where" -> {
                val message = whereLine()
                ports.announce(message, true)
                speakOut(message, interrupt = false, lang = outputLang())
                if (mode == "handsfree") queueListen()
            }
            "readback" -> {
                ports.onReadBack(engine!!.answers())
                if (mode == "handsfree") queueListen()
            }
            "correct" -> askWhichField()
            "save_quit" -> {
                saveAndQuit()
            }
            "restart" -> {
                engine!!.reset()
                ports.store.clearState()
                withheld = mutableListOf()
                revisit = null
                speakOut(out(ports.say.text("STARTING_OVER")), interrupt = false, lang = outputLang())
                askCurrent(announceSection = true)
            }
            "clear_data" -> clearEverything()
            "finish" -> awaitFinishInterview()
            "help" -> {
                speakOut(out(ports.say.text("HELP")), interrupt = false, lang = outputLang())
                if (mode == "handsfree") queueListen()
            }
        }
    }

    /**
     * Save and leave. Called by the `save_quit` command and straight from the
     * UI's Save and quit dialog, which is what lets it work during the intro:
     * runCommand() takes no input until the first question has been asked.
     * Returns whether anything was saved.
     */
    suspend fun saveAndQuit(): Boolean {
        cancelListening()
        if (introducing || busy) ports.speech.cancel()
        if (saveSession()) {
            ports.store.flush()
            speakOut(out(ports.say.text("SAVED")), interrupt = false, lang = outputLang())
            statusText = msg(if (protection() == "device") "device_key_note" else "saved_ok", emptyMap(), "screen")
            emit()
            return true
        }
        val message = msg("nothing_saved")
        statusText = msg("nothing_saved", emptyMap(), "screen")
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        return false
    }

    // -- correction flow --------------------------------------------------------

    private fun inCorrectionPrompt(): Boolean =
        awaitingFieldName || choosingItem != null || confirmingDelete != null

    private fun clearCorrectionState() {
        correcting?.let { engine?.restoreCursor(it.restore) }
        correcting = null
        adding = null
        choosing = null
        choosingItem = null
        confirmingDelete = null
        awaitingFieldName = false
        resumeAfterPrompt = false
        pending = null
    }

    suspend fun askWhichField() {
        clearCorrectionState()
        awaitingFieldName = true

        sectionLabel = msg("change_answer_label", emptyMap(), "screen")
        val message = out(ports.say.text("WHICH_FIELD"))
        questionTextContent = msg("which_answer", emptyMap(), "screen")
        hintTextContent = msg("which_answer_hint", emptyMap(), "screen")
        lastSpoken = message
        ports.announce(message, false)
        speakOut(message, interrupt = false, lang = outputLang())
        emit()
        resumeListening()
    }

    /** The user named a field (or answered a disambiguation question). */
    private suspend fun handleFieldName(text: String) {
        if (confirmingDelete != null) {
            handleDeleteConfirmation(text)
            return
        }

        if (js("^(never ?mind|cancel|nothing|stop|go back|back|done|no)\\b", true).test(jsTrim(text))) {
            returnToReview(pair("no_changes", emptyMap()))
            return
        }

        // Answering "which one did you want to delete?"
        if (choosingItem != null) {
            val picked = pickItem(text, choosingItem!!.candidates)
            if (picked == null) {
                sayAndListen(msg("did_not_catch_options", mapOf("options" to itemOptions(choosingItem!!))))
                return
            }
            val loopId = choosingItem!!.loopId
            choosingItem = null
            confirmDelete(loopId, picked)
            return
        }

        // Answering "did you mean A or B?"
        if (choosing != null) {
            val picked = ports.correct.resolveChoice(text, choosing, inputLang())
            if (picked == null) {
                sayAndListen(msg(
                    "did_not_catch_options",
                    mapOf("options" to optionsSentence(choosing!!)),
                ))
                return
            }
            choosing = null
            beginCorrection(picked)
            return
        }

        // "Remove that last provider" deletes a whole item; "change the
        // provider's phone" edits one field.
        if (ports.correct.isDeletionPhrase(text)) { beginDeletion(text); return }

        // "Add another condition" grows the list.
        if (ports.correct.isAdditionPhrase(text)) {
            val add = ports.correct.resolveAddition(text, engine!!.answers())
            if (add !is Correct.AdditionResult.None) { beginAddition(add); return }
        }

        val result = ports.correct.resolveTarget(text, engine!!.answers(), inputLang())

        if (result is Correct.Resolution.Ok) { beginCorrection(result.target); return }

        if (result is Correct.Resolution.Ambiguous) {
            choosing = result.candidates
            sayAndListen(msg("did_you_mean", mapOf("list" to optionsList(result.candidates))))
            return
        }

        sayAndListen(msg("not_found_answer"))
    }

    private fun optionsList(candidates: List<Target>): String =
        candidates.mapIndexed { i, c -> "${i + 1}. ${out(ports.correct.describeTarget(c))}" }.joinToString(". ")

    private fun optionsSentence(candidates: List<Target>): String =
        msg("did_you_mean", mapOf("list" to optionsList(candidates)))

    // -- adding a loop entry ------------------------------------------------------

    private suspend fun beginAddition(add: Correct.AdditionResult) {
        when (add) {
            is Correct.AdditionResult.Ambiguous -> {
                val names = add.candidates.map { out(it.second) }
                sayAndListen(msg("add_ambiguous", mapOf("names" to names.joinToString(", or a "))))
                return
            }
            is Correct.AdditionResult.Full -> {
                sayAndListen(msg("add_full", mapOf("item" to out(add.itemLabel))))
                return
            }
            is Correct.AdditionResult.None -> return
            is Correct.AdditionResult.Ok -> {
                val loopId = add.loopId
                val itemLabel = add.itemLabel
                val nextNumber = add.nextNumber
                if (engine!!.jumpTo(loopId) == null) {
                    sayAndListen(msg("add_open_failed"))
                    return
                }
                val q = engine!!.submit(true)
                if (q == null || q.loopId != loopId || q.loopPhase != "field") {
                    sayAndListen(msg("add_start_failed", mapOf("item" to out(itemLabel))))
                    return
                }

                awaitingFieldName = false
                choosing = null
                adding = Adding(loopId, itemLabel, startCount = nextNumber - 1)
                saveSession()

                if ((q.itemNumber ?: 0) > 1) {
                    askCurrent()
                } else {
                    askCurrent(prefix = msg("adding_new", mapOf("item" to out(itemLabel))))
                }
            }
        }
    }

    private suspend fun finishAddition() {
        val a = adding!!
        val loopId = a.loopId
        val itemLabel = a.itemLabel
        val startCount = a.startCount
        val added = ((engine!!.answers()[loopId] as? Json.Arr)?.items?.size ?: 0) - startCount
        adding = null
        saveSession()
        val number = startCount + 1
        val addedNote = when {
            added == 1 -> pair(
                "added_one",
                mapOf("item" to out(itemLabel), "number" to number),
                mapOf("item" to screen(itemLabel), "number" to number),
            )
            added > 1 -> pair("added_many", mapOf("count" to added))
            else -> pair(
                "added_none",
                mapOf("item" to out(itemLabel)),
                mapOf("item" to screen(itemLabel)),
            )
        }
        returnToReview(addedNote)
    }

    // -- deleting a loop entry -------------------------------------------------------

    private fun namesSomethingToDelete(text: String): Boolean {
        if (!ports.correct.isDeletionPhrase(text)) return false
        return ports.correct.resolveDeletion(text, engine!!.answers()) !is Correct.DeletionResult.None
    }

    private suspend fun deleteMidInterview(text: String) {
        if (correcting != null) clearCorrectionState()
        resumeAfterPrompt = true
        beginDeletion(text)
    }

    private suspend fun beginDeletion(text: String) {
        val r = ports.correct.resolveDeletion(text, engine!!.answers())

        when (r) {
            is Correct.DeletionResult.Ok -> {
                val item = Correct.ItemDescription(r.loopIndex, r.number, r.itemLabel, r.title)
                confirmDelete(r.loopId, item)
                return
            }
            is Correct.DeletionResult.Empty -> {
                sayAndListen(msg("no_item_to_remove", mapOf("item" to out(r.itemLabel))))
                return
            }
            is Correct.DeletionResult.Ambiguous -> {
                choosingItem = ChoosingItem(r.loopId, r.itemLabel, r.candidates)
                sayAndListen(msg(
                    "which_item_remove",
                    mapOf("item" to out(r.itemLabel), "options" to itemOptions(choosingItem!!)),
                ))
                return
            }
            is Correct.DeletionResult.None -> {}
        }

        sayAndListen(msg("could_not_tell_remove"))
    }

    private fun itemOptions(c: ChoosingItem): String {
        val list = c.candidates.map { out(ports.correct.describeItem(it)) }.joinToString(". ")
        return msg("say_number_or_name", mapOf("list" to list))
    }

    private fun pickItem(text: String, candidates: List<Correct.ItemDescription>): Correct.ItemDescription? {
        val targets = candidates.map { c ->
            Target(
                id = "__item_${c.index}",
                type = "text",
                options = null,
                prompt = "${c.itemLabel} ${c.number}",
                label = c.title ?: "${c.itemLabel} ${c.number}",
                section = "",
                sectionTitle = ""
            )
        }
        val picked = ports.correct.resolveChoice(text, targets) ?: return null
        val index = targets.indexOf(picked)
        return if (index >= 0) candidates.getOrNull(index) else null
    }

    private suspend fun confirmDelete(loopId: String, item: Correct.ItemDescription) {
        choosingItem = null
        confirmingDelete = ConfirmingDelete(loopId, item)

        val what = out(ports.correct.describeItem(item))
        val shownWhat = screen(ports.correct.describeItem(item))
        val message = msg("remove_confirm", mapOf("what" to what, "item" to out(item.itemLabel)))
        questionTextContent = msg("remove_question", mapOf("what" to shownWhat), "screen")
        hintTextContent = msg("remove_hint", emptyMap(), "screen")
        sayAndListen(message)
    }

    private suspend fun handleDeleteConfirmation(text: String) {
        val s = jsTrim(text)
        val yn = parse(Question(id = "", prompt = "Is that correct?", type = "yesno"), text)
        val yes = yn?.value == true ||
            js("^(y|yes|yeah|yep|correct|right|do it|remove it|delete it)\\b", true).test(s)
        val no = yn?.value == false ||
            js("^(n|no|nope|nah|keep it|cancel|never ?mind|stop)\\b", true).test(s)

        if (!yes && !no) {
            sayAndListen(msg("keep_or_remove"))
            return
        }

        val c = confirmingDelete!!
        confirmingDelete = null

        if (no) {
            returnToReview(pair(
                "kept_item",
                mapOf("what" to out(ports.correct.describeItem(c.item))),
                mapOf("what" to screen(ports.correct.describeItem(c.item))),
            ))
            return
        }

        val removed = engine!!.removeItem(c.loopId, c.item.index)
        if (removed) {
            // The withheld list records loop fields by position; deleting an
            // item renumbers the ones after it. Drop the removed item's
            // entries and shift the rest, here and in the store's carried
            // list, exactly as turn.js does (TODO.md, Known quirks).
            withheld = repairWithheldList(withheld, c.loopId, c.item.index).toMutableList()
            ports.store.repairWithheld(c.loopId, c.item.index)
        }

        saveSession()
        returnToReview(
            if (removed) pair(
                "removed_item",
                mapOf("what" to out(ports.correct.describeItem(c.item))),
                mapOf("what" to screen(ports.correct.describeItem(c.item))),
            )
            else pair("remove_failed", emptyMap())
        )
    }

    // -- correcting an answer ---------------------------------------------------------

    private suspend fun beginCorrection(target: Target) {
        val restore = engine!!.cursorSnapshot()
        val q = engine!!.jumpTo(target.id, target.loopIndex ?: 0, target.loopId)
        if (q == null) {
            sayAndListen(msg("could_not_open_answer"))
            return
        }

        awaitingFieldName = false
        correcting = Correction(target, q, restore)
        pending = null

        val current = target.value
        val what = out(ports.correct.describeTarget(target))
        val heard = if (current == null || current == "")
            msg("target_blank", mapOf("what" to what))
        else msg(
            "target_current",
            mapOf("what" to what, "value" to speakValue(current, target.type, target.options)),
        )

        askCurrent(prefix = msg("what_instead", mapOf("heard" to heard)))
    }

    private suspend fun finishCorrection(value: Any?) {
        val c = correcting!!
        val t = c.target
        val restore = c.restore
        val gapBefore = engine!!.firstGap()
        val ok = engine!!.setAnswer(t.id, value, t.loopId, t.loopIndex ?: 0)
        engine!!.restoreCursor(restore)
        engine!!.settleCursor()
        correcting = null
        pending = null

        if (ok && t.id == "forms" && t.loopId == null) {
            val next = engine!!.rewalk()
            saveSession()
            if (next != null) {
                clearCorrectionState()
                speakOut(
                    out(ports.say.text("FORMS_CHANGED")),
                    interrupt = false,
                    lang = outputLang(),
                )
                askCurrent(announceSection = true)
                return
            }
        }

        // A changed answer that opens questions nobody has answered yet: ask
        // them now, rather than returning to Review with a blank behind the
        // user that the forward walk will never reach again.
        if (ok && t.id != "forms" && engine!!.firstGap() < gapBefore) {
            val next = engine!!.rewalk()
            saveSession()
            if (next != null) {
                revisit = null
                clearCorrectionState()
                panel = "interview"
                askCurrent(announceSection = true, prefix = msg("branch_opened"))
                return
            }
        }

        saveSession()

        val what = out(ports.correct.describeTarget(t))
        val spokenValue = speakValue(value, t.type, t.options)
        val shownValue = screenValue(value, t.type, t.options)
        returnToReview(
            if (ok) pair(
                "now_value",
                mapOf("what" to titleCase(what), "value" to spokenValue),
                mapOf("what" to titleCase(screen(ports.correct.describeTarget(t))), "value" to shownValue),
            ) else pair("change_failed", emptyMap()),
            about = t
        )
    }

    private suspend fun returnToReview(note: String, about: Target? = null) =
        returnToReview(Note(note, note), about)

    private suspend fun returnToReview(note: Note, about: Target? = null) {
        if (revisit != null) { advanceRevisit(); return }
        val spokenNote = note.spoken
        val screenNote = note.shown

        if (resumeAfterPrompt) {
            clearCorrectionState()
            saveSession()
            askCurrent(prefix = msg("back_to_question", mapOf("note" to spokenNote)))
            return
        }
        if (askNextWithheld(spokenNote)) return

        clearCorrectionState()
        panel = "review"

        val missing = engine!!.missingRequired()
        val tailKey = if (missing.size == 1) "missing_tail_one" else "missing_tail_many"
        val tail = if (missing.isNotEmpty()) msg(tailKey, mapOf("count" to missing.size)) else ""
        val shownTail = if (missing.isNotEmpty())
            msg(tailKey, mapOf("count" to missing.size), "screen") else ""
        val message = msg("review_note", mapOf("note" to spokenNote, "tail" to tail))
        reviewIntro = msg("review_note", mapOf("note" to screenNote, "tail" to shownTail), "screen")
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        emit(focus = "fix")
    }

    private suspend fun sayAndListen(message: String) {
        lastSpoken = message
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        resumeListening()
    }

    // -- finishing ---------------------------------------------------------------------

    suspend fun finishInterview() = awaitFinishInterview()

    /** Key a buildTargets()/skippedTargets() entry by its field and location. */
    private fun keyOf(id: String, loopId: String?, loopIndex: Int?): String =
        "${loopId ?: ""}\u0000${loopIndex ?: 0}\u0000$id"

    private fun keyOf(t: Target): String = keyOf(t.id, t.loopId, t.loopIndex)

    /**
     * The skipped questions still blank, in schema order, as full correction
     * targets. "Skipped" is the engine's exact rule (see skippedTargets()).
     */
    private fun skippedPassTargets(): List<Target> {
        val want = engine!!.skippedTargets().map { keyOf(it.id, it.loopId, it.loopIndex) }.toSet()
        return ports.correct.buildTargets(engine!!.answers()).filter { want.contains(keyOf(it)) }
    }

    /**
     * Offer each skipped question once, before Review. Returns false when
     * there is nothing to revisit, so the caller can go straight to Review.
     */
    private suspend fun startSkippedPass(): Boolean {
        if (revisit != null) return false
        val targets = skippedPassTargets()
        if (targets.isEmpty()) return false
        revisit = Revisit(targets, 0)
        askRevisit(0)
        return true
    }

    /** Put one skipped question on screen and ask it, as a correction. */
    private suspend fun askRevisit(i: Int) {
        clearCorrectionState()
        val r = revisit ?: return
        r.index = i
        val t = r.targets[i]
        val restore = engine!!.cursorSnapshot()
        val q = engine!!.jumpTo(t.id, t.loopIndex ?: 0, t.loopId)
        if (q == null) { advanceRevisit(); return }
        correcting = Correction(t, q, restore)
        panel = "interview"
        val prefix = when {
            r.targets.size == 1 -> msg("skipped_pass_one")
            i == 0 -> msg("skipped_pass_many", mapOf("count" to r.targets.size))
            else -> msg("skipped_pass_next")
        }
        askCurrent(prefix = prefix)
    }

    /** Move to the next skipped question, or to Review after the last. */
    private suspend fun advanceRevisit() {
        val r = revisit ?: return
        if (r.index + 1 < r.targets.size) {
            askRevisit(r.index + 1)
            return
        }
        revisit = null
        clearCorrectionState()
        goToReview()
    }

    private suspend fun awaitFinishInterview() {
        if (askNextWithheld()) return
        if (startSkippedPass()) return
        goToReview()
    }

    /** Show the review screen, with what is still blank, and offer downloads. */
    private suspend fun goToReview() {
        saveSession()
        panel = "review"
        ports.audio.earcon("done")

        val missing = engine!!.missingRequired()
        val key = if (missing.size == 1) "finish_missing_one" else "finish_missing_many"
        val intro = if (missing.isNotEmpty()) {
            msg(
                key,
                mapOf(
                    "count" to missing.size,
                    "prompts" to missing.mapNotNull { it.prompt }.joinToString(" ") { out(it) },
                ),
            )
        } else out(ports.say.text("ALL_DONE"))

        reviewIntro = if (missing.isNotEmpty()) {
            msg(
                key,
                mapOf(
                    "count" to missing.size,
                    "prompts" to missing.mapNotNull { it.prompt }.joinToString(" ") { screen(it) },
                ),
                "screen",
            )
        } else screen(ports.say.text("ALL_DONE"))
        ports.announce(intro, true)
        awaitSpeakSegments(listOf(intro, out(ports.say.text("DOWNLOAD_HINT"))))
        emit(focus = "download")
    }

    /**
     * Ask for the next sensitive answer that a resumed session did not have.
     * Asked as a correction — written in place, then back to the review.
     */
    private suspend fun askNextWithheld(note: String = ""): Boolean {
        while (withheld.isNotEmpty()) {
            val w = withheld.removeAt(0)
            if (isAnswered(fieldOf(w))) continue
            val target = ports.correct.buildTargets(engine!!.answers())
                .firstOrNull { t -> sameField(fieldOf(t), fieldOf(w)) }
            if (target == null) continue
            clearCorrectionState()
            val restore = engine!!.cursorSnapshot()
            val q = engine!!.jumpTo(target.id, target.loopIndex ?: 0, target.loopId)
            if (q == null) continue
            correcting = Correction(target, q, restore)
            panel = "interview"
            val why = if (w["idle"] === Json.True) msg("cleared_idle") else msg("not_saved_again")
            val which = if (target.loopId != null)
                msg("this_one_is", mapOf("item" to out(target.itemLabel), "number" to target.itemNumber))
            else ""
            askCurrent(prefix = "${if (note.isNotEmpty()) "$note " else ""}$why$which")
            return true
        }
        return false
    }

    /** Fill the chosen forms. Returns the controller to the review screen. */
    suspend fun exportForms(ids: List<String>) {
        touchActivity()
        if (askNextWithheld(msg("before_fill"))) return
        val answers = engine!!.answers()
        try {
            ports.onExport(ids, answers, languages)
            val erase = msg("erase_advice")
            val shownErase = msg("erase_advice", emptyMap(), "screen")
            val message = msg(
                "downloaded",
                mapOf("forms" to ids.joinToString(msg("forms_joiner")), "erase" to erase),
            )
            statusText = msg(
                "downloaded",
                mapOf("forms" to ids.joinToString(msg("forms_joiner", emptyMap(), "screen")), "erase" to shownErase),
                "screen",
            )
            ports.announce(message, true)
            awaitSpeakSegments(listOf(
                if (ids.size > 1) out(ports.say.text("BOTH_DOWNLOADED")) else out(ports.say.text("DOWNLOADED")),
                erase,
            ))
            emit()
        } catch (e: Exception) {
            val message = msg("pdf_failed")
            statusText = msg("pdf_failed", emptyMap(), "screen")
            ports.announce(message, true)
        }
    }

    suspend fun clearEverything() {
        ports.store.clearState()
        ports.store.forgetKey()
        withheld = mutableListOf()
        revisit = null
        ports.timers.clearTimeout(idleTimer)
        engine!!.reset()
        ports.audio.releaseMic()
        val message = msg("erased_everything")
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        statusText = msg("erased_everything", emptyMap(), "screen")
        panel = "setup"
        emit()
    }

    // -- background and foreground ------------------------------------------------

    /**
     * The app is going away (Home, the screen timing out, another app). Nothing
     * more is spoken while it is away, the microphone closes, and the session is
     * written: process death from here loses no answer.
     */
    suspend fun onBackground() {
        if (engine == null) return
        backgrounded = true
        backgroundedAt = ports.clock()
        cancelListening()
        ports.audio.releaseMic()
        ports.speech.cancel()
        saveSession()
        ports.store.flush()
        emit()
    }

    /**
     * The app is back. A brief step away says nothing; a longer one says where
     * the user is and repeats what was last asked, provided the interview is
     * idle (not introducing, not busy, on the interview panel). The idle lock's
     * notice, if it fired while the app was away, is spoken first.
     */
    suspend fun onForeground() {
        if (!backgrounded) return
        backgrounded = false
        val notice = pendingNotice
        pendingNotice = null
        if (engine == null) return
        touchActivity()
        emit()
        if (introducing || busy) return
        if (panel != "interview") {
            if (notice != null) {
                ports.announce(notice, true)
                speakOut(notice, interrupt = false, lang = outputLang())
            }
            resumeListening()
            return
        }
        if (ports.clock() - backgroundedAt < BACKGROUND_READ_MS) { resumeListening(); return }
        val again = if (lastSegments.isNotEmpty()) lastSegments.toList() else listOf(lastSpoken)
        if (notice != null) speakOut(notice, interrupt = false, lang = outputLang())
        speakOut(whereLine(), interrupt = false, lang = outputLang())
        awaitSpeakSegments(again)
        resumeListening()
    }

    // -- errors --------------------------------------------------------------------

    private suspend fun handleSttError(err: SttError) {
        ports.audio.earcon("error")
        val table = ports.say.table("ERRORS")
        val source = table[err.kind] ?: table["unknown"]!!
        val message = out(source)
        statusText = screen(source)
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        if (mode == "handsfree") queueListen()
    }

    fun disableVoice() {
        voiceDisabled = true
        mode = "text"
        lastInputWasText = true
        emit()
    }

    // -- the idle lock -----------------------------------------------------------------

    private suspend fun lockSensitive() {
        val held = ports.store.sensitiveAnswers(engine!!.getState())
        val midAnswer = isSensitive(displayQuestion()) && readBackOpen()
        if (held.isEmpty() && !midAnswer) return

        val dropped = held.map { h -> withheldShape(h) }.toMutableList()
        if (midAnswer && correcting != null) dropped.add(withheldShape(fieldOf(correcting!!.target)))
        for (a in held) {
            val id = a["id"]?.asString() ?: continue
            engine!!.setAnswer(
                id, null, a["loopId"]?.asString(),
                (a["loopIndex"] as? Json.Num)?.value?.toInt() ?: 0
            )
        }
        for (w in dropped) {
            if (withheld.none { x -> sameField(fieldOf(x), fieldOf(w)) }) {
                withheld.add(Json.Obj(LinkedHashMap(w.entries)).also { o ->
                    o["idle"] = Json.True
                })
            }
        }
        ports.store.markWithheld(dropped)
        saveSession()
        statusText = ""

        val minutes = jsRound(IDLE_LOCK_MS / 60000.0)
        val message = msg("idle_cleared", mapOf("minutes" to minutes))
        if (backgrounded) pendingNotice = message

        if (panel == "review") {
            reviewIntro = msg("idle_cleared", mapOf("minutes" to minutes), "screen")
            ports.announce(message, true)
            speakOut(message, interrupt = false, lang = outputLang())
            emit()
            return
        }
        if (midAnswer) {
            if (correcting != null) {
                returnToReview(pair("idle_cleared", mapOf("minutes" to minutes)))
                return
            }
            pending = null
            askCurrent(prefix = message)
            return
        }
        ports.announce(message, true)
        speakOut(message, interrupt = false, lang = outputLang())
        // The last snapshot the screen holds carries the answers, numbers
        // included; replace it, or the cleared number lives on in the UI's copy.
        emit()
    }

    // -- keys ------------------------------------------------------------------------

    /**
     * Returns a Json result object, or null: {accepted}, {rejected},
     * {startTalk}, {leaveTextLane}, {cancelled}, {useTextLane}, {ranCommand}.
     */
    suspend fun onKey(code: String, typing: Boolean = false): Json.Obj? {
        touchActivity()
        if (introducing) return null

        // While an answer is being read back the space bar keeps it. The
        // read-back can be open with the review panel underneath it (a
        // correction, or a new list item), and the hint offers Space and N there
        // too.
        if (!typing && readBackOpen()) {
            if (code == "Space" || code == "Enter") {
                acceptReadBack()
                return Json.Obj().also { it["accepted"] = Json.True }
            }
            if (code == "KeyN" || code == "Escape") {
                rejectReadBack()
                return Json.Obj().also { it["rejected"] = Json.True }
            }
        }

        if (panel != "interview") return null

        if (code == "Space" && !typing && !voiceDisabled) {
            return Json.Obj().also { it["startTalk"] = Json.True }
        }
        if (typing) {
            if (code == "Escape") return Json.Obj().also { it["leaveTextLane"] = Json.True }
            return null
        }
        if (code == "Escape" && ports.audio.isRecording()) {
            cancelListening()
            statusText = msg("cancelled", emptyMap(), "screen")
            ports.announce(msg("cancelled"), true)
            emit()
            return Json.Obj().also { it["cancelled"] = Json.True }
        }
        if (code == "KeyT") return Json.Obj().also { it["useTextLane"] = Json.True }
        if (code == "KeyH" && !voiceDisabled) {
            mode = if (mode == "handsfree") "voice" else "handsfree"
            ports.announce(msg(if (mode == "handsfree") "handsfree_on" else "handsfree_off"), true)
            if (mode == "handsfree") queueListen()
            return null
        }
        val cmd = KEY_COMMANDS[code]
        if (cmd != null) { runCommand(cmd); return Json.Obj().also { it["ranCommand"] = Json.True } }
        return null
    }

    /**
     * Start a correction. Missing required answers come first, since those
     * block a complete form; otherwise ask which answer to change.
     */
    suspend fun startReview() {
        val missing = engine!!.missingRequired()
        val target = missing.getOrNull(0)
        if (target != null) {
            val landed = engine!!.jumpTo(target.id, target.loopIndex, target.loopId)
            if (landed != null) {
                panel = "interview"
                clearCorrectionState()
                askCurrent(prefix = out(ports.say.text("FILL_IN_MISSING")))
                return
            }
        }
        askWhichField()
    }

    // -- UI snapshot -------------------------------------------------------------

    private fun emit(focus: String? = null) {
        ports.onState(snapshot(focus))
    }

    private fun snapshot(focus: String? = null): Json.Obj {
        val q = displayQuestion()
        val progress = engine!!.progress()
        val progressJson = Json.Obj().also { o ->
            o["section"] = progress.section?.let { Json.Str(it) } ?: Json.Null
            o["sectionTitle"] = progress.sectionTitle?.let { Json.Str(it) } ?: Json.Null
            o["sectionNumber"] = progress.sectionNumber?.let { Json.Num(it.toDouble()) } ?: Json.Null
            o["sectionCount"] = progress.sectionCount?.let { Json.Num(it.toDouble()) } ?: Json.Null
            o["answered"] = Json.Num(progress.answered.toDouble())
            o["remaining"] = Json.Num(progress.remaining.toDouble())
            o["total"] = Json.Num(progress.total.toDouble())
            o["percent"] = Json.Num(progress.percent.toDouble())
            o["rawPercent"] = Json.Num(progress.rawPercent.toDouble())
            o["secondsRemaining"] = progress.secondsRemaining?.let { Json.Num(it.toDouble()) } ?: Json.Null
        }
        return Json.Obj().also { o ->
            o["panel"] = Json.Str(panel)
            o["sectionLabel"] = Json.Str(sectionLabel)
            o["questionText"] = Json.Str(if (q != null) questionTextContent else "")
            o["hintText"] = Json.Str(
                if (readBackOpen() || panel == "review" || q?.hint == null) hintTextContent
                else screen(q.hint)
            )
            o["statusText"] = Json.Str(statusText)
            o["readbackOpen"] = Json.bool(readBackOpen())
            o["inputMasked"] = Json.bool(!revealSensitive && isSensitive(q))
            o["voiceDisabled"] = Json.bool(voiceDisabled)
            o["starting"] = Json.bool(introducing)
            o["progressText"] = Json.Str(progressText())
            o["reviewIntro"] = Json.Str(reviewIntro)
            o["answers"] = engine!!.answers()
            o["revealSensitive"] = Json.bool(revealSensitive)
            o["languages"] = languages.toJson()
            o["sttUnavailable"] = Json.bool(!ports.i18n.sttInstalled(languages.input))
            o["lane"] = Json.Str(if (lastInputWasText || mode == "text") "text" else "voice")
            o["focus"] = Json.Str(focus ?: (if (panel == "review") "fix" else ""))
            o["section"] = progressJson
            o["missing"] = Json.Str(engine!!.missingRequired().mapNotNull { it.prompt }.joinToString(" | "))
        }
    }

    fun snapshot(): Json.Obj = snapshot(focus = null)

    /**
     * Whether `start()` has built the engine. `snapshot()` needs it, so a UI
     * must not ask for state before this is true (plan, Phase B2; the first
     * draw happens before Setup).
     */
    fun isStarted(): Boolean = engine != null

    fun engineState(): Json.Obj = engine!!.getState(correcting?.restore)

    fun touch() = touchActivity()

    /** Is there a question behind the cursor to step back to? */
    fun canBack(): Boolean = engine?.canBack() ?: false

    fun isRecording(): Boolean = ports.audio.isRecording()

    fun voiceDisabled(): Boolean = voiceDisabled

    fun mode(): String = mode

    fun setReadbackStyle(style: String) { readbackStyle = style }

    fun setConfirmEachAnswer(v: Boolean) { readbackStyle = if (v) "spoken" else "off" }

    fun setRevealSensitive(v: Boolean) { revealSensitive = v; emit() }
}

internal fun titleCase(s: String): String =
    if (s.isEmpty()) s else s.first().uppercaseChar() + s.substring(1)

/**
 * What a capture asks of the microphone; `src/audio.js` startRecording's options.
 *
 * A typed class rather than a Json.Obj because [onAutoStop] is a suspend
 * callback, which cannot travel through JSON.
 */
class CaptureOptions(
    val autoStop: Boolean = false,
    val silenceMs: Int = TurnController.HANDSFREE_SILENCE_MS,
    val maxMs: Int = TurnController.MAX_CAPTURE_MS,
    /** Called once when the adapter ends the capture on silence or at [maxMs]. */
    val onAutoStop: (suspend () -> Unit)? = null,
)
