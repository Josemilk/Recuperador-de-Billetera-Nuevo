package com.example.data

/**
 * TRON address derivation (mainnet).
 * Path: m/44'/195'/0'/0/0 (secp256k1, same curve as ETH).
 * Address = Base58Check( 0x41 || last20(Keccak256(uncompressed_pubkey[1..])) )
 */
object TronAddress {

    fun fromDeterministicKey(key: org.bitcoinj.crypto.DeterministicKey): String {
        val pub = key.pubKeyPoint.getEncoded(false) // 65 bytes
        require(pub.size == 65 && pub[0] == 0x04.toByte())
        val hash = keccak256(pub.copyOfRange(1, 65))
        val addr20 = hash.copyOfRange(12, 32)
        val payload = ByteArray(21)
        payload[0] = 0x41.toByte() // mainnet prefix
        System.arraycopy(addr20, 0, payload, 1, 20)
        return Base58.encodeCheck(payload)
    }

    fun isValidAddress(address: String): Boolean {
        return try {
            if (!address.startsWith("T") || address.length !in 30..36) return false
            val decoded = Base58.decode(address)
            if (decoded.size != 25) return false
            if (decoded[0] != 0x41.toByte()) return false
            val payload = decoded.copyOfRange(0, 21)
            val checksum = decoded.copyOfRange(21, 25)
            val hash = sha256d(payload)
            checksum.contentEquals(hash.copyOfRange(0, 4))
        } catch (_: Exception) {
            false
        }
    }

    private fun keccak256(input: ByteArray): ByteArray {
        val digest = org.bouncycastle.crypto.digests.KeccakDigest(256)
        digest.update(input, 0, input.size)
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out
    }

    private fun sha256d(data: ByteArray): ByteArray {
        val d = java.security.MessageDigest.getInstance("SHA-256")
        return d.digest(d.digest(data))
    }
}
