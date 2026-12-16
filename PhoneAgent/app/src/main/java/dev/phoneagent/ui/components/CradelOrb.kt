package dev.phoneagent.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.phoneagent.agent.VoicePhase
import dev.phoneagent.ui.theme.Cradel
import kotlin.math.min

/**
 * CRADEL mark: a quiet ember core, with circular voice waves while the
 * user is speaking or the assistant is listening.
 *
 * [level] is recognizer RMS (typically 0..10). Waves scale with it.
 */
@Composable
fun CradelOrb(
    modifier: Modifier = Modifier,
    size: Dp = 72.dp,
    phase: VoicePhase = VoicePhase.IDLE,
    level: Float = 0f,
) {
    val live = phase == VoicePhase.LISTENING || phase == VoicePhase.SPEAKING
    val spin by rememberInfiniteTransition(label = "orb-spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    val pulse by rememberInfiniteTransition(label = "orb-pulse").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (live) 900 else 2200, easing = FastOutSlowInEasing),
            RepeatMode.Restart,
        ),
        label = "pulse",
    )
    val wave2 by rememberInfiniteTransition(label = "orb-w2").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (live) 900 else 2200, easing = FastOutSlowInEasing, delayMillis = 280),
            RepeatMode.Restart,
        ),
        label = "w2",
    )
    val wave3 by rememberInfiniteTransition(label = "orb-w3").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (live) 900 else 2200, easing = FastOutSlowInEasing, delayMillis = 560),
            RepeatMode.Restart,
        ),
        label = "w3",
    )
    val amp = ((level / 10f).coerceIn(0f, 1f) * 0.55f) + if (live) 0.35f else 0.08f

    Canvas(modifier.size(size)) {
        val c = center
        val unit = min(this.size.width, this.size.height)
        val core = unit * 0.16f
        val rings = listOf(pulse, wave2, wave3)
        rings.forEach { t ->
            val radius = core * (1.35f + t * (1.15f + amp))
            val alpha = ((1f - t) * (if (live) 0.58f else 0.12f) * (0.7f + amp)).coerceIn(0f, 0.7f)
            drawCircle(
                color = (if (phase == VoicePhase.SPEAKING) Cradel.Gold else Cradel.Amber)
                    .copy(alpha = alpha),
                radius = radius,
                center = c,
                style = Stroke(width = (unit * (0.014f + (1f - t) * 0.012f)).coerceAtLeast(1.5f)),
            )
        }
        drawCircle(
            Brush.radialGradient(
                listOf(
                    Color(0xFFFFF3D6).copy(alpha = 0.95f),
                    Cradel.Amber,
                    Cradel.AmberDim,
                    Color(0xFF1A1208),
                ),
                center = Offset(c.x - core * 0.25f, c.y - core * 0.28f),
                radius = core * 1.35f,
            ),
            radius = core,
            center = c,
        )
        drawCircle(
            color = Cradel.Gold.copy(alpha = 0.35f),
            radius = core * 1.06f,
            center = c,
            style = Stroke(width = unit * 0.012f),
        )
        val tickR = core * 1.28f
        val start = Math.toRadians(spin.toDouble())
        drawCircle(
            color = Cradel.Amber.copy(alpha = 0.45f),
            radius = 2.2f,
            center = Offset(
                c.x + kotlin.math.cos(start).toFloat() * tickR,
                c.y + kotlin.math.sin(start).toFloat() * tickR,
            ),
        )
        if (phase == VoicePhase.THINKING) {
            drawCircle(
                color = Cradel.Gold.copy(alpha = 0.25f + pulse * 0.25f),
                radius = core * 1.45f,
                center = c,
                style = Stroke(width = 2f),
            )
        }
    }
}
