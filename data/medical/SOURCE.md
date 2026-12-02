# Medical terms: where they come from and their licence

`terms.tsv` holds the generic medicine names, common conditions and common
allergens the interview uses to *offer* a correction after transcription (see
`src/medical.js` and TODO.md, "medical terms and medicine names").

## Source

Compiled for this repository on 2026-12-01. Every term is a nonproprietary
(generic/INN/USAN) drug name, a plain-English condition name, or a plain-English
allergen name, written out by hand for this list.

- No third-party word list or database was copied.
- No brand names, combination products, salts or doses.
- English only.

## Licence

Licence: written for this repository; no third-party list was copied. It is
distributed under the same licence as the rest of this repository.

## Candidate source for a later, larger list

RxNorm and RxTerms (US National Library of Medicine) are the obvious candidate
for a larger generic-name list. Their terms were **not** used here and their
licence was **not** checked in this run (2026-12-01). A term from a source whose
licence is not verified is not shipped: before adding RxNorm or any other list,
record its licence in this file and re-pin `SHA256SUMS`.

## Pins and the generated module

`terms.tsv` and this file are pinned in `SHA256SUMS` (checked by
`tests/vendor-integrity.js`). The web app imports `src/medical-terms.js`, which
`tools/build-medical-terms.mjs` generates from `terms.tsv`; the test also checks
that the generated module is exactly what the generator would write. The list
reaches the Kotlin port inside `tools/schema.json` (`medicalTerms`).

To change the list: edit `terms.tsv`, run `node tools/build-medical-terms.mjs`,
regenerate the goldens and `tools/schema.json`, and re-run `shasum -a 256
terms.tsv SOURCE.md > SHA256SUMS` from this directory.
