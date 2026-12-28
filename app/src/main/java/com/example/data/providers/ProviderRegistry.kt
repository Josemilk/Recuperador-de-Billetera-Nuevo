package com.example.data.providers

import java.math.BigDecimal
import java.math.BigInteger

import com.example.data.Base58
import com.example.data.Bip39WordList
import com.example.data.CashAddr
import com.example.data.Erc20Token
import com.example.data.SolanaAddress
import com.example.data.TronAddress
import com.example.data.Trc20Token
import org.json.JSONArray
import org.json.JSONObject

object ProviderRegistry {
    private val providers: Map<String, BlockchainProvider> = listOf(
        BitcoinProvider,
        BitcoinCashProvider,
        EthereumProvider,
        EthereumClassicProvider,
        ArbitrumProvider,
        SolanaProvider,
        TronProvider,
        UsdtErc20Provider,
        UsdtTrc20Provider
    ).associateBy { it.networkId }

    fun get(networkId: String): BlockchainProvider? = providers[networkId]

    fun all(): Collection<BlockchainProvider> = providers.values

    val networkIds: List<String> = providers.keys.toList()
}

/** Shared BIP-32 master from mnemonic for bitcoinj-based chains. */
internal object KeyDerivation {
    fun masterKey(mnemonic: String, passphrase: String): org.bitcoinj.crypto.DeterministicKey {
        val words = Bip39WordList.normalizeMnemonic(mnemonic).split(" ")
        val seed = org.bitcoinj.wallet.DeterministicSeed(words, null, passphrase, 0L)
        return org.bitcoinj.crypto.HDKeyDerivation.createMasterPrivateKey(seed.seedBytes)
    }

    fun bip44Key(master: org.bitcoinj.crypto.DeterministicKey, coinType: Int, purpose: Int = 44): org.bitcoinj.crypto.DeterministicKey {
        val p = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(master, org.bitcoinj.crypto.ChildNumber(purpose, true))
        val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(p, org.bitcoinj.crypto.ChildNumber(coinType, true))
        val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
        val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
        return org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
    }

    fun ethAddress(key: org.bitcoinj.crypto.DeterministicKey): String {
        val pub = key.pubKeyPoint.getEncoded(false)
        val digest = org.bouncycastle.crypto.digests.KeccakDigest(256)
        digest.update(pub, 1, 64)
        val out = ByteArray(32)
        digest.doFinal(out, 0)
        val hex = out.copyOfRange(12, 32).joinToString("") { "%02x".format(it) }
        // EIP-55
        val hash = ByteArray(32)
        val d2 = org.bouncycastle.crypto.digests.KeccakDigest(256)
        d2.update(hex.toByteArray(Charsets.US_ASCII), 0, hex.length)
        d2.doFinal(hash, 0)
        val sb = StringBuilder("0x")
        for (i in hex.indices) {
            val n = (hash[i / 2].toInt() ushr (if (i % 2 == 0) 4 else 0)) and 0x0f
            sb.append(if (n >= 8) hex[i].uppercaseChar() else hex[i])
        }
        return sb.toString()
    }
}

object BitcoinProvider : BlockchainProvider {
    override val networkId = "Bitcoin"

