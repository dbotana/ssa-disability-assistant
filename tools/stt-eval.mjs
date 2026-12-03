#!/usr/bin/env node
// Measure the committed speech model on recorded answers. Maintainer-only.
//
// Runs the model files the browser loads (models/whisper-base.en for English by
// default) over every WAV in tests/fixtures/speech/, then through the app's own
// cleanTranscript() -> parseLocal() -> normalize(), and compares the value
// that would be kept against expected.json. What matters is not whether the
// transcript is pretty but whether the right nine digits reach the form.
//
//   cd tools && npm install        once; installs transformers.js for Node
//   node tools/stt-eval.mjs [model] [language]   from the repository root
//   node tools/stt-eval.mjs whisper-base fr
//
// French and Lingala have no recordings in tests/fixtures/speech/, so this
// measures nothing for them: it says so and exits 2. No French or Lingala
// accuracy figure exists for this project.
//
// Not part of tests/: it needs onnxruntime-node, a native dependency the
// shipped app does not have and CI should not install. It makes no network
// requests: remote models are disabled, exactly as in the worker.
//
// The fixtures are synthetic (macOS `say`) and use the non-issuable SSNs
// 987-65-4320 through 4329. Add real recordings of real voices before
// trusting a number from this — but never of a real SSN.

import { readFile, readdir } from 'node:fs/promises';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { LANGUAGES } from '../src/i18n/languages.js';
import { SECTIONS } from '../src/schema.js';
import {
  PIPELINE_OPTIONS, asrOptions, readWav, loadIsFiller, keptValue, matchedValue,
  promptPrefix, transcribePrompted
} from './stt-common.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const FIXTURES = join(ROOT, 'tests', 'fixtures', 'speech');
const args = process.argv.slice(2);
const positional = args.filter(a => !a.startsWith('--'));
const promptArg = args.find(a => a.startsWith('--prompt='))?.slice(9) ?? null;
const MODEL = positional[0] ?? 'whisper-base.en';
const LANG = positional[1] ?? 'en';
if (promptArg != null && MODEL !== 'whisper-base.en') {
  console.error(`--prompt needs whisper-base.en; ${MODEL} has no measured prompt.`);
  process.exit(2);
}
if (!LANGUAGES[LANG]) { console.error(`Unknown language ${LANG}.`); process.exit(2); }
const MULTILINGUAL = !MODEL.endsWith('.en');
if (!MULTILINGUAL && LANG !== 'en') {
  console.error(`${MODEL} is English-only and cannot transcribe ${LANG}.`);
  process.exit(2);
}
const ASR_OPTS = asrOptions(MODEL, LANG);

// The prompts measured by tools/stt-eval.mjs --prompt=<name>. None may name a
// clip's own drug: these are generic medicines, not the answer being tested.
const DRUG_PROMPT = SECTIONS.flatMap(s => s.questions).flatMap(q => q.fields ?? [q])
  .find(f => f.medical === 'drug')?.prompt ?? '';
const PROMPTS = {
  none: '',
  v1: DRUG_PROMPT,
  v2: `${DRUG_PROMPT} Metformin, lisinopril, atorvastatin, levothyroxine, amlodipine, omeprazole, metoprolol, losartan.`,
  v3: `${DRUG_PROMPT} Metformin, lisinopril, atorvastatin, levothyroxine, amlodipine, omeprazole, metoprolol, losartan, `
    + 'simvastatin, sertraline, albuterol, hydrochlorothiazide, furosemide, prednisone, insulin, warfarin, '
    + 'montelukast, escitalopram, trazodone, pantoprazole.'
};
const promptName = promptArg ?? null;
if (promptName != null && !(promptName in PROMPTS)) {
  console.error(`Unknown --prompt=${promptName}; use one of ${Object.keys(PROMPTS).join(', ')}.`);
  process.exit(2);
}
const PROMPT = promptName != null ? PROMPTS[promptName] : null;

const expected = JSON.parse(await readFile(join(FIXTURES, 'expected.json'), 'utf8'));
// English fixtures have no prefix, and none starts with fr-/ln-.
const all = (await readdir(FIXTURES)).filter(f => f.endsWith('.wav')).sort();
const files = LANG === 'en' ? all : all.filter(f => f.startsWith(`${LANG}-`));
// Checked before the FILLER read and the transformers import, so a language
// with no recordings says so in every environment instead of failing later.
if (!files.length) {
  console.log(`No recordings in ${LANG}: tests/fixtures/speech/ holds English clips only.`);
  console.log(`Nothing was measured. Add ${LANG}-*.wav files with expected.json entries first.`);
  process.exit(2);
}

