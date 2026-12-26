package com.example.chesslab.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Reply
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import com.example.R
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.rules.FenCodec
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.util.Locale

private data class MovePairRow(
    val fullMoveNumber: Int,
    val whiteMove: GameMove?,
    val blackMove: GameMove?
)

@Composable
fun MoveHistoryPanel(
    mainlineMoves: List<GameMove>,
    currentPly: Int,
    explorationBranch: ExplorationBranch?,
    isExploring: Boolean,
    branchOffset: Int,
    onSelectMainlinePly: (Int) -> Unit,
    onSelectBranchOffset: (Int) -> Unit,
    onReturnToMainline: () -> Unit,
    onUndoExploration: () -> Unit,
    onResetBranch: () -> Unit,
    compactHorizontal: Boolean,
    moveClassifications: Map<Int, MoveClassification> = emptyMap(),
    variationFeedbacks: Map<String, MoveFeedbackState> = emptyMap(),
    detectedOpening: OpeningInfo? = null,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("move_history_panel"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extras.hairlineBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (detectedOpening != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("opening_name_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${detectedOpening.eco} · ${detectedOpening.name}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(extras.hairlineBorder)
                )
            }

            // Exploration branch bar (clearly visually distinct from original game!)
            AnimatedVisibility(visible = explorationBranch != null && explorationBranch.moves.isNotEmpty()) {
                val branch = explorationBranch
                if (branch != null) {
                    ExplorationBranchStrip(
                        branch = branch,
                        isExploring = isExploring,
                        branchOffset = branchOffset,
                        variationFeedbacks = variationFeedbacks,
                        onSelectBranchOffset = onSelectBranchOffset,
                        onReturnToMainline = onReturnToMainline,
                        onUndoExploration = onUndoExploration,
                        onResetBranch = onResetBranch
                    )
                }
            }

            if (mainlineMoves.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = if (compactHorizontal) 12.dp else 20.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = stringResource(R.string.label_no_moves_yet),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (compactHorizontal) {
                HorizontalMainlineStrip(
                    moves = mainlineMoves,
                    activePly = if (isExploring) -1 else currentPly,
                    branchFromPly = explorationBranch?.branchFromPly,
                    moveClassifications = moveClassifications,
                    onSelectPly = onSelectMainlinePly
                )
            } else {
                VerticalMainlineList(
                    moves = mainlineMoves,
                    activePly = if (isExploring) -1 else currentPly,
                    branchFromPly = explorationBranch?.branchFromPly,
                    moveClassifications = moveClassifications,
                    onSelectPly = onSelectMainlinePly
                )
            }
        }
    }
}

