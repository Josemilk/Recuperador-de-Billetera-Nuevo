package com.example.data

/**
 * Bitcoin/TRON style Base58 and Base58Check (SHA-256d checksum).
 */
object Base58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val INDEXES = IntArray(128) { -1 }.also { arr ->
        for (i in ALPHABET.indices) arr[ALPHABET[i].code] = i
    }

    fun encode(input: ByteArray): String {
        if (input.isEmpty()) return ""
        var zeros = 0
        while (zeros < input.size && input[zeros].toInt() == 0) zeros++
        val data = input.copyOf()
        val encoded = CharArray(data.size * 2)
        var outputStart = encoded.size
        var inputStart = zeros
        while (inputStart < data.size) {
            val mod = divmod(data, inputStart, 256, 58)
            if (data[inputStart].toInt() == 0) inputStart++
            encoded[--outputStart] = ALPHABET[mod]
        }
        while (outputStart < encoded.size && encoded[outputStart] == ALPHABET[0]) outputStart++
        for (i in 0 until zeros) encoded[--outputStart] = ALPHABET[0]
        return String(encoded, outputStart, encoded.size - outputStart)
    }

    fun encodeCheck(payload: ByteArray): String {
        val hash = sha256d(payload)
        val checked = payload + hash.copyOfRange(0, 4)
        return encode(checked)
    }

    fun decode(input: String): ByteArray {
        if (input.isEmpty()) return ByteArray(0)
        val input58 = ByteArray(input.length)
        for (i in input.indices) {
            val c = input[i].code
            val digit = if (c < 128) INDEXES[c] else -1
            require(digit >= 0) { "Invalid Base58 character" }
            input58[i] = digit.toByte()
        }
        var zeros = 0
        while (zeros < input58.size && input58[zeros].toInt() == 0) zeros++
        val decoded = ByteArray(input.length)
        var outputStart = decoded.size
        var inputStart = zeros
        while (inputStart < input58.size) {
            val mod = divmod(input58, inputStart, 58, 256)
            if (input58[inputStart].toInt() == 0) inputStart++
            decoded[--outputStart] = mod.toByte()
        }
        while (outputStart < decoded.size && decoded[outputStart].toInt() == 0) outputStart++
        return decoded.copyOfRange(outputStart - zeros, decoded.size)
    }

    private fun divmod(number: ByteArray, startAt: Int, base: Int, divisor: Int): Int {
        var remainder = 0
        for (i in startAt until number.size) {
            val digit = number[i].toInt() and 0xff
            val temp = remainder * base + digit
            number[i] = (temp / divisor).toByte()
            remainder = temp % divisor
        }
        return remainder
    }

    private fun sha256d(data: ByteArray): ByteArray {
        val d = java.security.MessageDigest.getInstance("SHA-256")
        return d.digest(d.digest(data))
    }
}
