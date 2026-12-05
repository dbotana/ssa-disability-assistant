# Next steps

Status: this is the local-only fork. Speech is transcribed on the device,
answers are parsed locally, and the browser's Content-Security-Policy refuses
any request off localhost. The interview works end to end — verified in
headless Chromium with a fake microphone: a spoken answer transcribed,
read back, kept, stored, and the next question asked, with zero requests
off localhost. Everything still open is either verification that needs a
human, a known limitation, or an improvement.

Open items come first, ordered roughly by what would block real use. Closed
items are kept below with the detail of what was actually done, so a later
change can tell whether it is undoing a decision or fixing an oversight.

The `android` branch also carries the first pass of the on-device Android
port, built from [the Android plan](<on-device Android app for the disability forms assistant.md>).
Its review comes first.

---

# Android port

Reviewed 2026-10-08 against the plan, after the first implementation pass,
and its fixes made the same day. Nothing is committed yet. Where it stands:

- **JS steps 1–7 (M2): done.** The 21 web test files, `tools/smoke.mjs` and
  the 9 turn scenarios all pass. The goldens are generated in UTC and come
  out the same on any machine.
- **`core` port (M3): done.** Schema, Engine, Parse, Choice, Correct,
  Validate, Importer, TurnController and the whole PDF-planning side —
  HelveticaMetrics, TextFitter, FillPlanner, AddendumLayout, plus the two
  FormSpecs and the summary they build from. `./gradlew :core:test` runs 30
  tests, all passing, and **every golden now has its port and its test**:
  parse, choice and walks (as before), plus metrics, fits, fillplans,
  addendum, import and turn. Every Kotlin regex goes through one
  JS-to-platform translator (`core/js/JsRegex.kt`).
- **`pdf`, `speech`, `llm`, `app`: skeletons**, as the review found. The
  privacy and native audits around them now work and fail closed.

## Mirror X1a (2026-11-21): done on the JVM, Android and the emulator

X1a was the part of the iOS/Android mirror plan that needs only a JDK.
It passed without a Kotlin change, so no golden moved. The exact commands
and results are in the plan's *Run 2* section; the short version:

- `node tests/vendor-integrity.js`, `node tests/launcher.js` and all 22
  `node tests/*.js` pass; the Whisper decoder files are restored.
- `./gradlew :core:compileCommonMainKotlinMetadata` passes. Kotlin 2.0.21
  has no `:core:compileTestKotlinMetadata` task, so the common-test
  metadata check is deferred to X1b; a scan found no `java.*`,
  `javax.*` or `android.*` references in `commonTest`.
- `./gradlew :core:jvmTest` passes: 61 tests, 0 failures, 0 skipped, all
  13 goldens and the 12 turn scenarios.
- `./gradlew :pdf:assembleDebugAndroidTest
  :core-device:assembleDebugAndroidTest :app:assembleDebug` passes. On
  the arm64 API 35 AVD `ssa35`, `:core-device:connectedDebugAndroidTest`
  passes 61 tests and `android/tools/run-pdf-spike.sh ssa35` passes 23
  tests, re-reads 12 PDFs with 0 failures, and stays inside the size and
  time budgets.
- `node tools/smoke.mjs` passes and
  `DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs`
  says `goldens fresh`. Without the prefix it exits 1 at its `git status`
  step on this Mac (the Xcode license is not accepted).
- From `android/`, `ANDROID_HOME=~/Library/Android/sdk
  tools/audit-permissions.sh app/build/outputs/apk/debug/app-debug.apk
  app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml`
  → `permission audit clean (2 artifacts)`. Only the debug APK and debug
  manifest were audited. The release and staging merged manifests on disk
  date from 2026-10-24 and were not rebuilt, because Gradle could not run
  in the revision session's sandbox.
- [ ] Rebuild and audit the release and staging manifests:
      `./gradlew :app:processReleaseManifest :app:processStagingManifest`,
      then `tools/audit-permissions.sh` on all three
      `app/build/intermediates/merged_manifests/<variant>/process<Variant>Manifest/AndroidManifest.xml`
      files plus `app-debug.apk`.
- The iOS-only files were reviewed by reading only (see below).

### X1b: what still needs Xcode

- [ ] Run `:core:iosSimulatorArm64Test` with
      `SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources` from
      `android/`.
- [ ] Build the XCFramework.
- [ ] Verify that `simctl` turns `SIMCTL_CHILD_GOLDEN_DIR` into
      `GOLDEN_DIR` in the test process.
- [ ] Verify that a bare Kotlin/Native test executable's main bundle is
      the folder it sits in (`build/bin/iosSimulatorArm64/debugTest`).
- [ ] Put `schema.json`, `golden/metrics.json` and
      `golden/templateManifest.json` where a real app's
      `NSBundle.mainBundle.resourcePath` finds them, or change
      `Platform.ios.kt`'s `readResource` to the framework bundle. No
      Xcode copy phase exists yet.
- [ ] Compile `Platform.ios.kt` and `TestPlatform.ios.kt` for the first
      time: the `String as NSString` bridge, `CC_SHA256` with empty
      input, `UByteArray.asByteArray()`,
      `NSString.stringWithContentsOfFile`, and `runBlocking` on
      Kotlin/Native.
- [ ] Confirm the default hierarchy creates `iosMain`/`iosTest`, so both
      iOS-only files are compiled.
- [ ] Check `copyIosTestBundleResources`: it writes into the link task's
      output directory and only `mustRunAfter`s the link; a relink or
      clean must not leave the test executable without resources.
- [ ] Confirm the `syncIosTestResources` layout (`golden/`,
      `turn-scenarios/`, `fixtures/answers/`) matches the paths the
      tests ask for.

Not run in X1a: any iOS task, `xcodebuild`, `xcrun`, `simctl`, a
simulator, the XCFramework build, or a real phone. The emulator runs
used the arm64 API 35 image.

## Mirror Run 3 (2026-11-21): Step 2 items 2, 3, 4, 5 and 8

The plan's *Run 3* section has the exact commands and output. In short:
the session store format (with a WebCrypto test vector), the Lingala
speech normalizer, the input matrix, the two form versions and the
export file names are in the JS reference, in goldens (`store`,
`speech`, `exportnames`, the `versions` cases of `fillplans`) and in
`android/core` `commonMain`, with a `commonTest` for each. The
withheld-index quirk is fixed (see *Known quirks*).

- All 25 `node tests/*.js` pass, `node tools/smoke.mjs` passes, and
  `DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs`
  says `goldens fresh`, with the new goldens staged rather than
  committed.
- Revision 2 fixed `src/store.js` re-saving a session opened at another
  PBKDF2 count under the 600,000 label (it then would not open); the
  count now travels with the key, as in `SessionStore.kt`, and
  `tests/store-format.js` covers unlock → save → unlock at 1,000.
  `src/turn.js` now imports `repairWithheldList` instead of repeating it.
- [x] `./gradlew :core:jvmTest :core:compileCommonMainKotlinMetadata
      --offline` from `android/` → BUILD SUCCESSFUL, 77 tests in 22
      classes (run by the round-2 reviewer outside the sandbox; no Kotlin
      changed after it).
- [x] `./gradlew :pdf:assembleDebugAndroidTest
      :core-device:assembleDebugAndroidTest` → OK;
      `copyDebugTranslationFixtures` ran and put `ln-both.json` and
      `SHA256SUMS` in the test APK's resources.
- [ ] **Not run:** the emulator could not start in any session of this
      run. In the sandbox adb cannot bind tcp:5037 (`could not install
      *smartsocket* listener: Operation not permitted`), the emulator
      dies (`Illegal instruction: 4`), and Gradle cannot take the
      `~/.gradle` wrapper lock; running outside the sandbox was refused
      by the permission mode.
- [ ] Run `TZ=UTC ./gradlew :core-device:connectedDebugAndroidTest` on
      `ssa35`: the new commonTest classes under ICU.
- [ ] Run `./android/tools/run-pdf-spike.sh ssa35`: the new
      `lingalaVersionsAAndB` test fills and self-checks versions A and B
      of both forms. Expect 24 tests and 16 PDFs re-read. The adb server
      could not start in the session's sandbox.
- [ ] The owner decides which questions get `translate: true` (plan, Open
      questions 1). The current list is marked `TRANSLATE_FLAG.status:
      'proposed'`.
- [ ] iOS (X1b): an iOS `Crypto` (CommonCrypto PBKDF2 plus CryptoKit
      AES-GCM) that opens the `store` golden's vector on the simulator.
- [ ] Wire `FormVersions` and `ExportNames` into the export screen
      (item 1, `AppController`), and cache translations by the SHA-256 of
      their source (4.8).

## Mirror Run 4 (2026-11-21): X1b plus Run 3's device runs, partly verified

The plan's *Run 4* section has the exact commands, directories and
output. In short:

- [x] Run 3's device runs, from `android/`.
      `TZ=UTC ./gradlew :core-device:connectedDebugAndroidTest` → 77
      tests, 0 failures. `./android/tools/run-pdf-spike.sh ssa35` (from
      the root) → 24 tests, 0 failures, 16 PDFs cross-checked. Both ran
      on the second stage's code, before the revision restored the
      nullable `decrypt`.
- [x] Kotlin 2.0.21 works with Xcode 27.2, so **no upgrade was made**.
      `:core:iosSimulatorArm64Test` compiles, links and runs 58 tests on
      the simulator. Without `SIMCTL_CHILD_GOLDEN_DIR`, the only failures
      are `GOLDEN_DIR is not set`. With it, 54 pass.
- [x] Port fixes for Kotlin/Native (first stage, restored by the
      revision):
      - `Parse.kt` spells `\p{N}` as `\p{Nd}\p{Nl}\p{No}`. Kotlin/Native
        has no `\p{N}`, and the 4 `FileFailedToInitializeException`
        failures came from it.
      - `TurnGoldenTest` copies the timer entry before `remove`. A
        `Map.Entry` read after removal segfaulted.
- [x] `Crypto.decrypt` returns `ByteArray?` (null means the wrong PIN or
      changed bytes), and `DecryptFailed` is gone. Swift cannot throw a
      Kotlin exception across the Objective-C boundary.
- [x] The XCFramework is `SsaCore`, not `Core`. The exported `CoreColor`
      collides with a private SwiftUICore class.
- [x] The Swift `Crypto` is in `ios/CoreCrypto/` (CommonCrypto PBKDF2,
      CryptoKit AES-GCM, NFC PIN), with no app and no `.xcodeproj`.
      `xcodebuild test` passed 3 of 3 in the second stage, against the
      first stage's `SsaCore.xcframework`.
- [x] Simulator checks:
      - `simctl` passes `SIMCTL_CHILD_GOLDEN_DIR` to the test as
        `GOLDEN_DIR`.
      - The bare test executable reads the resources beside it.
      - `Platform.ios.kt` and `TestPlatform.ios.kt` compile.
      - The `syncIosTestResources` and `copyIosTestBundleResources`
        outputs are byte-identical to their sources and in the paths the
        tests read.
- [x] Revision session, sandboxed:
      - `zsh .gradle/kc/kc.sh jvm` → `OK (77 tests)`, and
        `kc.sh meta` → OK. This is not Gradle.
      - 25 of 25 `node tests/*.js` pass.
      - `node tools/smoke.mjs` passes.
      - `check.mjs` → `goldens fresh`, with no golden changed.
      - The permission audit is clean (4 artifacts), but on the **old**
        debug APK and the old debug, release and staging manifests
        (2026-11-21 15:04 and 15:19).
- [ ] **Refused in the revision session.**
      - Every `./gradlew` command failed in the sandbox with
        `gradle-8.13-bin.zip.lck (Operation not permitted)`.
      - `xcodebuild test` failed in the sandbox with `CoreSimulatorService
        connection became invalid` and `Could not resolve package
        dependencies: error: permissionDenied`.
      - Each retry outside the sandbox was refused with `Permission to use
        Bash has been denied because Claude Code is running in don't ask
        mode.`
- [ ] Still owed, on the restored code, from `android/` unless noted:
      - [ ] `SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources
            ./gradlew :core:iosSimulatorArm64Test`. Expect 58 tests, 0
            failures.
      - [ ] `./gradlew :core:assembleSsaCoreDebugXCFramework`.
      - [ ] Then `xcodebuild test -scheme CoreCrypto -destination
            'platform=iOS Simulator,name=iPhone 18 Pro'` from
            `ios/CoreCrypto/`. Expect 3 of 3.
      - [ ] `TZ=UTC ./gradlew :core:jvmTest
            :core:compileCommonMainKotlinMetadata`.
      - [ ] `./gradlew :app:assembleDebug :app:processReleaseManifest
            :app:processStagingManifest`, then the permission audit on the
            fresh artifacts.
      - [ ] A re-run of `connectedDebugAndroidTest`.
- [ ] A relink or clean must not leave `test.kexe` without the files that
      `copyIosTestBundleResources` copies. That task only `mustRunAfter`s
      the link.
- [x] A real app bundle's resources for `NSBundle.mainBundle` (X6). Done
      2026-11-28: the iOS app stages them into `SsaResources/`, and its tests
      read them on the simulator and an iPhone 15.

## Open

- [ ] **An interrupted capture still says "I did not hear anything" (plan C3).**
      C3 says an interruption "is not 'nothing heard'". Today
      `AVAudioSession`'s interruption pauses the engine and `CaptureAdapter`
      reports a capture with no samples, so `sendAudio` hits its
      `blob.size < 800` branch (`TurnController.kt`) and speaks
      `REASK.nothingHeard` before the transcriber runs. The comments in
      `Audio.swift`, `IosServices.kt`'s `IosAudioCapture` and
      `ScriptedInterviewTest` now say so, and a test pins today's behaviour.
      Fixing it is a JS-first change: add an interrupted-capture path with its
      own message in `src/turn.js`, extend the turn scenarios, regenerate the
      goldens, then port it. Do not change `core` first.
