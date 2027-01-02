package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.MainViewModel

/**
 * Red screen: multi-chain balance / activity search.
 * "Consultar" runs queryNetworkActivityAll across supported chains.
 * Positive balances are listed first.
 */
@Composable
fun NetworkScreen(viewModel: MainViewModel) {
    var queryText by remember { mutableStateOf("") }
    val networkActivityList by viewModel.networkActivityList.collectAsState()
    val searching by viewModel.networkSearching.collectAsState()

    val positive = remember(networkActivityList) {
        networkActivityList.filter { it.queryStatus == "SUCCESS" }
    }
    val others = remember(networkActivityList) {
        networkActivityList.filter { it.queryStatus != "SUCCESS" }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Búsqueda en blockchain",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Introduce una frase BIP-39 o una dirección. Al tocar Consultar se derivan/validan direcciones en las cadenas soportadas (BTC, LTC, DOGE, BCH, ETH, USDT, TRX, SOL, ETC, Arbitrum) y se consulta el saldo. Los resultados con saldo positivo aparecen primero.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            OutlinedTextField(
                value = queryText,
                onValueChange = { queryText = it },
                label = { Text("Frase BIP-39 o dirección") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 1,
                maxLines = 4
            )
        }
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = { viewModel.queryNetwork(queryText) },
                    enabled = !searching && queryText.isNotBlank(),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (searching) "Buscando…" else "Consultar")
                }
                OutlinedButton(
                    onClick = {
                        viewModel.clearNetworkResults()
                        queryText = ""
                    },
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Vaciar")
                    Spacer(Modifier.width(4.dp))
                    Text("Vaciar")
                }
            }
        }
        if (searching) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }
        item {
            Text(
                "Con saldo positivo (${positive.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (positive.isEmpty() && !searching) {
            item {
                Text(
                    "Ninguna dirección con saldo confirmado en esta consulta.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        items(positive, key = { it.network + it.address + "pos" }) { item ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.network, fontWeight = FontWeight.Bold)
                    Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text("Saldo: ${item.balance.ifBlank { "—" }}", fontWeight = FontWeight.SemiBold)
                    Text("Estado: ${item.status}")
                    Text("Consulta: ${item.queryStatus}")
                }
            }
        }
        item {
            Divider()
            Text(
                "Otras respuestas (${others.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        items(others, key = { it.network + it.address + "oth" }) { item ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when (item.queryStatus) {
                        "ZERO_BALANCE" -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    }
                )
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.network, fontWeight = FontWeight.Bold)
                    Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    if (item.balance.isNotBlank()) Text("Saldo: ${item.balance}")
                    Text("Estado: ${item.status}")
                    Text("Consulta: ${item.queryStatus}")
                    Text("Tx: ${item.txCount?.toString() ?: "desconocido"}")
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
