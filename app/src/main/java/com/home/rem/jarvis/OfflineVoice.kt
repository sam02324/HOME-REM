package com.home.rem.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

internal class VoiceStartupException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class OfflineVoice private constructor(
    private val model: Model,
    private val recognizer: Recognizer,
    private val trigger: VoiceTrigger,
    private val phrases: Set<String>,
) : Closeable {
    fun reset() = recognizer.reset()

    fun accept(samples: ShortArray): String? {
        if (!recognizer.acceptWaveForm(samples, samples.size)) return null
        val result = JSONObject(recognizer.result)
        val words = result.optJSONArray("result") ?: return null
        val phrase = result.optString("text")
        if (phrase !in phrases) return null
        val prefix = trigger.prefix(phrase) ?: return null
        val prefixWords = prefix.count { it == ' ' } + 1
        val firstWakeWord = if (prefix.startsWith("hey ") && prefixWords > 1) 1 else 0
        if (words.length() <= prefixWords) return null
        fun confidence(index: Int) =
            words.optJSONObject(index)?.optDouble("conf", 0.0) ?: 0.0
        val clearWakePhrase = (firstWakeWord until prefixWords).all { confidence(it) >= 0.70 }
        val commandConfidence = (prefixWords until words.length()).map(::confidence).average()
        return trigger.command(phrase).takeIf { clearWakePhrase && commandConfidence >= 0.62 }
    }

    override fun close() {
        try { recognizer.close() } finally { model.close() }
    }

    companion object {
        private const val PREFIX = "vosk-model-small-en-us-0.15/"
        private const val CACHE = "jarvis-voice-en-015"
        private const val MIN_FREE_BYTES = 76_000_000L
        private val requiredFiles = mapOf(
            "am/final.mdl" to 15_962_575L,
            "graph/HCLr.fst" to 22_416_994L,
            "graph/Gr.fst" to 24_013_795L,
            "ivector/final.ie" to 8_288_887L,
            "conf/model.conf" to 290L,
        )

        fun open(context: Context, trigger: VoiceTrigger, appCommands: Set<String>): OfflineVoice {
            val model = openModel(context)
            try {
                val phrases = trigger.phrases(TvRequest.voiceCommands + appCommands + "test voice")
                val grammar = JSONArray(phrases.toList() + "[unk]").toString()
                val recognizer = Recognizer(model, 16_000f, grammar)
                try {
                    recognizer.setWords(true)
                    return OfflineVoice(model, recognizer, trigger, phrases)
                } catch (error: Throwable) {
                    runCatching { recognizer.close() }
                    throw error
                }
            } catch (error: IOException) {
                runCatching { model.close() }
                throw VoiceStartupException("Offline voice couldn’t start the recognizer. Tap Pause and Listen to try again.", error)
            } catch (error: Throwable) {
                runCatching { model.close() }
                throw error
            }
        }

        @Synchronized
        private fun openModel(context: Context): Model {
            val destination = context.noBackupFilesDir
            val root = File(destination, CACHE)
            if (File(root, ".ready").isFile && hasModelFiles(root)) {
                try {
                    return Model(root.absolutePath)
                } catch (_: IOException) {
                    // Repair an unusable cache from the APK once.
                }
            }
            extractModel(context, destination, root)
            return try {
                Model(root.absolutePath)
            } catch (error: IOException) {
                throw VoiceStartupException("Offline voice couldn’t load its speech model after repair.", error)
            }
        }

        private fun hasModelFiles(root: File) = requiredFiles.all { (path, size) -> File(root, path).length() == size }

        private fun extractModel(context: Context, destination: File, root: File) {
            val pending = File(destination, "$CACHE.extracting")
            try {
                check(root.deleteRecursively() && pending.deleteRecursively()) { "Could not clear the voice cache" }
                val space = destination.usableSpace
                if (space < MIN_FREE_BYTES) {
                    throw VoiceStartupException("Offline voice needs about 80 MB of free phone storage. Free some space, then tap Pause and Listen.")
                }
                check(pending.mkdirs()) { "Could not create the voice cache" }
                val prefix = pending.canonicalPath + File.separator
                ZipInputStream(context.assets.open("jarvis-en.zip").buffered()).use { archive ->
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val entry = archive.nextEntry ?: break
                        if (!entry.isDirectory && entry.name.startsWith(PREFIX)) {
                            val file = File(pending, entry.name.removePrefix(PREFIX)).canonicalFile
                            check(file.path.startsWith(prefix)) { "Invalid voice model entry" }
                            file.parentFile?.mkdirs()
                            file.outputStream().buffered().use { archive.copyTo(it) }
                        }
                        archive.closeEntry()
                    }
                }
                check(hasModelFiles(pending)) { "Voice model is incomplete" }
                File(pending, ".ready").writeText("015")
                check(pending.renameTo(root)) { "Could not activate the voice cache" }
            } catch (error: IOException) {
                if (error is VoiceStartupException) throw error
                throw VoiceStartupException("Offline voice couldn’t prepare its speech files. Check free storage, then try Listen again.", error)
            } catch (error: IllegalStateException) {
                throw VoiceStartupException("Offline voice couldn’t prepare its speech files. Check free storage, then try Listen again.", error)
            } finally {
                pending.deleteRecursively()
            }
        }
    }
}
