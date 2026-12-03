// Speech-evaluation helpers shared by tools/stt-eval.mjs and
// tools/golden/models.mjs, so the Whisper golden's "kept" value is computed
// by exactly the steps the evaluation prints. Maintainer-only; no network.
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';

import { cleanTranscript } from '../src/localstt.js';
import { parseLocal } from '../src/parse.js';
import { normalize } from '../src/validate.js';
import { matchMedical, applyMatch } from '../src/medical.js';

/** The options both tools load the ASR pipeline with. */
export const PIPELINE_OPTIONS = Object.freeze({ dtype: 'q8' });

/** The options passed with each clip. */
export function asrOptions(model, lang) {
  return model.endsWith('.en')
    ? { chunk_length_s: 30 }
    : { language: lang, task: 'transcribe', chunk_length_s: 30 };
}

/** 16-bit PCM WAV -> Float32Array. The fixtures are mono 16 kHz already. */
export function readWav(buf) {
  if (buf.toString('ascii', 0, 4) !== 'RIFF') throw new Error('not a WAV file');
  let off = 12;
  let rate = 0;
  while (off + 8 <= buf.length) {
    const id = buf.toString('ascii', off, off + 4);
    const size = buf.readUInt32LE(off + 4);
    if (id === 'fmt ') rate = buf.readUInt32LE(off + 12);
    if (id === 'data') {
      if (rate !== 16000) throw new Error(`expected 16 kHz, got ${rate}`);
      const pcm = new Int16Array(buf.buffer.slice(buf.byteOffset + off + 8, buf.byteOffset + off + 8 + size));
      return Float32Array.from(pcm, v => v / 32768);
    }
    off += 8 + size + (size & 1);
  }
  throw new Error('no data chunk');
}

/**
 * What the app refuses as silence-filler, read from src/turn.js so the two
 * cannot drift. Returns null when FILLER_TRANSCRIPTS cannot be found.
 */
export async function loadIsFiller(root) {
  const src = await readFile(join(root, 'src', 'turn.js'), 'utf8');
  const m = src.match(/const FILLER_TRANSCRIPTS = new Set\((\[[\s\S]*?\])\);/);
  if (!m) return null;
  const filler = new Set(JSON.parse(m[1].replace(/'/g, '"')));
  return s => filler.has(s.toLowerCase().replace(/[.!?,\s]+$/, '').trim());
}

/** cleanTranscript -> filler -> parseLocal -> normalize: the value kept. */
export function keptValue({ name, type, text, lang, isFiller, now }) {
  const heard = cleanTranscript(text);
  const question = { id: name, type, confirm: true };
  const local = heard && !isFiller(heard) ? parseLocal(question, heard, { lang, now }) : null;
  const result = local ? normalize(local, question) : null;
  const value = result && !result.needsClarification ? result.value : null;
  return { heard, value };
}

/**
 * The value after the dictionary offer, for a user who says yes to every
 * offer. Leaves `keptValue` byte-identical: tools/golden/models.mjs records its
 * output. `medical` is the question's kind, or absent.
 */
export function matchedValue({ value, medical }) {
  if (!medical || typeof value !== 'string') return { offered: null, value };
  const m = matchMedical(value, { kind: medical });
  return { offered: m?.term ?? null, value: m ? applyMatch(value, m) : value };
}

/**
 * The decoder prefix a Whisper prompt is biased with: [<|startofprev|>, ...
 * prompt ids, <|startoftranscript|>, <|notimestamps|>]. Ids come from
 * models/<model>/generation_config.json (whisper-base.en: prev_sot_token_id
 * 50360, decoder_start_token_id 50257, no_timestamps_token_id 50362). An empty
 * prompt is the plain start prefix.
 */
export function promptPrefix(tokenizer, gen, prompt) {
  if (!prompt) return [gen.decoder_start_token_id, gen.no_timestamps_token_id];
  const ids = tokenizer.encode(` ${prompt.trim()}`, { add_special_tokens: false });
  const prefix = [gen.prev_sot_token_id, ...ids, gen.decoder_start_token_id, gen.no_timestamps_token_id];
  if (prefix.length > 224) throw new Error(`prompt too long: ${prefix.length} ids`);
  return prefix;
}

/**
 * One clip of 30 s or less, decoded through model.generate with an explicit
 * decoder prefix. `decoder_input_ids` is a plain number[]: Whisper's generate()
 * uses init_tokens.length for the begin-suppress processor.
 */
export async function transcribePrompted(asr, audio, prefix) {
  const { input_features } = await asr.processor(audio);
  const out = await asr.model.generate({ inputs: input_features, decoder_input_ids: prefix });
  const ids = out.tolist()[0].map(Number).slice(prefix.length);
  return asr.tokenizer.decode(ids, { skip_special_tokens: true }).trim();
}
