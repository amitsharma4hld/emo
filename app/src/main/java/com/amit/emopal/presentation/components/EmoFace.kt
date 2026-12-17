package com.amit.emopal.presentation.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amit.emopal.domain.model.ClosedEye
import com.amit.emopal.domain.model.ExpressionFrame
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.model.poseFrames
import com.amit.emopal.domain.service.FaceExpression
import com.amit.emopal.presentation.home.ReactionEvent
import com.amit.emopal.presentation.theme.Amber
import com.amit.emopal.presentation.theme.Blush
import com.amit.emopal.presentation.theme.Glow
import com.amit.emopal.presentation.theme.GlowDim
import com.amit.emopal.presentation.theme.Visor
import kotlin.random.Random

/**
 * The face. Everything is Canvas geometry driven by [FaceExpression], so a mood, a mirrored
 * tongue, and a mouth moving in time with speech are all the same three or four floats being
 * animated — no sprite sheets, no frame popping between states.
 *
 * `expression.intensity` is the drive-mode dimmer. At MINIMAL the glow drops and motion is scaled
 * to 15%, because an expressive character on a dashboard at speed is competing with the road for
 * the driver's eyes and must lose that competition on purpose.
 */
@Composable
fun EmoFace(
    expression: FaceExpression,
    mood: Mood,
    reaction: ReactionEvent?,
    speakingAmplitude: Float = 0f,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val motion = expression.intensity.motionScale
    val glowAlpha = expression.intensity.glowAlpha

    // A Reaction plays as a short, scripted sequence of face targets that override the mood
    // expression frame by frame, then hands back to it — the same live-animation language the
    // real EMO device's face runs on, no emoji, no sprite sheet.
    var pose by remember { mutableStateOf<ExpressionFrame?>(null) }
    var lastClosedEye by remember { mutableStateOf(ClosedEye.NONE) }
    LaunchedEffect(reaction?.id) {
        val frames = reaction?.reaction?.poseFrames() ?: return@LaunchedEffect
        for (frame in frames) {
            pose = frame
            if (frame.closedEye != ClosedEye.NONE) lastClosedEye = frame.closedEye
            kotlinx.coroutines.delay(frame.holdMs)
        }
        pose = null
    }
    val active = pose

    val openness by animateFloatAsState(active?.eyeOpenness ?: expression.eyeOpenness, tween(280, easing = FastOutSlowInEasing), label = "openness")
    val curve by animateFloatAsState(active?.eyeCurve ?: expression.eyeCurve, tween(280), label = "curve")
    val tilt by animateFloatAsState(active?.eyeTilt ?: expression.eyeTilt, tween(280), label = "tilt")
    val mouthOpen by animateFloatAsState(
        maxOf(active?.mouthOpen ?: expression.mouthOpen, speakingAmplitude * 0.8f),
        tween(90), label = "mouth"
    )
    val mouthCurve by animateFloatAsState(active?.mouthCurve ?: expression.mouthCurve, tween(280), label = "mouthCurve")
    val tongue by animateFloatAsState(
        active?.tongue ?: expression.tongue,
        tween(480, easing = FastOutSlowInEasing), label = "tongue"
    )
    val tears by animateFloatAsState(active?.tears ?: 0f, tween(400), label = "tears")
    val closedEyeAmount by animateFloatAsState(
        if ((active?.closedEye ?: ClosedEye.NONE) != ClosedEye.NONE) 1f else 0f,
        tween(140), label = "closedEye"
    )

    // The idle bob is the "breathing" of the face — its tempo is the cheapest mood cue there
    // is. EXCITED bounces, SLEEPY/ASLEEP barely sways, everything else sits in between.
    val tempo = mood.idleTempo()
    val idle = rememberInfiniteTransitionSafe()
    // Tears loop on their own clock so each drop keeps rolling for as long as the cry holds.
    val tearFall by idle.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_100)),
        label = "tearFall"
    )
    val bob by idle.animateFloat(
        initialValue = -4f * motion * tempo.amplitude,
        targetValue = 4f * motion * tempo.amplitude,
        animationSpec = infiniteRepeatable(tween(tempo.periodMs, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "bob"
    )

    // Blink cadence per mood: a metronome blink is the fastest way to look mechanical, so it's
    // randomised; ASLEEP doesn't blink at all (the eyes are already closed) and SLEEPY does the
    // long, slow, heavy-lidded blink of someone fighting it.
    val blink = remember { Animatable(1f) }
    LaunchedEffect(mood) {
        blink.snapTo(1f)
        if (mood == Mood.ASLEEP) return@LaunchedEffect
        val cadence = mood.blinkCadence()
        while (true) {
            kotlinx.coroutines.delay(Random.nextLong(cadence.minGapMs, cadence.maxGapMs))
            blink.animateTo(0.06f, tween(cadence.closeMs))
            blink.animateTo(1f, tween(cadence.openMs))
        }
    }

    val bounce = remember { Animatable(1f) }
    LaunchedEffect(reaction?.id) {
        if (reaction == null) return@LaunchedEffect
        bounce.animateTo(1f + 0.12f * motion, tween(140))
        bounce.animateTo(1f, tween(260))
    }

    Box(
        modifier = modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .aspectRatio(1.35f)
            .clip(RoundedCornerShape(36.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            )
            .semantics { contentDescription = "Your pet looks ${mood.name.lowercase()}." }
    ) {
        Canvas(Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1.35f)) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Visor.copy(alpha = 0.98f), Color.Black),
                    center = center,
                    radius = size.maxDimension * 0.75f
                )
            )

            val color = glowFor(mood).copy(alpha = glowAlpha)
            val eyeWidth = size.minDimension * 0.24f
            val eyeHeight = eyeWidth * 1.15f
            val gap = size.minDimension * 0.20f
            // 0.22 (rather than the eyes sitting near dead-center) is what leaves the mouth and a
            // fully-extended tongue room to sit below without overflowing the canvas bottom edge
            // — see the drawTongue/drawMouth offsets below, sized against this same anchor so the
            // whole face (eyes through tongue tip) lands centered in the visible frame.
            val eyeY = center.y - size.minDimension * 0.22f
            val leftClosing = if (lastClosedEye == ClosedEye.LEFT) closedEyeAmount else 0f
            val rightClosing = if (lastClosedEye == ClosedEye.RIGHT) closedEyeAmount else 0f

            translate(top = bob) {
                scale(bounce.value, pivot = center) {
                    val left = Offset(center.x - (eyeWidth + gap) / 2f, eyeY)
                    val right = Offset(center.x + (eyeWidth + gap) / 2f, eyeY)
                    drawEye(left, eyeWidth, eyeHeight, openness * blink.value * (1f - leftClosing), curve, tilt, color)
                    drawEye(right, eyeWidth, eyeHeight, openness * blink.value * (1f - rightClosing), curve, -tilt, color)

                    if (mouthOpen > 0.02f || mouthCurve != 0f) {
                        drawMouth(
                            center = Offset(center.x, eyeY + eyeHeight * 1.3f),
                            width = eyeWidth * 1.3f,
                            open = mouthOpen,
                            curve = mouthCurve,
                            color = color
                        )
                    }
                    if (tears > 0.02f) {
                        val tearColor = TearBlue.copy(alpha = glowAlpha * tears)
                        // Outer half of each eye, so the drops roll down the cheeks, clear of the mouth.
                        for ((eye, side) in listOf(left to -1f, right to 1f)) {
                            drawTears(
                                start = Offset(eye.x + side * eyeWidth * 0.3f, eyeY + eyeHeight * 0.35f),
                                fallDistance = eyeHeight * 1.25f,
                                size = eyeWidth * 0.16f,
                                progress = tearFall,
                                amount = tears,
                                color = tearColor
                            )
                        }
                    }
                    if (tongue > 0.05f) {
                        drawTongue(
                            center = Offset(center.x, eyeY + eyeHeight * 1.3f + eyeWidth * 0.22f),
                            width = eyeWidth * 0.6f,
                            extension = tongue
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawEye(
    center: Offset,
    width: Float,
    height: Float,
    openness: Float,
    curve: Float,
    tiltDegrees: Float,
    color: Color
) {
    val open = openness.coerceIn(0.04f, 1f)
    val h = height * open
    val stroke = width * 0.34f

    rotate(tiltDegrees, center) {
        if (curve > 0.05f) {
            val path = Path().apply {
                moveTo(center.x - width / 2f, center.y + height * 0.18f)
                quadraticBezierTo(center.x, center.y - height * 0.55f * curve, center.x + width / 2f, center.y + height * 0.18f)
            }
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        } else {
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - width / 2f, center.y - h / 2f),
                size = Size(width, h),
                cornerRadius = CornerRadius(width * 0.42f)
            )
            drawRoundRect(
                color = color.copy(alpha = color.alpha * 0.18f),
                topLeft = Offset(center.x - width * 0.62f, center.y - h * 0.62f),
                size = Size(width * 1.24f, h * 1.24f),
                cornerRadius = CornerRadius(width * 0.52f)
            )
            // Sad/grumpy droop: the visor itself lowers over the eye like a hooded lid, so it
            // reads without teaching the renderer a whole new eye shape.
            if (curve < -0.05f) {
                val droop = (-curve).coerceIn(0f, 1f)
                drawRoundRect(
                    color = Visor,
                    topLeft = Offset(center.x - width * 0.6f, center.y - h * 0.62f),
                    size = Size(width * 1.2f, h * 0.9f * droop),
                    cornerRadius = CornerRadius(width * 0.3f)
                )
            }
        }
    }
}

/**
 * The mouth is one bezier whose control point carries both the smile and the speech. Driving it
 * from audio amplitude is what makes speech read as the *pet* talking rather than a voice playing
 * near a picture.
 */
private fun DrawScope.drawMouth(
    center: Offset,
    width: Float,
    open: Float,
    curve: Float,
    color: Color
) {
    val stroke = width * 0.16f
    val drop = width * 0.45f * curve
    val gap = width * 0.55f * open

    val path = Path().apply {
        moveTo(center.x - width / 2f, center.y)
        quadraticBezierTo(center.x, center.y + drop + gap, center.x + width / 2f, center.y)
    }
    drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
}

private fun DrawScope.drawTongue(center: Offset, width: Float, extension: Float) {
    // 1.15x width (against the 1.3x mouth gap above) is as long as this can go before a fully
    // extended tongue starts crowding the canvas edge — checked against the eyeY/mouth offsets
    // above, which is what keeps it from being clipped by the face's rounded-corner bounds.
    drawRoundRect(
        color = Blush.copy(alpha = 0.9f),
        topLeft = Offset(center.x - width / 2f, center.y),
        size = Size(width,      width * 1.15f * extension),
        cornerRadius = CornerRadius(width * 0.5f)
    )
}

private val TearBlue = Color(0xFF7FD3FF)

/**
 * Two drops per eye, half a cycle apart, rolling from the lower lid down the cheek and fading
 * as they fall. Each is a circle with a pointed top — the shape everyone reads as a tear.
 */
private fun DrawScope.drawTears(
    start: Offset,
    fallDistance: Float,
    size: Float,
    progress: Float,
    amount: Float,
    color: Color
) {
    for (phase in floatArrayOf(0f, 0.5f)) {
        val p = (progress + phase) % 1f
        val alpha = (1f - p) * color.alpha
        if (alpha <= 0.01f) continue
        val c = Offset(start.x, start.y + fallDistance * p)
        val r = size * (0.7f + 0.3f * amount)
        val drop = Path().apply {
            moveTo(c.x, c.y - r * 2.1f)
            quadraticBezierTo(c.x + r * 0.95f, c.y - r * 0.6f, c.x + r, c.y)
            quadraticBezierTo(c.x + r, c.y + r, c.x, c.y + r)
            quadraticBezierTo(c.x - r, c.y + r, c.x - r, c.y)
            quadraticBezierTo(c.x - r * 0.95f, c.y - r * 0.6f, c.x, c.y - r * 2.1f)
            close()
        }
        drawPath(drop, color.copy(alpha = alpha))
    }
}

/**
 * The face is the only light in the UI, so its colour is the mood at a glance: warm blush for the
 * affectionate moods, the signature cyan for everything neutral-to-happy, amber for the prickly
 * ones, and the dimmed teal for anything low-energy or eyes-down.
 */
private fun glowFor(mood: Mood): Color = when (mood) {
    Mood.DELIGHTED, Mood.SHY, Mood.PROUD -> Blush
    Mood.CONTENT, Mood.EXCITED, Mood.CURIOUS, Mood.PLAYFUL, Mood.SURPRISED -> Glow
    Mood.ANNOYED, Mood.CONFUSED -> Amber
    Mood.CONCERNED, Mood.FOCUSED, Mood.BORED, Mood.SLEEPY, Mood.ASLEEP -> GlowDim
}

private data class IdleTempo(val periodMs: Int, val amplitude: Float)

private fun Mood.idleTempo(): IdleTempo = when (this) {
    Mood.EXCITED, Mood.PLAYFUL -> IdleTempo(1_300, 1.3f)
    Mood.SURPRISED -> IdleTempo(1_800, 0.6f)
    Mood.FOCUSED, Mood.CONCERNED -> IdleTempo(3_200, 0.6f)
    Mood.BORED -> IdleTempo(3_600, 0.8f)
    Mood.SLEEPY -> IdleTempo(4_200, 0.7f)
    Mood.ASLEEP -> IdleTempo(5_000, 0.5f)
    else -> IdleTempo(2_600, 1f)
}

private data class BlinkCadence(val minGapMs: Long, val maxGapMs: Long, val closeMs: Int, val openMs: Int)

private fun Mood.blinkCadence(): BlinkCadence = when (this) {
    Mood.SLEEPY -> BlinkCadence(1_400, 3_000, 260, 420)
    Mood.BORED -> BlinkCadence(1_800, 4_000, 140, 220)
    Mood.EXCITED, Mood.SURPRISED, Mood.CURIOUS -> BlinkCadence(1_600, 4_200, 70, 110)
    Mood.FOCUSED -> BlinkCadence(3_000, 7_000, 90, 130)
    else -> BlinkCadence(2_200, 6_200, 90, 130)
}

@Composable
private fun rememberInfiniteTransitionSafe() =
    androidx.compose.animation.core.rememberInfiniteTransition(label = "idle")
