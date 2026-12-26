package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.chesslab.data.BoardPaletteId

@Immutable
data class ChessLabExtras(
    val boardColors: BoardColors,
    val branchAccent: Color,
    val branchContainer: Color,
    val checkAccent: Color,
    val checkContainer: Color,
    val hairlineBorder: Color,
    val wonContainer: Color,
    val wonBorder: Color,
    val wonAccent: Color,
    val lostContainer: Color,
    val lostBorder: Color,
    val lostAccent: Color,
    val drawContainer: Color,
    val drawBorder: Color,
    val drawAccent: Color,
    val isDark: Boolean
)

val LocalChessLabExtras = staticCompositionLocalOf {
    ChessLabExtras(
        boardColors = boardColorsFor(BoardPaletteId.TOURNAMENT_GREEN),
        branchAccent = BranchAmber,
        branchContainer = BranchAmberContainerDark,
        checkAccent = CheckCrimson,
        checkContainer = CheckCrimsonContainerDark,
        hairlineBorder = CharcoalBorder,
        wonContainer = OutcomeWonContainerDark,
        wonBorder = OutcomeWonBorderDark,
        wonAccent = OutcomeWonAccentDark,
        lostContainer = OutcomeLostContainerDark,
        lostBorder = OutcomeLostBorderDark,
        lostAccent = OutcomeLostAccentDark,
        drawContainer = OutcomeDrawContainerDark,
        drawBorder = OutcomeDrawBorderDark,
        drawAccent = OutcomeDrawAccentDark,
        isDark = true
    )
}

private val ChessLabDarkScheme = darkColorScheme(
    primary = SageEmerald,
    onPrimary = Color(0xFF0D2114),
    primaryContainer = SageEmeraldContainerDark,
    onPrimaryContainer = Color(0xFFC9EED2),
    secondary = BranchAmber,
    onSecondary = Color(0xFF2B1A04),
    secondaryContainer = BranchAmberContainerDark,
    onSecondaryContainer = Color(0xFFF6DCBA),
    error = CheckCrimson,
    onError = Color(0xFF2D0D0F),
    errorContainer = CheckCrimsonContainerDark,
    onErrorContainer = Color(0xFFF5C6C6),
    background = CharcoalBg,
    onBackground = CharcoalTextPrimary,
    surface = CharcoalSurface,
    onSurface = CharcoalTextPrimary,
    surfaceVariant = CharcoalSurfaceElevated,
    onSurfaceVariant = CharcoalTextSecondary,
    surfaceContainerLowest = CharcoalBg,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = CharcoalSurfaceElevated,
    surfaceContainerHigh = CharcoalSurfaceHigh,
    outline = CharcoalBorder,
    outlineVariant = Color(0xFF262C32)
)

private val ChessLabLightScheme = lightColorScheme(
    primary = SageEmeraldDark,
    onPrimary = Color.White,
    primaryContainer = SageEmeraldContainerLight,
    onPrimaryContainer = Color(0xFF10301C),
    secondary = BranchAmberDark,
    onSecondary = Color.White,
    secondaryContainer = BranchAmberContainerLight,
    onSecondaryContainer = Color(0xFF3E2605),
    error = Color(0xFFB33939),
    onError = Color.White,
    errorContainer = CheckCrimsonContainerLight,
    onErrorContainer = Color(0xFF4A1315),
    background = AlabasterBg,
    onBackground = AlabasterTextPrimary,
    surface = AlabasterSurface,
    onSurface = AlabasterTextPrimary,
    surfaceVariant = AlabasterSurfaceElevated,
    onSurfaceVariant = AlabasterTextSecondary,
    surfaceContainerLowest = AlabasterSurface,
    surfaceContainerLow = AlabasterBg,
    surfaceContainer = AlabasterSurfaceElevated,
    surfaceContainerHigh = AlabasterSurfaceHigh,
    outline = AlabasterBorder,
    outlineVariant = Color(0xFFE1E4DC)
)

@Composable
fun ChessLabTheme(
    darkTheme: Boolean = true,
    boardPalette: BoardPaletteId = BoardPaletteId.TOURNAMENT_GREEN,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ChessLabDarkScheme else ChessLabLightScheme
    val extras = ChessLabExtras(
        boardColors = boardColorsFor(boardPalette),
        branchAccent = if (darkTheme) BranchAmber else BranchAmberDark,
        branchContainer = if (darkTheme) BranchAmberContainerDark else BranchAmberContainerLight,
        checkAccent = if (darkTheme) CheckCrimson else Color(0xFFB33939),
        checkContainer = if (darkTheme) CheckCrimsonContainerDark else CheckCrimsonContainerLight,
        hairlineBorder = if (darkTheme) CharcoalBorder else AlabasterBorder,
        wonContainer = if (darkTheme) OutcomeWonContainerDark else OutcomeWonContainerLight,
        wonBorder = if (darkTheme) OutcomeWonBorderDark else OutcomeWonBorderLight,
        wonAccent = if (darkTheme) OutcomeWonAccentDark else OutcomeWonAccentLight,
        lostContainer = if (darkTheme) OutcomeLostContainerDark else OutcomeLostContainerLight,
        lostBorder = if (darkTheme) OutcomeLostBorderDark else OutcomeLostBorderLight,
        lostAccent = if (darkTheme) OutcomeLostAccentDark else OutcomeLostAccentLight,
        drawContainer = if (darkTheme) OutcomeDrawContainerDark else OutcomeDrawContainerLight,
        drawBorder = if (darkTheme) OutcomeDrawBorderDark else OutcomeDrawBorderLight,
        drawAccent = if (darkTheme) OutcomeDrawAccentDark else OutcomeDrawAccentLight,
        isDark = darkTheme
    )

    CompositionLocalProvider(LocalChessLabExtras provides extras) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