// What the app refuses as silence-filler, read from turn.js so the two cannot
// drift. There it only applies when the microphone also stayed quiet; every
// fixture that expects null is a silent one, so here it always applies.
const isFiller = await loadIsFiller(ROOT);
if (!isFiller) { console.error('Could not find FILLER_TRANSCRIPTS in src/turn.js'); process.exit(2); }

// Resolved from tools/node_modules, because this file lives in tools/.
let transformers;
try {
  transformers = await import('@huggingface/transformers');
} catch {
  console.error('transformers.js is not installed for Node. Run: cd tools && npm install');
  process.exit(2);
}
const { pipeline, env } = transformers;
env.allowRemoteModels = false;
env.localModelPath = join(ROOT, 'models') + '/';

let t0 = performance.now();
const asr = await pipeline('automatic-speech-recognition', MODEL, { ...PIPELINE_OPTIONS });
console.log(`${MODEL} (${LANG}): loaded in ${Math.round(performance.now() - t0)} ms\n`);

// The explicit decoder prefix, only for the measured prompt experiment.
const gen = promptName != null
  ? JSON.parse(readFileSync(join(ROOT, 'models', MODEL, 'generation_config.json'), 'utf8'))
  : null;
let promptIds = null;
if (promptName != null) {
  promptIds = promptPrefix(asr.tokenizer, gen, PROMPT);
  console.log(`prompt: ${promptName} (${promptIds.length} ids)\n`);
}

let pass = 0;
const times = [];
let medicalClips = 0;
let medicalKept = 0;
let medicalMatched = 0;
// What reaches the form: the value as heard, or, on a medical clip, the value
// after the offer the user says yes to. The exit code follows this.
let reachesForm = 0;
for (const file of files) {
  const name = file.replace(/\.wav$/, '');
  const want = expected[name];
  if (!want) { console.log(`SKIP ${name} (no entry in expected.json)`); continue; }

  const audio = readWav(await readFile(join(FIXTURES, file)));
  t0 = performance.now();
  // Only the drug clips are prompted: every other clip goes through the app's
  // unchanged pipeline call, so a prompt cannot change them.
  const text = promptName != null && want.medical === 'drug'
    ? await transcribePrompted(asr, audio, promptIds)
    : (await asr(audio, ASR_OPTS)).text;
  const ms = performance.now() - t0;
  times.push(ms);

  const { heard, value: got } = keptValue({ name, type: want.type, text, lang: LANG, isFiller });
  const ok = got === want.value;
  if (ok) pass++;
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name.padEnd(14)} ${String(Math.round(ms)).padStart(5)} ms  `
    + `heard ${JSON.stringify(heard)} -> ${JSON.stringify(got)}${ok ? '' : `, wanted ${JSON.stringify(want.value)}`}`);

  // The medical clips are measured twice: what the transcript alone keeps, and
  // what it keeps after the dictionary offer a user says yes to.
  if (want.medical) {
    const matched = matchedValue({ value: got, medical: want.medical });
    medicalClips++;
    if (ok) medicalKept++;
    const right = matched.value === want.value;
    if (right) medicalMatched++;
    if (right) reachesForm++;
    console.log(`  MED ${name.padEnd(28)} kept ${JSON.stringify(got)}; offered `
      + `${JSON.stringify(matched.offered)}; with match ${JSON.stringify(matched.value)}`
      + `${right ? '' : ` (wanted ${JSON.stringify(want.value)})`}`);
  } else if (ok) {
    reachesForm++;
  }
}

times.sort((a, b) => a - b);
const median = times[Math.floor(times.length / 2)] ?? 0;
console.log(`\n${pass}/${times.length} kept the right value. Median ${Math.round(median)} ms per clip.`);
if (medicalClips) {
  console.log(`${medicalKept}/${medicalClips} medical clips kept as heard`);
  console.log(`${medicalMatched}/${medicalClips} medical clips right after matching (offer accepted)`);
}
// Disposed before exiting: onnxruntime-node aborts on a mutex if its threads
// are still alive when the process tears down.
await asr.dispose();
process.exitCode = reachesForm === times.length ? 0 : 1;
