# Plan: what must be done before a Lingala user test

Written 2026-11-30, when the owner deferred Lingala in favour of an English pilot (D15 in
[ios-android-mirror-plan.md](ios-android-mirror-plan.md)). This plan lists what the Android and
iPhone apps need before Lingala speakers test them, and in what order. The mirror plan's Step 4
(4.1 to 4.9), Step 5 and milestones X3, X4, X5 and X8 hold the design. This plan does not repeat
the design. It orders the work and says when each part is done.

## Where Lingala stands (2026-11-30)

**Done:**
- **The web app:** Lingala is data there, for input, output, screen and fill. The catalogue is
  machine-authored and records `reviewedByNativeSpeaker: false`
  ([ln.strings.js:5](src/i18n/catalog/ln.strings.js#L5)).
- **`core`:** it has the Lingala speech normalizer (`SpeechNormalizer.kt`, from
  `src/speech-normalize.js`) and the two form versions (`FormVersions.kt`, D12).
- **The 4.5 yes-and-no fix** is in, with `lingala-readback-hesitation.yaml`.
- **Models,** in `:models`, on the host JVM, `ssa35` and the iOS simulator, never on a phone
  (mirror plan, Runs 9 and 10; `ios/SPIKES.md` §3b.7 and §3b.8):
  - MMS ASR with the `lin`, `fra` and `eng` adapters, and MMS language ID. The q8 copies peaked at
    about 2.2 to 2.4 GB.
  - NLLB-200 distilled 600M. q8 peaked at 3060 MiB on `ssa35` and 3496 MiB on the simulator, and
    agreed with fp32 on 7 of 20 FLORES sentences.
  - The swappable-adapter MMS graph (`onnx-swap/`) is exported and pinned, but not wired into
    `:models`.

**Not done:**
- Lingala in either app: no Language screen, no Lingala pack and no pack import, no MMS or NLLB
  in the app, and no second form version on the Export screen.
- Simba-TTS-lin: no ONNX export, no `VitsTokenizer` golden, no runtime, no `audio-ln/` clips and
  no `tools/build-audio-ln.py` (Run 11).
- Lingala recordings: none, so there is no language-ID threshold and no accuracy figure.
- Reviewer tooling: no `tools/import-questions.mjs`, so a reviewed sheet has no way back into
  `ln.strings.js`.
- The disclosure: the spoken and on-screen notice that the Lingala is machine-made (4.1) is not
  built, not even in the web app.
- The Lingala turn scenarios: `lingala-interview.yaml`, `lingala-tap-only.yaml` and
  `lingala-no-pack.yaml` do not exist.
- People: there is one Lingala volunteer (D14) and no organisation.

## Before anything here: the English pilot

The English pilot (mirror plan, "Next: the English pilot", milestone P1) must be done on a
platform before Lingala work on that platform's app starts. Lingala adds to the same app:
- the same Android app on `:ui`;
- the same voice path, now proven on a phone;
- the same VoiceOver and TalkBack fixes;
- the same packaging.

Only the volunteer review (L1) and the model and tooling work (L3's export, L4's wiring and its
host tests) can run before or during the pilot.

## What the first Lingala user test is

It is a moderated test with Lingala speakers, using synthetic personas as in the English pilot.
How much of the app is in Lingala is the owner's choice (question 1 below). This plan assumes the
smallest useful version, **test 1**:

- Lingala prompts and read-backs spoken by Simba;
- answers by tap and typing, with voice offered only where the owner accepts it unmeasured;
- version A of each form (as given), and version B (English translation) when the pack is
  installed;
- the disclosure on every Lingala session, unless the review (L1) is in.

Full voice input in Lingala, measured per question type (X5), is **test 2**. It needs recordings
from 10 or more speakers (4.4), and there is one volunteer.

## The work, in order

Each item says what is done when it is done. Follow the JS-first rule throughout: change
`src/`, regenerate the goldens, then port.

### L1. The words: review, import and disclosure (X4)

Start now. It needs no code from the pilot.
- Export the review sheet with `node tools/export-questions.mjs --lang ln` and give it to the
  volunteer, along with the questions in 4.1: numbers in Lingala or French, how to say a year, how
  formal "you" is, and proper nouns.
- Write `tools/import-questions.mjs`. It refuses any line whose English source changed since the
  export.
- Build the disclosure in the web reference first: one spoken and on-screen notice at the start of
  each Lingala session while `reviewedByNativeSpeaker` is false. Then port it.
- Give the `:ui` labels real catalogue keys with Lingala strings (TODO.md, "The `:ui` label
  catalogue"). Today the screens pass English source strings through `I18n.translate`.

**Done when:** the review is imported and `reviewedByNativeSpeaker` is `true`, with whose usage it
reflects recorded. Until then the disclosure ships in both apps.

### L2. Choosing the language (4.2)

- Add a Language screen before Setup: two full-width buttons, each read in its own language, and
  one bilingual clip.
- Before the microphone prompt, explain in the chosen language what is about to appear.
- If Lingala is chosen without the pack, say so in Lingala and run the interview with tap and type
  only, with no version B (`lingala-no-pack.yaml`).
- Tag every text run with its language in `UiState`, as 4.9 says.

**Done when:** the screen is in `:ui` on both platforms, its UI test passes, and choosing Lingala
sets input, output and screen to `ln` with fill in English.

### L3. Lingala speech output: Simba (Run 11, X3)

1. **Export.** Write a pinned script that exports `UBC-NLP/Simba-TTS-lin` to ONNX. Try fp16 and
   int8, and pin the revision and SHA-256 in `tools/fetch-model.mjs`.
2. **Tokenizer golden.** Add a `VitsTokenizer` golden from `transformers`, blank tokens included,
   and the normalizer golden: every catalogue string and read-back template maps into Simba's 39
   symbols, with no digit left over.
3. **Runtime.** Run VITS in `:models` with fixed noise scales and a per-utterance seed (4.3,
   item 4), on the host JVM, `ssa35` and the simulator.
4. **Clips.** Write `tools/build-audio-ln.py` and render every fixed string into `audio-ln/` with
   its manifest. Extend `tests/audio-manifest.js` to Lingala, and pin the clips into both apps.
5. **In the apps.** Wire the `SpeechPort` to clips for prompts and Simba for anything with an
   answer in it. Play from memory only (`AudioTrack` or `AVAudioPlayerNode`), never written to
   disk. Simba ships inside the app, not in the pack.
6. **Phones.** Measure time to first audio and real-time factor on a phone of each platform,
   against the 700 ms earcon budget.
7. **Listening.** The volunteer listens to a sample, digit strings above all. Fix mispronounced
   words with respelling rules or catalogue spelling.

**Done when:** steps 1 to 6 pass and the volunteer has listened (X3).

### L4. Translation into version B (4.7 and 4.8)

- Add NLLB to the app: it runs in the background on reaching Review, and again for each answer
  changed later. It runs one sentence at a time with a length cap, and is cached by the SHA-256 of
  the source text in the encrypted session and the JSON export.
- On Review, show "Machine translation" under each original, editable by a helper. An edited
  translation loses its `[MT]` mark.
- On Export, write both versions of each chosen form, add "Save all" (`OpenDocumentTree` on
  Android, several documents in one `fileExporter` on iOS), and add the addenda and the appendix
  from 4.7. Both versions go through `PdfSelfCheck`.
- Add `lingala-interview.yaml` with both fill plans, run on both platforms.
- Run q8 NLLB on a phone of each platform. The simulator peak of 3496 MiB is a warning for 4 GB
  iPhones (mirror plan 3b, "Memory on iOS").
- The volunteer rates a sample of translations. Until then, Export and the addendum say the
  translation is unchecked.

**Done when:** a typed Lingala interview exports versions A and B of both forms on each phone, and
both versions pass the self-check.

### L5. The Lingala pack (Distribution)

- Define `ssa-assistant-ln-pack-<version>.zip`: MMS ASR and its adapters, MMS language ID, and
  NLLB. The hashes are compiled into the app.
- Import it through SAF `OpenDocument` on Android and through `fileImporter` or "Open in" on iOS.
  Refuse any mismatch, and unpack into private storage excluded from backup. The app never
  downloads it.
- Add the adapter test: a pack with one byte changed is refused.
- Measure and publish the pack's size.

**Done when:** the pack imports on a phone of each platform, and the tampered-pack test passes.

### L6. Lingala voice input (4.4; test 1 only if the owner accepts it unmeasured)

- Wire the per-answer flow into the app: the capture gates, then language ID restricted to `ln`,
  `fr` and `en`, then MMS ASR with that adapter, then the parser. Load one model at a time. Decide
  whether to wire `onnx-swap/` or keep one graph per adapter.
- Until measured, read back every Lingala voice answer whatever the setting, and keep tap and type
  on screen (D8).
- Until there are recordings, there is no language-ID threshold, so "unsure" means Lingala.
- Run q8 MMS on a phone of each platform. Check whether a free Apple ID can sign the
  increased-memory-limit entitlement. If MMS does not fit a phone, that phone is tap and type only.
- Add `lingala-tap-only.yaml`.

**Done when (test 1):** a spoken Lingala answer is read back and kept on each phone, or the
platform is marked tap and type only. **Done when (test 2):** X5, scored per type from 10 or more
speakers, and the input matrix narrowed.

### L7. Screen readers in Lingala (4.9, 3d)

- Check whether Compose Multiplatform passes span locales to VoiceOver and TalkBack.
- Ask the volunteer whether tagging Lingala as `fr` sounds clearer than the default voice.
- Check that text the app speaks with Simba is not also announced.

**Done when:** a VoiceOver and a TalkBack pass in Lingala, from the Language screen to Export,
with the fixes or the setting recorded.

### L8. Notices and the last checks

- Add a Notices screen on both platforms: MMS and NLLB (CC BY-NC 4.0), Simba-TTS-lin (CC BY 4.0,
  with the "Voice of a Continent" citation), FLORES-200 if any of it ships, the code licences, and
  the non-commercial statement (owner, 2026-11-29).
- Re-run the airplane-mode "both forms" interview in Lingala on each phone, App Privacy Report,
  and the binary and APK audits with the models linked.
- Write the README section for installing the pack.

**Done when:** the privacy gates from the English pilot pass again with Lingala on.

## Order and what can run in parallel

```
now, alongside the pilot:   L1 review and import tool     L3 steps 1-3 (export, goldens, runtime)
after the pilot:            L2  ->  L3 steps 4-7  ->  L5  ->  L4  ->  L7  ->  L8
test 1 voice, if accepted:  L6 (after L5)
test 2:                     L6 with X5 recordings
```

A Lingala test 1 needs L1 (or the disclosure), L2, L3, L5 and L4, plus L7 and L8. L6 is part of
test 1 only if the owner says so.

## People

- **The one volunteer (D14)** can review the catalogue (L1), listen to Simba (L3), rate
  translations (L4) and give an opinion on screen-reader voices (L7).
- **One volunteer cannot:**
  - make the multi-speaker recording set (X5);
  - stand in for blind Lingala-speaking testers;
  - settle Kinshasa against Brazzaville usage.
- **Testers for the user test itself** still have to be found. They should be Lingala speakers,
  and ideally blind or low-vision.

## Open questions for the owner

1. **Test 1's scope:** tap and type with Simba speaking (this plan's default), or does it also
   offer unmeasured Lingala voice input (L6)?
2. **Version B in test 1:** test it from the start, or test version A only and add the translation
   later? Without L4 and L5, test 1 is shorter by two items.
3. **Recruiting:** how to find Lingala-speaking testers, and the 10 or more speakers X5 needs,
   without an organisation.
4. **Without the review:** if the review is not back, does test 1 run with the disclosure, or wait
   for it?

## Not in scope

French as a release target; translating French answers; spoken number words beyond digits; the
LLM. These are as in the mirror plan's "Out of scope".
