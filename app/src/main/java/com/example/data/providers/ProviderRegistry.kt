package com.example.data.providers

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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId, message = "Invalid BTC address")
        }
        val key = "btc:$address"
        if (!ProviderHttp.beginRequest(key)) {
            return BalanceResult(BalanceStatus.CANCELLED, address = address, network = networkId, message = "Duplicate in-flight")
        }
        return try {
            ProviderHttp.respectRateLimit("Bitcoin", 350)
            val outcome = ProviderHttp.withRetries {
                ProviderHttp.get(
                    "https://api.blockcypher.com/v1/btc/main/addrs/$address/balance",
                    mapOf("User-Agent" to "SeedRecovery/1.0")
                )
            }
            mapUtxoBalance(outcome, address, networkId, 1e8)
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
        return mapBlockCypherActivity(outcome, address, networkId, 1e8)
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

    override fun isValidAddress(address: String): Boolean = CashAddr.isValidFormat(address)

    override fun queryBalance(address: String): BalanceResult {
        if (!isValidAddress(address) && !address.startsWith("bitcoincash:")) {
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
        }
        ProviderHttp.respectRateLimit("Bitcoin Cash", 400)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.blockcypher.com/v1/bch/main/addrs/$address/balance",
                mapOf("User-Agent" to "SeedRecovery/1.0")
            )
        }
        return mapUtxoBalance(outcome, address, networkId, 1e8)
    }

    override fun queryActivity(address: String): ActivityResult {
        ProviderHttp.respectRateLimit("BCH-act", 400)
        val outcome = ProviderHttp.withRetries {
            ProviderHttp.get(
                "https://api.blockcypher.com/v1/bch/main/addrs/$address",
                mapOf("User-Agent" to "SeedRecovery/1.0")
            )
        }
        return mapBlockCypherActivity(outcome, address, networkId, 1e8)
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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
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
                            return BalanceResult(BalanceStatus.RPC_ERROR, address = address, network = networkId, message = json.optJSONObject("error")?.toString()?.take(120) ?: "rpc error")
                        }
                        val hex = json.optString("result", "")
                        if (hex.isBlank() || hex == "null") {
                            return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                        }
                        val wei = hex.removePrefix("0x").toBigIntegerOrNull(16)
                            ?: return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                        val eth = wei.toDouble() / 1e18
                        return if (eth > 0.0) {
                            BalanceResult(BalanceStatus.SUCCESS, eth, address, networkId)
                        } else {
                            BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                        }
                    } catch (e: Exception) {
                        return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId, message = e.message ?: "")
                    }
                }
                else -> {
                    val st = outcome.toBalanceStatus()
                    if (st != BalanceStatus.SUCCESS) {
                        // try next endpoint unless rate limited hard
                        if (st == BalanceStatus.RATE_LIMITED) {
                            return BalanceResult(st, address = address, network = networkId, message = "rate limited")
                        }
                        continue
                    }
                }
            }
        }
        return BalanceResult(BalanceStatus.NETWORK_ERROR, address = address, network = networkId, message = "All RPC endpoints failed")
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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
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
                            return BalanceResult(BalanceStatus.RPC_ERROR, address = address, network = networkId)
                        }
                        val lamports = json.optJSONObject("result")?.optLong("value", 0L) ?: return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                        val sol = lamports.toDouble() / 1e9
                        return if (sol > 0) BalanceResult(BalanceStatus.SUCCESS, sol, address, networkId)
                        else BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                    } catch (e: Exception) {
                        return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId, message = e.message ?: "")
                    }
                }
                else -> continue
            }
        }
        return BalanceResult(BalanceStatus.NETWORK_ERROR, address = address, network = networkId)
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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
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
                    if (data == null || data.length() == 0) {
                        // Account not found on-chain → confirmed zero for practical purposes
                        return BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId, message = "Account not found")
                    }
                    val sun = data.getJSONObject(0).optLong("balance", 0L)
                    val trx = sun.toDouble() / 1e6
                    if (trx > 0) BalanceResult(BalanceStatus.SUCCESS, trx, address, networkId)
                    else BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                } catch (e: Exception) {
                    BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId, message = e.message ?: "")
                }
            }
            else -> BalanceResult(outcome.toBalanceStatus(), address = address, network = networkId, message = outcome.toString().take(80))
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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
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
                        if (json.has("error")) return BalanceResult(BalanceStatus.RPC_ERROR, address = address, network = networkId)
                        val hex = json.optString("result", "")
                        if (hex.isBlank() || hex == "0x") return BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                        val raw = hex.removePrefix("0x").toBigIntegerOrNull(16)
                            ?: return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                        val units = raw.toDouble() / Math.pow(10.0, token.decimals.toDouble())
                        return if (units > 0) BalanceResult(BalanceStatus.SUCCESS, units, address, networkId)
                        else BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                    } catch (e: Exception) {
                        return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId, message = e.message ?: "")
                    }
                }
                else -> continue
            }
        }
        return BalanceResult(BalanceStatus.NETWORK_ERROR, address = address, network = networkId)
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
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
        }
        val param = try {
            val decoded = Base58.decode(address)
            decoded.copyOfRange(1, 21).joinToString("") { "%02x".format(it) }.padStart(64, '0')
        } catch (_: Exception) {
            return BalanceResult(BalanceStatus.INVALID_ADDRESS, address = address, network = networkId)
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
                    val arr = json.optJSONArray("constant_result")
                    if (arr == null || arr.length() == 0) {
                        return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                    }
                    val hex = arr.getString(0)
                    val raw = hex.toBigIntegerOrNull(16)
                        ?: return BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId)
                    val units = raw.toDouble() / Math.pow(10.0, token.decimals.toDouble())
                    if (units > 0) BalanceResult(BalanceStatus.SUCCESS, units, address, networkId)
                    else BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, networkId)
                } catch (e: Exception) {
                    BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = networkId, message = e.message ?: "")
                }
            }
            else -> BalanceResult(outcome.toBalanceStatus(), address = address, network = networkId)
        }
    }

    override fun queryActivity(address: String): ActivityResult {
        val bal = queryBalance(address)
        return ActivityResult(bal.status, address, networkId, balance = bal.balance, message = bal.message)
    }
}

