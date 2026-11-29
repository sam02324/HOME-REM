package com.home.rem.jarvis

import java.util.Locale

internal enum class TvRequest {
    Wake, Standby, Connection, Setup, PairingHelp, WakeHelp;

    companion object {
        private val spaces = Regex("\\s+")
        private val tvTerms = Regex("\\b(tv|television|vu|screen|picture|remote|wi[ -]?fi|network|ip|mac|pair|pairing|standby|clap|claps|power)\\b")
        private val indirectPower = Regex("\\b(turn|switch|wake|shut|put) it\\b")
        private val nonAction = Regex(
            "^(how (do|can|to|does)|what happens|why|is|did|will)\\b|\\b(do not|don't|never|unless|volume)\\b"
        )
        private val manualAction = Regex("^(?:(?:can|could|would) you )?(open|launch|play|change (the )?(input|channel|volume))\\b")
        private val addressHelp = Regex("^(where|how|what)\\b.*\\b((ip|mac) address|(tv|television|vu).*\\b(ip|mac))\\b")

        fun normalize(message: String): String =
            message.lowercase(Locale.ROOT).trim().trimEnd('.', '!', '?').trimEnd().replace('’', '\'').replace(spaces, " ")

        private fun requestWords(message: String) = message.removePrefix("jarvis, ").removePrefix("please ").removeSuffix(" please")

        fun direct(message: String): TvRequest? = when (requestWords(message)) {
            "wake tv", "wake the tv", "turn on the tv", "turn on tv", "turn it on", "tv on",
            "turn the tv on", "switch the tv on", "power on the tv" -> Wake
            "turn off the tv", "turn off tv", "turn the tv off", "turn it off", "tv off",
            "standby", "switch the tv off", "power off the tv" -> Standby
            "check tv", "check connection", "is the tv connected", "is it working", "can you control my tv" -> Connection
            "set up tv", "set up the tv", "how do i set up the tv", "tv setup" -> Setup
            "help me pair the tv", "how do i pair the tv", "where is the pairing code" -> PairingHelp
            "why won't it wake", "why won't the tv wake", "why is the screen still dark" -> WakeHelp
            else -> if (addressHelp.containsMatchIn(message)) Setup else null
        }

        fun impliedPower(message: String): TvRequest? = when (requestWords(message)) {
            "let's watch tv", "i want to watch tv", "i want to watch tv now", "time to watch tv" -> Wake
            else -> null
        }

        fun concernsTv(message: String): Boolean =
            tvTerms.containsMatchIn(message) || indirectPower.containsMatchIn(message)

        fun needsManualRemote(message: String): Boolean = manualAction.containsMatchIn(requestWords(message))

        fun canSuggestPower(message: String): Boolean = !nonAction.containsMatchIn(message)

        fun interpreted(code: String): TvRequest? = when (code.trim()) {
            "W" -> Wake
            "S" -> Standby
            "C" -> Connection
            "U" -> Setup
            "P" -> PairingHelp
            "N" -> WakeHelp
            else -> null
        }
    }
}
