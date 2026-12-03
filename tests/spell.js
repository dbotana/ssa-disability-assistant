// The letter parser behind spelling a medical word by voice.
//
// Runs with plain `node tests/spell.js`. No DOM, no network. The same cases are
// pinned for the Kotlin port in the `spell` golden (tools/golden/index.mjs).

import {
  MAX_SPELLED, parseSpelling, applySpelling, spelledValue, spellLetters
} from '../src/spell.js';

let failures = 0;
const check = (name, cond, detail = '') => {
  if (cond) return;
  failures++;
  console.error(`FAIL ${name}${detail ? `\n     ${detail}` : ''}`);
};
const eq = (name, actual, expected) => check(name,
  JSON.stringify(actual) === JSON.stringify(expected),
  `got ${JSON.stringify(actual)}, want ${JSON.stringify(expected)}`);

const spell = (input, start = '') => applySpelling(start, parseSpelling(input));

// -- the same spelling, however it was said or typed ---------------------------

for (const input of [
  'b a c l o f e n', 'B. A. C. L. O. F. E. N.', 'B-A-C-L-O-F-E-N', 'baclofen', 'BACLOFEN'
]) {
  eq(`${JSON.stringify(input)} spells baclofen`, spell(input), 'baclofen');
}
eq('the value is capitalised once', spelledValue(spell('baclofen')), 'Baclofen');
eq('speech spells every letter', spellLetters(spell('baclofen'), 'speech'), 'B A C L O F E N');
eq('screen spells every letter', spellLetters(spell('baclofen'), 'screen'), 'B A C L O F E N');

// -- letter names --------------------------------------------------------------

eq('letter names spell letters', spell('bee ay see'), 'bac');
eq('a two-word name', spell('see e are e bee are ay el space pee ay el ess why'), 'cerebral palsy');
eq('a two-word value is capitalised once', spelledValue(spell('see e are e bee are ay el space pee ay el ess why')),
  'Cerebral palsy');
eq('speech pauses between words', spellLetters('cerebral palsy', 'speech'), 'C E R E B R A L, P A L S Y');
eq('screen separates words with a slash', spellLetters('cerebral palsy', 'screen'), 'C E R E B R A L / P A L S Y');
eq('double u is w', spell('double u'), 'w');
eq('double you is w', spell('double you'), 'w');
eq('"as in" skips its example', spell('b as in boy'), 'b');

// -- digits, dash and apostrophe -----------------------------------------------

eq('digits said as digits', spell('b 1 2'), 'b12');
eq('digits said as words', spell('b one two'), 'b12');
eq('the value of b12', spelledValue(spell('b 1 2')), 'B12');
eq('speech of b12', spellLetters('b12', 'speech'), 'B 1 2');
eq('a dash word', spell('c o v i d dash 1 9'), 'covid-19');
eq('the value of covid-19', spelledValue(spell('c o v i d dash 1 9')), 'Covid-19');
eq('speech of covid-19', spellLetters('covid-19', 'speech'), 'C O V I D dash 1 9');
eq('screen of covid-19', spellLetters('covid-19', 'screen'), 'C O V I D - 1 9');
eq('an apostrophe word', spell("c r o h n apostrophe s"), "crohn's");
eq('speech of crohn\'s', spellLetters("crohn's", 'speech'), 'C R O H N apostrophe S');

// -- filler and case -----------------------------------------------------------

eq('hesitation is ignored', spell('um b uh a'), 'ba');
eq('"the letter" is ignored', spell('the letter z'), 'z');
eq('"capital" is ignored', spell('capital b'), 'b');
eq('an accented letter folds', spell('Sjögren'), 'sjogren');

// -- done, cancel and the end of an utterance ----------------------------------

{
  const ops = parseSpelling('b a c done l o f');
  eq('the parse stops at done', ops.length, 4);
  eq('done stops the applied spelling', applySpelling('', ops), 'bac');
}
for (const input of ['done', 'finished', "that's it", 'im done', 'I am done']) {
  eq(`${JSON.stringify(input)} is one done`, parseSpelling(input), [{ t: 'done' }]);
}
for (const input of ['cancel', 'never mind', "I don't know"]) {
  eq(`${JSON.stringify(input)} is one cancel`, parseSpelling(input), [{ t: 'cancel' }]);
}

// -- deleting ------------------------------------------------------------------

eq('scratch that removes the last letter', spell('scratch that', 'bac'), 'ba');
eq('backspace twice removes two', spell('backspace backspace', 'bac'), 'b');
eq('delete on one letter leaves nothing', spell('delete', 'b'), '');

// -- spaces and nothing at all -------------------------------------------------

eq('a leading space is dropped', spell('space space a'), 'a');
eq('filler alone is no ops', parseSpelling('okay yes'), []);
eq('nothing is no ops', parseSpelling(''), []);
eq('punctuation alone is no ops', parseSpelling('???'), []);

// -- the limit -----------------------------------------------------------------

eq(`${MAX_SPELLED + 5} letters keep ${MAX_SPELLED}`,
  spell(Array.from({ length: MAX_SPELLED + 5 }, () => 'a').join(' ')).length, MAX_SPELLED);

// -- values and empty spellings ------------------------------------------------

eq('no value from nothing', spelledValue(''), null);
eq('no value from spaces', spelledValue('  '), null);
eq('no value from a dash', spelledValue('-'), null);
eq('a value keeps its inner space', spelledValue(' a  b '), 'A b');

console.log(failures ? `spell: ${failures} failure(s)` : 'spell: all checks passed');
process.exit(failures ? 1 : 0);
