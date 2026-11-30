package org.ssa.assistant.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.ssa.assistant.core.CivilDate
import org.ssa.assistant.core.app.DocumentFillService
import org.ssa.assistant.core.model.Transcriber
import org.ssa.assistant.core.pdf.FormDocument
import org.ssa.assistant.core.store.FileStore
import org.ssa.assistant.core.turn.TurnController
import org.ssa.assistant.models.onnx.openOnnxSession
import org.ssa.assistant.models.whisper.WhisperConfig
import org.ssa.assistant.models.whisper.WhisperFeatures
import org.ssa.assistant.models.whisper.WhisperTokenizer
import org.ssa.assistant.models.whisper.WhisperTranscriber
import org.ssa.assistant.pdf.AcroFormWriter
import org.ssa.assistant.pdf.AddendumRenderer
import org.ssa.assistant.pdf.PdfThread
import org.ssa.assistant.pdf.TemplateLoader

/**
 * The session file in `noBackupFilesDir` (mirror plan, Step 5: "Session file
 * and pack: noBackupFilesDir"): private to the app, never backed up (the
 * manifest also turns backup off). `SessionStore` writes only ciphertext here.
 */
class NoBackupFileStore(private val dir: File) : FileStore {
    override fun read(name: String): String? {
        val file = File(dir, name)
        return if (file.isFile) file.readText() else null
    }

    /** Replaces the file whole, or leaves the old one: write beside it, then rename over it. */
    override fun write(name: String, text: String) {
        val target = File(dir, name)
        val temp = File(dir, "$name.tmp")
        temp.writeText(text)
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IOException("could not replace $name")
        }
    }

    override fun delete(name: String) {
        File(dir, name).delete()
        File(dir, "$name.tmp").delete()
    }
}

/**
 * `TurnController.TimersPort` on the main looper. The controller's idle lock
 * and hands-free pause are its only users, as on iOS (`IosTimers`).
 */
class AndroidTimers(private val scope: CoroutineScope) : TurnController.TimersPort {
    private val handler = Handler(Looper.getMainLooper())
    private val pending = HashMap<String, Runnable>()
    private var next = 1

    override fun setTimeout(fn: suspend () -> Unit, ms: Long): String {
        val id = "android-${next++}"
        val task = Runnable {
            pending.remove(id)
            scope.launch { fn() }
        }
        pending[id] = task
        handler.postDelayed(task, maxOf(0L, ms))
        return id
    }

    override fun clearTimeout(id: String?) {
        pending.remove(id ?: return)?.let { handler.removeCallbacks(it) }
    }

    fun cancelAll() {
        for (task in pending.values) handler.removeCallbacks(task)
        pending.clear()
    }
}

/** The device's local calendar date at [epochMs], with the zone's offset at that instant. */
fun localDateAt(epochMs: Long): CivilDate =
    CivilDate.ofEpochMillis(epochMs, TimeZone.getDefault().getOffset(epochMs).toLong())

/**
 * The PdfBox writer behind `ExportJob` (M1a's `FormFiller`, without its own
 * self-check: `ExportJob` runs `PdfSelfCheck` on the bytes, with
 * `PdfBoxPdfReadPort`). Everything runs on the PDF thread, in memory; no
 * file with an answer in it is written.
 */
class PdfBoxDocumentFill : DocumentFillService {
    override suspend fun fill(template: ByteArray, document: FormDocument, title: String, creator: String): ByteArray =
        PdfThread.async {
            TemplateLoader.open(template).use { doc ->
                val missing = AcroFormWriter.apply(doc, document)
                // A planned field the template lacks is a defect, never a gap
                // to export around. The message names fields, not answers.
                if (missing.isNotEmpty()) throw IllegalStateException("${missing.size} planned field(s) are not in the template")
                AddendumRenderer.render(doc, document.addendum)
                doc.documentInformation.title = title
                doc.documentInformation.creator = creator
                ByteArrayOutputStream(template.size * 2).also { doc.save(it) }.toByteArray()
            }
        }
}

/**
 * The pinned Whisper base.en model. The build verifies it against its
 * `SHA256SUMS` and puts it in the APK's assets (`copy<Variant>WhisperModel`);
 * ONNX Runtime opens a model from a file path, so [install] copies it to
 * `noBackupFilesDir` and checks every file against the same pins before it is
 * used, on every launch. A file that does not match is copied again; one that
 * still does not match is refused.
 */
object WhisperAssets {
    private const val DIR = "whisper-base.en"
    private val PIN = Regex("^([0-9a-f]{64})\\s+\\*?(\\S+)$")

    fun install(context: Context): File {
        val assets = context.assets
        val out = File(context.noBackupFilesDir, DIR)
        val pins = assets.open("$DIR/SHA256SUMS").use { it.readBytes() }.decodeToString()
            .lineSequence()
            .mapNotNull { PIN.matchEntire(it.trim()) }
            .associate { it.groupValues[2] to it.groupValues[1] }
        check(pins.isNotEmpty()) { "the Whisper model's SHA256SUMS pins nothing" }
        for ((name, want) in pins) {
            require(!name.startsWith("/") && name.split('/').none { it.isEmpty() || it == ".." }) {
                "the Whisper model pins a path outside its folder"
            }
            val target = File(out, name)
            if (target.isFile && sha256(target) == want) continue
            target.parentFile?.mkdirs()
            val temp = File(target.path + ".tmp")
            assets.open("$DIR/$name").use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
            if (sha256(temp) != want) {
                temp.delete()
                throw IllegalStateException("$name does not match its pin")
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                throw IOException("could not install $name")
            }
        }
        return out
    }

    /** The transcriber, as `IosBridge.buildWhisper` builds it. Call off the main thread. */
    fun transcriber(context: Context): Transcriber {
        val dir = install(context)
        fun text(name: String) = File(dir, name).readText()
        val encoder = openOnnxSession(File(dir, "onnx/encoder_model_quantized.onnx").path)
        val decoder = openOnnxSession(File(dir, "onnx/decoder_model_merged_quantized.onnx").path)
        val tokenizer = WhisperTokenizer.fromJson(text("tokenizer.json"), text("tokenizer_config.json"))
        val config = WhisperConfig.fromJson(text("config.json"), text("generation_config.json"))
        val features = WhisperFeatures.fromJson(text("preprocessor_config.json"))
        return WhisperTranscriber(encoder, decoder, tokenizer, config, features)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
