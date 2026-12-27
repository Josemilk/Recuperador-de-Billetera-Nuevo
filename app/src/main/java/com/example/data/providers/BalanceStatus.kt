package com.example.data.providers

/**
 * Explicit outcome of a blockchain balance query.
 * A network failure must never be presented as a confirmed zero balance.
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
    /** Confirmed balance in native/token units when status is SUCCESS or ZERO_BALANCE. */
    val balance: Double? = null,
    val address: String = "",
    val network: String = "",
    val message: String = "",
    val httpCode: Int? = null
) {
    val isConfirmedBalance: Boolean
        get() = status == BalanceStatus.SUCCESS || status == BalanceStatus.ZERO_BALANCE

    val hasPositiveBalance: Boolean
        get() = status == BalanceStatus.SUCCESS && (balance ?: 0.0) > 0.0
}

/**
 * Network activity only from verifiable API fields.
 * Unknown fields stay null / "desconocido" — never invented.
 */
data class ActivityResult(
    val status: BalanceStatus,
    val address: String,
    val network: String,
    val txCount: Int? = null,
    val totalReceived: Double? = null,
    val balance: Double? = null,
    /** Unix seconds of first/last tx when API provides it; otherwise null. */
    val firstSeenUnix: Long? = null,
    val lastSeenUnix: Long? = null,
    val message: String = ""
)
