package com.example.chesslab.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import kotlin.math.floor
import kotlin.math.roundToInt

@Composable
fun ChessBoard(
    position: Position,
    status: GameStatus,
    lastMove: Move?,
    selectedSquare: Square?,
    legalTargets: Map<Square, Move>,
    flipped: Boolean,
    showCoordinates: Boolean,
    showLegalMoves: Boolean,
    isExploring: Boolean,
    illegalMoveTick: Int,
    onSquareTapped: (Square) -> Unit,
    onPieceDragged: (from: Square, to: Square) -> Unit,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current
    val boardColors = extras.boardColors
    val density = LocalDensity.current

    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(illegalMoveTick) {
        if (illegalMoveTick > 0) {
            shakeOffset.snapTo(0f)
            for (target in floatArrayOf(10f, -9f, 6f, -4f, 0f)) {
                shakeOffset.animateTo(target, animationSpec = tween(durationMillis = 42))
            }
        }
    }

    val checkedKingSquare = remember(position, status) {
        when (status) {
            is GameStatus.Check -> position.findKing(status.sideInCheck)
            is GameStatus.Checkmate -> position.findKing(status.winner.opposite)
            else -> null
        }
    }

    var draggingFrom by remember { mutableStateOf<Square?>(null) }
    var draggingPiece by remember { mutableStateOf<Piece?>(null) }
    var dragFingerPos by remember { mutableStateOf<Offset?>(null) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = 1.5.dp,
                color = if (isExploring) extras.branchAccent.copy(alpha = 0.85f) else boardColors.borderColor,
                shape = RoundedCornerShape(10.dp)
            )
            .testTag("chessboard")
    ) {
        val boardSizeDp = maxWidth
        val squareSizeDp = boardSizeDp / 8f
        val squareSizePx = with(density) { squareSizeDp.toPx() }

        fun offsetToSquare(offset: Offset): Square? {
            if (squareSizePx <= 0f) return null
            val col = floor(offset.x / squareSizePx).toInt()
            val row = floor(offset.y / squareSizePx).toInt()
            if (col !in 0..7 || row !in 0..7) return null
            val file = if (flipped) 7 - col else col
            val rank = if (flipped) row else 7 - row
            return Square.of(file, rank)
        }

        // Layer 1: Board squares, highlights, check glow, and legal target indicators
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sqW = size.width / 8f
            val sqH = size.height / 8f

            for (row in 0..7) {
                for (col in 0..7) {
                    val file = if (flipped) 7 - col else col
                    val rank = if (flipped) row else 7 - row
                    val sq = Square.of(file, rank)
                    val isLight = sq.isLight
                    val topLeft = Offset(col * sqW, row * sqH)
                    val sqSize = Size(sqW, sqH)

                    val isLastMove = lastMove != null && (lastMove.from == sq || lastMove.to == sq)
                    val isSelected = selectedSquare == sq

                    val baseColor = when {
                        isLastMove && isExploring -> if (isLight) boardColors.explorationLastMoveLight else boardColors.explorationLastMoveDark
                        isLastMove -> if (isLight) boardColors.lastMoveLight else boardColors.lastMoveDark
                        isLight -> boardColors.lightSquare
                        else -> boardColors.darkSquare
                    }
                    drawRect(color = baseColor, topLeft = topLeft, size = sqSize)

                    if (isSelected) {
                        drawRect(color = boardColors.selectedSquare, topLeft = topLeft, size = sqSize)
                    }

                    // Check radial glow under king
                    if (checkedKingSquare == sq) {
                        val center = Offset(topLeft.x + sqW / 2f, topLeft.y + sqH / 2f)
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    extras.checkAccent.copy(alpha = 0.92f),
                                    extras.checkAccent.copy(alpha = 0.48f),
                                    Color.Transparent
                                ),
                                center = center,
                                radius = sqW * 0.62f
                            ),
                            topLeft = topLeft,
                            size = sqSize
                        )
                    }

                    // Legal move dots / capture rings
                    if (showLegalMoves) {
                        val legalMove = legalTargets[sq]
                        if (legalMove != null) {
                            val center = Offset(topLeft.x + sqW / 2f, topLeft.y + sqH / 2f)
                            val targetOccupied = position.pieceAt(sq) != null || legalMove.isEnPassant
                            if (targetOccupied) {
                                drawCircle(
                                    color = boardColors.captureRing,
                                    radius = sqW * 0.44f,
                                    center = center,
                                    style = Stroke(width = sqW * 0.085f)
                                )
                            } else {
                                drawCircle(
                                    color = boardColors.legalDot,
                                    radius = sqW * 0.165f,
                                    center = center
                                )
                            }
                        }
                    }
                }
            }
        }

        // Layer 2: Coordinate labels inside outer rank/file squares
        if (showCoordinates) {
            val coordFontSize = (squareSizeDp.value * 0.21f).coerceIn(7.5f, 11f).sp
            for (row in 0..7) {
                val rank = if (flipped) row else 7 - row
                val firstFile = if (flipped) 7 else 0
                val sq = Square.of(firstFile, rank)
                val color = if (sq.isLight) boardColors.coordOnLight else boardColors.coordOnDark
                Text(
                    text = "${'1' + rank}",
                    color = color,
                    fontFamily = JetBrainsMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = coordFontSize,
                    modifier = Modifier
                        .offset(x = 2.5.dp, y = squareSizeDp * row + 1.dp)
                )
            }
            for (col in 0..7) {
                val file = if (flipped) 7 - col else col
                val bottomRank = if (flipped) 7 else 0
                val sq = Square.of(file, bottomRank)
                val color = if (sq.isLight) boardColors.coordOnLight else boardColors.coordOnDark
                Text(
                    text = "${'a' + file}",
                    color = color,
                    fontFamily = JetBrainsMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = coordFontSize,
                    modifier = Modifier
                        .offset(
                            x = squareSizeDp * (col + 1) - (squareSizeDp * 0.28f),
                            y = squareSizeDp * 8 - (squareSizeDp * 0.30f)
                        )
                )
            }
        }

        // Layer 3: Interactive accessibility hit layer (tap + drag)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(flipped, position, selectedSquare) {
                    detectTapGestures { tapOffset ->
                        val sq = offsetToSquare(tapOffset) ?: return@detectTapGestures
                        onSquareTapped(sq)
                    }
                }
                .pointerInput(flipped, position) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val sq = offsetToSquare(startOffset) ?: return@detectDragGestures
                            val piece = position.pieceAt(sq)
                            if (piece != null && piece.color == position.sideToMove) {
                                draggingFrom = sq
                                draggingPiece = piece
                                dragFingerPos = startOffset
                                onSquareTapped(sq)
                            }
                        },
                        onDrag = { change, _ ->
                            if (draggingFrom != null) {
                                change.consume()
                                dragFingerPos = change.position
                            }
                        },
                        onDragEnd = {
                            val from = draggingFrom
                            val endPos = dragFingerPos
                            draggingFrom = null
                            draggingPiece = null
                            dragFingerPos = null
                            if (from != null && endPos != null) {
                                val to = offsetToSquare(endPos)
                                if (to != null && to != from) {
                                    onPieceDragged(from, to)
                                }
                            }
                        },
                        onDragCancel = {
                            draggingFrom = null
                            draggingPiece = null
                            dragFingerPos = null
                        }
                    )
                }
        )

        // Layer 4: Pieces rendered sharply from Staunton VectorDrawables
        for (i in 0 until 64) {
            val piece = position.squares[i] ?: continue
            val sq = Square(i)
            val isBeingDragged = draggingFrom == sq
            val col = if (flipped) 7 - sq.file else sq.file
            val row = if (flipped) sq.rank else 7 - sq.rank

            val pieceDesc = "${piece.color.displayName} ${piece.type.displayName} on ${sq.algebraic}"

            Box(
                modifier = Modifier
                    .offset(x = squareSizeDp * col, y = squareSizeDp * row)
                    .size(squareSizeDp)
                    .padding(squareSizeDp * 0.055f)
                    .testTag("piece_${sq.algebraic}")
                    .semantics { contentDescription = pieceDesc },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = piece.drawableRes()),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    alpha = if (isBeingDragged) 0.28f else 1f,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Layer 5: Floating dragged piece under finger
        val activeDragPiece = draggingPiece
        val activeFinger = dragFingerPos
        if (activeDragPiece != null && activeFinger != null) {
            val dragSize = squareSizeDp * 1.18f
            val halfPx = with(density) { (dragSize / 2f).toPx() }
            Image(
                painter = painterResource(id = activeDragPiece.drawableRes()),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .zIndex(10f)
                    .offset {
                        IntOffset(
                            (activeFinger.x - halfPx).roundToInt(),
                            (activeFinger.y - halfPx).roundToInt()
                        )
                    }
                    .size(dragSize)
            )
        }
    }
}
