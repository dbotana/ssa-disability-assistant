package org.ssa.assistant.core.parse

import org.ssa.assistant.core.CivilDate
import org.ssa.assistant.core.I18n
import org.ssa.assistant.core.Question
import org.ssa.assistant.core.js.js
import org.ssa.assistant.core.js.jsEscape
import org.ssa.assistant.core.js.jsLower
import org.ssa.assistant.core.js.jsTrim
import org.ssa.assistant.core.js.test
import org.ssa.assistant.core.json.asArray
import org.ssa.assistant.core.json.asString

/**
 * Port of src/parse.js: local answer parsing, certain or nothing.
 *
 * Every pattern is the reference's own, in JS syntax, compiled through
 * [js] — which spells out JS's `\s`, `\w`, `\d`, `\b`, `.`, `$` and `/i` as
 * explicit classes, so the port matches what JS matches on the desktop JVM
 * and under Android's ICU alike. Every `trim()` is [jsTrim]. The functions
 * keep the reference's names and order, so the two read side by side.
 */

data class ParsedValue(val value: Any, val confidence: Double)

object Parse {
    // -- yes / no ------------------------------------------------------------------

    private val YES = js("^(y|yes|yeah|yep|yup|sure|correct|right|true|affirmative|ok|okay|that is right|thats right|that's right|uh huh)$")
    private val NO = js("^(n|no|nope|nah|negative|false|incorrect|wrong|that is wrong|thats wrong|that's wrong|uh uh)$")

    /** Filler that carries no meaning and appears at the head of spoken answers. */
    private val LEAD_FILLER = js("^(um|uh|er|well|so|okay|ok|like|i think|i would say|let me see|hmm)\\b[\\s,]*", ignoreCase = true)

    /**
     * What people say in front of a number: "it's", "my phone number is",
     * "area code", "you can reach me at". English only, digit types only.
     * "my social is" is not here on purpose (see the defer cases).
     */
    private val DIGIT_LEAD = js(
        "^(?:" +
            "(?:it|that|this)(?:['’]s|\\s+is)" +
            "|(?:my|the|our|his|her|their)\\s+(?:[a-z]+\\s+){0,3}?(?:number|phone|code|zip|digits?)\\s+(?:is|was)" +
            "|(?:the\\s+)?area\\s+code(?:\\s+is)?" +
            "|you\\s+can\\s+reach\\s+me\\s+at" +
            "|call\\s+me\\s+at" +
        ")[\\s,:;]+"
    )

    /** ", extension 12" / "ext. 12" / "x12" at the end of a phone number. */
    private val PHONE_EXTENSION = js("\\s*[,;]?\\s*\\b(?:extension|ext)\\b\\.?.*$", ignoreCase = true)
    private val PHONE_X_EXTENSION = js("(\\d)\\s*x\\s*\\d+\\s*$", ignoreCase = true)

