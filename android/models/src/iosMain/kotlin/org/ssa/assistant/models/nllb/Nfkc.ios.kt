package org.ssa.assistant.models.nllb

import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCompatibilityMapping

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun nfkc(text: String): String =
    (text as NSString).precomposedStringWithCompatibilityMapping
