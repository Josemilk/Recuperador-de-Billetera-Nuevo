package com.example.data

/**
 * Generic ERC-20 token definition for balance queries via eth_call balanceOf.
 * Architecture allows adding more tokens without duplicating call logic.
 */
data class Erc20Token(
    val symbol: String,
    val contract: String,
    val decimals: Int,
    /** Expected chainId (1 = Ethereum mainnet). */
    val chainId: Long,
    val rpcEndpoints: List<String>
) {
    companion object {
        /** Official Tether USD on Ethereum mainnet. */
        val USDT_ETHEREUM = Erc20Token(
            symbol = "USDT",
            contract = "0xdAC17F958D2ee523a2206206994597C13D831ec7",
            decimals = 6,
            chainId = 1L,
            rpcEndpoints = listOf(
                "https://ethereum.publicnode.com",
                "https://1rpc.io/eth",
                "https://rpc.ankr.com/eth",
                "https://cloudflare-eth.com",
                "https://eth.llamarpc.com"
            )
        )
    }
}

/** TRC-20 token on TRON. */
data class Trc20Token(
    val symbol: String,
    val contractBase58: String,
    val decimals: Int
) {
    companion object {
        /** Official USDT TRC-20 on TRON mainnet. */
        val USDT_TRON = Trc20Token(
            symbol = "USDT",
            contractBase58 = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
            decimals = 6
        )
    }
}
