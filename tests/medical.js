// The medical dictionary matcher: sound key, edit distance, and the offer.
//
// Runs with plain `node tests/medical.js`. No DOM, no network. It also checks
// that src/medical-terms.js is exactly what the generator writes from the
// pinned data/medical/terms.tsv.

import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  SPELL_SKIP, normalizeWord, soundKey, editDistance, matchMedical, applyMatch, keptWord, spellWord
} from '../src/medical.js';
import { parseTerms, renderModule } from '../tools/build-medical-terms.mjs';

const REPO = join(dirname(fileURLToPath(import.meta.url)), '..');

let failures = 0;
const check = (name, cond, detail = '') => {
  if (cond) return;
  failures++;
  console.error(`FAIL ${name}${detail ? `\n     ${detail}` : ''}`);
};
const eq = (name, actual, expected) => check(name,
  JSON.stringify(actual) === JSON.stringify(expected),
  `got ${JSON.stringify(actual)}, want ${JSON.stringify(expected)}`);

const offer = (value, kind) => matchMedical(value, { kind });
const termOf = (value, kind) => offer(value, kind)?.term ?? null;

// -- normalization and the sound key ------------------------------------------

eq('normalizeWord keeps ASCII letters', normalizeWord("Bác-lofen! 2"), 'baclofen');
eq('normalizeWord of nothing', normalizeWord(''), '');

eq('soundKey(backloafin)', soundKey('backloafin'), 'b2415');
eq('soundKey(baclofen)', soundKey('baclofen'), 'b2415');
eq('soundKey(backofthem)', soundKey('backofthem'), 'b2135');
check('soundKey is at most six characters', soundKey('methylphenidate').length <= 6, soundKey('methylphenidate'));
eq('soundKey keeps the first letter even when it is a class', soundKey('thomas'), '052');
eq('soundKey drops a silent gh', soundKey('right'), soundKey('rit'));
eq('soundKey maps ph to f', soundKey('pharmacy')[0], 'f');
eq('soundKey maps a leading kn', soundKey('knife'), 'n1');
eq('soundKey maps a leading wr', soundKey('write'), 'r3');
eq('soundKey maps a silent final mb', soundKey('lamb'), soundKey('lam'));

// -- edit distance -------------------------------------------------------------

eq('editDistance(backloafin, baclofen)', editDistance('backloafin', 'baclofen'), 3);
eq('editDistance is zero for equal words', editDistance('baclofen', 'baclofen'), 0);
eq('editDistance counts an insertion', editDistance('baclofen', 'bacloffen'), 1);
eq('editDistance is symmetric', editDistance('gabapentine', 'gabapentin'),
  editDistance('gabapentin', 'gabapentine'));

// -- offers --------------------------------------------------------------------

for (const [value, kind, term] of [
  ['Back loafin', 'drug', 'baclofen'],
  ['back of them', 'drug', 'baclofen'],
  ['backloafen', 'drug', 'baclofen'],
  ['gabapentine', 'drug', 'gabapentin'],
  ['levatirazetam', 'drug', 'levetiracetam'],
  ['methylfenidate', 'drug', 'methylphenidate'],
  ['penicilin', 'allergy', 'penicillin'],
  ['I take back loafin twice', 'drug', 'baclofen'],
  // A known name split in the wrong place is not right: offered at distance 0.
  ['Gaba pentin', 'drug', 'gabapentin'],
  ['Baclo fen', 'drug', 'baclofen'],
  ['Levet iracetam', 'drug', 'levetiracetam'],
  // What Whisper base.en wrote for the eval clips (tests/fixtures/speech).
  ['Backlo fan', 'drug', 'baclofen'],
  ['Gaba Penton', 'drug', 'gabapentin'],
  ['Backliffin', 'drug', 'baclofen'],
  // A list: the word already right is left alone, the other is still offered.
  ['penicilin and peanuts', 'allergy', 'penicillin'],
  ['Peanuts, penicilin', 'allergy', 'penicillin'],
  ['codiene', 'drug', 'codeine'],
  ['codiene', 'allergy', 'codeine']  // a drug allergy finds drugs
]) {
  eq(`offers ${JSON.stringify(value)} (${kind})`, termOf(value, kind), term);
}

// -- c, k and s at the start (TODO.md item, 2026-12-02) ------------------------
//
// A transcriber writes the c sound as c, k or s, so the first letter may differ
// among the three when both words are long enough and the sound keys are at
// most one edit apart. Every other gate still applies.

for (const [value, kind, term] of [
  ['serebral palsy', 'condition', 'cerebral palsy'],
  ['klonazepam', 'drug', 'clonazepam'],
  ['kaptopril', 'drug', 'captopril'],
  ['sirrhosis', 'condition', 'cirrhosis'],
  ['selecoxib', 'drug', 'celecoxib'],
  ['karbamazepine', 'drug', 'carbamazepine'],
  ['kasein', 'allergy', 'casein']
]) {
  eq(`offers ${JSON.stringify(value)} (${kind}) with a c/k/s first letter`, termOf(value, kind), term);
}

{
  const m = offer('serebral palsy', 'condition');
  eq('the c/k/s offer reports the heard words', [m.heard, m.start, m.end], ['serebral palsy', 0, 14]);
}
eq('applyMatch capitalizes a relaxed match',
  applyMatch('Klonazepam', offer('Klonazepam', 'drug')), 'Clonazepam');

for (const [value, kind] of [
  ['kulfa', 'allergy'],        // five letters: too short for the relaxed rule
  ['cotabol', 'drug'],         // sound key two edits from sotalol
  ['skoliosis', 'condition'],  // second letter: scoliosis is already right
  ['scoliosis', 'condition'],  // already a known term
  ['sertraline', 'drug']       // already a known term
]) {
  eq(`does not offer ${JSON.stringify(value)} (${kind})`, offer(value, kind), null);
}
eq('an exact first letter does not offer serebral palsy',
  matchMedical('serebral palsy', { kind: 'condition', firstLetter: 'exact' }), null);

