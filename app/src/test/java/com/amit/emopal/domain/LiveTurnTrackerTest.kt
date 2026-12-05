package com.amit.emopal.domain

import com.amit.emopal.domain.metrics.EnergyVad
import com.amit.emopal.domain.metrics.LiveCostModel
import com.amit.emopal.domain.metrics.LivePrices
import com.amit.emopal.domain.metrics.LiveTurnTracker
import com.amit.emopal.domain.metrics.Percentiles
import com.amit.emopal.domain.metrics.ToolOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTurnTrackerTest {

    private val quiet = 100f
    private val loud = 3_000f

    /** Feeds 40 ms mic frames from [from] until [until] at one level. */
    private fun LiveTurnTracker.mic(from: Long, until: Long, rms: Float, audible: Boolean = false) {
        var t = from
        while (t < until) { onMicFrame(rms, t, audible); t += 40 }
    }

    @Test
    fun `latency is speech end to first audio`() {
        val tracker = LiveTurnTracker()
        tracker.mic(0, 2_000, quiet)
        tracker.mic(2_000, 3_000, loud)      // driver talks, last voiced frame at 2960
        tracker.mic(3_000, 3_600, quiet)
        tracker.onInputTranscript("ghar le chalo", 3_300)
        assertEquals(3_700L - 2_960L, tracker.onModelAudio(3_700))
        assertNull(tracker.onModelAudio(3_800)) // only the first chunk counts
        val turn = tracker.onTurnComplete(5_000)!!
        assertEquals(740L, turn.latencyMs)
        assertEquals(400L, turn.transcriptLatencyMs)
        assertEquals("ghar le chalo", turn.userText)
        assertFalse(turn.interrupted)
    }

    @Test
    fun `a turn EMO starts on its own has no latency`() {
        val tracker = LiveTurnTracker()
        tracker.mic(0, 1_000, quiet)
        assertNull(tracker.onModelAudio(1_200))
        assertNull(tracker.onTurnComplete(2_000)!!.latencyMs)
    }

    @Test
    fun `barge-in measures talk-over onset to silence`() {
        val tracker = LiveTurnTracker(falseWindowMs = 2_500)
        tracker.mic(0, 1_000, quiet)
        tracker.onModelAudio(1_000)
        tracker.mic(1_000, 2_000, quiet, audible = true)
        tracker.mic(2_000, 2_400, loud, audible = true) // onset on 3rd voiced frame: 2080
        val turn = tracker.onInterrupted(silencedAt = 2_400)!!
        assertTrue(turn.interrupted)
        assertEquals(320L, turn.interruptToSilenceMs)
        // Held until speech confirms it or the window passes.
        assertTrue(tracker.drain(2_500).isEmpty())
        tracker.onInputTranscript("ruk ruk", 2_900)
        val reported = tracker.drain(3_000).single()
        assertFalse(reported.falseInterruption)
    }

    @Test
    fun `an interruption nobody said anything around is false`() {
        val tracker = LiveTurnTracker(falseWindowMs = 2_500)
        tracker.onModelAudio(0)
        tracker.onInterrupted(silencedAt = 1_000)
        val reported = tracker.drain(4_000).single()
        assertTrue(reported.falseInterruption)
        assertNull(reported.interruptToSilenceMs)
    }

    @Test
    fun `a long talk-over transcribed seconds later is still real`() {
        // On-device 2026-12-05: the transcript of a long talk-over arrived ~5 s after the cut.
        val tracker = LiveTurnTracker()
        tracker.onModelAudio(0)
        tracker.onInterrupted(silencedAt = 1_000)
        assertTrue(tracker.drain(5_000).isEmpty())
        tracker.onInputTranscript("Achha, yahan pe samosa sabse badhiya kahan milega?", 6_000)
        assertFalse(tracker.drain(6_001).single().falseInterruption)
    }

    @Test
    fun `EMO speaking again with nothing transcribed makes a cut false`() {
        val tracker = LiveTurnTracker()
        tracker.onModelAudio(0)
        tracker.onInterrupted(silencedAt = 1_000)
        tracker.onModelAudio(2_000)
        assertTrue(tracker.drain(2_001).single().falseInterruption)
    }

    @Test
    fun `with echo cancelling, speech over EMO's tail sets speech end`() {
        // On-device 2026-12-05: a question asked while EMO's last word was still playing got a
        // 6.1 s "latency" because those frames were ignored.
        val tracker = LiveTurnTracker()
        tracker.mic(0, 1_000, quiet)
        tracker.mic(1_000, 3_000, loud, audible = true)
        tracker.mic(3_000, 3_400, quiet)
        tracker.onTurnComplete(3_000)
        assertEquals(3_500L - 2_960L, tracker.onModelAudio(3_500))
    }

    @Test
    fun `without echo cancelling, speech over EMO doesn't set speech end`() {
        val tracker = LiveTurnTracker(trustSpeechDuringPlayback = false)
        tracker.mic(0, 1_000, quiet)
        tracker.mic(1_000, 3_000, loud, audible = true)
        assertNull(tracker.onModelAudio(3_500))
    }

    @Test
    fun `tool outcomes are counted per turn`() {
        val tracker = LiveTurnTracker()
        tracker.onTool(ToolOutcome.OK, 0)
        tracker.onTool(ToolOutcome.FAILED, 10)
        tracker.onTool(ToolOutcome.CANCELLED, 20)
        val turn = tracker.onTurnComplete(100)!!
        assertEquals(3, turn.toolCalls)
        assertEquals(1, turn.toolFailures)
        assertEquals(1, turn.toolCancellations)
    }

    @Test
    fun `vad floor follows steady road noise`() {
        val vad = EnergyVad()
        repeat(200) { vad.process(900f) } // steady cabin noise
        assertFalse(vad.process(1_100f).voiced)
        assertTrue(vad.process(4_000f).voiced)
    }

    @Test
    fun `percentiles use nearest rank`() {
        val values = listOf(100L, 200L, 300L, 400L, 500L, 600L, 700L, 800L, 900L, 1_000L)
        assertEquals(500L, Percentiles.of(values, 50.0))
        assertEquals(900L, Percentiles.of(values, 90.0))
        assertNull(Percentiles.of(emptyList(), 50.0))
    }

    @Test
    fun `cost follows the plan's worked example`() {
        // 20 min of talk ≈ 38,000 audio tokens each way, plus 600,000 tokens of context rereads.
        val cost = LiveCostModel.costUsd(
            LivePrices(audioInPerM = 3.0, textInPerM = 3.0, audioOutPerM = 12.0, textOutPerM = 12.0),
            promptAudioTokens = 38_000, promptTextTokens = 600_000,
            responseAudioTokens = 38_000, responseTextTokens = 0
        )
        assertEquals(0.114 + 1.8 + 0.456, cost, 1e-9)
        assertEquals(2.0, LiveCostModel.perShiftUsd(0.5, sessionMinutes = 5.0, talkMinutesPerShift = 20.0), 1e-9)
    }
}
