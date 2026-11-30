package com.home.rem.jarvis

import android.content.Context
import java.util.Locale

@ConsistentCopyVisibility
internal data class VoiceTrigger private constructor(val spoken: String) {
    private val prefixes = if (spoken.startsWith("hey ")) listOf(spoken) else listOf("hey $spoken", spoken)
    val display: String get() = spoken.replaceFirstChar { it.uppercaseChar() }

    fun phrases(commands: Collection<String>): Set<String> =
        prefixes.flatMap { prefix -> commands.map { "$prefix $it" } }.toSet()

    fun prefix(phrase: String): String? = prefixes.firstOrNull { phrase.startsWith("$it ") }

    fun command(phrase: String): String? = prefix(phrase)?.let { phrase.substring(it.length + 1) }

    fun unknownWords(context: Context): List<String> {
        val missing = spoken.split(' ').toMutableSet()
        context.assets.open("jarvis-voice-words.txt").bufferedReader().use { input ->
            while (missing.isNotEmpty()) missing.remove(input.readLine() ?: break)
        }
        return missing.toList()
    }

    companion object {
        val Default = VoiceTrigger("jarvis")
        const val MaxLength = 64
        private val whitespace = Regex("\\s+")
        private val words = Regex("[a-z]+(?:['-][a-z]+)*(?: [a-z]+(?:['-][a-z]+)*)*")

        fun parse(text: String): VoiceTrigger? {
            val normalized = text.lowercase(Locale.ROOT).trim().replace('’', '\'').replace(whitespace, " ")
            return normalized.takeIf { it.length <= MaxLength && words.matches(it) }?.let(::VoiceTrigger)
        }
    }
}