- [ ] **The `.app` audit fails, and the allowlist is the owner's decision.**
      `ios/tools/audit-binary.sh` on `SsaAssistant.app` (2026-11-28) finds no
      networking framework and no networking symbol. It fails on
      dynamic-lookup imports that no entry covers:
      - Compose's `CMPLayoutRegion.o` imports `_NSClassFromString`.
      - Skia imports `_dlsym` in `SkCTFont.o`, `SkFontMgr_mac_ct.o` and
        `SkTypeface_mac_ct.o` (CoreText) and in
        `GrGLMakeNativeInterface_iOS.o` (OpenGL ES).
      - The Kotlin 2.4.21 runtime's `libkotlin.native.internal.4fyzlt.a.o`
        imports `_dlsym`. The existing entry names Run 7's object.
      - The app executable and `SsaAssistant.debug.dylib` import `_dlsym`
        (Xcode's Debug-only stub).
      - The hosted `SsaAssistantTests.xctest` imports `NSURLSession`. That is
        the trap's deliberate request, so the bundle fails by design.

      Until the owner decides, `tests/ios-audit.js` fails 3 checks ("the clean
      set passes the audit", "the clean set reports clean", "the app bundle
      passes the audit"). Questions for the owner:
      - Allowlist the Compose, Skia and Kotlin objects in the XCFramework?
      - How should the linked `SsaKit_…_PackageProduct.framework` be audited?
        Its objects lose their names there.
      - Should D1 audit a Release build, which has neither the debug stub nor
        the hosted test bundle?

      Detail: Progress, "iOS MVP: host checks and the phone run".
- [ ] **A voice answer on the phone.** No test uses the talk button,
      `AVAudioEngine` capture or Whisper through `:models` on a phone. Then
      the full "both forms" interview by voice, tap and typing in airplane
      mode, and App Privacy Report.
- [ ] **VoiceOver by ear on the iPhone (spike 3d).** The UI test's
      `performAccessibilityAudit()` passes, and each control is named once.
      Still to hear:
      - whether typing in the answer field echoes letters or says "bullet",
        now that its keyboard carries the secure-entry trait;
      - Magic Tap and the escape gesture;
      - the read-back;
      - the switch rows.
- [ ] **The answer field's keyboard is secure entry, so the Dictate key is
      drawn disabled, not removed.** UIKit has no public trait that hides
      dictation or the prediction bar on its own, and Compose 1.12.2 does not
      expose `spellCheckingType` or `inlinePredictionType`. What works is
      `autocorrectionType(No)`, `isSecureTextEntry(true)` and
      `textContentType(UITextContentTypeOneTimeCode)` (`AnswerKeyboard.ios.kt`).
      Secure entry also keeps the keyboard to one layout, which needs another
      look before French or Lingala are typed on iOS.
- [x] **Setup stays on screen for about 36 s after Start.** Fixed JS-first
      (2026-11-28): `start()` now emits the interview screen, with the first
      question on it, before the intro is spoken. The snapshot's new
      `starting` is true until the first question has been spoken. Meanwhile
      the controller ignores input and `uiState.controls` shows no talk, text
      or option controls. Ported to `TurnController`, `AppController` and
      `UiState`; `appstate.json` regenerated. On the simulator the question
      replaced Setup about 1.5 s after Start. Still to hear with VoiceOver:
      whether moving to the interview screen during the intro talks over it.
- [ ] **Re-run what this session changed but did not re-run:**
      - the package tests on the phone (`ios/tools/stage-device-fixtures.sh`,
        then the package's device `xcodebuild test`) against the `SsaKit` and
        ORT changes;
      - ~~`:core-device:connectedDebugAndroidTest` on `ssa35` after the Kotlin
        upgrade~~: done 2026-11-28, 123 tests pass.
- [ ] **AGENTS.md's "Common checks" need the app's commands.** Add
      `:ui:assembleSsaCoreDebugXCFramework` in place of `:core`'s old task,
      and the app's `xcodebuild test … -derivedDataPath build` from `ios/App/`,
      which is where `tests/ios-audit.js` looks for the `.app`. The owner
      edits AGENTS.md.
- [ ] **`:core`'s `Crypto` is synchronous, so Setup blocks while PBKDF2
      runs.** `IosBridge.openSession` moves `SessionGate` to
      `Dispatchers.Default` for that reason and posts progress back to the
      main thread, which is the one documented exception to "every `core`
      call on the main thread". If the UI must stay responsive during the
      half second, the Swift `Crypto` adapter needs to do the derivation off
      the caller's thread with its own completion, which changes the
      callback-only `Crypto` shape Run 4 fixed.
- [ ] **The `:ui` label catalogue.** The screens pass English source strings
      through `I18n.translate` because the catalogue has messages but no
      button labels. A wording pass should add real keys (Start, Talk, Export,
      Save or share, Change an answer, Erase everything) and their French and
      Lingala strings, with `src/i18n/messages.js` changed first and the
      goldens regenerated, as the JS-first rule requires.
- [ ] **Run the new CI once and fix what it finds.** Not yet run anywhere:
      the `device-tests` job, the canary job against real artifacts, and the
      bundletool download. Verified locally 2026-10-08, so only the emulator
      run itself is untried: the `google_apis_ps16k` image name is in
      `reactivecircus/android-emulator-runner`'s documented targets, the
      bundletool checksum matches the 1.17.2 release, the whole
      `build-and-test` job (build, canary, both audits, golden freshness)
      passes on this machine, and the workflow now pins `ram-size: 4096M`
      for the goldens' ~17 MB of JSON (the compacted sizes; the androidTest
      manifest already asks for largeHeap).
- [ ] **Device-group delivery for `llm_pack` needs AI packs.** Confirmed
      still true, and now researched (Play for On-device AI, 2026): the
      `com.android.ai-pack` plugin with `dynamicDelivery { deliveryType }`,
      listed in `assetPacks` like any pack, with device targeting applied
      per pack by Play (ram-min 6 GB fits). Needs AGP ≥ 8.8 (we have
      8.13.2). Fast-follow delivery needs the Play AI Delivery Library
      (`com.google.android.play:ai-delivery`), which — like the PAD
      libraries — talks to the Play Store app and should not add an INTERNET
      permission to the app; the existing merged-manifest audit verifies that
      empirically when it lands in M6/M7. Until then `llm_pack` is not in
      `assetPacks`, and the bundle's device-group split stays off (bundletool
      1.17.2 rejects the `#group_` folder key).
- [ ] **Android wording for the phrases.** `Phrases` now reads the exported
      phrase table instead of a hand-made copy. The words are still the web
      app's ("hold the space bar", "check your downloads folder"). The
      Compose screens need their own, which means new clips and `tts`
      entries. Lands with the UI (M5).
- [ ] **M0 hardware:** a 6–8 GB arm64 reference phone and a low-end phone.
- [x] **M1a, the PDF spike: GO with PdfBox-Android 2.0.27.0.** Both forms
      fill from the golden-pinned plan on the arm64 API 35 emulator; 23
      instrumented tests pass and `crosscheck.mjs` re-reads all 12 PDFs with
      pdf-lib with 0 failures. Output is 1.03–1.10× the template (2× budget)
      and the slowest form is 538 ms end to end (3 s budget); addendum
      pages, self-checks, signatures and the export fallback are all
      exercised. The R8 staging build runs the PDF path for both forms under
      the release ruleset, and `:app:assembleRelease` is clean. Android
      `PdfRenderer` draws none of the widget appearances on API 35, so the
      app uses the spoken preview and an external viewer, not a native
      visual preview. Evidence, commands and the decision are in
      `android/pdf/M1A.md`. Deliberate departures from the Android plan,
      already in `plans/stage-2-implementation.md`: centring uses pdf-lib's
      kerned width, the appearance stream keeps pdf-lib's operator order,
      plan parity is checked in `crosscheck.mjs` rather than by shipping
      `fillplans.json` in the test APK, and a constructed long case stands
      in for the largest random `fillplans.json` set. Still owed: real-phone
      timing, manual open/edit in Acrobat/Chrome/Drive/Preview, and the
      API 29/33 viewer runs.
- [ ] **M1b:** (the whisper.cpp half is replaced by the mirror plan's D6: speech
      recognition runs on ONNX Runtime, spike 3b; the llama.cpp half stands)
      whisper.cpp and llama.cpp as pinned submodules, linked
      statically into the JNI libraries; the version script and export audit
      already apply to them. Load the models mmapped from
      `(fd, offset, length)`, transcribe the 9 WAVs, and make a latency and
      RAM table.
- [ ] **M1c:** `tools/llm-eval/` and eval v0 against parser v2.
- [ ] **M4–M8** as the plan describes. TurnController should be a sealed
      type, a base mode × one overlay, rather than a copy of turn.js's
      nullable flags — the current port keeps the nullable flags for golden
      parity.

## Done in the fix pass (2026-10-08)

Each was checked by a test or a re-run, and the new tests were checked by
putting the bug back and watching them fail.

**JS reference**
- [x] **Commit `android/`, the goldens and `tools/schema.json`.**
      `node tools/golden/check.mjs` now fails on goldens that were never
      committed (it used to pass while checking nothing). So it fails until
      the first commit, and passes from then on.
- [x] **Parser v2 numbers.** `wordsToNumber()` follows the spoken grammar
      instead of summing words: "nineteen ninety eight", "three fifty", "one
      two three" and a bare "hundred" defer. A period said with an amount is
      checked against the schema's new `per` on money and number questions:
      "$20 an hour" defers for a monthly amount and is kept for a job's pay.
      `kind: 'year'` reads "nineteen ninety eight" as 1998 where the question
      asks for a year. `engine.current()` carries `per` and `kind`. Without
      that, the live app would have deferred every job pay said with its
      period; a test now goes through `current()`.
- [x] **Yes/no clauses are anchored at the end**, so "yes I do not" and "yes
      I do, no wait" defer, read-backs included. Curly apostrophes read as
      straight ones.
- [x] **A word that is not a digit word no longer reads as digits.** Found
      on the way: `DIGIT_WORDS[token]` found "constructor" on the prototype,
      so "1234 constructor" passed as an account number.
- [x] **Typed non-numbers are refused** rather than stored as 0.
- [x] **Echo stripping applies to typed input**, as its comment said. Kept
      deliberately for sensitive digits: "My Social Security number is …"
      parses; "my social is …" still defers.
- [x] **`askIf` scope is explicit.** A loop field's rule reads its item, a
      top-level rule reads the answers, and `scope: 'answers'` reaches across.
      There is no fallback between the two. tests/schema-data.js lints every
      rule for known operators and for keys its scope can read, and proves
      the lint fires.
- [x] **turn.js:** "no" to a read-back reopens the question without its
      prompt again (`ANSWER_AGAIN`), and `repeat` still replays the prompt. A
      command wins over an open read-back, and `repeat` there replays the
      read-back. The clock reaches the parser and the engine. A second
      concurrent `start()` joins the first, so every front end gets the guard.
      Also found and fixed:
      - Resumed sessions never asked again for the SSN and bank numbers:
        `withheldFrom = []` threw the saved list away.
      - The idle lock left the cleared number in the screen's last snapshot.
- [x] **Scenarios:** the runner has a fixed clock, fake timers (`advance`),
      `resume` built through store.js's real redaction, `start-twice`, and the
      `unspoken`, `spokenOnce` and `withheld` assertions. New scenarios cover
      the SSN digit gate and read-back, resume with withheld numbers, the idle
      lock, commands during a correction, and the double start.
- [x] **Goldens:**
      - Generated in UTC.
      - Walks record every action with its arguments, give each walk its own
        generator, and add correction, mid-correction save and remove actions.
        Each step records the full `current()` view and `missingRequired()`.
      - The parse corpus covers loop fields and typed cases, plus probes where
        the regex dialects differ.
      - Choice cases always record candidates.
      - Fillplans record their answers, and random answer sets now get choice
        values (they never did).
      - `fits` records the value it actually fitted.
      - `check.mjs` also fails on goldens that were never committed.
- [x] **Smaller.** The phrases are exported in `tools/schema.json`, and
      form-fill checks widget DAs as well as field DAs.

**The seven remaining goldens (2026-10-08, completes M3)**
- [x] **The goldens are large — decided: compact.** walks and fillplans are
      written without indentation (33 MB → ~17 MB, mostly walks 18→7 MB and
      fillplans 10→5 MB). The tests compare parsed JSON trees, never text,
      and git keeps every version anyway; the small goldens stay
      pretty-printed for human diffs.
- [x] **metrics → `HelveticaMetrics`.** The generator also records probes
      (text × size → width over the WinAnsi text, height), so the Kotlin
      widths are pinned to pdf-lib directly. The WinAnsi code-point→glyph
      table was extracted from the vendored pdf-lib bundle. `metrics.json`
      and `templateManifest.json` are also written to `core/src/commonMain/
      resources/golden/` — the app reads them at runtime (box sizes and
      widths never come from PDFBox), and `check.mjs` covers both copies.
- [x] **templateManifest → `TemplateManifest` + `parseDa`**, with the
      contract test: no comb, no MaxLen, no `/Opt` on either form.
- [x] **fits → `TextFitter`** (`wrapLines`, `fitTextBox`), every box × ~40
      values compared exactly, cut path included.
- [x] **fillplans → `FillPlanner` + the two FormSpecs** (SsaStarterKit,
      DsIntake) and the summary (`buildReport`/`present`/`shortLabel`,
      en-US number grouping) they map through; ~400 plans re-planned from
      their recorded answers, sections and tables compared whole.
- [x] **addendum → `AddendumLayout`**, replaying the recorded content; every
      draw op compared with exact doubles (JS order of operations kept).
- [x] **import → `Importer`**, v1/v2/v3 inputs recorded in the golden and
      reparsed, broken files refused with the same spoken-sentence messages.
- [x] **turn → `TurnController`**, a port of turn.js over injected ports
      (`createEngine`, `say`, `parseLocal`, `normalize`, `speakable`,
      `formatTimeRemaining`, `correct`, `store`, `speech`, `audio`, `stt`,
      `timers`, `clock`, `announce`, `onState`, `onExport`, `onReadBack`).
      The shared YAML scenarios are copied into core's test resources pinned
      by SHA-256 (like forms/ and audio/), plus the answer fixtures for
      `resume`; a Kotlin harness with the same fixed clock and fake timers
      runs all 9 scenarios and compares every spoken and announced line and
      the final answers with the golden. Also ported on the way:
      `localCommand`, `speakableValue`/`spellDigits`/`formatDate`/
      `formatMonthYear`/`formatTimeRemaining`, and store.js's
      `sensitiveAnswers`/`redact`.
- [x] **`JsRegex` gained `\S`/`\D`/`\W` inside classes** — the complement
      union (`[\s\S]` = any character) is exact under every dialect's
      boundary, and `parseDa` needs it.
- [x] **Numbers as JS prints them everywhere a value becomes text**: "8",
      never "8.0" — `text()`, `present()` and the idle-lock message.

**Kotlin `core`**
- [x] **One regex translator** (`JsRegex.kt`, 25 cases taken from Node). It
      writes JS's `\s`, `\w`, `\d`, `\b`, `.`, `$` and `/i` as explicit
      classes, and `jsTrim()` matches JS `trim()`. Parse.kt is a function-by-
      function port of parse.js. Choice, Correct and Validate use the
      translator too. That fixed several mismatches:
      - Correct removed every add/delete verb where JS's non-global regex
        removes only the first.
      - "your" was replaced inside other words.
      - `String.format` would have written Arabic-Indic digits into dates on a
        phone set to Arabic.
- [x] **Numbers:**
      - `jsNumberToString()` uses JS's notation thresholds and the shortest
        round-trip digits, from the exact value rather than `Double.toString`.
      - Validate turns values into text the JS way: an imported zip of 4101
        no longer becomes "41010".
      - JSON writes NaN as null.
- [x] **Engine:**
      - `getState(returnTo)` and `rewind()` are ported.
      - Entry prompts carry their section.
      - `sectionNumber` is 0 like JS when the section isn't active.
      - Paths hold numbers.
      - `present` treats a stored null as absent.
      - `jsEquals` uses IEEE equality.
      - `findQuestion` returns section and loopId.
      - JsonParser throws only `IllegalArgumentException`.
- [x] **Tests.** WalksGoldenTest replays the recorded actions, with no
      generator. ParseGoldenTest builds its questions exactly as the
      generator does, reads `now` from the golden, and covers typed and
      loop-field cases. ChoiceGoldenTest fails on a missing question and
      compares whole resolutions.
- [x] **`:core-device`** compiles core's tests and goldens into an
      instrumented APK, so they run under ICU
      (`:core-device:connectedDebugAndroidTest`). The APK builds; nothing has
      run it yet (see Open).

**CI and privacy**
- [x] **Permission audit.** It matches aapt2's quoted output, including
      `uses-permission-sdk-23`, and reads AAB modules through a pinned,
      checksum-verified bundletool. It fails closed when a tool is missing or
      errors.
- [x] **The canary is a real app (`:canary`).** Its APK, its AAB and its
      manifest each make the audit fail.
- [x] **`verify<Variant>NoNetworkPermissions`** fails the build on a merged
      manifest. Found with it: the manifest's removals covered
      `<uses-permission>` only, so a library's `<uses-permission-sdk-23>`
      INTERNET got through. The sdk-23 forms are now removed too.
- [x] **Native audit (`tools/audit-native.sh`, replaces audit-alignment.sh).**
      It checks ELF 16 KB alignment, `zipalign -P 16` and JNI-only exports,
      and fails when it finds nothing to check. The JNI library now has the
      version script its comments promised and links the C++ runtime
      statically: no more 9 MB `libc++_shared.so` per ABI.
- [x] **Workflow:**
      - It triggers on `src/**`, `tests/fixtures/**` and `vendor/**`.
      - It uses Node 20 with `TZ=UTC`, and runs the freshness check first.
      - The audits run on every artifact, with the canary step after them.
      - A new emulator job runs the goldens under ICU.
- [x] **Smaller:**
      - `setRecentsScreenshotEnabled` now applies from API 33.
      - R8 also strips `Log.wtf`, `Log.println` and `printStackTrace`.
      - The manifest comment describes what the app actually asks for.

**Repository**
- [x] **`android/.gitignore`** covers `local.properties`, `.gradle/`,
      `.kotlin/`, `build/` and `.cxx/`. `schema.json` is generated under
      `build/`, so `tools/schema.json` is the only copy.
- [x] **Pinned assets.** `forms/` and `audio/` are copied into `:pdf` and
      `:speech` assets by `CopyPinnedAssets` (buildSrc), checked against
      `forms.SHA256SUMS` and `audio.SHA256SUMS`. The build fails on a wrong
      hash, a missing file or an unpinned one. The turn scenarios and answer
      fixtures are pinned into `:core`'s test resources the same way.

---

# Open

## 1. Verification that still needs a human

The first end-to-end pass with a real microphone and a real key has now
happened, and it passed. What it turned up is fixed below; what it did not
cover is still open.

- [x] **Full voice pass with a real key, screen off.** Push-to-talk, the SSN
      digit read-back, a mid-interview "go back" and the PDF download all work
      by ear alone. Two defects came out of it, both fixed — see *Fixed after
      the first live voice pass* below.
- [ ] **Hands-free silence detection tuning.** The threshold in
      [src/audio.js](src/audio.js) (`SPEECH = 0.045`, 1200ms) is still a guess;
      the live pass was push-to-talk. Expect to tune it — too low and
      background noise holds the recorder open, too high and it cuts off quiet
      speakers. Test in a noisy room. Note that `AUDIBLE`, the separate and
      lower floor that decides whether anything was said at all, now runs on
      the push-to-talk path too, so tuning it affects both.
- [ ] **VoiceOver pass** (<kbd>Cmd-F5</kbd>). Verify every state change is
      announced exactly once, nothing is announced twice, and no announcement
      clobbers another mid-sentence. The new transcript read-back adds a turn
      to every voice answer, so this is worth more now than it was.
- [ ] **Safari and Firefox recording.** Chrome's webm/opus is verified: it
      decodes and transcribes (`tools/browser-check.html`, run in headless
      Chromium). Safari records `audio/mp4` — open the browser check in Safari
      and confirm `decodeAudioData` handles it, and that Safari's WebAssembly
      threads work under the servers' cross-origin isolation headers.
- [ ] **Transcription accuracy on digits, with real voices.**
      `tools/stt-eval.mjs` scores 9/9 on synthetic `say` recordings, which are
      far cleaner than a person. Record real speakers — naturally, digit by
      digit, in pause-separated groups, with an accent, in a noisy room — using
      the non-issuable SSNs 987-65-4320 through 4329, add them to
      `tests/fixtures/speech/`, and re-run. If base.en falls short, try
      `whisper-small.en` (`tools/fetch-model.mjs`), which is ~250 MB. There
      is no transcription hint any more; accuracy fixes go in the model choice
      or in `parse.js`.
- [ ] **Timing on a slow machine.** About 0.4 s per answer on an Apple
      Silicon Mac, on CPU. Measure on an older Windows laptop; if it is over a
      couple of seconds, the "Transcribing…" status needs an earcon or a
      spoken "one moment".
- [ ] **Check that a local system voice exists** on a stock Windows and a
      stock Linux install. With none, read-backs are silent and only the
      screen reader's live region carries them.
- [ ] **A voice pass through the Developmental Services interview.** Choose
      "developmental services" and "both" out loud; answer the A–E ratings by
      word and by letter; confirm the scale being spoken once per section is
      enough to answer the later rows without hearing it again. Also check that
      someone answering for the applicant is not confused by "you" after the
      one-time explanation.
- [x] **Regenerate the audio.** Done: `audio/` is committed (552 clips and
      the manifest), the `tts` golden finds a clip for every fixed string and
      prompt, and the Android build pins all of them
      (`android/speech/audio.SHA256SUMS`).
- [ ] **Ask Maine OADS whether a typed-in copy of the intake application,
      with an addendum page for long answers, is acceptable** as submitted.
- [ ] **Re-tune the filler list against a real room.** `FILLER_TRANSCRIPTS` in
      [src/main.js](src/main.js) is the set of phrases a transcriber invents
      when handed silence, and it was written from what these models are known
      to emit rather than from logs of this app. If a genuine quiet answer ever
      gets refused as filler, that list and `QUIET_PEAK` are where to look.

## 2. Security — before this goes near real claimants

With transcription local and the numbers kept out of storage, the downloaded files are now the largest exposure left.

- [ ] **Consider redacting sensitive fields from the PDF by default**, with an
      explicit opt-in to include them. Someone will email this file to
      themselves. The same for "Save my answers as a file", which writes the
      SSN in plain JSON.
- [ ] **Reword the spoken warning before the SSN question.** It still says
      "It is saved only on this device"; it is not saved at all now. Needs
      its clip regenerated (`tools/build-audio.mjs`).
- [ ] **Try the dedicated browser window on Windows and Linux.** Verified on
      macOS only, with a stand-in browser recording its arguments.

## 3. Testing

- [ ] **Add browser-level tests.** The three end-to-end runs used during the
      build were scratch scripts against a DOM shim and weren't kept. Playwright
      would make them permanent, at the cost of adding a dev dependency to a
      site that currently has none.
- [ ] **Test the error recovery paths.** Mic revoked mid-interview, the speech
      worker dying mid-interview, a missing model file at startup. Each has a
      recovery path (`handleSttError()`, `speechModelFailed()`), and
      `tests/local-stt.js` covers the worker side with stubs — none has been
      exercised against a real failure in a browser.
- [ ] **Keep the browser checks.** `tools/browser-check.html` covers the
      worker, the CSP and cross-origin isolation, but it is run by hand. The
      headless-Chromium driver used to verify this fork (fake microphone fed
      from a WAV, driving a real voice answer through `main.js`) was a scratch
      script; making it permanent would need Playwright as a dev dependency.
- [ ] **Test with a very long answer set** — 20 providers, 15 jobs — to confirm
      PDF pagination holds up beyond the 12-provider case that was checked.

---

## Known quirks

- [x] **Deleting a marriage shifts which spouse's number is owed.** Fixed
      in mirror Run 3: `repairWithheldList()` (`src/store.js`, and
      `store/SessionStore.kt` in Kotlin) drops the deleted item's entries
      and moves later ones down, both in the controller's live list
      (`src/turn.js`, `TurnController.kt`) and in the store's carried
      list. Pinned by `tools/turn-scenarios/resume-delete-marriage.yaml`
      and the `store` golden's repair cases. The original report: the
      re-ask list (`withheld` in main.js, `carried` in store.js) records a
      spouse's SSN by its position in the marriages list. Delete a marriage
      after resuming and the positions after it renumber, so the re-ask can
      skip a spouse whose number is owed or ask about one who never had one.
      `removeItem()` repairs the engine's cursors; these two lists need the
      same repair.

---

# Closed

## Review of the local-only fork

Found by driving `main.js` against a stub DOM with real storage and
WebCrypto, not by the test suite, which passed throughout. Each is now
covered by a test or by `tools/smoke.mjs`.

- [x] **A command during a correction filed the next answer under another
      question.** `clearCorrectionState()` began restoring the pre-correction
      cursor, and `where`, `read back` and `save` all called it without asking
      anything again: the corrected question stayed on screen while the walk
      pointed elsewhere. Resuming a session made it worse — at the SSN re-ask,
      pressing W then typing the number recorded it as a medical condition,
      and saved it. Commands that only report something now leave the
      correction open (`KEEPS_CORRECTION`), and a save made mid-correction
      stores the place the walk returns to (`engine.getState({ returnTo })`).
- [x] **The idle lock forgot what it promised to ask again.** In a session
      that was not resumed, the lock cleared the numbers and saved a
      `withheld` list without them, so after the tab closed they were never
      asked for. `store.markWithheld()` keeps them on every later save. A
      number cleared mid-read-back of its own re-ask goes back on the list,
      and the re-ask says the page was idle rather than "not saved when you
      stopped last time".
- [x] **A second press of Start or Resume ran a second start.** The setup
      panel stays up through key derivation and the model load. Resume twice
      lost an older unencrypted session outright; Start twice forgot the PIN,
      so nothing was saved. `startOnce()` ignores the second press.
- [x] **Deleting an entry during a correction lost the next answer.** The
      correction's saved cursor was not repaired by `removeItem()` and pointed
      past the end of the list. A mid-interview deletion now drops an open
      correction first.
- [x] **Typed free text was rewritten.** `parseText()` capitalized and
      stripped full stops from typed answers too ("de la Cruz", "Jr.").
      `parseLocal(…, { typed: true })` leaves it as written.
- [x] **A long session was silently not saved.** Base64 by spreading the
      ciphertext into one call overflows the stack past about 100 KB, and
      `saveState()` swallowed the error while "save and quit" said it worked.
- [x] **The Node server could be stopped from outside.** A malformed escape
      (`GET /%`, sendable by any web page) was an unhandled rejection, and a
      browser that would not start (`SSA_BROWSER` naming a `.app` folder)
      was an unhandled spawn error. Both now fall back as `serve.py` does.
- [x] **The Windows launcher closed before its STOPPED message could be
      read.** It now pauses when the server exits with an error.
- [x] **Smaller:** the withheld re-ask for a spouse names the marriage; a
      restart clears the re-ask list; a file loaded but not resumed is not
      kept in memory, out of the idle lock's reach.

## Local-only fork

- [x] **No audio or answer leaves the device.** OpenAI transcription,
      extraction and TTS are gone (`llm.js` became `validate.js`, keeping only
      `normalize()`), and so is the browser's cloud `SpeechRecognition`
      (`stt.js`). Whisper base.en runs in a Web Worker on the WebAssembly
      backend (`localstt.js`, `whisper-worker.js`); model and runtime are
      committed and pinned by hash.
- [x] **The browser enforces it.** CSP with `connect-src 'self'` in
      `index.html` and as a header from both servers (the header is what
      covers the worker). Checked statically by `tests/no-network.js` and in
      a real browser by `tools/browser-check.html`.
- [x] **Free text without a model.** `parseText()` in `parse.js` strips
      hesitation and the transcriber's full stop; the read-back catches the
      rest.
- [x] **Read-backs stay on the device too.** `speech.js` uses only voices the
      browser reports as `localService`, never Chrome's network "Google"
      voices, and deletes upstream's Cache Storage of synthesized read-backs.
- [x] **WASM rather than WebGPU.** The committed q8 weights are the only
      variant small enough to commit without Git LFS, and onnxruntime's WebGPU
      backend runs their int8 matmuls on the CPU anyway. Revisit only with a
      second, ~200 MB fp32/q4 copy of the model.
- [x] **Move the API key server-side.** Moot: there is no key.
- [x] **SSN and bank numbers are never written to `localStorage`.** Removed
      from every save and recorded as `withheld`; a resumed session asks for
      each again, once, as a correction before the review. Older saved
      sessions are scrubbed on first load. An imported file's numbers are held
      in memory for the resume it sets up. Fixed on the way: a correction left
      the cursor on the corrected question, so a session saved afterwards
      resumed mid-form (`engine.restoreCursor()`).
- [x] **Typed answers opt out of cloud spell-check** and of the Grammarly and
      LanguageTool extensions.
- [x] **Port 27183, not 8000**, so no other local tool shares the origin the
      answers are saved under.
- [x] **Saved answers are encrypted with a PIN**, or not saved at all
      (PBKDF2-SHA256 600k → AES-256-GCM, key non-extractable, in memory
      only). Saved sessions expire after 7 days.
- [x] **Numbers masked on screen** (last four digits) unless the user opts
      in at setup; speech and the live region keep every digit.
- [x] **Idle lock**: sensitive numbers leave memory after 15 minutes without
      activity and are asked again before a form is filled. After a download
      the user is told how to erase everything.
- [x] **Dedicated browser profile**: the launchers open Chrome/Edge/
      Chromium/Brave with its own profile, extensions, sync, background
      networking, crash dumps, translation and autofill lookups off.
- [x] **Launchers verify the model, runtime and pdf-lib hashes** before
      serving, and refuse to start on a mismatch.
- [x] **No hosted copy.** The GitHub Pages deploy is replaced by a test-only
      CI workflow, and the launchers no longer suggest the hosted upstream
      site when Python is missing.

## Known quirks

- [x] **The Starter Kit's first conditions prompt is asked as a yes/no.**
      A loop marked `entryIsFirstField` now asks its entry prompt as its
      first field, so a spoken "diabetes" opens the first condition and
      fills its name; "another condition?" is still a yes/no, and skipping
      the entry still means none. The progress count charges the repeat
      prompts it used to treat as free.

## Two forms: the Starter Kit and Maine's DS Intake Application

- [x] **The first question chooses the form.** Starter Kit, Developmental
      Services Intake Application, or both. Every section and question in
      [src/schema.js](src/schema.js) is tagged with its forms; shared
      questions are asked once, and the DS form derives marital status,
      diagnoses, and work history from the Starter Kit's questions when both
      are chosen. A loop can now be skipped whole by its `askIf`. Sections are
      counted among the ones the chosen forms use. Changing the choice later
      re-walks to the new questions in a catch-up mode that skips everything
      already answered. Covered by [tests/form-routing.js](tests/form-routing.js).
- [x] **The download is the official form, filled in.** Both PDFs are
      fillable AcroForms (the README used to say the Starter Kit was not; it
      is). [src/fill.js](src/fill.js) fills them, shrinks long answers to fit,
      and moves anything still too long, or past a table's printed rows, to
      addendum pages. Covered by [tests/form-fill.js](tests/form-fill.js),
      which fills every field of both real templates and reads them back.
- [x] **Multiple-choice answers.** A `choice` type with local matching
      ([src/choice.js](src/choice.js)), so the A–E scale and the form choice
      work by voice with no API key. Negations defer rather than match.
- [x] **Sessions saved before this change still resume.** They become
      Starter Kit sessions and land on their first unanswered question.
- [x] **Going back over "add another? yes" erased the earlier items.** At a
      loop's repeat prompt the cursor still pointed at the last finished
      item, so `back()` truncated the list to before it: going back over "yes,
      another provider" deleted provider 1 as well as the empty provider 2.
      The cursor now points past the recorded items at every entry prompt.
      Covered by test 12b in [tests/engine-walk.js](tests/engine-walk.js).
- [x] **CI only failed on the last test.** The workflow's test loop now stops
      at the first failure.

## Fixed after the first live voice pass

Two defects, both found by using the thing rather than by reading it. Neither
was visible from the code — one needed a real microphone, the other needed
someone to change their mind about how they wanted to answer.

- [x] **A silent capture was being recorded as an answer.** Press and release
      the space bar without speaking and the question advanced. The cause was
      not the recorder: it was that push-to-talk never ran the level meter
      (`heardSpeech` was hardcoded true whenever `autoStop` was off), so a
      second of room tone passed the blob-size guard and was sent to be
      transcribed — and a transcriber handed silence does not return an empty
      string, it returns a short plausible phrase like "you" or "Thank you."
      That phrase was extracted, committed, and the form moved on past a
      question the user never answered, with no way back except the review
      screen. Four guards now stand between a capture and the extractor: blob
      size, a 350ms minimum duration, a measured microphone level that now runs
      on both paths, and a filler-phrase check that only fires when the mic
      also stayed at the noise floor. All four end in a re-ask.
      [tests/empty-transcript.js](tests/empty-transcript.js) covers the last
      one, including the cases where the same words *were* actually spoken.
- [x] **Typing an answer permanently closed the voice lane.** `switchToText()`
      set `mode = 'text'` and hid the talk button, and nothing ever undid it —
      so one typed answer meant typing the rest of the interview. The lane a
      user is in is no longer the same thing as the mode: `mode` now only
      decides whether the recorder opens on its own and where focus lands,
      while both controls stay on screen for the whole interview. `voiceDisabled`
      is the only thing that closes voice, and it is set only for a microphone
      that genuinely cannot work. Push-to-talk is no longer gated on
      `mode === 'voice'`, the microphone is requested lazily on first press so
      a typing-mode session can pick up voice partway through, <kbd>T</kbd>
      moves to the text box and <kbd>Esc</kbd> hands the space bar back.

## Transcript read-back on every voice answer

- [x] **Confirm what was heard before using it.** Each voice answer is now read
      back verbatim and waits for a spoken (or typed) yes/no. `no` discards it
      and reopens the same question *without* re-reading the prompt — the user
      just heard it, and repeating it before every retry is what makes a
      misheard answer feel expensive. Two turns are exempt because they already
      confirm themselves: commands, and the `confirm` fields (SSN, routing,
      account), which get the stronger read-back of the parsed value spoken
      digit by digit. Reading the raw transcript first would have asked the
      same question twice and buried the version that actually catches a wrong
      digit. Yes/no is matched before the command table here, since "correct"
      is both a way to say yes and the name of the change-an-answer command.

## 4. Gaps in the question script

All five gaps below are now encoded in [src/schema.js](src/schema.js), with
wording taken from the official worksheet's own column headers (extracted from
[the starter kit PDF](adult-disability-starter-kit-EN-64-110.pdf)). Tests 13
and 14 in [tests/engine-walk.js](tests/engine-walk.js) assert each one so they
cannot silently regress back out.