@Composable
private fun ExplorationBranchStrip(
    branch: ExplorationBranch,
    isExploring: Boolean,
    branchOffset: Int,
    variationFeedbacks: Map<String, MoveFeedbackState>,
    onSelectBranchOffset: (Int) -> Unit,
    onReturnToMainline: () -> Unit,
    onUndoExploration: () -> Unit,
    onResetBranch: () -> Unit
) {
    val extras = LocalChessLabExtras.current
    val rowState = rememberLazyListState()

    LaunchedEffect(branchOffset, isExploring, branch.moves.size) {
        if (isExploring && branchOffset > 0) {
            rowState.animateScrollToItem((branchOffset - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(extras.branchContainer.copy(alpha = 0.72f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.AltRoute,
                contentDescription = null,
                tint = extras.branchAccent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.label_exploring),
                style = MaterialTheme.typography.labelLarge,
                color = extras.branchAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isExploring) {
                IconButton(
                    onClick = onUndoExploration,
                    modifier = Modifier.testTag("undo_branch_move_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Undo,
                        contentDescription = stringResource(R.string.action_undo_move),
                        tint = extras.branchAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onReturnToMainline,
                    modifier = Modifier.testTag("return_mainline_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Reply,
                        contentDescription = stringResource(R.string.action_return_mainline),
                        tint = extras.branchAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            IconButton(
                onClick = onResetBranch,
                modifier = Modifier.testTag("reset_branch_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.action_reset_branch),
                    tint = extras.branchAccent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            itemsIndexed(
                items = branch.moves,
                key = { idx, gm -> "br_${idx}_${gm.san}" }
            ) { idx, gm ->
                val isSelected = isExploring && (idx + 1) == branchOffset
                val prefix = if (gm.side == PieceColor.WHITE) {
                    "${gm.fullMoveNumber}."
                } else if (idx == 0) {
                    "${gm.fullMoveNumber}..."
                } else ""

                val parentPos = branch.positionAtOffset(idx)
                val varKey = "${FenCodec.toNormalizedPositionKey(parentPos)}|${gm.move.uci.lowercase(Locale.US)}"
                val feedback = variationFeedbacks[varKey]
                val cachedClass = (feedback as? MoveFeedbackState.Cached)?.classification
                val isAnalyzingMove = feedback is MoveFeedbackState.Analyzing

                MovePill(
                    label = if (prefix.isNotEmpty()) "$prefix ${gm.san}" else gm.san,
                    isSelected = isSelected,
                    selectedBg = extras.branchAccent,
                    selectedFg = Color(0xFF1E1405),
                    normalFg = MaterialTheme.colorScheme.onSurface,
                    tag = "branch_move_${idx + 1}",
                    classification = cachedClass,
                    isAnalyzing = isAnalyzingMove,
                    onClick = { onSelectBranchOffset(idx + 1) }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(extras.branchAccent.copy(alpha = 0.25f))
        )
    }
}

@Composable
private fun HorizontalMainlineStrip(
    moves: List<GameMove>,
    activePly: Int,
    branchFromPly: Int?,
    moveClassifications: Map<Int, MoveClassification> = emptyMap(),
    onSelectPly: (Int) -> Unit
) {
    val listState = rememberLazyListState()
    val branchAccent = LocalChessLabExtras.current.branchAccent

    LaunchedEffect(activePly) {
        if (activePly in 1..moves.size) {
            listState.animateScrollToItem((activePly - 1).coerceAtLeast(0))
        } else if (activePly == 0) {
            listState.animateScrollToItem(0)
        }
    }

    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(
            items = moves,
            key = { _, m -> "hl_${m.ply}" }
        ) { idx, gm ->
            val isSelected = gm.ply == activePly
            val isForkPoint = branchFromPly != null && gm.ply == branchFromPly
            val prefix = if (gm.side == PieceColor.WHITE) {
                "${gm.fullMoveNumber}."
            } else if (idx == 0) {
                "${gm.fullMoveNumber}..."
            } else ""

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (prefix.isNotEmpty()) {
                    Text(
                        text = prefix,
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = if (idx == 0) 0.dp else 5.dp, end = 2.dp)
                    )
                }
                MovePill(
                    label = if (isForkPoint) "${gm.san}*" else gm.san,
                    isSelected = isSelected,
                    selectedBg = MaterialTheme.colorScheme.primary,
                    selectedFg = MaterialTheme.colorScheme.onPrimary,
                    normalFg = if (isForkPoint) branchAccent else MaterialTheme.colorScheme.onSurface,
                    classification = moveClassifications[gm.ply],
                    tag = "move_ply_${gm.ply}",
                    onClick = { onSelectPly(gm.ply) }
                )
            }
        }
    }
}

@Composable
private fun VerticalMainlineList(
    moves: List<GameMove>,
    activePly: Int,
    branchFromPly: Int?,
    moveClassifications: Map<Int, MoveClassification> = emptyMap(),
    onSelectPly: (Int) -> Unit
) {
    val rows = remember(moves) { buildMovePairs(moves) }
    val listState = rememberLazyListState()
    val branchAccent = LocalChessLabExtras.current.branchAccent
    val altRowBg = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant

    LaunchedEffect(activePly, rows.size) {
        if (activePly in 1..moves.size) {
            val rowIdx = rows.indexOfFirst {
                it.whiteMove?.ply == activePly || it.blackMove?.ply == activePly
            }
            if (rowIdx >= 0) listState.animateScrollToItem(rowIdx)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        itemsIndexed(
            items = rows,
            key = { idx, pair -> "pair_${pair.fullMoveNumber}_$idx" }
        ) { idx, pair ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (idx % 2 == 1) altRowBg else Color.Transparent)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${pair.fullMoveNumber}.",
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    color = onSurfaceVariantColor,
                    modifier = Modifier.width(34.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    pair.whiteMove?.let { wm ->
                        val isFork = branchFromPly != null && wm.ply == branchFromPly
                        MovePill(
                            label = if (isFork) "${wm.san}*" else wm.san,
                            isSelected = wm.ply == activePly,
                            selectedBg = primaryColor,
                            selectedFg = onPrimaryColor,
                            normalFg = if (isFork) branchAccent else onSurfaceColor,
                            classification = moveClassifications[wm.ply],
                            tag = "move_ply_${wm.ply}",
                            onClick = { onSelectPly(wm.ply) }
                        )
                    } ?: Text(
                        text = "…",
                        style = MaterialTheme.typography.labelSmall,
                        color = onSurfaceVariantColor,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    pair.blackMove?.let { bm ->
                        val isFork = branchFromPly != null && bm.ply == branchFromPly
                        MovePill(
                            label = if (isFork) "${bm.san}*" else bm.san,
                            isSelected = bm.ply == activePly,
                            selectedBg = primaryColor,
                            selectedFg = onPrimaryColor,
                            normalFg = if (isFork) branchAccent else onSurfaceColor,
                            classification = moveClassifications[bm.ply],
                            tag = "move_ply_${bm.ply}",
                            onClick = { onSelectPly(bm.ply) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MovePill(
    label: String,
    isSelected: Boolean,
    selectedBg: Color,
    selectedFg: Color,
    normalFg: Color,
    tag: String,
    classification: MoveClassification? = null,
    isAnalyzing: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(6.dp))
            .background(if (isSelected) selectedBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp)
            .testTag(tag),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                fontFamily = JetBrainsMono,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                style = MaterialTheme.typography.labelMedium,
                color = if (isSelected) selectedFg else normalFg,
                maxLines = 1
            )
            if (isAnalyzing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.5.dp,
                    color = if (isSelected) selectedFg else MaterialTheme.colorScheme.primary
                )
            } else if (classification != null) {
                Image(
                    painter = painterResource(classificationDrawableRes(classification)),
                    contentDescription = classificationLabel(classification),
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

private fun buildMovePairs(moves: List<GameMove>): List<MovePairRow> {
    val result = mutableListOf<MovePairRow>()
    var i = 0
    while (i < moves.size) {
        val m = moves[i]
        if (m.side == PieceColor.WHITE) {
            val black = moves.getOrNull(i + 1)?.takeIf { it.side == PieceColor.BLACK }
            result.add(MovePairRow(m.fullMoveNumber, m, black))
            i += if (black != null) 2 else 1
        } else {
            result.add(MovePairRow(m.fullMoveNumber, null, m))
            i += 1
        }
    }
    return result
}
