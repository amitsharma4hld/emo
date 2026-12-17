package com.amit.emopal.presentation.usage

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import com.amit.emopal.presentation.components.EmoCard
import com.amit.emopal.presentation.components.EmoChip
import com.amit.emopal.presentation.components.EmoTopBar
import com.amit.emopal.presentation.theme.Mono
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.domain.usage.DayCost
import com.amit.emopal.domain.usage.UsagePeriod
import com.amit.emopal.domain.usage.UsageSession
import com.amit.emopal.domain.usage.UsageSummary
import com.amit.emopal.presentation.theme.Glow
import com.amit.emopal.presentation.theme.Ink
import com.amit.emopal.presentation.theme.InkMuted
import com.amit.emopal.presentation.theme.ShellElevated
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Gemini is priced in dollars; Google's own bill converted at ₹92.4 in December 2026. */
private const val INR_PER_USD = 92.0

private fun rupees(usd: Double): String {
    val r = usd * INR_PER_USD
    return when {
        r == 0.0 -> "₹0"
        r < 10 -> "₹%.2f".format(Locale.US, r)
        r < 1000 -> "₹%.1f".format(Locale.US, r)
        else -> "₹%,.0f".format(Locale.US, r)
    }
}

private fun dollars(usd: Double): String = if (usd < 1) "$%.4f".format(Locale.US, usd) else "$%.2f".format(Locale.US, usd)

private fun minutes(m: Double): String = when {
    m < 1 -> "${(m * 60).toInt()} s"
    m < 90 -> "%.0f min".format(Locale.US, m)
    else -> "%.1f h".format(Locale.US, m / 60)
}

@Composable
fun UsageRoute(viewModel: UsageViewModel = hiltViewModel(), onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    UsageScreen(state = state, onSelect = viewModel::select, onBack = onBack)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UsageScreen(state: UsageUiState, onSelect: (UsagePeriod) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EmoTopBar(title = "Usage & cost", onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in UsagePeriod.entries) {
                    EmoChip(p.label, selected = p == state.period, onClick = { onSelect(p) })
                }
            }
            Spacer(Modifier.height(16.dp))

            val s = state.summary
            when {
                s == null -> Text("Loading…", color = InkMuted)
                !state.hasAnyData -> Text(
                    "No voice conversations yet. Say \"Hey EMO\" and the cost of each conversation shows up here.",
                    style = MaterialTheme.typography.bodyMedium, color = InkMuted
                )
                else -> UsageContent(s)
            }
        }
    }
}

