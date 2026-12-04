package com.amit.emopal.core

import android.content.res.Configuration

/**
 * A folded Flip's cover screen is ~2.6cm square. Two very different decisions key off the exact
 * same signal — which layout to draw (see `MainActivity`) and which physical camera can see
 * anything at all (see `MediaPipeCabinPerception`: the front/inner lens faces the closed display,
 * not the world, while folded) — so the threshold lives in one place rather than two copies that
 * could quietly drift apart.
 */
fun Configuration.isCoverScreen(): Boolean = minOf(screenWidthDp, screenHeightDp) < 300