private fun mapUtxoBalance(outcome: HttpOutcome, address: String, network: String, divisor: Double): BalanceResult {
    return when (outcome) {
        is HttpOutcome.Ok -> {
            try {
                val json = JSONObject(outcome.body)
                val sat = json.optLong("final_balance", 0L)
                val bal = sat.toDouble() / divisor
                if (bal > 0) BalanceResult(BalanceStatus.SUCCESS, bal, address, network)
                else BalanceResult(BalanceStatus.ZERO_BALANCE, 0.0, address, network)
            } catch (e: Exception) {
                BalanceResult(BalanceStatus.INVALID_RESPONSE, address = address, network = network, message = e.message ?: "")
            }
        }
        else -> BalanceResult(outcome.toBalanceStatus(), address = address, network = network, message = outcome.toString().take(80), httpCode = (outcome as? HttpOutcome.HttpError)?.code)
    }
}

private fun mapBlockCypherActivity(outcome: HttpOutcome, address: String, network: String, divisor: Double): ActivityResult {
    return when (outcome) {
        is HttpOutcome.Ok -> {
            try {
                val json = JSONObject(outcome.body)
                val nTx = if (json.has("n_tx")) json.optInt("n_tx") else null
                val totalRec = if (json.has("total_received")) json.optLong("total_received").toDouble() / divisor else null
                val bal = if (json.has("final_balance")) json.optLong("final_balance").toDouble() / divisor else null
                // BlockCypher may include tx refs with confirmed times — only use if present
                var lastUnix: Long? = null
                val txs = json.optJSONArray("txrefs")
                if (txs != null && txs.length() > 0) {
                    val conf = txs.getJSONObject(0).optString("confirmed", "")
                    if (conf.isNotBlank()) {
                        // ISO-8601 → leave as message only if parse fails
                        lastUnix = null // keep unknown unless we parse reliably
                    }
                }
                ActivityResult(
                    status = BalanceStatus.SUCCESS,
                    address = address,
                    network = network,
                    txCount = nTx,
                    totalReceived = totalRec,
                    balance = bal,
                    firstSeenUnix = null,
                    lastSeenUnix = lastUnix,
                    message = if (nTx == 0) "Sin transacciones (verificado)" else "Datos de BlockCypher"
                )
            } catch (e: Exception) {
                ActivityResult(BalanceStatus.INVALID_RESPONSE, address, network, message = e.message ?: "")
            }
        }
        else -> ActivityResult(outcome.toBalanceStatus(), address, network, message = outcome.toString().take(80))
    }
}
