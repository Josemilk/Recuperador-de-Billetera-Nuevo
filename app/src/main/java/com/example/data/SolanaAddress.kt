package com.example.data

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Solana address derivation via SLIP-0010 (Ed25519) + Base58 public key.
 * Default path (Phantom-compatible): m/44'/501'/0'/0'
 *
 * Derivation is independent from RPC balance queries.
 */
object SolanaAddress {

    /** Derive Solana address (Base58 of Ed25519 public key) from BIP-39 seed bytes. */
    fun fromSeed(seed: ByteArray, account: Int = 0, change: Int = 0): String {
        val path = intArrayOf(
            harden(44),
            harden(501),
            harden(account),
            harden(change)
        )
        val (key, _) = slip10Derive(seed, path)
        val pub = ed25519PublicKey(key)
        return Base58.encode(pub)
    }

    private fun harden(index: Int): Int = index or 0x80000000.toInt()

    /**
     * SLIP-0010 master + child derivation for Ed25519.
     * https://github.com/satoshilabs/slips/blob/master/slip-0010.md
     */
    private fun slip10Derive(seed: ByteArray, path: IntArray): Pair<ByteArray, ByteArray> {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec("ed25519 seed".toByteArray(Charsets.UTF_8), "HmacSHA512"))
        val I = mac.doFinal(seed)
        var key = I.copyOfRange(0, 32)
        var chainCode = I.copyOfRange(32, 64)

        for (index in path) {
            val data = ByteArray(1 + 32 + 4)
            data[0] = 0x00
            System.arraycopy(key, 0, data, 1, 32)
            data[33] = ((index ushr 24) and 0xff).toByte()
            data[34] = ((index ushr 16) and 0xff).toByte()
            data[35] = ((index ushr 8) and 0xff).toByte()
            data[36] = (index and 0xff).toByte()
            mac.init(SecretKeySpec(chainCode, "HmacSHA512"))
            val Ii = mac.doFinal(data)
            key = Ii.copyOfRange(0, 32)
            chainCode = Ii.copyOfRange(32, 64)
        }
        return key to chainCode
    }

    private fun ed25519PublicKey(privateKey32: ByteArray): ByteArray {
        require(privateKey32.size == 32)
        return try {
            val priv = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(privateKey32, 0)
            priv.generatePublicKey().encoded
        } catch (e: Exception) {
            throw IllegalStateException("Ed25519 unavailable for Solana derivation", e)
        }
    }

    fun isValidAddress(address: String): Boolean {
        return try {
            val decoded = Base58.decode(address)
            decoded.size == 32
        } catch (_: Exception) {
            false
        }
    }
}
