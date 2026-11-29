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
        assertFalse(TvRequest.canSuggestPower("please don't turn off the tv"))
        assertNull(TvRequest.direct("how do i turn it off"))
        assertFalse(TvRequest.canSuggestPower("how do i turn it off"))
        assertTrue(TvRequest.canSuggestPower("would you turn it off"))
        assertTrue(TvRequest.needsManualRemote("please open netflix on the television"))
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
}
