package org.ssa.assistant.ui

import androidx.compose.ui.text.input.PlatformImeOptions

/**
 * Android uses `KeyboardOptions` alone. It cannot ask the keyboard for no
 * personalized learning (`IME_FLAG_NO_PERSONALIZED_LEARNING`); that is still
 * open for the Android app (mirror plan, Privacy).
 */
internal actual fun answerKeyboardOptions(): PlatformImeOptions? = null
