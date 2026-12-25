package com.example.chesslab.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.model.ChessGame
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameInfoCard(
    game: ChessGame,
    gameCount: Int,
    selectedGameIndex: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSwitchGameClick: () -> Unit,
    whiteAccuracy: Double? = null,
    blackAccuracy: Double? = null,
    detectedOpening: OpeningInfo? = null,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current
    val h = game.headers
    val formattedDate = formatPgnDate(h.date)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("game_info_card"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extras.hairlineBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Compact header bar (always visible so user can re-expand easily)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlayerDot(isWhite = true)
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = h.white,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                h.whiteElo?.let {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "($it)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = " vs ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PlayerDot(isWhite = false)
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = h.black,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                h.blackElo?.let {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "($it)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                if (gameCount > 1) {
                    IconButton(
                        onClick = onSwitchGameClick,
                        modifier = Modifier.testTag("switch_game_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SwapHoriz,
                            contentDescription = stringResource(R.string.action_switch_game),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                IconButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.testTag("toggle_game_info_button")
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.UnfoldLess else Icons.Outlined.UnfoldMore,
                        contentDescription = stringResource(
                            if (expanded) R.string.action_hide_info else R.string.action_show_info
                        ),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ResultChip(result = game.resultToken.ifBlank { h.result })
                    if (gameCount > 1) {
                        MetadataChip(
                            icon = null,
                            text = "Game ${selectedGameIndex + 1}/$gameCount"
                        )
                    }
                    formattedDate?.let {
                        MetadataChip(icon = Icons.Outlined.CalendarToday, text = it)
                    }
                    h.site?.let {
                        MetadataChip(icon = Icons.Outlined.Public, text = it)
                    }
                    h.timeControl?.let {
                        MetadataChip(icon = Icons.Outlined.Schedule, text = formatTimeControl(it))
                    }
                    if (game.isCustomStartPosition) {
                        MetadataChip(icon = null, text = "Custom FEN")
                    }
                    val openingText = detectedOpening?.let { "${it.eco} · ${it.name}" } ?: h.opening
                    openingText?.let {
                        MetadataChip(icon = null, text = it)
                    }
                    whiteAccuracy?.let { acc ->
                        MetadataChip(
                            icon = null,
                            text = String.format(Locale.US, "W Acc %.1f%%", acc)
                        )
                    }
                    blackAccuracy?.let { acc ->
                        MetadataChip(
                            icon = null,
                            text = String.format(Locale.US, "B Acc %.1f%%", acc)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerDot(isWhite: Boolean) {
    val borderCol = if (isWhite) Color(0xFF474E54) else Color(0xFF6B7278)
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(if (isWhite) Color(0xFFF3F3EC) else Color(0xFF1F2326))
            .border(1.dp, borderCol, CircleShape)
    )
}

@Composable
private fun ResultChip(result: String) {
    val bg = when (result) {
        "1-0" -> MaterialTheme.colorScheme.primaryContainer
        "0-1" -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val fg = when (result) {
        "1-0" -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        border = BorderStroke(1.dp, LocalChessLabExtras.current.hairlineBorder)
    ) {
        Text(
            text = result,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun MetadataChip(
    icon: ImageVector?,
    text: String
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatPgnDate(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val normalized = raw.replace('.', '-')
    val formats = listOf("yyyy-MM-dd", "yyyy-MM", "yyyy")
    for (pattern in formats) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(normalized)
        }.getOrNull()
        if (parsed != null) {
            val outPattern = when (pattern) {
                "yyyy-MM-dd" -> "d MMM yyyy"
                "yyyy-MM" -> "MMM yyyy"
                else -> "yyyy"
            }
            return SimpleDateFormat(outPattern, Locale.US).format(parsed)
        }
    }
    return raw
}

private fun formatTimeControl(raw: String): String {
    val parts = raw.split("+")
    val baseSec = parts[0].toIntOrNull() ?: return raw
    val incSec = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val mins = if (baseSec % 60 == 0) "${baseSec / 60}" else "${baseSec}s"
    return if (incSec > 0) "$mins+$incSec" else if (baseSec % 60 == 0) "$mins min" else "${baseSec}s"
}
