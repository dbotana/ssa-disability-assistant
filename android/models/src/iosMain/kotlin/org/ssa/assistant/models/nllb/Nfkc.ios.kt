package org.ssa.assistant.models.nllb

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.precomposedStringWithCanonicalMapping

/**
 * NFKC as NFC(NFKD(text)), which is how Unicode defines it. Foundation's own NFKC,
 * `precomposedStringWithCompatibilityMapping`, leaves a compatibility voiced mark decomposed:
 * it returns U+30AB U+3099 for "ｶﾞ" (U+FF76 U+FF9E), where NFKC gives U+30AC. Checked against
 * JavaScript's `normalize('NFKC')` for every code point and for kana and jamo pairs (Run 10).
 */
@Suppress("CAST_NEVER_SUCCEEDS")
actual fun nfkc(text: String): String =
    ((text as NSString).decomposedStringWithCompatibilityMapping as NSString)
        .precomposedStringWithCanonicalMapping
