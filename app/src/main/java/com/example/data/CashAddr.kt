package com.example.data

/**
 * Bitcoin Cash CashAddr encoding (P2PKH / P2SH).
 * Spec: https://github.com/bitcoincashorg/bitcoincash.org/blob/master/spec/cashaddr.md
 * Does NOT prefix a Bitcoin Base58 address — encodes the 20-byte hash160 properly.
 */
object CashAddr {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val CHARSET_MAP = CHARSET.withIndex().associate { it.value to it.index }

    private fun polymod(values: IntArray): Long {
        var c = 1L
        val generators = longArrayOf(
            0x98f2bc8e61L, 0x79b76d99e2L, 0xf33e5fb3c4L,
            0xae2eabe2a8L, 0x1e4f43e470L
        )
        for (v in values) {
            val c0 = (c ushr 35).toInt()
            c = ((c and 0x07ffffffffL) shl 5) xor v.toLong()
            for (i in 0 until 5) {
                if ((c0 ushr i) and 1 != 0) {
                    c = c xor generators[i]
                }
            }
        }
        return c xor 1L
    }

    private fun prefixExpand(prefix: String): IntArray {
        val result = IntArray(prefix.length + 1)
        for (i in prefix.indices) {
            result[i] = prefix[i].code and 0x1f
        }
        result[prefix.length] = 0
        return result
    }

    private fun convertBits(data: ByteArray, fromBits: Int, toBits: Int, pad: Boolean): IntArray {
        var acc = 0
        var bits = 0
        val maxv = (1 shl toBits) - 1
        val ret = mutableListOf<Int>()
        for (value in data) {
            val b = value.toInt() and 0xff
            acc = (acc shl fromBits) or b
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                ret.add((acc ushr bits) and maxv)
            }
        }
        if (pad) {
            if (bits > 0) {
                ret.add((acc shl (toBits - bits)) and maxv)
            }
        } else if (bits >= fromBits || ((acc shl (toBits - bits)) and maxv) != 0) {
            throw IllegalArgumentException("Invalid cashaddr bit conversion")
        }
        return ret.toIntArray()
    }

    /**
     * Encode P2PKH CashAddr for mainnet.
     * @param hash160 20-byte RIPEMD160(SHA256(pubkey))
     */
    fun encodeP2pkh(hash160: ByteArray, prefix: String = "bitcoincash"): String {
        require(hash160.size == 20) { "hash160 must be 20 bytes" }
        // version byte 0x00 = P2PKH
        val payload = ByteArray(21)
        payload[0] = 0x00
        System.arraycopy(hash160, 0, payload, 1, 20)
        return encode(prefix, payload)
    }

    fun encode(prefix: String, payload: ByteArray): String {
        val data5 = convertBits(payload, 8, 5, true)
        val prefixData = prefixExpand(prefix.lowercase())
        val values = IntArray(prefixData.size + data5.size + 8)
        System.arraycopy(prefixData, 0, values, 0, prefixData.size)
        System.arraycopy(data5, 0, values, prefixData.size, data5.size)
        // checksum zeros
        val polymod = polymod(values)
        val checksum = IntArray(8)
        for (i in 0 until 8) {
            checksum[i] = ((polymod ushr (5 * (7 - i))) and 0x1fL).toInt()
        }
        val combined = data5 + checksum
        val sb = StringBuilder(prefix)
        sb.append(':')
        for (v in combined) {
            sb.append(CHARSET[v])
        }
        return sb.toString()
    }

    /** Basic structural validation of a CashAddr string. */
    fun isValidFormat(address: String): Boolean {
        val lower = address.lowercase()
        if (!lower.startsWith("bitcoincash:") && !lower.startsWith("bchtest:") && !lower.contains(':')) {
            // may be without prefix
            if (lower.any { it !in CHARSET && it != ':' }) return false
        }
        val parts = lower.split(':')
        val body = if (parts.size == 2) parts[1] else lower
        if (body.length < 14) return false
        return body.all { it in CHARSET_MAP }
    }
}
