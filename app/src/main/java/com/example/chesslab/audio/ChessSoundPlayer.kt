package com.example.chesslab.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import com.example.R
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.data.UserSettings

enum class SoundEvent(val label: String) {
    MOVE_SELF("Move"),
    MOVE_OPPONENT("Opponent"),
    ILLEGAL("Illegal"),
    CAPTURE("Capture"),
    CASTLE("Castle"),
    PROMOTE("Promotion"),
    CHECK("Check"),
    CHECKMATE("Checkmate"),
    VICTORY("Victory"),
    DRAW("Draw"),
    TIMEOUT("Timeout"),
    BRILLIANT("Brilliant")
}

/**
 * Pure, testable mapping from chess moves, sides & endings to the single best [SoundEvent].
 * Piece selection is intentionally silent and never mapped to a sound.
 */
object SoundEventResolver {

    /**
     * Resolves which side counts as the player from board/app state rather than hardcoding White:
     * honors explicit [UserPerspective.WHITE]/[UserPerspective.BLACK], and when in
     * [UserPerspective.SPECTATOR] follows board orientation (bottom side: White unless flipped).
     */
    fun playerSide(settings: UserSettings): PieceColor = when (settings.userPerspective) {
        UserPerspective.WHITE -> PieceColor.WHITE
        UserPerspective.BLACK -> PieceColor.BLACK
        UserPerspective.SPECTATOR -> if (settings.boardFlipped) PieceColor.BLACK else PieceColor.WHITE
    }

    fun moveSoundForSide(side: PieceColor, settings: UserSettings): SoundEvent {
        return if (side == playerSide(settings)) SoundEvent.MOVE_SELF else SoundEvent.MOVE_OPPONENT
    }

    fun forMove(move: GameMove, settings: UserSettings = UserSettings()): SoundEvent {
        return when {
            move.statusAfter is GameStatus.Checkmate -> SoundEvent.CHECKMATE
            move.statusAfter is GameStatus.Stalemate || move.statusAfter is GameStatus.Draw -> SoundEvent.DRAW
            move.statusAfter is GameStatus.Check -> SoundEvent.CHECK
            move.move.promotion != null -> SoundEvent.PROMOTE
            move.move.castling != null -> SoundEvent.CASTLE
            move.move.isCapture -> SoundEvent.CAPTURE
            else -> moveSoundForSide(move.side, settings)
        }
    }

    fun forTermination(
        termination: GameTermination,
        perspective: UserPerspective
    ): SoundEvent? {
        return when (termination) {
            is GameTermination.Checkmate -> {
                val localWon = (perspective == UserPerspective.WHITE && termination.winner == PieceColor.WHITE) ||
                    (perspective == UserPerspective.BLACK && termination.winner == PieceColor.BLACK)
                if (localWon) SoundEvent.VICTORY else SoundEvent.CHECKMATE
            }
            is GameTermination.Timeout -> SoundEvent.TIMEOUT
            is GameTermination.Resignation -> {
                val localWon = (perspective == UserPerspective.WHITE && termination.winner == PieceColor.WHITE) ||
                    (perspective == UserPerspective.BLACK && termination.winner == PieceColor.BLACK)
                if (localWon) SoundEvent.VICTORY else SoundEvent.DRAW
            }
            is GameTermination.Abandonment -> {
                val localWon = (perspective == UserPerspective.WHITE && termination.winner == PieceColor.WHITE) ||
                    (perspective == UserPerspective.BLACK && termination.winner == PieceColor.BLACK)
                if (localWon) SoundEvent.VICTORY else SoundEvent.DRAW
            }
            GameTermination.Stalemate, is GameTermination.Draw -> SoundEvent.DRAW
            is GameTermination.RecordedResult -> null
        }
    }

    fun isAllowed(event: SoundEvent, settings: UserSettings, isNavigation: Boolean): Boolean {
        if (!settings.soundMasterEnabled) return false
        if (settings.soundVolume <= 0.001f) return false
        if (isNavigation && !settings.soundNavigationEnabled) return false
        return when (event) {
            SoundEvent.MOVE_SELF,
            SoundEvent.MOVE_OPPONENT,
            SoundEvent.CASTLE,
            SoundEvent.PROMOTE,
            SoundEvent.ILLEGAL,
            SoundEvent.BRILLIANT -> settings.soundMoveEnabled
            SoundEvent.CAPTURE -> settings.soundCaptureEnabled
            SoundEvent.CHECK, SoundEvent.CHECKMATE -> settings.soundCheckMateEnabled
            SoundEvent.VICTORY, SoundEvent.DRAW, SoundEvent.TIMEOUT -> settings.soundGameEndEnabled
        }
    }
}

interface ChessSoundController {
    fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean = false, forcePreview: Boolean = false)
    fun playMoveThenTerminal(
        moveEvent: SoundEvent,
        terminalEvent: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean = false
    )
    fun setAppInBackground(inBackground: Boolean)
    fun stopAll()
    fun release()
}

/**
 * Low-latency preloaded [SoundPool] audio controller for ChessLab.
 *
 * Preloads all audio assets once at startup with a high stream limit so rapid
 * move-stepping fires every trigger without blocking or dropping sounds.
 */