@Composable
private fun UsageContent(s: UsageSummary) {
    // Hero: the one number someone opening this page wants.
    EmoCard(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f), border = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), contentPadding = PaddingValues(20.dp)) {
        Text("Spent on voice conversations · ${s.period.label.lowercase()}", style = MaterialTheme.typography.bodySmall, color = InkMuted)
        Text(rupees(s.costUsd), fontSize = 44.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Text(
            "${dollars(s.costUsd)} · ${s.sessions} conversation${if (s.sessions == 1) "" else "s"} · " +
                "${minutes(s.talkMinutes)} · ${s.turns} replies · ${s.toolCalls} actions",
            style = MaterialTheme.typography.bodySmall, color = InkMuted
        )
    }
    Spacer(Modifier.height(12.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("Per conversation", s.avgPerSessionUsd, Modifier.weight(1f))
        StatTile("Per hour of talk", s.perTalkHourUsd, Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("Per driver shift", s.perShiftUsd, Modifier.weight(1f),
            note = "${UsageSummary.TALK_MINUTES_PER_SHIFT.toInt()} min of talk")
        StatTile("Per month", s.perMonthUsd, Modifier.weight(1f),
            note = "${UsageSummary.SHIFTS_PER_MONTH} shifts")
    }

    Spacer(Modifier.height(24.dp))
    Section("Last 7 days")
    EmoCard { DailyBars(s.lastDays) }

    Spacer(Modifier.height(24.dp))
    Section("Where it goes")
    val total = s.breakdown.sumOf { it.second }
    EmoCard {
    for ((part, usd) in s.breakdown) {
        val share = if (total > 0) usd / total else 0.0
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(part.label, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Text("${rupees(usd)} · ${(share * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = Ink)
            }
            Spacer(Modifier.height(4.dp))
            ShareBar(share.toFloat())
            Text(part.detail, style = MaterialTheme.typography.bodySmall, color = InkMuted, modifier = Modifier.padding(top = 2.dp))
        }
    }
    }

    if (s.recent.isNotEmpty()) {
        Spacer(Modifier.height(24.dp))
        Section("Recent conversations")
        EmoCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            for (session in s.recent) SessionRow(session)
        }
    }

    Spacer(Modifier.height(24.dp))
    Text(
        "Estimated from the token counts Gemini reports for each conversation, at Gemini Live list " +
            "prices (per 1M tokens: voice in \$3, voice out \$12, text in \$0.75, text out \$4.50), " +
            "₹${INR_PER_USD.toInt()} to the dollar. Per shift and per month use your average cost " +
            "per minute of talk across all conversations. Not included: Google Maps lookups, the " +
            "Cloud Run relay, and the text-only fallback when Live is unavailable.",
        style = MaterialTheme.typography.bodySmall, color = InkMuted
    )
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun Section(title: String) {
    Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
private fun StatTile(label: String, usd: Double?, modifier: Modifier = Modifier, note: String? = null) {
    Column(
        modifier
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
            .padding(14.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = InkMuted)
        Text(usd?.let(::rupees) ?: "—", fontSize = 22.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(listOfNotNull(usd?.let(::dollars), note).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = InkMuted)
    }
}

@Composable
private fun ShareBar(share: Float) {
    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(ShellElevated, cornerRadius = r)
        if (share > 0f) drawRoundRect(Glow, size = Size(size.width * share.coerceIn(0.02f, 1f), size.height), cornerRadius = r)
    }
}

/** One series, one hue; tap a day for its numbers (today is selected to start). */
@Composable
private fun DailyBars(days: List<DayCost>) {
    var selected by remember(days) { mutableStateOf(days.lastIndex) }
    val day = days.getOrNull(selected)
    val dayName = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
    val max = days.maxOfOrNull { it.costUsd }?.takeIf { it > 0 } ?: 1.0

    Text(
        day?.let { "${dayName.format(it.date)} · ${rupees(it.costUsd)} · ${it.sessions} conversation${if (it.sessions == 1) "" else "s"}" } ?: "",
        style = MaterialTheme.typography.bodyMedium, color = Ink
    )
    Text("Highest day ${rupees(max.takeIf { days.any { d -> d.costUsd > 0 } } ?: 0.0)}", style = MaterialTheme.typography.labelSmall, color = InkMuted)
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .height(120.dp)
            .semantics {
                contentDescription = days.joinToString("; ") { "${dayName.format(it.date)}: ${rupees(it.costUsd)}" }
            }
            .pointerInput(days) {
                detectTapGestures { pos ->
                    val slot = size.width / days.size.toFloat()
                    selected = (pos.x / slot).toInt().coerceIn(0, days.lastIndex)
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val slot = size.width / days.size
            val barWidth = slot * 0.56f
            val radius = 4.dp.toPx()
            // Recessive baseline only; the selected day's value is in the text above.
            drawLine(InkMuted.copy(alpha = 0.35f), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            days.forEachIndexed { i, d ->
                val h = (d.costUsd / max * (size.height - 4.dp.toPx())).toFloat()
                if (h <= 0f) return@forEachIndexed
                val left = i * slot + (slot - barWidth) / 2
                val top = size.height - h.coerceAtLeast(2.dp.toPx())
                // Rounded at the data end, square on the baseline.
                val path = Path().apply {
                    val r = minOf(radius, barWidth / 2, size.height - top)
                    moveTo(left, size.height)
                    lineTo(left, top + r)
                    quadraticBezierTo(left, top, left + r, top)
                    lineTo(left + barWidth - r, top)
                    quadraticBezierTo(left + barWidth, top, left + barWidth, top + r)
                    lineTo(left + barWidth, size.height)
                    close()
                }
                drawPath(path, if (i == selected) Glow else Glow.copy(alpha = 0.55f))
                if (i == selected) drawPath(path, Ink.copy(alpha = 0.6f), style = Stroke(1.dp.toPx()))
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        val short = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
        val today = LocalDate.now()
        days.forEachIndexed { i, d ->
            Text(
                if (d.date == today) "Today" else short.format(d.date),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                color = if (i == selected) Ink else InkMuted
            )
        }
    }
}

@Composable
private fun SessionRow(s: UsageSession) {
    val time = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.getDefault())
        .format(Instant.ofEpochMilli(s.startedAtMs).atZone(ZoneId.systemDefault()))
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(time, style = MaterialTheme.typography.bodyMedium, color = Ink)
            Text(
                "${minutes(s.durationS / 60)} · ${s.turns} replies · ${s.toolCalls} actions",
                style = MaterialTheme.typography.bodySmall, color = InkMuted
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(rupees(s.costUsd), style = MaterialTheme.typography.bodyLarge, fontFamily = Mono, color = Ink)
    }
}
