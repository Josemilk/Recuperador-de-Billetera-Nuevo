package com.example.data

import com.example.data.providers.BalanceStatus
import com.example.data.providers.BitcoinProvider
import com.example.data.providers.ProviderRegistry
import com.example.data.providers.ProviderHttp
import com.example.data.providers.deriveAddressCached
import com.example.data.providers.queryBalanceCached
import com.example.data.remote.BlockchainApiClient
import com.example.data.remote.WalletScannerRepository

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
    val type: String, // "GEN", "VALID", "INVALID", "BALANCE", "QUERY", "ERROR"
    val message: String,
    val details: String = "",
    val id: Long = System.nanoTime()
)

data class WalletItem(
    val id: String,
    val phrase: String,
    val address: String,
    val balance: String,
    val timestamp: String,
    val queryStatus: String = "SUCCESS",
    val network: String = ""
)

data class NetworkActivityItem(
    val address: String,
    val network: String = "",
    val createdAt: String, // "desconocido" unless verified
    val status: String,
    val inactivityDuration: String, // "desconocido" unless verified
    val txCount: Int?,
    val totalReceived: String,
    val queryStatus: String = "", // SUCCESS / NETWORK_ERROR / ...
    val balance: String = ""
)

class CryptoRecoveryEngine(private val context: Context) {
    // Reuse ProviderHttp connection pool — no second pool of sockets
    private val client get() = com.example.data.providers.ProviderHttp.client
    private val dateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
    private val db = PhraseDatabase.getInstance(context)
    private val dao = db.phraseDao()
    private val prefs = context.getSharedPreferences("recovery_checkpoint", Context.MODE_PRIVATE)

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
    private val recentHashCache = mutableSetOf<String>()
    private val CACHE_SOFT_LIMIT = 200_000
    private val pendingHashBatch = mutableListOf<SeenHashEntity>()
    @Volatile private var lastSequenceUiMs = 0L

    var onSequenceUpdate: (String) -> Unit = {}
    var onLogUpdate: (ActivityLogEntry) -> Unit = {}
    var onStatsUpdate: () -> Unit = {}
    var onWalletFound: (WalletItem) -> Unit = {}

    private var generationJob: Job? = null
    private var queryJob: Job? = null
    private var lastQueryIndex: Int
        get() = prefs.getInt("last_query_index", 0)
        set(value) {
            prefs.edit().putInt("last_query_index", value.coerceAtLeast(0)).apply()
        }

    fun getQueryCheckpoint(): Int = lastQueryIndex

    fun clearQueryCheckpoint() {
        lastQueryIndex = 0
    }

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

    /**
     * Generate candidate mnemonics.
     * [knownSlots]: exactly 12 entries. Non-blank = fixed known word at that position (never moved).
     * Blank = unknown position filled randomly from [wordPack] (or BIP-39 wordlist if pack empty).
     */
    fun startGeneration(knownSlots: List<String>, wordPack: List<String>, passphrase: String) {
        if (isGenerating) return
        isGenerating = true

        generationJob = CoroutineScope(Dispatchers.IO).launch {
            // Normalize to 12 slots; preserve known positions exactly
            val slots = (0 until 12).map { i ->
                knownSlots.getOrNull(i)?.trim()?.lowercase().orEmpty()
            }
            val knownCount = slots.count { it.isNotEmpty() }
            val unknownCount = 12 - knownCount

            // Validate known words up front
            for ((idx, w) in slots.withIndex()) {
                if (w.isNotEmpty() && !Bip39WordList.isValidWord(w)) {
                    onLogUpdate(
                        ActivityLogEntry(
                            dateFormat.format(Date()),
                            "INVALID",
                            "Posición ${idx + 1}: '$w' no es palabra BIP-39 oficial. Corrígelo antes de generar.",
                            w
                        )
                    )
                    isGenerating = false
                    return@launch
                }
            }

            val pool = when {
                wordPack.isNotEmpty() -> wordPack.map { it.trim().lowercase() }.filter { Bip39WordList.isValidWord(it) }
                else -> Bip39WordList.WORD_LIST
            }
            if (pool.isEmpty()) {
                onLogUpdate(
                    ActivityLogEntry(
                        dateFormat.format(Date()),
                        "INVALID",
                        "No hay pack de palabras ni wordlist para rellenar posiciones desconocidas.",
                        ""
                    )
                )
                isGenerating = false
                return@launch
            }

            // Theoretical search space for progress (capped display)
            val spaceEstimate = if (unknownCount == 0) 1.0 else {
                // pool size ^ unknownCount (log-scale safe)
                Math.pow(pool.size.toDouble().coerceAtMost(2048.0), unknownCount.toDouble().coerceAtMost(8.0))
            }

            var windowCount = 0
            var windowStart = System.currentTimeMillis()
            onLogUpdate(
                ActivityLogEntry(
                    dateFormat.format(Date()),
                    "GEN",
                    "Inicio generación · conocidas=$knownCount · pool=${pool.size}",
                    slots.joinToString(" ") { if (it.isEmpty()) "_" else it }
                )
            )
            onStatsUpdate()

            while (isGenerating) {
                currentPosition++
                totalCombinationsCreated++
                windowCount++

                val phraseList = slots.map { known ->
                    if (known.isNotEmpty()) known else pool.random()
                }
                val phraseStr = phraseList.joinToString(" ")
                val phraseHash = sha256Hex(phraseStr)

                val alreadySeen = if (recentHashCache.contains(phraseHash)) {
                    true
                } else {
                    dao.isHashSeen(phraseHash)
                }
                if (alreadySeen) {
                    skippedCount++
                } else {
                    recentHashCache.add(phraseHash)
                    if (recentHashCache.size > CACHE_SOFT_LIMIT) {
                        val drop = recentHashCache.take(CACHE_SOFT_LIMIT / 4)
                        recentHashCache.removeAll(drop.toSet())
                    }
                    // Batch pending hash inserts every 32 to cut SQLite write overhead
                    pendingHashBatch.add(SeenHashEntity(phraseHash))
                    if (pendingHashBatch.size >= 32) {
                        dao.insertHashes(pendingHashBatch.toList())
                        pendingHashBatch.clear()
                    }

                    // Sequence UI at most ~10/s
                    if (System.currentTimeMillis() - lastSequenceUiMs >= 100L) {
                        lastSequenceUiMs = System.currentTimeMillis()
                        onSequenceUpdate(phraseStr)
                    }

                    val isValidBip39 = Bip39WordList.isValidMnemonic(phraseList)

                    if (isValidBip39) {
                        validCount++
                        dao.insertValidPhrase(ValidPhraseEntity(phraseStr))
                        onLogUpdate(
                            ActivityLogEntry(
                                dateFormat.format(Date()),
                                "VALID",
                                "Valid BIP-39 phrase (checksum OK)",
                                phraseStr
                            )
                        )
                    } else {
                        invalidCount++
                        if (invalidCount <= 10L || invalidCount % 250L == 0L) {
                            onLogUpdate(
                                ActivityLogEntry(
                                    dateFormat.format(Date()),
                                    "INVALID",
                                    "Invalid BIP-39 (checksum fail)",
                                    phraseStr
                                )
                            )
                        }
                    }
                }

                val now = System.currentTimeMillis()
                if (now - windowStart >= 1000L) {
                    // Flush leftover hash batch each second
                    if (pendingHashBatch.isNotEmpty()) {
                        dao.insertHashes(pendingHashBatch.toList())
                        pendingHashBatch.clear()
                    }
                    combinationsPerSecond = windowCount
                    windowCount = 0
                    windowStart = now
                    val prog = if (spaceEstimate <= 0) 0.0 else (totalCombinationsCreated / spaceEstimate).coerceIn(0.0, 1.0)
                    queryProgressText = "gen ${(prog * 100).toInt()}% · $combinationsPerSecond/s"
                    onStatsUpdate()
                    // Heartbeat so live activity log never looks frozen while generating
                    onLogUpdate(
                        ActivityLogEntry(
                            dateFormat.format(Date()),
                            "GEN",
                            "Generando $combinationsPerSecond/s · total $totalCombinationsCreated · válidas $validCount · inválidas $invalidCount",
                            currentSequence.take(64)
                        )
                    )
                }

                // Cooperative yield every 64 iterations (no fixed sleep)
                if (totalCombinationsCreated % 64L == 0L) {
                    yield()
                }
            }
        }
    }

