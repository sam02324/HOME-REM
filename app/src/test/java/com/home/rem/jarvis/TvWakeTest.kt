package com.home.rem.jarvis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvWakeTest {
    @Test
    fun sendsTheMagicPacketForTheConfiguredTv() {
        val target = requireNotNull(WakeTarget.parse("192.168.1.20", "02-10-20-30-40-50"))
        val packet = target.packet()
        val mac = byteArrayOf(0x02, 0x10, 0x20, 0x30, 0x40, 0x50)

        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { 0xFF.toByte() }, packet.copyOfRange(0, 6))
        repeat(16) { chunk ->
            val start = 6 + chunk * mac.size
            assertArrayEquals(mac, packet.copyOfRange(start, start + mac.size))
        }
    }

    @Test
    fun broadcastsOnlyOnTheTvsSubnet() {
        val local = requireNotNull(localIpv4("10.1.9.130"))
        val tv = requireNotNull(localIpv4("10.1.9.200"))
        val otherNetwork = requireNotNull(localIpv4("10.1.9.100"))

        assertEquals("10.1.9.255", subnetBroadcast(local, 25, tv)?.hostAddress)
        assertNull(subnetBroadcast(local, 25, otherNetwork))
        assertNull(subnetBroadcast(local, 31, tv))
    }

    @Test
    fun rejectsPublicAddressesAndInvalidMacAddresses() {
        assertNull(WakeTarget.parse("8.8.8.8", "02:10:20:30:40:50"))
        assertNull(WakeTarget.parse("192.168.1.20", "FF:FF:FF:FF:FF:FF"))
        assertNull(WakeTarget.parse("192.168.1.20", "00:00:00:00:00:00"))
    }
}
