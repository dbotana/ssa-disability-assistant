#!/usr/bin/env node
// The NLLB-200 distilled 600M reference golden: what transformers.js 3.8.1 and
// onnxruntime-node 1.21.0 produce from Xenova's pinned ONNX export, recorded so
// the `:models` NLLB port can be checked against it.
//
//   node tools/golden/nllb.mjs              writes the golden
//   node tools/golden/nllb.mjs --check      compares with the committed one
//   node tools/golden/nllb.mjs --check FILE compares with FILE
//
// Exit codes: 0 the golden was written, or the checked one is fresh; 1 the
// checked golden is stale or missing; 2 tools/node_modules or a pinned input
// file is missing or wrong; 3 a generator assertion failed or the arguments were
// wrong. It loads the model from the local git-ignored folder and makes no
// network requests: remote models are disabled. The golden is generated, never
// edited by hand.
//
// Not in check.mjs or tests/: onnxruntime-node is a native dependency the
// shipped app does not have and CI should not install. Run it when the model,
// the pinned runtime, or the reference's decoding changes, and commit what it
// writes.
//
// CPU-dependent: the fp32 graph needs about 3.5 GB of memory (each file carries
// its own copy of the 256,206 x 1,024 embedding). Run nothing else alongside it,
// especially the cross-check, a real-model :models test, or the emulator.

import { createHash } from 'node:crypto';
import { createReadStream, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pipeline } from 'node:stream/promises';

process.env.TZ = 'UTC';
if (new Date(Date.UTC(2026, 0, 1)).getTimezoneOffset() !== 0) {
  throw new Error('nllb golden generator: could not switch to UTC');
}

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const TOOLS = join(ROOT, 'tools');
const NLLB_ROOT = join(ROOT, 'android', 'models', 'third_party', 'nllb-200-distilled-600M');
const MODEL_ID = 'xenova';
const DEST = join(ROOT, 'android', 'models', 'src', 'commonTest', 'resources', 'golden', 'nllb.json');
const FLORES = join(ROOT, 'tests', 'fixtures', 'flores');
const PINS = join(ROOT, 'android', 'models', 'nllb.SHA256SUMS');
const TRANSFORMERS_VERSION = '3.8.1';
const ONNXRUNTIME_NODE_VERSION = '1.21.0';
const SRC_LANG = 'lin_Latn';
const TGT_LANG = 'eng_Latn';
// tools/node_modules/@huggingface/transformers/src/pipelines.js:769 (translation).
const TOKENIZER_OPTIONS = { padding: true, truncation: true };

class GeneratorError extends Error {}
class NotFound extends Error {}
class PinError extends Error {}

const sha256 = buf => createHash('sha256').update(buf).digest('hex');

async function hashPath(path) {
  const hash = createHash('sha256');
  await pipeline(createReadStream(path), hash);
  return hash.digest('hex');
}

/** A float array as base64: little-endian IEEE 754, `dims` row-major. */
function pack(values, dtype, dims) {
  const count = dims.reduce((a, b) => a * b, 1);
  if (count !== values.length) {
    throw new GeneratorError(`pack: ${dims.join('x')} needs ${count} values, got ${values.length}`);
  }
  const bytes = dtype === 'float32' ? 4 : 8;
  const buf = Buffer.alloc(count * bytes);
  for (let i = 0; i < count; i++) {
    const v = values[i];
    if (typeof v !== 'number') throw new GeneratorError(`pack: value ${i} is ${typeof v}, not a number`);
    if (bytes === 4) buf.writeFloatLE(v, i * 4);
    else buf.writeDoubleLE(v, i * 8);
  }
  return { dtype, dims, byteOrder: 'little-endian', base64: buf.toString('base64') };
}

function installedVersion(name) {
  try {
    return JSON.parse(readFileSync(join(TOOLS, 'node_modules', name, 'package.json'), 'utf8')).version;
  } catch {
    throw new NotFound(`${name} is not installed in tools/node_modules.`);
  }
}

/** The JSON paths where two parsed trees differ, at most `limit` of them. */
function diffPaths(a, b, path = '', out = [], limit = 10) {
  if (out.length >= limit) return out;
  const at = path || '(root)';
  const isObj = v => v !== null && typeof v === 'object';
  if (!isObj(a) || !isObj(b)) {
    if (JSON.stringify(a) !== JSON.stringify(b)) out.push(at);
    return out;
  }
  if (Array.isArray(a) !== Array.isArray(b)) { out.push(at); return out; }
  if (Array.isArray(a)) {
    if (a.length !== b.length) out.push(`${at} (${a.length} vs ${b.length} entries)`);
    for (let i = 0; i < Math.min(a.length, b.length) && out.length < limit; i++) {
      diffPaths(a[i], b[i], `${path}[${i}]`, out, limit);
    }
    return out;
  }
  for (const key of new Set([...Object.keys(a), ...Object.keys(b)])) {
    if (out.length >= limit) break;
    const next = path ? `${path}.${key}` : key;
    if (!(key in a) || !(key in b)) out.push(next);
    else diffPaths(a[key], b[key], next, out, limit);
  }
  return out;
}

