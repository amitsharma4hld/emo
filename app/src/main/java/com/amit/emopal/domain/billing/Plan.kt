package com.amit.emopal.domain.billing

enum class Plan {
    FREE, PLUS, PRO, MAX;

    companion object {
        /** The backend's plan string ("FREE", "PLUS", "PRO", "MAX"); anything unknown is FREE. */
        fun fromServer(value: String?): Plan = entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: FREE
    }
}

/** What a plan allows. [Int.MAX_VALUE] means unlimited. */
data class PlanLimits(
    val dailyTurns: Int,
    val liveTurnsPerDay: Int,
    val monthlyBudgetInr: Double,
    val webAnswersPerDay: Int,
    val cabinMembers: Int,
    val savedPlaces: Int,
    val fullMemory: Boolean,
    val priority: Boolean,
    val allTools: Boolean,
    /** The whole conversation on Gemini Live native audio (mic straight to Gemini, its own voice,
     *  barge-in) while the budget allows; the per-turn hybrid pipeline otherwise. Max only. */
    val fullLive: Boolean = false
)

/** Shipped defaults, copied from the plans spec. Remote tuning overrides them field by field. */
object PlanDefaults {
    private const val UNLIMITED = Int.MAX_VALUE

    private val table = mapOf(
        Plan.FREE to PlanLimits(10, 0, 50.0, 0, 1, 2, fullMemory = false, priority = false, allTools = false),
        Plan.PLUS to PlanLimits(40, 2, 110.0, 5, 4, UNLIMITED, fullMemory = true, priority = false, allTools = true),
        Plan.PRO to PlanLimits(150, 8, 360.0, 30, 8, UNLIMITED, fullMemory = true, priority = true, allTools = true),
        // Web answers are "unlimited (fair use)" in the spec; 100 a day is the fair-use ceiling.
        Plan.MAX to PlanLimits(400, 400, 1400.0, 100, UNLIMITED, UNLIMITED, fullMemory = true, priority = true, allTools = true, fullLive = true)
    )

    fun of(plan: Plan): PlanLimits = table.getValue(plan)
}

interface PlanLimitsSource {
    fun limits(plan: Plan): PlanLimits

    /** Pulls remote overrides; a no-op if refreshed recently. Never throws on network trouble. */
    suspend fun refresh()
}
