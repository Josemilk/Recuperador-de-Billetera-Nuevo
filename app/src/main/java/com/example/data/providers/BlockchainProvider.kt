package com.example.data.providers

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-network blockchain provider.
 * Crypto (derive/validate) is separate from HTTP balance/activity queries.
 */
interface BlockchainProvider {
    val networkId: String

    /** Derive receive address for a BIP-39 mnemonic (+ optional passphrase). */
    fun deriveAddress(mnemonic: String, passphrase: String = ""): String

    fun isValidAddress(address: String): Boolean

    fun queryBalance(address: String): BalanceResult

    fun queryActivity(address: String): ActivityResult
}

/** Shared HTTP client with timeouts; not mixed into key derivation. */
object ProviderHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()

    private val lastRequestMs = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun respectRateLimit(key: String, minGapMs: Long) {
        val last = lastRequestMs[key] ?: 0L
        val wait = minGapMs - (System.currentTimeMillis() - last)
        if (wait > 0) Thread.sleep(wait)
        lastRequestMs[key] = System.currentTimeMillis()
    }

    /** Prevent identical concurrent requests. */
    fun beginRequest(key: String): Boolean = inFlight.add(key)

    fun endRequest(key: String) {
        inFlight.remove(key)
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
        }
    }

    /** Limited retries with exponential backoff; respects Retry-After. */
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
    is HttpOutcome.Ok -> BalanceStatus.SUCCESS // caller may refine
    is HttpOutcome.RateLimited -> BalanceStatus.RATE_LIMITED
    is HttpOutcome.Timeout -> BalanceStatus.TIMEOUT
    is HttpOutcome.Network -> BalanceStatus.NETWORK_ERROR
    is HttpOutcome.ServerError, is HttpOutcome.HttpError -> BalanceStatus.RPC_ERROR
}