    /** SHA-256 hex id for a mnemonic — avoids weak hashCode collisions. */
    fun sha256Hex(phrase: String): String {
        val normalized = Bip39WordList.normalizeMnemonic(phrase)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }



    fun pauseGeneration() {
        isGenerating = false
        generationJob?.cancel()
        // Best-effort flush of pending seen hashes
        try {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                if (pendingHashBatch.isNotEmpty()) {
                    dao.insertHashes(pendingHashBatch.toList())
                    pendingHashBatch.clear()
                }
            }
        } catch (_: Exception) { }
    }

    fun startBlockchainQuery(validPhrases: List<String>, passphrase: String) {
        if (isQuerying) return
        isQuerying = true

        val networks = listOf("Bitcoin", "Litecoin", "Dogecoin", "Ethereum", "Bitcoin Cash", "Ethereum Classic", "Solana", "Arbitrum", "TRX", "USDT ERC-20", "USDT TRC-20")
        val totalValid = validPhrases.size
        // Resume from last persisted checkpoint (pause/stop keeps position)
        var currentIndex = lastQueryIndex.coerceIn(0, totalValid)
        val time0 = dateFormat.format(Date())
        onLogUpdate(
            ActivityLogEntry(
                time0, "QUERY",
                if (currentIndex > 0) "Reanudando consultas desde $currentIndex / $totalValid"
                else "Iniciando consultas 0 / $totalValid",
                "checkpoint=$currentIndex"
            )
        )

        queryJob = CoroutineScope(Dispatchers.IO).launch {
            for (i in currentIndex until totalValid) {
                if (!isQuerying) {
                    lastQueryIndex = i
                    onLogUpdate(
                        ActivityLogEntry(
                            dateFormat.format(Date()), "QUERY",
                            "Consultas en pausa en $i / $totalValid",
                            "checkpoint guardado"
                        )
                    )
                    break
                }
                currentIndex = i + 1
                lastQueryIndex = currentIndex
                val phrase = validPhrases[i]
                queryProgressText = "$currentIndex / $totalValid"
                onStatsUpdate()

                val timeStr = dateFormat.format(Date())
                onLogUpdate(
                    ActivityLogEntry(
                        timeStr, "QUERY",
                        "Consultando frase $currentIndex / $totalValid",
                        phrase.take(72) + if (phrase.length > 72) "…" else ""
                    )
                )

                // ---- Primary BIP-39 / BIP-44 addresses only (priority) ----
                // Alternative BTC paths (BIP84/BIP49) only if primary BTC query fails transiently.
                val primaryTargets = mutableListOf<Pair<String, String>>() // netLabel to address
                for (net in networks) {
                    if (!isQuerying) break
                    try {
                        when (net) {
                            "Bitcoin" -> {
                                val words = phrase.trim().split(Regex("\\s+"))
                                val seed = org.bitcoinj.wallet.DeterministicSeed(words, null, passphrase, 0L)
                                val master = org.bitcoinj.crypto.HDKeyDerivation.createMasterPrivateKey(seed.seedBytes)
                                // PRIMARY: BIP44 m/44'/0'/0'/0/0
                                val bip44 = deriveBitcoinAddressSet(master).firstOrNull { it.first == "BIP44" }?.second
                                    ?: deriveMultiChainAddress(phrase, passphrase, "Bitcoin")
                                if (!bip44.startsWith("error:")) {
                                    primaryTargets.add("Bitcoin/BIP44" to bip44)
                                }
                            }
                            else -> {
                                val addr = deriveMultiChainAddress(phrase, passphrase, net)
                                if (!addr.startsWith("error:")) {
                                    primaryTargets.add(net to addr)
                                } else if (currentIndex <= 3 || currentIndex % 50 == 0) {
                                    onLogUpdate(ActivityLogEntry(timeStr, "QUERY", "Derivación fallida $net", addr))
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (currentIndex <= 3 || currentIndex % 50 == 0) {
                            onLogUpdate(ActivityLogEntry(timeStr, "QUERY", "Derivación fallida $net", e.message ?: ""))
                        }
                    }
                }

                // Live log: list derived addresses about to be scanned
                if (primaryTargets.isEmpty()) {
                    onLogUpdate(
                        ActivityLogEntry(
                            dateFormat.format(Date()), "QUERY",
                            "Sin direcciones derivadas [$currentIndex/$totalValid]",
                            phrase.take(48)
                        )
                    )
                } else {
                    onLogUpdate(
                        ActivityLogEntry(
                            dateFormat.format(Date()), "QUERY",
                            "Escaneando ${primaryTargets.size} direcciones [$currentIndex/$totalValid]",
                            primaryTargets.joinToString(" | ") { (n, a) -> "$n:${a.take(16)}…" }.take(220)
                        )
                    )
                }

                // Query primary targets (limited parallelism)
                val semaphore = kotlinx.coroutines.sync.Semaphore(2)
                val btcPrimaryFailed = java.util.concurrent.atomic.AtomicBoolean(false)
                val jobs = primaryTargets.map { (net, address) ->
                    async(Dispatchers.IO) {
                        if (!isQuerying) return@async
                        semaphore.acquire()
                        try {
                            val balanceNet = when {
                                net.startsWith("Bitcoin/") || net == "Bitcoin" -> "Bitcoin"
                                else -> net
                            }
                            val apiSymbol = when {
                                balanceNet == "Bitcoin" || net.startsWith("Bitcoin/") -> "BTC"
                                balanceNet == "Litecoin" -> "LTC"
                                balanceNet == "Dogecoin" -> "DOGE"
                                balanceNet == "Bitcoin Cash" -> "BCH"
                                balanceNet == "Ethereum" -> "ETH"
                                balanceNet == "TRX" -> "TRX"
                                balanceNet == "USDT ERC-20" -> "USDT"
                                balanceNet == "USDT TRC-20" -> "USDT_TRC20"
                                else -> null
                            }
                            val result = if (apiSymbol != null) {
                                BlockchainApiClient.getBalance(apiSymbol, address)
                            } else {
                                val provider = ProviderRegistry.get(balanceNet)
                                if (provider != null) {
                                    if (!provider.isValidAddress(address)) {
                                        com.example.data.providers.BalanceResult.error(
                                            BalanceStatus.INVALID_ADDRESS, address, balanceNet
                                        )
                                    } else {
                                        provider.queryBalanceCached(address)
                                    }
                                } else {
                                    com.example.data.providers.BalanceResult.error(
                                        BalanceStatus.UNSUPPORTED_NETWORK, address, balanceNet, "No provider"
                                    )
                                }
                            }
                            // Always log every address scan so the live feed shows work in progress
                            val ts = dateFormat.format(Date())
                            when {
                                result.hasPositiveBalance -> {
                                    balanceFoundCount++
                                    val cacheTag = if (result.fromCache) " [caché]" else " [live]"
                                    val balanceStr = "${result.displayAmount()} ($net)$cacheTag"
                                    onLogUpdate(
                                        ActivityLogEntry(
                                            ts, "BALANCE",
                                            "¡FONDOS $net [$currentIndex/$totalValid]!",
                                            "$address → $balanceStr"
                                        )
                                    )
                                    onWalletFound(
                                        WalletItem(
                                            id = UUID.randomUUID().toString(),
                                            phrase = phrase,
                                            address = "$net: $address",
                                            balance = balanceStr,
                                            timestamp = ts,
                                            queryStatus = result.status.name + if (result.fromCache) "_CACHE" else "_LIVE",
                                            network = balanceNet
                                        )
                                    )
                                    sendPushNotification("¡Fondos Encontrados ($net)!", "Saldo: $balanceStr")
                                }
                                result.status == BalanceStatus.ZERO_BALANCE -> {
                                    onLogUpdate(
                                        ActivityLogEntry(
                                            ts, "QUERY",
                                            "Saldo 0 · $net [$currentIndex/$totalValid]",
                                            address
                                        )
                                    )
                                }
                                else -> {
                                    if (balanceNet == "Bitcoin") btcPrimaryFailed.set(true)
                                    onLogUpdate(
                                        ActivityLogEntry(
                                            ts, "ERROR",
                                            "${result.status} · $net [$currentIndex/$totalValid]",
                                            "${result.message.ifBlank { result.status.name }} @ $address".take(180)
                                        )
                                    )
                                }
                            }
                        } finally {
                            semaphore.release()
                        }
                    }
                }
                jobs.awaitAll()

                // ---- Fallback: other BTC derivations only if primary BIP44 query failed ----
                if (isQuerying && btcPrimaryFailed.get()) {
                    try {
                        val words = phrase.trim().split(Regex("\\s+"))
                        val seed = org.bitcoinj.wallet.DeterministicSeed(words, null, passphrase, 0L)
                        val master = org.bitcoinj.crypto.HDKeyDerivation.createMasterPrivateKey(seed.seedBytes)
                        val alt = deriveBitcoinAddressSet(master)
                            .filter { it.first != "BIP44" }
                        for ((label, addr) in alt) {
                            if (!isQuerying) break
                            if (addr.startsWith("error:")) continue
                            val result = BlockchainApiClient.getBalance("BTC", addr)
                            if (result.hasPositiveBalance) {
                                balanceFoundCount++
                                val balanceStr = "${result.displayAmount()} (Bitcoin/$label)"
                                onLogUpdate(
                                    ActivityLogEntry(
                                        timeStr, "BALANCE",
                                        "¡FONDOS (fallback $label)!",
                                        "$addr -> $balanceStr"
                                    )
                                )
                                onWalletFound(
                                    WalletItem(
                                        id = UUID.randomUUID().toString(),
                                        phrase = phrase,
                                        address = "Bitcoin/$label: $addr",
                                        balance = balanceStr,
                                        timestamp = timeStr,
                                        queryStatus = "SUCCESS_FALLBACK_$label",
                                        network = "Bitcoin"
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) { }
                }


                onStatsUpdate()
            }
            if (isQuerying && currentIndex >= totalValid) {
                lastQueryIndex = 0
                onLogUpdate(
                    ActivityLogEntry(
                        dateFormat.format(Date()), "QUERY",
                        "Consultas completadas ($totalValid frases)",
                        "checkpoint reiniciado"
                    )
                )
            }
            isQuerying = false
        }
    }

    fun pauseQuery() {
        // Keep lastQueryIndex — next start resumes here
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
        pendingHashBatch.clear()
        ProviderHttp.clearSessionCaches()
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
     * BIP-39 mnemonic + passphrase → 64-byte seed.
     * Delegates to [Bip39WordList.mnemonicToSeed]: NFKD normalization,
     * PBKDF2-HMAC-SHA512, 2048 iterations, salt = "mnemonic" + passphrase.
     */
    private fun mnemonicToSeed(mnemonic: String, passphrase: String = ""): ByteArray {
        return Bip39WordList.mnemonicToSeed(mnemonic, passphrase)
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
                "Bitcoin" -> {
                    // Priority: BIP44 (BIP-39 → BIP-32 → BIP-44). Other paths only via fallback query.
                    val addrs = deriveBitcoinAddressSet(masterKey)
                    addrs.firstOrNull { it.first == "BIP44" }?.second
                        ?: addrs.firstOrNull()?.second
                        ?: "error:no-btc-addr"
                }
                "Bitcoin Cash" -> {
                    // BIP44 coin type 145 for BCH; CashAddr of hash160 (NOT a BTC Base58 with prefix)
                    deriveBitcoinCashCashAddr(masterKey)
                }
                "Ethereum", "USDT ERC-20" -> {
                    // BIP44 Ethereum coin type 60: m/44'/60'/0'/0/0
                    try {
                        ethAddressFromKey(deriveEvmKey(masterKey, coinType = 60))
                    } catch (e: IllegalStateException) {
                        "error:keccak-unavailable"
                    }
                }
                "Ethereum Classic" -> {
                    // BIP44 ETC coin type 61: m/44'/61'/0'/0/0
                    try {
                        ethAddressFromKey(deriveEvmKey(masterKey, coinType = 61))
                    } catch (e: IllegalStateException) {
                        "error:keccak-unavailable"
                    }
                }
                "Arbitrum" -> {
                    // Same address format as ETH (EVM); balance queried on Arbitrum RPC only
                    try {
                        ethAddressFromKey(deriveEvmKey(masterKey, coinType = 60))
                    } catch (e: IllegalStateException) {
                        "error:keccak-unavailable"
                    }
                }
                "Solana" -> {
                    val seedBytes = mnemonicToSeed(phrase, passphrase)
                    SolanaAddress.fromSeed(seedBytes)
                }
                "TRX", "USDT TRC-20" -> {
                    // BIP44 coin type 195: m/44'/195'/0'/0/0
                    val key = deriveEvmKey(masterKey, coinType = 195)
                    TronAddress.fromDeterministicKey(key)
                }
                "Litecoin" -> {
                    // BIP44 coin type 2, P2PKH version 0x30
                    val key = deriveEvmKey(masterKey, coinType = 2) // same path helper: purpose 44
                    val hash160 = org.bitcoinj.core.Utils.sha256hash160(key.pubKey)
                    val payload = ByteArray(21)
                    payload[0] = 0x30.toByte()
                    System.arraycopy(hash160, 0, payload, 1, 20)
                    Base58.encodeCheck(payload)
                }
                "Dogecoin" -> {
                    // BIP44 coin type 3, P2PKH version 0x1e
                    val key = deriveEvmKey(masterKey, coinType = 3)
                    val hash160 = org.bitcoinj.core.Utils.sha256hash160(key.pubKey)
                    val payload = ByteArray(21)
                    payload[0] = 0x1e.toByte()
                    System.arraycopy(hash160, 0, payload, 1, 20)
                    Base58.encodeCheck(payload)
                }
                else -> "error:unsupported-network"
            }
        } catch (e: Exception) {
            "error:${e.message?.take(24)}"
        }
    }


    /**
     * Derive multiple Bitcoin receive addresses (account 0 / change 0 / index 0):
     * - BIP44 Legacy P2PKH          m/44'/0'/0'/0/0
     * - BIP49 Nested SegWit P2SH-P2WPKH m/49'/0'/0'/0/0
     * - BIP84 Native SegWit bech32   m/84'/0'/0'/0/0
     * One address is never enough to cover a whole wallet; the scanner checks all of these.
     */
    private fun deriveBitcoinAddressSet(masterKey: org.bitcoinj.crypto.DeterministicKey): List<Pair<String, String>> {
        val params = org.bitcoinj.params.MainNetParams.get()
        val results = mutableListOf<Pair<String, String>>()

        fun pathKey(purpose: Int): org.bitcoinj.crypto.DeterministicKey {
            val p = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(masterKey, org.bitcoinj.crypto.ChildNumber(purpose, true))
            val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(p, org.bitcoinj.crypto.ChildNumber(0, true))
            val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
            val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
            return org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
        }

        // BIP44 Legacy
        try {
            val key44 = pathKey(44)
            val legacy = org.bitcoinj.core.LegacyAddress.fromKey(params, key44).toString()
            results.add("BIP44" to legacy)
        } catch (_: Exception) { }

        // BIP49 Nested SegWit (P2SH-P2WPKH)
        try {
            val key49 = pathKey(49)
            val segwitKey = org.bitcoinj.script.ScriptBuilder.createP2WPKHOutputScript(key49)
            val p2sh = org.bitcoinj.script.ScriptBuilder.createP2SHOutputScript(segwitKey)
            val addr49 = org.bitcoinj.core.LegacyAddress.fromScriptHash(params, p2sh.pubKeyHash).toString()
            results.add("BIP49" to addr49)
        } catch (_: Exception) { }

        // BIP84 Native SegWit
        try {
            val key84 = pathKey(84)
            val addr84 = org.bitcoinj.core.SegwitAddress.fromKey(params, key84).toString()
            results.add("BIP84" to addr84)
        } catch (_: Exception) { }

        return results
    }

    private fun deriveEvmKey(masterKey: org.bitcoinj.crypto.DeterministicKey, coinType: Int): org.bitcoinj.crypto.DeterministicKey {
        val purpose = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(masterKey, org.bitcoinj.crypto.ChildNumber(44, true))
        val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(purpose, org.bitcoinj.crypto.ChildNumber(coinType, true))
        val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
        val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
        return org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
    }

    /**
     * Bitcoin Cash CashAddr (P2PKH) from BIP44 path m/44'/145'/0'/0/0.
     * Uses hash160 of the compressed pubkey encoded with CashAddr — never a BTC Base58 string.
     */
    private fun deriveBitcoinCashCashAddr(masterKey: org.bitcoinj.crypto.DeterministicKey): String {
        return try {
            val purpose = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(masterKey, org.bitcoinj.crypto.ChildNumber(44, true))
            val coin = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(purpose, org.bitcoinj.crypto.ChildNumber(145, true))
            val account = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(coin, org.bitcoinj.crypto.ChildNumber(0, true))
            val change = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(account, org.bitcoinj.crypto.ChildNumber(0, false))
            val key = org.bitcoinj.crypto.HDKeyDerivation.deriveChildKey(change, org.bitcoinj.crypto.ChildNumber(0, false))
            val pubCompressed = key.pubKey // compressed
            val hash160 = org.bitcoinj.core.Utils.sha256hash160(pubCompressed)
            CashAddr.encodeP2pkh(hash160, "bitcoincash")
        } catch (e: Exception) {
            "error:bch:${e.message?.take(20)}"
        }
    }

    /**
     * Ethereum address from EC key:
     * Keccak-256(uncompressed pubkey without 0x04 prefix) → last 20 bytes → EIP-55 checksum.
     * Never substitutes SHA-256 for Keccak.
     */
    private fun ethAddressFromKey(key: org.bitcoinj.crypto.DeterministicKey): String {
        val pub = key.pubKeyPoint.getEncoded(false) // 65 bytes, 0x04 || X || Y
        require(pub.size == 65 && pub[0] == 0x04.toByte()) { "expected uncompressed pubkey" }
        val pubNoPrefix = pub.copyOfRange(1, 65)
        val hash = keccak256(pubNoPrefix)
        val addrBytes = hash.copyOfRange(12, 32) // last 20 bytes
        val rawHex = addrBytes.joinToString("") { "%02x".format(it) }
        return toEip55Address(rawHex)
    }

    /** EIP-55 checksummed 0x address. */
    private fun toEip55Address(rawHexLower: String): String {
        val hex = rawHexLower.lowercase().removePrefix("0x")
        val hash = keccak256(hex.toByteArray(Charsets.US_ASCII))
        val sb = StringBuilder("0x")
        for (i in hex.indices) {
            val nibble = (hash[i / 2].toInt() ushr (if (i % 2 == 0) 4 else 0)) and 0x0f
            sb.append(if (nibble >= 8) hex[i].uppercaseChar() else hex[i])
        }
        return sb.toString()
    }

    /**
     * Keccak-256 only. Uses BouncyCastle (shipped with bitcoinj).
     * Throws if unavailable — never falls back to SHA-256.
     */
    private fun keccak256(input: ByteArray): ByteArray {
        return try {
            val digest = org.bouncycastle.crypto.digests.KeccakDigest(256)
            digest.update(input, 0, input.size)
            val out = ByteArray(digest.digestSize)
            digest.doFinal(out, 0)
            out
        } catch (e: Exception) {
            throw IllegalStateException("Keccak-256 unavailable; cannot derive Ethereum address", e)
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
                "Bitcoin Cash" -> queryBitcoinCashBalance(address)
                "Ethereum" -> queryEvmBalance(
                    address,
                    expectedChainId = 1L,
                    endpoints = listOf(
                        "https://cloudflare-eth.com",
                        "https://rpc.ankr.com/eth",
                        "https://ethereum.publicnode.com"
                    )
                )
                "Ethereum Classic" -> queryEvmBalance(
                    address,
                    expectedChainId = 61L,
                    endpoints = listOf(
                        "https://etc.rivet.link",
                        "https://etc.mytokenpocket.vip",
                        "https://rpc.ankr.com/etc"
                    )
                )
                "Arbitrum" -> queryEvmBalance(
                    address,
                    expectedChainId = 42161L,
                    endpoints = listOf(
                        "https://arb1.arbitrum.io/rpc",
                        "https://rpc.ankr.com/arbitrum",
                        "https://arbitrum-one.publicnode.com"
                    )
                )
                "Solana" -> querySolanaBalance(address)
                "TRX" -> queryTrxBalance(address)
                "USDT ERC-20" -> queryErc20Balance(address, Erc20Token.USDT_ETHEREUM)
                "USDT TRC-20" -> queryTrc20Balance(address, Trc20Token.USDT_TRON)
                else -> 0.0
            }
        } catch (e: Exception) {
            0.0
        }
    }

    private fun queryBlockCypherBalance(coin: String, address: String): Double {
        val url = "https://api.blockcypher.com/v1/$coin/main/addrs/$address/balance"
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

    /** BCH balance via BlockCypher using full CashAddr (with or without prefix). */
    private fun queryBitcoinCashBalance(cashAddr: String): Double {
        if (!CashAddr.isValidFormat(cashAddr) && !cashAddr.startsWith("error:")) {
            // still try API; may accept legacy cashaddr without prefix
        }
        // BlockCypher BCH accepts cashaddr; keep full form when possible
        val urlAddr = cashAddr
        val url = "https://api.blockcypher.com/v1/bch/main/addrs/$urlAddr/balance"
        val request = Request.Builder().url(url).header("User-Agent", "SeedRecovery/1.0").build()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.code == 429) {
                    Thread.sleep(2000)
                    return 0.0
                }
                if (!response.isSuccessful) return 0.0
                val body = response.body?.string() ?: return 0.0
                val json = JSONObject(body)
                json.optLong("final_balance", 0L).toDouble() / 100_000_000.0
            }
        } catch (_: Exception) {
            0.0
        }
    }

    /**
     * EVM balance via JSON-RPC. Verifies eth_chainId when [expectedChainId] is set
     * so Ethereum / ETC / Arbitrum are not mixed.
     */
    private fun queryEvmBalance(
        address: String,
        expectedChainId: Long?,
        endpoints: List<String>
    ): Double {
        for (endpoint in endpoints) {
            try {
                if (expectedChainId != null) {
                    val chainId = ethChainId(endpoint) ?: continue
                    if (chainId != expectedChainId) continue
                }
                val payload =
                    """{"jsonrpc":"2.0","method":"eth_getBalance","params":["$address","latest"],"id":1}"""
                val body = payload.toRequestBody("application/json".toMediaTypeOrNull())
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
                    if (json.has("error")) return@use
                    val hex = json.optString("result", "0x0")
                    if (hex.isBlank() || hex == "null") return@use
                    val wei = hex.removePrefix("0x").toBigIntegerOrNull(16) ?: return@use
                    return wei.toDouble() / 1e18
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    private fun ethChainId(endpoint: String): Long? {
        return try {
            val payload = """{"jsonrpc":"2.0","method":"eth_chainId","params":[],"id":1}"""
            val body = payload.toRequestBody("application/json".toMediaTypeOrNull())
            val request = Request.Builder()
                .url(endpoint)
                .post(body)
                .header("Content-Type", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val text = response.body?.string() ?: return null
                val json = JSONObject(text)
                val hex = json.optString("result", "")
                if (hex.isBlank()) return null
                hex.removePrefix("0x").toLongOrNull(16)
            }
        } catch (_: Exception) {
            null
        }
    }


    /** Solana public RPC: getBalance (lamports → SOL). */
    private fun querySolanaBalance(address: String): Double {
        if (!SolanaAddress.isValidAddress(address)) return 0.0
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
                    if (json.has("error")) return@use
                    val result = json.optJSONObject("result") ?: return@use
                    val lamports = result.optLong("value", 0L)
                    return lamports.toDouble() / 1_000_000_000.0 // lamports → SOL
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    /** Native TRX balance (sun → TRX). Never used for USDT TRC-20. */
    private fun queryTrxBalance(address: String): Double {
        if (!TronAddress.isValidAddress(address)) return 0.0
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

    /**
     * ERC-20 balanceOf via eth_call. Does NOT use eth_getBalance (native ETH).
     * Selector: keccak256("balanceOf(address)")[0:4] = 0x70a08231
     */
    private fun queryErc20Balance(holderAddress: String, token: Erc20Token): Double {
        val holder = holderAddress.removePrefix("0x").removePrefix("0X").lowercase()
        if (holder.length != 40) return 0.0
        // balanceOf(address) selector + 32-byte padded address
        val data = "0x70a08231000000000000000000000000$holder"
        val call = JSONObject()
            .put("to", token.contract)
            .put("data", data)
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "eth_call")
            .put("params", org.json.JSONArray().put(call).put("latest"))
            .put("id", 1)
            .toString()
        val body = payload.toRequestBody("application/json".toMediaTypeOrNull())

        for (endpoint in token.rpcEndpoints) {
            try {
                val chainId = ethChainId(endpoint)
                if (chainId != null && chainId != token.chainId) continue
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
                    if (json.has("error")) return@use
                    val hex = json.optString("result", "")
                    if (hex.isBlank() || hex == "0x" || hex == "null") return@use
                    val raw = hex.removePrefix("0x").toBigIntegerOrNull(16) ?: return@use
                    val divisor = Math.pow(10.0, token.decimals.toDouble())
                    return raw.toDouble() / divisor
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    /**
     * TRC-20 balanceOf via TronGrid triggerconstantcontract.
     * Returns token units (USDT), never native TRX.
     */
    private fun queryTrc20Balance(holderBase58: String, token: Trc20Token): Double {
        if (!TronAddress.isValidAddress(holderBase58)) return 0.0
        // parameter: address without 41 prefix, hex-padded to 32 bytes (ABI style)
        val ownerHex = tronAddressToHexParam(holderBase58) ?: return 0.0
        val bodyJson = JSONObject()
            .put("owner_address", holderBase58)
            .put("contract_address", token.contractBase58)
            .put("function_selector", "balanceOf(address)")
            .put("parameter", ownerHex)
            .put("visible", true)
            .toString()
        val body = bodyJson.toRequestBody("application/json".toMediaTypeOrNull())
        val endpoints = listOf(
            "https://api.trongrid.io/wallet/triggerconstantcontract",
            "https://api.tronstack.io/wallet/triggerconstantcontract"
        )
        for (url in endpoints) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .post(body)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "SeedRecovery/1.0")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 429) {
                        Thread.sleep(2000)
                        return@use
                    }
                    if (!response.isSuccessful) return@use
                    val text = response.body?.string() ?: return@use
                    val json = JSONObject(text)
                    val resultArr = json.optJSONArray("constant_result")
                    if (resultArr == null || resultArr.length() == 0) return@use
                    val hex = resultArr.getString(0)
                    if (hex.isBlank()) return@use
                    val raw = hex.toBigIntegerOrNull(16) ?: return@use
                    val divisor = Math.pow(10.0, token.decimals.toDouble())
                    return raw.toDouble() / divisor
                }
            } catch (_: Exception) { }
        }
        return 0.0
    }

    /** TRON Base58 → 32-byte hex parameter for ABI address (strip 0x41, left-pad). */
    private fun tronAddressToHexParam(base58: String): String? {
        return try {
            val decoded = Base58.decode(base58)
            if (decoded.size != 25) return null
            val addr20 = decoded.copyOfRange(1, 21) // skip 0x41
            addr20.joinToString("") { "%02x".format(it) }.padStart(64, '0')
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Search among known valid phrases / derived addresses.
     * Text match alone is NOT proof of funds.
     * Only entries with confirmed on-chain balance are marked SUCCESS with amount.
     */
    /**
     * Local coincidence search: phrase text OR any derived address.
     * Does NOT require a positive balance to report a match (association only).
     * Optional balance is attached when ApiClient/provider responds quickly.
     */
    fun searchMatch(query: String, validPhrases: List<String>, passphrase: String = ""): List<WalletItem> {
        val results = mutableListOf<WalletItem>()
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return results
        val q = cleanQuery.lowercase()
        val timeStr = dateFormat.format(Date())
        val catalog = buildPhraseAddressCatalog(validPhrases, passphrase = passphrase)

        for (entry in catalog) {
            val phraseMatched = entry.phrase.lowercase().contains(q) || entry.phrase.lowercase() == q
            val addrHit = entry.addresses.firstOrNull { (_, addr) ->
                addr.equals(cleanQuery, ignoreCase = true) || addr.lowercase().contains(q)
            }
            if (!phraseMatched && addrHit == null) continue

            if (addrHit != null) {
                val (net, address) = addrHit
                // Optional live balance (non-blocking for match validity)
                val bal = try {
                    val sym = networkToApiSymbol(net)
                    if (sym != null) BlockchainApiClient.getBalance(sym, address)
                    else ProviderRegistry.get(net)?.queryBalanceCached(address)
                } catch (_: Exception) { null }
                val balanceText = when {
                    bal == null -> "asociación local"
                    bal.hasPositiveBalance -> "${bal.displayAmount()} (${bal.network})"
                    bal.status == BalanceStatus.ZERO_BALANCE -> "0 (verificado)"
                    else -> "no confirmado: ${bal.status.name}"
                }
                results.add(
                    WalletItem(
                        id = java.util.UUID.randomUUID().toString(),
                        phrase = entry.phrase,
                        address = "$net: $address",
                        balance = balanceText,
                        timestamp = timeStr,
                        queryStatus = if (bal?.hasPositiveBalance == true) "SUCCESS" else "LOCAL_MATCH",
                        network = net
                    )
                )
            } else {
                // Phrase text match — list primary addresses
                for ((net, address) in entry.addresses.take(6)) {
                    results.add(
                        WalletItem(
                            id = java.util.UUID.randomUUID().toString(),
                            phrase = entry.phrase,
                            address = "$net: $address",
                            balance = "asociación local",
                            timestamp = timeStr,
                            queryStatus = "LOCAL_MATCH",
                            network = net
                        )
                    )
                }
            }
        }

        // Direct address not in catalog: try providers / ApiClient validation
        if (results.isEmpty() && !cleanQuery.contains(' ')) {
            for (sym in listOf("BTC", "ETH", "BCH", "LTC", "DOGE", "TRX", "USDT")) {
                val bal = try {
                    BlockchainApiClient.getBalance(sym, cleanQuery)
                } catch (_: Exception) { null } ?: continue
                if (bal.status == BalanceStatus.INVALID_ADDRESS) continue
                results.add(
                    WalletItem(
                        id = java.util.UUID.randomUUID().toString(),
                        phrase = "(frase desconocida en pack local)",
                        address = "$sym: $cleanQuery",
                        balance = when {
                            bal.hasPositiveBalance -> bal.displayAmount()
                            bal.status == BalanceStatus.ZERO_BALANCE -> "0 (verificado)"
                            else -> bal.status.name
                        },
                        timestamp = timeStr,
                        queryStatus = bal.status.name,
                        network = sym
                    )
                )
                break
            }
        }
        return results
    }

    data class PhraseAddressEntry(
        val phrase: String,
        val addresses: List<Pair<String, String>> // network label → address
    )

    /** Derive all supported-chain addresses for each valid phrase (no HTTP). */
    fun buildPhraseAddressCatalog(
        validPhrases: List<String>,
        passphrase: String = "",
        limit: Int = Int.MAX_VALUE
    ): List<PhraseAddressEntry> {
        val nets = listOf(
            "Bitcoin", "Litecoin", "Dogecoin", "Ethereum", "Bitcoin Cash",
            "TRX", "USDT ERC-20", "USDT TRC-20", "Solana"
        )
        val out = ArrayList<PhraseAddressEntry>(minOf(validPhrases.size, limit))
        for (phrase in validPhrases) {
            if (out.size >= limit) break
            val addrs = mutableListOf<Pair<String, String>>()
            for (net in nets) {
                try {
                    if (net == "Bitcoin") {
                        val words = phrase.trim().split(Regex("\\s+"))
                        val seed = org.bitcoinj.wallet.DeterministicSeed(words, null, passphrase, 0L)
                        val master = org.bitcoinj.crypto.HDKeyDerivation.createMasterPrivateKey(seed.seedBytes)
                        for ((label, addr) in deriveBitcoinAddressSet(master)) {
                            if (!addr.startsWith("error:")) addrs.add("Bitcoin/$label" to addr)
                        }
                    } else {
                        val a = deriveMultiChainAddress(phrase, passphrase, net)
                        if (!a.startsWith("error:") && a.isNotBlank()) addrs.add(net to a)
                    }
                } catch (_: Exception) { }
            }
            out.add(PhraseAddressEntry(phrase, addrs))
        }
        return out
    }

    private fun networkToApiSymbol(net: String): String? = when {
        net.startsWith("Bitcoin") -> "BTC"
        net == "Litecoin" -> "LTC"
        net == "Dogecoin" -> "DOGE"
        net == "Bitcoin Cash" -> "BCH"
        net == "Ethereum" || net == "USDT ERC-20" -> if (net == "USDT ERC-20") "USDT" else "ETH"
        net == "TRX" -> "TRX"
        net == "USDT TRC-20" -> "USDT_TRC20"
        else -> null
    }

    /**
     * Activity / balance snapshot across ALL supported networks.
     * If [query] is a mnemonic, derives one address per chain.
     * If it is an address, probes each network that accepts the format.
     * Returns a multi-line summary in NetworkActivityItem.network / status fields.
     * For UI that needs one card per chain, use [queryNetworkActivityAll].
     */
    fun queryNetworkActivity(query: String): NetworkActivityItem {
        val all = queryNetworkActivityAll(query)
        if (all.isEmpty()) {
            return NetworkActivityItem(
                address = query.trim(),
                network = "",
                createdAt = "desconocido",
                status = "Sin resultados",
                inactivityDuration = "desconocido",
                txCount = null,
                totalReceived = "desconocido",
                queryStatus = BalanceStatus.INVALID_RESPONSE.name
            )
        }
        // Prefer first SUCCESS / ZERO, else first entry
        val best = all.firstOrNull {
            it.queryStatus == BalanceStatus.SUCCESS.name || it.queryStatus == BalanceStatus.ZERO_BALANCE.name
        } ?: all.first()
        val summary = all.joinToString(" · ") { "${it.network}:${it.queryStatus}" }
        return best.copy(
            status = best.status + " | redes: " + summary.take(200),
            network = all.joinToString(",") { it.network }
        )
    }

    fun queryNetworkActivityAll(query: String): List<NetworkActivityItem> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return emptyList()
        val results = mutableListOf<NetworkActivityItem>()
        val isMnemonic = cleanQuery.contains(" ") && Bip39WordList.isValidMnemonic(cleanQuery)

        data class Target(val networkLabel: String, val symbol: String?, val address: String, val providerId: String?)

        val targets = mutableListOf<Target>()
        if (isMnemonic) {
            val catalog = buildPhraseAddressCatalog(listOf(cleanQuery), "", 1)
            for ((net, addr) in catalog.firstOrNull()?.addresses.orEmpty()) {
                targets.add(Target(net, networkToApiSymbol(net), addr, net.substringBefore("/")))
            }
            // Also ETC / Arbitrum via providers
            for (pid in listOf("Ethereum Classic", "Arbitrum")) {
                val a = try {
                    ProviderRegistry.get(pid)?.deriveAddressCached(cleanQuery, "") ?: continue
                } catch (_: Exception) { continue }
                if (!a.startsWith("error:")) targets.add(Target(pid, null, a, pid))
            }
        } else {
            // Probe by format
            val a = cleanQuery
            when {
                a.startsWith("bitcoincash:", true) || (a.startsWith("q") && a.length > 30) ->
                    targets.add(Target("Bitcoin Cash", "BCH", a, "Bitcoin Cash"))
                a.startsWith("T") && a.length in 30..36 -> {
                    targets.add(Target("TRX", "TRX", a, "TRX"))
                    targets.add(Target("USDT TRC-20", "USDT_TRC20", a, "USDT TRC-20"))
                }
                a.startsWith("0x") && a.length == 42 -> {
                    targets.add(Target("Ethereum", "ETH", a, "Ethereum"))
                    targets.add(Target("USDT ERC-20", "USDT", a, "USDT ERC-20"))
                    targets.add(Target("Ethereum Classic", null, a, "Ethereum Classic"))
                    targets.add(Target("Arbitrum", null, a, "Arbitrum"))
                }
                a.startsWith("bc1") || a.startsWith("1") || a.startsWith("3") ->
                    targets.add(Target("Bitcoin", "BTC", a, "Bitcoin"))
                a.startsWith("ltc1") || a.startsWith("L") || a.startsWith("M") ->
                    targets.add(Target("Litecoin", "LTC", a, null))
                a.startsWith("D") ->
                    targets.add(Target("Dogecoin", "DOGE", a, null))
                else -> {
                    // try all ApiClient symbols
                    for (sym in listOf("BTC", "LTC", "ETH", "DOGE", "BCH", "TRX")) {
                        targets.add(Target(sym, sym, a, null))
                    }
                }
            }
        }

        for (t in targets.distinctBy { it.networkLabel + it.address }) {
            val act = try {
                if (t.symbol != null) {
                    val bal = BlockchainApiClient.getBalance(t.symbol, t.address)
                    // Map balance-only into activity-shaped result
                    com.example.data.providers.ActivityResult(
                        status = bal.status,
                        address = t.address,
                        network = t.networkLabel,
                        balance = bal.balance,
                        txCount = null,
                        totalReceived = null,
                        message = bal.message
                    )
                } else {
                    val p = ProviderRegistry.get(t.providerId ?: t.networkLabel)
                    p?.queryActivity(t.address) ?: continue
                }
            } catch (_: Exception) {
                continue
            }
            if (act.status == BalanceStatus.INVALID_ADDRESS) continue
            val created = if (act.firstSeenUnix != null) {
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                    .format(java.util.Date(act.firstSeenUnix * 1000))
            } else "desconocido"
            val inactivity = when {
                act.lastSeenUnix != null -> {
                    val days = (System.currentTimeMillis() / 1000 - act.lastSeenUnix) / 86400
                    "$days días desde última tx"
                }
                act.txCount == 0 -> "Sin transacciones (verificado)"
                else -> "desconocido"
            }
            val statusText = when (act.status) {
                BalanceStatus.SUCCESS, BalanceStatus.ZERO_BALANCE ->
                    if (act.txCount == null) "Saldo consultado; historial parcial"
                    else if (act.txCount == 0) "Sin movimientos"
                    else "Activa (tx=${act.txCount})"
                else -> "No consultable (${act.status.name})"
            }
            results.add(
                NetworkActivityItem(
                    address = t.address,
                    network = t.networkLabel,
                    createdAt = created,
                    status = statusText,
                    inactivityDuration = inactivity,
                    txCount = act.txCount,
                    totalReceived = act.totalReceived?.toString() ?: "desconocido",
                    queryStatus = act.status.name,
                    balance = act.balance?.toString() ?: ""
                )
            )
        }
        return results
    }

    private fun detectProviderForAddress(address: String): com.example.data.providers.BlockchainProvider? {
        val a = address.trim()
        return when {
            a.startsWith("bitcoincash:", true) || a.startsWith("q") || a.startsWith("p") ->
                ProviderRegistry.get("Bitcoin Cash")
            a.startsWith("0x") && a.length == 42 -> ProviderRegistry.get("Ethereum")
            a.startsWith("T") && TronAddress.isValidAddress(a) -> ProviderRegistry.get("TRX")
            a.startsWith("bc1") || a.startsWith("1") || a.startsWith("3") -> ProviderRegistry.get("Bitcoin")
            SolanaAddress.isValidAddress(a) -> ProviderRegistry.get("Solana")
            else -> null
        }
    }

    private fun formatUnix(unixSec: Long): String {
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            sdf.format(java.util.Date(unixSec * 1000))
        } catch (_: Exception) {
            "desconocido"
        }
    }


}

