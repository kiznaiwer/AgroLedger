package com.example.agroledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.feature.season.SeasonScreen
import com.example.agroledger.feature.season.SeasonViewModel
import com.example.agroledger.ui.theme.AgroLedgerTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val seasonViewModel by viewModels<SeasonViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AgroLedgerTheme {
                val state by seasonViewModel.uiState.collectAsStateWithLifecycle()
                SeasonScreen(state = state, onAction = seasonViewModel::onAction)
            }
        }
    }
}
