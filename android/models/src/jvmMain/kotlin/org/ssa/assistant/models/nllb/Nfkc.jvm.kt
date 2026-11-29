package org.ssa.assistant.models.nllb

actual fun nfkc(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
