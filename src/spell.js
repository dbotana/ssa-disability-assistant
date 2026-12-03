// Spell a word letter by letter, by voice or by typing.
//
// The fallback for a medical answer the dictionary cannot help with: the user
// says "b a c l o f e n" and every letter is read back. This module is only the
// parser and the formatting; the turn overlay that starts and confirms it lives
// in src/turn.js. English only, like the dictionary: the letter names and the
// control words are English. No DOM, no IO, no network.

/** The longest spelling this keeps. Nobody spells a term name in 40 letters. */
export const MAX_SPELLED = 40;

// Every phrase, in the order they are tried: three-word phrases first, so
// "that is it" is one `done` and not "that" plus letters.
const PHRASES = [
  [['i', 'am', 'done'], { t: 'done' }],
  [['that', 'is', 'it'], { t: 'done' }],
  [['that', 'is', 'all'], { t: 'done' }],
  [['i', 'dont', 'know'], { t: 'cancel' }],
  [['double', 'u'], { t: 'letter', v: 'w' }],
  [['double', 'you'], { t: 'letter', v: 'w' }],
  [['im', 'done'], { t: 'done' }],
  [['thats', 'it'], { t: 'done' }],
  [['thats', 'all'], { t: 'done' }],
  [['all', 'done'], { t: 'done' }],
  [['never', 'mind'], { t: 'cancel' }],
  [['not', 'sure'], { t: 'cancel' }],
  [['scratch', 'that'], { t: 'back' }],
  [['word', 'break'], { t: 'space' }]
];

// Single control words. "done" and "cancel" end the parse at once.
const CONTROLS = new Map([
  ['done', { t: 'done' }], ['finished', { t: 'done' }], ['finish', { t: 'done' }],
  ['cancel', { t: 'cancel' }], ['nevermind', { t: 'cancel' }], ['stop', { t: 'cancel' }],
  ['space', { t: 'space' }],
  ['dash', { t: 'dash' }], ['hyphen', { t: 'dash' }],
  ['apostrophe', { t: 'apostrophe' }],
  ['delete', { t: 'back' }], ['backspace', { t: 'back' }], ['undo', { t: 'back' }]
]);

// Hesitation and politeness, and the words around a letter ("the letter z",
// "capital b"). Ignored, never spelled.
const FILLER = new Set([
  'um', 'uh', 'er', 'erm', 'and', 'then', 'please', 'okay', 'ok', 'yes', 'yeah',
  'no', 'nope', 'correct', 'right', 'letter', 'the', 'capital', 'small',
  'uppercase', 'lowercase'
]);

// The English names of the letters. "see" is c, not the letter sequence s-e-e.
const LETTER_NAMES = new Map([
  ['ay', 'a'],
  ['be', 'b'], ['bee', 'b'],
  ['see', 'c'], ['sea', 'c'], ['cee', 'c'],
  ['dee', 'd'],
  ['ee', 'e'],
  ['ef', 'f'], ['eff', 'f'],
  ['gee', 'g'],
  ['aitch', 'h'], ['haitch', 'h'],
  ['eye', 'i'],
  ['jay', 'j'],
  ['kay', 'k'],
  ['el', 'l'], ['ell', 'l'],
  ['em', 'm'],
  ['en', 'n'],
  ['oh', 'o'],
  ['pee', 'p'], ['pea', 'p'],
  ['cue', 'q'], ['queue', 'q'],
  ['ar', 'r'], ['are', 'r'],
  ['es', 's'], ['ess', 's'],
  ['tee', 't'], ['tea', 't'],
  ['you', 'u'],
  ['vee', 'v'],
  ['ex', 'x'],
  ['why', 'y'], ['wye', 'y'],
  ['zee', 'z'], ['zed', 'z']
]);

const NUMBER_WORDS = new Map([
  ['zero', '0'], ['one', '1'], ['two', '2'], ['three', '3'], ['four', '4'],
  ['five', '5'], ['six', '6'], ['seven', '7'], ['eight', '8'], ['nine', '9']
]);

