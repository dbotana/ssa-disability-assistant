#!/usr/bin/env python3
"""Cross-check the pinned NLLB-200 export against three independent views.

Run from the repo root with the MMS export venv's interpreter (no other model
process may run at the same time):

  android/models/third_party/mms-1b-all/.venv/bin/python tools/golden/nllb-crosscheck.py

It compares, for each of the 20 FLORES-200 health sentences in both forms:

  (a) Meta's PyTorch model with the pinned weights, against the golden's fp32 ids;
  (b) the pinned fp32 ONNX graphs in Python onnxruntime 1.22.0, against the same ids;
  (c) Python's fast NLLB tokenizer source ids, against the transformers.js ids;

and computes chrF of PyTorch's, fp32's and q8's text against the English
reference. It writes android/models/third_party/nllb-200-distilled-600M/
crosscheck-report.json (git-ignored); it never writes into a golden.

Exit codes:
  0  the cross-check ran and the export passes;
  1  the export fails the cross-check (a PyTorch id difference that is not a
     near-tie);
  2  a package, pin, model file, fixture or the golden is missing or wrong;
  3  the arguments were wrong, or an assertion/failure inside the script occurred.

Nothing here touches the network: the Hugging Face libraries are put in offline
mode before they are imported, and every model is read from its pinned local
folder. Memory: PyTorch (about 2.5 GB) and ORT's fp32 graphs (about 3.5 GB) are
both alive in this one process; each translation's logits are freed before the
next one. Run nothing else alongside it.

The helpers check_packages, sha256_file, read_sums, rel, log and peak_rss_bytes
are copied from tools/golden/mms.py rather than imported from it.
"""

import os

for _name in ('HF_HUB_OFFLINE', 'TRANSFORMERS_OFFLINE', 'HF_HUB_DISABLE_TELEMETRY'):
    os.environ[_name] = '1'

import gc
import hashlib
import json
import re
import resource
import sys
import time
import unicodedata
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NLLB_ROOT = ROOT / 'android' / 'models' / 'third_party' / 'nllb-200-distilled-600M'
XENOVA = NLLB_ROOT / 'xenova'
META = NLLB_ROOT / 'meta'
PINS = ROOT / 'android' / 'models' / 'nllb.SHA256SUMS'
REQUIREMENTS = ROOT / 'tools' / 'export-mms' / 'requirements.txt'
GOLDEN = ROOT / 'android' / 'models' / 'src' / 'commonTest' / 'resources' / 'golden' / 'nllb.json'
REPORT = NLLB_ROOT / 'crosscheck-report.json'
FLORES = ROOT / 'tests' / 'fixtures' / 'flores'
FLORES_PINS = FLORES / 'SHA256SUMS'
LIN_FIXTURE = FLORES / 'lin_Latn.health20.txt'
ENG_FIXTURE = FLORES / 'eng_Latn.health20.txt'
SRC_LANG = 'lin_Latn'
TGT_LANG = 'eng_Latn'
FORMS = ('text', 'asr')
SESSION_PROVIDERS = ['CPUExecutionProvider']
CHRF_ORDERS = range(1, 7)
BETA_SQUARED = 4.0
CHRF_LABEL = ('chrF (char 6-grams, β = 2, whitespace removed; written out in '
              'tools/golden/nllb-crosscheck.py, not sacreBLEU-verified)')
USAGE = ('usage: android/models/third_party/mms-1b-all/.venv/bin/python '
         'tools/golden/nllb-crosscheck.py')

# tools/node_modules/@huggingface/transformers/src/tokenizers.js:2395-2396
# (Precompiled.normalize), and its Replace of ' {2,}' at 1072.
JS_CONTROL = re.compile('[\u0001-\u0008\u000b\u000e-\u001f\u007f\u008f\u009f]')
JS_TO_SPACE = re.compile('[\u0009\u000a\u000c\u000d\u00a0\u1680\u2000-\u200f'
                         '\u2028\u2029\u202f\u205f\u2581\u3000\ufeff\ufffd]')
