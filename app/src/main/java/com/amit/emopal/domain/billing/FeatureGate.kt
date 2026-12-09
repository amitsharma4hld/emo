package com.amit.emopal.domain.billing

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.ports.DayUsage

sealed interface Gate {
    data object Allowed : Gate

    /** [toolResult] goes back to the model as the tool's result so it can explain kindly. */
    data class Denied(val toolResult: String) : Gate
}

/** Where a plan's limits bite on individual commands. Safety commands are never gated. */
object FeatureGate {
    private const val WEB_USED_UP =
        "Daily web answers are used up for today. Tell the driver kindly; they reset at midnight."
    private const val PLACES_FULL = "Saved places are full on this plan. Tell the driver kindly."
    private const val MEMORY_LIMITED = "Memory is limited on this plan, so this was not saved. Tell the driver kindly."

    fun check(command: PetCommand, limits: PlanLimits, today: DayUsage, savedPlaces: Int): Gate = when (command) {
        is PetCommand.WebSearch ->
            if (today.webAnswers >= limits.webAnswersPerDay) Gate.Denied(WEB_USED_UP) else Gate.Allowed
        is PetCommand.SavePlace ->
            if (savedPlaces >= limits.savedPlaces) Gate.Denied(PLACES_FULL) else Gate.Allowed
        is PetCommand.RememberPreference, is PetCommand.RememberFact ->
            if (!limits.fullMemory) Gate.Denied(MEMORY_LIMITED) else Gate.Allowed
        else -> Gate.Allowed
    }

    fun canEnroll(limits: PlanLimits, members: Int): Boolean = members < limits.cabinMembers
}
