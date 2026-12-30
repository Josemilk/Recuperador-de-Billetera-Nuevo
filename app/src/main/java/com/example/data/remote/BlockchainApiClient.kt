package com.example.data.remote

import com.example.data.Erc20Token
import com.example.data.providers.BalanceResult
import com.example.data.providers.BalanceStatus
import com.example.data.providers.HttpOutcome
import com.example.data.providers.ProviderHttp
import com.example.data.providers.toBalanceStatus
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified blockchain HTTP client using the documented public endpoints.
 *
 * Chain endpoints:
 * - BTC: mempool.space · blockstream.info
 * - LTC: litecoinspace.org · Blockchair fallback
 * - ETH: ethereum-rpc.publicnode.com · eth.llamarpc.com
 * - DOGE: BlockCypher
 * - BCH: Blockchair
 * - TRX: TronGrid v1/accounts
 * - USDT ERC-20: ETH RPCs + eth_call
 * - USDT TRC-20: TronGrid trc20 field
 * - USD prices: CoinGecko
 *
 * Never maps transport/RPC failures to confirmed zero balance.
 */
object BlockchainApiClient {

    private val lastRateLimitAt = ConcurrentHashMap<String, Long>()
    private val globalLastRateLimitAt = AtomicLong(0L)

    fun lastRateLimitAtMs(symbol: String? = null): Long {
        return if (symbol == null) globalLastRateLimitAt.get()
        else lastRateLimitAt[symbol.uppercase()] ?: 0L
    }

    fun isInBackoff(symbol: String, windowMs: Long = 15_000L): Boolean {
        val t = lastRateLimitAt[symbol.uppercase()] ?: return false
        return System.currentTimeMillis() - t < windowMs
    }

    private fun markRateLimited(symbol: String, retryAfterSec: Long? = null) {
        val extra = (retryAfterSec ?: 5) * 1000L
        val until = System.currentTimeMillis() + extra
        lastRateLimitAt[symbol.uppercase()] = until
        globalLastRateLimitAt.set(until)
        ProviderHttp.penalizeProvider("api-$symbol", extra)
    }

