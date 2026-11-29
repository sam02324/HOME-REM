package com.home.rem.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.File
import java.util.zip.ZipInputStream

internal class OfflineVoice private constructor(
    private val model: Model,
    private val recognizer: Recognizer,
    private val phrases: Set<String>,
) : Closeable {
    fun reset() = recognizer.reset()

    fun accept(samples: ShortArray): String? {
        if (!recognizer.acceptWaveForm(samples, samples.size)) return null
        val result = JSONObject(recognizer.result)
        val words = result.optJSONArray("result") ?: return null
        val phrase = result.optString("text")
        if (words.length() < 3 || phrase !in phrases) return null
        val wakeIndex = if (phrase.startsWith("hey ")) 1 else 0
        val wakeConfidence = words.optJSONObject(wakeIndex)?.optDouble("conf", 0.0) ?: 0.0
        val commandConfidence = (wakeIndex + 1 until words.length()).map { index ->
            words.optJSONObject(index)?.optDouble("conf", 0.0) ?: 0.0
        }.average()
        return phrase.takeIf { wakeConfidence >= 0.70 && commandConfidence >= 0.62 }
    }

    override fun close() {
        try { recognizer.close() } finally { model.close() }
    }

    companion object {
        private const val PREFIX = "vosk-model-small-en-us-0.15/"
        fun open(context: Context, appPhrases: Set<String>): OfflineVoice {
            val model = Model(prepareModel(context).absolutePath)
            try {
                val phrases = TvRequest.voicePhrases + appPhrases + appPhrases.map { "hey $it" }
                val grammar = JSONArray(phrases.toList() + "[unk]").toString()
                return OfflineVoice(model, Recognizer(model, 16_000f, grammar).apply { setWords(true) }, phrases)
            } catch (error: Exception) {
                model.close()
                throw error
            }
        }

        @Synchronized
        private fun prepareModel(context: Context): File {
            val root = File(context.noBackupFilesDir, "jarvis-voice-en-015")
            val ready = File(root, ".ready")
            if (ready.isFile) return root
            root.mkdirs()
            val prefix = root.canonicalPath + File.separator
            ZipInputStream(context.assets.open("jarvis-en.zip").buffered()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.startsWith(PREFIX)) {
                        val file = File(root, entry.name.removePrefix(PREFIX)).canonicalFile
                        check(file.path.startsWith(prefix)) { "Invalid voice model entry" }
                        file.parentFile?.mkdirs()
                        file.outputStream().buffered().use { archive.copyTo(it) }
                    }
                    archive.closeEntry()
                }
            }
            check(File(root, "am/final.mdl").isFile) { "Voice model is incomplete" }
            ready.writeText("015")
            return root
        }
    }
}
