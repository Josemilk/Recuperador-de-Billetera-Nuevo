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
            text = "Secuencia de Palabras (${userWords.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (userWords.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("No hay palabras ingresadas. Ingrese palabras o cargue un archivo.")
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                userWords.forEachIndexed { index, word ->
                    val isValid = Bip39WordList.isValidWord(word)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isValid) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Badge { Text("${index + 1}") }
                                if (editIndex == index) {
                                    OutlinedTextField(
                                        value = editWordText,
                                        onValueChange = { editWordText = it },
                                        modifier = Modifier.width(140.dp),
                                        singleLine = true
                                    )
                                } else {
                                    Text(
                                        text = word,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isValid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isValid) "BIP-39 Válida" else "Inválida",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                if (editIndex == index) {
                                    IconButton(
                                        onClick = {
                                            viewModel.replaceWord(index, editWordText)
                                            editIndex = null
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = "Guardar", tint = MaterialTheme.colorScheme.primary)
                                    }
                                } else {
                                    IconButton(
                                        onClick = {
                                            editIndex = index
                                            editWordText = word
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Editar", tint = MaterialTheme.colorScheme.secondary)
                                    }
                                }
                                IconButton(
                                    onClick = { viewModel.removeWord(index) },
                                    modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
