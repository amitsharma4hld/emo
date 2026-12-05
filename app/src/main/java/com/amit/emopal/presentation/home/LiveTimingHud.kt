package com.amit.emopal.presentation.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amit.emopal.data.ai.LiveHud
import java.util.Locale

/**
 * Debug builds only: the Gemini Live proof numbers, live on screen, for the noise test and the
 * demo's barge-in moment. Latency is driver's speech end → EMO's first sound; "cut" is driver
 * talking over EMO → EMO silent. Green under a second, amber under 1.5 s, red above.
 */
@Composable
fun LiveTimingHud(hud: LiveHud, modifier: Modifier = Modifier) {
    Column(
        modifier
            .padding(top = 36.dp, start = 8.dp)
            .background(Color(0xB0000000), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        line("LIVE ${hud.model} · ${hud.route}${if (hud.echoCancelling) " · AEC" else " · gated"}", Color(0xFFB0BEC5))
        line("reply  ${ms(hud.lastLatencyMs)}  p50 ${ms(hud.p50LatencyMs)}  p90 ${ms(hud.p90LatencyMs)}", colorFor(hud.p90LatencyMs ?: hud.lastLatencyMs))
        line("cut    ${ms(hud.lastInterruptMs)}  ×${hud.interruptions}  false ${hud.falseInterruptions}", colorFor(hud.lastInterruptMs))
        line(
            "turns ${hud.turns}  tools ${hud.toolCalls - hud.toolFailures}/${hud.toolCalls}  " +
                String.format(Locale.US, "$%.4f", hud.estCostUsd),
            Color(0xFFB0BEC5)
        )
    }
}

@Composable
private fun line(text: String, color: Color) =
    Text(text, color = color, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 13.sp)

private fun ms(value: Long?) = value?.let { "${it}ms" } ?: "—"

private fun colorFor(value: Long?) = when {
    value == null -> Color(0xFFB0BEC5)
    value < 1_000 -> Color(0xFF81C784)
    value < 1_500 -> Color(0xFFFFD54F)
    else -> Color(0xFFE57373)
}
