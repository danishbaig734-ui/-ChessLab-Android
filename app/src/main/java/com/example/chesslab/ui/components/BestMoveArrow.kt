package com.example.chesslab.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Named geometry and styling constants for the best-move arrow overlay.
 */
object BestMoveArrowDefaults {
    const val ARROW_ALPHA = 0.65f
    const val ARROW_STROKE_FRAC = 0.14f
    const val ARROW_HEAD_LEN_FRAC = 0.32f
    const val ARROW_HEAD_HALF_WIDTH_FRAC = 0.19f
    const val ARROW_START_INSET_FRAC = 0.18f
    const val ARROW_END_INSET_FRAC = 0.10f
}

/**
 * Resolved best-move arrow specification expressed in board squares.
 */
@Immutable
data class BestMoveArrow(
    val from: Square,
    val to: Square,
    val isKnight: Boolean,
    val bendSquare: Square? = null,
    val uci: String,
    val positionKey: String? = null
)

/**
 * Precomputed pixel geometry for drawing a [BestMoveArrow] without allocating inside `onDraw`.
 */
internal class BestMoveArrowGeometry {
    var hasGeometry: Boolean = false
        private set
    var isKnight: Boolean = false
        private set
    var shaftWidthPx: Float = 0f
        private set
    var shaftStartX: Float = 0f
        private set
    var shaftStartY: Float = 0f
        private set
    var bendX: Float = 0f
        private set
    var bendY: Float = 0f
        private set
    var shaftEndX: Float = 0f
        private set
    var shaftEndY: Float = 0f
        private set
    var tipX: Float = 0f
        private set
    var tipY: Float = 0f
        private set
    var headLeftX: Float = 0f
        private set
    var headLeftY: Float = 0f
        private set
    var headRightX: Float = 0f
        private set
    var headRightY: Float = 0f
        private set

    val shaftPath: Path = Path()
    val headPath: Path = Path()

    private var cachedFromIndex: Int = -1
    private var cachedToIndex: Int = -1
    private var cachedUci: String = ""
    private var cachedPositionKey: String? = null
    private var cachedFlipped: Boolean = false
    private var cachedWidthPx: Float = -1f
    private var cachedHeightPx: Float = -1f

