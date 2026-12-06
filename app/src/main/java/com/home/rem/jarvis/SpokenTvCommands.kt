package com.home.rem.jarvis

internal object SpokenTvCommands {
    private val leading = Regex("^(?:(?:please|kindly|can you|could you|would you|will you|i want you to) )+")
    private val trailing = Regex("(?: (?:please|for me|right now|now))+$")
    private val volumePrefix = Regex(
        "^(?:(?:set|put|change|make|adjust) )?(?:the )?(?:tv )?volume(?: level)?(?: (?:to|at|on))? (.+)$"
    )
    private val smallNumbers = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val numbers = buildMap {
        smallNumbers.forEachIndexed { value, word -> put(word, value) }
        tens.forEachIndexed { index, word ->
            val value = (index + 2) * 10
            put(word, value)
            for (unit in 1..9) put("$word ${smallNumbers[unit]}", value + unit)
        }
        put("one hundred", 100)
        put("a hundred", 100)
    }

    private val extraRequests = buildMap {
        for (device in listOf("tv", "t v", "television", "telly")) {
            for (verb in listOf("turn", "switch", "power")) {
                for ((direction, request) in listOf("on" to TvRequest.Wake, "off" to TvRequest.Standby)) {
                    put("$verb $direction $device", request)
                    put("$verb $direction the $device", request)
                    put("$verb $device $direction", request)
                    put("$verb the $device $direction", request)
                    put("$device $verb $direction", request)
                }
            }
            put("$device off", TvRequest.Standby)
            put("$device on", TvRequest.Wake)
            put("shut down the $device", TvRequest.Standby)
            put("shut the $device down", TvRequest.Standby)
        }
        listOf("turn it off", "turn off", "switch off", "power off", "shut it down", "put the tv to sleep")
            .forEach { put(it, TvRequest.Standby) }
        listOf("turn it on", "turn on", "switch on", "power on", "wake up the tv", "wake up tv")
            .forEach { put(it, TvRequest.Wake) }
        listOf("pause", "pause it", "pause movie", "pause video", "pause the movie", "pause this video")
            .forEach { put(it, TvRequest.Pause) }
        listOf("play", "resume", "resume it", "resume the movie", "play the movie", "continue playing", "keep playing")
            .forEach { put(it, TvRequest.Play) }
        putAll(mapOf(
            "turn up the volume" to TvRequest.VolumeUp, "increase the volume" to TvRequest.VolumeUp,
            "louder" to TvRequest.VolumeUp, "turn down the volume" to TvRequest.VolumeDown,
            "decrease the volume" to TvRequest.VolumeDown, "quieter" to TvRequest.VolumeDown,
            "mute" to TvRequest.Mute, "back" to TvRequest.Back, "select" to TvRequest.Select,
            "okay" to TvRequest.Select, "left" to TvRequest.Left, "right" to TvRequest.Right,
            "up" to TvRequest.Up, "down" to TvRequest.Down, "wake the tv" to TvRequest.Wake,
        ))
        for (place in listOf("home", "home page", "home screen", "main menu")) {
            put(place, TvRequest.Home)
            for (direction in listOf("go to", "go back to", "back to", "return to", "open", "exit to")) {
                put("$direction $place", TvRequest.Home)
                put("$direction the $place", TvRequest.Home)
            }
        }
        listOf("go back home", "back home", "return home", "take me home", "tv home")
            .forEach { put(it, TvRequest.Home) }
    }

    private val phrases by lazy {
        val volumeTemplates = listOf("volume", "volume to", "set volume", "set volume to", "set the volume to")
        TvRequest.voiceCommands + extraRequests.keys + "test voice" +
            volumeTemplates.flatMap { template -> numbers.keys.map { "$template $it" } } +
            listOf(
                "please turn the tv off", "can you turn the tv off", "could you turn on the tv",
                "would you go back to the home page", "go home please", "volume down please", "set the tv volume to twelve",
                "put volume at twelve", "change volume to twelve", "turn the tv off for me",
                "do not turn off the tv", "don't turn off the tv", "do not turn the tv off",
                "don't turn on the tv", "don't switch the tv off", "keep the tv on",
            )
    }

    fun grammar(appCommands: Set<String>): Set<String> =
        phrases + appCommands + appCommands.map { "launch ${it.removePrefix("open ")}" }

    fun clean(phrase: String): String = TvRequest.normalize(phrase).replace(',', ' ')
        .replace(Regex("\\s+"), " ").trim().replace(leading, "").replace(trailing, "")

    fun request(command: String): TvRequest? =
        extraRequests[command] ?: TvRequest.spoken(command)
        ?: TvRequest.direct(command)?.takeIf { it == TvRequest.Wake || it.remoteAction != null }

    fun volume(command: String): TvRemoteAction.SetVolume? {
        val spoken = volumePrefix.matchEntire(command)?.groupValues?.get(1)?.replace('-', ' ') ?: return null
        val digits = spoken.split(' ').takeIf { it.size == 2 }?.map { smallNumbers.indexOf(it) }
        val value = spoken.toIntOrNull() ?: numbers[spoken]
            ?: digits?.takeIf { it.all { digit -> digit in 0..9 } }?.let { (first, second) -> first * 10 + second }
        return value?.takeIf { it in 0..100 }?.let { TvRemoteAction.SetVolume(it) }
    }
}
