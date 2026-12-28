package com.example.data

import org.junit.Assert.*
import org.junit.Test

class CashAddrTest {
    @Test
    fun encodeDecodeRoundTrip_p2pkh() {
        // hash160 of all zeros
        val hash = ByteArray(20)
        val addr = CashAddr.encodeP2pkh(hash, "bitcoincash")
        assertTrue(addr.startsWith("bitcoincash:"))
        assertTrue(CashAddr.isValid(addr))
        val payload = CashAddr.decode(addr)
        assertNotNull(payload)
        assertEquals(0, payload!![0].toInt())
        assertArrayEquals(hash, payload.copyOfRange(1, 21))
    }

    @Test
    fun invalidChecksum_rejected() {
        val hash = ByteArray(20) { 1 }
        val addr = CashAddr.encodeP2pkh(hash, "bitcoincash")
        val broken = addr.dropLast(1) + if (addr.last() == 'q') 'p' else 'q'
        assertFalse(CashAddr.isValid(broken))
    }
}
