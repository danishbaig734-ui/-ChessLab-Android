package com.example.chesslab.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.chesslab.chess.model.UserPerspective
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
    val showEvaluationBar: Boolean = true,
    val showBestMoveArrows: Boolean = true,
    val boardFlipped: Boolean = false,
    val reducedMotion: Boolean = false,
    val userPerspective: UserPerspective = UserPerspective.SPECTATOR,
    val playerUsername: String = "",
    val hasPromptedForUsername: Boolean = false,
    // Sound settings (persisted in DataStore)
    val soundMasterEnabled: Boolean = true,
    val soundMoveEnabled: Boolean = true,
    val soundCaptureEnabled: Boolean = true,
    val soundCheckMateEnabled: Boolean = true,
    val soundGameEndEnabled: Boolean = true,
    val soundNavigationEnabled: Boolean = true,
    val soundVolume: Float = 1.0f
)

data class SavedSession(
    val rawPgn: String,
    val selectedGameIndex: Int,
    val currentPly: Int,
    val isExploring: Boolean,
    val explorationBranchFromPly: Int,
    val explorationMovesUci: List<String>
)

class AppPreferences(
    context: Context,
    private val dataStore: DataStore<Preferences> = context.chessLabDataStore
) {

    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val BOARD_PALETTE = stringPreferencesKey("board_palette")
        val SHOW_COORDINATES = booleanPreferencesKey("show_coordinates")
        val SHOW_LEGAL_MOVES = booleanPreferencesKey("show_legal_moves")
        val SHOW_GAME_INFO = booleanPreferencesKey("show_game_info")
        val SHOW_EVALUATION_BAR = booleanPreferencesKey("show_evaluation_bar")
        val SHOW_BEST_MOVE_ARROWS = booleanPreferencesKey("show_best_move_arrows")
        val BOARD_FLIPPED = booleanPreferencesKey("board_flipped")
        val REDUCED_MOTION = booleanPreferencesKey("reduced_motion")
        val USER_PERSPECTIVE = stringPreferencesKey("user_perspective")
        val PLAYER_USERNAME = stringPreferencesKey("player_username")
        val HAS_PROMPTED_USERNAME = booleanPreferencesKey("has_prompted_username")

        val SOUND_MASTER = booleanPreferencesKey("sound_master")
        val SOUND_MOVE = booleanPreferencesKey("sound_move")
        val SOUND_CAPTURE = booleanPreferencesKey("sound_capture")
        val SOUND_CHECK_MATE = booleanPreferencesKey("sound_check_mate")
        val SOUND_GAME_END = booleanPreferencesKey("sound_game_end")
        val SOUND_NAVIGATION = booleanPreferencesKey("sound_navigation")
        val SOUND_VOLUME = floatPreferencesKey("sound_volume")

        val SESSION_PGN = stringPreferencesKey("session_pgn")
        val SESSION_GAME_INDEX = intPreferencesKey("session_game_index")
        val SESSION_PLY = intPreferencesKey("session_ply")
        val SESSION_IS_EXPLORING = booleanPreferencesKey("session_is_exploring")
        val SESSION_BRANCH_FROM = intPreferencesKey("session_branch_from")
        val SESSION_BRANCH_MOVES = stringPreferencesKey("session_branch_moves")
    }

    val settingsFlow: Flow<UserSettings> = dataStore.data.map { prefs ->
        decodeSettings(prefs)
    }

    suspend fun updateSettings(transform: (UserSettings) -> UserSettings) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs)
            val next = transform(current)
            prefs[Keys.DARK_THEME] = next.darkTheme
            prefs[Keys.BOARD_PALETTE] = next.boardPalette.name
            prefs[Keys.SHOW_COORDINATES] = next.showCoordinates
            prefs[Keys.SHOW_LEGAL_MOVES] = next.showLegalMoves
            prefs[Keys.SHOW_GAME_INFO] = next.showGameInfo
            prefs[Keys.SHOW_EVALUATION_BAR] = next.showEvaluationBar
            prefs[Keys.SHOW_BEST_MOVE_ARROWS] = next.showBestMoveArrows
            prefs[Keys.BOARD_FLIPPED] = next.boardFlipped
            prefs[Keys.REDUCED_MOTION] = next.reducedMotion
            prefs[Keys.USER_PERSPECTIVE] = next.userPerspective.name
            prefs[Keys.PLAYER_USERNAME] = next.playerUsername.trim()
            prefs[Keys.HAS_PROMPTED_USERNAME] = next.hasPromptedForUsername

            prefs[Keys.SOUND_MASTER] = next.soundMasterEnabled
            prefs[Keys.SOUND_MOVE] = next.soundMoveEnabled
            prefs[Keys.SOUND_CAPTURE] = next.soundCaptureEnabled
            prefs[Keys.SOUND_CHECK_MATE] = next.soundCheckMateEnabled
            prefs[Keys.SOUND_GAME_END] = next.soundGameEndEnabled
            prefs[Keys.SOUND_NAVIGATION] = next.soundNavigationEnabled
            prefs[Keys.SOUND_VOLUME] = next.soundVolume.coerceIn(0f, 1f)
        }
    }

    private fun decodeSettings(prefs: Preferences): UserSettings {
        val paletteName = prefs[Keys.BOARD_PALETTE]
        val palette = BoardPaletteId.entries.firstOrNull { it.name == paletteName }
            ?: BoardPaletteId.TOURNAMENT_GREEN
        val perspName = prefs[Keys.USER_PERSPECTIVE]
        val perspective = UserPerspective.entries.firstOrNull { it.name == perspName }
            ?: UserPerspective.SPECTATOR
        return UserSettings(
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            boardPalette = palette,
            showCoordinates = prefs[Keys.SHOW_COORDINATES] ?: true,
            showLegalMoves = prefs[Keys.SHOW_LEGAL_MOVES] ?: true,
            showGameInfo = prefs[Keys.SHOW_GAME_INFO] ?: true,
            showEvaluationBar = prefs[Keys.SHOW_EVALUATION_BAR] ?: true,
            showBestMoveArrows = prefs[Keys.SHOW_BEST_MOVE_ARROWS] ?: true,
            boardFlipped = prefs[Keys.BOARD_FLIPPED] ?: false,
            reducedMotion = prefs[Keys.REDUCED_MOTION] ?: false,
            userPerspective = perspective,
            playerUsername = prefs[Keys.PLAYER_USERNAME].orEmpty(),
            hasPromptedForUsername = prefs[Keys.HAS_PROMPTED_USERNAME] ?: false,
            soundMasterEnabled = prefs[Keys.SOUND_MASTER] ?: true,
            soundMoveEnabled = prefs[Keys.SOUND_MOVE] ?: true,
            soundCaptureEnabled = prefs[Keys.SOUND_CAPTURE] ?: true,
            soundCheckMateEnabled = prefs[Keys.SOUND_CHECK_MATE] ?: true,
            soundGameEndEnabled = prefs[Keys.SOUND_GAME_END] ?: true,
            soundNavigationEnabled = prefs[Keys.SOUND_NAVIGATION] ?: true,
            soundVolume = (prefs[Keys.SOUND_VOLUME] ?: 1.0f).coerceIn(0f, 1f)
        )
    }

    suspend fun loadSession(): SavedSession? {
        val prefs = dataStore.data.first()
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
        dataStore.edit { prefs ->
            prefs[Keys.SESSION_PGN] = session.rawPgn
            prefs[Keys.SESSION_GAME_INDEX] = session.selectedGameIndex
            prefs[Keys.SESSION_PLY] = session.currentPly
            prefs[Keys.SESSION_IS_EXPLORING] = session.isExploring
            prefs[Keys.SESSION_BRANCH_FROM] = session.explorationBranchFromPly
            prefs[Keys.SESSION_BRANCH_MOVES] = session.explorationMovesUci.joinToString(",")
        }
    }

    suspend fun clearSession() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.SESSION_PGN)
            prefs.remove(Keys.SESSION_GAME_INDEX)
            prefs.remove(Keys.SESSION_PLY)
            prefs.remove(Keys.SESSION_IS_EXPLORING)
            prefs.remove(Keys.SESSION_BRANCH_FROM)
            prefs.remove(Keys.SESSION_BRANCH_MOVES)
        }
    }
}
