package com.example.chesslab.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.data.GameOutcome
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.data.chesscom.ChessComArchiveMonth
import com.example.chesslab.data.chesscom.ChessComRemoteGame
import com.example.chesslab.ui.state.ChessComTabUiState
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
internal fun ChessComGamesTab(
    playerUsername: String,
    chessComState: ChessComTabUiState,
    savedGames: List<SavedGameRecord>,
    onSubmitUsername: (String) -> Unit,
    onEditUsernameClick: () -> Unit,
    onRefresh: () -> Unit,
    onSelectMonth: (String?) -> Unit,
    onLoadOlderMonth: () -> Unit,
    onRetry: () -> Unit,
    onOpenGame: (ChessComRemoteGame) -> Unit,
    onSaveToLibrary: (ChessComRemoteGame) -> Unit,
    modifier: Modifier = Modifier
) {
    val displayedGames = chessComState.displayedGames

    // Fast lookup sets for "In library" badge matching: Chess.com URL (normalized) or PGN hash fallback
    val savedUrlSet = remember(savedGames) {
        savedGames.mapNotNullTo(HashSet()) { SavedGamesStore.normalizeChessComUrl(it.chessComUrl) }
    }
    val savedIdSet = remember(savedGames) {
        savedGames.mapTo(HashSet()) { it.id }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header row consistent with Library tab
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (playerUsername.isNotBlank()) {
                        "@${playerUsername.trim()}"
                    } else {
                        stringResource(R.string.label_chesscom_subtitle)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (displayedGames.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.testTag("chesscom_games_count_pill")
                    ) {
                        Text(
                            text = "${displayedGames.size}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (playerUsername.isNotBlank()) {
                IconButton(
                    onClick = onRefresh,
                    enabled = !chessComState.isLoadingArchives && !chessComState.isLoadingMonth,
                    modifier = Modifier.testTag("chesscom_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }

        if (playerUsername.isBlank()) {
            MissingUsernameInlinePrompt(
                errorMessage = chessComState.errorMessage,
                onSubmit = onSubmitUsername,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
            return
        }

        if (chessComState.archives.isNotEmpty()) {
            MonthSelectorRow(
                archives = chessComState.archives,
                loadedMonthKeys = chessComState.loadedMonthKeys,
                selectedMonthKey = chessComState.selectedMonthKey,
                isLoadingMonth = chessComState.isLoadingMonth,
                onSelectMonth = onSelectMonth
            )
        }

        when {
            chessComState.isLoadingArchives -> {
                LoadingStateBox(
                    message = stringResource(R.string.label_chesscom_loading_archives),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("chesscom_loading_archives")
                )
            }

            chessComState.errorMessage != null -> {
                ErrorStateBox(
                    message = chessComState.errorMessage,
                    onRetry = onRetry,
                    onEditUsername = onEditUsernameClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }

            chessComState.hasLoadedArchives && chessComState.archives.isEmpty() -> {
                NoArchivesEmptyState(
                    username = playerUsername.trim(),
                    onEditUsername = onEditUsernameClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }

            chessComState.isLoadingMonth && displayedGames.isEmpty() -> {
                val monthLabel = chessComState.loadingMonthKey ?: ""
                LoadingStateBox(
                    message = stringResource(R.string.label_chesscom_loading_month, monthLabel),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("chesscom_loading_month")
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("chesscom_games_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (chessComState.monthErrorMessage != null) {
                        item(key = "month_error_banner") {
                            InlineMonthErrorBanner(
                                message = chessComState.monthErrorMessage,
                                onRetry = onRetry
                            )
                        }
                    }

                    if (displayedGames.isEmpty() && chessComState.monthErrorMessage == null) {
                        item(key = "empty_month_notice") {
                            EmptyMonthNotice(onRefresh = onRefresh)
                        }
                    } else {
                        itemsIndexed(
                            items = displayedGames,
                            key = { _, game -> game.stableKey }
                        ) { index, remoteGame ->
                            val normalizedUrl = SavedGamesStore.normalizeChessComUrl(remoteGame.url)
                            val isInLibrary = (normalizedUrl != null && normalizedUrl in savedUrlSet) ||
                                (remoteGame.pgnHashId.isNotBlank() && remoteGame.pgnHashId in savedIdSet)

                            ChessComRemoteGameCard(
                                index = index,
                                remoteGame = remoteGame,
                                playerUsername = playerUsername,
                                isInLibrary = isInLibrary,
                                onClick = { onOpenGame(remoteGame) },
                                onSaveToLibrary = { onSaveToLibrary(remoteGame) }
                            )
                        }
                    }

                    if (chessComState.isLoadingMonth && displayedGames.isNotEmpty()) {
                        item(key = "loading_older_footer") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(
                                        R.string.label_chesscom_loading_month,
                                        chessComState.loadingMonthKey.orEmpty()
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else if (chessComState.hasMoreArchives && chessComState.selectedMonthKey == null) {
                        item(key = "load_older_months_footer") {
                            val nextArchive = chessComState.nextUnloadedArchive
                            OutlinedButton(
                                onClick = onLoadOlderMonth,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(top = 4.dp, bottom = 8.dp)
                                    .testTag("chesscom_load_older_button")
                            ) {
                                val nextLabel = nextArchive?.let { formatArchiveMonthLabel(it) }
                                Text(
                                    text = if (nextLabel != null) {
                                        "${stringResource(R.string.action_load_older_months)} ($nextLabel)"
                                    } else {
                                        stringResource(R.string.action_load_older_months)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingUsernameInlinePrompt(
    errorMessage: String?,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current
    var draft by rememberSaveable { mutableStateOf("") }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }

    val activeError = localError ?: errorMessage

    Box(
        modifier = modifier.padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, extras.hairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chesscom_username_prompt_card")
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PersonOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.label_chesscom_username_prompt_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Text(
                    text = stringResource(R.string.label_chesscom_username_prompt_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        localError = null
                    },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.label_chesscom_username_hint)) },
                    isError = activeError != null,
                    supportingText = activeError?.let { msg ->
                        { Text(msg, color = MaterialTheme.colorScheme.error) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            val clean = draft.trim()
                            if (clean.isEmpty()) {
                                localError = "Please enter a Chess.com username."
                            } else {
                                onSubmit(clean)
                            }
                        }
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chesscom_username_input")
                )

                Button(
                    onClick = {
                        val clean = draft.trim()
                        if (clean.isEmpty()) {
                            localError = "Please enter a Chess.com username."
                        } else {
                            onSubmit(clean)
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("chesscom_username_submit_button")
                ) {
                    Text(stringResource(R.string.action_load_games))
                }
            }
        }
    }
}

@Composable
private fun MonthSelectorRow(
    archives: List<ChessComArchiveMonth>,
    loadedMonthKeys: List<String>,
    selectedMonthKey: String?,
    isLoadingMonth: Boolean,
    onSelectMonth: (String?) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chesscom_month_selector"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (loadedMonthKeys.isNotEmpty()) {
            item(key = "chip_all_loaded") {
                Box(
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    FilterChip(
                        selected = selectedMonthKey == null,
                        onClick = { onSelectMonth(null) },
                        label = {
                            Text(
                                text = stringResource(R.string.label_loaded_months_all, loadedMonthKeys.size),
                                maxLines = 1
                            )
                        },
                        modifier = Modifier.testTag("chesscom_month_chip_all")
                    )
                }
            }
        }

        items(archives, key = { it.key }) { archive ->
            val label = remember(archive) { formatArchiveMonthLabel(archive) }
            Box(
                modifier = Modifier.heightIn(min = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                FilterChip(
                    selected = selectedMonthKey == archive.key,
                    enabled = !isLoadingMonth || selectedMonthKey == archive.key,
                    onClick = { onSelectMonth(archive.key) },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier.testTag("chesscom_month_chip_${archive.key}")
                )
            }
        }
    }
}

@Composable
private fun ChessComRemoteGameCard(
    index: Int,
    remoteGame: ChessComRemoteGame,
    playerUsername: String,
    isInLibrary: Boolean,
    onClick: () -> Unit,
    onSaveToLibrary: () -> Unit
) {
    val extras = LocalChessLabExtras.current
    var menuExpanded by remember { mutableStateOf(false) }

    val outcome = remember(remoteGame.playerColor, remoteGame.resultToken) {
        resolveRemoteOutcome(remoteGame.playerColor, remoteGame.resultToken)
    }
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
        GameOutcome.STALEMATE -> stringResource(R.string.label_outcome_draw)
        GameOutcome.UNKNOWN -> null
    }

    val normalizedUser = playerUsername.trim()
    val whiteIsUser = normalizedUser.isNotEmpty() &&
        remoteGame.whiteUsername.equals(normalizedUser, ignoreCase = true)
    val blackIsUser = normalizedUser.isNotEmpty() &&
        remoteGame.blackUsername.equals(normalizedUser, ignoreCase = true)

    val playersAnnotated = remember(
        remoteGame.whiteUsername,
        remoteGame.blackUsername,
        whiteIsUser,
        blackIsUser
    ) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = if (whiteIsUser) FontWeight.Bold else FontWeight.Medium)) {
                append(remoteGame.whiteUsername)
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Normal)) {
                append(" vs ")
            }
            withStyle(SpanStyle(fontWeight = if (blackIsUser) FontWeight.Bold else FontWeight.Medium)) {
                append(remoteGame.blackUsername)
            }
        }
    }

    val dateText = remember(remoteGame.datePlayedMs) {
        formatRemoteDate(remoteGame.datePlayedMs)
    }
    val timeClassText = remember(remoteGame.timeClass) {
        remoteGame.timeClass?.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
        }
    }
    val secondaryLine = remember(timeClassText, dateText) {
        buildList {
            if (!timeClassText.isNullOrBlank()) add(timeClassText)
            if (dateText.isNotEmpty()) add(dateText)
        }.joinToString(" • ")
    }
    val compactResult = remember(remoteGame.resultToken) {
        SavedGamesDateGrouper.formatCompactResult(remoteGame.resultToken)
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
            .testTag("chesscom_game_card_$index")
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
            // Line 1: Players + overflow menu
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
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("chesscom_game_menu_$index")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "Game actions",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_save_to_library)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.SaveAlt,
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSaveToLibrary()
                            },
                            modifier = Modifier.testTag("chesscom_save_only_$index")
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_open_game)) },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            },
                            modifier = Modifier.testTag("chesscom_open_game_$index")
                        )
                    }
                }
            }

            // Line 2: Time class + date (left), result + outcome badge (right)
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
                            color = badgeBg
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

            // Line 3: Library status badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 10.dp, top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val ratingsText = remember(remoteGame.whiteRating, remoteGame.blackRating) {
                    if (remoteGame.whiteRating != null && remoteGame.blackRating != null) {
                        "${remoteGame.whiteRating} vs ${remoteGame.blackRating}"
                    } else ""
                }
                Text(
                    text = ratingsText,
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (isInLibrary) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("chesscom_in_library_badge_$index")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.BookmarkAdded,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_in_library),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.label_tap_to_review),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingStateBox(
    message: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator()
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ErrorStateBox(
    message: String,
    onRetry: () -> Unit,
    onEditUsername: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.testTag("chesscom_error_card")
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chesscom_retry_button")
                ) {
                    Text(stringResource(R.string.action_retry))
                }
                OutlinedButton(
                    onClick = onEditUsername,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chesscom_change_username_button")
                ) {
                    Text(stringResource(R.string.action_change_username))
                }
            }
        }
    }
}

