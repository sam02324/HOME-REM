package com.home.rem.jarvis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvRequestTest {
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
}
