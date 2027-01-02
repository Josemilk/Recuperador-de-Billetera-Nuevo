package com.example.data.providers

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Per-network blockchain provider.
 * Crypto (derive/validate) is separate from HTTP balance/activity queries.
 */
interface BlockchainProvider {
    val networkId: String
    fun deriveAddress(mnemonic: String, passphrase: String = ""): String
    fun isValidAddress(address: String): Boolean
    fun queryBalance(address: String): BalanceResult
    fun queryActivity(address: String): ActivityResult
}

/**
 * Shared HTTP layer: one connection pool, rate limits, retries, response cache.
 * Does not alter cryptographic derivation.
 */
object ProviderHttp {
    private val dispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 4
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build()

    private val lastRequestMs = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** Short-lived balance cache: key = "network|address" → (expiresAtMs, result). */
    private val balanceCache = ConcurrentHashMap<String, Pair<Long, BalanceResult>>()
    private const val BALANCE_TTL_MS = 90_000L
    private const val BALANCE_CACHE_MAX = 4_000

    /** Cached eth_chainId per endpoint. */
    private val chainIdCache = ConcurrentHashMap<String, Pair<Long, Long>>() // url → (expires, chainId)
    private const val CHAIN_ID_TTL_MS = 600_000L

    /** Session derivation cache: mnemonic+pass+network → address (crypto-stable). */
    private val addressCache = ConcurrentHashMap<String, String>()
    private const val ADDRESS_CACHE_MAX = 8_000

    private val activeHttp = AtomicInteger(0)
    const val MAX_CONCURRENT_HTTP = 4

    /** Per-key mutex so concurrent workers cannot stampede the same provider. */
    private val rateLocks = ConcurrentHashMap<String, Any>()

