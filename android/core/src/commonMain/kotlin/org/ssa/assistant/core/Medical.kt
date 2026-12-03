package org.ssa.assistant.core

/**
 * Port of src/medical.js: match a transcribed medical word by sound and
 * spelling against the pinned dictionary (tools/schema.json `medicalTerms`,
 * generated from data/medical/terms.tsv).
 *
 * A match is only ever *offered*, never substituted. A false offer costs one
 * "no", not a wrong form, so the thresholds are deliberately permissive; the
 * user's "yes" is what commits the dictionary spelling.
 */

/**
 * Words a read-back must not spell: they are everyday, not names. The spelled
 * word is the longest one left, so a dose ("milligrams"), a frequency, or "I
 * don't know" / "I'm allergic to" must not win over the name itself.
 */
val SPELL_SKIP: Set<String> = setOf(
    "none", "nothing", "nope", "known", "unknown", "sure", "have", "with",
    "that", "this", "from", "every", "daily", "morning", "night", "take",
    "pill", "pills", "tablet", "tablets",
    "dont", "know", "remember", "think",
    "allergic", "allergy", "allergies",
    "milligram", "milligrams", "microgram", "micrograms", "units",
    "once", "twice", "times", "week", "weekly", "evening", "bedtime", "needed"
)

/** One entry of the pinned dictionary. */
data class MedicalTerm(val term: String, val kind: String)

/** One offered correction: what was heard, the term, and where, in UTF-16 offsets. */
data class MedicalMatch(
    val heard: String,
    val term: String,
    val start: Int,
    val end: Int,
    val distance: Int,
)

/** ASCII lowercase letters only: NFKD, lowercased, everything else dropped. */
fun normalizeWord(word: String): String =
    nfkd(word).lowercase().filter { it in 'a'..'z' }

// How many edits a window may be from a term, by the longer of the two lengths.
// A missing or added letter is one edit; a word the transcriber split into two
// ("back loafin") has the space removed before counting, so it costs none.
private const val MAX_EDITS_SHORT = 2   // 5-6 letters: "poland"/"pollen" is 3, rejected
private const val MAX_EDITS_MID = 3     // 7-8 letters
private const val MAX_EDITS_LONG = 4    // 9 or more: "backofthem"/"baclofen" is 4, accepted

private fun editBound(length: Int): Int = when {
    length >= 9 -> MAX_EDITS_LONG
    length >= 7 -> MAX_EDITS_MID
    else -> MAX_EDITS_SHORT
}

// A transcriber writes the c sound with c, k or s ("serebral palsy",
// "klonazepam"), so the first letter may differ among these three. Such a pair
// needs six letters on both sides and a sound key one edit away at most.
private val FIRST_SOUND: Set<Char> = setOf('c', 'k', 's')
private const val RELAXED_MIN_LETTERS = 6
private const val RELAXED_MAX_KEY_EDITS = 1

// Sound classes: each family sounds and looks alike to a transcriber.
private val SOUND_CLASSES: Map<Char, Char> = mapOf(
    'b' to '1', 'f' to '1', 'p' to '1', 'v' to '1',
    'c' to '2', 'g' to '2', 'j' to '2', 'k' to '2', 'q' to '2', 's' to '2', 'x' to '2', 'z' to '2',
    'X' to '2',
    'd' to '3', 't' to '3', '0' to '3',
    'l' to '4',
    'm' to '5', 'n' to '5',
    'r' to '6'
)

/**
 * The phonetic key, at most six characters: the first letter, then each sound
 * class once when it changes. Vowels, h, w and y carry no class, so they only
 * break a run of the same class.
 */
