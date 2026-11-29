package com.home.rem.jarvis

import java.util.Locale

internal enum class TvLanguageDomain(val rules: String, private val codes: String) {
    Playback(
        "A=pause the current video, R=resume it, X=other. " +
            "Examples: Hold the movie here -> A. Keep the movie going -> R.",
        "AR",
    ),
    Sound("L=raise the volume, Q=lower the volume, M=toggle mute, X=other.", "LQM"),
    App("F=open Netflix, Y=open YouTube, V=open Prime Video, X=other.", "FYV"),
    General("W=power on, S=power off, C=check connection, U=setup, P=pairing, N=wake problem, X=other.", "WSCUPN");

    fun parse(code: String): TvRequest? =
        code.trim().singleOrNull()?.takeIf { it in codes }?.let { TvRequest.interpreted(it.toString()) }
}

internal enum class TvRequest(val remoteAction: TvRemoteAction? = null) {
    Wake, Standby(TvRemoteAction.Key.Standby), Connection, Setup, PairingHelp, WakeHelp,
    Pause(TvRemoteAction.Key.Pause), Play(TvRemoteAction.Key.Play),
    VolumeUp(TvRemoteAction.Key.VolumeUp), VolumeDown(TvRemoteAction.Key.VolumeDown), Mute(TvRemoteAction.Key.Mute),
    Home(TvRemoteAction.Key.Home), Back(TvRemoteAction.Key.Back), Up(TvRemoteAction.Key.Up),
    Down(TvRemoteAction.Key.Down), Left(TvRemoteAction.Key.Left), Right(TvRemoteAction.Key.Right),
    Select(TvRemoteAction.Key.Select),
    Netflix(TvRemoteAction.Launch.Netflix), YouTube(TvRemoteAction.Launch.YouTube), PrimeVideo(TvRemoteAction.Launch.PrimeVideo);

