package com.home.rem.jarvis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvRequestTest {
    @Test fun wakePhraseCanPrecedeOneCommandAcrossAShortPause() {
        val window = VoiceCommandWindow(requireNotNull(VoiceTrigger.parse("friday")))
        fun hear(phrase: String, at: Long, score: Double = 0.9) = window.accept(phrase, at) { score }
        assertNull(hear("pause", 0))
        assertNull(hear("hey friday", 10))
        assertEquals("pause", hear("pause", 1500))
        assertNull(hear("turn off", 1600))
        assertNull(hear("friday", 2000))
        assertNull(hear("turn off", 7500))
        assertNull(hear("friday", 8000, 0.3))
        assertNull(hear("turn off", 8100))
        assertEquals("volume twelve", hear("friday volume twelve", 9000))
        assertNull(hear("friday", 9100))
        assertNull(hear("[unk] turn off", 9200))
        assertNull(hear("turn off", 9300))
    }

    @Test fun commonPlaybackAndNavigationRequestsAreInTheSpeechGrammar() {
        val grammar = SpokenTvCommands.grammar(emptySet())
        for ((phrase, action) in mapOf("pause" to TvRequest.Pause, "pause the movie" to TvRequest.Pause,
            "resume" to TvRequest.Play, "mute" to TvRequest.Mute, "okay" to TvRequest.Select)) {
            assertTrue(phrase in grammar)
            assertEquals(action, SpokenTvCommands.request(phrase))
        }
    }

    @Test fun clearCommandsAndStatusQuestionsWorkWithoutModel() {
        assertEquals(TvRequest.Wake, TvRequest.direct(TvRequest.normalize("  Wake   TV!  ")))
        assertEquals(TvRequest.Standby, TvRequest.direct(TvRequest.normalize("TURN OFF THE TV")))
        assertEquals(TvRequest.Wake, TvRequest.direct(TvRequest.normalize("Jarvis, please switch the TV on")))
        assertEquals(TvRequest.Connection, TvRequest.direct(TvRequest.normalize("Is it working?")))
        assertEquals(TvRequest.Setup, TvRequest.direct(TvRequest.normalize("Where can I find the MAC address for my TV?")))
        assertEquals(TvRequest.WakeHelp, TvRequest.direct(TvRequest.normalize("Why won’t it wake?")))
    }

    @Test fun conversationalOrNegatedRequestsDoNotDirectlyChangePower() {
        assertNull(TvRequest.direct("put the television to sleep"))
        assertTrue(TvRequest.concernsTv("put the television to sleep"))
        assertNull(TvRequest.direct("i want to watch tv now"))
        assertEquals(TvRequest.Wake, TvRequest.impliedPower("i want to watch tv now"))
        assertNull(TvRequest.direct("don't turn off the tv"))
        assertFalse(TvRequest.canSuggestAction("please don't turn off the tv"))
        assertNull(TvRequest.direct("how do i turn it off"))
        assertFalse(TvRequest.canSuggestAction("how do i turn it off"))
        assertTrue(TvRequest.canSuggestAction("would you turn it off"))
        assertTrue(TvRequest.concernsTv("how do i turn it off"))
        assertFalse(TvRequest.concernsTv("what is the capital of france"))
    }

    @Test fun onlyKnownModelCodesAreAccepted() {
        assertEquals(TvRequest.Standby, TvRequest.interpreted(" S\n"))
        assertEquals(TvRequest.Connection, TvRequest.interpreted("C"))
        assertNull(TvRequest.interpreted("X"))
        assertNull(TvRequest.interpreted("S W"))
        assertNull(TvRequest.interpreted("turn off the tv"))
    }

    @Test fun typedAndSpokenCommandsReachTheSameAllowlistedControls() {
        assertEquals(TvRequest.Pause, TvRequest.direct(TvRequest.normalize("Could you pause the TV?")))
        assertEquals(TvRequest.Pause, TvRequest.spoken("pause the t v"))
        assertEquals(TvRequest.Netflix, TvRequest.direct("turn on the tv and open netflix"))
        assertEquals(TvRequest.Netflix, TvRequest.spoken("open netflix"))
        assertEquals(TvRequest.Netflix, TvRequest.interpreted("F"))
        assertEquals(TvRequest.VolumeDown, TvRequest.direct("turn down the volume"))
        assertEquals(TvRequest.Home, TvRequest.spoken("go home"))
        assertNull(TvRequest.direct("open netflix.com"))
        assertNull(TvRequest.direct("don't open netflix"))
        assertNull(TvRequest.direct("open netflix and turn off the tv"))
    }

    @Test fun changingTheWakePhraseKeepsTheCommandsAndRejectsThePreviousTrigger() {
        val trigger = requireNotNull(VoiceTrigger.parse("  Friday   Robot  "))
        val phrases = trigger.phrases(listOf("pause the tv", "open calendar"))
        assertTrue("friday robot pause the tv" in phrases)
        assertTrue("hey friday robot open calendar" in phrases)
        assertFalse("jarvis pause the tv" in phrases)
        assertEquals("open calendar", trigger.command("hey friday robot open calendar"))
        assertNull(trigger.command("open calendar"))
        assertNull(trigger.command("jarvis open calendar"))
        assertEquals("pause the tv", VoiceTrigger.Default.command("hey jarvis pause the tv"))
        assertNull(VoiceTrigger.parse("a".repeat(VoiceTrigger.MaxLength + 1)))
        assertNull(VoiceTrigger.parse("launchpad 42"))
    }

    @Test fun playbackInferenceCannotReturnAnUnrelatedAction() {
        val domain = TvRequest.languageDomain(TvRequest.normalize("Hold the movie here"))
        assertEquals(TvLanguageDomain.Playback, domain)
        assertEquals(TvRequest.Pause, domain.parse(" A "))
        assertNull(domain.parse("L"))
        assertNull(domain.parse("F"))
    }

    @Test fun spokenShortcutsAndPoliteRequestsRouteToTheSameActions() {
        fun request(words: String) = SpokenTvCommands.request(SpokenTvCommands.clean(words))
        assertEquals(TvRequest.Standby, request("Could you switch the telly off for me?"))
        assertEquals(TvRequest.Standby, request("TV turn off"))
        assertEquals(TvRequest.Wake, request("Turn TV on please"))
        assertEquals(TvRequest.Home, request("go back to the home page"))
        assertEquals(TvRequest.Home, request("go back to home page"))
        assertEquals(TvRequest.Back, request("go back"))
        assertNull(request("please don't turn off the tv"))
        assertNull(request("turn off the tv and then turn it on"))
    }

    @Test fun readsExactVolumeInDigitsAndWords() {
        fun volume(words: String) = SpokenTvCommands.volume(SpokenTvCommands.clean(words))?.level
        assertEquals(12, volume("set volume 12"))
        assertEquals(12, volume("please set the tv volume to twelve"))
        assertEquals(32, volume("volume thirty two"))
        assertEquals(12, volume("volume one two"))
        assertEquals(100, volume("volume a hundred"))
        assertNull(volume("volume 12 percent"))
        assertNull(volume("set volume -1"))
        assertNull(volume("set volume 101"))
        assertNull(volume("don't set volume to 12"))
    }
}
