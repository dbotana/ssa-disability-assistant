package org.ssa.assistant.ui

/**
 * The few labels that name something only one platform has. Each is an English
 * source string, translated like the other labels.
 */

/**
 * The Export screen's warning that saving to the platform's cloud drive
 * uploads the file (plan, Privacy on iOS: "saving to iCloud Drive uploads the
 * file to Apple").
 */
internal expect fun cloudSaveWarning(): String

/** The Talk button's spoken name, which names the platform's screen reader. */
internal expect fun talkButtonDescription(): String
