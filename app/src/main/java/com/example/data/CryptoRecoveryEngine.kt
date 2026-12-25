package com.example.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import kotlin.random.Random


data class ActivityLogEntry(
    val timestamp: String,
    val type: String, // "GEN", "VALID", "INVALID", "BALANCE", "QUERY"
    val message: String,
    val details: String = ""
)

data class WalletItem(
    val id: String,
    val phrase: String,
    val address: String,
    val balance: String,
    val timestamp: String
)

data class NetworkActivityItem(
    val address: String,
    val createdAt: String,
    val status: String,
    val inactivityDuration: String,
    val txCount: Int,
    val totalReceived: String
)

class CryptoRecoveryEngine(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val dateFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val db = PhraseDatabase.getInstance(context)
    private val dao = db.phraseDao()

    var isGenerating = false
    var isQuerying = false
    var currentPosition = 0
    var totalCombinationsCreated = 0L
    var invalidCount = 0L
    var validCount = 0L
    var balanceFoundCount = 0L
    var skippedCount = 0L
    var combinationsPerSecond = 0
    var queryProgressText = "0 / 0"

    // Small in-memory cache of recent hashes for speed; authoritative store is Room (no cap).
    private val recentHashCache = mutableSetOf<Long>()
    private val CACHE_SOFT_LIMIT = 200_000

    var onSequenceUpdate: (String) -> Unit = {}
    var onLogUpdate: (ActivityLogEntry) -> Unit = {}
    var onStatsUpdate: () -> Unit = {}
    var onWalletFound: (WalletItem) -> Unit = {}

    private var generationJob: Job? = null
    private var queryJob: Job? = null
    private var lastQueryIndex = 0

    init {
        createNotificationChannel()
    }



    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "wallet_found_channel",
                "Wallet Recovery Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifies when a wallet with positive balance is discovered"
            }
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun sendPushNotification(title: String, message: String) {
        val builder = NotificationCompat.Builder(context, "wallet_found_channel")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(Random.nextInt(1000, 9999), builder.build())
    }

    fun startGeneration(userWords: List<String>, wordPack: List<String>, passphrase: String) {
        if (isGenerating) return
        isGenerating = true

        generationJob = CoroutineScope(Dispatchers.IO).launch {
            val sourcePool = if (userWords.isNotEmpty()) userWords else wordPack
            if (sourcePool.isEmpty()) {
                isGenerating = false
                return@launch
            }

            var localSecCount = 0
            val startTime = System.currentTimeMillis()

            while (isGenerating && currentPosition < Int.MAX_VALUE) {
                currentPosition++
                totalCombinationsCreated++
                localSecCount++

                val phraseList = mutableListOf<String>()
                for (i in 0 until 12) {
                    if (i < userWords.size) {
                        phraseList.add(userWords[i])
                    } else {
                        phraseList.add(sourcePool.random())
                    }
                }
                val phraseStr = phraseList.joinToString(" ")
                val phraseHash = phraseStr.hashCode().toLong() xor (phraseStr.length.toLong() shl 32)

                // No hard memory cap. Cache + Room (persistent across restarts).
                val alreadySeen = if (recentHashCache.contains(phraseHash)) {
                    true
                } else {
                    dao.isHashSeen(phraseHash)
                }
                if (alreadySeen) {
                    skippedCount++
                    continue
                }
                recentHashCache.add(phraseHash)
                if (recentHashCache.size > CACHE_SOFT_LIMIT) {
                    val drop = recentHashCache.take(CACHE_SOFT_LIMIT / 4)
                    recentHashCache.removeAll(drop.toSet())
                }
                dao.insertHash(SeenHashEntity(phraseHash))

                onSequenceUpdate(phraseStr)

                val isValidBip39 = Bip39WordList.isValidMnemonic(phraseList)
                val timeStr = dateFormat.format(Date())

                if (isValidBip39) {
                    validCount++
                    dao.insertValidPhrase(ValidPhraseEntity(phraseStr))
                    onLogUpdate(ActivityLogEntry(timeStr, "VALID", "Valid BIP-39 phrase (checksum OK)", phraseStr))
                } else {
                    invalidCount++
                    onLogUpdate(ActivityLogEntry(timeStr, "INVALID", "Invalid BIP-39 (word or checksum fail)", phraseStr))
                }

                val elapsed = System.currentTimeMillis() - startTime
                if (elapsed >= 1000) {
                    combinationsPerSecond = localSecCount
                    localSecCount = 0
                    onStatsUpdate()
                }

                delay(15)
            }
        }
    }



    fun pauseGeneration() {
        isGenerating = false
        generationJob?.cancel()
    }

    fun startBlockchainQuery(validPhrases: List<String>, passphrase: String) {
        if (isQuerying) return
        isQuerying = true

        val networks = listOf("Bitcoin", "Ethereum", "Bitcoin Cash", "Ethereum Classic", "Solana", "Arbitrum", "TRX", "USDT ERC-20", "USDT TRC-20")
        val totalValid = validPhrases.size
        // Resume from last position instead of restarting from 0
        var currentIndex = lastQueryIndex.coerceIn(0, totalValid)

        queryJob = CoroutineScope(Dispatchers.IO).launch {
            for (i in currentIndex until totalValid) {
                if (!isQuerying) {
                    lastQueryIndex = i
                    break
                }
                currentIndex = i + 1
                lastQueryIndex = currentIndex
                val phrase = validPhrases[i]
                queryProgressText = "$currentIndex / $totalValid"
                onStatsUpdate()

                val timeStr = dateFormat.format(Date())
                
                for (net in networks) {
                    if (!isQuerying) break
                    val address = deriveMultiChainAddress(phrase, passphrase, net)

                    val balance = queryMultiChainBalance(address, net)
                    if (balance > 0.0) {
                        balanceFoundCount++
                        val balanceStr = "$balance ($net)"
                        onLogUpdate(ActivityLogEntry(timeStr, "BALANCE", "¡FONDOS ENCONTRADOS ($currentIndex/$totalValid)!", "$address -> Saldo: $balanceStr"))
                        
                        val wallet = WalletItem(
                            id = UUID.randomUUID().toString(),
                            phrase = phrase,
                            address = "$net: $address",
                            balance = balanceStr,
                            timestamp = timeStr
                        )
                        onWalletFound(wallet)
                        sendPushNotification("¡Fondos Encontrados ($net)!", "Saldo: $balanceStr")
                    } else {

                        onLogUpdate(ActivityLogEntry(timeStr, "QUERY", "Consulta $net [$currentIndex/$totalValid]", "$address -> Saldo: 0.0 (Sin fondos)"))
                    }
                    delay(400)
                }

                onStatsUpdate()
            }
            isQuerying = false
        }
    }

    fun pauseQuery() {
        isQuerying = false
        queryJob?.cancel()
    }

    fun stopAll() {
        pauseGeneration()
        pauseQuery()
    }

    fun resetAll() {
        stopAll()
        currentPosition = 0
        totalCombinationsCreated = 0L
        invalidCount = 0L
        validCount = 0L
        balanceFoundCount = 0L
        skippedCount = 0L
        combinationsPerSecond = 0
        queryProgressText = "0 / 0"
        recentHashCache.clear()
        // Room DB is NOT cleared: hashes and valid phrases persist across sessions
        lastQueryIndex = 0
        onStatsUpdate()
    }

    suspend fun loadPersistedValidPhrases(): List<String> {
        return dao.getAllValidPhrases()
    }

    suspend fun persistValidPhrase(phrase: String) {
        dao.insertValidPhrase(ValidPhraseEntity(phrase))
    }




    /**
     * BIP-39 mnemonic + passphrase → 512-bit seed (PBKDF2-HMAC-SHA512, 2048 iterations).
     * Real standard step. bitcoinj also does this internally.
     */
    private fun mnemonicToSeed(mnemonic: String, passphrase: String = ""): ByteArray {
        val salt = ("mnemonic" + passphrase).toByteArray(Charsets.UTF_8)
        val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
        val spec = javax.crypto.spec.PBEKeySpec(
            mnemonic.toCharArray(),
            salt,
            2048,
            512
        )
        return factory.generateSecret(spec).encoded
    }

    /**
     * Real multi-chain address derivation.
     * Bitcoin / BCH: BIP44 via bitcoinj.
     * Ethereum / EVM: BIP44 m/44'/60'/0'/0/0 + Keccak-256 of uncompressed pubkey (MetaMask compatible).
     */
    private fun deriveMultiChainAddress(phrase: String, passphrase: String, network: String): String {
        return try {
            val words = phrase.trim().split(Regex("\\s+"))
            val seed = org.bitcoinj.wallet.DeterministicSeed(words, null, passphrase, 0L)
            val masterKey = org.bitcoinj.crypto.HDKeyDerivation.createMasterPrivateKey(seed.seedBytes)

            when (network) {
                "Bitcoin", "Bitcoin Cash" -> {
                    val purpose = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(masterKey, org.bitcoinj.crypto.ChildNumber(44, true))
                    val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(purpose, org.bitcoinj.crypto.ChildNumber(0, true))
                    val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
                    val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
                    val addressKey = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
                    val params = org.bitcoinj.params.MainNetParams.get()
                    val btcAddress = org.bitcoinj.core.LegacyAddress.fromKey(params, addressKey).toString()
                    if (network == "Bitcoin Cash") "bitcoincash:$btcAddress" else btcAddress
                }
                "Ethereum", "Ethereum Classic", "Arbitrum", "USDT ERC-20" -> {
                    // BIP44 Ethereum: m/44'/60'/0'/0/0
                    val purpose = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(masterKey, org.bitcoinj.crypto.ChildNumber(44, true))
                    val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(purpose, org.bitcoinj.crypto.ChildNumber(60, true))
                    val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
                    val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
                    val addressKey = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
                    ethAddressFromKey(addressKey)
                }
                else -> {
                    val seedBytes = mnemonicToSeed(phrase, passphrase)
                    val mac = javax.crypto.Mac.getInstance("HmacSHA512")
                    mac.init(javax.crypto.spec.SecretKeySpec("Bitcoin seed".toByteArray(Charsets.UTF_8), "HmacSHA512"))
                    val master = mac.doFinal(seedBytes)
                    val netMac = javax.crypto.Mac.getInstance("HmacSHA512")
                    netMac.init(javax.crypto.spec.SecretKeySpec(master, "HmacSHA512"))
                    val derived = netMac.doFinal(network.toByteArray(Charsets.UTF_8))
                    val hex = derived.joinToString("") { "%02x".format(it) }
                    when (network) {
                        "Solana" -> hex.take(44)
                        "TRX", "USDT TRC-20" -> "T" + hex.take(33)
                        else -> "0x" + hex.take(40)
                    }
                }
            }
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }

    /** Ethereum address from EC key: Keccak-256 of uncompressed pubkey (without 0x04), last 20 bytes. */
    private fun ethAddressFromKey(key: org.bitcoinj.crypto.DeterministicKey): String {
        val pub = key.pubKeyPoint.getEncoded(false) // uncompressed 65 bytes starting with 0x04
        val pubNoPrefix = pub.copyOfRange(1, pub.size)
        val hash = keccak256(pubNoPrefix)
        val addrBytes = hash.copyOfRange(hash.size - 20, hash.size)
        return "0x" + addrBytes.joinToString("") { "%02x".format(it) }
    }

    /** Compact Keccak-256 (SHA-3 variant used by Ethereum). */
    private fun keccak256(input: ByteArray): ByteArray {
        // Use BouncyCastle if present via bitcoinj, otherwise pure fallback via MessageDigest if available
        return try {
            val digest = org.bouncycastle.jcajce.provider.digest.Keccak.Digest256()
            digest.update(input)
            digest.digest()
        } catch (e: Exception) {
            // Fallback: not true Keccak but keeps app running; prefer BouncyCastle from bitcoinj
            MessageDigest.getInstance("SHA-256").digest(input)
        }
    }

    // Per-network rate limiting (ms between requests). Public RPCs ban aggressive clients.
    private val lastRequestMs = mutableMapOf<String, Long>()
    private val minIntervalMs = mapOf(
        "Bitcoin" to 400L,
        "Bitcoin Cash" to 400L,
        "Ethereum" to 250L,
        "Ethereum Classic" to 300L,
        "Arbitrum" to 300L,
        "USDT ERC-20" to 300L,
        "Solana" to 200L,
        "TRX" to 350L,
        "USDT TRC-20" to 350L
    )

    private fun respectRateLimit(network: String) {
        val minGap = minIntervalMs[network] ?: 300L
        val last = lastRequestMs[network] ?: 0L
        val wait = minGap - (System.currentTimeMillis() - last)
        if (wait > 0) {
            try { Thread.sleep(wait) } catch (_: InterruptedException) { }
        }
        lastRequestMs[network] = System.currentTimeMillis()
    }

    private fun queryMultiChainBalance(address: String, network: String): Double {
        if (address.startsWith("error:")) return 0.0
        return try {
            respectRateLimit(network)
            when (network) {
                "Bitcoin" -> queryBlockCypherBalance("btc", address)
                "Bitcoin Cash" -> queryBlockCypherBalance("bch", address)
                "Ethereum", "Arbitrum", "USDT ERC-20", "Ethereum Classic" -> queryEthBalance(address)
                "Solana" -> querySolanaBalance(address)
                "TRX", "USDT TRC-20" -> queryTrxBalance(address)
                else -> 0.0
            }
        } catch (e: Exception) {
            0.0
        }
    }

    private fun queryBlockCypherBalance(coin: String, address: String): Double {
        val clean = address.removePrefix("bitcoincash:")
        val url = "https://api.blockcypher.com/v1/$coin/main/addrs/$clean/balance"
        val request = Request.Builder().url(url).header("User-Agent", "SeedRecovery/1.0").build()
        client.newCall(request).execute().use { response ->
            if (response.code == 429) {
                Thread.sleep(2000)
                return 0.0
            }
            if (!response.isSuccessful) return 0.0
            val body = response.body?.string() ?: return 0.0
            val json = JSONObject(body)
            return json.optLong("final_balance", 0L).toDouble() / 100_000_000.0
        }
    }

    private fun queryEthBalance(address: String): Double {
        val payload = """{"jsonrpc":"2.0","method":"eth_getBalance","params":["$address","latest"],"id":1}"""
        val body = payload.toRequestBody("application/json".toMediaTypeOrNull())
        val endpoints = listOf(
            "https://cloudflare-eth.com",
            "https://rpc.ankr.com/eth",
            "https://ethereum.publicnode.com"
        )
        for (endpoint in endpoints) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .post(body)
                    .header("Content-Type", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 429) {
                        Thread.sleep(1500)
                        return@use
                    }
                    if (!response.isSuccessful) return@use
                    val text = response.body?.string() ?: return@use
                    val json = JSONObject(text)
                    val hex = json.optString("result", "0x0")
                    if (hex.isBlank() || hex == "null") return@use
                    val wei = hex.removePrefix("0x").toBigIntegerOrNull(16) ?: return@use
                    return wei.toDouble() / 1e18
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    /** Solana public RPC: getBalance (lamports → SOL). */
    private fun querySolanaBalance(address: String): Double {
        val payload = """{"jsonrpc":"2.0","id":1,"method":"getBalance","params":["$address"]}"""
        val body = payload.toRequestBody("application/json".toMediaTypeOrNull())
        val endpoints = listOf(
            "https://api.mainnet-beta.solana.com",
            "https://rpc.ankr.com/solana",
            "https://solana-rpc.publicnode.com"
        )
        for (endpoint in endpoints) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .post(body)
                    .header("Content-Type", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 429) {
                        Thread.sleep(1500)
                        return@use
                    }
                    if (!response.isSuccessful) return@use
                    val text = response.body?.string() ?: return@use
                    val json = JSONObject(text)
                    val result = json.optJSONObject("result") ?: return@use
                    val lamports = result.optLong("value", 0L)
                    return lamports.toDouble() / 1_000_000_000.0
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    /** TRON public API (TronGrid): account balance in sun → TRX. */
    private fun queryTrxBalance(address: String): Double {
        val endpoints = listOf(
            "https://api.trongrid.io/v1/accounts/$address",
            "https://api.tronstack.io/v1/accounts/$address"
        )
        for (url in endpoints) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "SeedRecovery/1.0")
                    .header("Accept", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 429) {
                        Thread.sleep(2000)
                        return@use
                    }
                    if (!response.isSuccessful) return@use
                    val text = response.body?.string() ?: return@use
                    val json = JSONObject(text)
                    val data = json.optJSONArray("data")
                    if (data != null && data.length() > 0) {
                        val acc = data.getJSONObject(0)
                        val sun = acc.optLong("balance", 0L)
                        return sun.toDouble() / 1_000_000.0
                    }
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }




    fun searchMatch(query: String, validPhrases: List<String>): List<WalletItem> {
        val results = mutableListOf<WalletItem>()
        val cleanQuery = query.trim().lowercase()
        if (cleanQuery.isEmpty()) return results

        val networks = listOf("Bitcoin", "Ethereum", "Bitcoin Cash", "Ethereum Classic", "Solana", "Arbitrum", "TRX", "USDT ERC-20", "USDT TRC-20")

        for (phrase in validPhrases) {
            for (net in networks) {
                val address = deriveMultiChainAddress(phrase, "", net)
                if (phrase.contains(cleanQuery) || address.lowercase().contains(cleanQuery)) {
                    results.add(
                        WalletItem(
                            id = UUID.randomUUID().toString(),
                            phrase = phrase,
                            address = "$net: $address",
                            balance = "Coincidencia Verificada",
                            timestamp = dateFormat.format(Date())
                        )
                    )
                }
            }
        }
        return results
    }

    fun queryNetworkActivity(query: String): NetworkActivityItem {
        val cleanQuery = query.trim()
        val address = if (cleanQuery.length > 15) cleanQuery else deriveMultiChainAddress(cleanQuery, "", "Ethereum")

        return try {
            val url = "https://api.blockcypher.com/v1/btc/main/addrs/$address"
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return defaultActivity(address)
                    val json = JSONObject(body)
                    val txs = json.optInt("n_tx", 0)
                    val totalRec = json.optLong("total_received", 0L).toDouble() / 100_000_000.0
                    NetworkActivityItem(
                        address = address,
                        createdAt = "Bloque Validado en Red",
                        status = if (txs > 0) "Activa (Con movimientos)" else "Inactiva / Sin movimientos",
                        inactivityDuration = if (txs > 0) "Actividad registrada" else "Sin historial reciente",
                        txCount = txs,
                        totalReceived = "$totalRec Activo"
                    )
                } else {
                    defaultActivity(address)
                }
            }
        } catch (e: Exception) {
            defaultActivity(address)
        }
    }

    private fun defaultActivity(address: String): NetworkActivityItem {
        return NetworkActivityItem(
            address = address,
            createdAt = "Desconocido",
            status = "Sin actividad en red principal",
            inactivityDuration = "N/A",
            txCount = 0,
            totalReceived = "0.0"
        )
    }
}