    override fun deriveAddress(mnemonic: String, passphrase: String): String {
        return try {
            val master = KeyDerivation.masterKey(mnemonic, passphrase)
            // Prefer BIP84 native segwit for display
            val key84 = KeyDerivation.bip44Key(master, coinType = 0, purpose = 84)
            org.bitcoinj.core.SegwitAddress.fromKey(org.bitcoinj.params.MainNetParams.get(), key84).toString()
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    fun deriveAll(mnemonic: String, passphrase: String): List<Pair<String, String>> {
        val master = KeyDerivation.masterKey(mnemonic, passphrase)
        val params = org.bitcoinj.params.MainNetParams.get()
        val out = mutableListOf<Pair<String, String>>()
        try {
            val k44 = KeyDerivation.bip44Key(master, 0, 44)
            out += "BIP44" to org.bitcoinj.core.LegacyAddress.fromKey(params, k44).toString()
        } catch (_: Exception) {}
        try {
            val k84 = KeyDerivation.bip44Key(master, 0, 84)
            out += "BIP84" to org.bitcoinj.core.SegwitAddress.fromKey(params, k84).toString()
        } catch (_: Exception) {}
        return out
    }

    override fun isValidAddress(address: String): Boolean {
        return try {
            org.bitcoinj.core.Address.fromString(org.bitcoinj.params.MainNetParams.get(), address)
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId, "Invalid BTC address")
        }
        val key = "btc:$address"
        if (!ProviderHttp.beginRequest(key)) {
            return BalanceResult.error(BalanceStatus.CANCELLED, address, networkId, "Duplicate in-flight")
        }
        return try {
            ProviderHttp.respectRateLimit("Bitcoin", 350)
            val outcome = ProviderHttp.withRetries {
                ProviderHttp.get(
                    "https://api.blockcypher.com/v1/btc/main/addrs/$address/balance",
                    mapOf("User-Agent" to "SeedRecovery/1.0")
                )
            }
            mapUtxoBalance(outcome, address, networkId, 8)
        } finally {
            ProviderHttp.endRequest(key)
        }
    }

    override fun queryActivity(address: String): ActivityResult {
        if (!isValidAddress(address)) {
            return ActivityResult(BalanceStatus.INVALID_ADDRESS, address, networkId, message = "Invalid address")
        }
        ProviderHttp.respectRateLimit("Bitcoin-act", 400)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.blockcypher.com/v1/btc/main/addrs/$address",
                mapOf("User-Agent" to "SeedRecovery/1.0")
            )
        }
        return mapBlockCypherActivity(outcome, address, networkId, 8)
    }
}

object BitcoinCashProvider : BlockchainProvider {
    override val networkId = "Bitcoin Cash"

    override fun deriveAddress(mnemonic: String, passphrase: String): String {
        return try {
            val master = KeyDerivation.masterKey(mnemonic, passphrase)
            val key = KeyDerivation.bip44Key(master, coinType = 145, purpose = 44)
            val hash160 = org.bitcoinj.core.Utils.sha256hash160(key.pubKey)
            CashAddr.encodeP2pkh(hash160, "bitcoincash")
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    override fun isValidAddress(address: String): Boolean = CashAddr.isValid(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address) && !address.startsWith("bitcoincash:")) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        if (!CashAddr.isValid(address) && !address.startsWith("bitcoincash:", true)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId, "Invalid CashAddr")
        }
        val apiAddr = CashAddr.forApi(address)
        ProviderHttp.respectRateLimit("Bitcoin Cash", 400)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.blockcypher.com/v1/bch/main/addrs/$apiAddr/balance",
                mapOf("User-Agent" to "SeedRecovery/1.0")
            )
        }
        return mapUtxoBalance(outcome, address, networkId, 8)
    }

    override fun queryActivity(address: String): ActivityResult {
        ProviderHttp.respectRateLimit("BCH-act", 400)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.blockcypher.com/v1/bch/main/addrs/$address",
                mapOf("User-Agent" to "SeedRecovery/1.0")
            )
        }
        return mapBlockCypherActivity(outcome, address, networkId, 8)
    }
}