fun soundKey(word: String): String {
    val w = normalizeWord(word)
    if (w.isEmpty()) return ""

    // One left-to-right digraph scan. Each rule is here because the transcriber
    // writes the sound with those letters: "ph" for f, "ck" for k, "th" for the
    // dental sound, a silent "gh", a silent leading k or w, and a silent final b.
    val r = StringBuilder()
    var i = 0
    while (i < w.length) {
        val pair = if (i + 1 < w.length) w.substring(i, i + 2) else w.substring(i)
        val atEnd = i == w.length - 2
        val next: String? = when {
            i == 0 && pair == "kn" -> "n"
            i == 0 && pair == "wr" -> "r"
            pair == "ph" -> "f"
            pair == "ck" -> "k"
            pair == "qu" -> "k"
            pair == "gh" -> ""
            pair == "wh" -> "w"
            pair == "th" -> "0"
            pair == "sh" -> "X"
            pair == "ch" -> "X"
            pair == "dg" -> "j"
            atEnd && pair == "mb" -> "m"
            atEnd && pair == "mn" -> "m"
            else -> null
        }
        if (next != null) {
            r.append(next)
            i += 2
        } else {
            r.append(w[i])
            i += 1
        }
    }
    if (r.isEmpty()) return ""

    // The first letter is always kept, even a digit or "X"; then a class is
    // appended only when it differs from the class just before it.
    var key = r[0].toString()
    var prev = SOUND_CLASSES[r[0]]
    for (j in 1 until r.length) {
        val c = SOUND_CLASSES[r[j]]
        if (c == null) { prev = null; continue }
        if (c != prev) { key += c; prev = c }
    }
    return key.take(6)
}

/** Plain Levenshtein distance: insert, delete and substitute each cost 1. */
fun editDistance(a: String, b: String): Int {
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        row[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            row[j] = minOf(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + cost)
        }
        prev = row
    }
    return prev[b.length]
}

/**
 * The kinds each question kind looks in. A drug allergy is still a drug; a
 * condition is never an allergy ("smoke" must not be offered as "stroke").
 */
private fun scopeFor(kind: String): List<String>? = when (kind) {
    "drug" -> listOf("drug")
    "condition" -> listOf("condition")
    "allergy" -> listOf("allergy", "drug")
    else -> null
}

// A word: letters in any script, their combining marks, and apostrophes. An
// accented letter ("Sjögren", typed) stays inside its word; normalizeWord folds
// it to ASCII for matching.
private val TOKEN = Regex("[\\p{L}\\p{M}']+")

private data class Token(val text: String, val start: Int, val end: Int)

private data class Window(
    val first: Int,
    val last: Int,
    val phrase: String,
    val letters: String,
    val start: Int,
    val end: Int,
)

private data class Candidate(val start: Int, val end: Int, val term: String, val distance: Int)

/**
 * Match [value] against the dictionary, or return null when there is nothing to
 * offer. Scope is set by the question's `medical` kind.
 */
