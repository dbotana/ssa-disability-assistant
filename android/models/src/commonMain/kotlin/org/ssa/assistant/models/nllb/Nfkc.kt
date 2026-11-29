package org.ssa.assistant.models.nllb

/** Unicode NFKC, as JavaScript `String.normalize('NFKC')` does for NLLB's Precompiled normalizer. */
expect fun nfkc(text: String): String
