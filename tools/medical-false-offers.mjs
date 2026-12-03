// What the c/k/s first-letter rule (src/medical.js, TODO.md 2026-12-02) offers
// that an exact first letter would not, and the other way round.
//
// Maintainer tool: no network, no dependencies. Run from the repository root:
//
//   node tools/medical-false-offers.mjs
//   node tools/medical-false-offers.mjs /usr/share/dict/words
//
// The in-repo sources are the gate: the fixtures, the app's own English and a
// built-in everyday list must show no NEW and no LOST. A system word list is a
// measurement input only; its NEW lines are the measured false offers.

import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { matchMedical } from '../src/medical.js';
import { translationCorpus } from '../src/i18n/corpus.js';

const REPO = join(dirname(fileURLToPath(import.meta.url)), '..');
const KINDS = ['drug', 'condition', 'allergy'];

// Everyday English, so a word that happens to sound like a term shows up here
// rather than in a real person's answer. Never copied into the repository's
// dictionary: this is only an input to this measurement.
const EVERYDAY = `
cancel careful carpet cashews catheter checkup chemicals chocolate cleaning
clinic coconut coffee cologne counselor cream sardines scented school seasonal
sedation seizures sensitive sesame shampoo shots sinuses sleeping smoking soap
softener special spices stomach strawberries sugar sulfites supplements
surgery sweets kidney kiwi kale ketchup kids kitchen carrots celery cinnamon
citrus codfish cottonseed
`.trim().split(/\s+/);

const stringsOf = value => {
  if (typeof value === 'string') return [value];
  if (Array.isArray(value)) return value.flatMap(stringsOf);
  if (value && typeof value === 'object') return Object.values(value).flatMap(stringsOf);
  return [];
};

const wordsOf = strings => {
  const words = new Set();
  for (const s of strings) {
    for (const w of s.toLowerCase().split(/[^a-z]+/)) if (w.length >= 5) words.add(w);
  }
  return [...words].sort();
};

const fixtureStrings = () => {
  const dir = join(REPO, 'tests', 'fixtures', 'answers');
  return readdirSync(dir).filter(f => f.endsWith('.json'))
    .flatMap(f => stringsOf(JSON.parse(readFileSync(join(dir, f), 'utf8'))));
};

const speechStrings = () => {
  const doc = JSON.parse(readFileSync(join(REPO, 'tests', 'fixtures', 'speech', 'expected.json'), 'utf8'));
  return Object.values(doc).map(e => e?.value).filter(v => typeof v === 'string');
};

const sources = [
  { name: 'fixtures', strings: fixtureStrings(), words: true },
  { name: 'speech', strings: speechStrings(), words: true },
  { name: 'corpus', strings: translationCorpus(), words: true },
  { name: 'everyday', strings: EVERYDAY, words: true }
];

const wordFile = process.argv[2];
if (wordFile) {
  let text;
  try {
    text = readFileSync(wordFile, 'utf8');
  } catch (err) {
    console.error(`cannot read ${wordFile}: ${err.message}`);
    process.exit(2);
  }
  const lines = text.split('\n').map(l => l.trim()).filter(Boolean);
  sources.push({ name: wordFile, strings: lines, words: true });
}

const offer = (value, kind, firstLetter) =>
  matchMedical(value, { kind, firstLetter })?.term ?? null;

let totalNew = 0;
let totalLost = 0;
let repoNew = 0;
let repoLost = 0;

for (const source of sources) {
  const gated = source.name !== wordFile;
  // Every distinct word of five or more letters, and every whole string.
  const inputs = [...new Set([
    ...(source.words ? wordsOf(source.strings) : []),
    ...source.strings.map(s => s.trim()).filter(Boolean)
  ])].sort();
  for (const kind of KINDS) {
    let strict = 0;
    let relaxed = 0;
    let fresh = 0;
    let lost = 0;
    for (const input of inputs) {
      const a = offer(input, kind, 'exact');
      const b = offer(input, kind, 'cks');
      if (a) strict++;
      if (b) relaxed++;
      if (a !== b) {
        if (b) {
          fresh++;
          const m = matchMedical(input, { kind, firstLetter: 'cks' });
          console.log(`NEW ${kind} | ${input} | ${m.heard} -> ${m.term} | ${m.distance}`);
        }
        if (a) {
          lost++;
          console.log(`LOST ${kind} | ${input} | ${a}`);
        }
      }
    }
    console.log(`${source.name} ${kind}: strict ${strict}, relaxed ${relaxed}, new ${fresh}, lost ${lost}`);
    totalNew += fresh;
    totalLost += lost;
    if (gated) { repoNew += fresh; repoLost += lost; }
  }
}

console.log(`total new ${totalNew}, lost ${totalLost}`);
if (wordFile) console.log(`in-repo new ${repoNew}, lost ${repoLost} (the gate)`);