const sourceCache = new Map();
function sourceLines(relPath) {
  if (!sourceCache.has(relPath)) {
    const path = join(TOOLS, 'node_modules', '@huggingface', 'transformers', relPath);
    sourceCache.set(relPath, readFileSync(path, 'utf8').split('\n'));
  }
  return sourceCache.get(relPath);
}

/** Cite a rule in the installed transformers.js source, requiring one match. */
function cite(relPath, needles, what) {
  const lines = sourceLines(relPath);
  const hits = [];
  for (let i = 0; i + needles.length <= lines.length; i++) {
    if (needles.every((n, k) => lines[i + k].includes(n))) hits.push(i + 1);
  }
  if (hits.length !== 1) {
    throw new GeneratorError(`citation ${relPath} ${JSON.stringify(needles)} matched ${hits.length} times (${hits.slice(0, 5).join(',')})`);
  }
  return `${relPath}:${hits[0]} ${what}`;
}

const CITATIONS = [
  ['src/pipelines.js', ['const tokenizer_options = {', 'padding: true,', 'truncation: true,'], 'the pipeline passes padding and truncation to the tokenizer'],
  ['src/pipelines.js', ['return tokenizer.batch_decode(', 'skip_special_tokens: true,'], 'the pipeline decodes with skip_special_tokens'],
  ['src/tokenizers.js', ['text = text.replace(/[\\u0001-\\u0008\\u000B\\u000E-\\u001F\\u007F\\u008F\\u009F]/gm, \'\'); // Remove control characters'], 'Precompiled.normalize removes control characters'],
  ['src/tokenizers.js', ['text = text.replace(/[\\u0009\\u000A\\u000C\\u000D\\u00A0\\u1680\\u2000-\\u200F\\u2028\\u2029\\u202F\\u205F\\u2581\\u3000\\uFEFF\\uFFFD]/gm, \'\\u0020\'); // Replace certain characters with a space'], 'Precompiled.normalize maps listed characters to a space'],
  ['src/tokenizers.js', ["if (text.includes('\\uFF5E')) {"], 'Precompiled.normalize splits on U+FF5E before NFKC and joins it back'],
  ['src/tokenizers.js', ['class Replace extends Normalizer {'], 'Replace is the other supported normalizer'],
  ['src/tokenizers.js', ['return [normalized];'], 'MetaspacePreTokenizer.pre_tokenize_text does not split on U+2581'],
  ['src/tokenizers.js', ['let normalized = tokens[i].replaceAll(this.replacement, \' \');', 'if (i == 0 && normalized.startsWith(\' \')) {'], 'MetaspaceDecoder.decode_chain drops the first leading space'],
  ['src/tokenizers.js', ['bias: i / word.length, // Add fractional component to break ties'], 'BPE.bpe takes the lowest rank, with a left-to-right tie bias'],
  ['src/tokenizers.js', ['} else if (this.byte_fallback) {', 'const byteTokens = Array.from(this.text_encoder.encode(t))', '.map(x =>', 'if (byteTokens.every(x => this.tokens_to_ids.has(x))) {', '// Ensure the byte tokens are actually in the vocabulary, otherwise', '// we fall back to the unknown token. For more information, see', '// https://github.com/huggingface/transformers/issues/28096.', 'outputTokens.push(...byteTokens);', '} else {', 'outputTokens.push(this.unk_token);'], 'BPE.encode falls back to the unknown token'],
  ['src/tokenizers.js', ['function fuse_unk(arr, tokens_to_ids, unk_token_id) {'], 'fuse_unk joins consecutive unknown tokens'],
  ['src/tokenizers.js', ['const sections = this.added_tokens_splitter.split(text);'], '_encode_text splits on added tokens first'],
  ['src/tokenizers.js', ['if (addedToken.lstrip && i > 0) {'], '_encode_text trims the section left of an lstrip added token'],
  ['src/tokenizers.js', ['if (addedToken.rstrip && i < sections.length - 1) {'], '_encode_text trims the section right of an rstrip added token'],
  ['src/tokenizers.js', ['item.SpecialToken.id = self.lang_to_token(src_lang_token);'], '_build_translation_inputs overwrites the post-processor source language'],
  ['src/tokenizers.js', ['generate_kwargs.forced_bos_token_id = self.model.convert_tokens_to_ids([self.lang_to_token(tgt_lang_token)])[0];'], '_build_translation_inputs forces the target language as BOS'],
  ['src/tokenizers.js', ['tokens = tokens.filter(x => !this.special_tokens.includes(x));'], 'decode_single skips special tokens'],
  ['src/tokenizers.js', ['function clean_up_tokenization(text) {'], 'clean_up_tokenization rewrites spacing before punctuation and contractions'],
  ['src/tokenizers.js', ['this.clean_up_tokenization_spaces = tokenizerConfig.clean_up_tokenization_spaces ?? true;'], 'clean_up_tokenization_spaces defaults to true'],
  ['src/models.js', ['if (generation_config.repetition_penalty !== null && generation_config.repetition_penalty !== 1.0) {'], 'repetition penalty is only applied when it is not 1'],
  ['src/models.js', ['if (generation_config.no_repeat_ngram_size !== null && generation_config.no_repeat_ngram_size > 0) {'], 'no-repeat-ngram is only applied when positive'],
  ['src/models.js', ['processors.push(new ForcedBOSTokenLogitsProcessor(generation_config.forced_bos_token_id));'], 'ForcedBOS is applied for this generation'],
  ['src/models.js', ['processors.push(new ForcedEOSTokenLogitsProcessor('], 'ForcedEOS is applied only when configured'],
  ['src/models.js', ['// if (generation_config.suppress_tokens !== null) {'], 'suppress_tokens is commented out and not applied'],
  ['src/models.js', ['if (generation_config.begin_suppress_tokens !== null) {'], 'begin_suppress_tokens is applied only when configured'],
  ['src/models.js', ['const logits = outputs.logits.slice(null, -1, null);'], 'the last position of the decoder logits is sampled'],
  ['src/models.js', ['other_decoder_inputs.encoder_attention_mask = model_inputs.attention_mask'], 'the merged decoder receives the encoder attention mask'],
  ['src/generation/logits_process.js', ['if (input_ids[i].length === 1) {'], 'ForcedBOS acts at sequence length 1'],
  ['src/generation/logits_process.js', ['batch_logits_data[this.bos_token_id] = 0;'], 'ForcedBOS sets the target id to zero'],
  ['src/generation/logits_process.js', ['if (input_ids[i].length === this.max_length - 1) {'], 'ForcedEOS acts at the last position'],
  ['src/generation/stopping_criteria.js', ['return input_ids.map(ids => ids.length >= this.max_length);'], 'generation stops at max length'],
  ['src/generation/stopping_criteria.js', ['return this.eos_token_id.some(eos_id => last == eos_id);'], 'generation stops at EOS'],
  ['src/generation/logits_sampler.js', ['const argmax = max(logits.data)[1];'], 'greedy sampling takes the argmax'],
  ['src/utils/maths.js', ['export function max(arr) {'], 'max returns the first index of the maximum']
];

