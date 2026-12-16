package com.example.agroledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.feature.settings.ThemeViewModel
import com.example.agroledger.ui.theme.ThemeMode
import com.example.agroledger.feature.navigation.AgroLedgerApp
import com.example.agroledger.ui.theme.AgroLedgerTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val theme by viewModels<ThemeViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val preferences by theme.state.collectAsStateWithLifecycle()
            AgroLedgerTheme(preferences.confirmed ?: ThemeMode.System) {
                AgroLedgerApp(theme)
            }
        }
    }
}
