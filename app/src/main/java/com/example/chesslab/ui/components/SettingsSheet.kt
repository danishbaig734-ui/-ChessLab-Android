package com.example.chesslab.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.cache.AnalysisCacheStats
import com.example.chesslab.chess.analysis.cache.MainlineAnalysisState
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishState
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.data.BoardPaletteId
import com.example.chesslab.data.UserSettings
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import com.example.ui.theme.boardColorsFor
import kotlin.math.roundToInt

private val PRESET_ANALYSIS_DEPTHS = listOf(8, 12, 14, 18, 20)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    settings: UserSettings,
    hasExplorationBranch: Boolean = false,
    hasImportedGame: Boolean = false,
    onToggleDarkTheme: () -> Unit,
    onSelectPalette: (BoardPaletteId) -> Unit,
    onToggleCoordinates: () -> Unit,
    onToggleLegalMoves: () -> Unit,
    onToggleGameInfo: () -> Unit = {},
    onToggleEvaluationBar: () -> Unit = {},
    onToggleBestMoveArrows: () -> Unit = {},
    onToggleReducedMotion: () -> Unit,
    onSelectPerspective: (UserPerspective) -> Unit,
    onToggleSoundMaster: () -> Unit,
    onToggleSoundMove: () -> Unit,
    onToggleSoundCapture: () -> Unit,
    onToggleSoundCheckMate: () -> Unit,
    onToggleSoundGameEnd: () -> Unit,
    onToggleSoundNavigation: () -> Unit,
    onSoundVolumeChange: (Float) -> Unit,
    onPreviewSound: (SoundEvent) -> Unit,
    onCopyPgn: () -> Unit = {},
    onExportOriginal: () -> Unit = {},
    onExportVariation: () -> Unit = {},
    onResetBoard: () -> Unit = {},
    onClearGame: () -> Unit = {},
    stockfishState: StockfishState = StockfishState.Idle,
    stockfishConfig: StockfishEngineConfig = StockfishEngineConfig(),
    stockfishDeviceAbi: String? = null,
    stockfishAutoAnalyze: Boolean = false,
    onPrepareStockfish: () -> Unit = {},
    onToggleStockfishAutoAnalyze: () -> Unit = {},
    onStockfishSkillChange: (Int) -> Unit = {},
    onStockfishDepthChange: (Int) -> Unit = {},
    onStockfishMoveTimeChange: (Long?) -> Unit = {},
    onAnalyzeCurrentMove: () -> Unit = {},
    hasGameMoves: Boolean = false,
    isAnalyzingGame: Boolean = false,
    analysisProgress: Pair<Int, Int>? = null,
    mainlineAnalysisState: MainlineAnalysisState = MainlineAnalysisState.Idle,
    analysisCacheStats: AnalysisCacheStats = AnalysisCacheStats(),
    whiteAccuracy: Double? = null,
    blackAccuracy: Double? = null,
    onAnalyzeGame: () -> Unit = {},
    onStopGameAnalysis: () -> Unit = {},
    onClearAnalysisCache: () -> Unit = {},
    onEditUsername: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extras = LocalChessLabExtras.current
    var showClearCacheConfirm by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.label_settings_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_close_button")
                ) {
                    Text(stringResource(R.string.action_close))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // --- Player Username (Chess.com / Lichess exact) ---
            Surface(
                onClick = onEditUsername,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, extras.hairlineBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_username_row")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.label_player_username),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Colors cached games & auto-flips board for Black",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = settings.playerUsername.ifBlank { "Not set" },
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (settings.playerUsername.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // --- Analysis cache ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Analysis cache",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = AnalysisCache.formatStatsSummary(analysisCacheStats),
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("analysis_cache_stats")
                    )
                }
                OutlinedButton(
                    onClick = { showClearCacheConfirm = true },
                    enabled = !analysisCacheStats.isEmpty,
                    modifier = Modifier.testTag("clear_analysis_cache_button")
                ) {
                    Text(
                        text = "Clear analysis cache",
                        color = if (!analysisCacheStats.isEmpty) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // --- Analysis depth presets (default 12) ---
            Text(
                text = "Depth",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val activeDepth = stockfishConfig.clampedDepth
                PRESET_ANALYSIS_DEPTHS.forEach { preset ->
                    val selected = activeDepth == preset
                    val label = if (preset == 20) "20 (max)" else preset.toString()
                    Surface(
                        onClick = { onStockfishDepthChange(preset) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else extras.hairlineBorder
                        ),
                        modifier = Modifier
                            .widthIn(min = 52.dp)
                            .heightIn(min = 48.dp)
                            .testTag("stockfish_depth_option_$preset")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = label,
                                fontFamily = JetBrainsMono,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = extras.hairlineBorder)
            Spacer(modifier = Modifier.height(12.dp))

            // --- Sound Settings ---
            SectionHeader("Sounds & Feedback")
            Spacer(modifier = Modifier.height(4.dp))

            ToggleRow(
                label = "Master sound",
                checked = settings.soundMasterEnabled,
                onToggle = onToggleSoundMaster,
                tag = "toggle_sound_master"
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Volume",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.soundVolume,
                    onValueChange = onSoundVolumeChange,
                    enabled = settings.soundMasterEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sound_volume_slider")
                )
                Text(
                    text = "${(settings.soundVolume * 100).roundToInt()}%",
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            ToggleRow(
                label = "Move sounds",
                checked = settings.soundMoveEnabled,
                enabled = settings.soundMasterEnabled,
                onToggle = onToggleSoundMove,
                tag = "toggle_sound_move"
            )
            ToggleRow(
                label = "Capture sounds",
                checked = settings.soundCaptureEnabled,
                enabled = settings.soundMasterEnabled,
                onToggle = onToggleSoundCapture,
                tag = "toggle_sound_capture"
            )
            ToggleRow(
                label = "Check & checkmate sounds",
                checked = settings.soundCheckMateEnabled,
                enabled = settings.soundMasterEnabled,
                onToggle = onToggleSoundCheckMate,
                tag = "toggle_sound_check_mate"
            )
            ToggleRow(
                label = "Game-end sounds",
                checked = settings.soundGameEndEnabled,
                enabled = settings.soundMasterEnabled,
                onToggle = onToggleSoundGameEnd,
                tag = "toggle_sound_game_end"
            )
            ToggleRow(
                label = "PGN navigation sounds",
                checked = settings.soundNavigationEnabled,
                enabled = settings.soundMasterEnabled,
                onToggle = onToggleSoundNavigation,
                tag = "toggle_sound_navigation"
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Preview sound",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                onClick = { onPreviewSound(SoundEvent.BRILLIANT) },
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, extras.hairlineBorder),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("preview_sound_brilliant")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = SoundEvent.BRILLIANT.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = extras.hairlineBorder)
            Spacer(modifier = Modifier.height(12.dp))

            // --- Appearance ---
            SectionHeader(stringResource(R.string.label_appearance))
            Spacer(modifier = Modifier.height(6.dp))

            ToggleRow(
                label = stringResource(R.string.label_dark_mode),
                checked = settings.darkTheme,
                onToggle = onToggleDarkTheme,
                tag = "toggle_dark_mode"
            )
            ToggleRow(
                label = "Reduced motion",
                checked = settings.reducedMotion,
                onToggle = onToggleReducedMotion,
                tag = "toggle_reduced_motion"
            )

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "End-game perspective",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                UserPerspective.entries.forEach { p ->
                    val selected = settings.userPerspective == p
                    Surface(
                        onClick = { onSelectPerspective(p) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else extras.hairlineBorder
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("perspective_${p.name.lowercase()}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = p.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(vertical = 10.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.label_board_theme),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BoardPaletteId.entries.forEach { palette ->
                    val colors = boardColorsFor(palette)
                    val selected = settings.boardPalette == palette
                    Surface(
                        onClick = { onSelectPalette(palette) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else extras.hairlineBorder
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("palette_${palette.name.lowercase()}")
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(5.dp))
                            ) {
                                val h = size.width / 2f
                                drawRect(colors.lightSquare, Offset(0f, 0f), Size(h, h))
                                drawRect(colors.darkSquare, Offset(h, 0f), Size(h, h))
                                drawRect(colors.darkSquare, Offset(0f, h), Size(h, h))
                                drawRect(colors.lightSquare, Offset(h, h), Size(h, h))
                            }
                            Text(
                                text = palette.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = extras.hairlineBorder)
            Spacer(modifier = Modifier.height(12.dp))

            SectionHeader(stringResource(R.string.label_board_options))
            Spacer(modifier = Modifier.height(4.dp))

            ToggleRow(
                label = stringResource(R.string.label_show_coordinates),
                checked = settings.showCoordinates,
                onToggle = onToggleCoordinates,
                tag = "toggle_coordinates"
            )
            ToggleRow(
                label = stringResource(R.string.label_show_legal_moves),
                checked = settings.showLegalMoves,
                onToggle = onToggleLegalMoves,
                tag = "toggle_legal_moves"
            )
            ToggleRow(
                label = stringResource(R.string.label_show_evaluation_bar),
                checked = settings.showEvaluationBar,
                onToggle = onToggleEvaluationBar,
                tag = "toggle_evaluation_bar"
            )
            ToggleRow(
                label = stringResource(R.string.label_show_best_move_arrows),
                checked = settings.showBestMoveArrows,
                onToggle = onToggleBestMoveArrows,
                tag = "toggle_best_move_arrows"
            )

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Version 1.1 · Offline analysis board",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            modifier = Modifier.testTag("clear_cache_confirm_dialog"),
            title = { Text("Clear analysis cache?") },
            text = {
                Text(
                    "This removes all ${analysisCacheStats.positionCount} cached position evaluations and ${analysisCacheStats.classificationCount} move classifications from disk."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheConfirm = false
                        onClearAnalysisCache()
                    },
                    modifier = Modifier.testTag("confirm_clear_cache_button")
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onToggle: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(vertical = 3.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = { onToggle() }
        )
    }
}
