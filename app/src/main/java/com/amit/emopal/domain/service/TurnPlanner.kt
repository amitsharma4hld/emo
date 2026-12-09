package com.amit.emopal.domain.service

import com.amit.emopal.domain.billing.LiveBudget
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.ports.DayUsage
import java.time.LocalDate
import javax.inject.Inject

/** Where one driver turn goes. Never shown to the user. */
sealed interface TurnRoute {
    /** Handled on the phone: free, every plan, even past the daily cap. */
    data class Shortcut(val command: PetCommand) : TurnRoute

    /** The day's turns are used up: the cap message plays, no model is called. */
    data object Capped : TurnRoute

    /** flash-lite answers, [category]'s filler clip covering the wait; the reader speaks the reply. */
    data class Lite(val category: FillerCategory) : TurnRoute

    /** The Live persona answers in audio. */
    data object Live : TurnRoute
}

/**
 * Routes a driver turn: shortcuts first (safety beats the cap), then the daily cap, then commands
 * to flash-lite and conversation to Live while [LiveBudget] allows it, else flash-lite too.
 *
 * A misroute degrades gracefully: a chat sent to flash-lite still gets an answer, and a command
 * sent to Live still runs, because the persona has the same tools.
 */
class TurnPlanner @Inject constructor() {

    fun route(
        text: String,
        limits: PlanLimits,
        today: DayUsage,
        monthSpentInr: Double,
        date: LocalDate,
        knownPlaces: List<String>
    ): TurnRoute {
        OnDeviceIntents.shortcut(text, knownPlaces)?.let { return TurnRoute.Shortcut(it) }
        if (!LiveBudget.turnAllowed(limits, today)) {
            // Sleepy speech the shortcut guards turned down (long, "aur ...") still starts the watch.
            OnDeviceIntents.sleepyAtCap(text)?.let { return TurnRoute.Shortcut(it) }
            return TurnRoute.Capped
        }
        return when (val kind = OnDeviceIntents.classify(text)) {
            is TurnKind.Command -> TurnRoute.Lite(kind.category)
            TurnKind.Chat ->
                if (LiveBudget.allowLive(limits, today, monthSpentInr, date.dayOfMonth, date.lengthOfMonth())) TurnRoute.Live
                else TurnRoute.Lite(FillerCategory.GENERIC)
        }
    }
}