abstract class EvmProvider(
    override val networkId: String,
    private val coinType: Int,
    private val chainId: Long,
    private val endpoints: List<String>
) : BlockchainProvider {

    override fun deriveAddress(mnemonic: String, passphrase: String): String {
        return try {
            val master = KeyDerivation.masterKey(mnemonic, passphrase)
            KeyDerivation.ethAddress(KeyDerivation.bip44Key(master, coinType))
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    override fun isValidAddress(address: String): Boolean {
        val a = address.removePrefix("0x").removePrefix("0X")
        return a.length == 40 && a.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        ProviderHttp.respectRateLimit(networkId, 280)
        for (endpoint in endpoints) {
            val cid = ethChainId(endpoint) ?: continue
            if (cid != chainId) continue
            val payload =
                """{"jsonrpc":"2.0","method":"eth_getBalance","params":["$address","latest"],"id":1}"""
            val outcome = ProviderHttp.withRetries {
                ProviderHttp.postJson(endpoint, payload)
            }
            when (outcome) {
                is HttpOutcome.Ok -> {
                    try {
                        val json = JSONObject(outcome.body)
                        if (json.has("error")) {
                            return BalanceResult.error(
                                BalanceStatus.RPC_ERROR, address, networkId,
                                json.optJSONObject("error")?.toString()?.take(120) ?: "rpc error"
                            )
                        }
                        if (!json.has("result") || json.isNull("result")) {
                            return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing result")
                        }
                        val hex = json.getString("result")
                        if (hex.isBlank() || hex == "null") {
                            return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Empty result")
                        }
                        val wei = hex.removePrefix("0x").toBigIntegerOrNull(16)
                            ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Invalid hex balance")
                        val status = if (wei > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                        return BalanceResult.fromRaw(status, wei, 18, address, networkId)
                    } catch (e: Exception) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, e.message ?: "")
                    }
                }
                else -> {
                    val st = outcome.toBalanceStatus()
                    if (st != BalanceStatus.SUCCESS) {
                        // try next endpoint unless rate limited hard
                        if (st == BalanceStatus.RATE_LIMITED) {
                            return BalanceResult.error(st, address, networkId, "rate limited")
                        }
                        continue
                    }
                }
            }
        }
        return BalanceResult.error(BalanceStatus.NETWORK_ERROR, address, networkId, "All RPC endpoints failed")
    }

    override fun queryActivity(address: String): ActivityResult {
        // EVM public RPCs do not expose first-tx timestamps without an indexer.
        // Only return what we can verify: current balance via eth_getBalance.
        val bal = queryBalance(address)
        return ActivityResult(
            status = bal.status,
            address = address,
            network = networkId,
            balance = bal.balance,
            txCount = null,
            totalReceived = null,
            firstSeenUnix = null,
            lastSeenUnix = null,
            message = when (bal.status) {
                BalanceStatus.SUCCESS, BalanceStatus.ZERO_BALANCE ->
                    "Saldo verificado; historial de txs no disponible sin indexador"
                else -> bal.message.ifBlank { bal.status.name }
            }
        )
    }

    private fun ethChainId(endpoint: String): Long? {
        ProviderHttp.getCachedChainId(endpoint)?.let { return it }
        val payload = """{"jsonrpc":"2.0","method":"eth_chainId","params":[],"id":1}"""
        return when (val o = ProviderHttp.postJson(endpoint, payload)) {
            is HttpOutcome.Ok -> {
                try {
                    val hex = JSONObject(o.body).optString("result", "")
                    val id = hex.removePrefix("0x").toLongOrNull(16)
                    if (id != null) ProviderHttp.putCachedChainId(endpoint, id)
                    id
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        }
    }
}

/** Cached balance query — skips HTTP when a definitive result is still fresh. */
fun BlockchainProvider.queryBalanceCached(address: String): BalanceResult {
    ProviderHttp.getCachedBalance(networkId, address)?.let { return it }
    val result = queryBalance(address)
    ProviderHttp.putCachedBalance(networkId, address, result)
    return result
}

/** Cached address derivation — same mnemonic always yields same address. */
fun BlockchainProvider.deriveAddressCached(mnemonic: String, passphrase: String = ""): String {
    val key = "$networkId|${mnemonic.trim().lowercase()}|$passphrase"
    ProviderHttp.getCachedAddress(key)?.let { return it }
    val addr = deriveAddress(mnemonic, passphrase)
    ProviderHttp.putCachedAddress(key, addr)
    return addr
}


object EthereumProvider : EvmProvider(
    "Ethereum", 60, 1L,
    listOf("https://cloudflare-eth.com", "https://rpc.ankr.com/eth", "https://ethereum.publicnode.com")
)

object EthereumClassicProvider : EvmProvider(
    "Ethereum Classic", 61, 61L,
    listOf("https://etc.rivet.link", "https://rpc.ankr.com/etc", "https://etc.mytokenpocket.vip")
)

object ArbitrumProvider : EvmProvider(
    "Arbitrum", 60, 42161L,
    listOf("https://arb1.arbitrum.io/rpc", "https://rpc.ankr.com/arbitrum", "https://arbitrum-one.publicnode.com")
)

object SolanaProvider : BlockchainProvider {
    override val networkId = "Solana"

    override fun deriveAddress(mnemonic: String, passphrase: String): String {
        return try {
            val seed = Bip39WordList.mnemonicToSeed(mnemonic, passphrase)
            SolanaAddress.fromSeed(seed)
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    override fun isValidAddress(address: String): Boolean = SolanaAddress.isValidAddress(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        ProviderHttp.respectRateLimit("Solana", 200)
        val payload = """{"jsonrpc":"2.0","id":1,"method":"getBalance","params":["$address"]}"""
        val endpoints = listOf(
            "https://api.mainnet-beta.solana.com",
            "https://rpc.ankr.com/solana",
            "https://solana-rpc.publicnode.com"
        )
        for (ep in endpoints) {
            when (val o = ProviderHttp.withRetries { ProviderHttp.postJson(ep, payload) }) {
                is HttpOutcome.Ok -> {
                    try {
                        val json = JSONObject(o.body)
                        if (json.has("error")) {
                            return BalanceResult.error(BalanceStatus.RPC_ERROR, address, networkId, "RPC error")
                        }
                        val result = json.optJSONObject("result")
                            ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing result")
                        if (!result.has("value") || result.isNull("value")) {
                            return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing value")
                        }
                        val lamports = BigInteger.valueOf(result.getLong("value"))
                        val status = if (lamports > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                        return BalanceResult.fromRaw(status, lamports, 9, address, networkId)
                    } catch (e: Exception) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, e.message ?: "")
                    }
                }
                else -> continue
            }
        }
        return BalanceResult.error(BalanceStatus.NETWORK_ERROR, address, networkId)
    }

    override fun queryActivity(address: String): ActivityResult {
        val bal = queryBalance(address)
        return ActivityResult(
            status = bal.status,
            address = address,
            network = networkId,
            balance = bal.balance,
            message = if (bal.isConfirmedBalance) "Saldo verificado; timestamps de cuenta no consultados" else bal.message
        )
    }
}

object TronProvider : BlockchainProvider {
    override val networkId = "TRX"

    override fun deriveAddress(mnemonic: String, passphrase: String): String {
        return try {
            val master = KeyDerivation.masterKey(mnemonic, passphrase)
            TronAddress.fromDeterministicKey(KeyDerivation.bip44Key(master, 195))
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    override fun isValidAddress(address: String): Boolean = TronAddress.isValidAddress(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        ProviderHttp.respectRateLimit("TRX", 350)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.trongrid.io/v1/accounts/$address",
                mapOf("Accept" to "application/json", "User-Agent" to "SeedRecovery/1.0")
            )
        }
        return when (outcome) {
            is HttpOutcome.Ok -> {
                try {
                    val json = JSONObject(outcome.body)
                    val data = json.optJSONArray("data")
                    if (data == null) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing data array")
                    }
                    if (data.length() == 0) {
                        // TronGrid returns empty data when account never received TRX — treat as verified zero
                        return BalanceResult.fromRaw(BalanceStatus.ZERO_BALANCE, BigInteger.ZERO, 6, address, networkId, "Account not found (empty data)")
                    }
                    val acc = data.getJSONObject(0)
                    if (!acc.has("balance")) {
                        // Account object without balance field is incomplete
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing balance field")
                    }
                    val sun = BigInteger.valueOf(acc.getLong("balance"))
                    val status = if (sun > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                    BalanceResult.fromRaw(status, sun, 6, address, networkId)
                } catch (e: Exception) {
                    BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, e.message ?: "")
                }
            }
            else -> BalanceResult.error(outcome.toBalanceStatus(), address, networkId, outcome.toString().take(80))
        }
    }

    override fun queryActivity(address: String): ActivityResult {
        val bal = queryBalance(address)
        return ActivityResult(bal.status, address, networkId, balance = bal.balance, message = bal.message)
    }
}

object UsdtErc20Provider : BlockchainProvider {
    override val networkId = "USDT ERC-20"
    private val token = Erc20Token.USDT_ETHEREUM

    override fun deriveAddress(mnemonic: String, passphrase: String) =
        EthereumProvider.deriveAddress(mnemonic, passphrase)

    override fun isValidAddress(address: String) = EthereumProvider.isValidAddress(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        val holder = address.removePrefix("0x").removePrefix("0X").lowercase()
        val data = "0x70a08231000000000000000000000000$holder"
        val call = JSONObject().put("to", token.contract).put("data", data)
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "eth_call")
            .put("params", JSONArray().put(call).put("latest"))
            .put("id", 1)
            .toString()
        ProviderHttp.respectRateLimit(networkId, 300)
        for (ep in token.rpcEndpoints) {
            when (val o = ProviderHttp.withRetries { ProviderHttp.postJson(ep, payload) }) {
                is HttpOutcome.Ok -> {
                    try {
                        val json = JSONObject(o.body)
                        if (json.has("error")) {
                            return BalanceResult.error(BalanceStatus.RPC_ERROR, address, networkId, "eth_call error")
                        }
                        if (!json.has("result") || json.isNull("result")) {
                            return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing result")
                        }
                        val hex = json.getString("result")
                        if (hex.isBlank() || hex == "null") {
                            return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Empty result")
                        }
                        // "0x" or "0x0..." with all zeros is a valid zero balance from eth_call
                        val raw = hex.removePrefix("0x").ifEmpty { "0" }.toBigIntegerOrNull(16)
                            ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Invalid hex")
                        val status = if (raw > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                        return BalanceResult.fromRaw(status, raw, token.decimals, address, networkId)
                    } catch (e: Exception) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, e.message ?: "")
                    }
                }
                else -> continue
            }
        }
        return BalanceResult.error(BalanceStatus.NETWORK_ERROR, address, networkId)
    }

    override fun queryActivity(address: String): ActivityResult {
        val bal = queryBalance(address)
        return ActivityResult(bal.status, address, networkId, balance = bal.balance, message = "Token balance only; no tx index")
    }
}

object UsdtTrc20Provider : BlockchainProvider {
    override val networkId = "USDT TRC-20"
    private val token = Trc20Token.USDT_TRON

    override fun deriveAddress(mnemonic: String, passphrase: String) =
        TronProvider.deriveAddress(mnemonic, passphrase)

    override fun isValidAddress(address: String) = TronProvider.isValidAddress(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address)) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        val param = try {
            val decoded = Base58.decode(address)
            decoded.copyOfRange(1, 21).joinToString("") { "%02x".format(it) }.padStart(64, '0')
        } catch (_: Exception) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, networkId)
        }
        val body = JSONObject()
            .put("owner_address", address)
            .put("contract_address", token.contractBase58)
            .put("function_selector", "balanceOf(address)")
            .put("parameter", param)
            .put("visible", true)
            .toString()
        ProviderHttp.respectRateLimit(networkId, 350)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.postJson("https://api.trongrid.io/wallet/triggerconstantcontract", body)
        }
        return when (outcome) {
            is HttpOutcome.Ok -> {
                try {
                    val json = JSONObject(outcome.body)
                    if (json.has("result") && json.optJSONObject("result")?.optBoolean("result") == false) {
                        val msg = json.optJSONObject("result")?.optString("message") ?: "contract call failed"
                        return BalanceResult.error(BalanceStatus.RPC_ERROR, address, networkId, msg.take(120))
                    }
                    val arr = json.optJSONArray("constant_result")
                    if (arr == null) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Missing constant_result")
                    }
                    if (arr.length() == 0) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Empty constant_result")
                    }
                    val hex = arr.getString(0)
                    if (hex.isBlank()) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Blank constant_result")
                    }
                    val raw = hex.toBigIntegerOrNull(16)
                        ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, "Invalid hex in constant_result")
                    val status = if (raw > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                    BalanceResult.fromRaw(status, raw, token.decimals, address, networkId)
                } catch (e: Exception) {
                    BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, networkId, e.message ?: "")
                }
            }
            else -> BalanceResult.error(outcome.toBalanceStatus(), address, networkId, outcome.toString().take(80))
        }
    }

    override fun queryActivity(address: String): ActivityResult {
        val bal = queryBalance(address)
        return ActivityResult(bal.status, address, networkId, balance = bal.balance, message = bal.message)
    }
}