    companion object {
        private val spaces = Regex("\\s+")
        private val tvTerms = Regex("\\b(tv|television|vu|screen|picture|remote|wi[ -]?fi|network|ip|mac|pair|pairing|standby|clap|claps|power|pause|resume|movie|show|playback|sound|volume|mute|netflix|you ?tube|prime video)\\b")
        private val indirectPower = Regex("\\b(turn|switch|wake|shut|put) it\\b")
        private val playback = Regex("\\b(pause|resume|playback|playing|hold|freeze|continue)\\b")
        private val sound = Regex("\\b(volume|sound|mute|louder|quieter)\\b")
        private val apps = Regex("\\b(netflix|you ?tube|prime video)\\b")
        private val nonAction = Regex(
            "^(how (do|can|to|does)|what|where|why|is|did|will)\\b|\\b(do not|don't|never|unless)\\b"
        )
        private val addressHelp = Regex("^(where|how|what)\\b.*\\b((ip|mac) address|(tv|television|vu).*\\b(ip|mac))\\b")
        private val appLaunch = Regex(
            "^(?:(?:turn on|wake) (?:the )?tv and )?(?:open|launch|start|put on) (netflix|you ?tube|(?:amazon )?prime video)(?: (?:on (?:the |my )?tv|on the television))?$"
        )
        private val signedVoice = buildMap {
            for (name in listOf("tv", "t v", "television")) {
                put("jarvis turn on the $name", Wake)
                put("jarvis turn off the $name", Standby)
                put("jarvis turn the $name on", Wake)
                put("jarvis turn the $name off", Standby)
                put("jarvis pause the $name", Pause)
                put("jarvis mute the $name", Mute)
            }
            val requests = mapOf(
                "test voice" to Connection,
                "turn on tv" to Wake, "turn off tv" to Standby, "pause tv" to Pause,
                "switch on the tv" to Wake, "switch off the tv" to Standby,
                "switch the tv on" to Wake, "switch the tv off" to Standby,
                "pause playback" to Pause, "pause the show" to Pause, "pause the video" to Pause,
                "resume playback" to Play, "resume the video" to Play, "play the video" to Play,
                "volume up" to VolumeUp, "turn it up" to VolumeUp, "raise the volume" to VolumeUp,
                "volume down" to VolumeDown, "turn it down" to VolumeDown, "lower the volume" to VolumeDown,
                "toggle mute" to Mute, "go home" to Home, "go back" to Back,
                "move up" to Up, "move down" to Down, "move left" to Left, "move right" to Right, "press select" to Select,
                "open netflix" to Netflix, "launch netflix" to Netflix, "put on netflix" to Netflix,
                "open youtube" to YouTube, "open you tube" to YouTube, "open prime video" to PrimeVideo,
            )
            requests.forEach { (phrase, request) -> put("jarvis $phrase", request) }
            toMap().forEach { (phrase, request) -> put("hey $phrase", request) }
        }

        val voicePhrases: Set<String> get() = signedVoice.keys

        fun spoken(phrase: String): TvRequest? = signedVoice[phrase]

        fun normalize(message: String): String =
            message.lowercase(Locale.ROOT).trim().trimEnd('.', '!', '?').trimEnd().replace('’', '\'').replace(spaces, " ")

        fun requestWords(message: String) = message.removePrefix("jarvis, ").removePrefix("jarvis ")
            .removePrefix("please ").removePrefix("can you ").removePrefix("could you ").removePrefix("would you ")
            .removePrefix("please ").removeSuffix(" please")

        fun direct(message: String): TvRequest? = when (requestWords(message)) {
            "wake tv", "wake the tv", "turn on the tv", "turn on tv", "turn it on", "tv on",
            "turn the tv on", "switch the tv on", "power on the tv" -> Wake
            "turn off the tv", "turn off tv", "turn the tv off", "turn it off", "tv off",
            "standby", "switch the tv off", "power off the tv" -> Standby
            "check tv", "check connection", "is the tv connected", "is it working", "can you control my tv" -> Connection
            "set up tv", "set up the tv", "how do i set up the tv", "tv setup" -> Setup
            "help me pair the tv", "how do i pair the tv", "where is the pairing code" -> PairingHelp
            "why won't it wake", "why won't the tv wake", "why is the screen still dark" -> WakeHelp
            "pause", "pause playback", "pause the tv", "pause the show", "pause the video", "pause the movie", "pause it" -> Pause
            "play", "resume", "resume playback", "resume the tv", "resume the video", "play the video", "keep playing", "resume it" -> Play
            "volume up", "raise the volume", "turn up the volume", "turn it up", "louder" -> VolumeUp
            "volume down", "lower the volume", "turn down the volume", "turn it down", "quieter" -> VolumeDown
            "toggle mute", "mute", "mute the tv" -> Mute
            "home", "go home", "go to the tv home screen" -> Home
            "back", "go back" -> Back
            "up", "move up" -> Up
            "down", "move down" -> Down
            "left", "move left" -> Left
            "right", "move right" -> Right
            "ok", "select", "press select" -> Select
            else -> if (addressHelp.containsMatchIn(message)) Setup else {
                when (appLaunch.matchEntire(requestWords(message))?.groupValues?.get(1)) {
                    "netflix" -> Netflix
                    "youtube", "you tube" -> YouTube
                    "prime video", "amazon prime video" -> PrimeVideo
                    else -> null
                }
            }
        }

        fun impliedPower(message: String): TvRequest? = when (requestWords(message)) {
            "let's watch tv", "i want to watch tv", "i want to watch tv now", "time to watch tv" -> Wake
            else -> null
        }

        fun concernsTv(message: String): Boolean =
            tvTerms.containsMatchIn(message) || indirectPower.containsMatchIn(message)

        fun canSuggestAction(message: String): Boolean = !nonAction.containsMatchIn(message)

        fun languageDomain(message: String): TvLanguageDomain = when {
            sound.containsMatchIn(message) -> TvLanguageDomain.Sound
            playback.containsMatchIn(message) -> TvLanguageDomain.Playback
            apps.containsMatchIn(message) -> TvLanguageDomain.App
            else -> TvLanguageDomain.General
        }

        fun interpreted(code: String): TvRequest? = when (code.trim()) {
            "W" -> Wake
            "S" -> Standby
            "C" -> Connection
            "U" -> Setup
            "P" -> PairingHelp
            "N" -> WakeHelp
            "A" -> Pause
            "R" -> Play
            "L" -> VolumeUp
            "Q" -> VolumeDown
            "M" -> Mute
            "F" -> Netflix
            "Y" -> YouTube
            "V" -> PrimeVideo
            else -> null
        }
    }
}
