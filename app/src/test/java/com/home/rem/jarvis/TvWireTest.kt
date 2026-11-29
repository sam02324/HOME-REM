package com.home.rem.jarvis

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
    fun answersTheHandshakeAndSendsOnlyAnExplicitStandbyKey() {
        val request = TvWire().child(1, TvWire().number(1, 0x3FF).text(3, "A".repeat(180)))
        val inbound = frames(request, TvWire().child(2, TvWire()),
            TvWire().child(8, TvWire().number(1, 81)), TvWire().child(40, TvWire().number(1, 1)))
        val response = ByteArrayOutputStream()
        val segmented = object : FilterInputStream(ByteArrayInputStream(inbound)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int) = super.read(bytes, offset, minOf(length, 3))
        }
        TvFrames(segmented, response).sendStandby()

        val messages = TvFrames(ByteArrayInputStream(response.toByteArray()), ByteArrayOutputStream())
        assertEquals(35, messages.read().child(1)?.number(1))
        assertEquals(35, messages.read().child(2)?.number(1))
        assertEquals(81, messages.read().child(9)?.number(1))
        val key = requireNotNull(messages.read().child(10))
        assertEquals(223, key.number(1))
        assertEquals(3, key.number(2))
    }

    @Test
    fun doesNotSendAKeyIfTheTvDidNotNegotiateKeyInput() {
        val inbound = frames(TvWire().child(1, TvWire().number(1, 1)), TvWire().child(40, TvWire()))
        val response = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { TvFrames(ByteArrayInputStream(inbound), response).sendStandby() }
        val output = ByteArrayInputStream(response.toByteArray())
        assertNull(TvFrames(output, ByteArrayOutputStream()).read().child(10))
        assertEquals(0, output.available())
    }

    private fun frames(vararg messages: TvWire): ByteArray {
        val buffer = ByteArrayOutputStream()
        val writer = TvFrames(ByteArrayInputStream(ByteArray(0)), buffer)
        messages.forEach(writer::write)
        return buffer.toByteArray()
    }
}
