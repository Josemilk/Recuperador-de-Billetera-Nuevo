package com.example

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ActivityLogEntry
import com.example.data.Bip39WordList
import com.example.data.CryptoRecoveryEngine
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

    // UI States
    private val _userWords = MutableStateFlow<List<String>>(emptyList())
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
            _cps.update { engine.combinationsPerSecond }
            _totalCreated.update { engine.totalCombinationsCreated }
            _invalidCount.update { engine.invalidCount }
            _validCount.update { engine.validCount }
            _balanceFoundCount.update { engine.balanceFoundCount }
            _skippedCount.update { engine.skippedCount }
            _queryProgress.update { engine.queryProgressText }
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
        _userWords.update { it + words }
    }

    fun setWordPack(words: List<String>) {
        _wordPack.update { words }
    }

    fun updatePassphrase(pass: String) {
        _passphrase.update { pass }
    }

    fun replaceWord(index: Int, newWord: String) {
        _userWords.update { list ->
            list.toMutableList().apply {
                if (index in indices) set(index, newWord)
            }
        }
    }

    fun removeWord(index: Int) {
        _userWords.update { list ->
            list.toMutableList().apply {
                if (index in indices) removeAt(index)
            }
        }
    }

    fun clearWords() {
        _userWords.update { emptyList() }
    }

    private fun startForegroundWork() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, RecoveryForegroundService::class.java).apply {
            action = RecoveryForegroundService.ACTION_START
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            ctx.startForegroundService(intent)
        } else {
            ctx.startService(intent)
        }
    }

    private fun stopForegroundWork() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, RecoveryForegroundService::class.java).apply {
            action = RecoveryForegroundService.ACTION_STOP
        }
        ctx.startService(intent)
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
    fun exportValidPhrasesToTxt(): String? {
        return try {
            val ctx = getApplication<Application>()
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val file = java.io.File(dir, "frases_validas_${System.currentTimeMillis()}.txt")
            file.writeText(_validPhrases.value.joinToString("\n"))
            file.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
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
}



