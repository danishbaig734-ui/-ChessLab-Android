package com.example.chesslab.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.HistoryEdu
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.data.GameOutcome
import com.example.chesslab.data.GameOutcomeResolver
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.ui.components.PrimaryGreenButton
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeGamesScreen(
    savedGames: List<SavedGameRecord>,
    snackbarHostState: SnackbarHostState,
    onImportGameClick: () -> Unit,
    onOpenSavedGame: (SavedGameRecord) -> Unit,
    onDeleteSavedGame: (String) -> Unit,
    onOpenSettings: () -> Unit,
    playerUsername: String = "",
    onEditUsernameClick: () -> Unit = {},
    activeAnalysisGameId: String? = null,
    activeAnalysisProgress: Pair<Int, Int>? = null,
    isAnalyzingGame: Boolean = false
) {
    val extras = LocalChessLabExtras.current
    var pendingDelete by remember { mutableStateOf<SavedGameRecord?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(3.dp)
                                )
                        )
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                actions = {
                    Surface(
                        onClick = onEditUsernameClick,
                        shape = RoundedCornerShape(10.dp),
                        color = if (playerUsername.isNotBlank()) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            1.dp,
                            if (playerUsername.isNotBlank()) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                            } else {
                                extras.hairlineBorder
                            }
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .padding(end = 4.dp)
                            .testTag("home_username_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PersonOutline,
                                contentDescription = stringResource(R.string.label_player_username),
                                tint = if (playerUsername.isNotBlank()) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (playerUsername.isNotBlank()) playerUsername else stringResource(R.string.label_set_username_chip),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 120.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("home_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.action_settings),
                            tint = MaterialTheme.colorScheme.onBackground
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
                        text = stringResource(R.string.action_import_game),
                        onClick = onImportGameClick,
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .testTag("home_import_game_button")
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
                    .padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.label_recent_games),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.label_recent_games_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (savedGames.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = "${savedGames.size}",
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (savedGames.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .testTag("home_empty_state")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, extras.hairlineBorder),
                                modifier = Modifier.size(64.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.HistoryEdu,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(16.dp)
                                        .size(32.dp)
                                )
                            }
                            Text(
                                text = stringResource(R.string.label_no_saved_games_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = stringResource(R.string.label_no_saved_games_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("saved_games_list"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 12.dp)
                    ) {
                        items(savedGames, key = { it.id }) { record ->
                            val isActiveAnalyzing = isAnalyzingGame && activeAnalysisGameId == record.id
                            val outcome = remember(record, savedGames, playerUsername) {
                                GameOutcomeResolver.resolveOutcome(record, savedGames, playerUsername)
                            }
                            val isStalemate = remember(record) {
                                GameOutcomeResolver.isStalemateRecord(record)
                            }
                            val needsPrompt = remember(record, savedGames) {
                                GameOutcomeResolver.needsManualOutcomePrompt(record, savedGames)
                            }
                            SavedGameCard(
                                record = record,
                                outcome = outcome,
                                isStalemate = isStalemate,
                                needsOutcomePrompt = needsPrompt,
                                isAnalyzing = isActiveAnalyzing,
                                liveProgress = if (isActiveAnalyzing) activeAnalysisProgress else null,
                                onClick = { onOpenSavedGame(record) },
                                onDeleteClick = { pendingDelete = record }
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove saved game?") },
            text = {
                Text(
                    "Remove \"${target.white} vs ${target.black}\" from your games list? Cached engine evaluations stay in storage."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSavedGame(target.id)
                        pendingDelete = null
                    },
                    modifier = Modifier.testTag("confirm_delete_game_button")
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun SavedGameCard(
    record: SavedGameRecord,
    outcome: GameOutcome,
    isStalemate: Boolean,
    needsOutcomePrompt: Boolean,
    isAnalyzing: Boolean = false,
    liveProgress: Pair<Int, Int>? = null,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val extras = LocalChessLabExtras.current
    val effectiveDone = liveProgress?.first ?: record.analyzedPlies
    val effectiveTotal = (liveProgress?.second ?: record.totalPlies).coerceAtLeast(record.totalPlies)
    val effectiveFullyAnalyzed = !isAnalyzing && effectiveTotal > 0 && effectiveDone >= effectiveTotal

    val cardBg = when (outcome) {
        GameOutcome.WON -> extras.wonContainer
        GameOutcome.LOST -> extras.lostContainer
        GameOutcome.STALEMATE -> extras.drawContainer
        GameOutcome.UNKNOWN -> MaterialTheme.colorScheme.surfaceContainer
    }
    val cardBorder = when (outcome) {
        GameOutcome.WON -> extras.wonBorder
        GameOutcome.LOST -> extras.lostBorder
        GameOutcome.STALEMATE -> extras.drawBorder
        GameOutcome.UNKNOWN -> extras.hairlineBorder
    }
    val accentColor = when (outcome) {
        GameOutcome.WON -> extras.wonAccent
        GameOutcome.LOST -> extras.lostAccent
        GameOutcome.STALEMATE -> extras.drawAccent
        GameOutcome.UNKNOWN -> null
    }
    val outcomeLabel = when (outcome) {
        GameOutcome.WON -> stringResource(R.string.label_outcome_won)
        GameOutcome.LOST -> stringResource(R.string.label_outcome_lost)
        GameOutcome.STALEMATE -> if (isStalemate) {
            stringResource(R.string.label_outcome_stalemate)
        } else {
            stringResource(R.string.label_outcome_draw)
        }
        GameOutcome.UNKNOWN -> if (needsOutcomePrompt) "Result?" else null
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(if (outcome != GameOutcome.UNKNOWN) 1.5.dp else 1.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("saved_game_card_${record.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (accentColor != null) {
                        drawRect(
                            color = accentColor,
                            size = Size(width = 5.dp.toPx(), height = size.height)
                        )
                    }
                }
                .padding(start = if (accentColor != null) 16.dp else 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accentColor?.copy(alpha = 0.18f) ?: MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = accentColor?.let { BorderStroke(1.dp, it.copy(alpha = 0.45f)) }
                            ) {
                                Text(
                                    text = record.result,
                                    fontFamily = JetBrainsMono,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = accentColor ?: MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            if (outcomeLabel != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = accentColor?.copy(alpha = 0.20f) ?: extras.branchContainer,
                                    modifier = Modifier.testTag(
                                        "saved_game_outcome_${record.id}_${outcome.name.lowercase(Locale.US)}"
                                    )
                                ) {
                                    Text(
                                        text = outcomeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = accentColor ?: extras.branchAccent,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "${record.white} vs ${record.black}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                    val meta = buildList {
                        if (!record.openingName.isNullOrBlank()) add(record.openingName)
                        if (record.moveCount > 0) add("${record.moveCount} moves")
                        if (record.date.isNotBlank() && record.date != "????.??.??") add(record.date)
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.testTag("delete_game_button_${record.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove game",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Accuracy & cache status chips
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 10.dp)
            ) {
                if (record.whiteAccuracy != null) {
                    AccuracyPill(
                        label = "W",
                        accuracy = record.whiteAccuracy,
                        isLightSide = true
                    )
                }
                if (record.blackAccuracy != null) {
                    AccuracyPill(
                        label = "B",
                        accuracy = record.blackAccuracy,
                        isLightSide = false
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                when {
                    isAnalyzing && effectiveTotal > 0 -> {
                        val pct = ((effectiveDone.toFloat() / effectiveTotal.toFloat()) * 100f)
                            .toInt()
                            .coerceIn(0, 100)
                        Text(
                            text = "Analyzing $effectiveDone/$effectiveTotal ($pct%)",
                            fontFamily = JetBrainsMono,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("saved_game_progress_text_${record.id}")
                        )
                    }
                    effectiveFullyAnalyzed -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "analysis completed",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    effectiveDone > 0 -> {
                        Text(
                            text = "$effectiveDone/$effectiveTotal plies",
                            fontFamily = JetBrainsMono,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    else -> {
                        Text(
                            text = "Not analyzed",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isAnalyzing && effectiveTotal > 0) {
                val fraction = (effectiveDone.toFloat() / effectiveTotal.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 10.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .testTag("saved_game_progress_bar_${record.id}")
                )
            }
        }
    }
}

@Composable
private fun AccuracyPill(
    label: String,
    accuracy: Double,
    isLightSide: Boolean
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (isLightSide) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f)
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
        )
    ) {
        Text(
            text = String.format(Locale.US, "%s %.1f%%", label, accuracy),
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (isLightSide) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}
