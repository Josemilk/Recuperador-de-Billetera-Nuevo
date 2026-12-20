package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.example.ui.screens.*
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                var selectedTab by remember { mutableStateOf(0) }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.List, contentDescription = "Palabras") },
                                label = { Text("Palabras") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Radar, contentDescription = "Scanner") },
                                label = { Text("Scanner") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = { Icon(Icons.Default.AccountBalanceWallet, contentDescription = "Billetera") },
                                label = { Text("Billetera") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 3,
                                onClick = { selectedTab = 3 },
                                icon = { Icon(Icons.Default.Search, contentDescription = "Buscador") },
                                label = { Text("Buscador") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 4,
                                onClick = { selectedTab = 4 },
                                icon = { Icon(Icons.Default.NetworkCheck, contentDescription = "Red") },
                                label = { Text("Red") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                ) { innerPadding ->
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (selectedTab) {
                            0 -> WordsScreen(viewModel) { selectedTab = 1 }
                            1 -> ScannerScreen(viewModel)
                            2 -> WalletScreen(viewModel)
                            3 -> SearchScreen(viewModel)
                            4 -> NetworkScreen(viewModel)
                        }
                    }
                }
            }
        }
    }
}
