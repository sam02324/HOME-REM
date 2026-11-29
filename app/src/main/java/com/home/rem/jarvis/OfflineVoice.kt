package com.home.rem.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.File
import java.util.zip.ZipInputStream

internal enum class VoiceCommand { Wake, Standby }

internal class OfflineVoice private constructor(private val model: Model, private val recognizer: Recognizer) : Closeable {
    fun reset() = recognizer.reset()

    fun accept(samples: ShortArray): VoiceCommand? {
        if (!recognizer.acceptWaveForm(samples, samples.size)) return null
        val result = JSONObject(recognizer.result)
        val words = result.optJSONArray("result") ?: return null
        if (words.length() < 3 || (0 until words.length()).any { index ->
                words.optJSONObject(index)?.optDouble("conf", 0.0)?.let { it < 0.72 } ?: true
            }) return null
        return phrases[result.optString("text")]
    }

    override fun close() {
        try { recognizer.close() } finally { model.close() }
    }

    companion object {
        private const val PREFIX = "vosk-model-small-en-us-0.15/"
        private val phrases = buildMap {
            for (name in listOf("tv", "t v", "television")) {
                put("jarvis turn on the $name", VoiceCommand.Wake)
                put("jarvis turn off the $name", VoiceCommand.Standby)
                put("jarvis turn the $name on", VoiceCommand.Wake)
                put("jarvis turn the $name off", VoiceCommand.Standby)
            }
        }

        fun open(context: Context): OfflineVoice {
            val model = Model(prepareModel(context).absolutePath)
            try {
                val grammar = JSONArray(phrases.keys.toList() + "[unk]").toString()
                return OfflineVoice(model, Recognizer(model, 16_000f, grammar).apply { setWords(true) })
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