/** The tokens the parser walks: folded to ASCII, punctuation as separators. */
function tokensOf(text) {
  return String(text ?? '').normalize('NFKD').toLowerCase()
    .replace(/[\u0300-\u036f'’]/g, '')      // drop combining accents and apostrophes ("don't" -> "dont")
    .replace(/[^a-z0-9]+/g, ' ')            // every other character separates
    .trim().split(' ').filter(Boolean);
}

/**
 * Parse one utterance into spelling operations.
 *
 * @returns {Array<{ t: string, v?: string }>} ops: `letter` (v is one
 *   character a-z or 0-9), `space`, `dash`, `apostrophe`, `back`, `done`,
 *   `cancel`. Nothing after the first `done` or `cancel` is parsed.
 */
export function parseSpelling(text) {
  const tokens = tokensOf(text);
  const ops = [];
  let i = 0;
  while (i < tokens.length) {
    // 1. Phrases, longest first.
    let phrase = null;
    for (const [words, op] of PHRASES) {
      if (words.every((w, k) => tokens[i + k] === w)) { phrase = [words, op]; break; }
    }
    if (phrase) {
      ops.push(phrase[1]);
      i += phrase[0].length;
      if (phrase[1].t === 'done' || phrase[1].t === 'cancel') return ops;
      continue;
    }

    // 2. "b as in boy" spells b: skip the two words and the example.
    if (tokens[i] === 'as' && tokens[i + 1] === 'in') { i += 3; continue; }

    const token = tokens[i];
    i += 1;

    // 3. Single control words.
    const control = CONTROLS.get(token);
    if (control) {
      ops.push(control);
      if (control.t === 'done' || control.t === 'cancel') return ops;
      continue;
    }

    // 4. Filler.
    if (FILLER.has(token)) continue;

    // 5. Letter names.
    const name = LETTER_NAMES.get(token);
    if (name) { ops.push({ t: 'letter', v: name }); continue; }

    // 6. Number words.
    const digit = NUMBER_WORDS.get(token);
    if (digit) { ops.push({ t: 'letter', v: digit }); continue; }

    // 7. Anything else: one letter per character. Covers a single letter, a
    // digit, "b12", and a helper typing the whole word.
    for (const c of token) ops.push({ t: 'letter', v: c });
  }
  return ops;
}

/**
 * Apply ops to a spelling so far. Stops at the first `done` or `cancel`.
 * Nothing more is appended once the spelling reaches MAX_SPELLED; a delete
 * still works, so a mistake at the limit can be corrected.
 */
export function applySpelling(spelled, ops) {
  let out = String(spelled ?? '');
  for (const op of ops) {
    if (op.t === 'done' || op.t === 'cancel') break;
    if (op.t === 'back') { out = out.slice(0, -1); continue; }
    if (out.length >= MAX_SPELLED) continue;
    if (op.t === 'letter') out += op.v;
    else if (op.t === 'space') { if (out && !out.endsWith(' ')) out += ' '; }
    else if (op.t === 'dash') out += '-';
    else if (op.t === 'apostrophe') out += "'";
  }
  return out;
}

/**
 * The answer a finished spelling writes, or null when there is no letter or
 * digit in it. The first character is capitalised and the rest lowercased,
 * the same shape the dictionary offer writes ("Baclofen", "Covid-19").
 */
export function spelledValue(spelled) {
  const s = String(spelled ?? '').replace(/\s+/g, ' ').trim();
  if (!/[a-z0-9]/i.test(s)) return null;
  return s.charAt(0).toUpperCase() + s.slice(1).toLowerCase();
}

/**
 * The spelling as it is spoken ("B A C L O F E N", "C O V I D dash 1 9") or
 * shown ("B A C L O F E N", "C O V I D - 1 9"). Words are separated by a
 * comma in speech and a slash on screen. An empty spelling gives ''.
 */
export function spellLetters(spelled, style) {
  const words = String(spelled ?? '').toLowerCase().split(' ').filter(Boolean);
  const dash = style === 'screen' ? '-' : 'dash';
  const apostrophe = style === 'screen' ? "'" : 'apostrophe';
  const between = style === 'screen' ? ' / ' : ', ';
  return words.map(word => [...word].map(c => {
    if (c >= 'a' && c <= 'z') return c.toUpperCase();
    if (c >= '0' && c <= '9') return c;
    if (c === '-') return dash;
    if (c === "'") return apostrophe;
    return c;
  }).join(' ')).join(between);
}
