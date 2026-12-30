package com.example.data.remote

import com.example.data.Bip39WordList
import com.example.data.CashAddr
import com.example.data.TronAddress
import com.example.data.providers.BalanceResult
import com.example.data.providers.BalanceStatus
import com.example.data.providers.KeyDerivation
import com.example.data.providers.ProviderRegistry
import org.bitcoinj.core.LegacyAddress
import org.bitcoinj.core.NetworkParameters
import org.bitcoinj.core.SegwitAddress
import org.bitcoinj.params.MainNetParams
import java.math.BigDecimal

/**
 * Orchestrates: valid mnemonic → derive addresses → BlockchainApiClient balances (+ optional USD).
 */
object WalletScannerRepository {

    data class ChainHit(
        val symbol: String,
        val networkLabel: String,
        val address: String,
        val balance: BalanceResult,
        val usdEstimate: BigDecimal? = null
    )

    data class PhraseEvaluation(
        val phrase: String,
        val validMnemonic: Boolean,
        val hits: List<ChainHit>,
        val errors: List<String>,
        val pricesOk: Boolean
    )

    private val params: NetworkParameters = MainNetParams.get()

    /**
     * Evaluate one BIP-39 phrase across configured chains using BlockchainApiClient.
     */
    fun evaluateCandidatePhrase(
        phrase: String,
        passphrase: String = "",
        includeUsd: Boolean = true
    ): PhraseEvaluation {
        val words = phrase.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (!Bip39WordList.isValidMnemonic(words)) {
            return PhraseEvaluation(phrase, false, emptyList(), listOf("Invalid BIP-39 mnemonic"), false)
        }
        val mnemonic = words.joinToString(" ")
        val errors = mutableListOf<String>()
        val hits = mutableListOf<ChainHit>()
        val prices = if (includeUsd) BlockchainApiClient.getLivePrices() else BlockchainApiClient.LivePrices()

        fun add(symbol: String, label: String, address: String) {
            if (address.startsWith("error:") || address.isBlank()) {
                errors.add("$label: derivation failed ($address)")
                return
            }
            // Prefer ApiClient; fall back to ProviderRegistry only if symbol unsupported there is fine
            val bal = BlockchainApiClient.getBalance(symbol, address)
            if (bal.status == BalanceStatus.UNSUPPORTED_NETWORK) {
                val provider = ProviderRegistry.get(label) ?: ProviderRegistry.get(symbol)
                if (provider != null) {
                    val pBal = provider.queryBalance(address)
                    maybeAdd(hits, symbol, label, address, pBal, prices)
                    return
                }
            }
            maybeAdd(hits, symbol, label, address, bal, prices)
            if (!bal.isConfirmedBalance) {
                errors.add("$label/$address: ${bal.status.name} ${bal.message}".take(120))
            }
        }

        try {
            val master = KeyDerivation.masterKey(mnemonic, passphrase)

            // BTC BIP44/49/84
            try {
                val k44 = KeyDerivation.bip44Key(master, coinType = 0, purpose = 44)
                val legacy = LegacyAddress.fromKey(params, k44).toString()
                add("BTC", "Bitcoin/BIP44", legacy)
            } catch (e: Exception) {
                errors.add("BTC BIP44: ${e.message?.take(40)}")
            }
            try {
                val k84 = KeyDerivation.bip44Key(master, coinType = 0, purpose = 84)
                val native = SegwitAddress.fromKey(params, k84).toString()
                add("BTC", "Bitcoin/BIP84", native)
            } catch (e: Exception) {
                errors.add("BTC BIP84: ${e.message?.take(40)}")
            }

            // LTC coin type 2
            try {
                val ltcKey = KeyDerivation.bip44Key(master, coinType = 2, purpose = 44)
                // Litecoin mainnet uses different params; export pubkey hash as legacy-style via same key bytes
                // Use bitcoinj Address with LTC version is complex; use Explorer-friendly: many tools accept BTC-format
                // Prefer deriving with same hash160 and LTC version 0x30 — via manual Base58 if needed.
                val ltcAddr = deriveAltcoinLegacy(ltcKey.pubKey, version = 0x30)
                add("LTC", "Litecoin", ltcAddr)
            } catch (e: Exception) {
                errors.add("LTC: ${e.message?.take(40)}")
            }

            // DOGE coin type 3, version 0x1e
            try {
                val dogeKey = KeyDerivation.bip44Key(master, coinType = 3, purpose = 44)
                val dogeAddr = deriveAltcoinLegacy(dogeKey.pubKey, version = 0x1e)
                add("DOGE", "Dogecoin", dogeAddr)
            } catch (e: Exception) {
                errors.add("DOGE: ${e.message?.take(40)}")
            }

            // BCH
            try {
                val bchKey = KeyDerivation.bip44Key(master, coinType = 145, purpose = 44)
                val hash160 = org.bitcoinj.core.Utils.sha256hash160(bchKey.pubKey)
                val cash = CashAddr.encodeP2pkh(hash160, "bitcoincash")
                add("BCH", "Bitcoin Cash", cash)
            } catch (e: Exception) {
                errors.add("BCH: ${e.message?.take(40)}")
            }

            // ETH + USDT ERC-20 (same address)
            try {
                val ethKey = KeyDerivation.bip44Key(master, coinType = 60, purpose = 44)
                val ethAddr = KeyDerivation.ethAddress(ethKey)
                add("ETH", "Ethereum", ethAddr)
                add("USDT", "USDT ERC-20", ethAddr)
            } catch (e: Exception) {
                errors.add("ETH: ${e.message?.take(40)}")
            }

            // TRX + USDT TRC-20
            try {
                val seed = Bip39WordList.mnemonicToSeed(mnemonic, passphrase)
                // Prefer existing Tron derivation if available via provider
                val trxProvider = ProviderRegistry.get("TRX")
                val trxAddr = trxProvider?.deriveAddress(mnemonic, passphrase)
                    ?: run {
                        // Fallback: use TronAddress helpers if seed-based exists
                        try {
                            // secp256k1 path same as ETH then Tron address encode — via KeyDerivation if present
                            val ethKey = KeyDerivation.bip44Key(master, coinType = 195, purpose = 44)
                            // Tron uses keccak of pubkey with 0x41 prefix — TronAddress module
                            TronAddress.fromDeterministicKey(ethKey)
                        } catch (e: Exception) {
                            "error:${e.message?.take(20)}"
                        }
                    }
                add("TRX", "TRX", trxAddr)
                add("USDT_TRC20", "USDT TRC-20", trxAddr)
            } catch (e: Exception) {
                errors.add("TRX: ${e.message?.take(40)}")
            }

            // Solana still via provider (not in ApiClient symbol list as primary)
            try {
                val sol = ProviderRegistry.get("Solana")?.deriveAddress(mnemonic, passphrase)
                if (sol != null && !sol.startsWith("error:")) {
                    val bal = ProviderRegistry.get("Solana")!!.queryBalance(sol)
                    maybeAdd(hits, "SOL", "Solana", sol, bal, prices)
                }
            } catch (e: Exception) {
                errors.add("SOL: ${e.message?.take(40)}")
            }
        } catch (e: Exception) {
            errors.add("master: ${e.message?.take(60)}")
        }

        return PhraseEvaluation(
            phrase = mnemonic,
            validMnemonic = true,
            hits = hits,
            errors = errors,
            pricesOk = prices.ok
        )
    }

    private fun maybeAdd(
        hits: MutableList<ChainHit>,
        symbol: String,
        label: String,
        address: String,
        bal: BalanceResult,
        prices: BlockchainApiClient.LivePrices
    ) {
        val usd = if (bal.hasPositiveBalance && bal.balance != null) {
            BlockchainApiClient.estimateUsd(symbol, bal.balance, prices)
        } else null
        hits.add(ChainHit(symbol, label, address, bal, usd))
    }

    /** Legacy Base58Check P2PKH for altcoins (LTC 0x30, DOGE 0x1e). */
    private fun deriveAltcoinLegacy(pubKey: ByteArray, version: Int): String {
        val hash160 = org.bitcoinj.core.Utils.sha256hash160(pubKey)
        val payload = ByteArray(21)
        payload[0] = version.toByte()
        System.arraycopy(hash160, 0, payload, 1, 20)
        return com.example.data.Base58.encodeCheck(payload)
    }
}