JS_SPACES = re.compile(' {2,}')


class GeneratorError(Exception):
    """An assertion, or any other internal failure: exit 3."""


class Missing(Exception):
    """A missing or wrong package, pin, file or golden: exit 2."""


def log(msg=''):
    print(msg, flush=True)


def rel(path):
    """A path relative to the repo root, for messages; never an absolute path."""
    try:
        return Path(path).resolve().relative_to(ROOT).as_posix()
    except ValueError:
        return str(path)


# --- 1. Packages and pins (copied from tools/golden/mms.py) ------------------

def check_packages():
    """Every `name==version` of requirements.txt must be installed at that version."""
    import importlib.metadata as im

    if not REQUIREMENTS.is_file():
        raise Missing(f'{rel(REQUIREMENTS)} is missing')
    wanted = {}
    for line in REQUIREMENTS.read_text(encoding='utf-8').splitlines():
        line = line.split('#', 1)[0].strip()
        if not line:
            continue
        m = re.fullmatch(r'([A-Za-z0-9_.\-]+)==([A-Za-z0-9_.+\-]+)', line)
        if not m:
            raise GeneratorError(f'{rel(REQUIREMENTS)} has a line this script cannot read: {line!r}')
        wanted[m.group(1)] = m.group(2)
    problems = []
    for name, version in wanted.items():
        try:
            have = im.version(name)
        except im.PackageNotFoundError:
            problems.append(f'{name} is not installed (want {version})')
            continue
        if have != version:
            problems.append(f'{name} is {have}, want {version}')
    if problems:
        raise Missing('the venv does not match tools/export-mms/requirements.txt: ' + '; '.join(problems) +
                      '. Run this script with android/models/third_party/mms-1b-all/.venv/bin/python; '
                      'recreate that venv with: python3.11 -m venv .venv && '
                      '.venv/bin/pip install -r tools/export-mms/requirements.txt')
    return {name: im.version(name) for name in wanted}


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 22), b''):
            h.update(chunk)
    return h.hexdigest()


def read_sums(path, comments=False):
    """`<sha256>  <path>` lines, in file order, as a dict."""
    if not path.is_file():
        raise Missing(f'{rel(path)} is missing')
    out = {}
    for n, line in enumerate(path.read_text(encoding='utf-8').splitlines(), 1):
        if not line.strip() or (comments and line.startswith('#')):
            continue
        m = re.fullmatch(r'([0-9a-f]{64})  (\S(?:.*\S)?)', line)
        if not m:
            raise Missing(f'{rel(path)}:{n} is not a "<sha256>  <path>" line: {line!r}')
        if m.group(2) in out:
            raise Missing(f'{rel(path)}:{n} lists {m.group(2)} twice')
        out[m.group(2)] = m.group(1)
    return out


def peak_rss_bytes():
    r = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    return r if sys.platform == 'darwin' else r * 1024  # bytes on macOS, KiB on Linux


# --- 2. Inputs ---------------------------------------------------------------

def read_fixture_lines(path):
    """The generator's exact read: split on LF and drop one trailing empty line."""
    lines = path.read_text(encoding='utf-8').split('\n')
    if lines and lines[-1] == '':
        lines.pop()
    if len(lines) != 20:
        raise Missing(f'{rel(path)} has {len(lines)} lines, want 20')
    return lines


