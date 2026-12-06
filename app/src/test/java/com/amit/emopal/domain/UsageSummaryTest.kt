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
    fun `early csv rows with missing columns still parse, and thinking isn't billed`() {
        // 26 columns: the three latency columns were left out of this row. 264 response tokens
        // = 107 audio + 157 reply text; the 1,997 "text out" also held 1,840 thinking tokens.
        val row = "id-1,inst,gemini-live,gemini-3.8-live,speaker,2026-12-05T17:33:19.123Z,148.0,0.0,4,10.0,5.0," +
            "44941,264,47045,1200,107,43741,1997,2,0,0,1,0,0,0.0502,1.0"
        val s = UsageLog.fromCsv(row)
        assertNotNull(s); s!!
        assertEquals(157, s.outputTextTokens)
        // 1,200 × $3 + 43,741 × $0.75 + 107 × $12 + 157 × $4.50, per million.
        assertEquals(0.03839625, s.costUsd, 1e-9)
        assertEquals(148.0, s.durationS, 1e-9)
        assertNull(UsageLog.fromCsv("session_id,install_id,engine"))
    }

    @Test
    fun `a current row's cost comes from billed tokens`() {
        val row = kotlinx.serialization.json.buildJsonObject {
            put("session_id", kotlinx.serialization.json.JsonPrimitive("id-2"))
            put("started_at", kotlinx.serialization.json.JsonPrimitive("2026-12-06T09:23:09.235Z"))
            put("model", kotlinx.serialization.json.JsonPrimitive("gemini-3.8-live"))
            put("response_tokens", kotlinx.serialization.json.JsonPrimitive(2426))
            put("input_audio_tokens", kotlinx.serialization.json.JsonPrimitive(0))
            put("output_audio_tokens", kotlinx.serialization.json.JsonPrimitive(1865))
            put("input_text_tokens", kotlinx.serialization.json.JsonPrimitive(0))
        }
        val s = UsageLog.fromRow(row)!!
        assertEquals(561, s.outputTextTokens)
        assertEquals((1865 * 12.0 + 561 * 4.5) / 1e6, s.costUsd, 1e-12)
    }
}