/** Decision 12: lowercase, keep letters/marks/digits, fold ɛ and ɔ, collapse spaces. */
function asrForm(s) {
  let out = '';
  for (const ch of s.toLowerCase()) {
    if (/\p{L}|\p{M}|\p{Nd}/u.test(ch)) out += ch;
    else out += ' ';
  }
  return out.replace(/ɛ/g, 'e').replace(/ɔ/g, 'o').replace(/ {2,}/g, ' ').trim();
}

/** A logits processor class bound to the installed transformers.js base class. */
function gapObserverClass(Base) {
  /** Records the processed logits the sampler sees. */
  return class GapObserver extends Base {
    constructor(gaps) { super(); this.gaps = gaps; }
    _call(inputIds, logits) {
      const scores = logits[0].data;
      let first = -Infinity;
      let second = -Infinity;
      for (const v of scores) {
        if (v > first) { second = first; first = v; }
        else if (v > second) second = v;
      }
      this.gaps.push(first - second);
      return logits;
    }
  };
}

function describeFeeds(feeds) {
  const out = {};
  for (const [name, value] of Object.entries(feeds)) {
    if (!value || !value.type || !value.dims) {
      throw new GeneratorError(`a decoder/encoder feed ${name} is not an ONNX Tensor`);
    }
    out[name] = { type: value.type, dims: [...value.dims] };
  }
  return out;
}

function generationValue(v) {
  return v === undefined || v === null ? null : JSON.parse(JSON.stringify(v));
}