def verify_inputs():
    pins = read_sums(PINS, comments=True)
    for name, want in pins.items():
        parts = Path(name).parts
        if Path(name).is_absolute() or '..' in parts:
            raise Missing(f'{rel(PINS)} lists an unsafe path: {name!r}')
        f = NLLB_ROOT / name
        if not f.is_file():
            raise Missing(f'{rel(f)} is missing. Run: node tools/fetch-model.mjs --verify nllb')
        have = sha256_file(f)
        if have != want:
            raise Missing(f'{rel(f)} is not the pinned file ({have}, pinned {want}). '
                          'Run: node tools/fetch-model.mjs --verify nllb')

    fixtures = read_sums(FLORES_PINS)
    for f in (LIN_FIXTURE, ENG_FIXTURE):
        if f.name not in fixtures:
            raise Missing(f'{rel(f)} is not in {rel(FLORES_PINS)}')
        if not f.is_file():
            raise Missing(f'{rel(f)} is missing')
        have = sha256_file(f)
        if have != fixtures[f.name]:
            raise Missing(f'{rel(f)} is not the pinned file ({have}, pinned {fixtures[f.name]})')

    if not GOLDEN.is_file():
        raise Missing(f'{rel(GOLDEN)} is missing')
    try:
        golden = json.loads(GOLDEN.read_text(encoding='utf-8'))
    except (UnicodeDecodeError, ValueError) as err:
        raise Missing(f'{rel(GOLDEN)} is not valid JSON: {err}')
    if golden.get('generator') != 'tools/golden/nllb.mjs':
        raise Missing(f'{rel(GOLDEN)} is not the nllb.mjs golden')
    facts = golden.get('model', {})
    decoding = golden.get('decoding', {})
    for key in ('config', 'tokenizer'):
        if key not in facts:
            raise Missing(f'{rel(GOLDEN)} has no model.{key}')
    if not isinstance(facts['tokenizer'].get('ids'), dict):
        raise Missing(f'{rel(GOLDEN)} has no model.tokenizer.ids')
    for key in ('generationConfig', 'logitsProcessors'):
        if key not in decoding:
            raise Missing(f'{rel(GOLDEN)} has no decoding.{key}')
    sentences = golden.get('sentences')
    if not isinstance(sentences, list) or len(sentences) != 20:
        raise Missing(f'{rel(GOLDEN)} does not hold 20 sentences')
    for i, entry in enumerate(sentences, 1):
        if not isinstance(entry, dict) or entry.get('line') != i:
            raise Missing(f'{rel(GOLDEN)} sentence {i} has no matching line number')
        forms = entry.get('forms')
        if not isinstance(forms, dict) or set(forms) != set(FORMS):
            raise Missing(f'{rel(GOLDEN)} sentence {i} has no both forms')
        for form in FORMS:
            value = forms[form]
            if not isinstance(value, dict) or not isinstance(value.get('sourceIds'), list):
                raise Missing(f'{rel(GOLDEN)} sentence {i} {form} has no sourceIds')
            for dtype in ('fp32', 'q8'):
                out = value.get(dtype)
                if not isinstance(out, dict) or not isinstance(out.get('ids'), list) or 'text' not in out:
                    raise Missing(f'{rel(GOLDEN)} sentence {i} {form} {dtype} has no ids/text')

    lin_lines = read_fixture_lines(LIN_FIXTURE)
    eng_lines = read_fixture_lines(ENG_FIXTURE)
    return pins, golden, lin_lines, eng_lines


def asr_form(text):
    """Decision 12's rule, in Python: lowercase, remove non L/M/Nd, ɛ→e, ɔ→o."""
    kept = []
    for ch in text.lower():
        category = unicodedata.category(ch)
        if category[0] in 'LM' or category == 'Nd':
            kept.append(ch)
        else:
            kept.append(' ')
    mapped = ''.join(kept).replace('ɛ', 'e').replace('ɔ', 'o')
    return re.sub(' +', ' ', mapped).strip()


def js_normalize(text):
    """The Python port used only to classify (c): transformers.js's
    Precompiled normalizer plus its Replace of runs of spaces."""
    text = JS_CONTROL.sub('', text)
    text = JS_TO_SPACE.sub(' ', text)
    if '\uff5e' in text:
        text = '\uff5e'.join(unicodedata.normalize('NFKC', part)
                             for part in text.split('\uff5e'))
    else:
        text = unicodedata.normalize('NFKC', text)
    return JS_SPACES.sub(' ', text)


