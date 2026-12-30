package com.adfreeyoutube

/**
 * Lectura y construcción de los paquetes IPv4/UDP que circulan por la interfaz TUN.
 * No depende de Android para poder probarse con tests unitarios.
 */
object IpUdpPacket {

    private const val IP_HEADER_SIZE = 20
    private const val UDP_HEADER_SIZE = 8
    private const val PROTOCOL_UDP = 17
    private const val DNS_PORT = 53

    /** Consulta DNS extraída de un paquete IP/UDP, con los datos necesarios para responderla. */
    class DnsRequest(
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val dns: ByteArray
    )

    /** Devuelve la consulta DNS del paquete, o null si no es IPv4/UDP completo hacia el puerto 53. */
    fun parseDnsRequest(packet: ByteArray): DnsRequest? {
        if (packet.size < IP_HEADER_SIZE + UDP_HEADER_SIZE) return null
        if ((packet[0].toInt() shr 4) and 0x0F != 4) return null
        val ipHeaderSize = (packet[0].toInt() and 0x0F) * 4
        if (ipHeaderSize < IP_HEADER_SIZE || packet.size < ipHeaderSize + UDP_HEADER_SIZE) return null
        if ((packet[9].toInt() and 0xFF) != PROTOCOL_UDP) return null
        // Fragmentado (bit MF u offset distinto de 0): no contiene la consulta completa
        if (u16(packet, 6) and 0x3FFF != 0) return null

        val dstPort = u16(packet, ipHeaderSize + 2)
        if (dstPort != DNS_PORT) return null
        val udpLength = u16(packet, ipHeaderSize + 4)
        if (udpLength <= UDP_HEADER_SIZE || ipHeaderSize + udpLength > packet.size) return null

        return DnsRequest(
            srcIp = packet.copyOfRange(12, 16),
            dstIp = packet.copyOfRange(16, 20),
            srcPort = u16(packet, ipHeaderSize),
            dstPort = dstPort,
            dns = packet.copyOfRange(ipHeaderSize + UDP_HEADER_SIZE, ipHeaderSize + udpLength)
        )
    }

    /** Envuelve la respuesta DNS en un paquete IP/UDP de vuelta: origen y destino intercambiados. */
    fun buildDnsResponse(dns: ByteArray, request: DnsRequest): ByteArray {
        val udpLength = UDP_HEADER_SIZE + dns.size
        val totalLength = IP_HEADER_SIZE + udpLength
        val packet = ByteArray(totalLength)

        packet[0] = 0x45 // IPv4, cabecera de 5 palabras (20 bytes)
        putU16(packet, 2, totalLength)
        // Bytes 4-7: identificador, flags y fragmentación a 0
        packet[8] = 64 // TTL
        packet[9] = PROTOCOL_UDP.toByte()
        request.dstIp.copyInto(packet, 12) // origen = servidor DNS consultado
        request.srcIp.copyInto(packet, 16) // destino = quien preguntó
        // El kernel descarta los paquetes IPv4 con checksum de cabecera incorrecto
        putU16(packet, 10, ipChecksum(packet, IP_HEADER_SIZE))

        putU16(packet, IP_HEADER_SIZE, request.dstPort)
        putU16(packet, IP_HEADER_SIZE + 2, request.srcPort)
        putU16(packet, IP_HEADER_SIZE + 4, udpLength)
        // Checksum UDP a 0: en IPv4 significa "sin checksum"
        dns.copyInto(packet, IP_HEADER_SIZE + UDP_HEADER_SIZE)
        return packet
    }

    /** Checksum de cabecera IPv4 (RFC 1071). Sobre una cabecera ya rellena y correcta da 0. */
    fun ipChecksum(packet: ByteArray, headerSize: Int): Int {
        var sum = 0
        for (i in 0 until headerSize step 2) sum += u16(packet, i)
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun u16(b: ByteArray, i: Int): Int =
        ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun putU16(b: ByteArray, i: Int, value: Int) {
        b[i] = (value shr 8).toByte()
        b[i + 1] = value.toByte()
    }
}