    private val DIGIT_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0", "naught" to "0", "nought" to "0",
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "for" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "ate" to "8", "nine" to "9", "niner" to "9"
    )

    private val MONTHS = linkedMapOf(
        "january" to 1, "jan" to 1, "february" to 2, "feb" to 2, "march" to 3, "mar" to 3,
        "april" to 4, "apr" to 4, "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7,
        "august" to 8, "aug" to 8, "september" to 9, "sept" to 9, "sep" to 9, "october" to 10,
        "oct" to 10, "november" to 11, "nov" to 11, "december" to 12, "dec" to 12
    )

    // -- spoken numbers inside dates -----------------------------------------------

    private val SMALL_NUMBERS = linkedMapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
        "nineteen" to 19
    )

    private val TENS_NUMBERS = linkedMapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )

    private val ORDINAL_NUMBERS = linkedMapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6,
        "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10, "eleventh" to 11,
        "twelfth" to 12, "thirteenth" to 13, "fourteenth" to 14, "fifteenth" to 15,
        "sixteenth" to 16, "seventeenth" to 17, "eighteenth" to 18, "nineteenth" to 19,
        "twentieth" to 20, "thirtieth" to 30
    )

    private fun alt(obj: Map<String, *>): String = obj.keys.joinToString("|")

    private val SMALL = alt(SMALL_NUMBERS)
    private val TENS = alt(TENS_NUMBERS)
    private val ORD = alt(ORDINAL_NUMBERS)

    private fun small(w: String) = SMALL_NUMBERS.getValue(jsLower(w))
    private fun tens(w: String) = TENS_NUMBERS.getValue(jsLower(w))
    private fun century(w: String) = if (jsLower(w) == "nineteen") 1900 else 2000

    /** Rewrite spoken numbers in a date phrase as digits (JS spokenNumbers). */
    private fun spokenNumbers(text: String?): String {
        var s = text ?: ""

        // "two thousand five", "two thousand and twelve", "two thousand"
        s = js("\\btwo thousand(?:\\s+and)?(?:\\s+($TENS)(?:[\\s-]+($SMALL))?|\\s+($SMALL))?\\b", true).replace(s) { m ->
            val g = m.groupValues
            (2000
                + (if (g[1].isNotEmpty()) tens(g[1]) else 0)
                + (if (g[2].isNotEmpty()) small(g[2]) else 0)
                + (if (g[3].isNotEmpty()) small(g[3]) else 0)).toString()
        }

        // "nineteen oh five", "twenty oh eight"
        s = js("\\b(nineteen|twenty)\\s+(?:oh|o)\\s+($SMALL)\\b", true).replace(s) { m ->
            (century(m.groupValues[1]) + small(m.groupValues[2])).toString()
        }

        // "nineteen seventy nine", "twenty twenty four", "nineteen eighty"
        s = js("\\b(nineteen|twenty)\\s+($TENS)(?:[\\s-]+($SMALL))?\\b", true).replace(s) { m ->
            val g = m.groupValues
            (century(g[1]) + tens(g[2]) + (if (g[3].isNotEmpty()) small(g[3]) else 0)).toString()
        }

        // "twenty twelve", "nineteen eighteen"
        s = js("\\b(nineteen|twenty)\\s+($SMALL)\\b", true).replace(s) { m ->
            val g = m.groupValues
            val n = small(g[2])
            if (n < 10) "${g[1]} ${g[2]}" else (century(g[1]) + n).toString()
        }

        // "twenty first", "thirty first" — compound ordinal days.
        s = js("\\b(twenty|thirty)[\\s-]+($ORD)\\b", true).replace(s) { m ->
            val n = ORDINAL_NUMBERS.getValue(jsLower(m.groupValues[2]))
            if (n < 10) "${tens(m.groupValues[1]) + n}th" else m.value
        }

        // "fourteenth" -> "14th". The suffix is kept: parseDate() uses it.
        s = js("\\b($ORD)\\b", true).replace(s) { m -> "${ORDINAL_NUMBERS.getValue(jsLower(m.groupValues[1]))}th" }

        // "twenty one" -> "21", then any bare small number.
        s = js("\\b($TENS)[\\s-]+($SMALL)\\b", true).replace(s) { m ->
            (tens(m.groupValues[1]) + small(m.groupValues[2])).toString()
        }
        s = js("\\b($SMALL|$TENS)\\b", true).replace(s) { m ->
            val w = jsLower(m.groupValues[1])
            (SMALL_NUMBERS[w] ?: TENS_NUMBERS.getValue(w)).toString()
        }

        return s
    }

    /** "Still working there" on an end date. */
    private val PRESENT = js("\\b(still|ongoing|present|current(ly)?|to this day|up to now|continu\\w*)\\b", true)

    /**
     * Interpret a transcript locally. Returns a value, or null when the answer
     * must be asked again. `now` is the current local date (the century
     * window and the future-date check); TurnController derives it from the
     * injected clock.
     */
    fun parseLocal(
        question: Question,
        transcript: String?,
        typed: Boolean = false,
        now: CivilDate,
        lang: String = "en",
        i18n: I18n? = null,
        readBack: Boolean = false,
    ): ParsedValue? {
        val raw = jsTrim(transcript ?: "")
        if (raw.isEmpty()) return null
        return parseByType(question, raw, typed, now, lang, i18n, readBack)
    }

    private fun parseByType(
        question: Question,
        raw: String,
        typed: Boolean,
        now: CivilDate,
        lang: String,
        i18n: I18n?,
        readBack: Boolean = false,
    ): ParsedValue? {
        // The echo is stripped for typed input too; typed free text still
        // returns null below and is kept exactly as written.
        val s = stripEcho(raw, question)
        return when (question.type) {
            "yesno" -> parseYesNo(s, lang, i18n, readBack)
            "ssn", "routing", "account" -> parseSensitiveDigits(s, lang, i18n)
            "phone" -> parsePhone(s, lang, i18n)
            "zip" -> parseZip(s, lang, i18n)
            "email" -> parseEmail(s)
            "choice" -> parseChoice(s, question, lang, i18n)
            "date" -> parseDate(s, question, now, lang, i18n)
            "monthyear" -> parseMonthYear(s, question, now, lang, i18n)
            "money", "number" -> parseNumber(s, question, lang, i18n)
            else -> if (typed) null else parseText(s)
        }
    }

    /** Strip a leading clause that echoes the question ("my date of birth is…"). */
    private fun stripEcho(raw: String, question: Question): String {
        val prompt = jsLower(question.prompt)
        var subject = jsTrim(prompt.replaceFirst(js("\\?.*$"), ""))
        subject = subject.replaceFirst(
            js("^(what is|what was|what are|which|who is|who was|when is|when was|where is|where was|where are|how many|how much|how often|how old|what|who|when|where|how)\\b[ ,]*", true), "")
        subject = jsTrim(subject.replace(js("\\byour\\b"), "my"))
        subject = subject.replaceFirst(js("^my\\s+"), "")
        if (subject.isEmpty()) return raw
        val m = js("^(?:my |the |our )?${jsEscape(subject)} (?:is|was|are|were)[, ]+", true).find(raw) ?: return raw
        val rest = jsTrim(raw.substring(m.value.length))
        return rest.ifEmpty { raw }
    }

    // -- free text -------------------------------------------------------------

    private val TEXT_LEAD = js("^(?:(?:um+|uh+|er+|erm|hmm+|mm+)[\\s,.]+|(?:my answer is|the answer is)[\\s,:]+)", true)

    // The reference is /\p{L}\p{N}/u. Kotlin/Native's regex engine has no
    // \p{N} class (it throws "No such character class" when the object
    // initializes), so the three general categories it stands for are spelled
    // out: Nd (decimal), Nl (letter numbers such as Ⅷ) and No (other numbers
    // such as ²). The match is the same, code points included.
    private val LETTER_OR_NUMBER = Regex("[\\p{L}\\p{Nd}\\p{Nl}\\p{No}]")

    private fun parseText(raw: String): ParsedValue? {
        var s = jsTrim(raw.replace(js("\\s+"), " "))
        for (i in 0 until 3) {
            val next = jsTrim(s.replaceFirst(TEXT_LEAD, ""))
            if (next.isEmpty() || next == s) break
            s = next
        }
        s = jsTrim(s.replaceFirst(js("[.!?\\s]+$"), ""))
        if (s.isEmpty() || !LETTER_OR_NUMBER.test(s)) return null
        return ParsedValue(s.substring(0, 1).uppercase() + s.substring(1), 1.0)
    }

    // -- yes / no --------------------------------------------------------------

    // Anchored at both ends: the clause has to be the whole answer.
    private val YES_PHRASE = js("^(yes|yeah|yep|yup)\\b[ ,]+(i|you|he|she|we|they|it)\\s+(do|does|did|am|are|is|was|were|have|has|had|would|will|can|could|should)$", true)
    private val NO_PHRASE = js("^(no|nope|nah)\\b[ ,]+(i|you|he|she|we|they|it)\\s+(do not|don'?t|does not|doesn'?t|did not|didn'?t|am not|are not|aren'?t|is not|isn'?t|was not|wasn'?t|were not|weren'?t|have not|haven'?t|has not|hasn'?t|had not|hadn'?t|would not|wouldn'?t|will not|won'?t|can not|cannot|can'?t|could not|couldn'?t|should not|shouldn'?t)$", true)

    private fun parseYesNo(
        raw: String?,
        lang: String = "en",
        i18n: I18n? = null,
        readBack: Boolean = false,
    ): ParsedValue? {
        if (lang != "en") return parseYesNoLocalized(raw, lang, i18n ?: I18n.default, readBack)

        val bare = jsTrim(jsLower(raw ?: "").replace("’", "'").replace(js("\\s+"), " "))
            .replaceFirst(js("[.!?,]+$"), "")
        if (YES.test(bare)) return ParsedValue(true, 1.0)
        if (NO.test(bare)) return ParsedValue(false, 1.0)
        if (YES_PHRASE.test(bare)) return ParsedValue(true, 1.0)
        if (NO_PHRASE.test(bare)) return ParsedValue(false, 1.0)

        val s = clean(raw, lang, i18n).replace("’", "'").replaceFirst(js("[.!?,]+$"), "")
        if (YES.test(s)) return ParsedValue(true, 1.0)
        if (NO.test(s)) return ParsedValue(false, 1.0)
        return null
    }

    /**
     * Yes or no in French or Lingala. The transcript is folded (D5), and the
     * tables are stored folded, so a spelling with or without accents works.
     * The same anchoring applies: only a bare yes or no counts.
     *
     * On a read-back the lexicon's `readBackHesitations` are removed from the
     * yes list first: Lingala's `e` and `ɛ` are how a hesitation is
     * transcribed, and one of those must never confirm a Social Security
     * number (plan 4.5).
     */
    private fun parseYesNoLocalized(
        raw: String?,
        lang: String,
        i18n: I18n,
        readBack: Boolean = false,
    ): ParsedValue? {
        val tables = i18n.lexicon(lang)
        var s = i18n.fold(raw, lang)
            .replace(js("[’']"), " ")
            .replace(js("\\s+"), " ")
            .replaceFirst(js("[.!?,]+$"), "")
            .trim()
        if (s.isEmpty()) return null

        fun strings(key: String): List<String> =
            (tables[key]?.asArray()?.items ?: emptyList()).mapNotNull { it.asString() }
        fun words(key: String): List<String> = strings(key).map { i18n.fold(it, lang) }
        fun hit(values: List<String>) = values.any { it == s }

        val hesitations = if (readBack) words("readBackHesitations").toSet() else emptySet()
        val yes = words("yes").filter { it !in hesitations }
        val no = words("no")
        if (hit(yes)) return ParsedValue(true, 1.0)
        if (hit(no)) return ParsedValue(false, 1.0)

        for (source in strings("lead")) {
            try { s = s.replaceFirst(js(source), "").trim() } catch (_: Exception) { /* bad table entry */ }
        }
        if (hit(yes)) return ParsedValue(true, 1.0)
        if (hit(no)) return ParsedValue(false, 1.0)

        for (source in strings("yesPhrases")) {
            try { if (js(source).containsMatchIn(s)) return ParsedValue(true, 1.0) } catch (_: Exception) { /* ignore */ }
        }
        for (source in strings("noPhrases")) {
            try { if (js(source).containsMatchIn(s)) return ParsedValue(false, 1.0) } catch (_: Exception) { /* ignore */ }
        }
        return null
    }

    // -- choice ----------------------------------------------------------------

    private fun parseChoice(
        raw: String,
        question: Question,
        lang: String = "en",
        i18n: I18n? = null,
    ): ParsedValue? =
        matchChoice(question.options, raw, lang, i18n)?.let { ParsedValue(it.value, 1.0) }

    // -- digits ----------------------------------------------------------------

    private fun parseSensitiveDigits(raw: String, lang: String = "en", i18n: I18n? = null): ParsedValue? =
        digitsFrom(raw, lang, i18n)?.let { ParsedValue(it, 1.0) }

    private fun parsePhone(raw: String, lang: String = "en", i18n: I18n? = null): ParsedValue? {
        val s = if (lang == "en") {
            raw.replaceFirst(PHONE_EXTENSION, "").replaceFirst(PHONE_X_EXTENSION, "\$1")
        } else raw
        val digits = digitsFrom(s, lang, i18n) ?: return null
        // normalize() enforces the length and asks for the area code.
        return ParsedValue(digits, 1.0)
    }

    /**
     * Digits from a transcript, or null if anything ambiguous is present:
     * written digits (ASCII only, as JS `\d`), spoken digit words, and the
     * separators people say or a transcriber writes between groups. A lead-in
     * such as "it's" or "my phone number is" is removed first.
     */
    private fun digitsFrom(raw: String, lang: String = "en", i18n: I18n? = null): String? {
        var s = clean(raw, lang, i18n)
        if (lang == "en") {
            repeat(2) { s = s.replaceFirst(DIGIT_LEAD, "") }
        }
        s = s
            .replace(js("[.,!?]+"), " ")
            .replace(js("[-–—()+]"), " ")
            .replace(js("\\bdash\\b|\\bhyphen\\b|\\band\\b"), " ")

        if (js("\\b(double|triple|twice|thrice)\\b").test(s)) return null

        val tokens = s.split(js("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val words: Map<String, String> = if (lang == "en") DIGIT_WORDS else {
            val table = (i18n ?: I18n.default).lexicon(lang)["digits"]?.let { d ->
                val obj = (d as? org.ssa.assistant.core.json.Json.Obj) ?: null
                obj?.entries?.mapValues { (_, v) -> v.asString() ?: "" }
            }
            if (table.isNullOrEmpty()) DIGIT_WORDS else table
        }

        val out = StringBuilder()
        for (token in tokens) {
            if (js("^\\d+$").test(token)) { out.append(token); continue }
            out.append(words[token] ?: return null)
        }
        return if (out.isEmpty()) null else out.toString()
    }

    /** A ZIP code, as whatever clean digits were said; normalize() checks the length. */
    private fun parseZip(raw: String, lang: String = "en", i18n: I18n? = null): ParsedValue? {
        val digits = digitsFrom(raw, lang, i18n) ?: return null
        // normalize() enforces five or nine digits and says so.
        return ParsedValue(digits, 1.0)
    }

    // -- email -----------------------------------------------------------------

    private val EMAIL = js("^[a-z0-9._%+-]+@[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,}$")

    private fun parseEmail(raw: String?): ParsedValue? {
        val s = jsLower(jsTrim(raw ?: "")).replaceFirst(js("[.!?,]+$"), "")
        if (EMAIL.test(s)) return ParsedValue(s, 1.0)
        val spoken = s
            .replace(js("\\s+at\\s+"), "@")
            .replace(js("\\s+dot\\s+"), ".")
            .replace(js("\\s+(underscore)\\s+"), "_")
            .replace(js("\\s+(dash|hyphen)\\s+"), "-")
        if (js("\\s").test(spoken)) return null
        return if (EMAIL.test(spoken)) ParsedValue(spoken, 1.0) else null
    }

    // -- numbers and money -----------------------------------------------------

    private val UNIT_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9
    )
    private val TEEN_WORDS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )

    /**
     * Number words to a value, or null unless they are one number said the way
     * a number is said — the spoken grammar, not a sum. See wordsToNumber() in
     * parse.js.
     */
    private fun wordsToNumber(s: String): Int? {
        val tokens = s.split(js("[\\s-]+")).filter { it.isNotEmpty() }
        var i = 0

        fun belowHundred(): Int? {
            val t = tokens.getOrNull(i) ?: return null
            UNIT_WORDS[t]?.let { i++; return it }
            TEEN_WORDS[t]?.let { i++; return it }
            TENS_NUMBERS[t]?.let { tensValue ->
                i++
                val unit = tokens.getOrNull(i)?.let { UNIT_WORDS[it] }
                if (unit != null) { i++; return tensValue + unit }
                return tensValue
            }
            return null
        }

        fun group(): Int? {
            val lead: Int
            if (tokens.getOrNull(i) == "a" && (tokens.getOrNull(i + 1) == "hundred" || tokens.getOrNull(i + 1) == "thousand")) {
                i++
                lead = 1
            } else {
                lead = belowHundred() ?: return null
            }
            if (tokens.getOrNull(i) != "hundred") return lead
            i++
            var value = lead * 100
            if (tokens.getOrNull(i) == "and") {
                i++
                value += belowHundred() ?: return null
            } else if (i < tokens.size && tokens[i] != "thousand") {
                value += belowHundred() ?: return null
            }
            return value
        }

        if (tokens.isEmpty()) return null
        var total = group() ?: return null
        if (tokens.getOrNull(i) == "thousand") {
            if (total >= 1000) return null
            i++
            total *= 1000
            if (i < tokens.size) {
                if (tokens[i] == "and") i++
                val rest = group()
                if (rest == null || rest >= 1000) return null
                total += rest
            }
        }
        return if (i == tokens.size) total else null
    }

    /** Longer phrases first, as in parse.js. */
    private val PERIOD_PHRASES = listOf(
        js("\\bevery (?:two|2|other) weeks?\\b|\\bbi ?weekly\\b") to "biweekly",
        js("\\btwice (?:a|per) month\\b|\\bsemi ?monthly\\b") to "twice_month",
        js("\\b(?:an?|per|each|every) hour\\b|\\bhourly\\b|\\bby the hour\\b") to "hour",
        js("\\b(?:an?|per|each|every) day\\b|\\bdaily\\b") to "day",
        js("\\b(?:an?|per|each|every) week\\b|\\bweekly\\b") to "week",
        js("\\b(?:an?|per|each|every) month\\b|\\bmonthly\\b") to "month",
        js("\\b(?:an?|per|each|every) year\\b|\\byearly\\b|\\bannually\\b|\\bper annum\\b") to "year",
        js("\\b(?:an?|per|each) paycheck\\b") to "paycheck"
    )

    private fun parseNumber(raw: String, question: Question, lang: String = "en", i18n: I18n? = null): ParsedValue? {
        var s = jsTrim(clean(raw, lang, i18n)
            .replaceFirst(js("[.,!?]+$"), "")
            .replace(js("\\bdollars?\\b|\\bbucks?\\b"), " ")
            .replace(js("[$,]"), ""))

        val periods = LinkedHashSet<String>()
        for ((re, period) in PERIOD_PHRASES) {
            s = re.replace(s) { periods.add(period); " " }
        }
        if (periods.isNotEmpty()) {
            val per = question.per
            if (per != "any" && !(periods.size == 1 && periods.contains(per))) return null
        }

        s = jsTrim(s.replace(js("\\b(approx\\w*|about|around|roughly)\\b"), " ").replace(js("\\s+"), " "))
        if (s.isEmpty()) return null

        if (lang == "en") wordsToNumber(s)?.let { return ParsedValue(it.toDouble(), 1.0) }

        if (question.kind == "year") {
            val year = jsTrim(spokenNumbers(s))
            if (js("^\\d{4}$").test(year)) return ParsedValue(year.toDouble(), 1.0)
        }

        if (js("\\b(to|or|between|and)\\b").test(s)) return null

        val numeric = js("-?\\d+(\\.\\d+)?").findAll(s).toList()
        if (numeric.size == 1 && js("^[\\s\\d.$-]*$").test(s)) {
            return ParsedValue(numeric[0].value.toDouble(), 1.0)
        }
        return null
    }

    // -- dates -----------------------------------------------------------------

    private fun parseDate(
        raw: String,
        question: Question,
        now: CivilDate,
        lang: String = "en",
        i18n: I18n? = null,
    ): ParsedValue? {
        val s = spokenNumbers(clean(raw, lang, i18n))

        var m = js("^(\\d{4})-(\\d{2})-(\\d{2})$").find(s)
        if (m != null) {
            val g = m.groupValues
            return dated(g[1].toInt(), g[2].toInt(), g[3].toInt(), 1.0, question, now)
        }

        // 3/14/79, 03-14-1979. French and Lingala write the day first (D5).
        m = js("^(\\d{1,2})[/\\-.](\\d{1,2})[/\\-.](\\d{2}|\\d{4})$").find(s)
        if (m != null) {
            val g = m.groupValues
            val year = expandYear(g[3].toInt(), g[3].length, question, now)
            return if (lang == "en")
                dated(year, g[1].toInt(), g[2].toInt(), 1.0, question, now)
            else dated(year, g[2].toInt(), g[1].toInt(), 1.0, question, now)
        }

        // March 14th 1979 · the 14th of March, 1979 · March 14 1979
        val month = findMonth(s, lang, i18n) ?: return null
        val ordinal = if (lang == "en") "(st|nd|rd|th)?" else "(?:er|e|st|nd|rd|th)?"
        val matches = js("\\b(\\d{1,4})$ordinal\\b").findAll(s).toList()
        val nums = matches.map { it.groupValues[1] }
        if (nums.size != 2) return null

        // The year is whichever number cannot be a day of the month.
        val (a, b) = nums
        val day: String
        val yearRaw: String
        when {
            a.length == 4 -> { yearRaw = a; day = b }
            b.length == 4 -> { yearRaw = b; day = a }
            a.toInt() > 31 -> { yearRaw = a; day = b }
            b.toInt() > 31 -> { yearRaw = b; day = a }
            matches[0].groupValues.getOrElse(2) { "" }.isNotEmpty() && matches[1].groupValues.getOrElse(2) { "" }.isEmpty() -> { day = a; yearRaw = b }
            matches[1].groupValues.getOrElse(2) { "" }.isNotEmpty() && matches[0].groupValues.getOrElse(2) { "" }.isEmpty() -> { day = b; yearRaw = a }
            else -> return null
        }

        val confidence = if (yearRaw.length == 4) 1.0 else 0.8
        return dated(expandYear(yearRaw.toInt(), yearRaw.length, question, now), month, day.toInt(), confidence, question, now)
    }

    private fun parseMonthYear(
        raw: String,
        question: Question,
        now: CivilDate,
        lang: String = "en",
        i18n: I18n? = null,
    ): ParsedValue? {
        val s = spokenNumbers(clean(raw, lang, i18n))

        val present = if (lang == "en") PRESENT.test(s) else {
            val table = (i18n ?: I18n.default).lexicon(lang)
            (table["present"]?.asArray()?.items ?: emptyList()).any { source ->
                val pattern = source.asString() ?: return@any false
                try { js(pattern).containsMatchIn(s) } catch (_: Exception) { false }
            }
        }
        if (present && !js("\\b(19|20)\\d{2}\\b").test(s)) {
            return ParsedValue("present", 1.0)
        }

        var m = js("^(\\d{4})-(\\d{2})$").find(s)
        if (m != null) return monthYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), 1.0, question, now)

        // 3/79, 03/1979
        m = js("^(\\d{1,2})[/\\-.](\\d{2}|\\d{4})$").find(s)
        if (m != null) {
            val g = m.groupValues
            return monthYear(expandYear(g[2].toInt(), g[2].length, question, now), g[1].toInt(), if (g[2].length == 4) 1.0 else 0.8, question, now)
        }

        val month = findMonth(s, lang, i18n) ?: return null
        val nums = js("\\b(\\d{2,4})\\b").findAll(s).map { it.groupValues[1] }.toList()
        if (nums.size != 1) return null

        val yearRaw = nums[0]
        return monthYear(expandYear(yearRaw.toInt(), yearRaw.length, question, now), month, if (yearRaw.length == 4) 1.0 else 0.8, question, now)
    }

    private fun findMonth(s: String, lang: String = "en", i18n: I18n? = null): Int? {
        val table: Map<String, Int> = if (lang == "en") MONTHS else {
            val months = (i18n ?: I18n.default).lexicon(lang)["months"]
            val obj = (months as? org.ssa.assistant.core.json.Json.Obj)
            obj?.entries?.mapValues { (_, v) ->
                (v as? org.ssa.assistant.core.json.Json.Num)?.value?.toInt() ?: 0
            } ?: MONTHS
        }
        for ((name, n) in table) {
            if (js("\\b${jsEscape(name)}\\b").test(s)) return n
        }
        return null
    }

    private fun expandYear(year: Int, digits: Int, question: Question, now: CivilDate): Int {
        if (digits == 4) return year
        val current = now.year
        val century = (current / 100) * 100
        val candidate = century + year
        if (candidate <= current) return candidate
        if (question.allowFuture && candidate <= current + 20) return candidate
        return candidate - 100
    }

    // ASCII digits whatever the device locale: String.format("%04d") would
    // write Arabic-Indic digits on a phone set to Arabic.
    private fun pad(n: Int, width: Int) = n.toString().padStart(width, '0')

    private fun dated(year: Int, month: Int, day: Int, confidence: Double, question: Question, now: CivilDate): ParsedValue? {
        if (!validYmd(year, month, day)) return null
        if (isFuture(year, month, day, now) && !question.allowFuture) return null
        return ParsedValue("${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}", confidence)
    }

    private fun monthYear(year: Int, month: Int, confidence: Double, question: Question, now: CivilDate): ParsedValue? {
        if (!validYmd(year, month, 1)) return null
        if (isFuture(year, month, 1, now) && !question.allowFuture) return null
        return ParsedValue("${pad(year, 4)}-${pad(month, 2)}", confidence)
    }

    /** Rejects February 30 and friends rather than rolling them over silently. */
    private fun validYmd(year: Int, month: Int, day: Int): Boolean {
        if (year < 1900 || year > 2100) return false
        if (month < 1 || month > 12) return false
        if (day < 1) return false
        return day <= CivilDate.lengthOfMonth(year, month)
    }

    private fun isFuture(year: Int, month: Int, day: Int, now: CivilDate): Boolean =
        CivilDate(year, month, day).isAfter(now)

    // -- shared ----------------------------------------------------------------

    private fun clean(raw: String?, lang: String = "en", i18n: I18n? = null): String {
        val s = jsTrim(if (lang == "en") jsLower(raw ?: "") else (i18n ?: I18n.default).fold(raw, lang))
            .replace(js("\\s+"), " ")
        // "okay" and "uh" are filler in "okay, March 14th" but the entire
        // answer in "okay" and "uh huh". Only strip a lead-in when something
        // survives it.
        if (lang == "en") {
            val stripped = jsTrim(s.replaceFirst(LEAD_FILLER, ""))
            return stripped.ifEmpty { s }
        }
        var out = s
        val table = (i18n ?: I18n.default).lexicon(lang)
        for (source in (table["lead"]?.asArray()?.items ?: emptyList()).mapNotNull { it.asString() }) {
            try {
                val next = jsTrim(out.replaceFirst(js(source), ""))
                if (next.isNotEmpty()) out = next
            } catch (_: Exception) { /* a bad table entry must not break parsing */ }
        }
        return out
    }
}
