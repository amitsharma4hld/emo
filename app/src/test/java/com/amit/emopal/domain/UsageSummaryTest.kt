package com.amit.emopal.domain

import com.amit.emopal.data.usage.UsageLog
import com.amit.emopal.domain.usage.CostPart
import com.amit.emopal.domain.usage.UsagePeriod
import com.amit.emopal.domain.usage.UsageSession
import com.amit.emopal.domain.usage.UsageSummary
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UsageSummaryTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun session(id: String, ms: Long, minutes: Double, usd: Double) = UsageSession(
        id, ms, "gemini-3.8-live", durationS = minutes * 60, turns = 3,
        inputAudioTokens = 1_000, outputAudioTokens = 1_000, inputTextTokens = 10_000, outputTextTokens = 500,
        toolCalls = 1, costUsd = usd
    )

    private val sessions = listOf(
        session("a", at(6, 9), minutes = 2.0, usd = 0.02),
        session("b", at(6, 1), minutes = 1.0, usd = 0.01),
        session("c", at(3, 10), minutes = 3.0, usd = 0.03),
        session("d", LocalDateTime.of(2026, 11, 28, 10, 0).atZone(zone).toInstant().toEpochMilli(), minutes = 4.0, usd = 0.04)
    )

    @Test
    fun `periods count calendar days in the local zone`() {
        val now = at(6, 12)
        assertEquals(2, UsageSummary.of(sessions, UsagePeriod.TODAY, now, zone).sessions)
        assertEquals(3, UsageSummary.of(sessions, UsagePeriod.WEEK, now, zone).sessions)
        assertEquals(4, UsageSummary.of(sessions, UsagePeriod.ALL, now, zone).sessions)
        assertEquals(0.03, UsageSummary.of(sessions, UsagePeriod.TODAY, now, zone).costUsd, 1e-9)
    }

    @Test
    fun `rates come from all sessions, cost per minute times talk time`() {
        val s = UsageSummary.of(sessions, UsagePeriod.TODAY, at(6, 12), zone)
        // 0.10 USD over 10 minutes = 0.01 per minute.
        assertEquals(0.6, s.perTalkHourUsd!!, 1e-9)
        assertEquals(0.2, s.perShiftUsd!!, 1e-9)
        assertEquals(0.2 * 26, s.perMonthUsd!!, 1e-9)
        assertEquals(0.015, s.avgPerSessionUsd!!, 1e-9)
    }

    @Test
    fun `seven chart days end today, empty days are zero`() {
        val days = UsageSummary.of(sessions, UsagePeriod.WEEK, at(6, 12), zone).lastDays
        assertEquals(7, days.size)
        assertEquals(6, days.last().date.dayOfMonth)
        assertEquals(0.03, days.last().costUsd, 1e-9)
        assertEquals(0.0, days[days.size - 2].costUsd, 1e-9)
    }

    @Test
    fun `breakdown is priced per part and largest first`() {
        val s = UsageSummary.of(listOf(sessions[0]), UsagePeriod.ALL, at(6, 12), zone)
        // 1k audio in × $3, 10k text in × $0.75, 1k audio out × $12, 500 text out × $4.50 (per 1M).
        assertEquals(CostPart.VOICE_OUT, s.breakdown.first().first)
        assertEquals(0.012, s.breakdown.first().second, 1e-9)
        assertEquals(0.003 + 0.0075 + 0.012 + 0.00225, s.breakdown.sumOf { it.second }, 1e-9)
    }

    @Test
    fun `no sessions means no rates, not zeros`() {
        val s = UsageSummary.of(emptyList(), UsagePeriod.WEEK, at(6, 12), zone)
        assertNull(s.perShiftUsd)
        assertNull(s.avgPerSessionUsd)
    }

    @Test
    fun `early csv rows with missing columns still parse`() {
        // 26 columns: the three latency columns were left out of this row.
        val row = "id-1,inst,gemini-live,gemini-3.8-live,speaker,2026-12-05T17:33:19.123Z,148.0,0.0,4,10.0,5.0," +
            "44941,2104,47045,1200,107,43741,1997,2,0,0,1,0,0,0.0502,1.0"
        val s = UsageLog.fromLegacyCsv(row)
        assertNotNull(s); s!!
        assertEquals(0.0502, s.costUsd, 1e-9)
        assertEquals(1997, s.outputTextTokens)
        assertEquals(148.0, s.durationS, 1e-9)
        assertNull(UsageLog.fromLegacyCsv("session_id,install_id,engine"))
    }
}
