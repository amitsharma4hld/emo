package com.amit.emopal.domain.usage

import com.amit.emopal.domain.metrics.LivePrices
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One Gemini Live conversation, as the Usage page needs it. */
data class UsageSession(
    val id: String,
    val startedAtMs: Long,
    val model: String,
    val durationS: Double,
    val turns: Int,
    val inputAudioTokens: Long,
    val outputAudioTokens: Long,
    val inputTextTokens: Long,
    val outputTextTokens: Long,
    val toolCalls: Int,
    val costUsd: Double
)

enum class UsagePeriod(val label: String, val days: Long?) {
    TODAY("Today", 1), WEEK("7 days", 7), MONTH("30 days", 30), ALL("All time", null)
}

/** Where the money goes, by what Gemini charges for. */
enum class CostPart(val label: String, val detail: String) {
    CONTEXT("Instructions & memory", "EMO's persona, tools and the conversation so far, re-read every turn (text in)"),
    VOICE_OUT("EMO's voice", "Speech Gemini generates (audio out)"),
    VOICE_IN("Your voice", "What the mic streams while a conversation is open (audio in)"),
    TEXT_OUT("Text replies", "Text Gemini writes alongside its voice (text out); its thinking isn't billed")
}

data class DayCost(val date: LocalDate, val costUsd: Double, val sessions: Int)

data class UsageSummary(
    val period: UsagePeriod,
    val sessions: Int,
    val talkMinutes: Double,
    val turns: Int,
    val toolCalls: Int,
    val costUsd: Double,
    /** Largest part first; values add up to [costUsd]. */
    val breakdown: List<Pair<CostPart, Double>>,
    val avgPerSessionUsd: Double?,
    /** From all recorded sessions, not just [period]: the rate a fleet would pay. */
    val perTalkHourUsd: Double?,
    val perShiftUsd: Double?,
    val perMonthUsd: Double?,
    val lastDays: List<DayCost>,
    val recent: List<UsageSession>
) {
    companion object {
        /** A driver's talk time per 10 h shift, and shifts a month: the plan's fleet assumptions. */
        const val TALK_MINUTES_PER_SHIFT = 20.0
        const val SHIFTS_PER_MONTH = 26

        fun of(
            all: List<UsageSession>,
            period: UsagePeriod,
            nowMs: Long,
            zone: ZoneId = ZoneId.systemDefault(),
            chartDays: Int = 7
        ): UsageSummary {
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            fun dayOf(s: UsageSession) = Instant.ofEpochMilli(s.startedAtMs).atZone(zone).toLocalDate()
            val inPeriod = period.days?.let { days ->
                val first = today.minusDays(days - 1)
                all.filter { !dayOf(it).isBefore(first) }
            } ?: all

            val parts = CostPart.entries.associateWith { 0.0 }.toMutableMap()
            for (s in inPeriod) {
                val p = LivePrices.forModel(s.model)
                parts[CostPart.VOICE_IN] = parts.getValue(CostPart.VOICE_IN) + s.inputAudioTokens * p.audioInPerM / 1e6
                parts[CostPart.CONTEXT] = parts.getValue(CostPart.CONTEXT) + s.inputTextTokens * p.textInPerM / 1e6
                parts[CostPart.VOICE_OUT] = parts.getValue(CostPart.VOICE_OUT) + s.outputAudioTokens * p.audioOutPerM / 1e6
                parts[CostPart.TEXT_OUT] = parts.getValue(CostPart.TEXT_OUT) + s.outputTextTokens * p.textOutPerM / 1e6
            }
            val cost = inPeriod.sumOf { it.costUsd }
            val minutes = inPeriod.sumOf { it.durationS } / 60.0

            val allMinutes = all.sumOf { it.durationS } / 60.0
            val perMinute = if (allMinutes > 0) all.sumOf { it.costUsd } / allMinutes else null

            val byDay = all.groupBy(::dayOf)
            val lastDays = (chartDays - 1 downTo 0).map { back ->
                val d = today.minusDays(back.toLong())
                val day = byDay[d].orEmpty()
                DayCost(d, day.sumOf { it.costUsd }, day.size)
            }

            return UsageSummary(
                period = period,
                sessions = inPeriod.size,
                talkMinutes = minutes,
                turns = inPeriod.sumOf { it.turns },
                toolCalls = inPeriod.sumOf { it.toolCalls },
                costUsd = cost,
                breakdown = parts.entries.map { it.key to it.value }.sortedByDescending { it.second },
                avgPerSessionUsd = if (inPeriod.isEmpty()) null else cost / inPeriod.size,
                perTalkHourUsd = perMinute?.times(60),
                perShiftUsd = perMinute?.times(TALK_MINUTES_PER_SHIFT),
                perMonthUsd = perMinute?.times(TALK_MINUTES_PER_SHIFT * SHIFTS_PER_MONTH),
                lastDays = lastDays,
                recent = inPeriod.sortedByDescending { it.startedAtMs }.take(12)
            )
        }
    }
}