def check_sentence_hashes(lin_lines, golden):
    for i, line in enumerate(lin_lines, 1):
        for form, text in (('text', line), ('asr', asr_form(line))):
            if not text:
                raise GeneratorError(f'sentence {i} {form}: the ASR form is empty')
            have = hashlib.sha256(text.encode('utf-8')).hexdigest()
            want = golden['sentences'][i - 1]['forms'][form]['sha256']
            if have != want:
                raise GeneratorError(f'sentence {i} {form}: SHA-256 {have}, golden {want}')


# --- 3. chrF, written out (Decision 11) --------------------------------------

def chrf_stats(hyp, ref):
    """Character n-gram counts for n=1..6, after all whitespace is removed."""
    h = ''.join(ch for ch in hyp if not ch.isspace())
    r = ''.join(ch for ch in ref if not ch.isspace())
    matches, hyp_totals, ref_totals = [], [], []
    for n in CHRF_ORDERS:
        hc = Counter(h[i:i + n] for i in range(max(0, len(h) - n + 1)))
        rc = Counter(r[i:i + n] for i in range(max(0, len(r) - n + 1)))
        matches.append(sum((hc & rc).values()))
        hyp_totals.append(sum(hc.values()))
        ref_totals.append(sum(rc.values()))
    return {'matches': matches, 'hypTotals': hyp_totals, 'refTotals': ref_totals}


def chrf_score(stats):
    """P and R are means over the orders that have n-grams; F has beta = 2."""
    pairs_p = [(m, t) for m, t in zip(stats['matches'], stats['hypTotals']) if t]
    pairs_r = [(m, t) for m, t in zip(stats['matches'], stats['refTotals']) if t]
    p = sum(m / t for m, t in pairs_p) / len(pairs_p) if pairs_p else 0.0
    r = sum(m / t for m, t in pairs_r) / len(pairs_r) if pairs_r else 0.0
    if p + r == 0:
        return 0.0
    return (100.0 * (1.0 + BETA_SQUARED) * p * r /
            (BETA_SQUARED * p + r))


def add_stats(total, part):
    for key in ('matches', 'hypTotals', 'refTotals'):
        total[key] = [a + b for a, b in zip(total[key], part[key])]
    return total


def empty_stats():
    return {'matches': [0] * len(CHRF_ORDERS),
            'hypTotals': [0] * len(CHRF_ORDERS),
            'refTotals': [0] * len(CHRF_ORDERS)}


def figures(pytorch_stats, fp32_stats, q8_stats, with_stats=False):
    out = {}
    for name, stats in (('pytorch', pytorch_stats), ('fp32', fp32_stats), ('q8', q8_stats)):
        value = {'label': CHRF_LABEL, 'score': chrf_score(stats)}
        if with_stats:
            value['stats'] = stats
        out[name] = value
    return out


# --- 4. The cross-check ------------------------------------------------------

def first_difference(a, b):
    for i in range(min(len(a), len(b))):
        if a[i] != b[i]:
            return i
    return None if len(a) == len(b) else min(len(a), len(b))


def token_ids(tok, ids):
    try:
        return tok.convert_ids_to_tokens(list(ids))
    except (ValueError, TypeError) as err:
        raise GeneratorError(f'convert_ids_to_tokens failed: {err}')