fun matchMedical(value: String, kind: String, terms: List<MedicalTerm>): MedicalMatch? {
    val scope = scopeFor(kind) ?: return null

    val inScope = terms.filter { it.kind in scope }
    if (inScope.isEmpty()) return null
    val byLetters = inScope.map { it.term to normalizeWord(it.term) }
    val known = inScope.map { it.term }.toSet()

    val tokens = TOKEN.findAll(value).map {
        Token(it.value, it.range.first, it.range.last + 1)
    }.toList()
    if (tokens.isEmpty()) return null

    // Windows of one to four consecutive tokens: the transcriber splits one name
    // into two or three words ("back loafin", "back of them"). `phrase` is the
    // window's words as written, `letters` the same with the spaces removed.
    val windows = mutableListOf<Window>()
    for (i in tokens.indices) {
        for (n in 1..4) {
            if (i + n > tokens.size) break
            val slice = tokens.subList(i, i + n)
            windows.add(
                Window(
                    first = i,
                    last = i + n - 1,
                    phrase = slice.joinToString(" ") { normalizeWord(it.text) },
                    letters = normalizeWord(slice.joinToString("") { it.text }),
                    start = slice.first().start,
                    end = slice.last().end,
                )
            )
        }
    }

    // Words that already name a known term, spaced as the term is, are right and
    // are left alone; the rest of the answer can still be offered ("penicilin
    // and peanuts"). Its plural or singular is the same answer ("Migraines",
    // "Peanut"). A known name split in the wrong place ("Gaba pentin") is not
    // right: its letters match at distance 0, so it is offered below.
    fun isKnown(p: String): Boolean =
        p in known || "${p}s" in known || (p.endsWith("s") && p.dropLast(1) in known)
    val settled = mutableSetOf<Int>()
    for (w in windows) {
        if (!isKnown(w.phrase)) continue
        for (i in w.first..w.last) settled.add(i)
    }

    val candidates = mutableListOf<Candidate>()
    for (w in windows) {
        if (w.letters.length < 5) continue
        if ((w.first..w.last).any { it in settled }) continue
        for ((term, termLetters) in byLetters) {
            // A transcriber writes the c sound with c, k or s ("serebral
            // palsy", "klonazepam"), so the first letter may differ among
            // these three. Such a pair needs six letters on both sides and a
            // sound key one edit away at most.
            val sameFirst = w.letters[0] == termLetters[0]
            val relaxed = !sameFirst &&
                FIRST_SOUND.contains(w.letters[0]) && FIRST_SOUND.contains(termLetters[0])
            if (!sameFirst && !relaxed) continue
            if (relaxed && (w.letters.length < RELAXED_MIN_LETTERS || termLetters.length < RELAXED_MIN_LETTERS)) continue
            if (w.letters.length >= 6 && termLetters.length >= 6 && w.letters[1] != termLetters[1]) continue
            val ratio = w.letters.length.toDouble() / termLetters.length.toDouble()
            if (ratio < 0.6 || ratio > 1.6) continue
            val distance = editDistance(w.letters, termLetters)
            if (distance > editBound(maxOf(w.letters.length, termLetters.length))) continue
            val keyEdits = if (relaxed) RELAXED_MAX_KEY_EDITS else 2
            if (editDistance(soundKey(w.letters), soundKey(termLetters)) > keyEdits) continue
            candidates.add(Candidate(w.start, w.end, term, distance))
        }
    }
    if (candidates.isEmpty()) return null

    // Closest spelling wins; a tie between different terms is too ambiguous to
    // offer. Among the same term, the earliest window is the readable one.
    val best = candidates.minOf { it.distance }
    val nearest = candidates.filter { it.distance == best }
    if (nearest.map { it.term }.toSet().size > 1) return null
    val pick = nearest.sortedWith(compareBy({ it.start }, { -it.end })).first()
    return MedicalMatch(
        heard = value.substring(pick.start, pick.end),
        term = pick.term,
        start = pick.start,
        end = pick.end,
        distance = pick.distance,
    )
}

/** The value with the offered match in place of what was heard. */
fun applyMatch(value: String, match: MedicalMatch?): String {
    if (match == null) return value
    val heardFirst = value.getOrNull(match.start)
    val replacement = if (heardFirst != null && heardFirst in 'A'..'Z') {
        match.term.replaceFirstChar { it.uppercaseChar() }
    } else {
        match.term
    }
    return value.substring(0, match.start) + replacement + value.substring(match.end)
}

/** The word a read-back spells: the longest non-skip word of four or more. */
fun keptWord(value: String?): String? {
    if (value == null) return null
    var best: String? = null
    for (m in TOKEN.findAll(value)) {
        val word = m.value.replace("'", "")
        if (word.length < 4 || SPELL_SKIP.contains(word.lowercase())) continue
        if (best == null || word.length > best.length) best = word
    }
    return best
}

private val SPACES = Regex("\\s+")

/**
 * Spell a word letter by letter: "B A C L O F E N" or "B-A-C-L-O-F-E-N". A
 * term of several words is spelled word by word, with a pause between words in
 * speech ("C E R E B R A L, P A L S Y") and a space on screen
 * ("C-E-R-E-B-R-A-L P-A-L-S-Y"), so the offer spells every word it would write.
 */
fun spellWord(word: String?, style: String): String {
    val words = nfkd(word ?: "").uppercase().split(SPACES)
        .map { w -> w.filter { it in 'A'..'Z' } }
        .filter { it.isNotEmpty() }
    val letters = if (style == "screen") "-" else " "
    val between = if (style == "screen") " " else ", "
    return words.joinToString(between) { w -> w.toList().joinToString(letters) }
}
