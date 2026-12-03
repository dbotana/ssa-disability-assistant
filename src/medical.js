// Match a transcribed medical word by sound and spelling against the pinned
// on-device dictionary (data/medical/terms.tsv -> src/medical-terms.js).
//
// The rule the owner set (TODO.md, "medical terms and medicine names"): a match
// is only ever *offered*, never substituted. A false offer costs one "no", not
// a wrong form, so the thresholds here are deliberately permissive; the user's
// "yes" is what commits the dictionary spelling.
//
// This is a small phonetic key of our own plus a Levenshtein distance, not a
// full Double Metaphone: the task said "e.g.", about forty lines port to Kotlin
// exactly, and the golden pins them. No DOM, no IO, no network.

import { MEDICAL_TERMS } from './medical-terms.js';

/**
 * Words a read-back must not spell: they are everyday, not names. The spelled
 * word is the longest one left, so a dose ("milligrams"), a frequency, or "I
 * don't know" / "I'm allergic to" must not win over the name itself.
 */
export const SPELL_SKIP = new Set([
  'none', 'nothing', 'nope', 'known', 'unknown', 'sure', 'have', 'with',
  'that', 'this', 'from', 'every', 'daily', 'morning', 'night', 'take',
  'pill', 'pills', 'tablet', 'tablets',
  'dont', 'know', 'remember', 'think',
  'allergic', 'allergy', 'allergies',
  'milligram', 'milligrams', 'microgram', 'micrograms', 'units',
  'once', 'twice', 'times', 'week', 'weekly', 'evening', 'bedtime', 'needed'
]);

/** ASCII lowercase letters only: NFKD, lowercased, everything else dropped. */
export function normalizeWord(word) {
  return String(word ?? '').normalize('NFKD').toLowerCase().replace(/[^a-z]/g, '');
}

// How many edits a window may be from a term, by the longer of the two lengths.
// A missing or added letter is one edit; a word the transcriber split into two
// ("back loafin") has the space removed before counting, so it costs none.
const MAX_EDITS_SHORT = 2;   // 5-6 letters: "poland"/"pollen" is 3, rejected
const MAX_EDITS_MID = 3;     // 7-8 letters
const MAX_EDITS_LONG = 4;    // 9 or more: "backofthem"/"baclofen" is 4, accepted

/** The edit bound for a pair whose longer side is `length` letters. */
function editBound(length) {
  if (length >= 9) return MAX_EDITS_LONG;
  if (length >= 7) return MAX_EDITS_MID;
  return MAX_EDITS_SHORT;
}

// Sound classes: each family sounds and looks alike to a transcriber.
const SOUND_CLASSES = new Map([
  ['b', '1'], ['f', '1'], ['p', '1'], ['v', '1'],
  ['c', '2'], ['g', '2'], ['j', '2'], ['k', '2'], ['q', '2'], ['s', '2'], ['x', '2'], ['z', '2'], ['X', '2'],
  ['d', '3'], ['t', '3'], ['0', '3'],
  ['l', '4'],
  ['m', '5'], ['n', '5'],
  ['r', '6']
]);

/**
 * The phonetic key, at most six characters: the first letter, then each sound
 * class once when it changes. Vowels, h, w and y carry no class, so they only
 * break a run of the same class.
 */
export function soundKey(word) {
  const w = normalizeWord(word);
  if (!w) return '';

  // One left-to-right digraph scan. Each rule is here because the transcriber
  // writes the sound with those letters: "ph" for f, "ck" for k, "th" for the
  // dental sound, a silent "gh", a silent leading k or w, and a silent final b.
  const r = [];
  for (let i = 0; i < w.length;) {
    const pair = w.slice(i, i + 2);
    let next = null;
    if (i === 0 && pair === 'kn') next = 'n';
    else if (i === 0 && pair === 'wr') next = 'r';
    else if (pair === 'ph') next = 'f';
    else if (pair === 'ck') next = 'k';
    else if (pair === 'qu') next = 'k';
    else if (pair === 'gh') next = '';
    else if (pair === 'wh') next = 'w';
    else if (pair === 'th') next = '0';
    else if (pair === 'sh') next = 'X';
    else if (pair === 'ch') next = 'X';
    else if (pair === 'dg') next = 'j';
    else if (i === w.length - 2 && pair === 'mb') next = 'm';
    else if (i === w.length - 2 && pair === 'mn') next = 'm';

    if (next !== null) {
      if (next) r.push(next);
      i += 2;
    } else {
      r.push(w[i]);
      i += 1;
    }
  }
  if (!r.length) return '';

  // The first letter is always kept, even a digit or "X"; then a class is
  // appended only when it differs from the class just before it.
  let key = r[0];
  let prev = SOUND_CLASSES.get(r[0]) ?? null;
  for (let i = 1; i < r.length; i++) {
    const c = SOUND_CLASSES.get(r[i]) ?? null;
    if (c === null) { prev = null; continue; }
    if (c !== prev) { key += c; prev = c; }
  }
  return key.slice(0, 6);
}