async function pinnedInputs() {
  const ownText = readFileSync(join(NLLB_ROOT, MODEL_ID, 'SHA256SUMS'), 'utf8');
  const committedText = readFileSync(PINS, 'utf8');
  const parse = (text, where) => {
    const entries = [];
    for (const line of text.split('\n')) {
      if (!line.trim() || line.startsWith('#')) continue;
      const m = /^([0-9a-f]{64})\s+(\S+)$/.exec(line);
      if (!m) throw new PinError(`${where} has an unreadable line: ${JSON.stringify(line)}`);
      entries.push(`${m[1]}  ${m[2]}`);
    }
    return entries;
  };
  const own = parse(ownText, `${MODEL_ID}/SHA256SUMS`);
  const all = parse(committedText, 'android/models/nllb.SHA256SUMS');
  const withPrefix = new Set(own.map(entry => `${entry.slice(0, 64)}  ${MODEL_ID}/${entry.slice(66)}`));
  const wanted = new Set(all.filter(entry => entry.slice(66).startsWith(`${MODEL_ID}/`)));
  for (const entry of withPrefix) {
    if (!wanted.has(entry)) throw new PinError(`${MODEL_ID}/SHA256SUMS line is not in nllb.SHA256SUMS: ${entry}`);
  }
  for (const entry of wanted) {
    if (!withPrefix.has(entry)) throw new PinError(`nllb.SHA256SUMS line is not in ${MODEL_ID}/SHA256SUMS: ${entry}`);
  }

  const files = {};
  for (const line of own) {
    const hash = line.slice(0, 64);
    const path = line.slice(66);
    const got = await hashPath(join(NLLB_ROOT, MODEL_ID, path));
    if (got !== hash) throw new PinError(`${MODEL_ID}/${path} hashes to ${got}, pinned ${hash}`);
    files[path] = hash;
  }

  const floresSums = parse(readFileSync(join(FLORES, 'SHA256SUMS'), 'utf8'), 'tests/fixtures/flores/SHA256SUMS');
  for (const entry of floresSums) {
    const hash = entry.slice(0, 64);
    const path = entry.slice(66);
    const got = await hashPath(join(FLORES, path));
    if (got !== hash) throw new PinError(`tests/fixtures/flores/${path} hashes to ${got}, pinned ${hash}`);
  }
  return { files, floresPaths: floresSums.map(entry => entry.slice(66)).sort() };
}

