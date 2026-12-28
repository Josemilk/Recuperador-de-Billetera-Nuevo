package com.example.data.providers

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/**
 * Explicit outcome of a blockchain balance query.
 * A network failure / incomplete JSON must never be presented as confirmed zero.
 */
enum class BalanceStatus {
    SUCCESS,
    ZERO_BALANCE,
    NETWORK_ERROR,
    RPC_ERROR,
    INVALID_ADDRESS,
    RATE_LIMITED,
    TIMEOUT,
    INVALID_RESPONSE,
    UNSUPPORTED_NETWORK,
    CANCELLED
}

data class BalanceResult(
    val status: BalanceStatus,
    /**
     * Confirmed amount in human units (e.g. BTC, ETH, USDT) when status is
     * SUCCESS or ZERO_BALANCE. Stored as BigDecimal — never Double.
     */
    val balance: BigDecimal? = null,
    /** Raw integer amount in the smallest unit (satoshi, wei, sun, lamports, token base units). */
    val balanceRaw: BigInteger? = null,
    val decimals: Int = 0,
    val address: String = "",
    val network: String = "",
    val message: String = "",
    val httpCode: Int? = null,
    /** True when this result was served from the short-lived balance cache. */
    val fromCache: Boolean = false
) {
    val isConfirmedBalance: Boolean
        get() = status == BalanceStatus.SUCCESS || status == BalanceStatus.ZERO_BALANCE

    val hasPositiveBalance: Boolean
        get() = status == BalanceStatus.SUCCESS &&
            balanceRaw != null &&
            balanceRaw > BigInteger.ZERO

    /** Display string without using Double. */
    fun displayAmount(scale: Int = 8): String {
        val bd = balance ?: return ""
        return bd.setScale(scale, RoundingMode.DOWN).stripTrailingZeros().toPlainString()
    }

    fun withCacheFlag(cached: Boolean): BalanceResult = copy(fromCache = cached)

    companion object {
        fun fromRaw(
            status: BalanceStatus,
            raw: BigInteger,
            decimals: Int,
            address: String,
            network: String,
            message: String = "",
            fromCache: Boolean = false
        ): BalanceResult {
            val human = if (decimals == 0) {
                BigDecimal(raw)
            } else {
                BigDecimal(raw).movePointLeft(decimals)
            }
            return BalanceResult(
                status = status,
                balance = human,
                balanceRaw = raw,
                decimals = decimals,
                address = address,
                network = network,
                message = message,
                fromCache = fromCache
            )
        }

        fun error(
            status: BalanceStatus,
            address: String,
            network: String,
            message: String = "",
            httpCode: Int? = null
        ) = BalanceResult(
            status = status,
            address = address,
            network = network,
            message = message,
            httpCode = httpCode
        )
    }
}

data class ActivityResult(
    val status: BalanceStatus,
    val address: String,
    val network: String,
    val txCount: Int? = null,
    val totalReceived: BigDecimal? = null,
    val balance: BigDecimal? = null,
    val firstSeenUnix: Long? = null,
    val lastSeenUnix: Long? = null,
    val message: String = "",
    val fromCache: Boolean = false
)
