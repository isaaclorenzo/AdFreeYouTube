package com.adfreeyoutube

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class IpUdpPacketTest {

    private val phone = bytes(10, 211, 0, 1)
    private val dnsServer = bytes(10, 211, 0, 2)
    private val payload = bytes(0xAB, 0xCD, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun u16(b: ByteArray, i: Int) =
        ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    /** Paquete IPv4/UDP del teléfono (puerto 40000) al servidor DNS. */
    private fun packet(
        dstPort: Int = 53,
        protocol: Int = 17,
        version: Int = 4,
        fragment: Int = 0,
        options: ByteArray = ByteArray(0),
        dns: ByteArray = payload
    ): ByteArray {
        val udp = 8 + dns.size
        val total = 20 + options.size + udp
        return bytes(
            (version shl 4) or (5 + options.size / 4), 0, total shr 8, total,
            0, 0, fragment shr 8, fragment, 64, protocol, 0, 0
        ) + phone + dnsServer + options +
            bytes(40000 shr 8, 40000, dstPort shr 8, dstPort, udp shr 8, udp, 0, 0) + dns
    }

    @Test
    fun parse_extractsRequest() {
        val r = IpUdpPacket.parseDnsRequest(packet())!!
        assertArrayEquals(phone, r.srcIp)
        assertArrayEquals(dnsServer, r.dstIp)
        assertEquals(40000, r.srcPort)
        assertEquals(53, r.dstPort)
        assertArrayEquals(payload, r.dns)
    }

    @Test
    fun parse_handlesIpOptionsAndTrailingBytes() {
        val r = IpUdpPacket.parseDnsRequest(packet(options = ByteArray(4)) + bytes(9, 9))!!
        assertArrayEquals(payload, r.dns)
    }

    @Test
    fun parse_ignoresTrafficThatIsNotDns() {
        assertNull(IpUdpPacket.parseDnsRequest(packet(dstPort = 443))) // QUIC
        assertNull(IpUdpPacket.parseDnsRequest(packet(protocol = 6)))  // TCP
        assertNull(IpUdpPacket.parseDnsRequest(packet(version = 6)))   // IPv6
    }

    @Test
    fun parse_rejectsFragmentedOrTruncatedPackets() {
        assertNull(IpUdpPacket.parseDnsRequest(packet(fragment = 0x2000)))
        assertNotNull(IpUdpPacket.parseDnsRequest(packet(fragment = 0x4000))) // DF es válido
        val p = packet()
        for (size in 0 until p.size) assertNull(IpUdpPacket.parseDnsRequest(p.copyOf(size)))
    }

    @Test
    fun response_hasValidIpHeader() {
        val r = IpUdpPacket.buildDnsResponse(payload, IpUdpPacket.parseDnsRequest(packet())!!)
        assertEquals(20 + 8 + payload.size, r.size)
        assertEquals(0x45.toByte(), r[0])
        assertEquals(r.size, u16(r, 2))
        assertEquals(0, u16(r, 6))
        assertEquals(17.toByte(), r[9])
        assertEquals(0, IpUdpPacket.ipChecksum(r, 20))
    }

    @Test
    fun response_swapsAddressesAndPorts() {
        val r = IpUdpPacket.buildDnsResponse(payload, IpUdpPacket.parseDnsRequest(packet())!!)
        assertArrayEquals(dnsServer, r.copyOfRange(12, 16))
        assertArrayEquals(phone, r.copyOfRange(16, 20))
        assertEquals(53, u16(r, 20))
        assertEquals(40000, u16(r, 22))
        assertEquals(8 + payload.size, u16(r, 24))
        assertArrayEquals(payload, r.copyOfRange(28, r.size))
    }

    @Test
    fun checksum_matchesKnownHeader() {
        // Cabecera de ejemplo conocida, con el campo de checksum a 0: el resultado es 0xB861
        val h = bytes(
            0x45, 0x00, 0x00, 0x73, 0x00, 0x00, 0x40, 0x00, 0x40, 0x11,
            0x00, 0x00, 0xC0, 0xA8, 0x00, 0x01, 0xC0, 0xA8, 0x00, 0xC7
        )
        assertEquals(0xB861, IpUdpPacket.ipChecksum(h, 20))
    }
}
