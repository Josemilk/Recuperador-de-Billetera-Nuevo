package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MainViewModel
import java.io.BufferedReader
import java.io.InputStreamReader

@Composable
fun ScannerScreen(viewModel: MainViewModel) {

    val cps by viewModel.cps.collectAsState()
    val isGenerating by viewModel.isGenerating.collectAsState()
    val isQuerying by viewModel.isQuerying.collectAsState()
    val totalCreated by viewModel.totalCreated.collectAsState()
    val invalidCount by viewModel.invalidCount.collectAsState()
    val validCount by viewModel.validCount.collectAsState()
    val balanceFoundCount by viewModel.balanceFoundCount.collectAsState()
    val skippedCount by viewModel.skippedCount.collectAsState()
    val queryProgress by viewModel.queryProgress.collectAsState()
    val currentSequence by viewModel.currentSequence.collectAsState()
    val activityLogs by viewModel.activityLogs.collectAsState()
    val passphrase by viewModel.passphrase.collectAsState()
    val wordPack by viewModel.wordPack.collectAsState()
    val validPhrases by viewModel.validPhrases.collectAsState()
    val duplicatePhrases by viewModel.duplicatePhrases.collectAsState()

    val scrollState = rememberScrollState()
    var showValidPhrasesDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val lines = mutableListOf<String>()
                context.contentResolver.openInputStream(uri)?.use { stream ->

                    BufferedReader(InputStreamReader(stream)).use { reader ->
                        reader.lineSequence().forEach { line ->
                            val t = line.trim()
                            if (t.isNotBlank()) lines.add(t)
                        }
                    }
                }
                if (lines.isNotEmpty()) {
                    viewModel.importValidPhrases(lines)
                }
            } catch (_: Exception) { }
        }
    }

    val statusButtonText = when {
        isGenerating -> "Activo"


        isQuerying -> "Consultando"
        else -> "Pausa"
    }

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
                text = "Scanner & Monitor",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            IconButton(
                onClick = { viewModel.resetAll() },
                modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refrescar desde el principio",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        // Monitor compacto con datos reales
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFA7FFEB))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Monitor",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF003D33)
                    )
                    Surface(shape = RoundedCornerShape(10.dp), color = Color.White) {
                        Text(
                            text = statusButtonText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00695C),
                            fontSize = 12.sp
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "$cps comb/s",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF004D40)
                    )
                    Text(
                        text = "Omitidas: $skippedCount",
                        fontSize = 12.sp,
                        color = Color(0xFF004D40),
                        maxLines = 1
                    )
                    Text(
                        text = queryProgress,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF004D40),
                        maxLines = 1
                    )
                }
                LinearProgressIndicator(
                    progress = {
                        // Real: fraction of valid phrases queried, else pulse on generation activity
                        when {
                            isQuerying && queryProgress.contains("/") -> {
                                val parts = queryProgress.split("/")
                                val a = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0f
                                val b = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: 1f
                                if (b > 0f) (a / b).coerceIn(0f, 1f) else 0f
                            }
                            isGenerating -> ((totalCreated % 1000L) / 1000f)
                            else -> 0f
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = Color(0xFF00796B),
                    trackColor = Color(0xFF80CBC4)
                )
            }
        }

        // 4 Expanding Counter Boxes
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CounterBox(title = "Creadas", count = totalCreated.toString(), modifier = Modifier.weight(1f))
            CounterBox(title = "Inválidas", count = invalidCount.toString(), modifier = Modifier.weight(1f))
            CounterBox(
                title = "Válidas",
                count = validCount.toString(),
                modifier = Modifier.weight(1f),
                onClick = { showValidPhrasesDialog = true }
            )
            CounterBox(title = "Con Saldo", count = balanceFoundCount.toString(), modifier = Modifier.weight(1f), isHighlight = true)
        }

        if (showValidPhrasesDialog) {
            val dupSet = duplicatePhrases.toSet()
            AlertDialog(
                onDismissRequest = { showValidPhrasesDialog = false },
                title = {
                    Text(
                        "Frases válidas (${validPhrases.size})" +
                            if (duplicatePhrases.isNotEmpty()) " · ${duplicatePhrases.size} repetidas" else ""
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (validPhrases.isEmpty() && duplicatePhrases.isEmpty()) {
                            Text("Aún no hay frases válidas generadas.")
                        } else {
                            val display = validPhrases
                            display.forEachIndexed { i, phrase ->
                                val globalIndex = validPhrases.size - display.size + i + 1
                                // Original phrase
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$globalIndex. $phrase",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                // If this phrase was also in the imported pack as duplicate, show under it
                                if (phrase.lowercase() in dupSet.map { it.lowercase() }.toSet()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, top = 0.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "↳ REPETIDA: $phrase",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.removeDuplicatePhrase(phrase) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Eliminar repetida",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            // Duplicates that might not be in the last 400 display window
                            val shown = display.map { it.lowercase() }.toSet()
                            duplicatePhrases
                                .filter { it.lowercase() !in shown }
                                .forEach { phrase ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp, horizontal = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "↳ REPETIDA: $phrase",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.removeDuplicatePhrase(phrase) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Eliminar repetida",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            if (false && validPhrases.size > 400) {
                                Text(
                                    "… mostrando las últimas 400 de ${validPhrases.size}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                },

                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            importLauncher.launch("text/*")
                        }) {
                            Icon(Icons.Default.UploadFile, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Subir pack")
                        }
                        TextButton(onClick = {
                            val path = viewModel.exportValidPhrasesToTxt()
                            if (path != null) {
                                android.widget.Toast.makeText(
                                    context,
                                    "Guardado: $path",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    "No hay frases válidas para exportar",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Descargar TXT")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showValidPhrasesDialog = false }) {
                        Text("Cerrar")
                    }
                }

            )
        }


        OutlinedTextField(
            value = passphrase,
            onValueChange = { viewModel.updatePassphrase(it) },
            label = { Text("Passphrase (Opcional)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Text("Secuencia Actual en Vivo:", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (currentSequence.isEmpty()) "Esperando inicio..." else currentSequence,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { viewModel.toggleGeneration() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isGenerating) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(
                    imageVector = if (isGenerating) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isGenerating) "Pausar Gen" else "Play Gen", style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = { viewModel.stopAll() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(Icons.Default.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Stop", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = { viewModel.toggleQuery() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isQuerying) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                ),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(
                    imageVector = if (isQuerying) Icons.Default.Pause else Icons.Default.CloudSync,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isQuerying) "Pausar Query" else "Play Query", style = MaterialTheme.typography.bodySmall)
            }
        }

        Divider()

        Text(
            text = "Registro de la Actividad en Vivo",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "Se actualiza en tiempo real (generación y consultas). Desliza dentro del recuadro.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            )
        ) {
            if (activityLogs.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (isGenerating || isQuerying)
                            "Trabajando… esperando primer evento del motor"
                        else
                            "Sin actividad. Pulsa Generar o Play Query.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(
                        items = activityLogs.take(150),
                        key = { it.timestamp + it.type + it.message.take(24) + it.details.take(16) }
                    ) { log ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = when (log.type) {
                                    "BALANCE" -> MaterialTheme.colorScheme.primaryContainer
                                    "VALID" -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                                    "GEN" -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                                    "ERROR" -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                    else -> MaterialTheme.colorScheme.surface
                                }
                            )
                        ) {
                            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(log.timestamp, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Text(log.type, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(log.message, style = MaterialTheme.typography.bodyMedium)
                                if (log.details.isNotEmpty()) {
                                    Text(
                                        log.details,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
