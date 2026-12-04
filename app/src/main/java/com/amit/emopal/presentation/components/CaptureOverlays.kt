package com.amit.emopal.presentation.components

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp

/**
 * The 3-2-1 EMO counts down out loud before [com.amit.emopal.data.capture.CameraXCaptureController]
 * fires the shutter — this is the on-screen half, so nobody's mid-blink when the sound goes off.
 * A fresh number should read as a fresh beat, not a crossfade, hence keying the fade-in on [count]
 * itself rather than animating a continuous value across it.
 */
@Composable
fun PhotoCountdownOverlay(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
    ) {
        // Keying on count remounts this subtree for every digit — without it, `visible` and the
        // animatable are remembered once for the whole 3-2-1 and only "3" ever fades in.
        key(count) {
            var visible by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { visible = true }
            // animateFloatAsState snaps to its target on the frame it's first composed rather than
            // animating from zero, so the fade itself has to come from a state flip after mount,
            // not from the animation spec alone.
            val alpha by animateFloatAsState(
                targetValue = if (visible) 1f else 0f,
                animationSpec = tween(150),
                label = "countdownAlpha"
            )
            Text(
                text = count.toString(),
                fontSize = 96.sp,
                color = Color.White,
                modifier = Modifier.graphicsLayer { this.alpha = alpha }
            )
        }
    }
}
