package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.chesslab.data.IntentPgnExtractor
import com.example.chesslab.ui.screens.ChessLabScreen
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.ui.theme.ChessLabTheme

class MainActivity : ComponentActivity() {

    private val viewModel: ChessLabViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            dispatchIncomingIntent(intent)
        }
        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val darkTheme = state.settings.darkTheme

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    }
                )
            }

            ChessLabTheme(
                darkTheme = darkTheme,
                boardPalette = state.settings.boardPalette
            ) {
                ChessLabScreen(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingIntent(intent)
    }

    private fun dispatchIncomingIntent(incoming: Intent?) {
        if (!IntentPgnExtractor.isShareOrViewIntent(incoming)) return
        viewModel.handleIncomingPgnIntent(incoming)
    }
}
