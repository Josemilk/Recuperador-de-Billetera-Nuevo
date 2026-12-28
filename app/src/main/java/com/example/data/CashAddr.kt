package com.example.data

/**
 * Bitcoin Cash CashAddr encode + full polymod checksum validation.
 * Spec: https://github.com/bitcoincashorg/bitcoincash.org/blob/master/spec/cashaddr.md
 */
object CashAddr {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val CHARSET_MAP = IntArray(128) { -1 }.also { arr ->
        for (i in CHARSET.indices) arr[CHARSET[i].code] = i
    }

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
                if ((c0 ushr i) and 1 != 0) c = c xor generators[i]
            }
        }
        return c xor 1L
    }

    private fun prefixExpand(prefix: String): IntArray {
        val result = IntArray(prefix.length + 1)
        for (i in prefix.indices) result[i] = prefix[i].code and 0x1f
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
            if (bits > 0) ret.add((acc shl (toBits - bits)) and maxv)
        } else if (bits >= fromBits || ((acc shl (toBits - bits)) and maxv) != 0) {
            throw IllegalArgumentException("Invalid cashaddr bit conversion")
        }
        return ret.toIntArray()
    }

    private fun convertBitsToBytes(data: IntArray, fromBits: Int, toBits: Int, pad: Boolean): ByteArray {
        var acc = 0
        var bits = 0
        val maxv = (1 shl toBits) - 1
        val ret = mutableListOf<Byte>()
        for (value in data) {
            acc = (acc shl fromBits) or value
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                ret.add(((acc ushr bits) and maxv).toByte())
            }
        }
        if (pad && bits > 0) {
            ret.add(((acc shl (toBits - bits)) and maxv).toByte())
        }
        return ret.toByteArray()
    }

    fun encodeP2pkh(hash160: ByteArray, prefix: String = "bitcoincash"): String {
        require(hash160.size == 20) { "hash160 must be 20 bytes" }
        val payload = ByteArray(21)
        payload[0] = 0x00 // P2PKH
        System.arraycopy(hash160, 0, payload, 1, 20)
        return encode(prefix, payload)
    }

    fun encode(prefix: String, payload: ByteArray): String {
        val data5 = convertBits(payload, 8, 5, true)
        val prefixData = prefixExpand(prefix.lowercase())
        val values = IntArray(prefixData.size + data5.size + 8)
        System.arraycopy(prefixData, 0, values, 0, prefixData.size)
        System.arraycopy(data5, 0, values, prefixData.size, data5.size)
        val poly = polymod(values)
        val checksum = IntArray(8)
        for (i in 0 until 8) {
            checksum[i] = ((poly ushr (5 * (7 - i))) and 0x1fL).toInt()
        }
        val combined = data5 + checksum
        val sb = StringBuilder(prefix.lowercase()).append(':')
        for (v in combined) sb.append(CHARSET[v])
        return sb.toString()
    }

    /**
     * Full validation: charset, polymod checksum, payload length.
     * Accepts with or without "bitcoincash:" / "bchtest:" prefix.
     */
    fun isValid(address: String): Boolean {
        return try {
            decode(address) != null
        } catch (_: Exception) {
            false
        }
    }

    /** @deprecated use [isValid] — kept for call sites. */
    fun isValidFormat(address: String): Boolean = isValid(address)

    /**
     * Decode CashAddr; returns payload bytes (version + hash) or null if invalid.
     */
    fun decode(address: String): ByteArray? {
        val lower = address.trim().lowercase()
        val prefix: String
        val body: String
        if (':' in lower) {
            val parts = lower.split(':', limit = 2)
            prefix = parts[0]
            body = parts[1]
        } else {
            // Assume mainnet prefix when omitted (common in some APIs)
            prefix = "bitcoincash"
            body = lower
        }
        if (prefix.isEmpty() || body.length < 14) return null
        val values = IntArray(body.length)
        for (i in body.indices) {
            val c = body[i].code
            if (c >= 128 || CHARSET_MAP[c] < 0) return null
            values[i] = CHARSET_MAP[c]
        }
        val prefixData = prefixExpand(prefix)
        val checksumInput = IntArray(prefixData.size + values.size)
        System.arraycopy(prefixData, 0, checksumInput, 0, prefixData.size)
        System.arraycopy(values, 0, checksumInput, prefixData.size, values.size)
        if (polymod(checksumInput) != 0L) return null // checksum fail
        val dataOnly = values.copyOfRange(0, values.size - 8)
        val payload = convertBitsToBytes(dataOnly, 5, 8, false)
        // P2PKH/P2SH: version byte + 20-byte hash
        if (payload.size < 21) return null
        return payload
    }

    /** Form suitable for BlockCypher and similar explorers that accept CashAddr. */
    fun forApi(address: String): String {
        val lower = address.trim()
        return if (lower.contains(':')) lower else "bitcoincash:$lower"
    }
}
