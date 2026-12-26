package com.example.chesslab.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FirstPage
import androidx.compose.material.icons.outlined.LastPage
import androidx.compose.material.icons.outlined.ScreenRotationAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.util.Locale

@Composable
fun TurnStatusBar(
    sideToMove: PieceColor,
    fullMoveNumber: Int,
    status: GameStatus,
    isExploring: Boolean,
    hasTermination: Boolean = false,
    classification: MoveClassification? = null,
    evaluationScore: EngineScore? = null,
    moveFeedback: MoveFeedbackState = MoveFeedbackState.Unanalyzed,
    showMoveFeedback: Boolean = false,
    whiteName: String? = null,
    blackName: String? = null,
    showMoveMeta: Boolean = true,
    onShowResultClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current

    val statusBadge: Pair<String, Color>? = when (status) {
        is GameStatus.Checkmate -> "Checkmate · ${status.winner.displayName} wins" to extras.checkAccent
        is GameStatus.Stalemate -> "Stalemate" to extras.branchAccent
        is GameStatus.Draw -> "Draw · ${status.reason.label}" to extras.branchAccent
        is GameStatus.Check -> "CHECK" to extras.checkAccent
        GameStatus.Active -> null
    }

    val activePlayerName = when (sideToMove) {
        PieceColor.WHITE -> whiteName?.trim().takeUnless { it.isNullOrBlank() || it == "?" } ?: stringResource(R.string.label_white)
        PieceColor.BLACK -> blackName?.trim().takeUnless { it.isNullOrBlank() || it == "?" } ?: stringResource(R.string.label_black)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f, fill = false)
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(if (sideToMove == PieceColor.WHITE) Color(0xFFF3F3EC) else Color(0xFF1A1E22))
                    .border(
                        1.dp,
                        if (sideToMove == PieceColor.WHITE) Color(0xFF6B7278) else Color(0xFF8C949B),
                        CircleShape
                    )
                    .testTag("turn_side_dot")
            )
            Text(
                text = if (showMoveMeta) {
                    if (sideToMove == PieceColor.WHITE) {
                        stringResource(R.string.label_white_to_move)
                    } else {
                        stringResource(R.string.label_black_to_move)
                    }
                } else {
                    stringResource(R.string.label_player_move, activePlayerName)
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (showMoveMeta) FontWeight.Normal else FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("turn_player_label")
            )
            if (showMoveMeta) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Text(
                        text = "Move $fullMoveNumber",
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }

                when {
                moveFeedback is MoveFeedbackState.Analyzing -> {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.testTag("turn_feedback_analyzing")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(11.dp),
                                strokeWidth = 1.6.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Analyzing…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                moveFeedback is MoveFeedbackState.Cached -> {
                    Image(
                        painter = painterResource(classificationDrawableRes(moveFeedback.classification)),
                        contentDescription = classificationLabel(moveFeedback.classification),
                        modifier = Modifier
                            .size(18.dp)
                            .testTag("turn_classification_badge")
                    )
                    val evalText = MoveClassifier.formatWhiteScore(moveFeedback.score ?: evaluationScore)
                    if (evalText != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            val accText = moveFeedback.accuracy?.let {
                                String.format(Locale.US, " · %.0f%%", it)
                            }.orEmpty()
                            Text(
                                text = "$evalText$accText",
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                    .testTag("turn_eval_chip")
                            )
                        }
                    }
                }
                else -> {
                    if (classification != null) {
                        Image(
                            painter = painterResource(classificationDrawableRes(classification)),
                            contentDescription = classificationLabel(classification),
                            modifier = Modifier
                                .size(18.dp)
                                .testTag("turn_classification_badge")
                        )
                    }
                    val evalText = MoveClassifier.formatWhiteScore(evaluationScore)
                    if (evalText != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = evalText,
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                    .testTag("turn_eval_chip")
                            )
                        }
                    } else if (showMoveFeedback) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.testTag("turn_feedback_unanalyzed")
                        ) {
                            Text(
                                text = "—",
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            }
        }

        if (hasTermination && onShowResultClick != null) {
            Surface(
                onClick = onShowResultClick,
                shape = RoundedCornerShape(6.dp),
                color = (statusBadge?.second ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.16f),
                border = BorderStroke(1.dp, (statusBadge?.second ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.45f)),
                modifier = Modifier.testTag("show_result_overlay_button")
            ) {
                Text(
                    text = statusBadge?.first ?: "View Result",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusBadge?.second ?: MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        } else if (statusBadge != null) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = statusBadge.second.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, statusBadge.second.copy(alpha = 0.45f)),
                modifier = Modifier.testTag("status_badge")
            ) {
                Text(
                    text = statusBadge.first,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusBadge.second,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        } else if (isExploring) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = extras.branchContainer,
                border = BorderStroke(1.dp, extras.branchAccent.copy(alpha = 0.5f))
            ) {
                Text(
                    text = "Branch",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = extras.branchAccent,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
fun NavigationControlsBar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onFlip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("navigation_controls_bar"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extras.hairlineBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onFlip,
                    modifier = Modifier.testTag("nav_flip_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ScreenRotationAlt,
                        contentDescription = stringResource(R.string.action_flip_board),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp)
                    )
                }

                Spacer(modifier = Modifier.width(2.dp))

                IconButton(
                    onClick = onFirst,
                    enabled = canGoBack,
                    modifier = Modifier.testTag("nav_first_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FirstPage,
                        contentDescription = stringResource(R.string.action_first_move),
                        modifier = Modifier.size(26.dp)
                    )
                }

                IconButton(
                    onClick = onPrevious,
                    enabled = canGoBack,
                    modifier = Modifier.testTag("nav_prev_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChevronLeft,
                        contentDescription = stringResource(R.string.action_previous_move),
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = onNext,
                    enabled = canGoForward,
                    modifier = Modifier.testTag("nav_next_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = stringResource(R.string.action_next_move),
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = onLast,
                    enabled = canGoForward,
                    modifier = Modifier.testTag("nav_last_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LastPage,
                        contentDescription = stringResource(R.string.action_last_move),
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}
