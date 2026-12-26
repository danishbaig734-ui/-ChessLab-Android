package com.example.chesslab.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.chesslab.chess.model.PgnError
import com.example.chesslab.ui.state.ImportFlowState
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras

/**
 * Two-step popup dialog:
 * 1) [ImportFlowState.InputPgn]: asks for PGN text (or .pgn/.txt file) with a big green "Start Analysis" button.
 * 2) [ImportFlowState.Analyzing]: swaps smoothly to "Loading Stockfish Analysis" with progress bar & Cancel.
 */
@Composable
fun ImportAnalysisDialog(
    flowState: ImportFlowState,
    draftText: String,
    errors: List<PgnError>,
    isValidating: Boolean,
    onDraftChange: (String) -> Unit,
    onOpenFileClick: () -> Unit,
    onStartAnalysis: () -> Unit,
    onCancelAnalysis: () -> Unit,
    onProceedWithoutEngine: () -> Unit,
    onDismiss: () -> Unit
) {
    if (flowState is ImportFlowState.Idle) return
    val isDismissible = flowState !is ImportFlowState.Analyzing
    val extras = LocalChessLabExtras.current

    Dialog(
        onDismissRequest = { if (isDismissible) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = isDismissible,
            dismissOnClickOutside = isDismissible,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .imePadding()
                .testTag("import_analysis_dialog"),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, extras.hairlineBorder),
            tonalElevation = 6.dp
        ) {
            AnimatedContent(
                targetState = flowState,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "import_analysis_step"
            ) { step ->
                when (step) {
                    is ImportFlowState.InputPgn -> {
                        InputPgnStep(
                            draftText = draftText,
                            errors = errors,
                            isValidating = isValidating,
                            onDraftChange = onDraftChange,
                            onOpenFileClick = onOpenFileClick,
                            onStartAnalysis = onStartAnalysis,
                            onDismiss = onDismiss
                        )
                    }
                    is ImportFlowState.Analyzing -> {
                        AnalyzingStep(
                            state = step,
                            onCancel = onCancelAnalysis
                        )
                    }
                    is ImportFlowState.AnalysisUnavailable -> {
                        UnavailableStep(
                            state = step,
                            onOpenSummary = onProceedWithoutEngine,
                            onDismiss = onDismiss
                        )
                    }
                    is ImportFlowState.Idle -> Unit
                }
            }
        }
    }
}

@Composable
private fun InputPgnStep(
    draftText: String,
    errors: List<PgnError>,
    isValidating: Boolean,
    onDraftChange: (String) -> Unit,
    onOpenFileClick: () -> Unit,
    onStartAnalysis: () -> Unit,
    onDismiss: () -> Unit
) {
    val extras = LocalChessLabExtras.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.label_import_game_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.label_import_game_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onDismiss,
                enabled = !isValidating,
                modifier = Modifier.testTag("import_close_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = onOpenFileClick,
            enabled = !isValidating,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, extras.hairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("import_file_picker_button")
        ) {
            Icon(
                imageVector = Icons.Outlined.FileOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.action_open_file))
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = draftText,
            onValueChange = onDraftChange,
            placeholder = {
                Text(
                    text = stringResource(R.string.label_paste_pgn_hint),
                    style = MaterialTheme.typography.bodySmall
                )
            },
            textStyle = TextStyle(
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurface
            ),
            minLines = 6,
            maxLines = 10,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("import_pgn_text_field")
        )

        if (draftText.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = { onDraftChange("") },
                    enabled = !isValidating,
                    modifier = Modifier.testTag("import_clear_draft_button")
                ) {
                    Text("Clear")
                }
            }
        }

        if (errors.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("import_error_banner")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    errors.forEach { err ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = err.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        PrimaryGreenButton(
            text = if (isValidating) "Validating PGN…" else stringResource(R.string.action_start_analysis),
            onClick = onStartAnalysis,
            enabled = !isValidating && draftText.isNotBlank(),
            leadingContent = if (isValidating) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            } else null,
            modifier = Modifier.testTag("start_analysis_button")
        )
    }
}

@Composable
private fun AnalyzingStep(
    state: ImportFlowState.Analyzing,
    onCancel: () -> Unit
) {
    val fraction = if (state.total > 0) {
        (state.completed.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val percent = (fraction * 100f).toInt().coerceIn(0, 100)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp)
            .testTag("analyzing_popup"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(56.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Psychology,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(14.dp)
                    .size(28.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.label_loading_stockfish),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )

        if (state.matchup.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.matchup,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        if (state.total > 0 && state.completed > 0) {
            LinearProgressIndicator(
                progress = { fraction },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .testTag("stockfish_analysis_progress_bar")
            )
        } else {
            LinearProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .testTag("stockfish_analysis_progress_bar")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (state.total > 0) {
                    "Analyzing ${state.completed}/${state.total} plies"
                } else {
                    "Preparing engine…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("stockfish_analysis_progress_text")
            )
            Text(
                text = "$percent%",
                fontFamily = JetBrainsMono,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        TextButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("cancel_import_analysis_button")
        ) {
            Text(
                text = stringResource(R.string.action_cancel),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun UnavailableStep(
    state: ImportFlowState.AnalysisUnavailable,
    onOpenSummary: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Engine Analysis Unavailable",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(18.dp))
        PrimaryGreenButton(
            text = "Open Game Summary",
            onClick = onOpenSummary,
            modifier = Modifier.testTag("open_summary_fallback_button")
        )
        Spacer(modifier = Modifier.height(6.dp))
        TextButton(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(stringResource(R.string.action_close))
        }
    }
}
