package org.ssa.assistant.core

import org.ssa.assistant.core.js.jsLower

/**
 * Port of src/spell.js: spell a medical answer letter by letter, by voice or by
 * typing.
 *
 * The fallback for a medical answer the dictionary cannot help with: the user
 * says "b a c l o f e n" and every letter is read back. This file is only the
 * parser and the formatting; the turn overlay that starts and confirms it lives
 * in TurnController. English only, like the dictionary: the letter names and
 * the control words are English.
 */

/** The longest spelling this keeps. Nobody spells a term name in 40 letters. */
const val MAX_SPELLED = 40

/** One spelling operation: `letter` (v is a-z or 0-9), or a control. */
data class SpellOp(val t: String, val v: String? = null)

// Every phrase, in the order they are tried: three-word phrases first, so
// "that is it" is one `done` and not "that" plus letters.
private val PHRASES: List<Pair<List<String>, SpellOp>> = listOf(
    listOf("i", "am", "done") to SpellOp("done"),
    listOf("that", "is", "it") to SpellOp("done"),
    listOf("that", "is", "all") to SpellOp("done"),
    listOf("i", "dont", "know") to SpellOp("cancel"),
    listOf("double", "u") to SpellOp("letter", "w"),
    listOf("double", "you") to SpellOp("letter", "w"),
    listOf("im", "done") to SpellOp("done"),
    listOf("thats", "it") to SpellOp("done"),
    listOf("thats", "all") to SpellOp("done"),
    listOf("all", "done") to SpellOp("done"),
    listOf("never", "mind") to SpellOp("cancel"),
    listOf("not", "sure") to SpellOp("cancel"),
    listOf("scratch", "that") to SpellOp("back"),
    listOf("word", "break") to SpellOp("space"),
)

// Single control words. "done" and "cancel" end the parse at once.
private val CONTROLS: Map<String, SpellOp> = mapOf(
    "done" to SpellOp("done"), "finished" to SpellOp("done"), "finish" to SpellOp("done"),
    "cancel" to SpellOp("cancel"), "nevermind" to SpellOp("cancel"), "stop" to SpellOp("cancel"),
    "space" to SpellOp("space"),
    "dash" to SpellOp("dash"), "hyphen" to SpellOp("dash"),
    "apostrophe" to SpellOp("apostrophe"),
    "delete" to SpellOp("back"), "backspace" to SpellOp("back"), "undo" to SpellOp("back"),
)

// Hesitation and politeness, and the words around a letter ("the letter z",
// "capital b"). Ignored, never spelled.
private val FILLER: Set<String> = setOf(
    "um", "uh", "er", "erm", "and", "then", "please", "okay", "ok", "yes", "yeah",
    "no", "nope", "correct", "right", "letter", "the", "capital", "small",
    "uppercase", "lowercase",
)

// The English names of the letters. "see" is c, not the letter sequence s-e-e.
private val LETTER_NAMES: Map<String, String> = mapOf(
    "ay" to "a",
    "be" to "b", "bee" to "b",
    "see" to "c", "sea" to "c", "cee" to "c",
    "dee" to "d",
    "ee" to "e",
    "ef" to "f", "eff" to "f",
    "gee" to "g",
    "aitch" to "h", "haitch" to "h",
    "eye" to "i",
    "jay" to "j",
    "kay" to "k",
    "el" to "l", "ell" to "l",
    "em" to "m",
    "en" to "n",
    "oh" to "o",
    "pee" to "p", "pea" to "p",
    "cue" to "q", "queue" to "q",
    "ar" to "r", "are" to "r",
    "es" to "s", "ess" to "s",
    "tee" to "t", "tea" to "t",
    "you" to "u",
    "vee" to "v",
    "ex" to "x",
    "why" to "y", "wye" to "y",
    "zee" to "z", "zed" to "z",
)

private val NUMBER_WORDS: Map<String, String> = mapOf(
    "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
    "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
)

/** The tokens the parser walks: folded to ASCII, punctuation as separators. */
private fun tokensOf(text: String?): List<String> {
    val folded = jsLower(nfkd(text ?: ""))
        .replace(Regex("[\\u0300-\\u036f'\u2019]"), "")   // drop accents and apostrophes ("don't" -> "dont")
        .replace(Regex("[^a-z0-9]+"), " ")               // every other character separates
    return folded.trim().split(" ").filter { it.isNotEmpty() }
}

