package com.example

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ActivityLogEntry
import com.example.data.Bip39WordList
import com.example.data.CryptoRecoveryEngine
import com.example.data.remote.BlockchainApiClient
import com.example.data.remote.WalletScannerRepository
import com.example.data.NetworkActivityItem
import com.example.data.PhraseDatabase
import com.example.data.WalletItem


import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader


class MainViewModel(application: Application) : AndroidViewModel(application) {
    val engine = CryptoRecoveryEngine(application)

    // UI States — 12 fixed BIP-39 positions ("" = unknown, non-empty = known locked word)
    private val _userWords = MutableStateFlow(List(12) { "" })
    val userWords: StateFlow<List<String>> = _userWords.asStateFlow()

    private val _wordPack = MutableStateFlow<List<String>>(emptyList())
    val wordPack: StateFlow<List<String>> = _wordPack.asStateFlow()

    private val _passphrase = MutableStateFlow("")
    val passphrase: StateFlow<String> = _passphrase.asStateFlow()

    // Scanner live stats
    private val _cps = MutableStateFlow(0)
    val cps: StateFlow<Int> = _cps.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _isQuerying = MutableStateFlow(false)
    val isQuerying: StateFlow<Boolean> = _isQuerying.asStateFlow()

    private val _totalCreated = MutableStateFlow(0L)
    val totalCreated: StateFlow<Long> = _totalCreated.asStateFlow()

    private val _invalidCount = MutableStateFlow(0L)
    val invalidCount: StateFlow<Long> = _invalidCount.asStateFlow()

    private val _validCount = MutableStateFlow(0L)
    val validCount: StateFlow<Long> = _validCount.asStateFlow()

    private val _balanceFoundCount = MutableStateFlow(0L)
    val balanceFoundCount: StateFlow<Long> = _balanceFoundCount.asStateFlow()

    private val _skippedCount = MutableStateFlow(0L)
    val skippedCount: StateFlow<Long> = _skippedCount.asStateFlow()

    private val _queryProgress = MutableStateFlow("0 / 0")
    val queryProgress: StateFlow<String> = _queryProgress.asStateFlow()

    private val _currentSequence = MutableStateFlow("")
    val currentSequence: StateFlow<String> = _currentSequence.asStateFlow()

    private val _activityLogs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val activityLogs: StateFlow<List<ActivityLogEntry>> = _activityLogs.asStateFlow()

    private val _wallets = MutableStateFlow<List<WalletItem>>(emptyList())
    val wallets: StateFlow<List<WalletItem>> = _wallets.asStateFlow()

    private val _validPhrases = MutableStateFlow<List<String>>(emptyList())
    val validPhrases: StateFlow<List<String>> = _validPhrases.asStateFlow()

    /** Duplicates detected when importing a pack: phrase that was already present. */
    private val _duplicatePhrases = MutableStateFlow<List<String>>(emptyList())
    val duplicatePhrases: StateFlow<List<String>> = _duplicatePhrases.asStateFlow()

    // Search state


    private val _searchResults = MutableStateFlow<List<WalletItem>>(emptyList())
    val searchResults: StateFlow<List<WalletItem>> = _searchResults.asStateFlow()

    // Network state
    private val _networkActivity = MutableStateFlow<NetworkActivityItem?>(null)
    val networkActivity: StateFlow<NetworkActivityItem?> = _networkActivity.asStateFlow()