@Composable
private fun InlineMonthErrorBanner(
    message: String,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chesscom_month_error_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("chesscom_retry_button")
            ) {
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}

@Composable
private fun NoArchivesEmptyState(
    username: String,
    onEditUsername: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.testTag("chesscom_no_archives")
        ) {
            Text(
                text = stringResource(R.string.label_chesscom_no_archives),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.label_chesscom_no_archives_body, username),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            OutlinedButton(
                onClick = onEditUsername,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_change_username))
            }
        }
    }
}

@Composable
private fun EmptyMonthNotice(
    onRefresh: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.label_chesscom_empty_month),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        TextButton(
            onClick = onRefresh,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text(stringResource(R.string.action_refresh))
        }
    }
}

private fun resolveRemoteOutcome(playerColor: String?, resultToken: String): GameOutcome {
    val cleanResult = resultToken.trim()
    return when (cleanResult) {
        "1/2-1/2", "½-½", "0.5-0.5" -> GameOutcome.STALEMATE
        "1-0" -> when (playerColor) {
            "WHITE" -> GameOutcome.WON
            "BLACK" -> GameOutcome.LOST
            else -> GameOutcome.UNKNOWN
        }
        "0-1" -> when (playerColor) {
            "BLACK" -> GameOutcome.WON
            "WHITE" -> GameOutcome.LOST
            else -> GameOutcome.UNKNOWN
        }
        else -> GameOutcome.UNKNOWN
    }
}

private fun formatRemoteDate(datePlayedMs: Long): String {
    if (datePlayedMs <= 0L) return ""
    val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).apply {
        timeZone = TimeZone.getDefault()
    }
    return fmt.format(Date(datePlayedMs))
}

private fun formatArchiveMonthLabel(archive: ChessComArchiveMonth): String {
    val cal = Calendar.getInstance(Locale.getDefault()).apply {
        clear()
        set(archive.year, archive.month - 1, 1, 12, 0, 0)
    }
    val fmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
    return fmt.format(cal.time)
}
