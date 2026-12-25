package com.example.chesslab.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.chessLabDataStore: DataStore<Preferences> by preferencesDataStore(name = "chesslab_prefs")

enum class BoardPaletteId(val label: String) {
    TOURNAMENT_GREEN("Tournament"),
    FOREST_SAGE("Sage"),
    SLATE_ICE("Slate"),
    CLASSIC_WALNUT("Walnut")
}

data class UserSettings(
    val darkTheme: Boolean = true,
    val boardPalette: BoardPaletteId = BoardPaletteId.TOURNAMENT_GREEN,
    val showCoordinates: Boolean = true,
    val showLegalMoves: Boolean = true,
    val showGameInfo: Boolean = true,
    val boardFlipped: Boolean = false
)

data class SavedSession(
    val rawPgn: String,
    val selectedGameIndex: Int,
    val currentPly: Int,
    val isExploring: Boolean,
    val explorationBranchFromPly: Int,
    val explorationMovesUci: List<String>
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val BOARD_PALETTE = stringPreferencesKey("board_palette")
        val SHOW_COORDINATES = booleanPreferencesKey("show_coordinates")
        val SHOW_LEGAL_MOVES = booleanPreferencesKey("show_legal_moves")
        val SHOW_GAME_INFO = booleanPreferencesKey("show_game_info")
        val BOARD_FLIPPED = booleanPreferencesKey("board_flipped")

        val SESSION_PGN = stringPreferencesKey("session_pgn")
        val SESSION_GAME_INDEX = intPreferencesKey("session_game_index")
        val SESSION_PLY = intPreferencesKey("session_ply")
        val SESSION_IS_EXPLORING = booleanPreferencesKey("session_is_exploring")
        val SESSION_BRANCH_FROM = intPreferencesKey("session_branch_from")
        val SESSION_BRANCH_MOVES = stringPreferencesKey("session_branch_moves")
    }

    val settingsFlow: Flow<UserSettings> = context.chessLabDataStore.data.map { prefs ->
        val paletteName = prefs[Keys.BOARD_PALETTE]
        val palette = BoardPaletteId.entries.firstOrNull { it.name == paletteName }
            ?: BoardPaletteId.TOURNAMENT_GREEN
        UserSettings(
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            boardPalette = palette,
            showCoordinates = prefs[Keys.SHOW_COORDINATES] ?: true,
            showLegalMoves = prefs[Keys.SHOW_LEGAL_MOVES] ?: true,
            showGameInfo = prefs[Keys.SHOW_GAME_INFO] ?: true,
            boardFlipped = prefs[Keys.BOARD_FLIPPED] ?: false
        )
    }

    suspend fun updateSettings(transform: (UserSettings) -> UserSettings) {
        context.chessLabDataStore.edit { prefs ->
            val currentPalette = BoardPaletteId.entries.firstOrNull { it.name == prefs[Keys.BOARD_PALETTE] }
                ?: BoardPaletteId.TOURNAMENT_GREEN
            val current = UserSettings(
                darkTheme = prefs[Keys.DARK_THEME] ?: true,
                boardPalette = currentPalette,
                showCoordinates = prefs[Keys.SHOW_COORDINATES] ?: true,
                showLegalMoves = prefs[Keys.SHOW_LEGAL_MOVES] ?: true,
                showGameInfo = prefs[Keys.SHOW_GAME_INFO] ?: true,
                boardFlipped = prefs[Keys.BOARD_FLIPPED] ?: false
            )
            val next = transform(current)
            prefs[Keys.DARK_THEME] = next.darkTheme
            prefs[Keys.BOARD_PALETTE] = next.boardPalette.name
            prefs[Keys.SHOW_COORDINATES] = next.showCoordinates
            prefs[Keys.SHOW_LEGAL_MOVES] = next.showLegalMoves
            prefs[Keys.SHOW_GAME_INFO] = next.showGameInfo
            prefs[Keys.BOARD_FLIPPED] = next.boardFlipped
        }
    }

    suspend fun loadSession(): SavedSession? {
        val prefs = context.chessLabDataStore.data.first()
        val pgn = prefs[Keys.SESSION_PGN] ?: return null
        val branchCsv = prefs[Keys.SESSION_BRANCH_MOVES].orEmpty()
        val branchMoves = if (branchCsv.isBlank()) emptyList() else branchCsv.split(",")
        if (pgn.isBlank() && branchMoves.isEmpty()) return null
        return SavedSession(
            rawPgn = pgn,
            selectedGameIndex = prefs[Keys.SESSION_GAME_INDEX] ?: 0,
            currentPly = prefs[Keys.SESSION_PLY] ?: 0,
            isExploring = prefs[Keys.SESSION_IS_EXPLORING] ?: false,
            explorationBranchFromPly = prefs[Keys.SESSION_BRANCH_FROM] ?: 0,
            explorationMovesUci = branchMoves
        )
    }

    suspend fun saveSession(session: SavedSession) {
        context.chessLabDataStore.edit { prefs ->
            prefs[Keys.SESSION_PGN] = session.rawPgn
            prefs[Keys.SESSION_GAME_INDEX] = session.selectedGameIndex
            prefs[Keys.SESSION_PLY] = session.currentPly
            prefs[Keys.SESSION_IS_EXPLORING] = session.isExploring
            prefs[Keys.SESSION_BRANCH_FROM] = session.explorationBranchFromPly
            prefs[Keys.SESSION_BRANCH_MOVES] = session.explorationMovesUci.joinToString(",")
        }
    }

    suspend fun clearSession() {
        context.chessLabDataStore.edit { prefs ->
            prefs.remove(Keys.SESSION_PGN)
            prefs.remove(Keys.SESSION_GAME_INDEX)
            prefs.remove(Keys.SESSION_PLY)
            prefs.remove(Keys.SESSION_IS_EXPLORING)
            prefs.remove(Keys.SESSION_BRANCH_FROM)
            prefs.remove(Keys.SESSION_BRANCH_MOVES)
        }
    }
}