/**
 * Parse one utterance into spelling operations. Nothing after the first `done`
 * or `cancel` is parsed.
 */
fun parseSpelling(text: String?): List<SpellOp> {
    val tokens = tokensOf(text)
    val ops = mutableListOf<SpellOp>()
    var i = 0
    while (i < tokens.size) {
        // 1. Phrases, longest first.
        var phrase: Pair<List<String>, SpellOp>? = null
        for (p in PHRASES) {
            if (p.first.withIndex().all { (k, w) -> tokens.getOrNull(i + k) == w }) { phrase = p; break }
        }
        if (phrase != null) {
            ops.add(phrase.second)
            i += phrase.first.size
            if (phrase.second.t == "done" || phrase.second.t == "cancel") return ops
            continue
        }

        // 2. "b as in boy" spells b: skip the two words and the example.
        if (tokens.getOrNull(i) == "as" && tokens.getOrNull(i + 1) == "in") { i += 3; continue }

        val token = tokens[i]
        i += 1

        // 3. Single control words.
        val control = CONTROLS[token]
        if (control != null) {
            ops.add(control)
            if (control.t == "done" || control.t == "cancel") return ops
            continue
        }

        // 4. Filler.
        if (token in FILLER) continue

        // 5. Letter names.
        val name = LETTER_NAMES[token]
        if (name != null) { ops.add(SpellOp("letter", name)); continue }

        // 6. Number words.
        val digit = NUMBER_WORDS[token]
        if (digit != null) { ops.add(SpellOp("letter", digit)); continue }

        // 7. Anything else: one letter per character. Covers a single letter, a
        // digit, "b12", and a helper typing the whole word.
        for (c in token) ops.add(SpellOp("letter", c.toString()))
    }
    return ops
}

/**
 * Apply ops to a spelling so far. Stops at the first `done` or `cancel`.
 * Nothing more is appended once the spelling reaches MAX_SPELLED; a delete
 * still works, so a mistake at the limit can be corrected.
 */
fun applySpelling(spelled: String, ops: List<SpellOp>): String {
    var out = spelled
    for (op in ops) {
        if (op.t == "done" || op.t == "cancel") break
        if (op.t == "back") { out = out.dropLast(1); continue }
        if (out.length >= MAX_SPELLED) continue
        when (op.t) {
            "letter" -> out += op.v ?: ""
            "space" -> if (out.isNotEmpty() && !out.endsWith(" ")) out += " "
            "dash" -> out += "-"
            "apostrophe" -> out += "'"
        }
    }
    return out
}

/**
 * The answer a finished spelling writes, or null when there is no letter or
 * digit in it. The first character is capitalised and the rest lowercased,
 * the same shape the dictionary offer writes ("Baclofen", "Covid-19").
 */
fun spelledValue(spelled: String?): String? {
    val s = (spelled ?: "").replace(Regex("\\s+"), " ").trim()
    if (!Regex("[a-z0-9]", RegexOption.IGNORE_CASE).containsMatchIn(s)) return null
    return s.first().uppercaseChar() + s.substring(1).lowercase()
}

/**
 * The spelling as it is spoken ("B A C L O F E N", "C O V I D dash 1 9") or
 * shown ("B A C L O F E N", "C O V I D - 1 9"). Words are separated by a
 * comma in speech and a slash on screen. An empty spelling gives "".
 */
fun spellLetters(spelled: String?, style: String): String {
    val screen = style == "screen"
    val dash = if (screen) "-" else "dash"
    val apostrophe = if (screen) "'" else "apostrophe"
    val between = if (screen) " / " else ", "
    val words = (spelled ?: "").lowercase().split(" ").filter { it.isNotEmpty() }
    return words.joinToString(between) { word ->
        word.map { c ->
            when {
                c in 'a'..'z' -> c.uppercaseChar().toString()
                c in '0'..'9' -> c.toString()
                c == '-' -> dash
                c == '\'' -> apostrophe
                else -> c.toString()
            }
        }.joinToString(" ")
    }
}
