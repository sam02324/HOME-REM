package com.home.rem.jarvis

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TvWireTest {
    @Test
    fun formsTheSecretFromUnsignedRsaValuesAndRejectsAnIncorrectCode() {
        val keys = arrayOf("80", "010001", "81", "03").map { BigInteger(it, 16) }.toTypedArray()
        val known = "43309c575042982ffe0f527d897a34e353f06315f4677ecdec1ebda79ecbe7fa"
        assertEquals(known, tvPairingSecret("43BEEF", *keys)?.joinToString("") { "%02x".format(it) })
        assertNull(tvPairingSecret("00BEEF", *keys))
    }

    @Test
    fun sendsOneRemotePowerPressWhenTheTvReportsAwake() {
        val request = TvWire().child(1, TvWire().number(1, 0x3FF).text(3, "A".repeat(180)))
        val inbound = frames(request, TvWire().child(2, TvWire()),
            TvWire().child(8, TvWire().number(1, 81)), TvWire().child(40, TvWire().number(1, 1)))
        val response = ByteArrayOutputStream()
        val segmented = object : FilterInputStream(ByteArrayInputStream(inbound)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int) = super.read(bytes, offset, minOf(length, 3))
        }
        assertTrue(TvFrames(segmented, response).send(TvRemoteAction.Key.Standby))

        val messages = TvFrames(ByteArrayInputStream(response.toByteArray()), ByteArrayOutputStream())
        assertEquals(547, messages.read().child(1)?.number(1))
        assertEquals(547, messages.read().child(2)?.number(1))
        assertEquals(81, messages.read().child(9)?.number(1))
        val key = requireNotNull(messages.read().child(10))
        assertEquals(26, key.number(1))
        assertEquals(3, key.number(2))
    }

    @Test
    fun neverTogglesAStandbyTvOrOneWithoutPowerReporting() {
        for ((features, state, expectedKey) in listOf(Triple(34, 0, null), Triple(2, 1, 223), Triple(34, 2, 223))) {
            val inbound = frames(TvWire().child(1, TvWire().number(1, features)),
                TvWire().child(40, TvWire().number(1, state)))
            val output = ByteArrayOutputStream()
            assertEquals(expectedKey != null, TvFrames(ByteArrayInputStream(inbound), output).send(TvRemoteAction.Key.Standby))
            val stream = ByteArrayInputStream(output.toByteArray())
            val frames = TvFrames(stream, ByteArrayOutputStream())
            frames.read()
            if (expectedKey != null) assertEquals(expectedKey, frames.read().child(10)?.number(1))
            assertEquals(0, stream.available())
        }
    }

    @Test
    fun doesNotSendAKeyIfTheTvDidNotNegotiateKeyInput() {
        val inbound = frames(TvWire().child(1, TvWire().number(1, 1)), TvWire().child(40, TvWire()))
        val response = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { TvFrames(ByteArrayInputStream(inbound), response).send(TvRemoteAction.Key.Standby) }
        val output = ByteArrayInputStream(response.toByteArray())
        assertNull(TvFrames(output, ByteArrayOutputStream()).read().child(10))
        assertEquals(0, output.available())
    }

    @Test
    fun usesDistinctPlaybackKeys() {
        for ((action, expected) in listOf(TvRemoteAction.Key.Pause to 127, TvRemoteAction.Key.Play to 126)) {
            val inbound = frames(TvWire().child(1, TvWire().number(1, 2)), TvWire().child(40, TvWire().number(1, 1)))
            val outgoing = ByteArrayOutputStream()
            assertTrue(TvFrames(ByteArrayInputStream(inbound), outgoing).send(action))
            val reader = TvFrames(ByteArrayInputStream(outgoing.toByteArray()), ByteArrayOutputStream())
            reader.read()
            assertEquals(expected, reader.read().child(10)?.number(1))
        }
    }

    @Test
    fun sendsTheNetflixDeepLinkOnlyWhenAppLaunchIsOfferedAndTheTvIsAwake() {
        val config = TvWire().child(1, TvWire().number(1, 512 or 32))
        val asleep = TvWire().child(40, TvWire())
        val awake = TvWire().child(40, TvWire().number(1, 1))
        val outgoing = ByteArrayOutputStream()
        assertFalse(TvFrames(ByteArrayInputStream(frames(config, asleep)), outgoing).send(TvRemoteAction.Launch.Netflix))
        val handshake = outgoing.toByteArray()

        outgoing.reset()
        assertTrue(TvFrames(ByteArrayInputStream(frames(config, awake)), outgoing).send(TvRemoteAction.Launch.Netflix))
        val netflix = frames(TvWire().child(90, TvWire().text(1, "netflix://")))
        assertArrayEquals(handshake + netflix, outgoing.toByteArray())

        val keysOnly = TvWire().child(1, TvWire().number(1, 2))
        assertThrows(UnsupportedTvAction::class.java) {
            TvFrames(ByteArrayInputStream(frames(keysOnly, awake)), ByteArrayOutputStream()).send(TvRemoteAction.Launch.Netflix)
        }
    }

    @Test
    fun setsAnExactVolumeFromReportedLevelsAndAnswersPings() {
        val configuration = TvWire().child(1, TvWire().number(1, 1 or 2 or 64))
        val active = TvWire().child(2, TvWire())
        val start = TvWire().child(40, TvWire().number(1, 1))
        val inbound = frames(configuration, active, volume(14), start, volume(14),
            TvWire().child(8, TvWire().number(1, 99)), volume(13), volume(12))
        val outgoing = ByteArrayOutputStream()
        assertTrue(TvFrames(ByteArrayInputStream(inbound), outgoing).send(TvRemoteAction.SetVolume(12)))
        val reader = TvFrames(ByteArrayInputStream(outgoing.toByteArray()), ByteArrayOutputStream())
        assertEquals(67, reader.read().child(1)?.number(1))
        assertEquals(67, reader.read().child(2)?.number(1))
        assertEquals(25, reader.read().child(10)?.number(1))
        assertEquals(99, reader.read().child(9)?.number(1))
        assertEquals(25, reader.read().child(10)?.number(1))
        assertThrows(IOException::class.java) { reader.read() }
    }

    @Test
    fun neverGuessesAVolumeWhenTheTvReportsNoLevel() {
        val configuration = TvWire().child(1, TvWire().number(1, 2 or 64))
        val start = TvWire().child(40, TvWire().number(1, 1))
        val outgoing = ByteArrayOutputStream()
        assertThrows(UnsupportedTvAction::class.java) {
            TvFrames(ByteArrayInputStream(frames(configuration, start)), outgoing).send(TvRemoteAction.SetVolume(12))
        }
        val reader = TvFrames(ByteArrayInputStream(outgoing.toByteArray()), ByteArrayOutputStream())
        reader.read()
        assertThrows(IOException::class.java) { reader.read() }
    }

    private fun volume(level: Int) = TvWire().child(50, TvWire().number(6, 30).number(7, level))

    @Test
    fun onlyAStandbyReportConfirmsTheScreenWasTurnedOff() {
        val awake = TvWire().child(40, TvWire().number(1, 1))
        val asleep = TvWire().child(40, TvWire())
        fun confirm(vararg events: TvWire) =
            TvFrames(ByteArrayInputStream(frames(*events)), ByteArrayOutputStream()).confirmStandby()
        assertFalse(confirm(awake))
        assertTrue(confirm(awake, asleep))
    }

    private fun frames(vararg messages: TvWire): ByteArray {
        val buffer = ByteArrayOutputStream()
        val writer = TvFrames(ByteArrayInputStream(ByteArray(0)), buffer)
        messages.forEach(writer::write)
        return buffer.toByteArray()
    }
}