/** Plain Levenshtein distance: insert, delete and substitute each cost 1. */
export function editDistance(a, b) {
  const s = String(a ?? '');
  const t = String(b ?? '');
  if (!s.length) return t.length;
  if (!t.length) return s.length;
  let prev = Array.from({ length: t.length + 1 }, (_, j) => j);
  for (let i = 1; i <= s.length; i++) {
    const row = [i];
    for (let j = 1; j <= t.length; j++) {
      const cost = s[i - 1] === t[j - 1] ? 0 : 1;
      row[j] = Math.min(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + cost);
    }
    prev = row;
  }
  return prev[t.length];
}

/**
 * The kinds each question kind looks in. A drug allergy is still a drug; a
 * condition is never an allergy ("smoke" must not be offered as "stroke").
 */
function scopeFor(kind) {
  if (kind === 'drug') return ['drug'];
  if (kind === 'condition') return ['condition'];
  if (kind === 'allergy') return ['allergy', 'drug'];
  return null;
}

// A word: letters in any script, their combining marks, and apostrophes. An
// accented letter ("Sjögren", typed) stays inside its word; normalizeWord folds
// it to ASCII for matching.
const WORD = /[\p{L}\p{M}']+/gu;

/** Every maximal run of word characters, with its UTF-16 offsets. */
function tokensOf(value) {
  const tokens = [];
  for (const m of String(value).matchAll(WORD)) {
    tokens.push({ text: m[0], start: m.index, end: m.index + m[0].length });
  }
  return tokens;
}

// A transcriber writes the c sound with c, k or s ("serebral palsy",
// "klonazepam"), so the first letter may differ among these three. Such a
// pair needs six letters on both sides and a sound key one edit away at most.
const FIRST_SOUND = new Set(['c', 'k', 's']);
const RELAXED_MIN_LETTERS = 6;
const RELAXED_MAX_KEY_EDITS = 1;

/**
 * Match `value` against the dictionary, or return null when there is nothing to
 * offer. Scope is set by the question's `medical` kind.
 *
 * `firstLetter: 'exact'` keeps the first letter exact and is for measurement
 * only (tools/medical-false-offers.mjs); the app always uses the default.
 *
 * @returns {{ heard: string, term: string, start: number, end: number, distance: number } | null}
 */
export function matchMedical(value, { kind, terms = MEDICAL_TERMS, firstLetter = 'cks' } = {}) {
  if (typeof value !== 'string') return null;
  const scope = scopeFor(kind);
  if (!scope) return null;

  const inScope = terms.filter(t => scope.includes(t.kind));
  if (!inScope.length) return null;
  const byLetters = inScope.map(t => ({ term: t.term, letters: normalizeWord(t.term) }));
  const known = new Set(inScope.map(t => t.term));

  const tokens = tokensOf(value);
  if (!tokens.length) return null;

  // Windows of one to four consecutive tokens: the transcriber splits one name
  // into two or three words ("back loafin", "back of them"). `phrase` is the
  // window's words as written, `letters` the same with the spaces removed.
  const windows = [];
  for (let i = 0; i < tokens.length; i++) {
    for (let n = 1; n <= 4 && i + n <= tokens.length; n++) {
      const slice = tokens.slice(i, i + n);
      windows.push({
        first: i,
        last: i + n - 1,
        phrase: slice.map(t => normalizeWord(t.text)).join(' '),
        letters: normalizeWord(slice.map(t => t.text).join('')),
        start: slice[0].start,
        end: slice[n - 1].end
      });
    }
  }

  // Words that already name a known term, spaced as the term is, are right and
  // are left alone; the rest of the answer can still be offered ("penicilin
  // and peanuts"). Its plural or singular is the same answer ("Migraines",
  // "Peanut"). A known name split in the wrong place ("Gaba pentin") is not
  // right: its letters match at distance 0, so it is offered below.
  const isKnown = p => known.has(p) || known.has(`${p}s`) || (p.endsWith('s') && known.has(p.slice(0, -1)));
  const settled = new Set();
  for (const w of windows) {
    if (!isKnown(w.phrase)) continue;
    for (let i = w.first; i <= w.last; i++) settled.add(i);
  }

  const candidates = [];
  for (const w of windows) {
    if (w.letters.length < 5) continue;
    let overlaps = false;
    for (let i = w.first; i <= w.last; i++) if (settled.has(i)) overlaps = true;
    if (overlaps) continue;
    for (const t of byLetters) {
      const sameFirst = w.letters[0] === t.letters[0];
      const relaxed = !sameFirst && firstLetter === 'cks'
        && FIRST_SOUND.has(w.letters[0]) && FIRST_SOUND.has(t.letters[0]);
      if (!sameFirst && !relaxed) continue;
      if (relaxed && (w.letters.length < RELAXED_MIN_LETTERS || t.letters.length < RELAXED_MIN_LETTERS)) continue;
      if (w.letters.length >= 6 && t.letters.length >= 6 && w.letters[1] !== t.letters[1]) continue;
      const ratio = w.letters.length / t.letters.length;
      if (ratio < 0.6 || ratio > 1.6) continue;
      const distance = editDistance(w.letters, t.letters);
      if (distance > editBound(Math.max(w.letters.length, t.letters.length))) continue;
      if (editDistance(soundKey(w.letters), soundKey(t.letters)) > (relaxed ? RELAXED_MAX_KEY_EDITS : 2)) continue;
      candidates.push({ start: w.start, end: w.end, term: t.term, distance });
    }
  }
  if (!candidates.length) return null;

  // Closest spelling wins; a tie between different terms is too ambiguous to
  // offer. Among the same term, the earliest window is the readable one.
  const best = Math.min(...candidates.map(c => c.distance));
  const nearest = candidates.filter(c => c.distance === best);
  if (new Set(nearest.map(c => c.term)).size > 1) return null;
  nearest.sort((a, b) => a.start - b.start || b.end - a.end);
  const pick = nearest[0];
  return {
    heard: value.slice(pick.start, pick.end),
    term: pick.term,
    start: pick.start,
    end: pick.end,
    distance: pick.distance
  };
}

/** The value with the offered match in place of what was heard. */
export function applyMatch(value, match) {
  if (!match) return value;
  const replacement = /[A-Z]/.test(value[match.start] ?? '')
    ? match.term.charAt(0).toUpperCase() + match.term.slice(1)
    : match.term;
  return value.slice(0, match.start) + replacement + value.slice(match.end);
}

/** The word a read-back spells: the longest non-skip word of four or more. */
export function keptWord(value) {
  if (typeof value !== 'string') return null;
  let best = null;
  for (const m of value.matchAll(WORD)) {
    const word = m[0].replace(/'/g, '');
    if (word.length < 4 || SPELL_SKIP.has(word.toLowerCase())) continue;
    if (!best || word.length > best.length) best = word;
  }
  return best;
}

/**
 * Spell a word letter by letter: "B A C L O F E N" or "B-A-C-L-O-F-E-N". A
 * term of several words is spelled word by word, with a pause between words in
 * speech ("C E R E B R A L, P A L S Y") and a space on screen
 * ("C-E-R-E-B-R-A-L P-A-L-S-Y"), so the offer spells every word it would write.
 */
export function spellWord(word, style) {
  const words = String(word ?? '').normalize('NFKD').toUpperCase().split(/\s+/)
    .map(w => w.replace(/[^A-Z]/g, ''))
    .filter(Boolean);
  const letters = style === 'screen' ? '-' : ' ';
  const between = style === 'screen' ? ' ' : ', ';
  return words.map(w => w.split('').join(letters)).join(between);
}
