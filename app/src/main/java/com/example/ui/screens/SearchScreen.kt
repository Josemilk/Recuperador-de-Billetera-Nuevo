package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
    val highlightPhrase by viewModel.searchHighlightPhrase.collectAsState()
    val highlightAddress by viewModel.searchHighlightAddress.collectAsState()
    val scrollState = rememberScrollState()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        if (catalog.isEmpty()) {
            viewModel.refreshPhraseAddressCatalog()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Ecosistema de Búsqueda",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Dirección o frase para buscar coincidencia") },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                IconButton(
                    onClick = { viewModel.search(searchQuery) },
                    modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Buscar")
                }
            },
            singleLine = true
        )

        Button(
            onClick = { viewModel.search(searchQuery) },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Icon(Icons.Default.Search, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Buscar Coincidencias")
        }

        Divider()

        // --- Catalog card: phrases + addresses ---
        Text(
            text = "Frases válidas y direcciones asociadas",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "El buscador también consulta esta tarjeta. Una dirección coincidente se resalta.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.refreshPhraseAddressCatalog() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Actualizar")
            }
            OutlinedButton(
                onClick = {
                    val path = viewModel.exportPhraseAddressCatalogToTxt()
                    android.widget.Toast.makeText(
                        context,
                        if (path != null) "Guardado: $path" else "Sin datos para exportar",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Descargar TXT")
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (catalog.isEmpty()) {
                    Text(
                        "No hay frases en el catálogo. Genera o importa válidas y pulsa Actualizar.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    Text(
                        "${catalog.size} frase(s) en catálogo",
                        style = MaterialTheme.typography.labelMedium
                    )
                    catalog.forEach { entry ->
                        val phraseHighlighted =
                            highlightPhrase != null && entry.phrase == highlightPhrase
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (phraseHighlighted)
                                        Modifier.background(
                                            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f)
                                        )
                                    else Modifier
                                )
                                .padding(8.dp)
                        ) {
                            Text(
                                text = entry.phrase,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (phraseHighlighted) FontWeight.Bold else FontWeight.Normal,
                                color = if (phraseHighlighted) MaterialTheme.colorScheme.tertiary else Color.Unspecified
                            )
                            entry.addresses.forEach { (net, addr) ->
                                val addrHit =
                                    highlightAddress != null && addr.equals(highlightAddress, ignoreCase = true)
                                Text(
                                    text = "  $net: $addr",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (addrHit) FontWeight.Bold else FontWeight.Normal,
                                    color = if (addrHit) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = if (addrHit)
                                        Modifier
                                            .background(MaterialTheme.colorScheme.errorContainer)
                                            .padding(horizontal = 4.dp)
                                    else Modifier
                                )
                            }
                        }
                        Divider()
                    }
                }
            }
        }

        Divider()

        Text(
            text = "Resultados de la Búsqueda (${searchResults.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (searchResults.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Sin coincidencias. Introduce una frase o dirección del catálogo o de la red.")
                }
            }
        } else {
            searchResults.forEach { item ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (item.queryStatus == "SUCCESS")
                            MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Estado: ${item.queryStatus}", fontWeight = FontWeight.Bold)
                        Text("Red: ${item.network}")
                        Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Frase:", style = MaterialTheme.typography.labelMedium)
                        Text(item.phrase, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Saldo / nota: ${item.balance}")
                    }
                }
            }
        }
    }
}