private fun mapUtxoBalance(outcome: HttpOutcome, address: String, network: String, decimals: Int): BalanceResult {
    return when (outcome) {
        is HttpOutcome.Ok -> {
            try {
                val json = JSONObject(outcome.body)
                // Missing field => INVALID_RESPONSE, never silent zero
                if (!json.has("final_balance") || json.isNull("final_balance")) {
                    return BalanceResult.error(
                        BalanceStatus.INVALID_RESPONSE, address, network,
                        message = "Missing final_balance in provider response"
                    )
                }
                val sat = json.getLong("final_balance")
                val raw = BigInteger.valueOf(sat)
                val status = if (raw > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                BalanceResult.fromRaw(status, raw, decimals, address, network)
            } catch (e: Exception) {
                BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, e.message ?: "")
            }
        }
        else -> BalanceResult.error(
            outcome.toBalanceStatus(), address, network,
            outcome.toString().take(80),
            httpCode = (outcome as? HttpOutcome.HttpError)?.code
        )
    }
}

private fun mapBlockCypherActivity(outcome: HttpOutcome, address: String, network: String, decimals: Int): ActivityResult {
    return when (outcome) {
        is HttpOutcome.Ok -> {
            try {
                val json = JSONObject(outcome.body)
                val nTx = if (json.has("n_tx") && !json.isNull("n_tx")) json.getInt("n_tx") else null
                val totalRec = if (json.has("total_received") && !json.isNull("total_received")) {
                    BigDecimal(json.getLong("total_received")).movePointLeft(decimals)
                } else null
                val bal = if (json.has("final_balance") && !json.isNull("final_balance")) {
                    BigDecimal(json.getLong("final_balance")).movePointLeft(decimals)
                } else null
                // Require at least one verified field
                if (nTx == null && bal == null && totalRec == null) {
                    return ActivityResult(
                        BalanceStatus.INVALID_RESPONSE, address, network,
                        message = "Incomplete BlockCypher payload"
                    )
                }
                ActivityResult(
                    status = BalanceStatus.SUCCESS,
                    address = address,
                    network = network,
                    txCount = nTx,
                    totalReceived = totalRec,
                    balance = bal,
                    firstSeenUnix = null,
                    lastSeenUnix = null,
                    message = when {
                        nTx == 0 -> "Sin transacciones (verificado)"
                        else -> "Datos de BlockCypher"
                    }
                )
            } catch (e: Exception) {
                ActivityResult(BalanceStatus.INVALID_RESPONSE, address, network, message = e.message ?: "")
            }
        }
        else -> ActivityResult(outcome.toBalanceStatus(), address, network, message = outcome.toString().take(80))
    }
}