// -- no offer ------------------------------------------------------------------

for (const [value, kind] of [
  ['Poland', 'allergy'],            // 3 edits away at length 6: too far
  ['Baclofen', 'drug'],             // already a known term
  ['I take baclofen daily', 'drug'],
  ['Cerebral palsy', 'condition'],  // a known term of two words, spaced as written
  ['Peanuts and penicillin', 'allergy'],
  ['codeine', 'drug'],
  ['Smoke', 'allergy'],             // a condition ("stroke") is never an allergy
  ['Migraines', 'condition'],       // the plural of a known term is the same answer
  ['Peanut', 'allergy'],            // and so is the singular
  ['none', 'drug'],
  ['blue', 'drug'],
  ['Lioresal', 'drug'],             // a brand name, not in the list
  ['Tylenol', 'drug'],
  ['cluoxetine', 'drug'],           // two terms tie: too ambiguous to offer
  ['', 'drug'],
  ['12345', 'drug']
]) {
  eq(`does not offer ${JSON.stringify(value)} (${kind})`, offer(value, kind), null);
}

eq('no offer for a non-string', matchMedical(null, { kind: 'drug' }), null);
eq('no offer for an unknown kind', matchMedical('back loafin', { kind: 'other' }), null);
eq('the shipped list does not know zorblax', termOf('zorblax', 'drug'), null);
eq('a custom term list is used',
  matchMedical('zorblax', { kind: 'drug', terms: [{ term: 'zorblex', kind: 'drug' }] })?.term ?? null, 'zorblex');

// -- applying a match ----------------------------------------------------------

{
  const m = offer('Back loafin', 'drug');
  eq('applyMatch capitalizes when the heard word was capitalized', applyMatch('Back loafin', m), 'Baclofen');
}
{
  const m = offer('I take back loafin twice', 'drug');
  eq('applyMatch keeps mid-sentence case', applyMatch('I take back loafin twice', m),
    'I take baclofen twice');
  eq('applyMatch reports the offsets', [m.start, m.end], [7, 18]);
}
eq('applyMatch with no match is the value', applyMatch('Baclofen', null), 'Baclofen');
{
  const m = offer('Gaba pentin', 'drug');
  eq('a split name is heard whole, at distance 0', [m.heard, m.distance], ['Gaba pentin', 0]);
  eq('applyMatch joins a split name', applyMatch('Gaba pentin', m), 'Gabapentin');
}
{
  const m = offer('penicilin and peanuts', 'allergy');
  eq('applyMatch in a list keeps the rest', applyMatch('penicilin and peanuts', m), 'penicillin and peanuts');
}

// -- kept word and spelling ----------------------------------------------------

eq('keptWord(None) is null', keptWord('None'), null);
eq('keptWord(Zorblax)', keptWord('Zorblax'), 'Zorblax');
eq('keptWord skips everyday words', keptWord('I take it daily'), null);
eq('keptWord picks the longest', keptWord('back loafin'), 'loafin');
eq('keptWord drops an apostrophe', keptWord("Zorblax's"), 'Zorblaxs');
eq('keptWord does not spell "I don\'t know"', keptWord("I don't know"), null);
eq('keptWord skips a dose', keptWord('Zorblax 10 milligrams'), 'Zorblax');
eq('keptWord skips "allergic"', keptWord("I'm allergic to latex"), 'latex');
check('SPELL_SKIP has the everyday words', SPELL_SKIP.has('none') && SPELL_SKIP.has('tablets'));

eq('spellWord speech', spellWord('baclofen', 'speech'), 'B A C L O F E N');
eq('spellWord screen', spellWord('baclofen', 'screen'), 'B-A-C-L-O-F-E-N');
eq('spellWord folds accents and drops punctuation', spellWord('Ménière\'s', 'screen'), 'M-E-N-I-E-R-E-S');
// An accented letter stays inside its word, and folds to ASCII for matching:
// "Bāclofen" is the term, so there is nothing to offer.
eq('an accented spelling of a term is the term', termOf('Bāclofen', 'drug'), null);
eq('an accented word is read back whole', keptWord('Sjögren'), 'Sjögren');
eq('an accented misspelling is offered', termOf('Gabapentína', 'drug'), 'gabapentin');
eq('spellWord speech, two words', spellWord('cerebral palsy', 'speech'), 'C E R E B R A L, P A L S Y');
eq('spellWord screen, two words', spellWord('cerebral palsy', 'screen'), 'C-E-R-E-B-R-A-L P-A-L-S-Y');
eq('spellWord of nothing', spellWord('', 'speech'), '');

// -- the generated module is fresh ---------------------------------------------

{
  const tsv = readFileSync(join(REPO, 'data', 'medical', 'terms.tsv'), 'utf8');
  const generated = readFileSync(join(REPO, 'src', 'medical-terms.js'), 'utf8');
  const terms = parseTerms(tsv);
  check('the dictionary has 200 to 350 terms', terms.length >= 200 && terms.length <= 350, String(terms.length));
  check('src/medical-terms.js is the generator output', generated === renderModule(terms));
  check('every kind is one of the three',
    terms.every(t => ['drug', 'condition', 'allergy'].includes(t.kind)));
  check('the eval drugs are in the dictionary',
    ['baclofen', 'gabapentin', 'levetiracetam', 'methylphenidate'].every(d => terms.some(t => t.term === d)));
}

console.log(failures ? `medical: ${failures} failure(s)` : 'medical: all checks passed');
process.exit(failures ? 1 : 0);
