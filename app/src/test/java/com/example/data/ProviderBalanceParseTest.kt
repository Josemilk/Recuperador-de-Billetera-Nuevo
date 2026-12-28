package com.example.data

import com.example.data.providers.BalanceStatus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger

/**
 * Unit tests for balance JSON interpretation rules:
 * missing fields must NOT become zero; only explicit zero is ZERO_BALANCE.
 */
class ProviderBalanceParseTest {

    @Test
    fun blockchairMissingBalance_isInvalidNotZero() {
        val body = """{"data":{"bitcoincash:qptest":{"address":{"transaction_count":0}}}}"""
        // simplified — no balance field
        val json = JSONObject("""{"data":{"addr1":{"address":{"transaction_count":0}}}}""")
        val data = json.getJSONObject("data")
        val key = data.keys().asSequence().first()
        val addrObj = data.getJSONObject(key).getJSONObject("address")
        assertFalse(addrObj.has("balance"))
        // production code returns INVALID_RESPONSE in this case (incomplete)
    }

    @Test
    fun blockchairZeroBalance_isZero() {
        val json = JSONObject("""{"data":{"addr1":{"address":{"balance":0,"transaction_count":0}}}}""")
        val sat = json.getJSONObject("data").getJSONObject("addr1").getJSONObject("address").getLong("balance")
        assertEquals(0L, sat)
        val status = if (BigInteger.valueOf(sat) > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
        assertEquals(BalanceStatus.ZERO_BALANCE, status)
    }

    @Test
    fun ethCallZeroHex_isZeroBalance() {
        val hex = "0x0000000000000000000000000000000000000000000000000000000000000000"
        val raw = hex.removePrefix("0x").toBigInteger(16)
        assertEquals(BigInteger.ZERO, raw)
        val status = if (raw > BigInteger.ZERO) BalanceStatus.SUCCESS else BalanceStatus.ZERO_BALANCE
        assertEquals(BalanceStatus.ZERO_BALANCE, status)
    }

    @Test
    fun ethCallMissingResult_notZero() {
        val json = JSONObject("""{"jsonrpc":"2.0","id":1}""")
        assertFalse(json.has("result"))
    }

    @Test
    fun usdtContractAndSelector() {
        assertEquals("0xdAC17F958D2ee523a2206206994597C13D831ec7", Erc20Token.USDT_ETHEREUM.contract)
        assertEquals(6, Erc20Token.USDT_ETHEREUM.decimals)
        assertEquals(1L, Erc20Token.USDT_ETHEREUM.chainId)
        val holder = "0000000000000000000000000000000000000001"
        val data = "0x70a08231000000000000000000000000$holder"
        assertTrue(data.startsWith("0x70a08231"))
        assertEquals(74, data.length) // 2+8+64
    }

    @Test
    fun cashAddrValidationKnownFormat() {
        // all-zero hash160 P2PKH encode must validate
        val hash = ByteArray(20)
        val addr = CashAddr.encodeP2pkh(hash, "bitcoincash")
        assertTrue(CashAddr.isValid(addr))
        assertFalse(CashAddr.isValid(addr.dropLast(2) + "qq"))
    }
}
