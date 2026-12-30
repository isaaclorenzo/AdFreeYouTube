package com.adfreeyoutube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsParserTest {

    /** Construye una consulta DNS UDP mínima con una pregunta. */
    private fun buildQuery(name: String, id: Int = 0x1234): ByteArray {
        val header = byteArrayOf(
            (id shr 8).toByte(), id.toByte(),          // ID
            0x01, 0x00,                                 // flags: estándar, RD=1
            0x00, 0x01,                                 // QDCOUNT=1
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00          // ANCOUNT/NSCOUNT/ARCOUNT=0 (2 bytes cada uno)
        )
        val parts: List<Byte> = name.split(".").flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        } + listOf(0x00.toByte())
        val qname = ByteArray(parts.size)
        for (i in parts.indices) qname[i] = parts[i]
        val qtail = byteArrayOf(0x00, 0x01, 0x00, 0x01) // QTYPE=A, QCLASS=IN
        return header + qname + qtail
    }

    @Test
    fun questionName_extractsDomain() {
        val q = buildQuery("ads.doubleclick.net")
        assertEquals("ads.doubleclick.net", DnsParser.questionName(q))
    }

    @Test
    fun questionName_lowercases() {
        val q = buildQuery("ADSERVICE.GOOGLE.COM")
        assertEquals("adservice.google.com", DnsParser.questionName(q))
    }

    @Test
    fun questionName_nullOnTruncated() {
        val q = buildQuery("doubleclick.net")
        assertNull(DnsParser.questionName(q.copyOf(8)))
    }

    @Test
    fun nxdomainResponse_hasCorrectHeaderAndQuestion() {
        val q = buildQuery("doubleclick.net", id = 0xABCD)
        val r = DnsParser.nxdomainResponse(q)
        // Mismo ID
        assertEquals(0xAB.toByte(), r[0])
        assertEquals(0xCD.toByte(), r[1])
        // Flags: QR=1, RCODE=3 (NXDOMAIN) -> 0x8180
        assertEquals(0x81.toByte(), r[2])
        assertEquals(0x80.toByte(), r[3])
        // QDCOUNT=1, resto 0
        assertEquals(0x00.toByte(), r[4])
        assertEquals(0x01.toByte(), r[5])
        assertEquals(0x00.toByte(), r[6])
        assertEquals(0x00.toByte(), r[7])
        // La sección de pregunta se conserva
        val question = q.copyOfRange(12, q.size)
        val respQuestion = r.copyOfRange(12, r.size)
        assertTrue(question.contentEquals(respQuestion))
    }

    @Test
    fun nxdomainResponse_emptyOnGarbage() {
        assertEquals(0, DnsParser.nxdomainResponse(byteArrayOf(1, 2, 3)).size)
    }
}
