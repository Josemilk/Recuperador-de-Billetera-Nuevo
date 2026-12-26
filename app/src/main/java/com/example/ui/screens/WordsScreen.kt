package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.MainViewModel
import com.example.data.Bip39WordList
import java.io.BufferedReader
import java.io.InputStreamReader

@Composable
fun WordsScreen(viewModel: MainViewModel, onNavigateToScanner: () -> Unit) {
    val context = LocalContext.current
    val userWords by viewModel.userWords.collectAsState()
    val passphrase by viewModel.passphrase.collectAsState()
    var inputWordText by remember { mutableStateOf("") }
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var editWordText by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                val inputStream = context.contentResolver.openInputStream(it)
                val reader = BufferedReader(InputStreamReader(inputStream))
                val words = mutableListOf<String>()
                var line: String? = reader.readLine()
                while (line != null) {
                    line.split("\\s+".toRegex()).forEach { w ->
                        if (w.isNotBlank()) words.add(w.trim().lowercase())
                    }
                    line = reader.readLine()
                }
                reader.close()
                viewModel.setWordPack(words)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Palabras y Semillas",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(
                    onClick = { filePickerLauncher.launch(arrayOf("text/plain", "*/*")) },
                    modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AttachFile,
                        contentDescription = "Subir pack de palabras",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = { viewModel.clearWords() },
                    modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = "Vaciar palabras",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        OutlinedTextField(
            value = inputWordText,
            onValueChange = { inputWordText = it },
            label = { Text("Ingrese palabras o frase semilla (separadas por espacio)") },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                IconButton(
                    onClick = {
                        if (inputWordText.isNotBlank()) {
                            val newWords = inputWordText.split("\\s+".toRegex()).filter { it.isNotBlank() }
                            viewModel.addUserWords(newWords)
                            inputWordText = ""
                        }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Añadir")
                }
            }
        )

        OutlinedTextField(
            value = passphrase,
            onValueChange = { viewModel.updatePassphrase(it) },
            label = { Text("Passphrase (Opcional)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = {
                    if (inputWordText.isNotBlank()) {
                        val newWords = inputWordText.split("\\s+".toRegex()).filter { it.isNotBlank() }
                        viewModel.addUserWords(newWords)
                        inputWordText = ""
                    }
                },
                modifier = Modifier.weight(1f).height(50.dp)
            ) {
                Icon(Icons.Default.AddCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Añadir Palabras")
            }

            Button(
                onClick = onNavigateToScanner,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                modifier = Modifier.weight(1f).height(50.dp)
            ) {
                Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Ir al Scanner")
            }
        }

        Divider()

        Text(
            text = "Cómo recuperar tu frase",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "Introduce solo las palabras que recuerdas en su posición exacta (1–12). " +
                "Deja vacías las que no recuerdas. La app no mueve ni cambia las conocidas; " +
                "solo rellena las desconocidas y valida cada frase completa con BIP-39 (checksum).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val knownCount = userWords.count { it.isNotBlank() }
        Text(
            text = "Posiciones fijas (12) · conocidas: $knownCount · desconocidas: ${12 - knownCount}",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            userWords.forEachIndexed { index, word ->
                val isKnown = word.isNotBlank()
                val isValid = !isKnown || Bip39WordList.isValidWord(word)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            !isKnown -> MaterialTheme.colorScheme.surfaceVariant
                            isValid -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${index + 1}.",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(28.dp)
                        )
                        if (editIndex == index) {
                            OutlinedTextField(
                                value = editWordText,
                                onValueChange = { editWordText = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text("Palabra posición ${index + 1}") }
                            )
                            IconButton(onClick = {
                                viewModel.replaceWord(index, editWordText)
                                editIndex = null
                            }) {
                                Icon(Icons.Default.Check, contentDescription = "Guardar")
                            }
                        } else {
                            Text(
                                text = if (isKnown) word else "(desconocida)",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                color = if (isKnown) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = when {
                                    !isKnown -> "—"
                                    isValid -> "OK"
                                    else -> "NO BIP39"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    !isKnown -> MaterialTheme.colorScheme.onSurfaceVariant
                                    isValid -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                            IconButton(onClick = {
                                editIndex = index
                                editWordText = word
                            }) {
                                Icon(Icons.Default.Edit, contentDescription = "Editar posición")
                            }
                            IconButton(onClick = { viewModel.removeWord(index) }) {
                                Icon(Icons.Default.Clear, contentDescription = "Vaciar posición")
                            }
                        }
                    }
                }
            }
        }
    }
}
