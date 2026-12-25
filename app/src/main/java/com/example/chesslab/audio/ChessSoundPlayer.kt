package com.example.chesslab.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import com.example.R
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.data.UserSettings

enum class SoundEvent(val label: String) {
    SELECT("Select"),
    MOVE("Move"),
    CAPTURE("Capture"),
    CASTLE("Castle"),
    PROMOTE("Promotion"),
    CHECK("Check"),
    CHECKMATE("Checkmate"),
    VICTORY("Victory"),
    DRAW("Draw"),
    TIMEOUT("Timeout"),
    ILLEGAL("Illegal")
}

/**
 * Pure, testable mapping from chess moves & endings to the single best [SoundEvent].
 */
object SoundEventResolver {

    fun forMove(move: GameMove): SoundEvent {
        return when {
            move.statusAfter is GameStatus.Checkmate -> SoundEvent.CHECKMATE
            move.statusAfter is GameStatus.Stalemate || move.statusAfter is GameStatus.Draw -> SoundEvent.DRAW
            move.statusAfter is GameStatus.Check -> SoundEvent.CHECK
            move.move.promotion != null -> SoundEvent.PROMOTE
            move.move.castling != null -> SoundEvent.CASTLE
            move.move.isCapture -> SoundEvent.CAPTURE
            else -> SoundEvent.MOVE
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
            SoundEvent.SELECT, SoundEvent.MOVE, SoundEvent.CASTLE, SoundEvent.PROMOTE, SoundEvent.ILLEGAL ->
                settings.soundMoveEnabled
            SoundEvent.CAPTURE -> settings.soundCaptureEnabled
            SoundEvent.CHECK, SoundEvent.CHECKMATE -> settings.soundCheckMateEnabled
            SoundEvent.VICTORY, SoundEvent.DRAW, SoundEvent.TIMEOUT -> settings.soundGameEndEnabled
        }
    }
}

interface ChessSoundController {
    fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean = false, forcePreview: Boolean = false)
    fun setAppInBackground(inBackground: Boolean)
    fun stopAll()
    fun release()
}

/**
 * Low-latency preloaded [SoundPool] audio controller for ChessLab.
 * Prevents overlapping piles, respects settings and Android lifecycle, and releases cleanly.
 */
class ChessSoundPlayer(context: Context) : ChessSoundController {

    private var soundPool: SoundPool? = null
    private val loadedIds = mutableMapOf<SoundEvent, Int>()
    private val readyIds = mutableSetOf<Int>()
    private var activeStreamId: Int = 0
    private var lastPlayedEvent: SoundEvent? = null
    private var lastPlayedAtMs: Long = 0L
    @Volatile
    private var isBackgrounded: Boolean = false
    @Volatile
    private var released: Boolean = false

    private companion object {
        const val DUPLICATE_SUPPRESS_WINDOW_MS = 45L
    }

    init {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(attrs)
            .build()
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                synchronized(readyIds) { readyIds.add(sampleId) }
            }
        }
        soundPool = pool

        val appCtx = context.applicationContext
        val rawMap = mapOf(
            SoundEvent.SELECT to R.raw.sfx_select,
            SoundEvent.MOVE to R.raw.sfx_move,
            SoundEvent.CAPTURE to R.raw.sfx_capture,
            SoundEvent.CASTLE to R.raw.sfx_castle,
            SoundEvent.PROMOTE to R.raw.sfx_promote,
            SoundEvent.CHECK to R.raw.sfx_check,
            SoundEvent.CHECKMATE to R.raw.sfx_checkmate,
            SoundEvent.VICTORY to R.raw.sfx_victory,
            SoundEvent.DRAW to R.raw.sfx_draw,
            SoundEvent.TIMEOUT to R.raw.sfx_timeout,
            SoundEvent.ILLEGAL to R.raw.sfx_illegal
        )
        rawMap.forEach { (event, resId) ->
            runCatching {
                val id = pool.load(appCtx, resId, 1)
                loadedIds[event] = id
            }
        }
    }

    override fun play(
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

        // Prevent duplicate rapid playback of the exact same event without blocking rapid distinct moves
        val nowMs = SystemClock.elapsedRealtime()
        if (!forcePreview && lastPlayedEvent == event && (nowMs - lastPlayedAtMs) < DUPLICATE_SUPPRESS_WINDOW_MS) {
            return
        }

        // Stop previous stream to avoid overlapping sound clutter (fire-and-forget, never awaits)
        if (activeStreamId != 0) {
            pool.stop(activeStreamId)
            activeStreamId = 0
        }

        val vol = settings.soundVolume.coerceIn(0f, 1f)
        activeStreamId = pool.play(sampleId, vol, vol, 1, 0, 1.0f)
        lastPlayedEvent = event
        lastPlayedAtMs = nowMs
    }

    override fun setAppInBackground(inBackground: Boolean) {
        isBackgrounded = inBackground
        if (inBackground) {
            stopAll()
        }
    }

    override fun stopAll() {
        val pool = soundPool ?: return
        if (activeStreamId != 0) {
            pool.stop(activeStreamId)
            activeStreamId = 0
        }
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