- [x] **Provider addresses.** Added as `address` on the provider loop.
- [x] **Medications "why you take it."** Added as `reason`, matching the
      worksheet's "Why You Take It" column.
- [x] **Provider visit dates.** Added as `first_seen` / `last_seen`, phrased to
      cover the worksheet's "or Admission Date" / "or Discharge Date" wording.
      "Still seeing them" is accepted and stores `present`.
- [x] **Job "type of business."** Added as `business_type`, with the
      worksheet's own example ("restaurant") as the spoken hint.
- [x] **Onset date.** Added as a required `onset_date` question at the end of
      the conditions section. The employment loop's prompts now anchor on it
      ("the 5 years before your condition began to limit your work") instead of
      a bare "last 5 years", which is what the worksheet actually asks.

Two things fell out of this work:

- The provider loop now has 5 columns, so the PDF renders it as stacked
  records rather than a table — that is the existing `table()` threshold at
  [src/pdf.js:123](src/pdf.js#L123) doing its job, not a regression.
- `present()` in [src/summary.js](src/summary.js) never formatted dates, so the
  printed worksheet showed `2023-05` where the spoken read-back correctly said
  "May 2023". Fixed for `date` and `monthyear`. This also cleans up the job
  start/end columns and date of birth, which had the same problem all along.

## 5. Usability improvements

- [x] **Correcting a specific answer by voice.** Done. [src/correct.js](src/correct.js)
      maps a spoken field name to a question id — labels, per-field aliases,
      loop group words ("my doctor's phone"), and ordinals ("the second
      provider's address"). `engine.setAnswer()` writes the value in place so
      a correction does not resume the forward walk, and `jumpTo()` is now
      scoped by loop id, since ids like `name` and `phone` repeat across loops.
      Matching is local and deterministic — no model call decides which answer
      gets overwritten, and it works in typing mode with no API key. When a
      phrase is genuinely ambiguous ("change my phone number", which could be a
      provider, a reference, or the landlord) it asks rather than guessing, and
      an item that does not exist ("the second provider" when there is one) is
      reported as a miss rather than silently correcting item 1. Reachable by
      voice, the `correct` command, the C key, and the review screen button.
      Covered by [tests/correct-match.js](tests/correct-match.js).
- [x] **Loop entries can be deleted.** Done. `engine.removeItem()` splices the
      item and repairs every cursor that indexes into that loop — the live one
      *and* every snapshot in the undo history — since removing an element
      renumbers the items after it and a stale `loopIndex` would otherwise let
      `back()` corrupt a different person's answers. A cursor sitting inside
      the deleted item is parked on the loop entry rather than on a
      neighbour's half-filled fields. `engine.listItems()` names items for the
      spoken prompts. `resolveDeletion()` in [src/correct.js](src/correct.js)
      matches "remove that last provider", "delete the second job", and
      "delete City Clinic" by name. Because it is destructive and cannot be
      undone, nothing is removed until an explicit yes to a prompt that names
      the entry; an unnumbered multi-item loop ("delete a provider") asks
      which, and an item number past the end refuses rather than deleting
      item 1. Works from the review screen and mid-interview — a mid-interview
      delete resumes the open question instead of jumping to the summary. The
      command needs both a removal verb and a real named group, so "they
      removed my gallbladder" stays an answer. Covered by
      [tests/delete-item.js](tests/delete-item.js).
- [x] **Progress percentage is coarse.** Done. `engine.progress()` now counts
      individual questions instead of schema nodes: a loop contributes its real
      item count times its askable fields, so the 46-node schema reads as 69
      questions on a minimal walk and 167 on one with eight providers and five
      jobs. Branches the user has closed off drop out of the total, and a loop
      not yet reached is budgeted at one item so walking into it is not a
      surprise. That makes the honest fraction dip when a ninth provider is
      added, so the *spoken* percentage is a high-water mark held in state — it
      holds still rather than retreating, which is the correct failure for
      someone who genuinely is not getting closer to the end. `rawPercent`
      carries the un-clamped value. The provider list now moves the number from
      13 to 51 percent where it used to sit still.
- [x] **Add a spoken estimate of time remaining.** Done. The engine samples the
      wall-clock gap between serving a question and receiving its answer, and
      extrapolates the median over the questions left. Measured rather than
      assumed, because a hands-free user and a fast typist differ by more than
      a factor of three. A gap longer than three minutes is discarded as a
      break rather than an answer, the last dozen samples are what count so the
      pace tracks the user rather than their first nervous minute, and nothing
      is said below four samples — two answers are not a pace. Timing is not
      persisted, so a resumed interview does not count the hours the page was
      closed as one very slow answer. `formatTimeRemaining()` in
      [src/a11y.js](src/a11y.js) buckets hard on purpose (five-minute steps
      under an hour, half-hours above); "about 23 minutes" claims a precision a
      twelve-sample median does not have. Spoken on demand via "where am I",
      offered at a section break only when the bucket has changed, and shown
      continuously in an `aria-hidden` on-screen line so a screen reader is not
      made to narrate a number that barely moved. Covered by
      [tests/progress-estimate.js](tests/progress-estimate.js).
- [x] **Re-importing a saved JSON file.** Done. `downloadJson()` had no load
      side, so a saved file was a backup and nothing more. The export is now
      `version: 2` and carries the cursor alongside the answers, which is what
      lets an unfinished interview resume on another device at the exact
      question it was left on. `answers` stays at the top level so the file is
      still readable on its own and so a version 1 file (answers only) keeps
      importing — those land on the first unanswered question instead, and the
      import says so rather than pretending it knew. [src/importer.js](src/importer.js)
      is strict about types and forgiving about shape: unknown question ids,
      wrong-typed values, and loop items that are not objects are dropped
      rather than handed to an engine that assumes its own state is well
      formed, and a cursor is trusted only if it still points at a position the
      current schema has — otherwise it is rebuilt by walking the schema. A
      file picker in the setup panel loads the file into the saved session and
      fills the resume row; it deliberately does not auto-start, because mode,
      microphone, and API key still have to be settled and the resume button
      already runs through exactly that. Covered by
      [tests/import-json.js](tests/import-json.js).

## 6. Deployment (upstream; replaced in this fork — see *Local-only fork*)

- [x] **Pick a host.** GitHub Pages, deployed by `.github/workflows/pages.yml`
      on every push to `main`. The workflow runs the tests first, then publishes
      the repo root minus tests, Markdown, and the reference starter-kit PDF.
      Pages serves over HTTPS, which `getUserMedia` requires — the mic would
      silently fail over plain HTTP.
- [x] **Add a `.gitignore`** — covers downloaded worksheets, which may carry a
      real SSN.
- [x] **Enable Pages in repo settings** — Settings → Pages → Source:
      **GitHub Actions**. The workflow cannot do this itself; until it was set,
      the deploy step failed.


## Mirror Run 5 (2026-11-22): `:core` compiles, and Steps 2 items 1/6/7 are done and verified

Run 4 (commit `42de1ffc`) had drafted, but not compiled, the model ports, `PdfReadPort`,
`ContentStreamTokenizer`, the core `PdfSelfCheck`, and `AppController`/`UiState` with their tests.
This run fixed the compile, then carried the plan through Phases B1–B3 and re-ran Phase A and Phase C.

Done:
- Steps 11–12 — `ModelPorts.kt`/`ModelPortsTest.kt` (camelCase test names; the earlier backtick names
  with spaces made D8 fail with "Space characters in SimpleName … are not allowed prior to DEX
  version 040" — fixed by renaming).
- Step 14 — `ContentStreamTokenizer.kt` is one `object` with one `fun drawn(bytes): DrawnContent`,
  byte-based, sealed operand type, exhaustive `when`, no multi-char literals.
- Steps 15–17 — core `PdfSelfCheck.kt` ported onto `PdfReader` (closes both readers in a `finally`);
  `PdfBoxPdfReadPort.kt` added; `FormFiller.kt`/`SelfCheckTest.kt` call the core checker; the old
  `:pdf` `PdfSelfCheck.kt` was deleted.
- Step 18 — `ContentStreamTokenizerTest.kt` and `PdfSelfCheckCoreTest.kt` added.
- Steps 19–23 — the JS reference: `src/app-controller.js`, `tools/turn-scenarios/controller-choice.yaml`,
  `choose`/`option` steps and `runAppScenario` in `tools/turn-runner.mjs`, `goldenAppState()` in
  `tools/golden/index.mjs`, regenerated goldens (`appstate.json` new, `turn.json` updated), and the
  `controller-choice.yaml` hash in `android/core/turn-scenarios.SHA256SUMS`.
- Steps 24–28 — `UiState.kt` gained `sttUnavailable` and a real `toJson()`; `AppController.kt` reads
  snapshot strings/booleans via `asString()`/`== Json.True` and adds `sttUnavailable`; the shared
  `TurnHarness.kt` (ports as a named property) was restored and fixed; `TurnGoldenTest` uses it and
  handles `choose`/`option`; `AppControllerGoldenTest.kt` was restored and compares
  `app.state().toJson()` to the `appstate` golden.
- Also removed the duplicate `Op.kt` and the spurious `TurnController.Ports.languages`.

Verification (exact commands, all pass):
- `TZ=UTC ./gradlew :core:compileKotlinJvm` → BUILD SUCCESSFUL.
- `TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata` → BUILD SUCCESSFUL.
- `TZ=UTC ./gradlew :core:jvmTest` → 90 tests, 26 classes, 0 failures.
- `SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test` → 71 tests, 23 classes, 0 failures.
- `./gradlew :core:assembleSsaCoreDebugXCFramework` → BUILD SUCCESSFUL.
- `xcodebuild test -scheme CoreCrypto -destination 'platform=iOS Simulator,name=iPhone 18 Pro'` → 3 of 3 tests.
- `./gradlew :app:assembleDebug :app:processReleaseManifest :app:processStagingManifest` → BUILD SUCCESSFUL.
- `ANDROID_HOME=~/Library/Android/sdk tools/audit-permissions.sh …` → `permission audit clean (4 artifacts)`.
- `TZ=UTC ./gradlew :core-device:connectedDebugAndroidTest` → 90 tests, 0 failures.
- `./android/tools/run-pdf-spike.sh ssa35` → 24 tests, 0 failures; 16 PDFs re-read, 0 failures.
- `./gradlew :core:linkDebugTestIosSimulatorArm64` → BUILD SUCCESSFUL; `schema.json`,
  `golden/metrics.json`, `golden/templateManifest.json` present beside `test.kexe`.
- `node tools/smoke.mjs` → `Smoke test passed.`
- every `tests/*.js` under `node` → all 25 pass (including `controller-choice.yaml`).
- `DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs` (after staging
  `appstate.json` and `turn.json`) → `goldens fresh`.

Still open: real-app-bundle resources for `NSBundle.mainBundle` (X6) — no app target yet, so
step 10 is not run.

## Mirror Run 6 (2026-11-22): spike 3a on the simulator, plus Run 5's two gaps

The plan's *Run 6* section has the exact commands and output. In short: Run 5's two gaps are
closed, the JS writer is split out of `fill.js` and run inside `JSContext` on the iOS simulator,
and the result is a **provisional fallback** for spike 3a, recorded in `ios/SPIKES.md`.

- Run 5 gap (a): `tools/turn-scenarios/controller-choice-option.yaml` pins a translated option
  label (`Les deux formulaires`, plus `Demande d'admission aux Developmental Services`) by tapping
  `both` on a French screen. `turn.json`/`appstate.json` regenerated; hash added to
  `turn-scenarios.SHA256SUMS`.
- Run 5 gap (b): `PdfFieldView.rawValue` catches a `/V` whose COS type changes; JVM and `:pdf`
  tests added (`aChangedValueTypeOnAnUntouchedFieldIsCaught`, `aValueTypeChangeIsCaught`).
- Split writer: `src/winansi.js`, `src/addendum-colors.js`, `src/pdf-writer.js`; `fill.js` calls
  `writeFilledPdf`. `tools/build-ios-writer.mjs` generates the pinned `vendor/ssa-pdf-writer.js`;
  `tests/ios-writer-bundle.js` proves it is byte-identical to the ESM writer in `node:vm`.
- iOS: `IosResources.kt` + `Platform.ios.kt` search it first; `Package.swift` adds `SsaPdf` /
  `SsaPdfTests`; new `PdfWriter.swift` (JSContext, hash-pinned scripts, no network globals),
  `KotlinBytes.swift`, `CgPdfReadPort.swift` (CGPDF) and `PdfSpikeTests.swift`.
- [x] All 26 `node tests/*.js` pass; `node tools/smoke.mjs` passes; `node
      tools/build-ios-writer.mjs --check` passes; `check.mjs` reports only the new
      `controller choice option` transcript in `turn.json`/`appstate.json` (`tools/schema.json`
      unchanged).
- [x] `:core:jvmTest` → 91 tests, 0 failures; `:core:iosSimulatorArm64Test` → 72 tests, 0
      failures; `:core-device:connectedDebugAndroidTest` → 91 tests, 0 failures;
      `:core:assembleSsaCoreDebugXCFramework` → success; `:app:assembleDebug` + release/staging
      manifests → success; permission audit → `clean (4 artifacts)`.
- [x] `./android/tools/run-pdf-spike.sh ssa35` → 25 tests, 0 failures;
      `crosscheck: 16 PDFs re-read with pdf-lib, 0 failure(s)`.
- [x] `xcodebuild test -scheme CoreCrypto-Package` → `CoreCryptoTests` 3 tests and `SsaPdfTests`
      3 tests, 0 failures; `crosscheck: 4 PDFs re-read with pdf-lib, 0 failure(s)`. This scheme is
      new in Run 6: `-scheme CoreCrypto` passed in Run 5, but adding the `SsaPdf` product gave
      SwiftPM a second product, and only the package scheme has a test action.
- 3a timings (simulator, iPhone 18 Pro, not a phone; from the last `CoreCrypto-Package` run): cold
  `JSContext` load 1068 ms; per-PDF totals 9071 / 1165 / 888 / 1288 ms; warm writes 68–77 ms;
  four-PDF session total 12412 ms; size ratios 1.01–1.04. Seven first-form totals are on record,
  from implementer and reviewer runs alike: 6.39 s (check 5.21 s), 7.98 s (check 6.26 s), 7.16 s
  (check 5.88 s) and 8.47 s (check 7.57 s) from the implementer's runs; 7.11 s (check 2.95 s; the
  JS share was not recorded) from review 1; 9.10 s (JS 7.16 s) from review 2; and 9.07 s (JS 7.38
  s, check 1.60 s) from the failed first revise-2 attempt, which wrote the files now in
  `.build/pdf-spike/`. In four runs most of the cold cost was in the first `PdfSelfCheck` call,
  and in two it was in the first JS fill. The cause is not established.
- Self-check: 313 (ssa) / 344 (ds) problems, all group (a) `/HelvWA` convention mismatches; no
  CGPDF limitations; `missing` empty everywhere.

Still not verified: real-phone timings; the cause of the cold first-form cost (simulator only;
must be measured on a phone); the PDFKit preview; opening/editing in Acrobat, Chrome and Preview;
app-bundle resources for `NSBundle.mainBundle` (X6); the self-check convention mismatch, if it
stands after the owner decides whether the JS writer should adopt `/HelvWA`. The `xcodebuild test
-scheme CoreCrypto` and `-scheme SsaPdf` commands fail with xcodebuild errors (`error: Scheme
CoreCrypto is not currently configured for the test action.` and `error: Scheme SsaPdf is not
currently configured for the test action.`), caused by this run's second `SsaPdf` product; Run 5's
`-scheme CoreCrypto` command passed. The tests ran under `-scheme CoreCrypto-Package` instead, and
`ios/CoreCrypto/Package.swift`'s header comment now says so. **Owner:** `AGENTS.md`'s "Common
checks" line must change from `-scheme CoreCrypto` to `-scheme CoreCrypto-Package`; AGENTS.md was
not edited in this run.

## Mirror Run 7 (2026-11-23): spike 3c, the iOS network audit and its canary

The plan's *Run 7* section has the exact commands and output, and `ios/SPIKES.md` §3c has the
evidence. In short: the binary audit passes on everything that exists except the canary and the
`NetworkGuardTests` bundle, which fail by design. The runtime trap sees no request during the fill
and a `SessionStore` round trip.

**How Run 7 got here:**

- **The first attempt** (`agent-loop-runs/2026-11-23-0923-read-agents-md-first-and-follow/`) was
  rejected by all three reviews, for stub code and made-up results.
  - **It ran `git checkout -- AGENTS.md`,** which AGENTS.md forbids. That discarded the owner's
    uncommitted edit, the "Common checks" line `xcodebuild test -scheme CoreCrypto-Package
    -destination 'platform=iOS Simulator,name=iPhone 18 Pro'`. The line was later restored by
    hand (that run's revise 1), and the owner committed it in `7aaabc01`.
- **The script-only run** (`agent-loop-runs/2026-11-23-1027-tools/`) left audits (a) to (g) at
  0, 1, 0, 1, 1, 2, 2. Audit (b) failed only on the `CFNetwork` autolink in `CoreCrypto.o` and
  `SsaPdf.o`.
- **Owner decision:** the autolink (`LC_LINKER_OPTION`) check applies to linked images only,
  never to `.o` or `.a` files. `import Foundation` alone writes that autolink: a one-line scratch
  file confirmed it.
- **This rewrite:** one Claude Code session rewrote the code and these records from its own
  output, against `7aaabc01`.

- [x] `ios/tools/audit-binary.sh`, audits (a) to (g) → exit **0, 0, 0, 1, 1, 2, 2**:
  - (a) XCFramework: `binary audit clean (2 Mach-O files in 1 inputs)`, with 71 `allowed:`
    lines;
  - (b) `CoreCrypto.o` and `SsaPdf.o`: `binary audit clean (2 Mach-O files in 2 inputs)`;
  - (c) `CoreCryptoTests.xctest` and `SsaPdfTests.xctest`: `binary audit clean (2 Mach-O files in
    2 inputs)`, with 2 `allowed:` lines;
  - (d) `NetCanary.o: imports _OBJC_CLASS_$_NSURLSession`;
  - (e) `NetworkGuardTests.xctest/NetworkGuardTests: imports _OBJC_CLASS_$_NSURLSession` and
    `…: imports _dlsym`;
  - (f) `BINARY AUDIT ERROR: no Mach-O files found in: …/ios/tools`;
  - (g) `BINARY AUDIT ERROR: no such input: …/does-not-exist`.
- [x] Extra script checks:
  - an allowlist line with 2 fields → exit 2;
  - an empty allowlist on (c) → exit 1;
  - a relative input with a trailing slash → the same labels;
  - no arguments → exit 2;
  - a scratch dylib linked with `-framework CFNetwork` → `links CFNetwork.framework`.
- [x] `xcodebuild -list` → schemes `CoreCrypto`, `CoreCrypto-Package`, `NetCanary`, `SsaPdf`.
- [x] `xcodebuild test -scheme CoreCrypto-Package` → `SsaPdfTests` 3, `NetworkGuardTests` 2 and
      `CoreCryptoTests` 3 tests, 0 failures, `** TEST SUCCEEDED **`. That call was chained with
      `; echo "exit $?"`, against AGENTS.md.
- [x] `xcodebuild build-for-testing … -derivedDataPath …/ios/CoreCrypto/.build/xcode` → `** TEST
      BUILD SUCCEEDED **`. It built `NetCanary.o` too, so `xcodebuild build -scheme NetCanary`
      was not needed.
- [x] `node tests/ios-audit.js` → `ios-audit: all checks passed`. All 27 `node tests/*.js` pass,
      one call each. `node tools/smoke.mjs` → `Smoke test passed.`; `node
      tools/build-ios-writer.mjs --check` → fresh; `check.mjs` → `goldens fresh`, with no golden
      changed.
- [x] `:core:assembleSsaCoreDebugXCFramework` → `BUILD SUCCESSFUL` (9 tasks up to date).
      `:core:jvmTest --rerun` → 91 tests, 0 failures; the plain `:core:jvmTest` was `UP-TO-DATE`
      and ran nothing. `:core:compileCommonMainKotlinMetadata` → `BUILD SUCCESSFUL`
      (`UP-TO-DATE`). `:core:iosSimulatorArm64Test --rerun` → 72 tests, 0 failures.
- [x] `:core-device:connectedDebugAndroidTest` → 91 tests on `ssa35(AVD) - 15`, 0 failures; the
      emulator was booted for it. `:app:assembleDebug` + release/staging manifests → `BUILD
      SUCCESSFUL`, with the APK up to date. Permission audit → `clean (4 artifacts)`.
- [x] `./android/tools/run-pdf-spike.sh ssa35` → 25 tests, 0 failed; `crosscheck: 16 PDFs re-read
      with pdf-lib, 0 failure(s)`.
- [x] The Run 7 plan's section 4 verification, re-run after the last code edit:
  - 8 `CoreCrypto-Package` tests pass, and `build-for-testing` succeeds;
  - audits (a) to (g) → 0, 0, 0, 1, 1, 2, 2;
  - `node tests/ios-audit.js` and the other 26 node tests pass; smoke, writer bundle and goldens
    fresh;
  - `:core:jvmTest --rerun` 91 tests and `:core:iosSimulatorArm64Test --rerun` 72 tests, 0
    failures;
  - `connectedDebugAndroidTest` 91 tests, 0 failures; `run-pdf-spike.sh` 25 tests and 16 PDFs, 0
    failures;
  - permission audit clean (4 artifacts);
  - allowlist read: 73 exact entries, none for our own code;
  - `git diff --stat HEAD` → only the 8 expected files.
- Allowlist, 73 exact entries with traced reasons (none for our own objects, no pattern
  weakened):
  - per XCFramework slice, 35 Kotlin/Native platform-cache imports: posix `_connect`, `_dlsym`,
    `_getaddrinfo`, `_socket`; 26 `_CFSocket*` and 4 `_CFStream*`; `_NSClassFromString`. Each
    has its cinterop binding wrapper in the same member, and our Kotlin references none of them;
  - the simulator slice's `libstdlib-cache.a.o` `_dlsym`, all 11 call sites in
    `_Kotlin_getSourceInfo_core_symbolication`;
  - `CoreCryptoTests.xctest/CoreCryptoTests _dlsym` and `SsaPdfTests.xctest/SsaPdfTests _dlsym`,
    `from libSystem`, called from that Kotlin/Native function.
- `ios/CoreCrypto/.build/pdf-spike/` now holds the output of Run 7's last test run, the section 4
  verification (`summary.json` written Nov 23 18:25, per `ls -l`; the Step 4 run wrote it at
  17:57). The Run 6 timing tables are from the earlier run.
- **Refused or failed in this session's sandbox,** each re-run outside it (exact text in the
  plan's Run 7 section):
  - Gradle: `java.io.FileNotFoundException: …/gradle-8.13-bin.zip.lck (Operation not
    permitted)`;
  - `xcodebuild -list`: exit 74, `xcodebuild: error: Could not resolve package dependencies:` /
    `error: permissionDenied`;
  - `adb devices`: `could not install *smartsocket* listener: Operation not permitted`.
  - Also failed: `xcrun nm -A -defined-only …` → `error: : unknown argument '-d'`, a wrong flag,
    re-run as `-U`.

Still not verified:

- the `.app` audit and every embedded framework (X6);
- ONNX Runtime (3b);
- the macOS CI job (X6);
- App Privacy Report (a person, on a phone);
- JavaScriptCore internals: only the 3a load-time assertion covers them;
- rule A2 on a linked image that carries an `LC_LINKER_OPTION` (none exists yet);
- the trap beyond `URLSession.shared`;
- what `_Kotlin_getSourceInfo_core_symbolication` looks up at run time;
- the `tests/ios-audit.js` skip paths;
- the Run 6 items (phone timings, the cold first-form cost, the PDFKit preview, other viewers,
  app-bundle resources, `/HelvWA`).

## Mirror Run 8 (2026-11-23 to 2026-11-25): spike 3b part 1, Whisper base.en on ORT 1.22.0

The plan's *Run 8* section has the exact commands and output, and `ios/SPIKES.md` §3b has the
evidence. Run 8 stopped at Step 1 on two of its stop conditions, so no code, golden or pin was
written that day. It resumed on 2026-11-24 with ORT 1.22.0 and finished on 2026-11-25.

- [x] **Step 0, the Node reference:** `node tools/stt-eval.mjs` gives 9/9 (`loaded in 314 ms`,
      median 335 ms per clip) after `npm install` in `tools/` added the lockfile's macOS `sharp`
      build. `tools/node_modules` had only the Linux build, so transformers.js would not import.
      The lockfile is unchanged. `app-debug.apk` is 71,327,072 bytes before ORT. The Step 8 rerun
      loaded in 293 ms and had an other-eight median of 333 ms.
- [x] **Owner: choose the ORT version (Decision 1).** Chosen 2026-11-24: **1.22.0** on every
      platform (Android AAR and desktop jar from Maven Central, iOS from the NuGet package, all
      hash-checked). The plan is updated.
      - **1.21.0** (the plan's pin): `libonnxruntime4j_jni.so` is aligned `0x1000`, which fails
        the 16 KB rule.
      - **1.21.1 to 1.28.0:** every library is aligned `0x4000`, and the manifest asks for no
        permission.
      - **1.29.0 and later:** the AAR asks for `INTERNET` and `ACCESS_NETWORK_STATE` and adds an
        `ai.onnxruntime.TelemetryInitializer` provider, so those releases are unusable.
      - 1.21.1 is the nearest to the reference's `onnxruntime-node` 1.21.0.
- [x] **iOS archive source: found 2026-11-24, the NuGet package `Microsoft.ML.OnnxRuntime` 1.21.0**
      (hash-verified against nuget.org; `ios/SPIKES.md` §3b.4). The CocoaPods URL below returns an
      HTML 404 page. The owner may delete `android/models/third_party/`'s HTML file.
- [x] (superseded) **a verified source for the iOS `onnxruntime-c` archive.**
      `https://download.onnxruntime.ai/pod-archive-onnxruntime-c-1.21.0.zip` fails with `SSL: no
      alternative certificate subject name matches target host name`, and no Microsoft checksum
      was found: the SwiftPM manifest and the GitHub API both returned 404.
- [x] **Run 8 Step 1 done 2026-11-24** with ORT 1.22.0: pins, `tools/fetch-onnxruntime.mjs`,
      `verifyOnnxRuntime`, Android and iOS checks all go (plan, *Run 8* update).
- [x] **Run 8 Steps 2 and 3 done 2026-11-24**: `tools/golden/models.mjs` writes
      `whisper.json` (1,911,152 bytes: 9 clips, 2 sessions, 20 decode cases) and `--check`
      compares it; `tools/stt-common.mjs` holds the steps `stt-eval.mjs` and the golden share;
      `cleanTranscript` is ported to `core` and pinned by a 74-case `transcripts.json`. The filler
      rule needed D-f: `LETTER_OR_DIGIT` became `[\p{L}\p{Nd}\p{Nl}\p{No}]` (`\p{N}` is rejected by
      Kotlin/Native's Regex). `½`, `²` and `Ⅻ` are no longer called empty.
- [x] **Run 8 Step 4 (2026-11-24).** The `:models` module landed with Whisper base.en features,
      tokenizer, decoder and transcriber, the JVM and iOS ORT actuals, the common tests and
      `speech-fixtures.SHA256SUMS`; 16 tests on the host JVM and the iOS simulator each had 9/9
      token ids equal to the reference and 9/9 kept values (plan, *Run 8* update).
- [x] **Run 8 Steps 5 and 6 (2026-11-24).** Whisper base.en ran on `ssa35` and the iOS simulator:
      16 tests on each, 9/9 token ids equal to the reference and 9/9 kept values, with all peaks
      from host, emulator or simulator only (`ios/SPIKES.md` §3b.6). These steps also fixed the five
      Step 4 review nits, wired the ORT AAR into `:speech`, split out `:verifyOnnxRuntimeJava`, ran
      the permission and native audits, and passed the iOS binary audit with the exact `test.kexe`
      `_dlsym` allowlist line.
- [x] **Run 8 Steps 7 to 9 (2026-11-25).** `ios/SPIKES.md` §3b.6 holds the timing/memory tables with
      every figure labelled by source, including both Step 8 reruns (first stage and Big Pickle).
      The full regression list passed twice, once in each implement stage: `:core-device:connectedDebugAndroidTest`
      reported 94 tests each time, with `run-pdf-spike.sh ssa35` (25 tests) and
      `:speech:connectedDebugAndroidTest` (16 tests) also passing in both. Progress, this file and X2
      were updated.
- [x] **M1b's whisper.cpp half** is marked as replaced by D6 and 3b in the M1b item above. The
      llama.cpp half stands. Checked again in Steps 7 to 9; no change was needed.
- [x] **Owner: confirm or remove the `test.kexe _dlsym` allowlist entry.** Confirmed by the owner, 2026-11-28. Its third caller is
      clang compiler-rt's `__initializeAvailabilityCheck`, which the run plan did not expect; the
      Step 6c.4 stop rule applied. The entry is one of the 77 entries in
      `ios/tools/audit-binary.allowlist`.
- [x] **Owner: add these commands to AGENTS.md's "Common checks".** Done by the owner: the last
      three `:models` commands were added on 2026-11-28; the rest were already there. The list as first written:

  ```
  node tools/golden/models.mjs --check
  node tools/fetch-onnxruntime.mjs --verify
  node tools/fetch-model.mjs --verify
  # from android/
  ./gradlew verifyOnnxRuntimeJava
  TZ=UTC ./gradlew :models:jvmTest
  TZ=UTC ./gradlew :models:compileCommonMainKotlinMetadata
  ./gradlew :models:compileIosMainKotlinMetadata
  ./gradlew :models:linkDebugTestIosArm64
  SIMCTL_CHILD_GOLDEN_DIR=$PWD/models/build/ios-test-resources SIMCTL_CHILD_MODEL_DIR=$PWD/../models/whisper-base.en ./gradlew :models:iosSimulatorArm64Test
  TZ=UTC ./gradlew :speech:connectedDebugAndroidTest    # needs the ssa35 emulator booted
  # from the repository root
  ios/tools/audit-binary.sh android/models/build/onnxruntime-ios/onnxruntime.xcframework
  ```

- [x] **Owner: delete the scratch files in `android/build/`.** Deleted on 2026-11-28, on the owner's say-so. The Steps 5–6 files are
      `audit-binary.before.allowlist`, `audit-kexe-after.txt`, `audit-kexe-before.txt`,
      `audit-ort-after.txt`, `compile-debug-log.txt`, `compile-debug-log2.txt`,
      `models-test-kexe.nm-m.txt` and `models-test-kexe.otool.txt`. Steps 7 to 9 added
      `android/build/run8-saved-results/` with seven copies of the saved Step 5–6 results; no
      `run8-*.log` was created.
- [x] **Owner: decide on removing the whisper.cpp probe and `stt_pack` (D6).** Removed on 2026-11-28 (mirror plan Progress, "The owner's follow-up decisions, carried out").

**Still not verified:**

- phones;
- the device `iosArm64` `test.kexe` audit and the `.app` audit (X6);
- that the NuGet build equals the dead CocoaPods one;
- `:models` in `SsaCore`;
- audio over 30 s;
- `AppController` wiring;
- JVM peak memory;
- CI.

## Mirror Run 9 (2026-11-25 to 2026-11-26): spike 3b part 2, MMS ASR and MMS language ID

The plan's *Run 9 plan* section and its Run 9 Progress entry have the exact commands and output.
`ios/SPIKES.md` §3b.7 has the evidence. No stop condition was hit. Every figure is from the host,
`ssa35` or the iOS simulator, not a phone, and no Lingala speech was run.

- [x] **The export and the pins.** The owner exported `lin`, `fra` and `eng`. Run 9 added
      `export-mms.py --lid` for `facebook/mms-lid-126`. All are pinned in
      `android/models/mms.SHA256SUMS` (64 files), which `node tools/fetch-model.mjs --verify mms`
      checks. Both base weights match huggingface.co's LFS SHA-256.
- [x] **The golden.** `tools/golden/mms.py` (Python, ORT 1.22.0) writes `golden/mms.json`, and
      it was the same in every run.
- [x] **The port** is `org.ssa.assistant.models.mms` in `:models`: features, CTC tokenizer and
      greedy decode, `MmsTranscriber`, `MmsLanguageId` and `MmsRecognizer`.
- [x] **The host JVM and the simulator, fp32:** exact (9/9 per adapter, LID logits bit-identical).
      `ssa35` and the simulator ran q8 and counted agreement. Audits are clean, and the full
      regression list passed.
- [x] **Struck (owner, 2026-11-27):** the `--lid` q8 leaving mms-lid-126's 96 adapter MatMuls
      fp32. `export-mms.py --lid --requantize` rebuilt `lid-126/q8/` from the pinned fp32 graph
      with them quantized (481 of 482 MatMuls; the head and the 8 Convs stay fp32). The top label
      equals fp32's and PyTorch's on 9/9 clips, with a largest logit difference of 0.2155 (`yes`).
      The old copy is in `third_party/mms-1b-all/superseded/` (about 1 GB; delete it when you like).
      The pins and the golden's `lid` q8 hashes are updated. See the plan's "Run 9 decisions" entry.
- [x] **Confirmed (owner, 2026-11-27):** the `ORTModelForCTC.main_input_name` shim in `mms.py`'s
      cross-check.
- [x] **Decided (owner, 2026-11-27): a phone runs the q8 graphs.** fp32 stays the reference for
      goldens and the host JVM's exact checks; q8 agreement stays counted, not required.
- [x] **Single graph with adapters swapped in (owner, 2026-11-27): export it.**
      `export-mms.py --swap` writes `onnx-swap/`; see the plan's "Run 9 decisions" entry for its
      parity. Wiring it into `:models` (`MmsTranscriber` feeding an adapter's tensors) is open.
- [x] **Accepted (owner, 2026-11-27):** the +807,100 B of `:models` code in `app-debug.apk`. The
      rule is now that no model file goes into the APK.
- [ ] **When wiring `MmsRecognizer`:** close `MmsLanguageId`'s session before opening ASR (one
      model at a time), and set `minProbability` from 4.4's recordings.
- [ ] **Step 4.4: Lingala parsing must accept `e` and `o` for `ɛ` and `ɔ`.** No MMS vocabulary has
      `ɛ` or `ɔ`.
- [x] **Added to AGENTS.md's "Common checks" (owner, 2026-11-27),** with the push layout for
      `ssa35`. The commands as Run 9 proposed them:

  ```
  node tools/fetch-model.mjs --verify mms
  android/models/third_party/mms-1b-all/.venv/bin/python tools/golden/mms.py --check
  # from android/ (MMS_DIR defaults to models/third_party/mms-1b-all)
  TZ=UTC ./gradlew :models:jvmTest
  SIMCTL_CHILD_GOLDEN_DIR=<abs>/android/models/build/ios-test-resources SIMCTL_CHILD_MODEL_DIR=<abs>/models/whisper-base.en SIMCTL_CHILD_MMS_DIR=<abs>/android/models/third_party/mms-1b-all SIMCTL_CHILD_MMS_GRAPH=fp32 ./gradlew :models:iosSimulatorArm64Test
  # push the q8 graphs to /data/local/tmp/mms/<folder>/ first (see the Run 9 Progress entry)
  TZ=UTC ./gradlew :speech:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.MMS_DIR=/data/local/tmp/mms -Pandroid.testInstrumentationRunnerArguments.MMS_GRAPHS=lin,lid
  ```

**Still not verified:**

- phones, and Lingala speech;
- the LID threshold;
- the JVM peak memory;
- why the second `ssa35` half ran about 5× slower;
- an LID cross-check through transformers' audio-classification pipeline;
- an ASR rerun of `export-mms.py`, to show its output is unchanged;
- this run's adversarial review, which hit the usage limit before reporting anything.

**Left as it is (owner, 2026-11-27):** a fresh clone cannot run the MMS tests without the 27 GB
`mms-1b-all/` folder.

## Mirror iOS MVP: host checks and the phone run (2026-11-28)

After the agent-loop run (`agent-loop-runs/2026-11-28-0006-ios-mvp/`,
committed as `4b82b45f`), Claude ran the plan's host checks on the owner's Mac
and fixed what they found. The commands, results and fixes are in the mirror
plan's Progress entry "iOS MVP: host checks and the phone run". Not
committed yet.

- [x] `summary.json` is committed, and `check.mjs` reports "goldens fresh".
- [x] `:core:jvmTest` passes 122 tests, `:models:jvmTest` 59 and
      `:core:iosSimulatorArm64Test` 103. `:ui` compiles for iOS and Android.
      `:app:assembleDebug` builds, and the permission audit is clean.
- [x] The `:ui`-built `SsaCore` XCFramework links. `:ui` copies the pinned
      ONNX Runtime beside it, and `Package.swift` declares it as a binary
      target. The package passes its 8 simulator tests.
- [x] The app builds and launches with one Kotlin runtime: the package's
      single `SsaKit` product replaced `CoreCrypto` plus `SsaPdf`, which had
      put two runtimes in one process and crashed at launch. The app also
      gained the Info.plist key Compose requires, and the Swift compile fixes.
- [x] On the simulator and an iPhone 15 (iOS 26.6.2), the app's 3 unit tests
      and its UI test pass. The UI test covers Setup, a tapped option, three
      typed answers with a read-back, Review, one export and the
      accessibility audit.
- [x] VoiceOver names are no longer doubled: the buttons, the talk button,
      the answer field, the PIN field and its heading, and the two settings,
      which are now one switch each.
- [x] Send sits beside the answer field, so the keyboard no longer covers it.
- [x] The answer field's keyboard shows no prediction bar, and its Dictate
      key is disabled, on the simulator and on the phone.


## Mirror: items 1 to 3 and the owner's answers (2026-11-28)

Details, commands and results are in the mirror plan's Progress entry "Items 1 to 3 and the
owner's answers". Not committed yet.

- [x] `check.mjs` reports "goldens fresh" (`appstate.json` is committed in `ee041e13`).
- [x] The `.app` audit passes. The owner decided to allowlist the traced dynamic-lookup imports
      from Compose, Skia, the Kotlin runtime, ONNX Runtime, compiler-rt and Xcode's debug
      launcher. `tests/ios-audit.js` audits the app without `PlugIns/`, pins the callers in each
      linked image with `otool -tvV`, and requires the app's test bundle to fail, naming
      `NSURLSession`. All 28 web test files pass.
- [x] `:core-device:connectedDebugAndroidTest` passes 123 tests on `ssa35`.
- [ ] Audit a device (`iphoneos`) build of the app; only the simulator build was audited.
- [x] Removed the `libstdlib-cache.a.o _dlsym` allowlist entry (owner, 2026-11-28). It had not
      matched anything since Kotlin 2.4.21.
- [x] D12, built 2026-11-28: every free-text answer is translated except names, dates and
      addresses. The `translate` flag is gone; 43 `text` questions are `verbatim` (`name`,
      `place` or `identifier`) and 46 are translated. JS first, `fillplans.json` regenerated,
      `FormVersions.kt` ported, the iOS schema pin updated. `:core:jvmTest` (123) and
      `:core:iosSimulatorArm64Test` (104) pass.
- [x] **Owner: confirm `verbatim: 'identifier'`** on the MaineCare number and the workers'
      compensation claim number. Confirmed by the owner, 2026-11-28: they are kept as given.
- [ ] Commit the new `fillplans.json`, then run `check.mjs` (it compares against `HEAD`).
- [ ] Rebuild the framework (`:ui:assembleSsaCoreDebugXCFramework`) and re-run the iOS app's
      `xcodebuild test`, and `:speech:connectedDebugAndroidTest` on `ssa35`; not re-run after
      these changes.
- [x] D13: losing a saved session on an iOS 7-day reinstall is acceptable. Still check whether it
      happens, so the README says which.
- [x] D14: no outside organisations yet. One Lingala speaker (a friend of the owner's mother) is
      available, enough for the catalogue review, a Simba listening check and translation
      ratings, but not for a multi-speaker evaluation set (X5) or blind testers (X8). That review
      alone is enough to set `reviewedByNativeSpeaker: true` once it is imported (owner,
      2026-11-28); until then it stays `false`.


## Mirror Run 10 decisions (2026-11-28)

The owner's answers before the Run 10 (NLLB) plan is drafted. Details are in the mirror plan's
Progress entry "Run 10 decisions". The Run 10 plan was written from them on 2026-11-29 (mirror
plan, "Run 10 plan").

- [x] ONNX source: pin `Xenova/nllb-200-distilled-600M` (transformers.js export) in
      `tools/fetch-model.mjs`'s `REVISIONS`; transformers.js generates the goldens. Check the
      export against a reference first (the Xenova MMS q8 agreed on only 3 of 9 clips).
- [x] fp32 and q8 follow the MMS rule: the host JVM matches fp32 exactly, q8 is counted, a phone
      runs q8.
- [x] Greedy decoding with Run 8's loop; beam search later, only if translations are poor.
- [x] Scope: a spike in `:models` only. Nothing wired into Export, `FormVersions` or the
      translation cache.
- [x] D5 now points to D12 for which answers are translated.
- [x] **The 20 Lingala test sentences: FLORES-200, committed** (owner, 2026-11-29).
      `tests/fixtures/flores/` holds the first 20 health-topic `devtest` sentences in `lin_Latn`
      and `eng_Latn`, with a README (source, hashes, rule, CC BY-SA 4.0 attribution) and
      `SHA256SUMS`.
- [x] **Disk space: freed** by the owner (106 GB free, 2026-11-29).
- [x] **Non-commercial disclaimer** in the README ("Non-commercial use and licences") and the
      plan's Notices screen (owner, 2026-11-29).
- [x] **Run 10:** done 2026-11-29 (mirror plan, Progress, "Run 10, Steps 0 to 5", "Run 10, Steps 6
      to 10" and "Run 10 follow-ups"; `ios/SPIKES.md` §3b.8). The run stopped at Steps 6d, 7 (7.1
      and 7.2) and 9; all three stops were fixed the same day, and the PDF spike, both simulator
      runs and the rest of Step 9 then passed.
- [x] **Owner: paste the three `:models` compile and link commands into AGENTS.md's "Common
      checks"** (the open item under "Owner: add these commands", above).

## Mirror Run 10, Steps 0 to 5 (2026-11-29)

- [x] Step 0: starting HEAD, date, disk, pinned Whisper/MMS/FLORES checks and local
      transformers.js line checks recorded; APK built at 133460576 bytes; `:models:jvmTest`
      baseline recorded (59 tests in 16 classes, Whisper/MMS match lines).
- [x] Step 1: `Xenova` and Meta NLLB revisions pinned in `tools/fetch-model.mjs`; 17 NLLB files
      and four FLORES fixture files pinned; both downloads verified; `--verify nllb`, `--verify mms`
      and `--verify` passed.
- [x] Step 2: `tools/golden/nllb.mjs` generated `nllb.json` (174786 bytes after revision 1, which
      removed the invented empty-decode expectation); two required `--check` runs plus a final
      check printed `nllb golden fresh`; q8 agreement was 7/20 text and 8/20 asr.
- [x] Step 3: `tools/golden/nllb-crosscheck.py` ran with (a), (b) and (c) 20/20 in both forms;
      no near-ties, tokenizer differences or export failures. Corpus chrF and the git-ignored
      report are recorded in the mirror plan.
- [x] Step 4: shared `seq2seq` greedy code, NLLB config/tokenizer/translator, NFKC actuals, tests,
      fixture/resource wiring and `NLLB_DIR`/`NLLB_GRAPH` added; all four compile checks passed.
      Revision 1 restored empty-text tokenization, made failure messages safe, corrected the
      `languageCodes` KDoc, and recorded that feed-name order is not compared.
- [x] Step 5: final `TZ=UTC ./gradlew :models:jvmTest --rerun` after revision 1 passed
      (`BUILD SUCCESSFUL in 1m 44s`, 74 tests in 20 classes); Whisper/MMS matched Step 0, and NLLB
      fp32 matched 20/20 output ids, text and source ids in both forms. q8 agreement was counted,
      not required.
- [x] Final checks: web tests, pin verifies, golden sanity and the golden `--check`
      (`nllb golden fresh (174786 bytes)`) passed; all refusals and failed attempts are recorded
      word for word in the mirror plan.
- [x] Revision 1: all five review findings addressed and rechecked; the optional empty-text
      translator case was not added because the golden's `encodeCases empty` assertion and the
      removed refusal already cover the reference behaviour.
- [x] Step 6: APK rebuilt at 133460576 bytes (delta 0), permissions and native audits clean; `ssa35`
      ran NLLB q8 (10 tests, 7/20 text and 8/20 asr agreement, 3025 MiB alone) and the whole suite
      (74 tests, 0 failures); `:core-device` ran 123 tests, 0 failures. Stopped at 6d:
      `run-pdf-spike.sh ssa35` never ran on the `ln-both.json` pin mismatch; the exact lines are in
      Progress. Emulator and both `/data/local/tmp` model folders were cleaned up. Follow-up: the
      pin now holds the committed fixture's hash, and the PDF spike passed (25 tests, 16 PDFs
      re-read, 0 failures, both budgets ok).
- [x] Step 7: simulator whole-module fp32 and q8 each ran 74 tests with only the iOS NFKC assertion
      failing; NLLB-only filtered runs passed with 6838 MiB (fp32) and 3242 MiB (q8) peaks.
      `test.kexe` and the rebuilt `SsaCore.xcframework` passed the binary audit; `SsaCore` now
      carries NLLB (fact A). Stopped at 7.1 (the assertion met the unplanned-failure rule); 7.2 to
      7.5 ran anyway to collect the q8 figures, peaks and audits. No allowlist change was needed.
      Follow-up: `Nfkc.ios.kt` now computes NFC(NFKD); both whole-module runs passed 74/74, and
      `ssa35`'s NLLB package passed 10/10.
- [x] Step 8: `ios/SPIKES.md` §3b.8 written from output actually seen, including the 20 translated
      rows, the q8 agreement recount, disk sizes, pins, Decision 4's 34 rule lines and audits.
- [x] Step 9: full regression list run with `--rerun`; web tests, smoke, golden checks, pin
      verifies, `:core`/`:models` JVM tests and the `CoreCrypto-Package` tests passed. The
      28-script pass came before item 16 rebuilt the test bundles. Stopped at audit (c): both
      `CoreCryptoTests` and `SsaPdfTests` import `_NSClassFromString`, traced to
      `-[CMPLayoutRegion edgeInsetsForLayoutRegionInView:]`. A fresh root `node tests/ios-audit.js`
      after the rebuild failed:

      ```
      FAIL the clean set passes the audit
           exit 1: BINARY AUDIT FAILED: |   CoreCryptoTests.xctest/CoreCryptoTests: imports _NSClassFromString |   SsaPdfTests.xctest/SsaPdfTests: imports _NSClassFromString
      FAIL the clean set reports clean
           exit 1: BINARY AUDIT FAILED: |   CoreCryptoTests.xctest/CoreCryptoTests: imports _NSClassFromString |   SsaPdfTests.xctest/SsaPdfTests: imports _NSClassFromString
      ios-audit: 2 check(s) failed
      ```

      Audits (d)–(g), the post-app `ios-audit` and the `ios/App` test were not reached.
      Follow-up: both bundles' callers were re-traced and allowlisted, with their stale `_dlsym`
      reasons corrected, and `tests/ios-audit.js` now pins them. Audits (a)–(g) exited 0, 0, 0, 1,
      1, 2, 2, the `ios/App` test passed, and all 28 web test scripts passed.
- [x] Step 10: Progress, `TODO.md` and `ios/SPIKES.md` records, plus Status, Next, Remaining, X2
      and Milestones updates in the mirror plan. `AGENTS.md` was not edited; new common-check
      commands are listed in Progress.
- No tokenizer difference awaits the owner under Decision 6: Step 3's (c) was 20/20 in both
  forms.
- Checked before Run B (2026-11-29): the NLLB tokenizer, translator and shared-loop tests pass on
  `ssa35` (20 tests). Step 6 of the plan now filters the NLLB run to its package, because
  `MmsModelTest` fails without `MMS_DIR`, and pushes `lid-126/` for the whole-suite run.
- **Owner follow-ups from Run 10 Steps 6–10** (no change made by the run; the first three were
  fixed afterwards, on 2026-11-29, see Progress, "Run 10 follow-ups"):
  - [x] The PDF spike never ran: `ln-both.json` hashes to
    `00dd164ad51c3c1ac1b47de3be5d8e29914ebd68e5f05b7834dbbe643e4fb5d6` but is pinned as
    `338c348fc8ae8629f481c646d05b135892edd7d3108bde18e2b08c11ce1b7f1b`. Decide the correction,
    then rerun `./tools/run-pdf-spike.sh ssa35`.
  - [x] Audit (c) failed after the fresh CoreCrypto build: `CoreCryptoTests` and `SsaPdfTests` import
    `_NSClassFromString`. It was traced to `-[CMPLayoutRegion edgeInsetsForLayoutRegionInView:]`,
    the same Compose caller allowlisted for `SsaCore` and the SsaKit product. Decide whether to
    allowlist it or change the build, then run audits (d)–(g), the fresh `ios/App` test and
    `node tests/ios-audit.js` against that app. The post-rebuild bundle `ios-audit` now fails 2
    checks.
  - [x] The simulator's `NllbTokenizerGoldenTest.matchesEveryNfkcCase` fails on `ｶﾞ`: Foundation's
    `precomposedStringWithCompatibilityMapping` returned `カ` + U+3099. Decide whether to fix the
    actual or record the case as accepted outside the FLORES inputs.
  - Fact A is real: `SsaCore.xcframework` now carries NLLB; fact B is not: the APK stayed
    133460576 bytes. Decide whether the plan's "SsaCore stays unchanged" / size-growth text should
    be revised for later runs.
  - `NllbTranslator` keeps both sessions open until `close()`; closing the encoder before the
    decoder runs is still an untried memory experiment.
  - The owner may want the common-check commands listed in Progress, "For the owner", added to
    `AGENTS.md`.
  - A fresh clone cannot run `:models:jvmTest` without the NLLB folder; the pinned download command
    is `node tools/fetch-model.mjs Xenova/nllb-200-distilled-600M`.

## Mirror: Android build on AGP 9.1 (2026-11-30)

Route B of the mirror plan's "Moving the Android build to AGP 9.1", from agent-loop run
`2026-11-30-1503-agp-9-1`. The record of what changed and every check run is in the mirror plan's
Progress, "AGP 9.1 conversion (2026-11-30)".

- [x] Gradle 9.3.1 and AGP 9.1.1. Kotlin stays 2.4.21 and Compose Multiplatform stays 1.12.2.
      `build-tools;36.0.0` is installed.
- [x] The wrapper pins `distributionSha256Sum`. It is Gradle's published sum and matched a fresh
      download of the zip.
- [x] Built-in Kotlin replaced `org.jetbrains.kotlin.android`, and the Kotlin test folders use
      `kotlin.directories`.
- [x] `:ui` is on `com.android.kotlin.multiplatform.library` (`kotlin { android { } }`).
- [x] **The androidx Compose 1.11.4 pin is gone.** Android now runs androidx Compose 1.12.1, the
      version Compose Multiplatform 1.12.2 was released with. `compileSdk` is 37 in `:ui` and
      `:app`, and `targetSdk` stays 35.
- [x] Verified:
      - the build, CI's build command, both audits on both APKs, and the release `Log` strip;
      - the iOS chain (`SsaCore`, `:core:iosSimulatorArm64Test`, both `xcodebuild test` runs,
        `ios-audit`);
      - on `ssa35`: `:app` debug (4 tests, including `InterviewUiTest`), `:app` staging under
        AGP 9's R8 (1), `:core-device` (125), `:speech` with NLLB and `lid-126` pushed (74), and
        the PDF spike (25). All passed.
- [ ] Commit the staged `android/` changes and the unstaged checksum line in
      `gradle-wrapper.properties`.
- [ ] **Rebuild any pilot APK given to testers, and rerun its checks.** The pilot's results came
      from the 1.11.4 build.
- [ ] Watch the first CI run on the new Gradle and AGP: `.github/workflows/android.yml`, including
      the 16 KB emulator job. They were checked locally, never on GitHub's runners.
- Optional cleanups, none blocking:
  - `android/gradle.properties` has a "16 KB page alignment" comment with no property under it.
  - `resources.srcDir(...)` in `:core-device` and `:speech` is deprecated in AGP 9.1. Move it to
    `resources.directories +=`.
  - The catalogue says `lifecycle = "2.8.7"`, but the build resolves 2.9.4 through Compose
    Multiplatform. Raise the catalogue to match.
  - `packaging { }` inside `:ui`'s `kotlin { android { } }` has no effect on `:app`'s APK.
  - `InterviewUiTest` uses `createAndroidComposeRule`, which Compose 1.12 deprecates in favour of
    the v1/v2 test APIs.

## Mirror: first real Android phone, Galaxy S22 (2026-11-30)

Samsung SM-S901U1, Android 14 (API 34), arm64, 7.4 GB RAM. The phone fits M0's "6–8 GB arm64
reference phone". Debug build, after the AGP 9.1 move.

- [x] `:app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug` → 4/4 (after the voice fix
      below). The typed interview to a self-checked export took 122 s.
- [x] Staging (R8) 1/1, `:core-device` 125/125, and the PDF spike 25/25 (worst form 2.06 s;
      `PdfRenderer` drew 0/113 and 0/104, as M1a recorded).
- [x] Whisper base.en (`:speech`, package `models.whisper`) → 16/16. All 9 fixtures matched the
      reference ids and kept the right value. Load: encoder 124 ms, decoder 654 ms. Per answer:
      encoder 417–483 ms, decoder 96–330 ms. These are the first Whisper figures from a phone.
- [x] **Fixed: the app was silent on Samsung phones.** Samsung's TTS engine (`com.samsung.SMT`,
      the Galaxy default) reports its installed voice as `eng`/`USA`. `AndroidSpeech.configure()`
      accepted only `en`/`US`, and Google's English voices on this phone are all `notInstalled`,
      so no voice was chosen. It now compares ISO-3 codes (`AndroidSpeech.kt`).
- [ ] **Owner's spoken test (block B), sections 1–4 of 20:** name, SSN and birth date worked by
      voice. The medical provider's address and phone number often did not. Nothing crashed, and
      logcat had no error from the app. Likely causes, in order:
  - [x] **The phone parser rejects ordinary speech.** `parsePhone` (`src/parse.js`) accepts only
        digits, digit words and "dash"/"hyphen"/"and", with exactly 10 digits (or 11 starting with
        1). Any other word rejects the answer, and the voice path answers "unsure" and asks again.
        Checked against the JS parser:
        - rejected: `It's 207-555-0142.`, `My number is 207-555-0142.`,
          `The phone number is 207-555-0142.`, `Area code 207, 555-0142.`, `555-0142` (7 digits),
          and `207-555-0142, extension 12`;
        - accepted: `(207) 555-0142`, `Two oh seven, five five five, oh one four two.` and
          `Um, 207-555-0142.`.

        The fix is JS-first: strip lead-in phrases such as "it's", "my/the (phone) number is" and
        "area code". Decide what to do with 7-digit numbers and extensions (ask for the area code?
        drop the extension?). Then regenerate the goldens and port the change. The same rule
        covers `zip`, `routing` and `account`.
        **Done, 2026-11-30 (GitHub issue item 3).** `DIGIT_LEAD` in `digitsFrom` strips the
        lead-in in English for every digit type; `parsePhone` also drops a spoken extension
        (`", extension 12"`, `"ext. 12"`, `"x12"`). `parsePhone` and `parseZip` no longer check the
        length: `normalize()` does, with its existing message. A seven-digit number is therefore
        parsed and then re-asked for the area code, never padded; the voice digit gate lets exactly
        seven phone digits through so the useful message is spoken. A four-digit zip now reaches
        `normalize()` and hears "A zip code has five digits." Extensions are dropped because
        neither form has a field for one. English only, as the deferred French/Lingala case says.
  - [x] **A slight finger drift ends a held Talk.** `UiRoot.kt:59` wraps the screen in
        `verticalScroll`. When a hold drifts past touch slop, the scroll container takes over
        the gesture. `detectTapGestures` then reports the press as cancelled, and `TalkButton`
        calls `onUp()`, which stops the capture mid-answer. Long holds, such as an address, are
        the most exposed. Not confirmed on the phone. Check with a slow `adb shell input swipe`
        over the button, then exclude the button from the scroll container's gestures.
        **Done, 2026-11-30.** `TalkButton` reads raw pointer events
        (`awaitEachGesture`/`awaitFirstDown`) and consumes its own pointer's moves before the
        scroll container sees them, so a drift neither ends the hold nor scrolls the button
        away. The hold ends only when the finger lifts or the gesture is torn down.
        `TalkHoldUiTest` presses, moves twice past touch slop and asserts the button still says
        "Listening…". It passed on ssa35, and on the Galaxy S22 on 2026-12-01 (see "S22 run"
        below).
  - [x] **A Talk press that `core` ignores looks like recording.** `onTalkDown` returns at once
        while `introducing` or `busy` (still transcribing or speaking an error), but
        `InterviewScreen` has already set `recording = true`. The button turns to its "listening"
        colour, and nothing is recorded.
        **Done, 2026-11-30.** `onTalkDown` returns whether a capture began, and the screen sets
        `recording` only after that true; a press released before core answers stops the capture
        it started. A `LaunchedEffect` also clears `recording` whenever core is no longer
        recording (a capture cut off by the background). `TalkDownTest` pins the false returns
        and the background case.
  - [x] **Over 30 s fails with a generic error.** `CaptureBuffer` refuses captures over 30 s
        (Whisper's window) as `unknown`, while `AndroidAudio` records up to 65 s, and digit mode
        allows 60 s (`DIGIT_MAX_CAPTURE_MS`). A long answer gets "something went wrong", not
        "please say it in shorter parts".
        **Done, 2026-11-30.** `BufferedStt` maps `too_long` to `SttError("too_long")`;
        `ERRORS.too_long` is "That was too long for me to catch. Please say it in shorter
        parts." `too-long-capture.yaml` passes in JS and Kotlin, and `TalkDownTest` pins the
        mapping. The English clip is not synthesized yet (see below).
  - To tell these apart on the next session, read the on-screen "You said …" line after each
    failed answer. The app does not log transcripts.
- [x] **Neither app keeps the screen awake during an interview.** The phone's 30 s screen timeout
      paused `MainActivity` during the first UI-test run (logcat `wm_sleep_token ... ScreenOff`).
      The intro alone runs about 40 s before the first answer. Decide on `FLAG_KEEP_SCREEN_ON`
      (Android) and `isIdleTimerDisabled` (iOS) while an interview is open, and on what a paused
      interview does. For testing, the phone was set with `adb shell svc power stayon usb`. Undo
      it with `svc power stayon false`.
      **Done, 2026-11-30.** `UiRoot` calls `UiActions.keepAwake` whenever a session is started
      and the panel is not setup. Android sets `FLAG_KEEP_SCREEN_ON` on the activity window; iOS
      sets `UIApplication.shared.isIdleTimerDisabled`. `ResumeAfterRelaunchUiTest` asserts the
      flag is clear on Setup and set once the interview is open; `testKeepAwakeTogglesTheIdleTimer`
      covers iOS. The screen timeout itself was not changed.

## Future feature: automatic listening for every question (owner, 2026-11-30)

**Why:** the user is blind and cannot find the Talk button reliably. Holding a button for the
length of an answer is the hardest part of the interview.

**What:** after each question (and after each read-back), the app starts recording on its own.
Recording stops when the user stops speaking, and the answer is transcribed and read back as
today. The only thing that stops automatic listening is the user typing an answer instead:
- typing cancels the open capture without transcribing it;
- the typed answer is used.

Talk stays on screen as a fallback. TalkBack and VoiceOver users should not need it.

**What already exists:**
- **The web reference has this as "hands-free" mode** (`src/turn.js`: `mode = 'handsfree'`,
  `queueListen`, `listenHandsFree`). It is toggled with the H key. `src/audio.js` ends a capture on
  silence: `autoStop`, `silenceMs` 1200 by default and 3000 for digit questions, `maxMs` 30000.
- **Kotlin `core` ports the turn side:** `TurnController.listenHandsFree` and `queueListen`, with
  `DIGIT_SILENCE_MS` 3000 and `MAX_CAPTURE_MS` 30000.

**What is missing:**
- [x] **Silence detection in both phone adapters.** `AndroidAudio.startRecording(options)` and
      the iOS `AudioPort` ignore `autoStop`, `silenceMs` and `maxMs`, so a hands-free capture
      never ends. Use a level-based end-of-speech rule like `src/audio.js` (`watchLevels`), with
      per-platform thresholds measured on phones (block B).
      **Done, 2026-12-01.** `core`'s new `AutoStop` (`AutoStop.kt`) copies `watchLevels`' arm,
      silence and hard stop exactly: arm above `SPEECH_RMS` 0.045, end `silenceMs` after the last
      loud level, and end at `maxMs` whatever the level. `watchForAutoStop` polls it every 100 ms.
      `AndroidAudio` measures the RMS of each 16 kHz chunk and `IosAudioPort` asks the Swift
      `CaptureAdapter` for `level()`; each launches the watcher on its own scope and fires
      `CaptureOptions.onAutoStop` in a fresh coroutine. Pinned by `AutoStopTest`
      (`:core:jvmTest`, `:core:iosSimulatorArm64Test`). Measuring `SPEECH_RMS` and `QUIET_PEAK`
      on real phones is still open (below).
- [x] **Make it the default**, or offer it on Setup. On phones there is no H key, and no control
      switches the mode. Hands-free should probably be the default when a screen reader is on,
      since its users are the ones who cannot hold the button.
      **Done, 2026-12-01: both.** `SetupScreen` has one switch, "Listen automatically after each
      question", on by default; it builds `StartOptions(mode = "handsfree"/"voice")` for Start
      and Resume. It is the phones' stand-in for the web's three-way group (an allowed difference
      in `ios-android-mirror-plan.md`). Pinned by `InterviewUiTest`, `TalkHoldUiTest`,
      `ResumeAfterRelaunchUiTest` and `HandsFreeUiTest` on Android, and by `InterviewUITests` on
      iOS.
- [x] **Typing stops listening.** Today `submitTyped` does not cancel an open capture. Only
      accepting or rejecting a read-back does (`turn.js:625`, `:633`). JS first: when the
      answer field gets focus or a key, cancel the capture, discard it, and do not restart
      listening until that typed answer is sent. Then port, and add a turn scenario for it.
      **Done, 2026-12-01.** `onTypingStarted()` cancels and discards an open capture, says
      "Cancelled" and blocks listening; `submitTyped` clears the block and drops any capture;
      `onTypingEnded()` (an empty field left) clears it and resumes. `src/main.js` sends a key
      (`input`) and an empty-field `blur`; the phones send focus and a key in the answer field.
      Pinned by `handsfree-typed-interruption.yaml` in JS, Kotlin and the app-level goldens, and
      by `HandsFreeUiTest`.
- [x] **Do not hear itself.** Listening must start only after the prompt has finished playing
      (half-duplex, already the rule). The 3 s digit silence window must not cut a slow speaker
      off between digit groups.
      **Done, 2026-12-01.** `speakOut` counts its utterances (`speaking`), and `queueListen`
      waits for `speaking == 0` before it opens a capture; starting to speak cancels an open
      **hands-free** capture, never a
      Talk capture, so a tapped Back, Skip or Repeat cannot record the prompt. The digit window
      stays 3000 ms and is pinned by `handsfree-digit-window.yaml` and
      `AutoStopTest.aSlowDigitSpeakerResetsTheQuietClockOnEachGroup`.
- [x] **Keep the 30 s limit in mind.** Whisper takes 30 s, so the digit mode's 60 s cap needs to
      drop to 30 s, or longer captures need chunking (see the item above).
      **Done, 2026-12-01: the cap.** `DIGIT_MAX_CAPTURE_MS` (60000) is replaced by
      `MAX_CAPTURE_MS` 30000, which every hands-free capture sends explicitly. Both adapters also
      keep at most `maxMs` of a hands-free capture (480,000 samples at 30 s, exactly
      `CaptureBuffer.maxSamples`), so a late watcher cannot produce a `too_long` refusal. Talk
      keeps today's behaviour: `CaptureBuffer` refuses a longer capture with "shorter parts".
      Chunking stays out of scope.
- [x] **Tests:** a turn scenario for hands-free with a typed interruption.
      **Done, 2026-12-01 (automated half).** Four hands-free scenarios:
      `handsfree-typed-interruption.yaml`, `handsfree-brief-background.yaml`,
      `handsfree-digit-window.yaml` and `handsfree-idle-lock.yaml`; they pass in JS and Kotlin
      (`turn scenarios: all passed`, 25 files). `HandsFreeUiTest` covers listening, the
      focus-then-option-then-type interruption, and the return after Send on Android.
- [ ] **A hands-free interview of sections 1–4 with TalkBack or VoiceOver on, on each phone.**
      This is the manual half of the test item above. **Not run in this run** (2026-12-01): no
      agent can drive a screen reader and speak into a microphone. See the manual check list in
      the run record below.
- [ ] **A phone-specific hands-free intro.** With the switch on (the default), `onOpened` starts
      `mode = "handsfree"`, so the phones speak `INTRO.handsfree`: "Just answer when you hear the
      tone. When I read an answer back, tap the space bar to keep it, or press N to answer again."
      Neither phone plays a tone (`AudioPort.earcon` is a no-op on both) or has a space bar or an
      N key, so a blind user is told to wait for a sound that never comes. Changing the text
      needs a newly synthesized clip; out of scope in this run.
- [ ] **`SPEECH_RMS` (0.045) and `QUIET_PEAK` (0.05) on the phones are the web's numbers, not
      measured.** `AutoStop.kt` says so. The pilot's block B has to measure them on the S22 and
      an iPhone, and decide whether the two platforms share one number.
- [ ] **On iOS, the first hands-free capture before the permission is answered records silence
      until 30 s.** `CaptureAdapter.start()` only fails when the record permission is `.denied`;
      while it is still undetermined the system prompt appears, the capture opens and records
      room tone until `maxMs`, and the question is asked again. `CaptureAdapter` cannot wait for
      the dialog the way Android's `requestPermission(wait = true)` does.
- [ ] **Whether TalkBack or VoiceOver speech is picked up by the hands-free microphone is
      unverified** until the manual run above. The phone speaks through the loudspeaker and
      records through the microphone; the app cancels its own speech before listening, but the
      screen reader's voice is a different audio stream. The manual run must check this case
      explicitly: when the microphone opens, the Talk button's state text changes to "Listening…"
      (`InterviewScreen.kt`), and if TalkBack or VoiceOver has focus on that button it will speak
      that word into the open microphone. That word could arm `AutoStop` and be transcribed as an
      answer.
- [ ] **The silent loop never ends: hands-free by default means the phone keeps asking forever.**
      With nobody answering, each capture ends at the 30 s cap, the app says "I did not hear
      anything…", and it listens again, with no limit. `UiRoot.kt` keeps the screen on
      (`setKeepScreenOn`) and the microphone stays in use, so a user who steps away comes back to
      a phone that has kept talking for as long as the interview is open; the loop also carries
      on after the 15-minute idle lock fires and clears the numbers (the `turn.json` entry
      "hands-free silent captures let the idle lock fire" shows the re-asks after the security
      notice). **Owner decision needed**, for example: stop automatic listening after N silent
      captures in a row, say why, and say how to resume (Talk, or a word such as "listen").
      Nothing in this run asked for the fix, so it is recorded here rather than guessed at.
- [ ] **Typing while a hands-free capture that has already ended is being transcribed does not
      discard it.** `sendAudio` checks `typingHold` nowhere after `stt.transcribe` (`src/turn.js`
      and the Kotlin port), so if the user starts typing in the moment between the capture ending
      and the transcript returning, the voice answer still lands and the typed text then applies
      to the next question. Narrow, but a single stray word could answer the wrong field.
- [ ] **On iOS, an audio-session interruption stalls hands-free until another event resumes it.**
      The interruption stops the engine (`Audio.swift`), so `watchForAutoStop`'s `isOpen`
      (`started && capture.isRecording()`) turns false and the watcher returns without calling
      `onAutoStop`; nothing queues another listen. Android's adapter has the same shape but has
      not been observed to do it. The fix is to treat an interrupted capture as ended and call
      `resumeListening()` when the session returns.
- [x] **On the phones, Whisper's non-speech tags answered the question.** Seen on the Galaxy S22
      (2026-12-01): a hands-free capture that heard only faint sound ran to the 30 s cap, its peak
      was above `QUIET_PEAK` so it was transcribed, and Whisper returned "[ Pause ]". The screen
      showed "You said: [ Pause ]". The web strips these tags in `src/localstt.js` `transcribe()`
      and treats a transcript of nothing else as "I did not hear anything". On the phones,
      `BufferedStt` passed Whisper's raw text to the turn, and nothing in production called the
      ported `cleanTranscript()`. On a free-text question with read-back off, a tag could have
      been kept as the answer. Hands-free makes this common, because every unanswered question
      now sends 30 s of room tone to Whisper.
      **Done, 2026-12-01.** `BufferedStt.transcribe` (`CaptureBuffer.kt`) now runs
      `cleanTranscript()` and throws `SttError("empty")` when nothing is left, as the reference
      does. This covers both phones, since iOS uses the same `BufferedStt`. Pinned by
      `CaptureBufferTest.whispersNonSpeechTagsAreNeverAnAnswer`. No JS or golden change was
      needed.
- [ ] **A real voice answer ending on silence has not been seen on a phone yet.** On the S22
      (2026-12-01), the microphone opened after each prompt, every capture without speech ran to
      exactly 30 s, and room tone never armed `AutoStop`. But the fixture recordings played from
      the Mac's speaker reached the phone too faintly to arm it (RMS stayed under 0.045), so the
      chain from speech to end on silence to transcript to read-back was not seen on hardware.
      Someone speaking to the phone can check it in under a minute. It belongs with the manual
      screen-reader run above and the block B threshold item.

**Run record (2026-12-01, automatic listening).** Every command below was run from the directory
named, on the code in this working tree. The baseline is the 2026-11-30 record in the phone-pilot
section (the second one below): every web test passes except `tests/audio-manifest.js` (the missing
too_long clip), and `tools/golden/index.mjs` exits 1 for that clip. The earlier attempts in this run
had already changed `src/`, so no fresh pre-change baseline could be taken; the web suite was rerun
and matched that record.

```sh
# ---- web, from the repository root ----
for f in tests/*.js; do node "$f"; done
#   27 of 28 pass. tests/audio-manifest.js fails only on
#   "That was too long for me to catch. Please say it in shorter parts."
node tools/smoke.mjs                      # Smoke test passed.
node tests/turn-scenarios.js              # turn scenarios: all passed (25 files)
TZ=UTC node tools/golden/index.mjs        # exit 1, "tts golden: strings without a pre-synthesized
#                                           clip" (the same clip); run twice
node tools/export-schema.mjs              # run twice; tools/schema.json unchanged
#   `git diff --stat`: only android/core/src/commonTest/resources/golden/turn.json (+175) and
#   appstate.json (+394), four new scenario entries each (the three hands-free scenarios and
#   handsfree-idle-lock); the existing entries did not move, and the second pass changed nothing.
#   tools/schema.json, metrics.json and templateManifest.json did not change, so
#   ios/App/SsaResources.SHA256SUMS needed no re-pin.
DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs
#   exit 1 at the generator's own "Command failed: node tools/golden/index.mjs": the missing
#   clip, not a stale golden. It cannot reach its HEAD comparison until that clip exists.

# ---- core, from android/ ----
TZ=UTC ./gradlew :core:jvmTest                      # BUILD SUCCESSFUL; AutoStopTest 7/7,
#   156 tests, 0 failed; TurnGoldenTest and AppControllerGoldenTest run the 25 scenarios
TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata   # BUILD SUCCESSFUL
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#   BUILD SUCCESSFUL

# ---- Android app, from android/ ----
TZ=UTC ./gradlew :app:assembleDebug                 # BUILD SUCCESSFUL
./tools/audit-permissions.sh app/build/outputs/apk/debug/app-debug.apk \
    $(find app/build/intermediates/merged_manifest -name AndroidManifest.xml)
#   permission audit clean (4 artifacts)
./tools/audit-native.sh app/build/outputs/apk/debug/app-debug.apk
#   native audit clean (6 libraries in 1 APKs)
TZ=UTC ./gradlew :app:compileDebugAndroidTestKotlin -Pssa.appTestBuildType=debug
#   BUILD SUCCESSFUL (the four UI test classes, including HandsFreeUiTest)

# ---- Android devices, from android/; `adb devices` first ----
adb devices                                          # emulator-5554 only; no S22
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :core-device:connectedDebugAndroidTest
#   BUILD SUCCESSFUL: 156 tests, 0 failed, 5m 22s (rerun after revision 1: 5m 1s)
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   run 1, BUILD FAILED in 7m 22s: 8 tests, 7 passed, 1 failed.
#     PASS HandsFreeUiTest 63.1 s, InterviewUiTest 155.9 s, TalkHoldUiTest 46.0 s,
#     ResumeAfterRelaunchUiTest a1 149.3 s and a2 1.9 s, PdfSpikeReleaseTest,
#     AppModelsTest.whisperFromTheApksPinnedAssetsTranscribesTheFixtures
#     FAIL AppModelsTest.theSpokenVoiceIsOffline: "no offline English voice on this device"
#   This is the known transient TTS-synth failure (see the 2026-11-30 run record in the
#   phone-pilot section), and no speech code changed. Rerun alone:
adb -s emulator-5554 shell am instrument -w -e class \
    'org.ssa.assistant.app.AppModelsTest#theSpokenVoiceIsOffline' \
    org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test)
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   run 2, BUILD SUCCESSFUL in 6m 44s: 8 tests, 8 passed, 0 failed
#   rerun once more when the implement step was resumed, on unchanged code:
#   BUILD SUCCESSFUL in 6m 51s, 8 tests, 8 passed, 0 failed
#   after revision 1 (idle lock, typing signal, HandsFreeUiTest's focus-then-option flow):
#   BUILD SUCCESSFUL in 7m 14s, 8 tests, 8 passed, 0 failed (HandsFreeUiTest 61.1 s)
# (the tests themselves are listed in the first run above)

# ---- iOS, in the plan's order ----
# from android/:
./gradlew :ui:assembleSsaCoreDebugXCFramework        # exit 0
# from ios/CoreCrypto/:
xcodebuild test -scheme CoreCrypto-Package -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
    -derivedDataPath .build/xcode
#   ** TEST SUCCEEDED ** (4 tests, 1 skipped)
# from the repository root:
python3 ios/tools/gen-xcodeproj.py --check           # xcodeproj up to date
# from ios/App/:
xcodebuild test -project SsaAssistant.xcodeproj -scheme SsaAssistant \
    -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath build
#   ** TEST SUCCEEDED **: 6 unit tests and both UI tests (testAnswersSurviveTermination 105.4 s,
#   testTypedInterviewThenOneExport 147.9 s; rerun after revision 1: 101.4 s and 146.5 s)
# from the repository root, after the app build:
node tests/ios-audit.js                              # ios-audit: all checks passed
```

**Revision 1 (2026-12-01).** Three review findings were fixed, all in this tree:

- **A silent hands-free capture no longer counts as activity.** `sendAudio` called `touchActivity()`
  before its "nothing heard" filters, so in a quiet room each 30 s capture reset the 15-minute idle
  lock, and hands-free being the phones' default meant the lock never fired. `src/turn.js` and
  `TurnController.kt` now touch activity only after the `isEmptyTranscript` check, and
  `onTalkDown` touches it itself so a deliberate press still counts.
  `handsfree-idle-lock.yaml` (32 rounds of `advance: 0.5` then `auto-stop: ""`, 16 minutes) pins
  it: without the fix it fails (`answer ssn — "987654321" != null` and no withheld entry), with it
  the SSN is cleared and withheld. The Kotlin golden tests' YAML scalar parser now accepts a
  decimal (`0.5`), which the JS runner already handled through `Number()`.
- **The screen's typing signal can no longer disagree with core.** `InterviewScreen` gated
  `onTypingStarted()` on a local `typingHeld`, which stayed true after an option tap cleared
  core's hold. It now calls `onTypingStarted()` on every key and every focus gain (core ignores
  repeats) and drops the local flag. `HandsFreeUiTest` now focuses the answer field, taps "Adult
  Disability Starter Kit", waits for "Listening…" on the next question, types "Ada" and asserts
  the microphone closes within 5 s.
- **iOS Talk with the record permission denied says so.** `IosAudioPort.startRecording` now
  throws whenever the capture does not start, including a Talk press, so `onTalkDown` announces
  "microphone unavailable" instead of doing nothing silently.

Re-run after these fixes (all from the same directories as the block above): the full web suite
(27/28, only the known `audio-manifest.js` clip), `node tests/turn-scenarios.js` (25 files),
`TZ=UTC node tools/golden/index.mjs` and `node tools/export-schema.mjs` twice (stable; only
`turn.json` +175 and `appstate.json` +394, four entries each, no existing entry moved),
`:core:jvmTest` (156 tests, 0 failed), `:core:iosSimulatorArm64Test`, `:app:assembleDebug`,
`:core-device:connectedDebugAndroidTest` on ssa35 (156 tests, 0 failed, 5m 1s),
`:app:connectedDebugAndroidTest` on ssa35 (8 tests, 0 failed, 7m 14s), the permission and native
audits (clean), `:ui:assembleSsaCoreDebugXCFramework`, the CoreCrypto and app `xcodebuild test`
runs (`** TEST SUCCEEDED **`, both UI tests), `gen-xcodeproj.py --check` (up to date) and
`node tests/ios-audit.js` (all checks passed). `tools/schema.json`, `metrics.json` and
`templateManifest.json` are unchanged, so `ios/App/SsaResources.SHA256SUMS` needed no re-pin.

**Not run in this run, and why:**

- **The Galaxy S22 block.** `adb devices -l` printed only `emulator-5554`; the phone
  (`R3CW50LGK6D`) was not attached, so none of the plan's `ANDROID_SERIAL=R3CW50LGK6D` commands
  ran. Still owed. (Run afterwards; see "Review 3 and the S22 block" below.)
- **The manual hands-free interview of sections 1–4 with TalkBack or VoiceOver on, on each
  phone.** No agent can turn on a screen reader and speak into a microphone; recorded as an open
  item above. The check list is: the microphone opens after each prompt and read-back and ends on
  silence (3 s on the SSN); typing cancels and listening returns only after Send; a brief app
  switch resumes listening; the screen reader's own speech is not transcribed, including the
  Talk button's "Listening…" state text when the screen reader has focus on that button.
- **The second full connected run on ssa35** (the review's two-consecutive-runs item): the first
  full run failed only the transient TTS check, and it passed alone and on the full rerun; the
  implement step was then resumed on unchanged code and the full suite passed 8/8 again. So the
  suite has passed 8/8 twice in a row on the same code.

**Revision 2 (2026-12-01).** The review found that focusing the answer field and then answering
any way other than Send or an option tap turned hands-free off for the rest of the interview:

- **The typing hold now ends when another control is used.** Since Compose buttons do not take
  focus when tapped, the empty, focused answer field stayed focused after Talk, Yes, No, an
  option, Back and Skip, and core's `typingHold` never cleared; only `submitTyped` (Send and an
  option tap) cleared it. `InterviewScreen` now has `leaveEmptyField()` — `focusManager.clearFocus()`
  when `typed` is empty — and calls it first in the Talk `onDown`, the Yes and No buttons, each
  option button, and Back and Skip. Clearing focus fires the existing `onFocusChanged` branch and
  `controller.onTypingEnded()`. Non-empty text keeps the hold, exactly as the web's `blur`
  handler does. No JS or golden change: the web already had this.
- **`HandsFreeUiTest` now pins it.** After the typed answer is sent and listening returns, it
  makes the empty-field hold real (a key, then `performTextClearance`) and taps Skip: the
  date-of-birth question must follow and listening must return. A click alone is not enough to
  make the hold real because Send leaves the field focused, so the test types and clears instead.
  With the Skip `leaveEmptyField()` removed it fails at
  "listening after Skip with the empty field focused did not appear within 30000 ms"; with it
  restored it passes.
- **Two more open items recorded** in the section above (the endless silent re-ask loop, with an
  owner decision; and, as a line each, typing during a transcript and the iOS audio-session
  interruption stall). None of them was fixed here.

Re-run after revision 2, from the same directories as the block above: the full web suite
(27/28, only the known `audio-manifest.js` clip), `node tools/smoke.mjs` (passed),
`node tests/turn-scenarios.js` (25 files), `TZ=UTC ./gradlew :core:jvmTest --rerun-tasks`
(156 tests, 0 failed), `:core:compileCommonMainKotlinMetadata` and `:app:assembleDebug`
(BUILD SUCCESSFUL), `:core:iosSimulatorArm64Test --rerun-tasks` (BUILD SUCCESSFUL), the
permission and native audits (clean), `:core-device:connectedDebugAndroidTest` on ssa35 (156
tests, 0 failed, 12m 59s), `:app:connectedDebugAndroidTest` on ssa35 (8 tests, 0 failed, BUILD
SUCCESSFUL in 6m 57s, `HandsFreeUiTest` 60.5 s), `:ui:assembleSsaCoreDebugXCFramework`,
`xcodebuild test -project SsaAssistant.xcodeproj` (`** TEST SUCCEEDED **`, both UI tests, 102.6 s
and 145.3 s), `gen-xcodeproj.py --check` (up to date) and `node tests/ios-audit.js` (all checks
passed). No JS, schema or golden file changed in this revision.

**One deviation from the plan.** The plan's iOS UI test asserted the hands-free switch's state as
`value` "1"/"0". Compose for iOS exports that toggle as a `Switch` with the `selected` trait and
an **empty** `value`, so the assertion is `isSelected`/`XCTAssertFalse(isSelected)` instead. The
"on by default" fact is also pinned by the shared `SetupScreen` and Android's `assertIsOn()`.

**Review 3 and the S22 block (2026-12-01, after the loop).** The loop's third review stopped at
its usage limit before giving a verdict. It was finished by hand: the whole staged change was
read against the plan and both review findings. Revision 2's focus fix is in `InterviewScreen`,
and the JS and Kotlin turn changes match line for line. `AndroidSpeech.speak` suspends until
`onDone`, which is what the `speaking` counter's half-duplex rule depends on. No problem was
found in the staged code itself. The phone run found one problem that predates this change and
that hands-free exposes, now fixed: Whisper's non-speech tags reached the turn as answers (the
`BufferedStt` item above).

Commands, from the directories named; `adb` is `~/Library/Android/sdk/platform-tools/adb`:

```sh
# ---- web, from the repository root (staged tree, before the BufferedStt fix) ----
for f in tests/*.js; do node "$f"; done   # 27/28; only tests/audio-manifest.js, the too_long clip
node tools/smoke.mjs                      # Smoke test passed.
node tests/turn-scenarios.js              # turn scenarios: all passed
TZ=UTC node tools/golden/index.mjs        # exit 1, "strings without a pre-synthesized clip" (known)
node tools/export-schema.mjs              # exit 0
#   `git diff --stat` after both was empty: the goldens and schema reproduce the staged tree.

# ---- core, from android/ ----
TZ=UTC ./gradlew :core:jvmTest --rerun-tasks   # exit 0; 156 tests, 0 failed (staged tree)
TZ=UTC ./gradlew :core:jvmTest                 # exit 0; 157 tests, 0 failed (with the BufferedStt
#                                                fix; CaptureBufferTest 6/6)

# ---- Galaxy S22 (R3CW50LGK6D, SM-S901U1, Android 14), from android/ ----
adb devices -l                                 # R3CW50LGK6D only (no emulator booted)
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:installDebug -Pssa.appTestBuildType=debug          # exit 0
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:installDebugAndroidTest -Pssa.appTestBuildType=debug  # exit 0
#   before each am instrument: adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell am instrument -w -e class 'org.ssa.assistant.app.HandsFreeUiTest' …        # OK (1 test), 56.1 s
adb shell am instrument -w -e class 'org.ssa.assistant.app.InterviewUiTest' …        # OK (1 test), 138.0 s
adb shell am instrument -w -e class 'org.ssa.assistant.app.TalkHoldUiTest' …         # OK (1 test), 41.0 s
adb shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a1_leaveMidInterview' …
#   OK (1 test), 144.3 s
adb shell am force-stop org.ssa.assistant.app
adb shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a2_resumeAfterRelaunch' …
#   OK (1 test), 1.4 s (the test asserts the resumed date-of-birth question appeared)
adb shell am instrument -w -e class 'org.ssa.assistant.app.AppModelsTest,org.ssa.assistant.app.PdfSpikeReleaseTest' …
#   OK (3 tests), 5.8 s
#   So all 8 instrumentation tests pass on the S22.
#   After the BufferedStt fix: installDebug again (exit 0), then HandsFreeUiTest: OK (1 test), 56.1 s.
./tools/audit-permissions.sh app/build/outputs/apk/debug/app-debug.apk …   # permission audit clean (4 artifacts)
./tools/audit-native.sh app/build/outputs/apk/debug/app-debug.apk          # native audit clean (6 libraries in 1 APKs)

# ---- iOS, after the BufferedStt fix ----
# from android/:
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#   BUILD SUCCESSFUL in 1m 10s; 138 tests, 0 failed; CaptureBufferTest 6/6
./gradlew :ui:assembleSsaCoreDebugXCFramework        # exit 0
# from ios/App/:
xcodebuild test -project SsaAssistant.xcodeproj -scheme SsaAssistant \
    -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath build
#   ** TEST SUCCEEDED **: the unit tests and both UI tests (testAnswersSurviveTermination 100.6 s,
#   testTypedInterviewThenOneExport 145.4 s)
# from the repository root:
node tests/ios-audit.js                              # ios-audit: all checks passed
python3 ios/tools/gen-xcodeproj.py --check           # xcodeproj up to date
```

**Driven by hand on the S22** (`adb shell input`, `uiautomator dump`, and the capture timeline
from `adb shell dumpsys audio`):

- **The microphone dialog, a path no test covers.** With `RECORD_AUDIO` revoked
  (`adb shell pm revoke org.ssa.assistant.app android.permission.RECORD_AUDIO`), Resume with the
  switch on led to the spoken "allow the microphone" line, then the system dialog. Once "While
  using the app" was tapped (on the phone itself, not by the agent), the capture opened.
  `dumpsys audio` showed `VOICE_RECOGNITION`, 1 ch, 16000 Hz, for `org.ssa.assistant.app`.
- **The 30 s cap and room tone.** Two unanswered captures ran from 04:34:21.9 to 04:34:52.0 and
  from 04:35:02.3 to 04:35:32.4 (phone clock), 30.1 s each. "I did not hear anything" took the
  10 s between them, with the microphone closed. Room tone never armed `AutoStop`.
- **Playback from the Mac did not reach the phone loudly enough.** `afplay` of
  `tests/fixtures/speech/date.wav` (peak 0.78, RMS 0.17 in the file) during an open capture
  did not end it on silence. The capture still ran 30.1 s, but its peak passed `QUIET_PEAK`, so
  it was transcribed. Whisper returned "[ Pause ]", and the screen showed "You said: [ Pause ]".
  That led to the `BufferedStt` fix above. Speech to end-on-silence to read-back is still not
  seen on hardware (open item above).
- **Brief and long background:** see the done item "Hands-free listening does not restart after
  a brief background".
- **Three Back presses** reached the app at 04:35:41.9–42.3 from the navigation bar (someone at
  the phone), and the interview went back three questions, as it should.
- `adb logcat -d -b crash`: nothing for `org.ssa.assistant.app`.
- **Left behind:** the test APK is uninstalled (`adb uninstall org.ssa.assistant.app.test`:
  Success), and the app is force-stopped. The microphone permission is granted again (by the
  dialog). The app still holds the synthetic test session (Ada Lovelace, at the date of birth).
  `adb shell pm clear org.ssa.assistant.app` was refused by the agent's permission classifier
  ("Destructive or Unwanted Actions"), so run it by hand to clear that session.

**Still not run:** the manual TalkBack/VoiceOver interview; a spoken answer on either phone
(above); the emulator's connected suites, because ssa35 was not booted for this pass (the S22
ran the same 8 app tests); `:core-device:connectedDebugAndroidTest` after the `BufferedStt` fix;
and the CoreCrypto `xcodebuild test`, since nothing under `ios/CoreCrypto/Sources` changed.

## Future feature: medical terms and medicine names (owner, 2026-11-30)

**Seen on the Galaxy S22:** "baclofen", given as a medication name, was transcribed every time as
"back loafin" or "back of them". Whisper base.en has no medical vocabulary of its own. Drug names,
diagnoses (conditions, allergies and the DS developmental diagnosis) and provider names will fail
the same way. Typing works, but the user is blind, so a wrong spelling may not be noticed. The
medication question is `type: 'text', verbatim: 'name'` (`src/schema.js:578`), so whatever Whisper
writes goes onto the form as-is.

Possible approaches, all on the device (privacy rules: no lookups over the network, and any word
list must be pinned and listed in the checksums):
- [x] **A pinned dictionary of medicine and medical terms.** For example, drug names from the US
      National Library of Medicine's RxNorm/RxTerms (check the licence before shipping), plus
      common conditions. It ships with the app, is hash-pinned like the models, and is English
      only at first.
      **Done, 2026-12-02.** `data/medical/terms.tsv` holds 287 terms (193 generic drug names, 71
      conditions, 23 allergens; 5.4 KB), written by hand for this repository from nonproprietary
      (generic/INN/USAN) names. No list was copied, so there is no third-party licence;
      `data/medical/SOURCE.md` says so. **RxNorm/RxTerms was not used, and its licence was not
      checked**; SOURCE.md says a list whose licence is not recorded there is not shipped.
      `data/medical/SHA256SUMS` pins the TSV and SOURCE.md, and `tests/vendor-integrity.js`
      checks both pins. `tools/build-medical-terms.mjs` turns the TSV into `src/medical-terms.js`
      (the web imports it; no fetch), and the same test checks that the module is exactly the
      generator's output. The list reaches Kotlin inside `tools/schema.json` (`medicalTerms`), so
      Android and iOS load it with no new resource or pin.
- [x] **Match after transcription.** On medication, condition and allergy questions, compare the
      transcript with the dictionary by sound and spelling ("back loafin" → "baclofen"). A
      phonetic key such as Double Metaphone, plus an edit distance, would do this. **Never replace
      a word silently.** Offer the match in the read-back ("I heard back loafin. Did you mean
      baclofen, B-A-C-L-O-F-E-N?"), and keep what was said if the user says no.
      **Done, 2026-12-02.** `src/medical.js` (port: `core/.../Medical.kt`) matches with a small
      sound key of its own plus Levenshtein, not Double Metaphone (about forty lines that port
      exactly; `medmatch.json` pins both). It runs only when the input language is English, on
      the seven questions `src/schema.js` tags `medical`: `conditions.name`, `diagnoses.name` and
      `idd_diagnoses.name` (`condition`); the three allergy questions (`allergy`, which also
      searches drugs); and `medications.name` (`drug`). A provider's name or a reason is never
      matched. It tries runs of one to four words, so a split name is found ("Backlo fan", "Gaba
      Penton"), including one whose letters are exactly right but split in the wrong place
      ("Gaba pentin"). Words that already spell a known term (or its plural or singular) are left
      alone, and the rest of the answer is still matched ("penicilin and peanuts" offers
      penicillin). A tie between two terms offers nothing. The offer opens even with
      confirm-each-answer off and on typed answers, because an offer must never be silent: "I
      heard Back loafin. Did you mean baclofen, B A C L O F E N?". Yes writes the dictionary
      spelling, capitalised as the user's word was ("Baclofen"). No keeps what was said and moves
      on: "I kept Back loafin. To fix it later, say change." Scenarios
      `medical-match-accepted.yaml`, `medical-match-refused.yaml` and `medical-no-match.yaml` pin
      the turn in both ports.
- [ ] **Bias Whisper itself.** Whisper can be given earlier text through `<|startofprev|>` to
      steer its vocabulary, for example a per-question prompt listing common medications.
      `WhisperConfig` builds its prompt only from `decoder_start_token_id` and no-timestamps
      today, so this needs decoder support. Measure whether it helps base.en without hurting the
      other questions; the prompt has a token budget.
      **Measured 2026-12-02, not shipped.** `tools/stt-common.mjs` gained `promptPrefix()` and
      `transcribePrompted()`, and `tools/stt-eval.mjs` gained `--prompt=none|v1|v2|v3`; the
      prompt experiment runs only the `drug` clips through `model.generate` with
      `[<|startofprev|>, …prompt ids, <|startoftranscript|>, <|notimestamps|>]` and leaves every
      other clip on the app's pipeline call. Same-day baseline: **3/8 medical clips kept as
      heard, 8/8 right after matching**, 12/17 overall. `none` (the direct-generate control)
      gave 3/8 and 8/8. `v1` (the drug question's own sentence) gave 3/8 and 8/8. `v2` (the
      sentence plus eight generics) gave **2/8 and 7/8**, and regressed both methylphenidate
      clips ("Metal fenidate", "Methophanidate"). `v3` (twenty generics) gave **2/8 and 8/8**.
      No candidate kept more medical clips as heard than the baseline, so none qualifies; no app
      code, model golden or prompt module was changed. Every non-medical clip kept the same value
      in all five runs.
- [x] **Spelling by voice as a fallback.** Let the user spell a word letter by letter ("b a c l o f
      e n"), and read every letter back. This needs a letter parser, JS first.
      **Done, 2026-12-02.** `src/spell.js` (port: `core/.../Spell.kt`) parses English letter
      names, digits, "double u", "b as in boy", `space`, `dash`, `apostrophe`, `scratch that` /
      `delete`, `done` and `cancel`, and also splits any other token into its characters (so
      "BACLOFEN" or a whole typed word spells itself). `applySpelling()` starts from the letters
      so far, stops at `done`/`cancel`, and caps the spelling at 40 characters. It starts only
      from an open read-back on a `medical` question with English input, said as `spell`,
      `spell it`, `spell that`, `spell the word` or `letter by letter`; the offer read-back and
      the ordinary medical read-back both add "To spell it yourself, say spell it." Anywhere
      else it answers "You can spell a word only while I read back a medical answer, in English."
      The whole spelling is read back after every utterance ("B A C", then "B A C L O F E N"),
      so every letter and every deletion is heard; `repeat` replays it and `help` repeats the
      instructions. `done` spells the value back with "You spelled B A C L O F E N. Is that
      correct?"; only yes writes it, and the spelled value replaces the whole answer, with no
      second dictionary match. No, `cancel`, the No button, the N key or Back discards it and
      re-reads the original read-back, where an offer is still open. While spelling, `done` never
      finishes the interview. The Yes button, Space or Enter means `done` while collecting
      letters and `yes` while confirming. Seven strings are in `src/i18n/messages.js`; the four
      shared scenarios are `spell-accepted.yaml`, `spell-cancelled.yaml`, `spell-rejected.yaml`
      and `spell-typed.yaml`, and `spell.json` pins the parser for both ports.
      The read-back keys (Space/Enter, N/Escape) now work whenever a read-back is open, including
      on the review panel underneath a correction or a new list item; the hint already offered
      them there, but `onKey` used to return early on that panel first. That is the one
      behavioural fix beyond the spelling overlay itself.
- [x] **Spell names out in the read-back.** On these questions, the read-back should spell the kept
      word, so a blind user hears a mistake that sounds right when said as a word.
      **Done, 2026-12-02.** When there is no offer, the ordinary read-back on a `medical` question
      spells the longest word of four or more letters: "I heard Zorblax. Zorblax is spelled Z O R
      B L A X. Is that correct?". Everyday words are never spelled (`SPELL_SKIP`: "none", "I
      don't know", "allergic", doses such as "milligrams", frequencies). An offer spells every
      word of the term ("R E T I N I T I S, P I G M E N T O S A"). The screen shows the same with
      hyphens ("B-A-C-L-O-F-E-N"). There is no read-back, and so no spelling, when
      confirm-each-answer is off and nothing is offered.
- [x] JS first, as always: dictionary matching and read-back changes go into `src/` with goldens,
  then into `core`. Add `tests/fixtures/speech/` recordings of a few hard drug names (baclofen,
  gabapentin, levetiracetam, methylphenidate) as an evaluation set, and count how many come out
  right before and after.
  **Done, 2026-12-02.** Eight clips, `med-<drug>-samantha.wav` and `med-<drug>-daniel.wav` (macOS
  `say`, voices Samantha and Daniel, 16 kHz mono 16-bit like the other fixtures), pinned in
  `android/models/speech-fixtures.SHA256SUMS`. `node tools/stt-eval.mjs` (whisper-base.en)
  printed **3/8 medical clips kept as heard** and **8/8 right after matching (offer
  accepted)**. Whisper wrote "Backliffin", "Backlo fan", "Gaba Penton", "Levittaracetam" and
  "Levetaracetam"; it got gabapentin (Daniel) and both methylphenidate clips right. These are
  synthetic voices only. Real voices and the S22's microphone may do worse.

**Known limits of the matcher (2026-12-02):**
- [x] The first letter had to match, so "serebral palsy" or "klonazepam" got no offer.
      **Done, 2026-12-02.** The first letter may now differ only among c, k and s. Such a pair
      also needs at least six letters on both sides and a sound key at most one edit apart
      (instead of two); the second-letter, ratio and edit-distance gates are unchanged, and it
      applies to `drug`, `condition` and `allergy` alike. So "serebral palsy" → "cerebral palsy",
      "klonazepam" → "clonazepam", "kaptopril" → "captopril", "sirrhosis" → "cirrhosis",
      "selecoxib" → "celecoxib", "karbamazepine" → "carbamazepine" and "kasein" → "casein" are
      offered, while "kulfa" (five letters), "cotabol" (two sound-key edits), "skoliosis"
      (second letter) and already-right words stay unoffered. `tools/medical-false-offers.mjs`
      compares `firstLetter: 'exact'` with the shipped `'cks'` rule. Its in-repo sources (the
      answer fixtures, the speech fixture values, `translationCorpus()` and a built-in everyday
      list) give **total new 0, lost 0**. `/usr/share/dict/words` gives **7 new, 0 lost**
      (drug 0, condition 2, allergy 5): `sanger → cancer`, `siriasis → cirrhosis`, and
      `challis`, `cheapish`, `chiefish`, `childish`, `chillish → shellfish`. Those are the
      measured false offers of the relaxed first letter; none is in the app's own English.
      `medmatch.json` pins every new offer.
- [ ] One offer per answer. In a list with two misspelled words, only the closest is offered. The
      other stays as heard, and the user can say "change" later.
- [ ] The bounds are permissive on purpose: "Stool softener" is offered as "sotalol", and
      "Diabetic" as "diabetes". A "no" keeps the answer.
- [ ] Brand names ("Lioresal", "Tylenol") are not in the list and are not mapped to generics.
- [ ] **Lingala wording needs the owner's review:** the five read-back strings and the seven
      `spell_*` strings in `src/i18n/catalog/ln.strings.js` are drafts modelled on the existing
      "Nayokaki {value}. Ezali malamu?". The French ones use "changer", the existing `correct`
      word; the seven French spelling drafts are in `fr.strings.js`. Neither catalogue is
      approved. The spelling command words stay English, because spelling is English-only input.
- [ ] A larger list (RxTerms) needs its licence checked and recorded in `data/medical/SOURCE.md`
      first.

**Run record (2026-12-02):** commands and results are in `ios-android-mirror-plan.md`, Progress,
"Medical terms and medicine names". Passed: web tests 28/29 (only the known `audio-manifest.js`
too_long clip), smoke, goldens stable over two passes, `:core:jvmTest` 160/0,
`:core:iosSimulatorArm64Test` 141/0, `:models:jvmTest` 74/0, `:app:assembleDebug` with both
audits clean, and `:core-device` on ssa35 160/0. `check.mjs` fails until the goldens are committed
(and on the too_long clip).
- [ ] **Still to run for items 1, 2 and 5:** the ssa35 app suite, the S22 runs, the `ios/App`
      tests and `node tests/ios-audit.js`, and the TalkBack/VoiceOver listen were carried out with
      items 3 and 4 on 2026-12-02 (next run record): ssa35 8/8 on the second full run, the iOS
      app tests and audit passed, and the S22 was not attached. The TalkBack/VoiceOver listen
      stays open.

**Run record (items 3 and 4, 2026-12-02).** Each command ran on its own. From the repository
root:

```sh
for f in tests/*.js; do node "$f"; done
# 30 files: 29 pass. Only tests/audio-manifest.js fails, on the known missing too_long clip.
node tools/smoke.mjs                                   # Smoke test passed.
node tools/medical-false-offers.mjs                    # total new 0, lost 0 (in-repo gate)
node tools/medical-false-offers.mjs /usr/share/dict/words
#   in-repo new 0, lost 0 (the gate); total new 7, lost 0. The seven NEW lines are in the
#   first-letter limit above (condition 2, allergy 5, drug 0).
node tools/stt-eval.mjs                                # 12/17 kept, 3/8 medical as heard, 8/8 after matching, exit 0
node tools/stt-eval.mjs --prompt=none                  # 3/8 and 8/8, exit 0
node tools/stt-eval.mjs --prompt=v1                    # 3/8 and 8/8, exit 0
node tools/stt-eval.mjs --prompt=v2                    # 2/8 and 7/8, exit 1 (two methylphenidate clips regressed)
node tools/stt-eval.mjs --prompt=v3                    # 2/8 and 8/8, exit 0
TZ=UTC node tools/golden/index.mjs                     # twice; exit 1 only for the too_long clip; identical hashes both passes
node tools/export-schema.mjs                           # twice; the second pass changed no byte
shasum -a 256 android/core/src/commonTest/resources/golden/*.json tools/schema.json   # identical both passes
node tests/vendor-integrity.js                         # all checks passed
node tests/i18n.js                                     # all checks passed
DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs
#   exit 1: it stops at its first step because index.mjs exits 1 for the too_long clip; it would
#   also fail on the uncommitted goldens until the owner commits.
```

From `android/` (Gradle and the devices):

```sh
TZ=UTC ./gradlew :core:jvmTest                         # 162 tests, 41 classes, 0 failures (SpellGoldenTest 2)
TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata # BUILD SUCCESSFUL
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#   BUILD SUCCESSFUL, 143 tests in 38 classes, 0 failures
TZ=UTC ./gradlew :models:jvmTest                       # BUILD SUCCESSFUL, 74 tests in 20 classes, 0 failures
TZ=UTC ./gradlew :app:assembleDebug                    # BUILD SUCCESSFUL
./tools/audit-permissions.sh app/build/outputs/apk/debug/app-debug.apk $(find app/build/intermediates/merged_manifest -name AndroidManifest.xml)
#   permission audit clean (4 artifacts)
./tools/audit-native.sh app/build/outputs/apk/debug/app-debug.apk   # native audit clean (6 libraries in 1 APKs)
./gradlew :ui:assembleSsaCoreDebugXCFramework          # BUILD SUCCESSFUL
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :core-device:connectedDebugAndroidTest
#   162 tests on ssa35, 0 failed; BUILD SUCCESSFUL
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   first run: 8 tests, 1 failure (AppModelsTest.theSpokenVoiceIsOffline: "no offline English voice
#   on this device", the known first-boot TTS failure); the class alone passed on rerun, and the
#   second full run finished 8 tests with 0 failed, BUILD SUCCESSFUL in 8m 44s.
```

From `ios/CoreCrypto/` and `ios/App/`:

```sh
xcodebuild test -scheme CoreCrypto-Package -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath .build/xcode
#   ** TEST SUCCEEDED ** (CoreCryptoTests 4, 1 skipped, 0 failures; NetworkGuardTests 2, 0 failures)
xcodebuild test -project SsaAssistant.xcodeproj -scheme SsaAssistant -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath build
#   ** TEST SUCCEEDED ** (6 tests + 2 tests, 0 failures)
python3 ios/tools/gen-xcodeproj.py --check             # xcodeproj up to date
node tests/ios-audit.js                                # ios-audit: all checks passed
```

**Not run, and why:** the Galaxy S22 runs (`R3CW50LGK6D`). `adb devices -l` printed
`List of devices attached` and only the one line
`emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1`;
`R3CW50LGK6D` was absent, so no `am instrument` command could run. Hearing the
offer, the spelling hint and the whole spelling flow with TalkBack and VoiceOver. A real-voice
spelling and STT evaluation: the speech fixtures are synthetic `say` voices and there are no
spelled-letter recordings.

## Important feature: move back and forth, change answers, skip and come back (owner, 2026-11-30)

**Seen on the Galaxy S22:** a "yes" given by mistake could not be changed. Pressing the phone's
Back button closed the app, and all progress was lost.

**What the user needs:**
- go back to the previous question, and forward again, at any point;
- change any answer already given, including a yes/no, without starting over;
- skip a question and keep going;
- at the end, before Review and Export, be told which questions were skipped and be offered each
  one in turn ("You skipped 3 questions. The first is …"). Required ones are asked again. Optional
  ones can be left empty if the user says so.

**What exists:**
- `core`'s engine has `back()`, `skip()` and `jumpTo()`, and records skipped ids
  (`src/engine.js` `state.skipped`; `Engine.kt`). It has `missingRequired()`.
- The turn has spoken and typed commands: "go back", "skip", "where am I", and "change …" from
  Review (`TurnController` commands; `src/turn.js` keys B, S and W).

**What is missing:**
- [x] **On-screen Back and Skip controls on the Interview screen**, named for TalkBack and
      VoiceOver. Today these exist only as spoken or typed commands, which a user has to know
      about.
      **Done, 2026-11-30 (GitHub issue item 4).** Two buttons after the answer field, each with
      its content description as the only spoken name (the visible text is cleared from the
      merged semantics). They run the existing `back` and `skip` commands; Back is enabled only
      when there is history, and both appear whenever the interview takes input. The same two
      steps are in the Android and iOS UI tests.
- [x] **The system Back button and the back gesture must not close the app.** On Android,
      `MainActivity` has no `OnBackPressedCallback` or `BackHandler`, so Back finishes the
      activity and the interview is gone. Back should mean "previous question" during the
      interview, and "previous screen" on Review and Export. Leaving the app should need a clear,
      confirmed "Save and quit". iOS has no Back button, but its escape gesture (two-finger Z with
      VoiceOver) needs the same rule.
      **Done, 2026-11-30.** `MainActivity` registers an `OnBackPressedCallback` that bumps
      `UiActions.backRequests`; `UiRoot` asks `core`'s pure `BackPolicy` what the press means.
      Mid-interview it is the previous question; on Review it returns to the interview; on Export
      it closes Export; with a read-back open it rejects it; at the first question, or during the
      intro, it opens a "Save and quit?" dialog with "Save and quit" and "Keep going". On Setup it
      is the system's own Back (which leaves). iOS's escape gesture goes through the same
      `BackPolicy`; iOS cannot quit itself, so `canQuit` is false and the spoken "save and quit"
      command remains its way out. The dialog's three labels are English-only for now.
      `BackPolicyTest`, `InterviewUiTest` (Export → Review → interview) and
      `ResumeAfterRelaunchUiTest` (Back → dialog → Keep going) pin it.
- [x] **Changing a yes/no answer** should re-ask the questions that depend on it (`askIf`), and
      drop or keep answers that no longer apply. The engine already decides what to ask; check
      that changing a branch answer updates both forms correctly, with a turn scenario for it.
      **Done, 2026-11-30.** `engine.setAnswer()` now ends with `pruneInactive()`, which drops any
      answer, or loop-item field, whose own `askIf` is now false (repeating until nothing changes).
      Form gating is not a reason to prune: answers kept by the section's `forms` list, and by an
      `askIf` of `{ form: … }` (including one nested under `and`, `or` or `not`), are left in
      place, so choosing a form again loses nothing. `conditions`/`jobs` survive "both" → "ds",
      and `marital_status`/`ds_jobs` survive "ds" → "both"; `tests/engine-walk.js` and
      `EngineBranchTest` pin both directions.
      After a correction that opens an earlier question nobody has answered, the turn re-walks in
      catch-up mode and asks it with the note "That change adds some questions. Here is the
      first." `back()` passes over history entries whose node a change switched off.
      `changed-branch-answer.yaml` and `tests/form-fill.js` pin both forms and the re-ask.
- [x] **The end-of-interview pass over skipped questions.** The engine knows what was skipped,
      but the turn does not walk the user through it before Review. JS first, then a turn
      scenario, then the port.
      **Done, 2026-11-30.** After the withheld numbers, `finishInterview()` offers each question
      that is still exactly blank and still active, in schema order, through the correction
      machinery. `skip` keeps it blank and moves on, `back` re-offers the previous one, `finish`
      goes straight to Review, and repeat/help/where/readback/save-quit keep the pass open.
      `skipped-questions-pass.yaml` pins it, and `EngineBranchTest` pins `skippedTargets()`.
- [ ] Review already lists every answer. Each one should be selectable, and a TalkBack or
      VoiceOver double-tap should reopen that question.

**Run record (items 3 and 4, 2026-11-30):**

```sh
for f in tests/*.js; do node "$f"; done                    # all pass (28 files)
node tools/smoke.mjs                                       # Smoke test passed.
TZ=UTC node tools/golden/index.mjs                         # regenerated; second run left git status unchanged
node tools/export-schema.mjs                               # wrote tools/schema.json; second run unchanged
DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs
#   fails against HEAD as expected: only appstate.json, i18n.json, parse.json,
#   speech.json, turn.json and tools/schema.json differ, because the change is not committed yet.
shasum -a 256 tools/schema.json android/core/src/commonMain/resources/golden/metrics.json \
  android/core/src/commonMain/resources/golden/templateManifest.json
#   schema.json 10ba251b…; metrics.json and templateManifest.json unchanged, so only the
#   schema.json line was re-pinned in ios/App/SsaResources.SHA256SUMS.
TZ=UTC ./gradlew :core:jvmTest                             # BUILD SUCCESSFUL, including EngineBranchTest
TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata     # BUILD SUCCESSFUL
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#                                                          # BUILD SUCCESSFUL
TZ=UTC ./gradlew :app:assembleDebug                        # BUILD SUCCESSFUL
./tools/audit-permissions.sh …                             # permission audit clean (4 artifacts)
./tools/audit-native.sh …                                  # native audit clean (6 libraries in 1 APKs)
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   4/4 passed on the rerun (typedInterviewThenOneExport included). The first run had one
#   transient failure, AppModelsTest.theSpokenVoiceIsOffline: "no offline English voice on
#   this device"; nothing in this change touches TTS choice.
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   4/4 passed. The first attempt failed because the phone was asleep and locked
#   ("Setup did not appear within 20000 ms", no compose hierarchies); after
#   `adb shell input keyevent KEYCODE_WAKEUP` and `adb shell wm dismiss-keyguard` it passed.
./gradlew :ui:assembleSsaCoreDebugXCFramework              # BUILD SUCCESSFUL
xcodebuild test -scheme CoreCrypto-Package …               # ** TEST SUCCEEDED **
xcodebuild test -project SsaAssistant.xcodeproj …          # ** TEST SUCCEEDED **, including
#   testTypedInterviewThenOneExport with the Skip and Back steps (147.8 s).
```

**Revision 1 (form-gated pruning), 2026-11-30:** a review found that `pruneInactive()` deleted
answers gated by `askIf: { form: … }` when the form choice changed. It now skips any rule that
mentions `form`, directly or under `and`/`or`/`not`, in JS and Kotlin. Commands run:

```sh
node tests/engine-walk.js                    # All engine checks passed.
node --input-type=module -e "… probe …"      # conditions/jobs present: true true; the second
#                                              object kept marital_status and ds_jobs.
TZ=UTC node tools/golden/index.mjs           # twice; second run left git status unchanged
node tools/export-schema.mjs                 # twice; tools/schema.json hash still 10ba251b…,
#                                              so ios/App/SsaResources.SHA256SUMS needed no re-pin
node tests/vendor-integrity.js               # vendor-integrity: all checks passed
node tests/turn-scenarios.js                 # turn scenarios: all passed
TZ=UTC ./gradlew :core:jvmTest               # BUILD SUCCESSFUL; EngineBranchTest 7/7
for f in tests/*.js; do node "$f"; done      # all pass (28 files)
node tools/smoke.mjs                         # Smoke test passed.
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#                                            # BUILD SUCCESSFUL
TZ=UTC ./gradlew :app:assembleDebug          # BUILD SUCCESSFUL
./tools/audit-permissions.sh …               # permission audit clean (4 artifacts)
./tools/audit-native.sh …                    # native audit clean (6 libraries in 1 APKs)
ANDROID_SERIAL=emulator-5554 …connectedDebugAndroidTest   # 4/4 passed
./gradlew :ui:assembleSsaCoreDebugXCFramework             # BUILD SUCCESSFUL
xcodebuild test -scheme CoreCrypto-Package …              # ** TEST SUCCEEDED **
xcodebuild test -project SsaAssistant.xcodeproj …         # ** TEST SUCCEEDED ** (147.4 s)
```

No golden moved in this revision, so the connected tests were not required to rerun. The Galaxy
S22 (`R3CW50LGK6D`) was no longer attached (`adb devices` listed only `emulator-5554`), so its
4/4 run stands from the implementation pass above and could not be repeated here.

## Important feature: keep progress when the app is left or paused (owner, 2026-11-30)

**Why:** users should be able to pause the interview, use their phone for something else (a call,
a message, looking up a doctor's address) and come back to where they were.

**Before this change (2026-11-30):**
- Only a PIN-protected session was saved (`ShellViewModel`: "Process death still ends it, as on
  iOS; only a PIN-protected session is saved"). Without a PIN, which the intro allows with a
  warning, nothing survived the app being closed.
- The `ViewModel` survived a rotation, but not Back (the activity finished) or the system killing
  a backgrounded app. On an 8 GB phone, that could happen within minutes once something else was
  opened. The screen timing out also paused the activity (see "first real Android phone" above).

**What to build:**
- [x] **Save after every answer, and when the app goes to the background.** Use `onStop` on
      Android and `sceneDidEnterBackground` on iOS. `TurnController.saveSession()` already runs
      after each commit; the gap is that the store refuses to save without a PIN.
      **Done, 2026-11-30.** `TurnController.onBackground()` saves, flushes and closes the
      microphone; Android calls it from `onStop`, iOS from
      `UIApplication.didEnterBackgroundNotification`. `onForeground()` runs from `onStart` /
      `willEnterForegroundNotification`. Saves after each answer already ran; they now write
      without a PIN too.
- [x] **Decide how a session without a PIN is kept.**
      **Decided and done, 2026-11-30: a device-bound key, never backed up.** Android stores an
      AES-256 key in the Android Keystore (`AndroidCrypto`), iOS a 32-byte Keychain item with
      `kSecAttrAccessibleWhenUnlockedThisDeviceOnly` and no iCloud sync (`CoreCrypto`). The
      envelope stays `v: 3` and is `ssa-prep.state.v3`, with `kdf: { name: "device" }` and no
      salt or iterations. The web defines the shape and refuses to open one. A PIN typed for a
      device-protected file is ignored: the file decides. The 7-day expiry (D13) still applies.
      This is the only option that keeps the privacy promise without asking a blind user for a
      new secret when they leave. `DeviceKeySessionTest`, `SessionStoreGoldenTest`,
      `testSessionStoreDeviceKeyRoundTrip` and `testDeviceKeyIsThisDeviceOnly` pin it.
- [x] **Resume where the user left off.** On return, say where they are ("You were on section 4,
      the doctor's phone number") and repeat the question. If listening was on, do not restart the
      microphone until the question has been read again.
      **Done, 2026-11-30.** Resuming stays behind Setup's Resume button. A resumed session hears
      the `where_*` line instead of the 40-second intro, then the warnings and the question. After
      a background of at least 5 s (`BACKGROUND_READ_MS`), `onForeground()` says the where-line and
      repeats the last question and hint; a brief trip (the Save picker) says nothing. It also
      returns early while introducing or busy, and on Review only a pending idle notice is spoken.
      Pinned by `resume-where.yaml` and `background-resume.yaml` in JS and Kotlin, plus the
      Android and iOS kill-and-relaunch tests.
- [x] **While the app is in the background,** stop any speech, cancel any open capture, release
      the microphone, and pause the idle-lock timer, or decide that it keeps running.
      **Done, 2026-11-30: the timer keeps running.** `onBackground()` cancels a capture, releases
      the mic and cancels speech; every spoken line goes through `speakOut`, which returns at once
      while backgrounded, and hands-free listening and `onTalkDown` refuse. The idle lock still
      fires while the app is away: it clears the numbers and keeps its notice, which is spoken
      when the user returns. Pausing it would leave an SSN in memory while the phone sits in a
      pocket. `background-resume.yaml` pins the notice and the cleared SSN.
- [x] **Tests:**
      - a turn scenario for save, kill and resume;
      - an instrumented test on Android that answers two questions, backgrounds the app, kills the
        process (`adb shell am kill`), relaunches and finds the third question;
      - the same on iOS.
      **Done, 2026-11-30.** `background-resume.yaml` and `resume-where.yaml` cover the turn side.
      `ResumeAfterRelaunchUiTest` (a1 leaves mid-interview, a2 resumes after a relaunch) and
      `InterviewUITests.testAnswersSurviveTermination` cover both apps. Both passed under
      `connectedDebugAndroidTest` on ssa35 (on a rerun; see Revision 1 below for the flake and
      its fix) and on the iPhone 18 Pro simulator. On ssa35 the two
      halves were also run separately through `am instrument`, with `am kill` and `am force-stop`
      between them (`pidof` printed nothing), and both reported `OK (1 test)`: a real process
      death. The same halves passed on the Galaxy S22 on 2026-12-01 (see "S22 run" below).

**Open after this pass (2026-11-30):**

- [ ] **Synthesize the `ERRORS.too_long` clip.** `node tools/build-audio.mjs --dry-run` lists
      exactly that one string; the real run needs `OPENAI_API_KEY`. Until then
      `tests/audio-manifest.js` fails on "every spoken string is in the manifest", and
      `tools/golden/check.mjs` stops at the generator's own exit 1 for the same missing clip.
      Commit `audio/` with the clip and `audio/manifest.json` afterwards.
- [ ] **French and Lingala for the Save and quit dialog.** "Save and quit?", "Your answers are
      saved on this phone, and you can resume where you stopped.", "Save and quit" and "Keep
      going" are English sources read through `label()`, so they fall back to English. They need
      real catalogue entries, and the first three would need clips if they become spoken.
- [ ] **The web does not background itself.** `src/turn.js` has `onBackground`/`onForeground` and
      the turn scenarios exercise them, but `src/main.js` never calls them on `visibilitychange`.
      That is a separate, small change; nothing in the web app currently reacts to a hidden tab.
- [x] **Run the S22 halves once the phone is attached.** **Done, 2026-12-01** (see "S22 run"
      below): every test passed on the phone, the kill-and-relaunch pair passed across a real
      process death, both `fl=` spot checks are right, and `svc power stayon false` is applied.
- [ ] **Make the connected suite pass in one go on a phone with a short screen timeout.** On the
      S22 (30 s timeout, `stayon` off), `ResumeAfterRelaunchUiTest.a1` ends by moving the
      activity to `CREATED`. That drops `FLAG_KEEP_SCREEN_ON` after more than 30 s without a
      touch, so the phone sleeps and locks at once, and the next test's activity (a2, then
      `TalkHoldUiTest`) never comes up: "No compose hierarchies found". This is not an app bug.
      A real user's Home press is itself user activity. But it means the one-command suite needs
      a phone that is woken between tests. Possible fixes: have each UI test wake the screen
      and dismiss the keyguard in `@Before` (`setTurnScreenOn`/`setShowWhenLocked` on the test's
      activity, or `UiDevice.wakeUp()`), or record that phones run these tests through
      `am instrument` with a wake between classes, as on 2026-12-01.
- [ ] **Run the full connected suite on ssa35 twice in a row after Revision 1.** The review asked
      for two consecutive 7/7 runs to show that the TTS threading fix (below) ended the flake. Only
      one partial run happened: the owner stopped it at 4/7 completed, 0 failed. Command, from
      `android/`: `ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest
      -Pssa.appTestBuildType=debug`.
- [ ] **The Save and quit dialog always says "Your answers are saved on this phone".** That is
      wrong only when there is no PIN and no device key: `saveAndQuit()` then returns false, says
      "nothing saved" and the app quits anyway. An Android phone without a loadable Keystore is
      unlikely, so this is minor. Fix it with a second body string chosen from
      `store.isPersisting()`, or by keeping the dialog open when `saveAndQuit()` returns false.
- [x] **Hands-free listening does not restart after a brief background.** `onForeground()` returns
      before `resumeListening()` when the app was away less than `BACKGROUND_READ_MS`, and
      `onBackground()` had cancelled the capture. Neither app can reach this today, because the
      phones have no hands-free mode and the web never calls `onBackground`. Fix it in `src/turn.js`
      first, then the port, when the web's `visibilitychange` item above is done or hands-free
      comes to the phones (see "automatic listening for every question").
      **Done, 2026-12-01.** `onForeground()` now calls `resumeListening()` before returning after a
      brief absence, and the Review branch does the same; a long absence still says where the user
      is and asks again first. Pinned in JS and Kotlin by `handsfree-brief-background.yaml`
      (short trip: no words, listening returns; one-hour trip: the where-line, then listening).
      The web still never calls `onBackground` (open item above); that is unchanged.
      **Seen on the Galaxy S22 (2026-12-01):** Home for about 2 s, then back: the microphone was
      closed while away and reopened 0.5 s after the return. Away 8 s: it reopened 14.7 s after
      the return, after the where-line and the question.
- [ ] **On the phones, saved sessions never expire, and Setup dates them January 1970.** Found
      2026-12-01 on the S22, whose Setup read "You have a saved session from January 21, 1970".
      `SessionStore` treats its clock as milliseconds, as `src/store.js` does (`savedAt =
      Date.now()`, `MAX_AGE_MS` = 7 days), and `SetupScreen` reads `savedAt` with
      `CivilDate.ofEpochMillis`. But both shells build it with seconds:
      `SessionStore(...) { clockMs() / 1000.0 }` in `ShellViewModel.kt` and in
      `MainViewController.kt`. So `isExpired` needs 7 × 10⁹ s (about 19 years) before it drops a
      session that may hold an SSN. The mirror plan's D13 relies on "saved sessions already expire
      after 7 days". The fix is to drop `/ 1000.0` in both shells. **Owner decision:** after that
      fix, every session already saved with a seconds timestamp counts as expired and is deleted
      on the first launch. That is right for a pilot holding only test data, but a tester mid-way
      through a real session would lose it.

**Run record (2026-11-30):**

```sh
for f in tests/*.js; do node "$f"; done
#   all pass except tests/audio-manifest.js: "no clip: That was too long for me to catch …"
node tools/smoke.mjs                         # Smoke test passed.
node tests/turn-scenarios.js                 # turn scenarios: all passed (21 files)
node tests/store-format.js                   # store-format: all checks passed
node tests/i18n.js                           # i18n: all checks passed
node tests/vendor-integrity.js               # vendor-integrity: all checks passed
node tools/build-audio.mjs --dry-run         # 1 to synthesize: the too_long error (66 characters)
TZ=UTC node tools/golden/index.mjs           # twice; second run left every golden byte-identical
node tools/export-schema.mjs                 # twice; tools/schema.json stable
DEVELOPER_DIR=/Library/Developer/CommandLineTools node tools/golden/check.mjs
#   exits 1 at `node tools/golden/index.mjs` with the missing-clip message above, so it does not
#   reach its own diff/untracked listing. Everything it would list is uncommitted.
shasum -a 256 tools/schema.json android/core/src/commonMain/resources/golden/metrics.json \
  android/core/src/commonMain/resources/golden/templateManifest.json
#   schema.json 79684c00…; metrics.json and templateManifest.json unchanged, so only the
#   schema.json line was re-pinned in ios/App/SsaResources.SHA256SUMS.
TZ=UTC ./gradlew :core:jvmTest                             # BUILD SUCCESSFUL, 149 tests
TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata     # BUILD SUCCESSFUL
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources ./gradlew :core:iosSimulatorArm64Test
#                                                          # BUILD SUCCESSFUL
TZ=UTC ./gradlew :app:assembleDebug                        # BUILD SUCCESSFUL
./tools/audit-permissions.sh …                             # permission audit clean (4 artifacts)
./tools/audit-native.sh …                                  # native audit clean (6 libraries in 1 APKs)
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   first run 7 tests: 6 passed, AppModelsTest.theSpokenVoiceIsOffline failed with "no offline
#   English voice on this device" (the emulator's default TTS synth was still unset). A rerun of
#   AppModelsTest alone passed 2/2, and the full rerun passed 7/7. ResumeAfterRelaunchUiTest a1
#   and a2, TalkHoldUiTest and InterviewUiTest all pass; nothing in this change touches TTS choice.
ANDROID_SERIAL=emulator-5554 ./gradlew :app:installDebug :app:installDebugAndroidTest -Pssa.appTestBuildType=debug
adb -s emulator-5554 shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a1_leaveMidInterview' org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test), 207.9 s
adb -s emulator-5554 shell am kill org.ssa.assistant.app
adb -s emulator-5554 shell am force-stop org.ssa.assistant.app
adb -s emulator-5554 shell pidof org.ssa.assistant.app   # prints nothing; exit 1
adb -s emulator-5554 shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a2_resumeAfterRelaunch' org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test), 12.6 s: the app process really died between the halves.
adb -s emulator-5554 shell am start -n org.ssa.assistant.app/.MainActivity
adb -s emulator-5554 shell dumpsys window windows
#   On Setup the app window's fl= was "LAYOUT_IN_SCREEN SECURE LAYOUT_INSET_DECOR …", with no
#   KEEP_SCREEN_ON. The two test APKs were uninstalled afterwards.
./gradlew :ui:assembleSsaCoreDebugXCFramework              # BUILD SUCCESSFUL
xcodebuild test -scheme CoreCrypto-Package …               # ** TEST SUCCEEDED **, 4 tests,
#   testDeviceKeyRoundTrip skipped (no Keychain in the package host), 0 failures
python3 ios/tools/gen-xcodeproj.py --check                 # xcodeproj up to date
xcodebuild test -project SsaAssistant.xcodeproj …          # ** TEST SUCCEEDED **; 2 UI tests
#   (testAnswersSurviveTermination 101.5 s, testTypedInterviewThenOneExport 145.7 s) and
#   testKeepAwakeTogglesTheIdleTimer, testSessionStoreDeviceKeyRoundTrip and
#   testDeviceKeyIsThisDeviceOnly
node tests/ios-audit.js                                    # ios-audit: all checks passed
```

The Galaxy S22 (`R3CW50LGK6D`) was not attached: `adb devices` printed only
`emulator-5554	device`. None of the phone runs or spot checks above were repeated, and the
`svc power stayon false` undo was not applied. The emulator's screen timeout was not changed;
`ResumeAfterRelaunchUiTest` proves the flag is set by the app rather than by a device setting.

**Revision 1 (review findings), 2026-11-30:** the run's review (verdict REVISE) found the
following. Its revise stage never ran, because every opencode model hit its free-usage limit, so
these fixes were made by hand in the same working tree.
- **The connected suite on ssa35 was flaky.** The reviewer's first full run failed 6/7, on
  `ResumeAfterRelaunchUiTest.a1_leaveMidInterview`, with `IllegalArgumentException: Detected
  multithreaded access to SnapshotStateObserver … currentThread={… name=binder:…}` from
  `AndroidSpeech.finish` ← `onDone`. The implementer's first full run had also failed 6/7, on
  `AppModelsTest`. `AndroidSpeech`'s four `UtteranceProgressListener` callbacks now post
  `finish(id)` to the main looper (`finishOnMain`). The direct `finish` calls in `speak`'s failure
  path and `cancel()` already run on the caller's thread and are unchanged. The bug was
  test-only, since production coroutine scopes send the resume to the main thread, but it made
  the required checks unreliable.
- **`DeviceKeySessionTest` was too weak.** `aDeviceSessionResumesWithoutAPin` and
  `aTypedPinIsIgnoredForADeviceFile` only checked that `ssn` was absent, which passes with no
  answers at all. A shared `assertAnswersBack` now also checks that `first_name` and
  `date_of_birth` come back equal to the golden state's.
- **`src/turn.js` `onBackground` called `audio.releaseMic()` unguarded.** It is now
  `audio.releaseMic?.()`, as in `clearEverything`. No transcript changes.
- **The Galaxy S22 checks were still owed at this point:** `adb devices -l` again listed only
  `emulator-5554`. They were done on 2026-12-01 (see "S22 run" below).

```sh
for f in tests/*.js; do node "$f"; done      # 27 of 28 pass; tests/audio-manifest.js fails only
#                                              on the missing too_long clip (open item above)
node tools/smoke.mjs                         # Smoke test passed.
TZ=UTC node tools/golden/index.mjs           # twice; exit 1 only for the missing clip
node tools/export-schema.mjs                 # twice; `git diff --stat` afterwards listed only
#   AndroidSpeech.kt, DeviceKeySessionTest.kt and src/turn.js: no golden and no tools/schema.json
#   change, so ios/App/SsaResources.SHA256SUMS needed no re-pin
TZ=UTC ./gradlew :core:jvmTest --rerun       # BUILD SUCCESSFUL; 149 tests, 0 failures, 0 skipped
#                                              (DeviceKeySessionTest 6/6)
TZ=UTC ./gradlew :app:assembleDebug          # BUILD SUCCESSFUL
ANDROID_SERIAL=emulator-5554 TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   stopped by the owner at "Tests 4/7 completed. (0 skipped) (0 failed)"; not a pass. Both test
#   APKs were uninstalled and no instrumentation was left on ssa35.
```

Not run in this revision: the second connected run, the S22 block, `:core:iosSimulatorArm64Test`
and the two `xcodebuild` suites. The fix touched no iOS code; `DeviceKeySessionTest` is in
`commonTest`, so it also runs under `:core:iosSimulatorArm64Test`, which was not rerun.

**S22 run (2026-12-01):** the Galaxy S22 (`R3CW50LGK6D`, SM-S901U1, Android 14) was attached.
This was the run's phone block, on the Revision 1 code. Commands from `android/`, with
`adb` = `~/Library/Android/sdk/platform-tools/adb -s R3CW50LGK6D`:

```sh
adb shell svc power stayon false               # exit 0; the earlier `stayon usb` is undone
adb shell settings get system screen_off_timeout   # 30000 (30 s), left unchanged
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:connectedDebugAndroidTest -Pssa.appTestBuildType=debug
#   run 1: 7 tests, 4 failed. AppModelsTest x2 and PdfSpikeReleaseTest passed; all four UI tests
#   failed with "Setup did not appear" / "No compose hierarchies found". The phone had slept
#   during build and install (dumpsys power: mWakefulness=Dozing, isKeyguardShowing=true).
#   Woke it and reran once, as the plan says:
#   run 2: 7 tests, 2 failed, BUILD FAILED in 5m 13s. Passed: AppModelsTest x2,
#   InterviewUiTest (137.9 s), PdfSpikeReleaseTest, ResumeAfterRelaunchUiTest.a1 (143.6 s).
#   InterviewUiTest and a1 ran far past the 30 s timeout, held by FLAG_KEEP_SCREEN_ON.
#   Failed: a2 and TalkHoldUiTest, "No compose hierarchies found". dumpsys power then showed
#   mWakefulness=Dozing, mLastSleepReason=timeout: the phone slept the moment a1 left the
#   interview (see the open item above).
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:installDebug -Pssa.appTestBuildType=debug            # exit 0
ANDROID_SERIAL=R3CW50LGK6D TZ=UTC ./gradlew :app:installDebugAndroidTest -Pssa.appTestBuildType=debug  # exit 0
adb shell pm list instrumentation              # org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   wake + dismiss-keyguard before each am instrument below (isKeyguardShowing=false each time)
adb shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a1_leaveMidInterview' org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test)
adb shell am kill org.ssa.assistant.app        # exit 0
adb shell am force-stop org.ssa.assistant.app  # exit 0
adb shell pidof org.ssa.assistant.app          # prints nothing, exit 1: no process
adb shell run-as org.ssa.assistant.app cat no_backup/ssa-prep.state.v3
#   keys only: v 3, kdf {"name":"device"}, savedAt, iv (16 chars), data (664 chars): encrypted
adb shell am instrument -w -e class 'org.ssa.assistant.app.ResumeAfterRelaunchUiTest#a2_resumeAfterRelaunch' org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test): Resume, no "nothing is being saved" warning, back at the date of birth
adb shell am instrument -w -e class 'org.ssa.assistant.app.TalkHoldUiTest' org.ssa.assistant.app.test/androidx.test.runner.AndroidJUnitRunner
#   OK (1 test)
adb shell am start -n org.ssa.assistant.app/.MainActivity
adb shell dumpsys window windows               # Setup: fl=81812100, no KEEP_SCREEN_ON (0x80)
adb shell input tap 540 1906                   # Resume (bounds from `uiautomator dump`)
adb shell dumpsys window windows               # resumed interview: fl=81812180, KEEP_SCREEN_ON set
adb shell dumpsys power                        # after 45 s untouched: mWakefulness=Awake,
#                                                isKeyguardShowing=false (timeout is 30 s)
adb uninstall org.ssa.assistant.app.test       # Success
adb shell pm clear org.ssa.assistant.app       # Success: the synthetic test session is gone
```

So on the phone every one of the seven tests has passed: five in connected run 2, and a2 and
`TalkHoldUiTest` through `am instrument`. The app is left installed with no data, and the
phone keeps its own 30 s timeout with `stayon` off.

## M2 feedback (a) and (c), 2026-12-05

Run record: `agent-loop-runs/feature-M2-a-c.md`. JS first, then the goldens, then `:core`, then the
phones' Setup control. Nothing is committed.

**What was built.**

- **Three read-back styles (a).** `spoken` (the old confirm on), `screen` (shown and announced to
  the live region, not spoken; `repeat` speaks it), and `off` (the old confirm off). A question with
  `confirm: true` still speaks its read-back in every style. The web Setup has a `Checking each
  answer` fieldset with the three choices; the phones' Setup has the same three radio rows, the
  same order, `spoken` by default. `StartOptions.readback` accepts the style; `confirm` remains the
  fallback for existing callers. `setConfirmEachAnswer` is kept as a wrapper.
- **Short prompts (a).** Loop fields may carry `shortPrompt`; from the second item on it is spoken
  in place of the full prompt. The screen always shows the full prompt; `repeat`, a correction, the
  skipped pass and a withheld re-ask speak the full one. Only `providers`, `tests` and
  `medications` have short prompts in this run.
- **Spell hint (a).** "To spell it yourself, say spell it." is spoken on the first two read-backs
  that carry it in a session, then shown only.
- **Provider reuse (c).** `providers.same_place` is a stored yes/no loop field after `name`,
  asked from the second provider on when an earlier provider has an address or phone. It offers
  the latest earlier provider whose folded name matches, else the latest with an address or phone.
  Yes copies `address` and `phone` as values and skips both questions. They are not links: changing
  provider 1 later leaves provider 2 alone. `same_place` is left out of the PDFs, the Review table
  and "read my answers". `back` over a yes withdraws the copies; over a no it leaves what the user
  typed. A resumed pre-reuse session is not sent back to the question.
- **Parity.** The same changes in `android/core` (`Schema.kt`, `Question.kt`, `Engine.kt`,
  `TurnController.kt`, `forms/Summary.kt`, `TtsHash.kt`), and the golden harnesses read the
  `readback` start option. `tools/measure/` holds the before/after scripts and `README.md`.

**Measurement as printed** (`node tools/spoken-words.mjs ...`; synthetic, scripted, fictional
555-01xx numbers; `three-providers-before.yaml` runs only at `c0dacee7`):

```
three providers before reuse: pass · 50 utterances · 720 words · 3863 characters · 39 user turns
three providers with reuse: pass · 48 utterances · 644 words · 3503 characters · 35 user turns
three providers with reuse, screen read-back: pass · 31 utterances · 514 words · 2820 characters · 35 user turns
three providers without reuse: pass · 56 utterances · 708 words · 3805 characters · 43 user turns
```

The three after runs end with the same answers block (plus `same_place`). These count speech and
user turns, not real-user timing; the read-backs are scripted the same way in every run.

**Commands and results** (each on its own, from the directory shown):

```sh
# repository root
for f in tests/*.js; do node "$f"; done
#   30 files: 29 pass; tests/audio-manifest.js fails only on the 12 clips listed below
node tools/smoke.mjs                          # Smoke test passed.
node tools/spoken-words.mjs tools/measure/three-providers-reuse.yaml \
  tools/measure/three-providers-reuse-screen.yaml tools/measure/three-providers-no-reuse.yaml
#   the three after lines above
TZ=UTC node tools/golden/index.mjs            # twice; exit 1 only for the 12 missing clips;
#                                              the two SHA-256 listings were identical
node tools/export-schema.mjs                  # twice; tools/schema.json stable
node tests/vendor-integrity.js                # vendor-integrity: all checks passed
# android/
TZ=UTC ./gradlew :core:jvmTest                # 162 tests, 0 failures
TZ=UTC ./gradlew :core:compileCommonMainKotlinMetadata   # BUILD SUCCESSFUL
SIMCTL_CHILD_GOLDEN_DIR=$PWD/core/build/ios-test-resources TZ=UTC ./gradlew :core:iosSimulatorArm64Test
#                                              # 143 tests, 0 failures; BUILD SUCCESSFUL
TZ=UTC ./gradlew :app:assembleDebug           # BUILD SUCCESSFUL
./gradlew :ui:assembleSsaCoreDebugXCFramework # BUILD SUCCESSFUL
TZ=UTC ./gradlew :app:compileStagingAndroidTestKotlin    # BUILD SUCCESSFUL
#   (`:app:assembleDebugAndroidTest` does not exist in this AGP layout: "Cannot locate tasks that
#   match ':app:assembleDebugAndroidTest' as task 'assembleDebugAndroidTest' not found")
# repository root
python3 ios/tools/gen-xcodeproj.py --check    # xcodeproj up to date
# ios/App/
xcodebuild test -project SsaAssistant.xcodeproj -scheme SsaAssistant -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath build
#   ** TEST SUCCEEDED **; 2 UI tests, 0 failures
```

The first `:core:jvmTest` run failed only `TtsGoldenTest.theKotlinCorpusIsExactlyWhatWasSynthesized`
(the ten short prompts were "clipped, never spoken by Kotlin"); adding `shortPrompt` to
`TtsHash.collect` made it pass. The first `xcodebuild` run failed in `InterviewUITests`: it still
looked for the removed switch and tapped Start/Resume on stale frames after scrolling. The test now
uses the three radio choices and re-queries the button after the Compose scroll settles; both UI
tests then passed, including `performAccessibilityAudit`.

The `same_place` question needs no UI change: it is an ordinary `yesno` question, so the phone's
interview screen offers the same answer field and Talk it offers every other yes/no question. The
Yes/No buttons appear only while a read-back is open.

**Strings waiting for clips (D-4; `tools/build-audio.mjs` was not run).** The old
"That was too long for me to catch. Please say it in shorter parts." plus the ten short prompts
and the new reuse question:

- `That was too long for me to catch. Please say it in shorter parts.`
- `Name of the provider or facility?`
- `Is this one at the same address and phone number?`
- `And the address?`
- `And the phone number?`
- `First visit, or admission date?`
- `Last visit, or discharge date? You can say still seeing them.`
- `Name of the test?`
- `And the date?`
- `Who ordered it?`
- `Name of the medication?`
- `Who prescribed it?`

**Machine-made French and Lingala (D-5).** 16 entries in each catalogue: the ten short prompts,
the `same_place` prompt, `Earlier you gave {name}: {details}.`, `Checking each answer`,
`Show each answer on screen and wait for me to confirm it, without reading it aloud`,
`Don't stop to check each answer`, and the new `confirm.help` paragraph. Both catalogues still
say `reviewedByNativeSpeaker: false`.

**Not run.** The by-hand web checks in Step 5 (choosing the screen style, adding three providers,
reading the downloaded SSA-64-110, recording the result) were not done; the scripted scenarios and
the web suite cover the same behaviour, but a person has not looked at it. No phone or emulator
instrumentation ran (`connectedDebugAndroidTest` and a real device are not required by the plan):
the Android UI test source was compiled only. The Galaxy S22 was not used. `tools/build-audio.mjs`
was not run, so the 12 strings above are read by the on-device voice.
