package com.example.chesslab.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.chess.analysis.EvalGraphPoint
import com.example.chesslab.chess.analysis.GameReviewSummary
import com.example.chesslab.chess.analysis.GameReviewSummaryBuilder
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.ui.components.PrimaryGreenButton
import com.example.chesslab.ui.components.classificationAccentColor
import com.example.chesslab.ui.components.classificationDrawableRes
import com.example.chesslab.ui.components.classificationLabel
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameReviewSummaryScreen(
    summary: GameReviewSummary,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onStartReview: () -> Unit,
    onJumpToPly: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    analyzedDepth: Int? = null,
    currentEngineDepth: Int? = null,
    isAnalyzingGame: Boolean = false,
    analysisProgress: Pair<Int, Int>? = null,
    onRestartAnalysis: (() -> Unit)? = null,
    needsOutcomePrompt: Boolean = false,
    resultToken: String = "*",
    onSelectManualOutcome: (Boolean) -> Unit = {}
) {
    BackHandler(onBack = onBack)
    val extras = LocalChessLabExtras.current
    var phasesExpanded by remember { mutableStateOf(true) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("summary_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back to games"
                        )
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.label_game_review_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("summary_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.action_settings)
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 0.dp
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    PrimaryGreenButton(
                        text = stringResource(R.string.action_start_review),
                        onClick = onStartReview,
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .testTag("start_review_button")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("game_review_summary_screen"),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Summary callout card (adapted to ChessLab's M3 surface style)
                SummaryCalloutCard(
                    summary = summary,
                    analyzedDepth = analyzedDepth,
                    currentEngineDepth = currentEngineDepth,
                    isAnalyzingGame = isAnalyzingGame,
                    analysisProgress = analysisProgress,
                    onRestartAnalysis = onRestartAnalysis
                )

                if (needsOutcomePrompt) {
                    OutcomePromptCard(
                        resultToken = resultToken,
                        onSelectManualOutcome = onSelectManualOutcome
                    )
                }

                // 2. Smooth evaluation graph across all plies (tap to jump into Board Review at that move)
                if (summary.graphPoints.size >= 2) {
                    EvalGraphCard(
                        points = summary.graphPoints,
                        onTapPly = onJumpToPly
                    )
                }

                // 3. Players & Accuracy row
                PlayersAccuracySection(summary = summary)

                // 4. Move Classification Breakdown table
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, extras.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    ) {
                        GameReviewSummaryBuilder.PRIMARY_ORDER.forEach { cls ->
                            ClassificationBreakdownRow(
                                classification = cls,
                                whiteCount = summary.whiteCount(cls),
                                blackCount = summary.blackCount(cls)
                            )
                        }

                        HorizontalDivider(
                            color = extras.hairlineBorder,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )

                        // Expandable Opening / Middlegame / Endgame accuracy breakdown
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { phasesExpanded = !phasesExpanded }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("phase_breakdown_toggle"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Game Phases",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Icon(
                                imageVector = if (phasesExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (phasesExpanded) "Collapse phases" else "Expand phases",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = phasesExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp)
                            ) {
                                summary.phases.forEach { phase ->
                                    PhaseRow(
                                        label = phase.label,
                                        whiteAcc = phase.whiteAccuracy,
                                        blackAcc = phase.blackAccuracy
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun OutcomePromptCard(
    resultToken: String,
    onSelectManualOutcome: (Boolean) -> Unit
) {
    val extras = LocalChessLabExtras.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = extras.branchContainer.copy(alpha = 0.72f),
        border = BorderStroke(1.2.dp, extras.branchAccent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("summary_outcome_prompt_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.label_ask_won_or_lost),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.label_ask_won_or_lost_sub, resultToken),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onSelectManualOutcome(true) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extras.wonAccent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("summary_won_button")
                ) {
                    Text(stringResource(R.string.action_won), fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { onSelectManualOutcome(false) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extras.lostAccent,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("summary_lost_button")
                ) {
                    Text(stringResource(R.string.action_lost), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun SummaryCalloutCard(
    summary: GameReviewSummary,
    analyzedDepth: Int?,
    currentEngineDepth: Int?,
    isAnalyzingGame: Boolean,
    analysisProgress: Pair<Int, Int>?,
    onRestartAnalysis: (() -> Unit)?
) {
    val extras = LocalChessLabExtras.current
    val whiteLine = buildSideSummaryLine(
        label = "White",
        sideMovesCount = summary.whiteMovesCount,
        analyzedPlies = summary.analyzedPlies,
        accuracy = summary.whiteAccuracy,
        acpl = summary.whiteAcpl,
        inaccuracies = summary.whiteCount(MoveClassification.INACCURACY),
        mistakes = summary.whiteCount(MoveClassification.MISTAKE),
        blunders = summary.whiteCount(MoveClassification.BLUNDER)
    )
    val blackLine = buildSideSummaryLine(
        label = "Black",
        sideMovesCount = summary.blackMovesCount,
        analyzedPlies = summary.analyzedPlies,
        accuracy = summary.blackAccuracy,
        acpl = summary.blackAcpl,
        inaccuracies = summary.blackCount(MoveClassification.INACCURACY),
        mistakes = summary.blackCount(MoveClassification.MISTAKE),
        blunders = summary.blackCount(MoveClassification.BLUNDER)
    )
    val openingHeader = when {
        !summary.openingName.isNullOrBlank() && !summary.openingEco.isNullOrBlank() &&
            !summary.openingName.equals(summary.openingEco, ignoreCase = true) ->
            "${summary.openingEco} · ${summary.openingName}"
        !summary.openingName.isNullOrBlank() -> summary.openingName
        !summary.openingEco.isNullOrBlank() -> summary.openingEco
        else -> "Game Summary"
    }
    val showOpeningNa = summary.openingName.isNullOrBlank() && summary.openingEco.isNullOrBlank()
    val depthChanged = analyzedDepth != null &&
        currentEngineDepth != null &&
        analyzedDepth != currentEngineDepth

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, extras.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("summary_callout_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(9.dp)
                            .size(24.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = openingHeader,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (showOpeningNa) {
                        Text(
                            text = "Opening: N/A",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = whiteLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = blackLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isAnalyzingGame && analysisProgress != null && analysisProgress.second > 0) {
                val (done, total) = analysisProgress
                val fraction = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "Analyzing $done/$total plies…",
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else if (onRestartAnalysis != null && summary.totalPlies > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (analyzedDepth != null) {
                        Text(
                            text = if (depthChanged) {
                                "Cached at depth $analyzedDepth · engine depth $currentEngineDepth"
                            } else {
                                "Depth $analyzedDepth"
                            },
                            fontFamily = JetBrainsMono,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = onRestartAnalysis,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("summary_restart_analysis_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (depthChanged && currentEngineDepth != null) {
                                "Re-analyze (D$currentEngineDepth)"
                            } else {
                                "Re-analyze"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

private fun buildSideSummaryLine(
    label: String,
    sideMovesCount: Int,
    analyzedPlies: Int,
    accuracy: Double?,
    acpl: Int?,
    inaccuracies: Int,
    mistakes: Int,
    blunders: Int
): String {
    if (sideMovesCount == 0) {
        return "$label: N/A (no moves)."
    }
    if (accuracy == null) {
        return if (analyzedPlies == 0) {
            "$label: not yet analyzed."
        } else {
            "$label: N/A (score unavailable)."
        }
    }
    val parts = mutableListOf<String>()
    parts.add("${String.format(Locale.US, "%.1f", accuracy)}% accuracy")
    parts.add(if (acpl != null) "$acpl ACPL" else "N/A ACPL")
    parts.add("$inaccuracies ${if (inaccuracies == 1) "inaccuracy" else "inaccuracies"}")
    parts.add("$mistakes ${if (mistakes == 1) "mistake" else "mistakes"}")
    parts.add("$blunders ${if (blunders == 1) "blunder" else "blunders"}")
    return "$label: ${parts.joinToString(", ")}."
}

@Composable
private fun EvalGraphCard(
    points: List<EvalGraphPoint>,
    onTapPly: (Int) -> Unit
) {
    val extras = LocalChessLabExtras.current
    val darkAreaColor = if (extras.isDark) Color(0xFF3E4246) else Color(0xFF3C4043)
    val lightAreaColor = if (extras.isDark) Color(0xFFF0F2EE) else Color(0xFFFFFFFF)
    val midLineColor = Color(0xFF8C9298).copy(alpha = 0.55f)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = darkAreaColor,
        border = BorderStroke(1.dp, extras.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(12.dp))
            .testTag("summary_eval_graph")
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(points) {
                    detectTapGestures { offset ->
                        if (points.size >= 2 && size.width > 0) {
                            val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val idx = (fraction * (points.size - 1)).toInt().coerceIn(0, points.lastIndex)
                            onTapPly(points[idx].ply)
                        }
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val n = points.size
            if (n < 2) return@Canvas

            val midY = h * 0.5f
            val whitePath = Path().apply {
                moveTo(0f, h)
                for (i in 0 until n) {
                    val x = w * (i.toFloat() / (n - 1).toFloat())
                    val y = h * (1f - points[i].wpWhite.coerceIn(0.02f, 0.98f))
                    lineTo(x, y)
                }
                lineTo(w, h)
                close()
            }
            drawPath(path = whitePath, color = lightAreaColor)

            drawLine(
                color = midLineColor,
                start = Offset(0f, midY),
                end = Offset(w, midY),
                strokeWidth = 1.dp.toPx()
            )

            // Draw subtle turning-point dots for inaccuracies/mistakes/blunders/brilliant moves
            val dotRadius = 3.2.dp.toPx()
            for (i in 1 until n) {
                val cls = points[i].classification ?: continue
                if (cls == MoveClassification.INACCURACY ||
                    cls == MoveClassification.MISTAKE ||
                    cls == MoveClassification.BLUNDER ||
                    cls == MoveClassification.MISS ||
                    cls == MoveClassification.BRILLIANT
                ) {
                    val x = w * (i.toFloat() / (n - 1).toFloat())
                    val y = h * (1f - points[i].wpWhite.coerceIn(0.04f, 0.96f))
                    drawCircle(
                        color = classificationAccentColor(cls),
                        radius = dotRadius,
                        center = Offset(x, y)
                    )
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.25f),
                        radius = dotRadius,
                        center = Offset(x, y),
                        style = Stroke(width = 0.8.dp.toPx())
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayersAccuracySection(summary: GameReviewSummary) {
    val extras = LocalChessLabExtras.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Player names + pawn avatars
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Players",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.32f)
            )
            Column(
                modifier = Modifier.weight(0.34f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = summary.whiteName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)),
                    modifier = Modifier.size(56.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.piece_white_pawn),
                        contentDescription = "White player",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(0.34f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = summary.blackName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.5.dp, extras.hairlineBorder),
                    modifier = Modifier.size(56.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.piece_black_pawn),
                        contentDescription = "Black player",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }

        // Accuracy cards
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Accuracy",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.32f)
            )
            Column(
                modifier = Modifier
                    .weight(0.34f)
                    .padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.94f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("summary_white_accuracy")
                ) {
                    Text(
                        text = summary.whiteAccuracy?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.surface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                Text(
                    text = summary.whiteAcpl?.let { "ACPL $it" } ?: "ACPL —",
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("summary_white_acpl")
                )
            }
            Column(
                modifier = Modifier
                    .weight(0.34f)
                    .padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, extras.hairlineBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("summary_black_accuracy")
                ) {
                    Text(
                        text = summary.blackAccuracy?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                Text(
                    text = summary.blackAcpl?.let { "ACPL $it" } ?: "ACPL —",
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("summary_black_acpl")
                )
            }
        }
    }
}

@Composable
private fun ClassificationBreakdownRow(
    classification: MoveClassification,
    whiteCount: Int,
    blackCount: Int
) {
    val accent = classificationAccentColor(classification)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("summary_row_${classification.name.lowercase(Locale.US)}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = classificationLabel(classification),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = "$whiteCount",
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(0.20f)
        )
        Box(
            modifier = Modifier.weight(0.18f),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = classificationDrawableRes(classification)),
                contentDescription = classificationLabel(classification),
                modifier = Modifier.size(26.dp)
            )
        }
        Text(
            text = "$blackCount",
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(0.20f)
        )
    }
}

@Composable
private fun PhaseRow(
    label: String,
    whiteAcc: Double?,
    blackAcc: Double?
) {
    val phaseUnavailable = whiteAcc == null && blackAcc == null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (phaseUnavailable) "$label (N/A)" else label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (phaseUnavailable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = whiteAcc?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—",
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (whiteAcc != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(0.29f)
        )
        Text(
            text = blackAcc?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—",
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (blackAcc != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(0.29f)
        )
    }
}