    /**
     * @param symbol canonical: BTC, LTC, ETH, DOGE, BCH, TRX, USDT, USDT_TRC20
     */
    fun getBalance(symbol: String, address: String): BalanceResult {
        val sym = symbol.uppercase().replace(' ', '_')
        if (address.isBlank() || address.startsWith("error:")) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, sym, "empty/error address")
        }
        if (isInBackoff(sym)) {
            return BalanceResult.error(BalanceStatus.RATE_LIMITED, address, sym, "client backoff active")
        }
        return when (sym) {
            "BTC", "BITCOIN" -> queryBtcLike(
                sym = "BTC",
                address = address,
                primary = "https://mempool.space/api/address/$address",
                fallback = "https://blockstream.info/api/address/$address"
            )
            "LTC", "LITECOIN" -> queryLtc(address)
            "DOGE", "DOGECOIN" -> queryBlockCypherBalance("DOGE", "doge", address, 8)
            "BCH", "BITCOIN_CASH", "BITCOINCASH" -> queryBch(address)
            "ETH", "ETHEREUM" -> queryEthBalance(address)
            "TRX", "TRON" -> queryTrx(address)
            "USDT", "USDT_ERC20", "USDT-ERC-20", "USDT_ERC-20" -> queryUsdtErc20(address)
            "USDT_TRC20", "USDT-TRC-20", "USDT_TRC-20", "USDT_TRON" -> queryUsdtTrc20(address)
            else -> BalanceResult.error(BalanceStatus.UNSUPPORTED_NETWORK, address, sym, "Unsupported symbol $sym")
        }
    }

    // ---------- BTC / Esplora-style ----------

    private fun queryBtcLike(
        sym: String,
        address: String,
        primary: String,
        fallback: String
    ): BalanceResult {
        val errors = mutableListOf<String>()
        for (url in listOf(primary, fallback)) {
            val host = url.substringAfter("://").substringBefore("/")
            ProviderHttp.respectRateLimit("api-$sym-$host", 350)
            when (val o = ProviderHttp.get(url, mapOf("User-Agent" to "SeedRecovery/1.0"))) {
                is HttpOutcome.Ok -> {
                    val parsed = parseEsploraAddress(o.body, address, sym, host)
                    if (parsed.status == BalanceStatus.SUCCESS || parsed.status == BalanceStatus.ZERO_BALANCE) {
                        return parsed
                    }
                    errors.add("$host: ${parsed.message.ifBlank { parsed.status.name }}")
                }
                is HttpOutcome.RateLimited -> {
                    markRateLimited(sym, o.retryAfterSec)
                    errors.add("$host: RATE_LIMITED")
                }
                else -> errors.add("$host: ${o.toString().take(60)}")
            }
        }
        return BalanceResult.error(
            if (errors.any { "RATE_LIMITED" in it }) BalanceStatus.RATE_LIMITED else BalanceStatus.NETWORK_ERROR,
            address, sym, errors.joinToString(" | ").take(240)
        )
    }

    /**
     * Esplora address object:
     * { chain_stats: { funded_txo_sum, spent_txo_sum }, mempool_stats: {...} }
     * balance = funded - spent (+ mempool optional)
     */
    private fun parseEsploraAddress(body: String, address: String, network: String, host: String): BalanceResult {
        return try {
            val json = JSONObject(body)
            val chain = json.optJSONObject("chain_stats")
                ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "$host missing chain_stats")
            if (!chain.has("funded_txo_sum") || !chain.has("spent_txo_sum")) {
                return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "$host incomplete chain_stats")
            }
            val funded = BigInteger.valueOf(chain.getLong("funded_txo_sum"))
            val spent = BigInteger.valueOf(chain.getLong("spent_txo_sum"))
            var sat = funded - spent
            val mem = json.optJSONObject("mempool_stats")
            if (mem != null && mem.has("funded_txo_sum") && mem.has("spent_txo_sum")) {
                sat += BigInteger.valueOf(mem.getLong("funded_txo_sum")) -
                    BigInteger.valueOf(mem.getLong("spent_txo_sum"))
            }
            if (sat < BigInteger.ZERO) sat = BigInteger.ZERO
            val status = if (sat > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
            BalanceResult.fromRaw(status, sat, 8, address, network, host)
        } catch (e: Exception) {
            BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "$host ${e.message?.take(40)}")
        }
    }

    private fun queryLtc(address: String): BalanceResult {
        val primary = queryBtcLike(
            "LTC",
            address,
            "https://litecoinspace.org/api/address/$address",
            "https://litecoinspace.org/api/address/$address"
        )
        if (primary.isConfirmedBalance) return primary

        // Blockchair fallback
        ProviderHttp.respectRateLimit("api-LTC-blockchair", 500)
        return when (val o = ProviderHttp.get(
            "https://api.blockchair.com/litecoin/dashboards/address/$address",
            mapOf("User-Agent" to "SeedRecovery/1.0")
        )) {
            is HttpOutcome.Ok -> parseBlockchairAddress(o.body, address, "LTC", 8)
            is HttpOutcome.RateLimited -> {
                markRateLimited("LTC", o.retryAfterSec)
                BalanceResult.error(BalanceStatus.RATE_LIMITED, address, "LTC", "blockchair 429")
            }
            else -> BalanceResult.error(
                primary.status.takeIf { it != BalanceStatus.SUCCESS } ?: BalanceStatus.NETWORK_ERROR,
                address, "LTC",
                "litecoinspace: ${primary.message}; blockchair: $o".take(240)
            )
        }
    }

    private fun queryBch(address: String): BalanceResult {
        val addr = if (address.contains(":")) address else "bitcoincash:$address"
        ProviderHttp.respectRateLimit("api-BCH-blockchair", 500)
        return when (val o = ProviderHttp.get(
            "https://api.blockchair.com/bitcoin-cash/dashboards/address/$addr",
            mapOf("User-Agent" to "SeedRecovery/1.0")
        )) {
            is HttpOutcome.Ok -> parseBlockchairAddress(o.body, address, "BCH", 8)
            is HttpOutcome.RateLimited -> {
                markRateLimited("BCH", o.retryAfterSec)
                BalanceResult.error(BalanceStatus.RATE_LIMITED, address, "BCH", "blockchair 429")
            }
            else -> BalanceResult.error(o.toBalanceStatus(), address, "BCH", o.toString().take(80))
        }
    }

    private fun parseBlockchairAddress(body: String, address: String, network: String, decimals: Int): BalanceResult {
        return try {
            val json = JSONObject(body)
            val data = json.optJSONObject("data")
                ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "missing data")
            val key = data.keys().asSequence().firstOrNull()
                ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "empty data")
            val addrObj = data.getJSONObject(key).optJSONObject("address")
                ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "missing address object")
            if (!addrObj.has("balance")) {
                return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, "missing balance field")
            }
            val sat = BigInteger.valueOf(addrObj.getLong("balance"))
            val status = if (sat > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
            BalanceResult.fromRaw(status, sat, decimals, address, network, "blockchair")
        } catch (e: Exception) {
            BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, network, e.message?.take(40) ?: "")
        }
    }

    private fun queryBlockCypherBalance(sym: String, coin: String, address: String, decimals: Int): BalanceResult {
        ProviderHttp.respectRateLimit("api-$sym-blockcypher", 450)
        val url = "https://api.blockcypher.com/v1/$coin/main/addrs/$address/balance"
        return when (val o = ProviderHttp.get(url, mapOf("User-Agent" to "SeedRecovery/1.0"))) {
            is HttpOutcome.Ok -> {
                try {
                    val json = JSONObject(o.body)
                    if (!json.has("final_balance")) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, sym, "missing final_balance")
                    }
                    val sat = BigInteger.valueOf(json.getLong("final_balance"))
                    val status = if (sat > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                    BalanceResult.fromRaw(status, sat, decimals, address, sym, "blockcypher")
                } catch (e: Exception) {
                    BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, sym, e.message ?: "")
                }
            }
            is HttpOutcome.RateLimited -> {
                markRateLimited(sym, o.retryAfterSec)
                BalanceResult.error(BalanceStatus.RATE_LIMITED, address, sym, "blockcypher 429")
            }
            else -> BalanceResult.error(o.toBalanceStatus(), address, sym, o.toString().take(80))
        }
    }

    // ---------- ETH ----------

    private val ethRpcs = listOf(
        "https://ethereum-rpc.publicnode.com",
        "https://eth.llamarpc.com"
    )

    private fun queryEthBalance(address: String): BalanceResult {
        val errors = mutableListOf<String>()
        var sawRl = false
        val payload =
            """{"jsonrpc":"2.0","method":"eth_getBalance","params":["$address","latest"],"id":1}"""
        for (rpc in ethRpcs) {
            val host = rpc.substringAfter("://").substringBefore("/")
            ProviderHttp.respectRateLimit("api-ETH-$host", 300)
            when (val o = ProviderHttp.postJson(rpc, payload)) {
                is HttpOutcome.Ok -> {
                    try {
                        val json = JSONObject(o.body)
                        if (json.has("error")) {
                            val msg = json.optJSONObject("error")?.toString()?.take(100) ?: "rpc error"
                            if (msg.contains("rate", true) || msg.contains("limit", true) || msg.contains("-32005")) {
                                sawRl = true
                                markRateLimited("ETH", 5)
                                errors.add("$host: RATE_LIMITED $msg")
                                continue
                            }
                            errors.add("$host: $msg")
                            continue
                        }
                        if (!json.has("result") || json.isNull("result")) {
                            errors.add("$host: missing result")
                            continue
                        }
                        val hex = json.getString("result")
                        val wei = hex.removePrefix("0x").toBigIntegerOrNull(16)
                            ?: run {
                                errors.add("$host: bad hex")
                                continue
                            }
                        val status = if (wei > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                        return BalanceResult.fromRaw(status, wei, 18, address, "ETH", host)
                    } catch (e: Exception) {
                        errors.add("$host: ${e.message?.take(40)}")
                    }
                }
                is HttpOutcome.RateLimited -> {
                    sawRl = true
                    markRateLimited("ETH", o.retryAfterSec)
                    errors.add("$host: HTTP 429")
                }
                else -> errors.add("$host: ${o.toString().take(50)}")
            }
        }
        return BalanceResult.error(
            if (sawRl) BalanceStatus.RATE_LIMITED else BalanceStatus.NETWORK_ERROR,
            address, "ETH", errors.joinToString(" | ").take(240)
        )
    }

    private fun queryUsdtErc20(address: String): BalanceResult {
        val token = Erc20Token.USDT_ETHEREUM
        val holder = address.removePrefix("0x").removePrefix("0X").lowercase()
        if (holder.length != 40) {
            return BalanceResult.error(BalanceStatus.INVALID_ADDRESS, address, "USDT", "bad address length")
        }
        val data = "0x70a08231000000000000000000000000$holder"
        val call = JSONObject().put("to", token.contract).put("data", data)
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "eth_call")
            .put("params", JSONArray().put(call).put("latest"))
            .put("id", 1)
            .toString()
        val errors = mutableListOf<String>()
        var sawRl = false
        for (rpc in ethRpcs) {
            val host = rpc.substringAfter("://").substringBefore("/")
            ProviderHttp.respectRateLimit("api-USDT-$host", 320)
            when (val o = ProviderHttp.postJson(rpc, payload)) {
                is HttpOutcome.Ok -> {
                    try {
                        val json = JSONObject(o.body)
                        if (json.has("error")) {
                            val msg = json.optJSONObject("error")?.toString()?.take(100) ?: "rpc error"
                            if (msg.contains("rate", true) || msg.contains("limit", true)) {
                                sawRl = true
                                markRateLimited("USDT", 5)
                                errors.add("$host: RATE_LIMITED $msg")
                                continue
                            }
                            errors.add("$host: $msg")
                            continue
                        }
                        if (!json.has("result") || json.isNull("result")) {
                            errors.add("$host: missing result")
                            continue
                        }
                        val hex = json.getString("result")
                        val raw = hex.removePrefix("0x").ifEmpty { "0" }.toBigIntegerOrNull(16)
                            ?: run {
                                errors.add("$host: bad hex")
                                continue
                            }
                        val status = if (raw > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                        return BalanceResult.fromRaw(status, raw, token.decimals, address, "USDT", host)
                    } catch (e: Exception) {
                        errors.add("$host: ${e.message?.take(40)}")
                    }
                }
                is HttpOutcome.RateLimited -> {
                    sawRl = true
                    markRateLimited("USDT", o.retryAfterSec)
                    errors.add("$host: HTTP 429")
                }
                else -> errors.add("$host: ${o.toString().take(50)}")
            }
        }
        return BalanceResult.error(
            if (sawRl) BalanceStatus.RATE_LIMITED else BalanceStatus.NETWORK_ERROR,
            address, "USDT", errors.joinToString(" | ").take(240)
        )
    }

    // ---------- TRON ----------

    private fun queryTrx(address: String): BalanceResult {
        ProviderHttp.respectRateLimit("api-TRX-trongrid", 350)
        val url = "https://api.trongrid.io/v1/accounts/$address"
        return when (val o = ProviderHttp.get(url, mapOf("User-Agent" to "SeedRecovery/1.0"))) {
            is HttpOutcome.Ok -> {
                try {
                    val json = JSONObject(o.body)
                    val data = json.optJSONArray("data")
                        ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, "TRX", "missing data")
                    if (data.length() == 0) {
                        return BalanceResult.fromRaw(BalanceStatus.ZERO_BALANCE, BigInteger.ZERO, 6, address, "TRX", "trongrid empty")
                    }
                    val acc = data.getJSONObject(0)
                    if (!acc.has("balance")) {
                        return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, "TRX", "missing balance")
                    }
                    val sun = BigInteger.valueOf(acc.getLong("balance"))
                    val status = if (sun > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                    BalanceResult.fromRaw(status, sun, 6, address, "TRX", "trongrid")
                } catch (e: Exception) {
                    BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, "TRX", e.message ?: "")
                }
            }
            is HttpOutcome.RateLimited -> {
                markRateLimited("TRX", o.retryAfterSec)
                BalanceResult.error(BalanceStatus.RATE_LIMITED, address, "TRX", "trongrid 429")
            }
            else -> BalanceResult.error(o.toBalanceStatus(), address, "TRX", o.toString().take(80))
        }
    }

    private fun queryUsdtTrc20(address: String): BalanceResult {
        val contract = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        ProviderHttp.respectRateLimit("api-USDT_TRC20-trongrid", 350)
        val url = "https://api.trongrid.io/v1/accounts/$address"
        return when (val o = ProviderHttp.get(url, mapOf("User-Agent" to "SeedRecovery/1.0"))) {
            is HttpOutcome.Ok -> {
                try {
                    val json = JSONObject(o.body)
                    val data = json.optJSONArray("data")
                        ?: return BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, "USDT_TRC20", "missing data")
                    if (data.length() == 0) {
                        return BalanceResult.fromRaw(BalanceStatus.ZERO_BALANCE, BigInteger.ZERO, 6, address, "USDT_TRC20", "no account")
                    }
                    val acc = data.getJSONObject(0)
                    val trc20 = acc.optJSONArray("trc20")
                    if (trc20 == null) {
                        // No trc20 array → account exists but no tokens listed → verified zero for USDT
                        return BalanceResult.fromRaw(BalanceStatus.ZERO_BALANCE, BigInteger.ZERO, 6, address, "USDT_TRC20", "no trc20 field")
                    }
                    var found: BigInteger? = null
                    for (i in 0 until trc20.length()) {
                        val obj = trc20.optJSONObject(i) ?: continue
                        // shape: { "TR7NH...": "12345" }
                        if (obj.has(contract)) {
                            val s = obj.getString(contract)
                            found = s.toBigIntegerOrNull() ?: BigInteger.ZERO
                            break
                        }
                        // alternate keys
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (k.equals(contract, ignoreCase = true)) {
                                found = obj.getString(k).toBigIntegerOrNull() ?: BigInteger.ZERO
                                break
                            }
                        }
                        if (found != null) break
                    }
                    if (found == null) {
                        return BalanceResult.fromRaw(BalanceStatus.ZERO_BALANCE, BigInteger.ZERO, 6, address, "USDT_TRC20", "USDT not in trc20 list")
                    }
                    val status = if (found > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
                    BalanceResult.fromRaw(status, found, 6, address, "USDT_TRC20", "trongrid")
                } catch (e: Exception) {
                    BalanceResult.error(BalanceStatus.INVALID_RESPONSE, address, "USDT_TRC20", e.message ?: "")
                }
            }
            is HttpOutcome.RateLimited -> {
                markRateLimited("USDT_TRC20", o.retryAfterSec)
                BalanceResult.error(BalanceStatus.RATE_LIMITED, address, "USDT_TRC20", "trongrid 429")
            }
            else -> BalanceResult.error(o.toBalanceStatus(), address, "USDT_TRC20", o.toString().take(80))
        }
    }

    // ---------- Prices ----------

    data class LivePrices(
        val btcUsd: BigDecimal? = null,
        val ethUsd: BigDecimal? = null,
        val ltcUsd: BigDecimal? = null,
        val dogeUsd: BigDecimal? = null,
        val bchUsd: BigDecimal? = null,
        val trxUsd: BigDecimal? = null,
        val fetchedAtMs: Long = 0L,
        val ok: Boolean = false,
        val message: String = ""
    )

    @Volatile
    private var priceCache: LivePrices = LivePrices()

    fun getLivePrices(force: Boolean = false): LivePrices {
        val now = System.currentTimeMillis()
        if (!force && priceCache.ok && now - priceCache.fetchedAtMs < 60_000L) {
            return priceCache
        }
        ProviderHttp.respectRateLimit("api-coingecko", 1_200)
        val url =
            "https://api.coingecko.com/api/v3/simple/price?ids=bitcoin,ethereum,litecoin,dogecoin,bitcoin-cash,tron&vs_currencies=usd"
        return when (val o = ProviderHttp.get(url, mapOf("User-Agent" to "SeedRecovery/1.0"))) {
            is HttpOutcome.Ok -> {
                try {
                    val j = JSONObject(o.body)
                    fun p(id: String): BigDecimal? =
                        if (j.has(id) && j.getJSONObject(id).has("usd"))
                            BigDecimal.valueOf(j.getJSONObject(id).getDouble("usd"))
                        else null
                    val prices = LivePrices(
                        btcUsd = p("bitcoin"),
                        ethUsd = p("ethereum"),
                        ltcUsd = p("litecoin"),
                        dogeUsd = p("dogecoin"),
                        bchUsd = p("bitcoin-cash"),
                        trxUsd = p("tron"),
                        fetchedAtMs = now,
                        ok = true
                    )
                    priceCache = prices
                    prices
                } catch (e: Exception) {
                    LivePrices(message = e.message ?: "parse error")
                }
            }
            is HttpOutcome.RateLimited -> {
                markRateLimited("PRICES", o.retryAfterSec)
                LivePrices(message = "coingecko rate limited")
            }
            else -> LivePrices(message = o.toString().take(80))
        }
    }

    fun estimateUsd(symbol: String, amount: BigDecimal, prices: LivePrices = getLivePrices()): BigDecimal? {
        val px = when (symbol.uppercase()) {
            "BTC", "BITCOIN" -> prices.btcUsd
            "ETH", "ETHEREUM" -> prices.ethUsd
            "LTC", "LITECOIN" -> prices.ltcUsd
            "DOGE", "DOGECOIN" -> prices.dogeUsd
            "BCH", "BITCOIN_CASH" -> prices.bchUsd
            "TRX", "TRON" -> prices.trxUsd
            "USDT", "USDT_ERC20", "USDT_TRC20" -> BigDecimal.ONE
            else -> null
        } ?: return null
        return amount.multiply(px)
    }
}
