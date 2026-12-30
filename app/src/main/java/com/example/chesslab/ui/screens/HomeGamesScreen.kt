package com.example.chesslab.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.HistoryEdu
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.data.GameOutcome
import com.example.chesslab.data.GameOutcomeResolver
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.chesscom.ChessComRemoteGame
import com.example.chesslab.ui.state.ChessComTabUiState
import com.example.chesslab.ui.state.HomeTab
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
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
    isAnalyzingGame: Boolean = false,
    selectedTab: HomeTab? = null,
    onSelectTab: ((HomeTab) -> Unit)? = null,
    chessComState: ChessComTabUiState = ChessComTabUiState(),
    onSubmitChessComUsername: (String) -> Unit = {},
    onRefreshChessCom: () -> Unit = {},
    onSelectChessComMonth: (String?) -> Unit = {},
    onLoadOlderChessComMonth: () -> Unit = {},
    onRetryChessCom: () -> Unit = {},
    onOpenChessComGame: (ChessComRemoteGame) -> Unit = {},
    onSaveChessComGame: (ChessComRemoteGame) -> Unit = {}
) {
    val extras = LocalChessLabExtras.current
    var pendingDelete by remember { mutableStateOf<SavedGameRecord?>(null) }
    var localTab by rememberSaveable { mutableStateOf(HomeTab.LIBRARY) }
    val activeTab = selectedTab ?: localTab
    val handleSelectTab: (HomeTab) -> Unit = { tab ->
        if (onSelectTab != null) {
            onSelectTab(tab)
        } else {
            localTab = tab
        }
    }

    val todayLabel = stringResource(R.string.label_date_today)
    val yesterdayLabel = stringResource(R.string.label_date_yesterday)
    val unknownDateLabel = stringResource(R.string.label_date_unknown)
    val dateGroups = remember(savedGames, todayLabel, yesterdayLabel, unknownDateLabel) {
        SavedGamesDateGrouper.groupByDate(
            records = savedGames,
            todayLabel = todayLabel,
            yesterdayLabel = yesterdayLabel,
            unknownLabel = unknownDateLabel
        )
    }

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
                                text = if (playerUsername.isNotBlank()) {
                                    playerUsername
                                } else {
                                    stringResource(R.string.label_set_username_chip)
                                },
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
            if (activeTab == HomeTab.LIBRARY) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    tonalElevation = 0.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Button(
                                onClick = onImportGameClick,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 560.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("home_import_game_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.action_import_game),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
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
            ) {
                PrimaryTabRow(
                    selectedTabIndex = if (activeTab == HomeTab.CHESS_COM) 0 else 1,
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_tab_row")
                ) {
                    Tab(
                        selected = activeTab == HomeTab.CHESS_COM,
                        onClick = { handleSelectTab(HomeTab.CHESS_COM) },
                        text = {
                            Text(
                                text = stringResource(R.string.tab_chess_com),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (activeTab == HomeTab.CHESS_COM) FontWeight.SemiBold else FontWeight.Medium
                            )
                        },
                        modifier = Modifier.testTag("home_tab_chesscom")
                    )
                    Tab(
                        selected = activeTab == HomeTab.LIBRARY,
                        onClick = { handleSelectTab(HomeTab.LIBRARY) },
                        text = {
                            Text(
                                text = stringResource(R.string.tab_library),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (activeTab == HomeTab.LIBRARY) FontWeight.SemiBold else FontWeight.Medium
                            )
                        },
                        modifier = Modifier.testTag("home_tab_library")
                    )
                }

                when (activeTab) {
                    HomeTab.CHESS_COM -> {
                        ChessComGamesTab(
                            playerUsername = playerUsername,
                            chessComState = chessComState,
                            savedGames = savedGames,
                            onSubmitUsername = onSubmitChessComUsername,
                            onEditUsernameClick = onEditUsernameClick,
                            onRefresh = onRefreshChessCom,
                            onSelectMonth = onSelectChessComMonth,
                            onLoadOlderMonth = onLoadOlderChessComMonth,
                            onRetry = onRetryChessCom,
                            onOpenGame = onOpenChessComGame,
                            onSaveToLibrary = onSaveChessComGame,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }

                    HomeTab.LIBRARY -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .padding(top = 8.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.label_recent_games),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                if (savedGames.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.testTag("saved_games_count_pill")
                                    ) {
                                        Text(
                                            text = "${savedGames.size}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            if (savedGames.isEmpty()) {
                                EmptySavedGamesState(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                )
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .testTag("saved_games_list"),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    dateGroups.forEach { group ->
                                        stickyHeader(key = "header_${group.key}") {
                                            DateSectionHeader(
                                                title = group.label,
                                                count = group.games.size,
                                                headerKey = group.key
                                            )
                                        }
                                        items(group.games, key = { it.id }) { record ->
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
                                                playerUsername = playerUsername,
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
private fun DateSectionHeader(
    title: String,
    count: Int,
    headerKey: String
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "$title · $count",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(top = 6.dp, bottom = 4.dp)
                .testTag("date_header_$headerKey")
        )
    }
}

@Composable
private fun EmptySavedGamesState(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .padding(horizontal = 32.dp)
                .testTag("home_empty_state")
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    width = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.HistoryEdu,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.label_no_saved_games_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.label_no_saved_games_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun SavedGameCard(
    record: SavedGameRecord,
    playerUsername: String,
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

    val accentColor = when (outcome) {
        GameOutcome.WON -> extras.wonAccent
        GameOutcome.LOST -> extras.lostAccent
        GameOutcome.STALEMATE -> extras.drawAccent
        GameOutcome.UNKNOWN -> null
    }
    val badgeBg = when (outcome) {
        GameOutcome.WON -> extras.wonContainer
        GameOutcome.LOST -> extras.lostContainer
        GameOutcome.STALEMATE -> extras.drawContainer
        GameOutcome.UNKNOWN -> extras.branchContainer
    }
    val badgeFg = when (outcome) {
        GameOutcome.WON -> extras.wonAccent
        GameOutcome.LOST -> extras.lostAccent
        GameOutcome.STALEMATE -> extras.drawAccent
        GameOutcome.UNKNOWN -> extras.branchAccent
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

    val normalizedUser = playerUsername.trim()
    val whiteIsUser = normalizedUser.isNotEmpty() && record.white.trim() == normalizedUser
    val blackIsUser = normalizedUser.isNotEmpty() && record.black.trim() == normalizedUser
    val playersAnnotated = remember(record.white, record.black, whiteIsUser, blackIsUser) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = if (whiteIsUser) FontWeight.Bold else FontWeight.Medium)) {
                append(record.white)
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Normal)) {
                append(" vs ")
            }
            withStyle(SpanStyle(fontWeight = if (blackIsUser) FontWeight.Bold else FontWeight.Medium)) {
                append(record.black)
            }
        }
    }

    val movesText = if (record.moveCount > 0) {
        stringResource(R.string.label_moves_count, record.moveCount)
    } else {
        ""
    }
    val secondaryLine = remember(record.openingName, movesText) {
        buildList {
            record.openingName?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            if (movesText.isNotEmpty()) add(movesText)
        }.joinToString(" • ")
    }
    val compactResult = remember(record.result) {
        SavedGamesDateGrouper.formatCompactResult(record.result)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        border = BorderStroke(
            width = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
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
                            size = Size(width = 3.5.dp.toPx(), height = size.height)
                        )
                    }
                }
                .padding(
                    start = if (accentColor != null) 16.dp else 14.dp,
                    end = 4.dp,
                    top = 8.dp,
                    bottom = 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Line 1: Players (primary) + subtle top-right delete action
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = playersAnnotated,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.testTag("delete_game_button_${record.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove game",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // Line 2: Opening + move count (left), compact result & tonal outcome pill (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = secondaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Text(
                            text = compactResult,
                            fontFamily = JetBrainsMono,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    if (outcomeLabel != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = badgeBg,
                            modifier = Modifier.testTag(
                                "saved_game_outcome_${record.id}_${outcome.name.lowercase(Locale.US)}"
                            )
                        ) {
                            Text(
                                text = outcomeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeFg,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            // Line 3: Compact accuracy chips + muted analysis status
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 10.dp, top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (record.whiteAccuracy != null) {
                    AccuracyChip(label = "W", accuracy = record.whiteAccuracy)
                }
                if (record.blackAccuracy != null) {
                    AccuracyChip(label = "B", accuracy = record.blackAccuracy)
                }
                Spacer(modifier = Modifier.weight(1f))
                when {
                    isAnalyzing && effectiveTotal > 0 -> {
                        val pct = ((effectiveDone.toFloat() / effectiveTotal.toFloat()) * 100f)
                            .toInt()
                            .coerceIn(0, 100)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Analyzing $effectiveDone/$effectiveTotal ($pct%)",
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("saved_game_progress_text_${record.id}")
                            )
                        }
                    }
                    effectiveFullyAnalyzed -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = extras.wonAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_status_analyzed),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    effectiveDone > 0 -> {
                        Text(
                            text = stringResource(R.string.label_status_partial, effectiveDone, effectiveTotal),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.label_status_not_analyzed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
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
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .testTag("saved_game_progress_bar_${record.id}")
                )
            }
        }
    }
}

@Composable
private fun AccuracyChip(
    label: String,
    accuracy: Double
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = String.format(Locale.US, "%s %.1f%%", label, accuracy),
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
