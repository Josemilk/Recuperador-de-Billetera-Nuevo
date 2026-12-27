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
    val networkActivity by viewModel.networkActivity.collectAsState()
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
                text = "Ecosistema de Red",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            IconButton(
                onClick = { viewModel.clearNetworkResults() },
                modifier = Modifier.minimumInteractiveComponentSize().size(48.dp)
            ) {
                Icon(Icons.Default.Clear, contentDescription = "Vaciar resultados", tint = MaterialTheme.colorScheme.error)
            }
        }

        OutlinedTextField(
            value = queryText,
            onValueChange = { queryText = it },
            label = { Text("Ingrese dirección o frase para consultar historial") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Button(
            onClick = { viewModel.queryNetwork(queryText) },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Icon(Icons.Default.NetworkCheck, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Consultar Actividad en Blockchain")
        }

        Divider()

        Text(
            text = "Historial de Actividad",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (networkActivity == null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Ingrese una dirección o frase para consultar su historial de red.")
                }
            }
        } else {
            val item = networkActivity!!
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Dirección:", style = MaterialTheme.typography.labelMedium)
                    Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)

                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Estado: ${item.status}", fontWeight = FontWeight.Bold)
                    Text("Fecha de Creación: ${item.createdAt}")
                    Text("Inactividad: ${item.inactivityDuration}")
                    Text("Total de Transacciones: ${item.txCount?.toString() ?: "desconocido"}")
                    Text("Total Recibido: ${item.totalReceived}")
                }
            }
        }
    }
}