async function main() {
  const argv = process.argv.slice(2);
  let checking = false;
  let checkPath = DEST;
  if (argv.length) {
    if (argv[0] !== '--check' || argv.length > 2) {
      console.error('usage: node tools/golden/nllb.mjs [--check [file]]');
      return 3;
    }
    checking = true;
    checkPath = argv[1] ?? DEST;
  }

  let transformers;
  try {
    transformers = await import('@huggingface/transformers');
  } catch {
    console.error('transformers.js is not installed for Node. Run: cd tools && npm install');
    return 2;
  }
  const { AutoTokenizer, AutoModelForSeq2SeqLM, env, LogitsProcessor } = transformers;
  const GapObserver = gapObserverClass(LogitsProcessor);
  let tfVersion;
  let ortVersion;
  try {
    tfVersion = installedVersion('@huggingface/transformers');
    ortVersion = installedVersion('onnxruntime-node');
  } catch (err) {
    if (!(err instanceof NotFound)) throw err;
    console.error(`${err.message} Run: cd tools && npm install`);
    return 2;
  }
  if (tfVersion !== TRANSFORMERS_VERSION) {
    console.error(`tools/node_modules has transformers.js ${tfVersion}; this golden is for ${TRANSFORMERS_VERSION}. Run: cd tools && npm install`);
    return 2;
  }
  if (ortVersion !== ONNXRUNTIME_NODE_VERSION) {
    console.error(`tools/node_modules has onnxruntime-node ${ortVersion}; this golden is for ${ONNXRUNTIME_NODE_VERSION}. Run: cd tools && npm install`);
    return 2;
  }

  let pins;
  try {
    pins = await pinnedInputs();
  } catch (err) {
    if (!(err instanceof PinError)) throw err;
    console.error(`nllb.mjs: ${err.message}\nRun: node tools/fetch-model.mjs --verify nllb`);
    return 2;
  }
  if (!pins.floresPaths.includes('eng_Latn.health20.txt') || !pins.floresPaths.includes('lin_Latn.health20.txt')) {
    console.error('nllb.mjs: tests/fixtures/flores/SHA256SUMS does not pin both text fixtures');
    return 2;
  }

  let golden;
  // Observe session creation before any model is loaded, as models.mjs does.
  const ortModule = await import('onnxruntime-node');
  const ort = ortModule.default ?? ortModule;
  const created = [];
  const originalCreate = ort.InferenceSession.create;
  Object.defineProperty(ort.InferenceSession, 'create', {
    configurable: true, writable: true,
    value: async function (...args) {
      const options = JSON.parse(JSON.stringify(args[1] ?? {}));
      const session = await originalCreate.apply(this, args);
      created.push({ source: args[0], options, session });
      return session;
    }
  });

  env.allowRemoteModels = false;
  env.localModelPath = NLLB_ROOT + '/';
  const tokenizer = await AutoTokenizer.from_pretrained(MODEL_ID);
  let tokenizerFacts;
  let decoding;
  const sources = CITATIONS.map(([path, needles, what]) => cite(path, needles, what));
  let generationConfig;
  let logitsProcessors;
  let modelConfig;
  let sessions = {};
  const sentences = [];
  const nfkcCases = [];
  const encodeCases = [];
  const decodeCases = [];
  const feeds = {};
  let logitsDim = null;
  const q8Matches = { text: 0, asr: 0 };

  try {
    const engId = Number(tokenizer.model.convert_tokens_to_ids([TGT_LANG])[0]);
    const srcId = Number(tokenizer.model.convert_tokens_to_ids([SRC_LANG])[0]);
    const fraId = Number(tokenizer.model.convert_tokens_to_ids(['fra_Latn'])[0]);
    const unkToken = tokenizer.model.unk_token;
    const unkId = Number(tokenizer.model.unk_token_id);
    const enc = text => {
      const inputs = tokenizer._build_translation_inputs(text, TOKENIZER_OPTIONS, { src_lang: SRC_LANG, tgt_lang: TGT_LANG });
      return Array.from(inputs.input_ids.data, Number);
    };

    for (const input of ['ﬁ', '①', 'ＭＢＯＴＥ', 'e\u0301', 'ɛ\u0301', 'ɔ\u0300', '\u00BD', 'Ⅻ', '\u2126', '\u212B', 'ｶﾞ', '\u1E9B\u0323', '～']) {
      nfkcCases.push({ input, nfkc: input.normalize('NFKC') });
    }

    const encodeTexts = [
      ['empty', ''],
      ['plain', 'Nazali malamu.'],
      ['leading space', ' Mbote'],
      ['trailing space', 'Mbote '],
      ['only spaces', '   '],
      ['doubled spaces', 'Nazali  na   ndako.'],
      ['tab', 'Mbote\tna yo'],
      ['newline', '\nMbote\nna yo\n'],
      ['control character', 'Mbo\u0007te'],
      ['NBSP', 'Mbote\u00A0na yo'],
      ['U+2581', 'Mbote\u2581na yo'],
      ['U+FF5E', 'Mbote\uFF5Ena yo ~'],
      ['ligature', 'ﬁnale'],
      ['circled digits', '① na ②'],
      ['full-width', 'ＭＢＯＴＥ'],
      ['precomposed tones', 'Nakolíya é è'],
      ['combining tones', 'ɛ\u0301 ɔ\u0300 e\u0301'],
      ['bare open vowels', 'ɛ ɔ Ɛ Ɔ mbɔtɛ'],
      ['digits', 'Mbula 2024, mikolo 31 na 1 000 000'],
      ['literal eos', 'Mbote </s> na yo'],
      ['literal language code', 'eng_Latn Mbote'],
      ['literal mask', 'Mbote  <mask>  na yo'],
      ['long word', 'mbala'.repeat(60)]
    ];
    for (const [name, text] of encodeTexts) {
      const ids = enc(text);
      encodeCases.push({ name, text, tokens: tokenizer.model.convert_ids_to_tokens(ids), ids });
    }
    const unkChar = ['\u{10348}', '\u{1F9A0}', '\uA66E', '\u2603'].find(ch => enc(ch).includes(unkId));
    if (!unkChar) throw new GeneratorError('none of the four candidate characters produced the unknown token');
    for (const [name, text] of [['unk', unkChar], ['unk twice', `${unkChar}${unkChar} x`]]) {
      const ids = enc(text);
      encodeCases.push({ name, text, tokens: tokenizer.model.convert_ids_to_tokens(ids), ids });
    }

    const inner = text => {
      const ids = enc(text);
      if (ids.length < 3) throw new GeneratorError(`encode of ${JSON.stringify(text)} has no inner tokens`);
      return ids.slice(1, -1);
    };
    const decodeInputs = [
      ['special and language tokens skipped', [2, engId, ...inner('Hello world.'), 2, 1, srcId]],
      ['leading space removed', inner('Hello')],
      ['clean-up before punctuation', inner("Yes , I do n't know . It 's 5 ! Really ?")],
      ['contractions', inner("I 'm sure they 're here , we 've seen it")],
      ['unk', [unkId, ...inner('word')]],
      ['out of range id', [tokenizer.model.vocab.length + 5]],
      ['non-ASCII', inner('mbɔ́tɛ é')],
      ['special only', [2, engId, 2]]
    ];
    for (const [name, ids] of decodeInputs) {
      decodeCases.push({ name, ids, text: tokenizer.decode(ids, { skip_special_tokens: true }) });
    }

    tokenizerFacts = {
      vocabSize: tokenizer.model.vocab.length,
      mergeCount: tokenizer.model.merges.length,
      addedTokenCount: tokenizer.added_tokens.length,
      languageCodes: [...tokenizer.language_codes],
      ids: { lin_Latn: srcId, eng_Latn: engId, fra_Latn: fraId },
      unkTokenId: unkId,
      specialTokens: [...tokenizer.special_tokens],
      cleanUpTokenizationSpaces: tokenizer.clean_up_tokenization_spaces
    };

    const linLines = readFileSync(join(FLORES, 'lin_Latn.health20.txt'), 'utf8').split('\n');
    const engLines = readFileSync(join(FLORES, 'eng_Latn.health20.txt'), 'utf8').split('\n');
    if (linLines.at(-1) === '') linLines.pop();
    if (engLines.at(-1) === '') engLines.pop();
    if (linLines.length !== 20 || engLines.length !== 20) {
      throw new GeneratorError(`expected 20 lines per FLORES file, got ${linLines.length} and ${engLines.length}`);
    }
    for (const line of [...linLines, ...engLines]) {
      for (const ch of line) {
        if (ch.codePointAt(0) > 0xffff) throw new GeneratorError('a sentence has a code point above U+FFFF');
      }
      if (!asrForm(line)) throw new GeneratorError('an ASR form is empty');
    }
    for (let lineNo = 0; lineNo < linLines.length; lineNo++) {
      const textLine = linLines[lineNo];
      const asrLine = asrForm(textLine);
      sentences.push({
        line: lineNo + 1,
        forms: {
          text: { sha256: sha256(Buffer.from(textLine, 'utf8')) },
          asr: { sha256: sha256(Buffer.from(asrLine, 'utf8')) }
        }
      });
    }

    for (const dtype of ['fp32', 'q8']) {
      const start = performance.now();
      created.length = 0;
      const model = await AutoModelForSeq2SeqLM.from_pretrained(MODEL_ID, { dtype });
      try {
        const names = Object.keys(model.sessions).sort();
        if (JSON.stringify(names) !== JSON.stringify(['decoder_model_merged', 'model'])) {
          throw new GeneratorError(`${dtype}: session keys are ${JSON.stringify(names)}`);
        }
        const expectedFiles = dtype === 'fp32'
          ? { model: 'onnx/encoder_model.onnx', decoder_model_merged: 'onnx/decoder_model_merged.onnx' }
          : { model: 'onnx/encoder_model_quantized.onnx', decoder_model_merged: 'onnx/decoder_model_merged_quantized.onnx' };
        sessions[dtype] = {};
        for (const key of names) {
          const session = model.sessions[key];
          const rec = created.find(c => c.session === session);
          if (!rec) throw new GeneratorError(`${dtype}/${key}: session was not created through InferenceSession.create`);
          const file = relative(join(NLLB_ROOT, MODEL_ID), rec.source).split(sep).join('/');
          if (file !== expectedFiles[key]) {
            throw new GeneratorError(`${dtype}/${key}: opened ${file}, expected ${expectedFiles[key]}`);
          }
          sessions[dtype][key] = {
            file,
            options: rec.options,
            inputNames: [...session.inputNames],
            outputNames: [...session.outputNames]
          };
        }

        if (dtype === 'fp32') {
          modelConfig = {};
          for (const key of ['d_model', 'encoder_layers', 'decoder_layers', 'encoder_attention_heads',
            'decoder_attention_heads', 'vocab_size', 'max_position_embeddings', 'scale_embedding']) {
            modelConfig[key] = model.config[key];
          }
          const gc = model._prepare_generation_config(null, { forced_bos_token_id: engId });
          generationConfig = {};
          for (const key of ['decoder_start_token_id', 'bos_token_id', 'eos_token_id', 'pad_token_id',
            'max_length', 'max_new_tokens', 'min_length', 'min_new_tokens', 'num_beams', 'do_sample',
            'repetition_penalty', 'no_repeat_ngram_size', 'forced_bos_token_id', 'forced_eos_token_id',
            'begin_suppress_tokens', 'suppress_tokens', 'bad_words_ids']) {
            generationConfig[key] = generationValue(gc[key]);
          }
          const list = model._get_logits_processor(gc, 1, null);
          logitsProcessors = list.processors.map(p => p.constructor.name);
          const extra = logitsProcessors.filter(n => n !== 'ForcedBOSTokenLogitsProcessor' && n !== 'ForcedEOSTokenLogitsProcessor');
          if (!logitsProcessors.includes('ForcedBOSTokenLogitsProcessor') || extra.length) {
            throw new GeneratorError(`unexpected logits processors: ${JSON.stringify(logitsProcessors)}`);
          }
          decoding = {
            srcLang: SRC_LANG,
            tgtLang: TGT_LANG,
            generationConfig,
            logitsProcessors,
            argmaxTies: 'first',
            tokenizerOptions: TOKENIZER_OPTIONS,
            skipSpecialTokens: true,
            sources
          };
          if (generationConfig.decoder_start_token_id !== 2 || generationConfig.eos_token_id !== 2) {
            throw new GeneratorError(`unexpected decoder start or EOS: ${JSON.stringify(generationConfig)}`);
          }
        }

        for (let lineNo = 0; lineNo < linLines.length; lineNo++) {
          const textLine = linLines[lineNo];
          const asrLine = asrForm(textLine);
          const entry = sentences[lineNo];

          for (const form of ['text', 'asr']) {
            const text = form === 'text' ? textLine : asrLine;
            const gaps = [];
            const kwargs = { src_lang: SRC_LANG, tgt_lang: TGT_LANG };
            const inputs = tokenizer._build_translation_inputs(text, TOKENIZER_OPTIONS, kwargs);
            const attention = Array.from(inputs.attention_mask.data, Number);
            if (!attention.length || attention.some(v => v !== 1)) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: attention mask is not all ones`);
            }
            const sourceIds = Array.from(inputs.input_ids.data, Number);

            let capture = null;
            if (dtype === 'fp32' && lineNo === 0 && form === 'text') {
              const rec = { active: true, model: [], decoder_model_merged: [], logitsDim: null };
              capture = rec;
              for (const [key, session] of Object.entries(model.sessions)) {
                const original = session.run.bind(session);
                session.run = async (feedArgs, options) => {
                  const result = await original(feedArgs, options);
                  if (!rec.active || rec[key].length >= (key === 'model' ? 1 : 2)) return result;
                  rec[key].push(describeFeeds(feedArgs));
                  if (key === 'decoder_model_merged' && rec[key].length === 1) {
                    rec.logitsDim = result.logits?.dims.at(-1) ?? null;
                  }
                  return result;
                };
              }
            }
            const out = await model.generate({ ...inputs, ...kwargs, logits_processor: [new GapObserver(gaps)] });
            if (capture) capture.active = false;
            const ids = Array.from(out.data, Number);
            const decoded = tokenizer.decode(ids, { skip_special_tokens: true });
            const stoppedAt = ids.at(-1) === generationConfig.eos_token_id ? 'eos'
              : ids.length >= generationConfig.max_length ? 'max_length' : 'other';
            if (out.dims.length !== 2 || out.dims[0] !== 1) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: out.dims is ${JSON.stringify(out.dims)}`);
            }
            if (ids[0] !== generationConfig.decoder_start_token_id || ids[1] !== engId) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: ids start ${JSON.stringify(ids.slice(0, 2))}`);
            }
            if (gaps.length !== ids.length - 1) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: ${gaps.length} gaps for ${ids.length} ids`);
            }
            if (stoppedAt !== 'eos' && stoppedAt !== 'max_length') {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: stoppedAt ${stoppedAt}`);
            }
            if (capture) {
              feeds.sentence = 1;
              feeds.form = 'text';
              feeds.encoder = capture.model[0];
              feeds.decoderFirst = capture.decoder_model_merged[0];
              feeds.decoderSecond = capture.decoder_model_merged[1];
              logitsDim = capture.logitsDim;
            }

            const target = entry.forms[form];
            if (dtype === 'fp32') target.sourceIds = sourceIds;
            else if (sourceIds.join(',') !== target.sourceIds.join(',')) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: source ids differ between dtypes`);
            }
            if (dtype === 'fp32') {
              target.fp32 = { ids, text: decoded, stoppedAt, gaps: pack(gaps, 'float32', [gaps.length]) };
            } else {
              target.q8 = { ids, text: decoded, stoppedAt };
              if (ids.join(',') === target.fp32.ids.join(',') && decoded === target.fp32.text) q8Matches[form]++;
            }
            if (decoded !== tokenizer.batch_decode(out, { skip_special_tokens: true })[0]) {
              throw new GeneratorError(`${dtype} sentence ${lineNo + 1} ${form}: decode and batch_decode disagree`);
            }
            if (dtype === 'q8') {
              console.log(`${String(lineNo + 1).padStart(2)} ${form.padEnd(4)} ${String(ids.length).padStart(3)} ids, ${stoppedAt}, q8=fp32 ${ids.join(',') === target.fp32.ids.join(',') && decoded === target.fp32.text}, ${JSON.stringify(decoded)}`);
            }
          }
        }

        if (dtype === 'fp32' && (!feeds.encoder || !feeds.decoderFirst || !feeds.decoderSecond || !logitsDim)) {
          throw new GeneratorError('the first fp32 sentence did not capture both encoder and decoder feeds');
        }
        console.log(`${dtype}: ${((performance.now() - start) / 1000).toFixed(1)} s`);
      } finally {
        await model.dispose();
      }
    }
  } finally {
    // onnxruntime-node aborts if a session is alive at exit.
    // The tokenizer has no native session to dispose.
  }

  golden = {
    generator: 'tools/golden/nllb.mjs',
    reference: { transformers: tfVersion, onnxruntimeNode: ortVersion, platform: `${process.platform}-${process.arch}` },
    notice: 'The fp32 and q8 `text` fields are machine translations of FLORES-200 sentences (CC BY-SA 4.0) and are adaptations of them under the same licence; see tests/fixtures/flores/README.md. Source sentences appear only as a line number and a SHA-256.',
    model: {
      repo: 'Xenova/nllb-200-distilled-600M',
      revision: '261c31d1a5732c67cdd16d80e8d6088507c7ccea',
      folder: MODEL_ID,
      files: pins.files,
      graphs: {
        fp32: { encoder: sessions.fp32.model.file, decoder: sessions.fp32.decoder_model_merged.file },
        q8: { encoder: sessions.q8.model.file, decoder: sessions.q8.decoder_model_merged.file }
      },
      sessions,
      feeds,
      logitsDim,
      config: modelConfig,
      tokenizer: tokenizerFacts
    },
    decoding: {
      srcLang: SRC_LANG,
      tgtLang: TGT_LANG,
      generationConfig,
      logitsProcessors,
      argmaxTies: 'first',
      tokenizerOptions: TOKENIZER_OPTIONS,
      skipSpecialTokens: true,
      sources
    },
    nfkcCases,
    encodeCases,
    decodeCases,
    asrForm: {
      rule: [
        's.toLowerCase()',
        "replace every code point that is not \\p{L}, \\p{M} or \\p{Nd} (tested with the u flag) with ' '",
        "replace ɛ with e and ɔ with o",
        'collapse runs of spaces to one, and trim'
      ]
    },
    sentences,
    notes: [
      'Generated by tools/golden/nllb.mjs from transformers.js and onnxruntime-node; never edit by hand.',
      'ids include the decoder start token and the forced target-language token; the text is the pipeline decode with skip_special_tokens.',
      'Packed arrays are little-endian IEEE 754, base64; dims are row-major.',
      'gaps are top-one minus top-two of the processed scores the sampler sees, one per generated token; the forced step is Infinity.',
      'Source sentences are identified by line number and SHA-256 only; see the notice above.',
      'fp32 is the reference; q8 ids and text are recorded for comparison and are not required to match.',
      'decodeCases has no empty-array case: transformers.js 3.8.1 refuses to decode [], so the port\'s "" for it is its own choice, not a reference expectation.',
      'asrForm follows Decision 12 and is the same rule in Python and Kotlin.'
    ]
  };

  const text = JSON.stringify(golden, null, 2) + '\n';
  if (text.includes(ROOT)) throw new GeneratorError('the golden would contain an absolute path, which must never be committed');
  console.log(`q8=fp32: text ${q8Matches.text}/20, asr ${q8Matches.asr}/20`);

  if (!checking) {
    mkdirSync(dirname(DEST), { recursive: true });
    writeFileSync(DEST, text);
    console.log(`golden nllb.json (${Buffer.byteLength(text)} bytes)`);
    return 0;
  }
  if (!existsSync(checkPath)) {
    console.log(`nllb golden missing: ${checkPath}`);
    return 1;
  }
  const stored = readFileSync(checkPath);
  if (Buffer.from(text).equals(stored)) {
    console.log(`nllb golden fresh (${Buffer.byteLength(text)} bytes)`);
    return 0;
  }
  try {
    const before = JSON.parse(stored.toString('utf8')).reference?.platform;
    if (before !== `${process.platform}-${process.arch}`) {
      console.error(`note: the golden was recorded on ${before}, this machine is ${process.platform}-${process.arch}; token ids may legitimately differ`);
    }
  } catch {
    // reported below
  }
  console.log(`nllb golden is stale: ${checkPath}`);
  let parsed = null;
  try { parsed = JSON.parse(stored.toString('utf8')); }
  catch { console.error('  stored: not JSON'); }
  if (parsed !== null) {
    const differing = diffPaths(parsed, JSON.parse(text));
    if (differing.length) for (const p of differing) console.error(`  differs at ${p}`);
    else console.error('  same JSON, different bytes');
  }
  return 1;
}

process.exitCode = await main().catch(err => {
  console.error(err instanceof GeneratorError ? `nllb.mjs: ${err.message}` : err);
  return 3;
});
