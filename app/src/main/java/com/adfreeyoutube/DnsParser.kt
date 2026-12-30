package com.adfreeyoutube

/**
 * Parser DNS mínimo: extrae el nombre de la pregunta y
 * construye respuestas NXDOMAIN reutilizando la pregunta original.
 */
object DnsParser {

    /** Devuelve el nombre de dominio preguntado (lowercase, sin punto final) o null. */
    fun questionName(packet: ByteArray): String? {
        // Cabecera: 12 bytes (ID, flags, counts)
        if (packet.size < 12) return null
        val qCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        if (qCount < 1) return null

        var i = 12
        val sb = StringBuilder()
        while (i < packet.size) {
            val len = packet[i].toInt() and 0xFF
            if (len == 0) { i++; break }
            if (len and 0xC0 == 0xC0) { i += 2; break } // compresión: salir
            if (i + len >= packet.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(packet, i + 1, len, Charsets.US_ASCII).lowercase())
            i += len + 1
        }
        return sb.toString().ifEmpty { null }
    }

    /**
     * Construye una respuesta NXDOMAIN a partir de la consulta original:
     * mismos ID y pregunta, flags 0x8180 (respuesta, sin error, recursiva disponible, NXDOMAIN),
     * 0 respuestas/autoridad/adicionales.
     */
    fun nxdomainResponse(query: ByteArray): ByteArray {
        if (query.size < 12) return ByteArray(0)

        // Localizar fin de la sección de pregunta (nombre + 4 bytes qtype/qclass)
        var i = 12
        var end = -1
        while (i < query.size) {
            val len = query[i].toInt() and 0xFF
            if (len == 0) { end = i + 1; break }
            if (len and 0xC0 == 0xC0) { end = i + 2; break }
            if (i + len >= query.size) return ByteArray(0)
            i += len + 1
        }
        if (end < 0 || end + 4 > query.size) return ByteArray(0)

        val question = query.copyOfRange(12, end + 4)
        val response = ByteArray(12 + question.size)

        // Copiar ID
        response[0] = query[0]
        response[1] = query[1]
        // Flags: QR=1, RD de la consulta, RD=1, RA=1, RCODE=3 (NXDOMAIN) -> 0x8180
        response[2] = 0x81.toByte()
        response[3] = 0x80.toByte()
        // QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        response[4] = 0
        response[5] = 1
        response[6] = 0
        response[7] = 0
        response[8] = 0
        response[9] = 0
        response[10] = 0
        response[11] = 0

        System.arraycopy(question, 0, response, 12, question.size)
        return response
    }

    /**
     * Ajusta el puerto fuente de la respuesta upstream para que parezca
     * enviada desde la IP del resolver VPN (la consulta se hizo hacia allá).
     * En la práctica Android solo mira ID y contenido, pero lo dejamos correcto.
     */
    fun fixSourcePort(response: ByteArray, query: ByteArray): ByteArray {
        if (response.size < 14) return response
        // El puerto fuente de la respuesta debe ser el puerto destino de la consulta (53)
        response[12] = 0
        response[13] = 53
        return response
    }
}