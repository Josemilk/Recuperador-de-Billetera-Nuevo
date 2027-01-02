package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.MainViewModel

@Composable
fun SearchScreen(viewModel: MainViewModel) {
    var searchQuery by remember { mutableStateOf("") }
    val searchResults by viewModel.searchResults.collectAsState()
    val catalog by viewModel.phraseAddressCatalog.collectAsState()
    val catalogLoading by viewModel.catalogLoading.collectAsState()
    val catalogBalances by viewModel.catalogBalances.collectAsState()
    val catalogPositiveKeys by viewModel.catalogPositiveKeys.collectAsState()
    val catalogScanRunning by viewModel.catalogScanRunning.collectAsState()
    val highlightPhrase by viewModel.searchHighlightPhrase.collectAsState()
    val highlightAddress by viewModel.searchHighlightAddress.collectAsState()
    val context = LocalContext.current

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val lines = text.lines()
            viewModel.importValidPhrases(lines)
            viewModel.refreshPhraseAddressCatalog()
            android.widget.Toast.makeText(context, "Pack importado (${lines.size} líneas)", android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(context, "Error al leer: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(Unit) {
        if (catalog.isEmpty()) viewModel.refreshPhraseAddressCatalog()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Ecosistema de Búsqueda",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Dirección o frase") },
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = { viewModel.search(searchQuery) }) {
                        Icon(Icons.Default.Search, contentDescription = "Buscar")
                    }
                },
                singleLine = true
            )
        }
        item {
            Button(
                onClick = { viewModel.search(searchQuery) },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Icon(Icons.Default.Search, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Buscar Coincidencias")
            }
        }
        item {
            Text(
                "Frases válidas y direcciones (${catalog.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Sin tope de cantidad. Carga por lotes para no bloquear. Usa Vaciar para limpiar la tarjeta.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.refreshPhraseAddressCatalog() },
                    enabled = !catalogLoading,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (catalogLoading) "…" else "Actualizar")
                }
                OutlinedButton(
                    onClick = { importLauncher.launch("text/*") },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.UploadFile, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Subir pack")
                }
                OutlinedButton(
                    onClick = {
                        val path = viewModel.exportPhraseAddressCatalogToTxt()
                        android.widget.Toast.makeText(
                            context,
                            if (path != null) "Guardado: $path" else "Sin datos",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("TXT")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.clearPhraseAddressCatalog() },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Vaciar")
                }
                Button(
                    onClick = { viewModel.startOrResumeCatalogBalanceScan() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (catalogScanRunning)
                            MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.tertiary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (catalogScanRunning) "Stop saldos" else "Consultar saldos")
                }
            }
            if (catalogScanRunning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "Consultando saldos del catálogo… (Stop guarda posición)",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
        if (catalogLoading) {
            item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        items(catalog, key = { it.phrase }) { entry ->
            val phraseHighlighted = highlightPhrase != null && entry.phrase == highlightPhrase
            val hasPositive = entry.phrase in catalogPositiveKeys
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when {
                        hasPositive -> Color(0xFFFFCDD2) // light red
                        phraseHighlighted -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        entry.phrase,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (phraseHighlighted || hasPositive) FontWeight.Bold else FontWeight.Normal,
                        color = if (hasPositive) Color(0xFFB71C1C) else Color.Unspecified
                    )
                    if (hasPositive) {
                        Text("Saldo positivo detectado", color = Color(0xFFB71C1C), fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelMedium)
                    }
                    entry.addresses.forEach { (net, addr) ->
                        val key = "${entry.phrase}|$net|$addr"
                        val bal = catalogBalances[key]
                        val addrHit = highlightAddress != null &&
                            addr.equals(highlightAddress, ignoreCase = true)
                        val positiveLine = bal != null && bal.startsWith("✓")
                        Text(
                            "  $net: $addr" + (if (bal != null) " · $bal" else ""),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                positiveLine -> Color(0xFFB71C1C)
                                addrHit -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = if (addrHit || positiveLine)
                                Modifier.background(
                                    if (positiveLine) Color(0xFFFFCDD2)
                                    else MaterialTheme.colorScheme.errorContainer
                                )
                            else Modifier
                        )
                    }
                }
            }
        }
        item {
            Divider()
            Text(
                "Resultados (${searchResults.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (searchResults.isEmpty()) {
            item {
                Text("Sin coincidencias todavía.", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            items(searchResults, key = { it.id }) { item ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (item.queryStatus == "SUCCESS")
                            MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${item.queryStatus} · ${item.network}", fontWeight = FontWeight.Bold)
                        Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text(item.phrase, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Saldo/nota: ${item.balance}")
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