    init {
        loadDefaultWordPack(application)
        // Restore valid phrases from Room so progress survives app restarts
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val persisted = engine.loadPersistedValidPhrases()
                if (persisted.isNotEmpty()) {
                    _validPhrases.update { (it + persisted).distinct() }
                }
            } catch (_: Exception) { }
        }

        engine.onSequenceUpdate = { seq ->
            _currentSequence.update { seq }
        }

        engine.onLogUpdate = { log ->
            _activityLogs.update { listOf(log) + it.take(99) }
            if (log.type == "VALID") {
                // No hard memory cap — Room keeps all phrases on disk
                _validPhrases.update { (it + log.details).distinct() }
            }

        }

        engine.onStatsUpdate = {
            // Already off-main from engine; StateFlow is thread-safe
            _cps.value = engine.combinationsPerSecond
            _totalCreated.value = engine.totalCombinationsCreated
            _invalidCount.value = engine.invalidCount
            _validCount.value = engine.validCount
            _balanceFoundCount.value = engine.balanceFoundCount
            _skippedCount.value = engine.skippedCount
            _queryProgress.value = engine.queryProgressText
            _isGenerating.value = engine.isGenerating
            _isQuerying.value = engine.isQuerying
        }
        engine.onWalletFound = { wallet ->
            _wallets.update { listOf(wallet) + it }
        }
    }

    private fun loadDefaultWordPack(app: Application) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val inputStream = app.assets.open("english_word_pack.txt")
                val reader = BufferedReader(InputStreamReader(inputStream))
                val words = mutableListOf<String>()
                var line = reader.readLine()
                while (line != null) {
                    if (line.isNotBlank()) words.add(line.trim().lowercase())
                    line = reader.readLine()
                }
                reader.close()
                _wordPack.update { words }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun addUserWords(words: List<String>) {
        // Fill empty slots in order without moving existing known words
        _userWords.update { slots ->
            val m = slots.toMutableList()
            var wi = 0
            for (i in m.indices) {
                if (m[i].isBlank() && wi < words.size) {
                    m[i] = words[wi].trim().lowercase()
                    wi++
                }
            }
            m
        }
    }

    /** Set a specific position (0..11). Empty string clears that slot. */
    fun setWordAt(index: Int, word: String) {
        if (index !in 0..11) return
        _userWords.update { slots ->
            slots.toMutableList().also { it[index] = word.trim().lowercase() }
        }
    }


    fun setWordPack(words: List<String>) {
        _wordPack.update { words }
    }

    fun updatePassphrase(pass: String) {
        _passphrase.update { pass }
    }

    fun replaceWord(index: Int, newWord: String) {
        setWordAt(index, newWord)
    }

    fun removeWord(index: Int) {
        // Clear slot only — do not shift other positions
        setWordAt(index, "")
    }

    fun clearWords() {
        _userWords.update { List(12) { "" } }
    }

    private fun startForegroundWork() {
        RecoveryForegroundService.start(getApplication())
    }

    private fun stopForegroundWork() {
        RecoveryForegroundService.stop(getApplication())
    }

    fun toggleGeneration() {
        if (_isGenerating.value) {
            engine.pauseGeneration()
            _isGenerating.update { false }
            if (!_isQuerying.value) stopForegroundWork()
        } else {
            engine.startGeneration(_userWords.value, _wordPack.value, _passphrase.value)
            _isGenerating.update { true }
            startForegroundWork()
        }
    }

    fun toggleQuery() {
        if (_isQuerying.value) {
            engine.pauseQuery()
            _isQuerying.update { false }
            if (!_isGenerating.value) stopForegroundWork()
        } else {
            engine.startBlockchainQuery(_validPhrases.value, _passphrase.value)
            _isQuerying.update { true }
            startForegroundWork()
        }
    }

    fun stopAll() {
        engine.stopAll()
        _isGenerating.update { false }
        _isQuerying.update { false }
        stopForegroundWork()
    }

    fun resetAll() {
        engine.resetAll()
        _isGenerating.update { false }
        _isQuerying.update { false }
        _totalCreated.update { 0L }
        _invalidCount.update { 0L }
        _validCount.update { 0L }
        _balanceFoundCount.update { 0L }
        _skippedCount.update { 0L }
        _queryProgress.update { "0 / 0" }
        _currentSequence.update { "" }
        _activityLogs.update { emptyList() }
        stopForegroundWork()
    }


    fun search(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = engine.searchMatch(query, _validPhrases.value)
            _searchResults.update { res }
        }
    }

    fun queryNetwork(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = engine.queryNetworkActivity(query)
            _networkActivity.update { res }
        }
    }

    fun clearNetworkResults() {
        _networkActivity.update { null }
    }

    /**
     * Export current valid phrases to a TXT file in app external files dir.
     * Returns the absolute path so UI can show it or share it.
     */
    private val _lastExportPath = MutableStateFlow<String?>(null)
    val lastExportPath: StateFlow<String?> = _lastExportPath.asStateFlow()

    /**
     * Export ALL valid phrases (from memory + Room) to a TXT file.
     * No 400-cap. Returns absolute path or null on failure.
     */
    fun exportValidPhrasesToTxt(): String? {
        // Disk IO off main thread; join with timeout so UI stays responsive
        return try {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                val ctx = getApplication<Application>()
                val dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS)
                    ?: ctx.getExternalFilesDir(null)
                    ?: ctx.filesDir
                if (!dir.exists()) dir.mkdirs()
                val file = java.io.File(dir, "frases_validas_${System.currentTimeMillis()}.txt")
                val all = linkedSetOf<String>()
                all.addAll(_validPhrases.value)
                try {
                    all.addAll(engine.loadPersistedValidPhrases())
                } catch (_: Exception) { }
                if (all.isEmpty()) {
                    _lastExportPath.value = null
                    return@runBlocking null
                }
                file.writeText(all.joinToString("\n"))
                _lastExportPath.value = file.absolutePath
                file.absolutePath
            }
        } catch (e: Exception) {
            e.printStackTrace()
            _lastExportPath.value = null
            null
        }
    }

    fun importValidPhrases(phrases: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleaned = phrases
                .map { it.trim().lowercase().replace(Regex("\\s+"), " ") }
                .filter { it.isNotBlank() && Bip39WordList.isValidMnemonic(it) }
                .distinct()

            val existing = _validPhrases.value.map { it.trim().lowercase() }.toSet()
            val newOnes = cleaned.filter { it !in existing }
            val duplicates = cleaned.filter { it in existing }

            // Add only new phrases and persist to Room
            for (p in newOnes) {
                try {
                    engine.persistValidPhrase(p)
                } catch (_: Exception) { }
                engine.onLogUpdate(
                    ActivityLogEntry(
                        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
                        "VALID",
                        "Importada desde pack",
                        p
                    )
                )
            }


            // Track duplicates for UI (shown under original, marked, deletable)
            if (duplicates.isNotEmpty()) {
                _duplicatePhrases.update { (it + duplicates).distinct() }
                engine.onLogUpdate(
                    ActivityLogEntry(
                        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
                        "DUP",
                        "Se detectaron ${duplicates.size} frases duplicadas al importar",
                        duplicates.take(5).joinToString(" | ")
                    )
                )
            }
        }
    }

    /** Remove a duplicate marker from the list (does not delete the original valid phrase). */
    fun removeDuplicatePhrase(phrase: String) {
        _duplicatePhrases.update { list -> list.filter { it != phrase } }
    }

    /** Remove a valid phrase from working list and Room. */
    fun removeValidPhrase(phrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                PhraseDatabase.getInstance(getApplication()).phraseDao().deleteValidPhrase(phrase)
            } catch (_: Exception) { }
            _validPhrases.update { list -> list.filter { it != phrase } }
            _duplicatePhrases.update { list -> list.filter { it != phrase } }
        }
    }

    fun clearDuplicates() {
        _duplicatePhrases.update { emptyList() }
    }

    /** True when BlockchainApiClient is backing off after HTTP 429 for this symbol. */
    fun isChainInBackoff(symbol: String, windowMs: Long = 15_000L): Boolean =
        BlockchainApiClient.isInBackoff(symbol, windowMs)

    fun lastChainRateLimitAt(symbol: String? = null): Long =
        BlockchainApiClient.lastRateLimitAtMs(symbol)

    /**
     * Evaluate a single phrase via WalletScannerRepository (ApiClient endpoints).
     * Useful for manual / search paths.
     */
    fun evaluatePhraseWithApiClient(phrase: String, passphrase: String = "") =
        WalletScannerRepository.evaluateCandidatePhrase(phrase, passphrase)

}



