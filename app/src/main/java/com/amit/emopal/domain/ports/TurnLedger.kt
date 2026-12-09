package com.amit.emopal.domain.ports

import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine

/** What was used on one local day. [turns] excludes shortcut turns; [inr] is all spend, shortcuts included. */
data class DayUsage(val turns: Int, val liveTurns: Int, val webAnswers: Int, val inr: Double)

/** Every turn's cost, kept per local day so plans can cap daily use and monthly spend. */
interface TurnLedger {
    /** [turn] is the engine that answered; [costs] are all the billed calls it took. */
    fun record(turn: TurnEngine, costs: List<TurnCost>, webAnswer: Boolean = false)

    fun today(): DayUsage

    /** Rupees spent so far this local calendar month. */
    fun monthSpentInr(): Double
}
