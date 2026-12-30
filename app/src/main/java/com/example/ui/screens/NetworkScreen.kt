package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.MainViewModel

@Composable
fun NetworkScreen(viewModel: MainViewModel) {
    var queryText by remember { mutableStateOf("") }
    val networkActivityList by viewModel.networkActivityList.collectAsState()
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Historial de red",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Consulta una dirección o una frase BIP-39. Se revisan todas las cadenas soportadas.",
            style = MaterialTheme.typography.bodySmall
        )

        OutlinedTextField(
            value = queryText,
            onValueChange = { queryText = it },
            label = { Text("Dirección o frase") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            minLines = 1,
            maxLines = 4
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { viewModel.queryNetwork(queryText) },
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(Icons.Default.NetworkCheck, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Consultar")
            }
            OutlinedButton(
                onClick = {
                    viewModel.clearNetworkResults()
                    queryText = ""
                },
                modifier = Modifier.height(48.dp)
            ) {
                Icon(Icons.Default.Clear, contentDescription = null)
            }
        }

        Divider()

        Text(
            text = "Resultados por red (${networkActivityList.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (networkActivityList.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Sin datos. Consulta una dirección o frase.")
                }
            }
        } else {
            networkActivityList.forEach { item ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = when (item.queryStatus) {
                            "SUCCESS" -> MaterialTheme.colorScheme.primaryContainer
                            "ZERO_BALANCE" -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(item.network, fontWeight = FontWeight.Bold)
                        Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Estado: ${item.status}")
                        Text("Consulta: ${item.queryStatus}")
                        if (item.balance.isNotBlank()) Text("Saldo: ${item.balance}")
                        Text("Tx: ${item.txCount?.toString() ?: "desconocido"}")
                        Text("Recibido: ${item.totalReceived}")
                        Text("Creación: ${item.createdAt}")
                        Text("Inactividad: ${item.inactivityDuration}")
                    }
                }
            }
        }
    }
}