    fun updateIfChanged(
        arrow: BestMoveArrow?,
        flipped: Boolean,
        boardWidthPx: Float,
        boardHeightPx: Float
    ): Boolean {
        if (arrow == null || boardWidthPx <= 0f || boardHeightPx <= 0f) {
            hasGeometry = false
            cachedFromIndex = -1
            cachedToIndex = -1
            cachedUci = ""
            cachedPositionKey = null
            return false
        }
        val fromIdx = arrow.from.index
        val toIdx = arrow.to.index
        if (hasGeometry &&
            cachedFromIndex == fromIdx &&
            cachedToIndex == toIdx &&
            cachedUci == arrow.uci &&
            cachedPositionKey == arrow.positionKey &&
            cachedFlipped == flipped &&
            cachedWidthPx == boardWidthPx &&
            cachedHeightPx == boardHeightPx
        ) {
            return true
        }

        cachedFromIndex = fromIdx
        cachedToIndex = toIdx
        cachedUci = arrow.uci
        cachedPositionKey = arrow.positionKey
        cachedFlipped = flipped
        cachedWidthPx = boardWidthPx
        cachedHeightPx = boardHeightPx

        val sqW = boardWidthPx / 8f
        val sqH = boardHeightPx / 8f
        val sqSize = minOf(sqW, sqH)

        val startCenterX = squareCenterX(arrow.from.file, flipped, sqW)
        val startCenterY = squareCenterY(arrow.from.rank, flipped, sqH)
        val endCenterX = squareCenterX(arrow.to.file, flipped, sqW)
        val endCenterY = squareCenterY(arrow.to.rank, flipped, sqH)

        shaftWidthPx = sqSize * BestMoveArrowDefaults.ARROW_STROKE_FRAC
        val headLen = sqSize * BestMoveArrowDefaults.ARROW_HEAD_LEN_FRAC
        val headHalfW = sqSize * BestMoveArrowDefaults.ARROW_HEAD_HALF_WIDTH_FRAC
        val startInset = sqSize * BestMoveArrowDefaults.ARROW_START_INSET_FRAC
        val endInset = sqSize * BestMoveArrowDefaults.ARROW_END_INSET_FRAC

        isKnight = arrow.isKnight
        shaftPath.reset()
        headPath.reset()

        if (arrow.isKnight && arrow.bendSquare != null) {
            val bendCenterX = squareCenterX(arrow.bendSquare.file, flipped, sqW)
            val bendCenterY = squareCenterY(arrow.bendSquare.rank, flipped, sqH)

            // Long leg unit direction (origin -> bend)
            val leg1Dx = bendCenterX - startCenterX
            val leg1Dy = bendCenterY - startCenterY
            val leg1Len = hypot(leg1Dx.toDouble(), leg1Dy.toDouble()).toFloat()
            if (leg1Len <= 0.001f) {
                hasGeometry = false
                return false
            }
            val u1x = leg1Dx / leg1Len
            val u1y = leg1Dy / leg1Len

            // Short leg unit direction (bend -> destination)
            val leg2Dx = endCenterX - bendCenterX
            val leg2Dy = endCenterY - bendCenterY
            val leg2Len = hypot(leg2Dx.toDouble(), leg2Dy.toDouble()).toFloat()
            if (leg2Len <= 0.001f) {
                hasGeometry = false
                return false
            }
            val u2x = leg2Dx / leg2Len
            val u2y = leg2Dy / leg2Len

            shaftStartX = startCenterX + u1x * startInset
            shaftStartY = startCenterY + u1y * startInset
            bendX = bendCenterX
            bendY = bendCenterY

            tipX = endCenterX - u2x * endInset
            tipY = endCenterY - u2y * endInset
            // Stop shaft slightly inside the base of the arrowhead to avoid a gap
            val baseOverlap = shaftWidthPx * 0.15f
            val baseDist = (headLen - baseOverlap).coerceAtLeast(0f)
            shaftEndX = tipX - u2x * baseDist
            shaftEndY = tipY - u2y * baseDist

            val headBaseX = tipX - u2x * headLen
            val headBaseY = tipY - u2y * headLen
            val perpX = -u2y
            val perpY = u2x
            headLeftX = headBaseX + perpX * headHalfW
            headLeftY = headBaseY + perpY * headHalfW
            headRightX = headBaseX - perpX * headHalfW
            headRightY = headBaseY - perpY * headHalfW

            shaftPath.moveTo(shaftStartX, shaftStartY)
            shaftPath.lineTo(bendX, bendY)
            shaftPath.lineTo(shaftEndX, shaftEndY)
        } else {
            val dx = endCenterX - startCenterX
            val dy = endCenterY - startCenterY
            val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len <= 0.001f) {
                hasGeometry = false
                return false
            }
            val ux = dx / len
            val uy = dy / len

            shaftStartX = startCenterX + ux * startInset
            shaftStartY = startCenterY + uy * startInset
            tipX = endCenterX - ux * endInset
            tipY = endCenterY - uy * endInset

            val baseOverlap = shaftWidthPx * 0.15f
            val baseDist = (headLen - baseOverlap).coerceAtLeast(0f)
            shaftEndX = tipX - ux * baseDist
            shaftEndY = tipY - uy * baseDist

            val headBaseX = tipX - ux * headLen
            val headBaseY = tipY - uy * headLen
            val perpX = -uy
            val perpY = ux
            headLeftX = headBaseX + perpX * headHalfW
            headLeftY = headBaseY + perpY * headHalfW
            headRightX = headBaseX - perpX * headHalfW
            headRightY = headBaseY - perpY * headHalfW

            bendX = shaftStartX
            bendY = shaftStartY
            shaftPath.moveTo(shaftStartX, shaftStartY)
            shaftPath.lineTo(shaftEndX, shaftEndY)
        }

