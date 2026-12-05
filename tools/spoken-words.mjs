// Count what a scenario speaks and what the user has to say.
//
// This is a measurement, not a test: it runs the scenarios through the same
// runner the goldens use, with the recorded transcript, and prints one line
// per file. It counts words the app speaks and the say/type steps the user
// must take — not elapsed time, and not real users.
//
// Usage: node tools/spoken-words.mjs <scenario.yaml> [...]
// Exit 1 if any scenario fails.

import { readFileSync } from 'node:fs';
import { basename } from 'node:path';

import { yamlParse, runScenario } from './turn-runner.mjs';

const files = process.argv.slice(2);
if (!files.length) {
  console.error('usage: node tools/spoken-words.mjs <scenario.yaml> [...]');
  process.exit(2);
}

let failed = 0;

for (const file of files) {
  const doc = yamlParse(readFileSync(file, 'utf8'));
  const name = doc.scenario ?? basename(file);
  const steps = doc.steps ?? [];
  const { failures, transcript } = await runScenario(name, steps, { record: true });

  const spoken = transcript.spoken ?? [];
  const words = spoken.reduce((n, text) => {
    const t = String(text ?? '').trim();
    return n + (t ? t.split(/\s+/).length : 0);
  }, 0);
  const chars = spoken.reduce((n, text) => n + String(text ?? '').length, 0);
  const userTurns = steps.filter(s => s.say != null || s.type != null).length;
  const status = failures.length ? 'FAIL' : 'pass';

  console.log(`${name}: ${status} · ${spoken.length} utterances · ${words} words · `
    + `${chars} characters · ${userTurns} user turns`);

  if (failures.length) {
    failed += 1;
    for (const f of failures) console.error(`  ${f}`);
  }
}

process.exit(failed ? 1 : 0);
