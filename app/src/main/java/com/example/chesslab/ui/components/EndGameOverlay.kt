package com.example.chesslab.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.data.GameOutcome
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private data class ConfettiParticle(
    val xFrac: Float,
    val startY: Float,
    val speed: Float,
    val drift: Float,
    val sizeDp: Float,
    val spin: Float,
    val colorIndex: Int
)

private data class OverlayStyle(
    val title: String,
    val subtitle: String,
    val accent: Color,
    val icon: ImageVector,
    val showConfetti: Boolean,
    val showNeutralRing: Boolean,
    val subduedDefeat: Boolean
)

@Composable
fun EndGameOverlay(
    visible: Boolean,
    termination: GameTermination?,
    whiteName: String,
    blackName: String,
    perspective: UserPerspective,
    reducedMotion: Boolean,
    resolvedOutcome: GameOutcome = GameOutcome.UNKNOWN,
    needsOutcomePrompt: Boolean = false,
    onSelectManualOutcome: (Boolean) -> Unit = {},
    onReviewGame: () -> Unit,
    onRestartExploration: () -> Unit,
    onReturnToHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current

    AnimatedVisibility(
        visible = visible && termination != null,
        enter = fadeIn(tween(if (reducedMotion) 1 else 220)) +
            scaleIn(initialScale = if (reducedMotion) 1f else 0.94f, animationSpec = tween(if (reducedMotion) 1 else 240)),
        exit = fadeOut(tween(if (reducedMotion) 1 else 160)) +
            scaleOut(targetScale = if (reducedMotion) 1f else 0.96f, animationSpec = tween(if (reducedMotion) 1 else 160)),
        modifier = modifier
    ) {
        val term = termination ?: return@AnimatedVisibility
        val style = rememberOverlayStyle(term, perspective, resolvedOutcome, needsOutcomePrompt, extras)

        val animProgress = remember(term, visible, reducedMotion) { Animatable(0f) }
        LaunchedEffect(term, visible, reducedMotion) {
            if (visible && !reducedMotion) {
                animProgress.snapTo(0f)
                animProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = if (style.showConfetti) 1800 else 900, easing = LinearEasing)
                )
            } else {
                animProgress.snapTo(1f)
            }
        }

        val particles = remember {
            val rng = Random(42)
            List(28) {
                ConfettiParticle(
                    xFrac = 0.08f + rng.nextFloat() * 0.84f,
                    startY = -0.08f - rng.nextFloat() * 0.25f,
                    speed = 0.72f + rng.nextFloat() * 0.55f,
                    drift = (rng.nextFloat() - 0.5f) * 0.14f,
                    sizeDp = 5f + rng.nextFloat() * 5f,
                    spin = (rng.nextFloat() - 0.5f) * 320f,
                    colorIndex = rng.nextInt(3)
                )
            }
        }
        val primaryColor = MaterialTheme.colorScheme.primary
        val confettiColors = remember(primaryColor, extras.branchAccent) {
            listOf(primaryColor, extras.branchAccent, Color(0xFFE8EEE9))
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (style.subduedDefeat) Color.Black.copy(alpha = 0.56f)
                    else Color.Black.copy(alpha = 0.44f)
                )
                .testTag("end_game_overlay"),
            contentAlignment = Alignment.Center
        ) {
            // Subtle tasteful confetti ONLY for winning celebrations (progress read strictly in draw phase)
            if (style.showConfetti && !reducedMotion) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val p = animProgress.value
                    if (p >= 0.99f) return@Canvas
                    val alpha = (1f - (p * p)).coerceIn(0f, 1f)
                    for (pt in particles) {
                        val cx = size.width * (pt.xFrac + sin(p * 6f + pt.drift * 20f) * pt.drift * 0.5f)
                        val cy = size.height * (pt.startY + p * pt.speed * 1.15f)
                        val sz = pt.sizeDp * density
                        rotate(degrees = pt.spin * p, pivot = Offset(cx, cy)) {
                            drawRect(
                                color = confettiColors[pt.colorIndex].copy(alpha = alpha * 0.85f),
                                topLeft = Offset(cx - sz / 2f, cy - sz / 3f),
                                size = Size(sz, sz * 0.62f)
                            )
                        }
                    }
                }
            }

            // Calm expanding neutral ring for draws (progress read strictly in draw phase)
            if (style.showNeutralRing && !reducedMotion) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val p = animProgress.value
                    if (p >= 0.98f) return@Canvas
                    val r = size.minDimension * (0.14f + p * 0.34f)
                    drawCircle(
                        color = style.accent.copy(alpha = (1f - p) * 0.45f),
                        radius = r,
                        style = Stroke(width = 3.dp.toPx())
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                border = BorderStroke(1.2.dp, style.accent.copy(alpha = 0.55f)),
                tonalElevation = 8.dp,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(style.accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = style.icon,
                            contentDescription = null,
                            tint = style.accent,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = style.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("end_game_title")
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = style.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Players + recorded result strip
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, extras.hairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "W: $whiteName",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "B: $blackName",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = style.accent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, style.accent.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = term.resultText,
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = style.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    if (needsOutcomePrompt && term is GameTermination.RecordedResult) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { onSelectManualOutcome(true) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = extras.wonAccent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("end_game_won_button")
                            ) {
                                Text("Won", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = { onSelectManualOutcome(false) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = extras.lostAccent,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("end_game_lost_button")
                            ) {
                                Text("Lost", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Button(
                        onClick = onReviewGame,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("end_game_review_button")
                    ) {
                        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Review Game")
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRestartExploration,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, extras.hairlineBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("end_game_restart_button")
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Restart", maxLines = 1)
                        }

                        TextButton(
                            onClick = onReturnToHistory,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("end_game_history_button")
                        ) {
                            Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Moves", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberOverlayStyle(
    term: GameTermination,
    perspective: UserPerspective,
    resolvedOutcome: GameOutcome,
    needsOutcomePrompt: Boolean,
    extras: com.example.ui.theme.ChessLabExtras
): OverlayStyle {
    val primary = MaterialTheme.colorScheme.primary
    val mutedNeutral = MaterialTheme.colorScheme.onSurfaceVariant

    fun localOutcome(winner: PieceColor): Int = when (perspective) {
        UserPerspective.SPECTATOR -> 0
        UserPerspective.WHITE -> if (winner == PieceColor.WHITE) 1 else -1
        UserPerspective.BLACK -> if (winner == PieceColor.BLACK) 1 else -1
    }

    return when (term) {
        is GameTermination.Checkmate -> {
            val outcome = localOutcome(term.winner)
            when (outcome) {
                1 -> OverlayStyle(
                    title = "YOU WIN",
                    subtitle = "Checkmate · ${term.winner.displayName} wins",
                    accent = primary,
                    icon = Icons.Outlined.EmojiEvents,
                    showConfetti = true,
                    showNeutralRing = false,
                    subduedDefeat = false
                )
                -1 -> OverlayStyle(
                    title = "YOU LOST",
                    subtitle = "Checkmate · ${term.winner.displayName} wins",
                    accent = extras.checkAccent,
                    icon = Icons.Outlined.Flag,
                    showConfetti = false,
                    showNeutralRing = false,
                    subduedDefeat = true
                )
                else -> OverlayStyle(
                    title = "CHECKMATE",
                    subtitle = "${term.winner.displayName} wins by checkmate",
                    accent = primary,
                    icon = Icons.Outlined.EmojiEvents,
                    showConfetti = true,
                    showNeutralRing = false,
                    subduedDefeat = false
                )
            }
        }
        is GameTermination.Timeout -> {
            val outcome = localOutcome(term.winner)
            OverlayStyle(
                title = when (outcome) {
                    1 -> "YOU WIN"
                    -1 -> "TIME OUT"
                    else -> "TIME OUT"
                },
                subtitle = "${term.winner.displayName} wins on time",
                accent = if (outcome == -1) extras.checkAccent else extras.branchAccent,
                icon = Icons.Outlined.TimerOff,
                showConfetti = outcome == 1,
                showNeutralRing = false,
                subduedDefeat = outcome == -1
            )
        }
        is GameTermination.Resignation -> {
            val outcome = localOutcome(term.winner)
            OverlayStyle(
                title = when (outcome) {
                    1 -> "YOU WIN"
                    -1 -> "RESIGNED"
                    else -> "RESIGNED"
                },
                subtitle = "${term.winner.displayName} wins by resignation",
                accent = if (outcome == -1) extras.checkAccent else primary,
                icon = Icons.Outlined.Flag,
                showConfetti = outcome == 1,
                showNeutralRing = false,
                subduedDefeat = outcome == -1
            )
        }
        is GameTermination.Abandonment -> {
            val outcome = localOutcome(term.winner)
            OverlayStyle(
                title = when (outcome) {
                    1 -> "YOU WIN"
                    else -> "GAME ABANDONED"
                },
                subtitle = "${term.winner.displayName} wins by abandonment",
                accent = if (outcome == -1) extras.checkAccent else extras.branchAccent,
                icon = Icons.Outlined.Flag,
                showConfetti = outcome == 1,
                showNeutralRing = false,
                subduedDefeat = outcome == -1
            )
        }
        GameTermination.Stalemate -> OverlayStyle(
            title = "DRAW",
            subtitle = "Stalemate — no legal moves remaining",
            accent = mutedNeutral,
            icon = Icons.Outlined.Balance,
            showConfetti = false,
            showNeutralRing = true,
            subduedDefeat = false
        )
        is GameTermination.Draw -> OverlayStyle(
            title = "DRAW",
            subtitle = term.reason.label,
            accent = mutedNeutral,
            icon = Icons.Outlined.Balance,
            showConfetti = false,
            showNeutralRing = true,
            subduedDefeat = false
        )
        is GameTermination.RecordedResult -> when {
            needsOutcomePrompt -> OverlayStyle(
                title = "You won or lost?",
                subtitle = "Result \"${term.resultToken}\" couldn't be resolved from previous games.",
                accent = extras.branchAccent,
                icon = Icons.Outlined.Info,
                showConfetti = false,
                showNeutralRing = false,
                subduedDefeat = false
            )
            resolvedOutcome == GameOutcome.WON -> OverlayStyle(
                title = "YOU WIN",
                subtitle = "Result ${term.resultToken} · ${term.reasonLabel}",
                accent = primary,
                icon = Icons.Outlined.EmojiEvents,
                showConfetti = true,
                showNeutralRing = false,
                subduedDefeat = false
            )
            resolvedOutcome == GameOutcome.LOST -> OverlayStyle(
                title = "YOU LOST",
                subtitle = "Result ${term.resultToken} · ${term.reasonLabel}",
                accent = extras.checkAccent,
                icon = Icons.Outlined.Flag,
                showConfetti = false,
                showNeutralRing = false,
                subduedDefeat = true
            )
            resolvedOutcome == GameOutcome.STALEMATE -> OverlayStyle(
                title = "DRAW",
                subtitle = "Result ${term.resultToken}",
                accent = mutedNeutral,
                icon = Icons.Outlined.Balance,
                showConfetti = false,
                showNeutralRing = true,
                subduedDefeat = false
            )
            else -> OverlayStyle(
                title = "Result: ${term.resultToken}",
                subtitle = term.reasonLabel,
                accent = mutedNeutral,
                icon = Icons.Outlined.Info,
                showConfetti = false,
                showNeutralRing = false,
                subduedDefeat = false
            )
        }
    }
}
