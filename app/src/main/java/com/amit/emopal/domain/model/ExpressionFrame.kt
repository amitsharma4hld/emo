package com.amit.emopal.domain.model

/** Which eye, if either, sits fully closed this frame — the one asymmetry a wink needs; every
 *  other expression leaves both eyes mirrored, as [com.amit.emopal.domain.service.FaceExpression]
 *  always has. */
enum class ClosedEye { NONE, LEFT, RIGHT }

/** One target the face eases toward while a [Reaction] plays, in the same six numbers
 *  [com.amit.emopal.domain.service.FaceExpression] uses for mood. */
data class ExpressionFrame(
    val eyeOpenness: Float = 1f,
    val eyeCurve: Float = 0f,
    val eyeTilt: Float = 0f,
    val mouthOpen: Float = 0f,
    val mouthCurve: Float = 0f,
    val tongue: Float = 0f,
    /** 0 = dry, 1 = tears streaming from both eyes. */
    val tears: Float = 0f,
    val closedEye: ClosedEye = ClosedEye.NONE,
    val holdMs: Long = 260L
)

/**
 * The short, scripted face animation each [Reaction] plays — a handful of keyframes eased into
 * one after another, the same language the real EMO device's face runs on: no sprite sheet, no
 * emoji overlay, just eyes and a mouth moving. [com.amit.emopal.presentation.components.EmoFace]
 * steps through these and falls back to the ambient mood expression once the last one holds out.
 */
fun Reaction.poseFrames(): List<ExpressionFrame> = when (this) {
    Reaction.GIGGLE -> listOf( // happy / laugh
        ExpressionFrame(eyeCurve = 1f, mouthOpen = 0.55f, mouthCurve = 1f, holdMs = 220),
        ExpressionFrame(eyeCurve = 1f, mouthOpen = 0.2f, mouthCurve = 0.8f, holdMs = 200),
        ExpressionFrame(eyeCurve = 1f, mouthOpen = 0.55f, mouthCurve = 1f, holdMs = 220),
        ExpressionFrame(eyeCurve = 1f, mouthOpen = 0.15f, mouthCurve = 0.9f, holdMs = 260)
    )
    Reaction.WINK -> listOf(
        ExpressionFrame(eyeCurve = 0.4f, mouthCurve = 0.6f, closedEye = ClosedEye.RIGHT, holdMs = 420),
        ExpressionFrame(eyeCurve = 0.3f, mouthCurve = 0.5f, holdMs = 320)
    )
    Reaction.SILLY -> listOf( // tongue out
        ExpressionFrame(eyeCurve = 0.6f, eyeTilt = 6f, mouthOpen = 0.5f, tongue = 1f, holdMs = 850),
        ExpressionFrame(eyeCurve = 0.3f, mouthOpen = 0.1f, tongue = 0f, holdMs = 260)
    )
    Reaction.SPARKLE -> listOf( // surprised
        ExpressionFrame(eyeOpenness = 1f, mouthOpen = 0.9f, holdMs = 320),
        ExpressionFrame(eyeOpenness = 0.9f, mouthOpen = 0.4f, holdMs = 280)
    )
    Reaction.YAWN -> listOf( // sleepy
        ExpressionFrame(eyeOpenness = 0.5f, mouthOpen = 0.15f, holdMs = 260),
        ExpressionFrame(eyeOpenness = 0.12f, mouthOpen = 0.7f, mouthCurve = -0.1f, holdMs = 560),
        ExpressionFrame(eyeOpenness = 0.35f, mouthOpen = 0.1f, holdMs = 340)
    )
    Reaction.SAD -> listOf(
        ExpressionFrame(eyeOpenness = 0.55f, eyeCurve = -0.6f, mouthCurve = -0.7f, holdMs = 900)
    )
    Reaction.CRY -> listOf( // lip wobbles, eyes squeeze, tears roll
        ExpressionFrame(eyeOpenness = 0.6f, eyeCurve = -0.5f, mouthCurve = -0.6f, tears = 0.5f, holdMs = 500),
        ExpressionFrame(eyeOpenness = 0.35f, eyeCurve = -0.8f, mouthOpen = 0.25f, mouthCurve = -0.9f, tears = 1f, holdMs = 700),
        ExpressionFrame(eyeOpenness = 0.45f, eyeCurve = -0.7f, mouthOpen = 0.1f, mouthCurve = -0.8f, tears = 1f, holdMs = 700),
        ExpressionFrame(eyeOpenness = 0.35f, eyeCurve = -0.8f, mouthOpen = 0.25f, mouthCurve = -0.9f, tears = 1f, holdMs = 700),
        ExpressionFrame(eyeOpenness = 0.55f, eyeCurve = -0.6f, mouthCurve = -0.7f, tears = 0.4f, holdMs = 600)
    )
    Reaction.HEART -> listOf( // love / kiss
        ExpressionFrame(eyeCurve = 1f, mouthOpen = 0.15f, mouthCurve = 0.8f, holdMs = 700)
    )
    Reaction.GRUMPY -> listOf( // angry
        ExpressionFrame(eyeOpenness = 0.7f, eyeCurve = -0.5f, eyeTilt = -10f, mouthOpen = 0.15f, mouthCurve = -0.6f, holdMs = 700)
    )
    Reaction.WAKE_UP -> listOf( // excited
        ExpressionFrame(eyeCurve = 0.7f, mouthOpen = 0.6f, mouthCurve = 1f, holdMs = 200),
        ExpressionFrame(eyeCurve = 0.7f, mouthOpen = 0.3f, mouthCurve = 1f, holdMs = 200),
        ExpressionFrame(eyeCurve = 0.7f, mouthOpen = 0.6f, mouthCurve = 1f, holdMs = 240)
    )
    Reaction.SNEEZE -> listOf(
        ExpressionFrame(eyeOpenness = 0.12f, mouthOpen = 0.1f, holdMs = 260), // building up
        ExpressionFrame(eyeOpenness = 0.05f, mouthOpen = 0.15f, holdMs = 180),
        ExpressionFrame(eyeOpenness = 0f, mouthOpen = 1f, tongue = 0.3f, holdMs = 160), // achoo
        ExpressionFrame(eyeOpenness = 0.3f, mouthOpen = 0.2f, holdMs = 300) // dazed recovery
    )
    Reaction.MUNCH -> listOf(
        ExpressionFrame(eyeOpenness = 0.8f, mouthOpen = 0.8f, holdMs = 180),
        ExpressionFrame(eyeOpenness = 1f, mouthOpen = 0.1f, holdMs = 180)
    )
}
