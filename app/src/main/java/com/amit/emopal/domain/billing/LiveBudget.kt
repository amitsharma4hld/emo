package com.amit.emopal.domain.billing

import com.amit.emopal.domain.ports.DayUsage

/**
 * Paces a plan's monthly AI budget across the month. Live answers conversation in its own
 * voice but costs ~10× a flash-lite turn, so a turn goes to Live only while today's share of
 * what's left of the month covers it; otherwise flash-lite answers (same voice, via the reader).
 */
object LiveBudget {
    /** What one Live persona turn costs on average (2026-12 replay), in rupees. */
    const val LIVE_TURN_EST_INR = 0.95

    /**
     * Today's allowance is what's left of the month (spend before today) split evenly over the
     * days left, today included; a Live turn must fit in it on top of what today already spent.
     */
    fun allowLive(
        limits: PlanLimits,
        today: DayUsage,
        monthSpentInr: Double,
        dayOfMonth: Int,
        daysInMonth: Int
    ): Boolean {
        if (limits.liveTurnsPerDay == 0 || today.liveTurns >= limits.liveTurnsPerDay) return false
        val daysLeft = daysInMonth - dayOfMonth + 1
        val dailyAllowance = (limits.monthlyBudgetInr - (monthSpentInr - today.inr)) / daysLeft
        return today.inr + LIVE_TURN_EST_INR <= dailyAllowance
    }

    /** Whether the driver has turns left today. Shortcuts don't need one. */
    fun turnAllowed(limits: PlanLimits, today: DayUsage): Boolean = today.turns < limits.dailyTurns
}

/**
 * Whether a new conversation opens on Gemini Live for its whole length (Max), decided once per
 * session: switching voices mid-conversation is jarring. Needs the plan's [PlanLimits.fullLive],
 * a turn left today, and today's share of the monthly budget to cover a Live turn ([LiveBudget]).
 * Otherwise the hybrid pipeline takes the session, as on every other plan.
 */
object FullLiveSession {
    fun allowed(limits: PlanLimits, today: DayUsage, monthSpentInr: Double, date: java.time.LocalDate): Boolean =
        limits.fullLive &&
            LiveBudget.turnAllowed(limits, today) &&
            LiveBudget.allowLive(limits, today, monthSpentInr, date.dayOfMonth, date.lengthOfMonth())
}