    /**
     * Enforce minimum gap between calls for a given provider key.
     * Synchronized per key; also records optional Retry-After penalties.
     */
    fun respectRateLimit(key: String, minGapMs: Long) {
        val lock = rateLocks.getOrPut(key) { Any() }
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val last = lastRequestMs[key] ?: 0L
            val wait = minGapMs - (now - last)
            if (wait > 0) {
                try {
                    Thread.sleep(wait)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            lastRequestMs[key] = System.currentTimeMillis()
        }
    }

    /** Apply Retry-After / backoff penalty so the next call waits longer. */
    fun penalizeProvider(key: String, extraWaitMs: Long) {
        val lock = rateLocks.getOrPut(key) { Any() }
        synchronized(lock) {
            val until = System.currentTimeMillis() + extraWaitMs.coerceAtLeast(0L)
            val cur = lastRequestMs[key] ?: 0L
            if (until > cur) lastRequestMs[key] = until
        }
    }

    fun beginRequest(key: String): Boolean = inFlight.add(key)

    fun endRequest(key: String) {
        inFlight.remove(key)
    }

    fun getCachedBalance(network: String, address: String): BalanceResult? {
        val k = "$network|$address"
        val entry = balanceCache[k] ?: return null
        if (System.currentTimeMillis() > entry.first) {
            balanceCache.remove(k, entry)
            return null
        }
        return entry.second.withCacheFlag(true)
    }

    fun putCachedBalance(network: String, address: String, result: BalanceResult) {
        // Only cache definitive outcomes (not transient network errors)
        if (result.status != BalanceStatus.SUCCESS &&
            result.status != BalanceStatus.ZERO_BALANCE &&
            result.status != BalanceStatus.INVALID_ADDRESS
        ) return
        if (balanceCache.size >= BALANCE_CACHE_MAX) {
            // Drop ~25% oldest-ish entries (approximate: random keys)
            val keys = balanceCache.keys.take(BALANCE_CACHE_MAX / 4)
            keys.forEach { balanceCache.remove(it) }
        }
        balanceCache["$network|$address"] = System.currentTimeMillis() + BALANCE_TTL_MS to result
    }

    fun getCachedChainId(endpoint: String): Long? {
        val e = chainIdCache[endpoint] ?: return null
        if (System.currentTimeMillis() > e.first) {
            chainIdCache.remove(endpoint, e)
            return null
        }
        return e.second
    }

    fun putCachedChainId(endpoint: String, chainId: Long) {
        chainIdCache[endpoint] = System.currentTimeMillis() + CHAIN_ID_TTL_MS to chainId
    }

    fun getCachedAddress(key: String): String? = addressCache[key]

    fun putCachedAddress(key: String, address: String) {
        if (address.startsWith("error:")) return
        if (addressCache.size >= ADDRESS_CACHE_MAX) {
            addressCache.keys.take(ADDRESS_CACHE_MAX / 4).forEach { addressCache.remove(it) }
        }
        addressCache[key] = address
    }

    /** Acquire a global HTTP concurrency slot (busy-wait with short sleep). */
    fun acquireHttpSlot(timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val cur = activeHttp.get()
            if (cur < MAX_CONCURRENT_HTTP && activeHttp.compareAndSet(cur, cur + 1)) return true
            try {
                Thread.sleep(25)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    fun releaseHttpSlot() {
        activeHttp.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap()): HttpOutcome {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        return execute(builder.build())
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): HttpOutcome {
        val body = json.toRequestBody("application/json".toMediaTypeOrNull())
        val builder = Request.Builder().url(url).post(body).header("Content-Type", "application/json")
        headers.forEach { (k, v) -> builder.header(k, v) }
        return execute(builder.build())
    }

    private fun execute(request: Request): HttpOutcome {
        if (!acquireHttpSlot()) return HttpOutcome.Network("http-slot-timeout")
        return try {
            client.newCall(request).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()
                val retryAfter = response.header("Retry-After")?.toLongOrNull()
                when {
                    code == 429 -> HttpOutcome.RateLimited(retryAfter)
                    code in 500..599 -> HttpOutcome.ServerError(code, body.take(200))
                    !response.isSuccessful -> HttpOutcome.HttpError(code, body.take(200))
                    else -> HttpOutcome.Ok(body, code)
                }
            }
        } catch (e: SocketTimeoutException) {
            HttpOutcome.Timeout(e.message)
        } catch (e: IOException) {
            HttpOutcome.Network(e.message)
        } catch (e: Exception) {
            HttpOutcome.Network(e.message)
        } finally {
            releaseHttpSlot()
        }
    }

    fun withRetries(
        maxAttempts: Int = 3,
        baseDelayMs: Long = 400L,
        block: () -> HttpOutcome
    ): HttpOutcome {
        var attempt = 0
        var last: HttpOutcome = HttpOutcome.Network("no-attempt")
        while (attempt < maxAttempts) {
            last = block()
            when (last) {
                is HttpOutcome.Ok -> return last
                is HttpOutcome.RateLimited -> {
                    val delay = ((last.retryAfterSec ?: 1L) * 1000L).coerceAtLeast(baseDelayMs * (1L shl attempt))
                    Thread.sleep(delay.coerceAtMost(8_000L))
                }
                is HttpOutcome.Timeout, is HttpOutcome.ServerError, is HttpOutcome.Network -> {
                    Thread.sleep(baseDelayMs * (1L shl attempt))
                }
                is HttpOutcome.HttpError -> return last
            }
            attempt++
        }
        return last
    }

    fun clearSessionCaches() {
        balanceCache.clear()
        addressCache.clear()
        inFlight.clear()
    }
}

sealed class HttpOutcome {
    data class Ok(val body: String, val code: Int) : HttpOutcome()
    data class RateLimited(val retryAfterSec: Long?) : HttpOutcome()
    data class Timeout(val detail: String?) : HttpOutcome()
    data class Network(val detail: String?) : HttpOutcome()
    data class ServerError(val code: Int, val detail: String) : HttpOutcome()
    data class HttpError(val code: Int, val detail: String) : HttpOutcome()
}

fun HttpOutcome.toBalanceStatus(): BalanceStatus = when (this) {
    is HttpOutcome.Ok -> BalanceStatus.SUCCESS
    is HttpOutcome.RateLimited -> BalanceStatus.RATE_LIMITED
    is HttpOutcome.Timeout -> BalanceStatus.TIMEOUT
    is HttpOutcome.Network -> BalanceStatus.NETWORK_ERROR
    is HttpOutcome.ServerError, is HttpOutcome.HttpError -> BalanceStatus.RPC_ERROR
}