def run_crosscheck(versions, golden, lin_lines, eng_lines, start):
    import numpy as np
    import torch
    import onnxruntime as ort
    from transformers import (AutoConfig, AutoModelForSeq2SeqLM, AutoTokenizer,
                              GenerationConfig)

    check_sentence_hashes(lin_lines, golden)

    decoding = golden['decoding']
    model_facts = golden['model']
    tokens = model_facts['tokenizer']['ids']
    eng_id = int(tokens[TGT_LANG])
    forced_bos = decoding['generationConfig']['forced_bos_token_id']
    if forced_bos is None or int(forced_bos) != eng_id:
        raise GeneratorError(f'forced_bos_token_id {forced_bos!r} is not {TGT_LANG} ({eng_id})')
    eos_id = int(decoding['generationConfig']['eos_token_id'])
    decoder_start = int(decoding['generationConfig']['decoder_start_token_id'])
    max_length = int(decoding['generationConfig']['max_length'])
    if eos_id != 2 or decoder_start != 2 or max_length != 200:
        raise GeneratorError('unexpected decoder start, EOS or max_length in the golden')
    force_eos = 'ForcedEOSTokenLogitsProcessor' in decoding['logitsProcessors']
    force_bos = 'ForcedBOSTokenLogitsProcessor' in decoding['logitsProcessors']
    if not force_bos:
        raise GeneratorError('the golden does not list ForcedBOSTokenLogitsProcessor')

    config_facts = model_facts['config']
    layers = int(config_facts['decoder_layers'])
    heads = int(config_facts['decoder_attention_heads'])
    d_model = int(config_facts['d_model'])
    if heads <= 0 or d_model % heads:
        raise GeneratorError('d_model is not a multiple of decoder_attention_heads')
    head_dim = d_model // heads

    tok = AutoTokenizer.from_pretrained(str(META), src_lang=SRC_LANG, local_files_only=True)
    if not tok.is_fast:
        raise GeneratorError('the tokenizer from meta/ is not a fast tokenizer')
    tokenizer_normalizer = tok.backend_tokenizer.normalizer
    if tokenizer_normalizer is None or not hasattr(tokenizer_normalizer, 'normalize_str'):
        raise GeneratorError('the tokenizer has no normalizer to compare with the JS one')

    config = AutoConfig.from_pretrained(str(META), local_files_only=True)
    model = AutoModelForSeq2SeqLM.from_config(config)
    state = torch.load(str(META / 'pytorch_model.bin'), map_location='cpu', weights_only=True)
    missing, unexpected = model.load_state_dict(state, strict=False)
    del state
    gc.collect()
    missing = sorted(str(k) for k in missing)
    unexpected = sorted(str(k) for k in unexpected)
    allowed_missing = {'lm_head.weight', 'model.encoder.embed_tokens.weight',
                       'model.decoder.embed_tokens.weight'}
    if not set(missing) <= allowed_missing:
        raise GeneratorError(f'unexpected missing state_dict keys: {missing}')
    if any(not (k.endswith('embed_positions.weights') or
                k.endswith('embed_positions._float_tensor')) for k in unexpected):
        raise GeneratorError(f'unexpected state_dict keys: {unexpected}')
    model.tie_weights()
    model.eval()
    torch.set_grad_enabled(False)

    encoder_sess = ort.InferenceSession(str(XENOVA / 'onnx/encoder_model.onnx'),
                                        sess_options=ort.SessionOptions(),
                                        providers=SESSION_PROVIDERS)
    decoder_sess = ort.InferenceSession(str(XENOVA / 'onnx/decoder_model_merged.onnx'),
                                        sess_options=ort.SessionOptions(),
                                        providers=SESSION_PROVIDERS)
    if encoder_sess.get_providers() != SESSION_PROVIDERS:
        raise GeneratorError(f'encoder providers {encoder_sess.get_providers()}')
    if decoder_sess.get_providers() != SESSION_PROVIDERS:
        raise GeneratorError(f'decoder providers {decoder_sess.get_providers()}')
    encoder_inputs = {i.name for i in encoder_sess.get_inputs()}
    if encoder_inputs != {'input_ids', 'attention_mask'}:
        raise GeneratorError(f'encoder inputs {sorted(encoder_inputs)}')
    encoder_outputs = [o.name for o in encoder_sess.get_outputs()]
    if encoder_outputs != ['last_hidden_state']:
        raise GeneratorError(f'encoder outputs {encoder_outputs}')
    decoder_inputs = {i.name for i in decoder_sess.get_inputs()}
    expected_inputs = {'input_ids', 'encoder_attention_mask', 'encoder_hidden_states',
                       'use_cache_branch'}
    for i in range(layers):
        for side in ('decoder', 'encoder'):
            for part in ('key', 'value'):
                expected_inputs.add(f'past_key_values.{i}.{side}.{part}')
    if decoder_inputs != expected_inputs:
        raise GeneratorError(f'decoder inputs do not match the golden: '
                             f'missing {sorted(expected_inputs - decoder_inputs)}, '
                             f'extra {sorted(decoder_inputs - expected_inputs)}')
    decoder_outputs = [o.name for o in decoder_sess.get_outputs()]
    expected_outputs = {'logits'}
    for i in range(layers):
        for side in ('decoder', 'encoder'):
            for part in ('key', 'value'):
                expected_outputs.add(f'present.{i}.{side}.{part}')
    if set(decoder_outputs) != expected_outputs:
        raise GeneratorError('decoder outputs do not match the golden')

    def ort_translate(source_ids):
        """The ORT loop: golden source ids, first-step BOS, then one token per step."""
        ids = np.asarray([list(source_ids)], dtype=np.int64)
        mask = np.ones_like(ids, dtype=np.int64)
        hidden = encoder_sess.run(None, {'input_ids': ids, 'attention_mask': mask})[0]
        hidden = np.asarray(hidden, dtype=np.float32)
        empty = np.zeros((1, heads, 0, head_dim), dtype=np.float32)
        sequence = [decoder_start]
        first_encoder = None
        prev_decoder = None
        raw = []
        stopped = 'max_length'
        for step in range(max_length - 1):
            use_cache = step > 0
            feeds = {
                'input_ids': np.asarray([[sequence[-1]]], dtype=np.int64),
                'encoder_attention_mask': mask,
                'encoder_hidden_states': hidden,
                'use_cache_branch': np.asarray([use_cache], dtype=np.bool_),
            }
            for i in range(layers):
                for side in ('decoder', 'encoder'):
                    for part in ('key', 'value'):
                        past_name = f'past_key_values.{i}.{side}.{part}'
                        if side == 'decoder':
                            feeds[past_name] = (empty if prev_decoder is None
                                                else prev_decoder[past_name])
                        else:
                            feeds[past_name] = (empty if first_encoder is None
                                                else first_encoder[past_name])
            outputs = decoder_sess.run(None, feeds)
            named = dict(zip(decoder_outputs, outputs))
            scores = np.array(named['logits'][0, -1], dtype=np.float32, copy=True)
            raw.append(scores)
            processed = scores.copy()
            if step == 0:
                processed.fill(-np.inf)
                processed[eng_id] = 0.0
            if force_eos and len(sequence) == max_length - 1:
                processed.fill(-np.inf)
                processed[eos_id] = 0.0
            next_id = int(np.argmax(processed))
            sequence.append(next_id)
            if first_encoder is None:
                first_encoder = {
                    f'past_key_values.{i}.encoder.{part}':
                        named[f'present.{i}.encoder.{part}']
                    for i in range(layers) for part in ('key', 'value')
                }
            prev_decoder = {
                f'past_key_values.{i}.decoder.{part}':
                    named[f'present.{i}.decoder.{part}']
                for i in range(layers) for part in ('key', 'value')
            }
            if next_id == eos_id:
                stopped = 'eos'
                break
        if sequence[-1] == eos_id:
            stopped = 'eos'
        elif len(sequence) >= max_length:
            stopped = 'max_length'
        return sequence, raw, stopped

    results = []
    corpus = {form: {source: empty_stats() for source in ('pytorch', 'fp32', 'q8')}
              for form in FORMS}
    counts = {form: {'a': 0, 'b': 0, 'c': 0} for form in FORMS}
    export_failures = 0

    for i, (line, reference) in enumerate(zip(lin_lines, eng_lines), 1):
        for form in FORMS:
            text = line if form == 'text' else asr_form(line)
            golden_form = golden['sentences'][i - 1]['forms'][form]
            golden_ids = [int(x) for x in golden_form['sourceIds']]
            golden_fp32 = [int(x) for x in golden_form['fp32']['ids']]
            golden_q8 = [int(x) for x in golden_form['q8']['ids']]

            # (c) Python's fast tokenizer.
            python_source_ids = [int(x) for x in tok(text).input_ids]
            c_k = first_difference(python_source_ids, golden_ids)
            c = {'equal': c_k is None, 'pythonIds': python_source_ids,
                 'goldenIds': golden_ids, 'firstDiff': c_k, 'cause': None}
            if c_k is not None:
                left = python_source_ids[c_k] if c_k < len(python_source_ids) else None
                right = golden_ids[c_k] if c_k < len(golden_ids) else None
                c['pythonToken'] = tok.convert_ids_to_tokens([left])[0] if left is not None else None
                c['goldenToken'] = tok.convert_ids_to_tokens([right])[0] if right is not None else None
                c['pythonNormalized'] = tokenizer_normalizer.normalize_str(text)
                c['jsNormalized'] = js_normalize(text)
                c['cause'] = 'charsmap' if c['pythonNormalized'] != c['jsNormalized'] else 'split'
            if c['equal']:
                counts[form]['c'] += 1

            # (a) Meta's PyTorch model.
            gen_config = GenerationConfig.from_pretrained(str(META), local_files_only=True)
            generated = model.generate(**tok(text, return_tensors='pt'),
                                       generation_config=gen_config,
                                       forced_bos_token_id=eng_id, num_beams=1,
                                       do_sample=False, max_length=max_length,
                                       output_logits=True, return_dict_in_generate=True)
            pt_ids = [int(x) for x in generated.sequences[0].tolist()]
            pt_text = tok.decode(pt_ids, skip_special_tokens=True)
            pt_logits = [step[0].detach().cpu().numpy().astype(np.float32, copy=True)
                         for step in generated.logits]
            del generated, gen_config

            # (b) The pinned fp32 ONNX graphs, in Python ORT.
            ort_ids, ort_logits, ort_stopped = ort_translate(golden_ids)

            a_k = first_difference(pt_ids, golden_fp32)
            a = {'equal': a_k is None, 'pytorchIds': pt_ids, 'goldenIds': golden_fp32,
                 'firstDiff': a_k, 'gapAtStep': None, 'maxDiff': None, 'verdict': 'match'}
            if a_k is None:
                counts[form]['a'] += 1
            else:
                if a_k > 0 and a_k - 1 < len(pt_logits):
                    top_two = np.partition(pt_logits[a_k - 1], -2)[-2:]
                    a['gapAtStep'] = float(top_two[1] - top_two[0])
                differences = []
                for step in range(max(0, a_k - 1)):
                    if (pt_ids[:step + 1] == ort_ids[:step + 1] and
                            step < len(pt_logits) and step < len(ort_logits)):
                        differences.append(float(np.max(np.abs(pt_logits[step] - ort_logits[step]))))
                if differences:
                    a['maxDiff'] = max(differences)
                if (a['gapAtStep'] is not None and a['maxDiff'] is not None and
                        a['gapAtStep'] <= a['maxDiff']):
                    a['verdict'] = 'near-tie'
                else:
                    a['verdict'] = 'export fails'
                    export_failures += 1

            b_k = first_difference(ort_ids, golden_fp32)
            b = {'equal': b_k is None, 'ortIds': ort_ids, 'goldenIds': golden_fp32,
                 'firstDiff': b_k, 'stoppedAt': ort_stopped}
            if b['equal']:
                counts[form]['b'] += 1

            stats = {'pytorch': chrf_stats(pt_text, reference),
                     'fp32': chrf_stats(golden_form['fp32']['text'], reference),
                     'q8': chrf_stats(golden_form['q8']['text'], reference)}
            for source in stats:
                corpus[form][source] = add_stats(corpus[form][source], stats[source])

            results.append({
                'line': i, 'form': form, 'sourceSha256': golden_form['sha256'],
                'pytorchText': pt_text,
                'a': a, 'b': b, 'c': c,
                'chrf': figures(stats['pytorch'], stats['fp32'], stats['q8']),
            })
            detail = ''
            if a_k is not None:
                detail += (f'; (a) firstDiff {a_k}, gap {a["gapAtStep"]}, '
                           f'maxDiff {a["maxDiff"]}')
            if b_k is not None:
                detail += f'; (b) firstDiff {b_k}'
            if c_k is not None:
                detail += f'; (c) firstDiff {c_k}, cause {c["cause"]}'
            log(f'{i:2d} {form:<4} (a) {a["verdict"]}, (b) {"equal" if b["equal"] else "differs"}, '
                f'(c) {"equal" if c["equal"] else c["cause"]}; chrF PyTorch '
                f'{results[-1]["chrf"]["pytorch"]["score"]:.2f}, fp32 '
                f'{results[-1]["chrf"]["fp32"]["score"]:.2f}, q8 '
                f'{results[-1]["chrf"]["q8"]["score"]:.2f}{detail}')

            del pt_ids, pt_logits, ort_ids, ort_logits, stats, a, b, c
            gc.collect()

    report = {
        'script': 'tools/golden/nllb-crosscheck.py',
        'golden': rel(GOLDEN),
        'versions': versions,
        'missing': missing,
        'unexpected': unexpected,
        'entries': results,
        'counts': {form: dict(counts[form], entries=len(lin_lines)) for form in FORMS},
        'corpusChrf': {form: figures(corpus[form]['pytorch'], corpus[form]['fp32'],
                                     corpus[form]['q8'], with_stats=True) for form in FORMS},
        'chrfLabel': CHRF_LABEL,
        'exportFailures': export_failures,
        'runtimeSeconds': time.perf_counter() - start,
        'peakRssBytes': peak_rss_bytes(),
    }
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

    log(f'versions: {versions}')
    log(f'state_dict missing: {missing}')
    log(f'state_dict unexpected: {unexpected}')
    for form in FORMS:
        n = counts[form]
        log(f'{form}: (a) {n["a"]}/20, (b) {n["b"]}/20, (c) {n["c"]}/20')
        for source in ('pytorch', 'fp32', 'q8'):
            log(f'  corpus {form} {source} chrF '
                f'{report["corpusChrf"][form][source]["score"]:.2f}')
    log(CHRF_LABEL)
    log(f'written {rel(REPORT)}')
    log(f'run in {report["runtimeSeconds"]:.1f} s; peak RSS {report["peakRssBytes"]} bytes')
    log('export fails the cross-check' if export_failures else 'export passes the cross-check')
    return 1 if export_failures else 0


def main(argv):
    start = time.perf_counter()
    if argv and argv[0] in ('-h', '--help'):
        log(USAGE)
        return 0
    if argv:
        print(USAGE, file=sys.stderr)
        return 3
    versions = check_packages()
    _pins, golden, lin_lines, eng_lines = verify_inputs()
    return run_crosscheck(versions, golden, lin_lines, eng_lines, start)


if __name__ == '__main__':
    try:
        code = main(sys.argv[1:])
    except Missing as err:
        print(f'nllb-crosscheck.py: {err}', file=sys.stderr)
        code = 2
    except GeneratorError as err:
        print(f'nllb-crosscheck.py: {err}', file=sys.stderr)
        code = 3
    except Exception:  # noqa: BLE001 - any other failure is exit 3, with its traceback
        import traceback
        traceback.print_exc()
        code = 3
    sys.exit(code)
