package com.example.chesslab.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.chesslab.data.BoardPaletteId
import com.example.chesslab.data.UserSettings
import com.example.ui.theme.LocalChessLabExtras
import com.example.ui.theme.boardColorsFor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: UserSettings,
    hasExplorationBranch: Boolean,
    hasImportedGame: Boolean,
    onToggleDarkTheme: () -> Unit,
    onSelectPalette: (BoardPaletteId) -> Unit,
    onToggleCoordinates: () -> Unit,
    onToggleLegalMoves: () -> Unit,
    onToggleGameInfo: () -> Unit,
    onCopyPgn: () -> Unit,
    onExportOriginal: () -> Unit,
    onExportVariation: () -> Unit,
    onResetBoard: () -> Unit,
    onClearGame: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extras = LocalChessLabExtras.current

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

            SectionHeader(stringResource(R.string.label_appearance))
            Spacer(modifier = Modifier.height(6.dp))

            ToggleRow(
                label = stringResource(R.string.label_dark_mode),
                checked = settings.darkTheme,
                onToggle = onToggleDarkTheme,
                tag = "toggle_dark_mode"
            )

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
                label = stringResource(R.string.label_show_game_info),
                checked = settings.showGameInfo,
                onToggle = onToggleGameInfo,
                tag = "toggle_game_info"
            )

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = extras.hairlineBorder)
            Spacer(modifier = Modifier.height(12.dp))

            SectionHeader(stringResource(R.string.label_game_actions))
            Spacer(modifier = Modifier.height(6.dp))

            ActionRow(
                icon = Icons.Outlined.ContentCopy,
                label = stringResource(R.string.action_copy_pgn),
                enabled = hasImportedGame || hasExplorationBranch,
                onClick = onCopyPgn,
                tag = "action_copy_pgn"
            )
            ActionRow(
                icon = Icons.Outlined.Download,
                label = stringResource(R.string.action_export_original),
                enabled = hasImportedGame,
                onClick = onExportOriginal,
                tag = "action_export_original"
            )
            ActionRow(
                icon = Icons.Outlined.AltRoute,
                label = stringResource(R.string.action_export_variation),
                enabled = hasExplorationBranch,
                onClick = onExportVariation,
                tag = "action_export_variation"
            )
            ActionRow(
                icon = Icons.Outlined.RestartAlt,
                label = stringResource(R.string.action_reset_board),
                enabled = true,
                onClick = onResetBoard,
                tag = "action_reset_board"
            )
            ActionRow(
                icon = Icons.Outlined.DeleteOutline,
                label = stringResource(R.string.action_clear_game),
                enabled = hasImportedGame || hasExplorationBranch,
                isDestructive = true,
                onClick = onClearGame,
                tag = "action_clear_game"
            )

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.label_architecture_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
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
    onToggle: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() }
        )
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    isDestructive: Boolean = false,
    onClick: () -> Unit,
    tag: String
) {
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = contentColor
        )
    }
}
