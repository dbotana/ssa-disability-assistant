# FLORES-200 test sentences (Lingala → English)

The fixed inputs for the NLLB spike (mirror plan, Run 10): 20 Lingala sentences and their English
references from the FLORES-200 `devtest` split. The files hold one sentence per line, UTF-8, LF
line endings, in the order below. Line *k* of the English file translates line *k* of the Lingala
file.

| File | Lines | SHA-256 |
|---|---|---|
| `lin_Latn.health20.txt` | 20 | see `SHA256SUMS` |
| `eng_Latn.health20.txt` | 20 | see `SHA256SUMS` |

## Source

- Archive: `https://dl.fbaipublicfiles.com/nllb/flores200_dataset.tar.gz`, 25,585,843 bytes,
  SHA-256 `b8b0b76783024b85797e5cc75064eb83fc5288b41e9654dabc7be6ae944011f6`, downloaded
  2026-11-29. The archive has no published checksum, so this pin rests on that download.
- Inside it:
  - `devtest/lin_Latn.devtest`: SHA-256 `b8f3dc8955b311f25ddc8fb072efab12089ef75c98050fb338349adfb8594aa9`, 1,012 lines;
  - `devtest/eng_Latn.devtest`: SHA-256 `612e9fbe87997617c0fa8fa8929654a4f49b728d96738112c2b86ef6a1d78d88`, 1,012 lines;
  - `metadata_devtest.tsv`: SHA-256 `8edac47f861fcf6b54dad2068c10ba8f741da8b8676861c6bc27fcd9f5483b36`.

## Selection rule

These are the first 20 `devtest` sentences whose `topic` column in `metadata_devtest.tsv` matches
`/health|disease|medic|illness|hospital|disab|drug/i`, in file order. 32 sentences match. The
chosen ones are `devtest` lines (1-based):

```
1 2 3 11 12 13 98 99 100 101 102 113 114 115 116 117 131 132 151 152
```

They come from Wikinews articles about diabetes research, Ebola treatment, drug-resistant
tuberculosis, encephalitis, women's health and an outbreak in Angola. They are news prose, not
form answers. Sentences that read like the forms' answers would test this app more closely, but
nobody can check Lingala written for it yet except the one volunteer (plan, D14).

FLORES-200 is held out from NLLB-200's training data: it is the benchmark the NLLB paper reports
on.

## Licence and attribution

FLORES-200 is licensed under the Creative Commons Attribution-ShareAlike 4.0 International
licence (CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/). The two `.txt` files
here are unmodified lines from it, and they stay under CC BY-SA 4.0. Any golden that copies their
text is under the same licence.

Cite:

- NLLB Team et al., "No Language Left Behind: Scaling Human-Centered Machine Translation",
  arXiv:2207.04672, 2022.
- Naman Goyal et al., "The Flores-101 Evaluation Benchmark for Low-Resource and Multilingual
  Machine Translation", Transactions of the ACL 10 (2022).
