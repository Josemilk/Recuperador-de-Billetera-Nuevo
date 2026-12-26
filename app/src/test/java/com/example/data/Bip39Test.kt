package com.example.data

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

/**
 * Official BIP-39 English test vectors (passphrase "TREZOR") from:
 * https://github.com/trezor/python-mnemonic/blob/master/vectors.json
 */
class Bip39Test {

    @Test
    fun wordList_isExactly2048OfficialWords() {
        assertEquals(2048, Bip39WordList.WORD_LIST.size)
        assertEquals(2048, Bip39WordList.WORD_LIST.toSet().size)
        assertEquals("abandon", Bip39WordList.WORD_LIST[0])
        assertEquals("zoo", Bip39WordList.WORD_LIST[2047])
        assertEquals(0, Bip39WordList.indexOfWord("abandon"))
        assertEquals(2047, Bip39WordList.indexOfWord("zoo"))
        assertEquals(3, Bip39WordList.indexOfWord("about"))
    }

    @Test
    fun checksum_rejectsAllAbandonWithoutValidChecksum() {
        // 12x "abandon" is in wordlist but fails checksum
        val invalid = List(12) { "abandon" }
        assertTrue(invalid.all { Bip39WordList.isValidWord(it) })
        assertFalse(Bip39WordList.isValidMnemonic(invalid))
    }

    @Test
    fun checksum_acceptsOfficialVector0() {
        val mnemonic =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        assertTrue(Bip39WordList.isValidMnemonic(mnemonic))
    }

    @Test
    fun checksum_acceptsOfficialVectorZoo() {
        val mnemonic = "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong"
        assertTrue(Bip39WordList.isValidMnemonic(mnemonic))
    }

    @Test
    fun checksum_acceptsOfficialLegalWinner() {
        val mnemonic =
            "legal winner thank year wave sausage worth useful legal winner thank yellow"
        assertTrue(Bip39WordList.isValidMnemonic(mnemonic))
    }

    @Test
    fun seed_matchesOfficialVector0_TREZOR() {
        // entropy 00000000000000000000000000000000
        val mnemonic =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val expected =
            "c55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1c92f2cf141630c7a3c4ab7c81b2f001698e7463b04"
        val seed = Bip39WordList.mnemonicToSeed(mnemonic, "TREZOR")
        assertEquals(64, seed.size)
        assertEquals(expected, seed.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun seed_matchesOfficialVectorZoo_TREZOR() {
        val mnemonic = "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong"
        val expected =
            "ac27495480225222079d7be181583751e86f571027b0497b5b5d11218e0a8a13332572917f0f8e5a589620c6f15b11c61dee327651a14c34e18231052e48c069"
        val seed = Bip39WordList.mnemonicToSeed(mnemonic, "TREZOR")
        assertEquals(expected, seed.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun seed_matchesOfficialLegalWinner_TREZOR() {
        val mnemonic =
            "legal winner thank year wave sausage worth useful legal winner thank yellow"
        val expected =
            "2e8905819b8723fe2c1d161860e5ee1830318dbf49a83bd451cfb8440c28bd6fa457fe1296106559a3c80937a1c1069be3a3a5bd381ee6260e8d9739fce1f607"
        val seed = Bip39WordList.mnemonicToSeed(mnemonic, "TREZOR")
        assertEquals(expected, seed.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun seed_emptyPassphrase_isDeterministic64Bytes() {
        val mnemonic =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val seed = Bip39WordList.mnemonicToSeed(mnemonic, "")
        assertEquals(64, seed.size)
        // Different from TREZOR passphrase seed
        val withTrezor = Bip39WordList.mnemonicToSeed(mnemonic, "TREZOR")
        assertFalse(seed.contentEquals(withTrezor))
    }

    @Test
    fun normalize_collapsesWhitespace() {
        val messy =
            "  abandon   abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about  "
        assertTrue(Bip39WordList.isValidMnemonic(messy))
        val norm = Bip39WordList.normalizeMnemonic(messy)
        assertEquals(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
            norm
        )
    }

    @Test
    fun invalidLength_rejected() {
        assertFalse(Bip39WordList.isValidMnemonic(listOf("abandon", "ability")))
        assertFalse(Bip39WordList.isValidMnemonic(List(13) { "abandon" }))
    }

    @Test
    fun nonWordlistWord_rejected() {
        val words = MutableList(12) { "abandon" }
        words[11] = "notawordxyz"
        assertFalse(Bip39WordList.isValidMnemonic(words))
    }
}
