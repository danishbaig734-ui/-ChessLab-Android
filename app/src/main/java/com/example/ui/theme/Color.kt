package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import com.example.chesslab.data.BoardPaletteId

// Core Dark Charcoal Studio Palette
val CharcoalBg = Color(0xFF131618)
val CharcoalSurface = Color(0xFF1B1F23)
val CharcoalSurfaceElevated = Color(0xFF23282D)
val CharcoalSurfaceHigh = Color(0xFF2C3238)
val CharcoalBorder = Color(0xFF31383F)
val CharcoalTextPrimary = Color(0xFFECEFE9)
val CharcoalTextSecondary = Color(0xFF9EA69E)

// Core Alabaster Light Palette
val AlabasterBg = Color(0xFFF3F4F0)
val AlabasterSurface = Color(0xFFFFFFFF)
val AlabasterSurfaceElevated = Color(0xFFEBECE7)
val AlabasterSurfaceHigh = Color(0xFFE1E4DC)
val AlabasterBorder = Color(0xFFD2D6CC)
val AlabasterTextPrimary = Color(0xFF181C1E)
val AlabasterTextSecondary = Color(0xFF5A635D)

// Brand Accents (Distinct ChessLab Sage-Emerald + Warm Amber for Branches)
val SageEmerald = Color(0xFF6BBF82)
val SageEmeraldDark = Color(0xFF2F7A49)
val SageEmeraldContainerDark = Color(0xFF203828)
val SageEmeraldContainerLight = Color(0xFFD5EEDB)

val BranchAmber = Color(0xFFE3A65B)
val BranchAmberDark = Color(0xFF8C5A14)
val BranchAmberContainerDark = Color(0xFF3B2E1E)
val BranchAmberContainerLight = Color(0xFFFAEAD4)

val CheckCrimson = Color(0xFFE06464)
val CheckCrimsonContainerDark = Color(0xFF3D2022)
val CheckCrimsonContainerLight = Color(0xFFF9DADA)

// Outcome card semantic colors (Main screen cached games)
val OutcomeWonContainerDark = Color(0xFF193022)
val OutcomeWonBorderDark = Color(0xFF4CA86B)
val OutcomeWonAccentDark = Color(0xFF72D18E)
val OutcomeWonContainerLight = Color(0xFFE2F4E7)
val OutcomeWonBorderLight = Color(0xFF2F7A49)
val OutcomeWonAccentLight = Color(0xFF1F6337)

val OutcomeLostContainerDark = Color(0xFF341A1D)
val OutcomeLostBorderDark = Color(0xFFD95B5B)
val OutcomeLostAccentDark = Color(0xFFEF7A7A)
val OutcomeLostContainerLight = Color(0xFFFCE6E6)
val OutcomeLostBorderLight = Color(0xFFC03939)
val OutcomeLostAccentLight = Color(0xFF9E2525)

val OutcomeDrawContainerDark = Color(0xFF2B3036)
val OutcomeDrawBorderDark = Color(0xFF7E8791)
val OutcomeDrawAccentDark = Color(0xFFB4BCC4)
val OutcomeDrawContainerLight = Color(0xFFE5E7EB)
val OutcomeDrawBorderLight = Color(0xFF6B7280)
val OutcomeDrawAccentLight = Color(0xFF4B5563)

data class BoardColors(
    val lightSquare: Color,
    val darkSquare: Color,
    val selectedSquare: Color,
    val lastMoveLight: Color,
    val lastMoveDark: Color,
    val explorationLastMoveLight: Color,
    val explorationLastMoveDark: Color,
    val legalDot: Color,
    val captureRing: Color,
    val coordOnLight: Color,
    val coordOnDark: Color,
    val borderColor: Color
)

fun boardColorsFor(palette: BoardPaletteId): BoardColors = when (palette) {
    BoardPaletteId.TOURNAMENT_GREEN -> BoardColors(
        lightSquare = Color(0xFFE3E7D8),
        darkSquare = Color(0xFF5A7B61),
        selectedSquare = Color(0x99F0C850),
        lastMoveLight = Color(0xFFCDE07A),
        lastMoveDark = Color(0xFF85AD58),
        explorationLastMoveLight = Color(0xFFECC987),
        explorationLastMoveDark = Color(0xFFB38644),
        legalDot = Color(0x5218221A),
        captureRing = Color(0x6618221A),
        coordOnLight = Color(0xFF4F6C55),
        coordOnDark = Color(0xFFDDE3D2),
        borderColor = Color(0xFF354539)
    )
    BoardPaletteId.FOREST_SAGE -> BoardColors(
        lightSquare = Color(0xFFDDE2DC),
        darkSquare = Color(0xFF4B6459),
        selectedSquare = Color(0x997BD3A1),
        lastMoveLight = Color(0xFFB9D7A9),
        lastMoveDark = Color(0xFF6B9670),
        explorationLastMoveLight = Color(0xFFE9CFA0),
        explorationLastMoveDark = Color(0xFFAA8450),
        legalDot = Color(0x4D141C18),
        captureRing = Color(0x66141C18),
        coordOnLight = Color(0xFF445A50),
        coordOnDark = Color(0xFFD8DFD7),
        borderColor = Color(0xFF2E3D36)
    )
    BoardPaletteId.SLATE_ICE -> BoardColors(
        lightSquare = Color(0xFFDCE3E8),
        darkSquare = Color(0xFF55697A),
        selectedSquare = Color(0x996CC4E0),
        lastMoveLight = Color(0xFFAED4E0),
        lastMoveDark = Color(0xFF5C94AE),
        explorationLastMoveLight = Color(0xFFEBD0A4),
        explorationLastMoveDark = Color(0xFFAD8753),
        legalDot = Color(0x4D151D24),
        captureRing = Color(0x66151D24),
        coordOnLight = Color(0xFF4B5E6D),
        coordOnDark = Color(0xFFD6DEE3),
        borderColor = Color(0xFF303C47)
    )
    BoardPaletteId.CLASSIC_WALNUT -> BoardColors(
        lightSquare = Color(0xFFE9DCC8),
        darkSquare = Color(0xFF8C6646),
        selectedSquare = Color(0x99EFC050),
        lastMoveLight = Color(0xFFE2CA78),
        lastMoveDark = Color(0xFFB19344),
        explorationLastMoveLight = Color(0xFFD2C7E8),
        explorationLastMoveDark = Color(0xFF8776A8),
        legalDot = Color(0x4D23170F),
        captureRing = Color(0x6623170F),
        coordOnLight = Color(0xFF7B573B),
        coordOnDark = Color(0xFFE6D9C3),
        borderColor = Color(0xFF4F3827)
    )
}