class ChessSoundPlayer(
    context: Context,
    var movePitch: Float = DEFAULT_MOVE_PITCH
) : ChessSoundController {

    private var soundPool: SoundPool? = null
    private val loadedIds = mutableMapOf<SoundEvent, Int>()
    private val readyIds = mutableSetOf<Int>()
    private val recentStreams = IntArray(MAX_STREAMS)
    private var streamCursor = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingTerminalRunnable: Runnable? = null

    @Volatile
    private var isBackgrounded: Boolean = false
    @Volatile
    private var released: Boolean = false

    companion object {
        const val MAX_STREAMS: Int = 12
        const val DEFAULT_MOVE_PITCH: Float = 1.0f
        const val DEFAULT_RATE: Float = 1.0f
        const val TERMINAL_AFTER_MOVE_DELAY_MS: Long = 160L

        internal val RAW_RESOURCE_MAP: Map<SoundEvent, Int> = mapOf(
            SoundEvent.MOVE_SELF to R.raw.move_self,
            SoundEvent.MOVE_OPPONENT to R.raw.move_opponent,
            SoundEvent.ILLEGAL to R.raw.illegal,
            SoundEvent.CAPTURE to R.raw.crm_capture,
            SoundEvent.CASTLE to R.raw.castle,
            SoundEvent.PROMOTE to R.raw.promote,
            SoundEvent.CHECK to R.raw.move_check,
            SoundEvent.CHECKMATE to R.raw.game_end,
            SoundEvent.VICTORY to R.raw.game_end,
            SoundEvent.DRAW to R.raw.game_draw,
            SoundEvent.TIMEOUT to R.raw.game_end,
            SoundEvent.BRILLIANT to R.raw.move_check
        )
    }

    init {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder()
            .setMaxStreams(MAX_STREAMS)
            .setAudioAttributes(attrs)
            .build()
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                synchronized(readyIds) { readyIds.add(sampleId) }
            }
        }
        soundPool = pool

        val appCtx = context.applicationContext
        val loadedByResId = mutableMapOf<Int, Int>()
        RAW_RESOURCE_MAP.forEach { (event, resId) ->
            val sampleId = loadedByResId.getOrPut(resId) {
                runCatching { pool.load(appCtx, resId, 1) }.getOrDefault(0)
            }
            if (sampleId != 0) {
                loadedIds[event] = sampleId
            }
        }
    }

    override fun play(
        event: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean,
        forcePreview: Boolean
    ) {
        cancelPendingTerminal()
        playImmediate(event, settings, isNavigation, forcePreview)
    }

    override fun playMoveThenTerminal(
        moveEvent: SoundEvent,
        terminalEvent: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean
    ) {
        cancelPendingTerminal()
        if (released || isBackgrounded) return

        // Guarantee a mating/terminal move never plays the check alert before the terminal sound.
        val safeTerminalEvent = if (terminalEvent == SoundEvent.CHECK) SoundEvent.CHECKMATE else terminalEvent
        playImmediate(moveEvent, settings, isNavigation, forcePreview = false)

        val runnable = Runnable {
            pendingTerminalRunnable = null
            playImmediate(safeTerminalEvent, settings, isNavigation, forcePreview = false)
        }
        pendingTerminalRunnable = runnable
        mainHandler.postDelayed(runnable, TERMINAL_AFTER_MOVE_DELAY_MS)
    }

    private fun playImmediate(
        event: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean,
        forcePreview: Boolean
    ) {
        if (released || isBackgrounded) return
        val allowed = if (forcePreview) {
            settings.soundVolume > 0.001f
        } else {
            SoundEventResolver.isAllowed(event, settings, isNavigation)
        }
        if (!allowed) return

        val pool = soundPool ?: return
        val sampleId = loadedIds[event] ?: return
        val ready = synchronized(readyIds) { sampleId in readyIds }
        if (!ready) return

        val vol = settings.soundVolume.coerceIn(0f, 1f)
        val rate = if (event == SoundEvent.MOVE_SELF || event == SoundEvent.MOVE_OPPONENT) {
            movePitch.coerceIn(0.5f, 2.0f)
        } else {
            DEFAULT_RATE
        }
        // Fire-and-forget: never blocks and does not cut off prior streams during rapid stepping.
        val streamId = pool.play(sampleId, vol, vol, 1, 0, rate)
        if (streamId != 0) {
            recentStreams[streamCursor] = streamId
            streamCursor = (streamCursor + 1) % recentStreams.size
        }
    }

    private fun cancelPendingTerminal() {
        pendingTerminalRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTerminalRunnable = null
    }

    override fun setAppInBackground(inBackground: Boolean) {
        isBackgrounded = inBackground
        if (inBackground) {
            stopAll()
        }
    }

    override fun stopAll() {
        cancelPendingTerminal()
        val pool = soundPool ?: return
        for (i in recentStreams.indices) {
            val streamId = recentStreams[i]
            if (streamId != 0) {
                pool.stop(streamId)
                recentStreams[i] = 0
            }
        }
        streamCursor = 0
    }

    override fun release() {
        if (released) return
        released = true
        stopAll()
        soundPool?.release()
        soundPool = null
        loadedIds.clear()
        synchronized(readyIds) { readyIds.clear() }
    }
}