        headPath.moveTo(tipX, tipY)
        headPath.lineTo(headLeftX, headLeftY)
        headPath.lineTo(headRightX, headRightY)
        headPath.close()

        hasGeometry = true
        return true
    }

    private fun squareCenterX(file: Int, flipped: Boolean, sqW: Float): Float {
        val col = if (flipped) 7 - file else file
        return col * sqW + sqW / 2f
    }

    private fun squareCenterY(rank: Int, flipped: Boolean, sqH: Float): Float {
        val row = if (flipped) rank else 7 - rank
        return row * sqH + sqH / 2f
    }
}

/**
 * Pure rule & geometry resolver for the best-move arrow overlay.
 *
 * Shows the engine's best move for the current side to move whenever:
 * 1. Feature toggle [showBestMoveArrows] is ON.
 * 2. Current position [currentStatus] is non-terminal ([GameStatus.Active] or [GameStatus.Check])
 *    and has at least one legal move when [currentPosition] is provided.
 * 3. A valid [bestMoveUci] exists for [currentPosition] (independent of previous move classification).
 */
object BestMoveArrowResolver {

    fun resolve(
        showBestMoveArrows: Boolean,
        currentStatus: GameStatus,
        bestMoveUci: String?,
        currentPosition: Position?,
        positionKey: String? = null
    ): BestMoveArrow? {
        if (!showBestMoveArrows) return null
        if (currentStatus !is GameStatus.Active && currentStatus !is GameStatus.Check) return null
        if (currentPosition != null && ChessRules.legalMoves(currentPosition).isEmpty()) return null

        val normalizedBest = MoveClassifier.normalizeUci(bestMoveUci, currentPosition) ?: return null
        if (normalizedBest.length < 4) return null

        val from = Square.parse(normalizedBest.substring(0, 2)) ?: return null
        val to = Square.parse(normalizedBest.substring(2, 4)) ?: return null
        if (from == to) return null

        if (currentPosition != null) {
            val movingPiece = currentPosition.pieceAt(from) ?: return null
            if (movingPiece.color != currentPosition.sideToMove) return null
            val hasMatchingMove = ChessRules.legalMoves(currentPosition).any { it.from == from && it.to == to }
            if (!hasMatchingMove) return null
        }

        return buildArrow(from = from, to = to, uci = normalizedBest, positionKey = positionKey)
    }

    fun buildArrow(
        from: Square,
        to: Square,
        uci: String = "${from.algebraic}${to.algebraic}",
        positionKey: String? = null
    ): BestMoveArrow {
        val dx = to.file - from.file
        val dy = to.rank - from.rank
        val isKnight = (abs(dx) == 1 && abs(dy) == 2) || (abs(dx) == 2 && abs(dy) == 1)
        val bendSquare = if (isKnight) {
            if (abs(dy) == 2) {
                // Vertical long leg first: (fromFile, toRank)
                Square.of(from.file, to.rank)
            } else {
                // Horizontal long leg first: (toFile, fromRank)
                Square.of(to.file, from.rank)
            }
        } else {
            null
        }
        return BestMoveArrow(
            from = from,
            to = to,
            isKnight = isKnight,
            bendSquare = bendSquare,
            uci = uci,
            positionKey = positionKey
        )
    }

    fun squareCenter(square: Square, boardSizePx: Float, flipped: Boolean): Offset {
        val sq = boardSizePx / 8f
        val x = if (flipped) (7 - square.file) * sq else square.file * sq
        val y = if (flipped) square.rank * sq else (7 - square.rank) * sq
        return Offset(x + sq / 2f, y + sq / 2f)
    }
}
