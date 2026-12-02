package org.ssa.assistant.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import org.ssa.assistant.ui.UiRoot

/**
 * The single activity. It hosts the shared Compose Multiplatform screens
 * (`:ui`'s [UiRoot]: Setup, Interview, Review, Export) over [ShellViewModel],
 * and does only what needs an activity: the microphone permission, the Save
 * dialog, accessibility announcements ([ShellHost]), the system Back callback,
 * and the screen-on flag while an interview is open.
 *
 * Privacy: FLAG_SECURE, and no screenshot in Recents.
 */
class MainActivity : ComponentActivity() {

    private val shell: ShellViewModel by viewModels()

    private val microphone: ActivityResultLauncher<String> = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // A hands-free capture waiting on this dialog starts listening, or the
        // turn says the microphone is unavailable; either way "Press Talk" would
        // be wrong, so the announcement is only for a Talk press.
        if (!shell.microphoneAnswered(granted)) {
            val text = if (granted) "Microphone allowed. Press Talk to answer." else
                "Without the microphone, you can answer by typing or tapping."
            host.announce(text)
        }
    }

    private val saver: ActivityResultLauncher<String> = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        // "wt": replace the file the user picked, never append to it.
        val output = uri?.let {
            try {
                contentResolver.openOutputStream(it, "wt")
            } catch (e: Exception) {
                null
            }
        }
        shell.finishSave(output)
    }

    private val host: ShellHost = object : ShellHost {
        override fun requestMicrophone() = microphone.launch(android.Manifest.permission.RECORD_AUDIO)
        override fun saveDocument(fileName: String) = saver.launch(fileName)
        override fun announce(text: String) {
            window?.decorView?.announceForAccessibility(text)
        }
        override fun setKeepScreenOn(on: Boolean) {
            if (on) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Added in API 33 (Tiramisu). FLAG_SECURE already blanks the recents
        // thumbnail; this stops the system taking one at all.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        shell.host = host
        // Back reaches the dispatcher on targetSdk 35 without opting into the
        // predictive-back animation. Setup's Back is the system's own.
        val back = onBackPressedDispatcher.addCallback(this) { shell.requestBack() }
        setContent {
            UiRoot(
                shell.controller, shell,
                onExit = {
                    // Setup's Back is the system's own: on Android 12+ that moves
                    // the task back.
                    back.isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    back.isEnabled = true
                },
                onQuit = { finish() },
            )
        }
    }

    // `onStop` also fires for the SAF Save picker and other full-screen
    // activities. `onForeground` re-reads only after BACKGROUND_READ_MS, so a
    // brief trip to the picker says nothing.
    override fun onStart() {
        super.onStart()
        shell.appForegrounded()
    }

    override fun onStop() {
        shell.appBackgrounded()
        super.onStop()
    }

    override fun onDestroy() {
        if (shell.host === host) shell.host = null
        super.onDestroy()
    }
}
