package com.example.chesslab.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.model.Position
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras

@Composable
fun EngineLinesPanel(
    position: Position,
    principalVariations: List<PrincipalVariation>,
    modifier: Modifier = Modifier
) {
    val lines = remember(principalVariations) {
        principalVariations.sortedBy { it.rank }.take(3)
    }
    if (lines.isEmpty()) return

    val extras = LocalChessLabExtras.current

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("engine_lines_panel"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extras.hairlineBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Insights,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.label_engine_lines),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = stringResource(R.string.label_multipv_count, lines.size),
                        fontFamily = JetBrainsMono,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = extras.hairlineBorder)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                lines.forEach { pv ->
                    EnginePvRow(
                        position = position,
                        pv = pv
                    )
                }
            }
        }
    }
}

@Composable
private fun EnginePvRow(
    position: Position,
    pv: PrincipalVariation
) {
    val lineText = remember(position, pv) {
        MoveClassifier.formatPvLine(position, pv, maxPlies = 6)
    }
    val scoreText = remember(pv.score) {
        MoveClassifier.formatWhiteScore(pv.score) ?: "0.0"
    }
    val isPrimary = pv.rank == 1

    val scoreChipBg = when (val s = pv.score) {
        is EngineScore.Centipawns -> when {
            s.cp >= 100 -> MaterialTheme.colorScheme.primaryContainer
            s.cp <= -100 -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }
        is EngineScore.MateIn -> when {
            s.moves > 0 -> MaterialTheme.colorScheme.primaryContainer
            s.moves < 0 -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }
    }
    val scoreChipFg = when (val s = pv.score) {
        is EngineScore.Centipawns -> when {
            s.cp >= 100 -> MaterialTheme.colorScheme.onPrimaryContainer
            s.cp <= -100 -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onSurface
        }
        is EngineScore.MateIn -> when {
            s.moves > 0 -> MaterialTheme.colorScheme.onPrimaryContainer
            s.moves < 0 -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onSurface
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("engine_pv_row_${pv.rank}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "#${pv.rank}",
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Medium,
            color = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 20.dp)
        )

        Surface(
            shape = RoundedCornerShape(6.dp),
            color = scoreChipBg,
            modifier = Modifier.widthIn(min = 50.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = scoreText,
                    fontFamily = JetBrainsMono,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = scoreChipFg,
                    maxLines = 1,
                    modifier = Modifier.testTag("engine_pv_score_${pv.rank}")
                )
            }
        }

        Text(
            text = lineText.ifBlank { pv.uciMoves.take(6).joinToString(" ") },
            fontFamily = JetBrainsMono,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (isPrimary) FontWeight.Medium else FontWeight.Normal,
            color = if (isPrimary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag("engine_pv_moves_${pv.rank}")
        )
    }
}
