package com.amit.emopal.presentation.plans

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.PlanOffer
import com.amit.emopal.domain.ports.PurchaseLaunch
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The button under a plan card. */
enum class CardAction {
    NONE,
    /** Buy this plan (replacing the one owned, if any). */
    CHOOSE,
    /** The current plan, at the billing period the toggle shows. */
    SWITCH_PERIOD
}

/** One plan on the Plans screen. [rows] are what the driver gets, in the order the spec lists them. */
data class PlanCard(
    val plan: Plan,
    val price: String,
    val rows: List<String>,
    val isCurrent: Boolean = false,
    val action: CardAction = CardAction.NONE
)

data class PlansUiState(
    val current: Plan,
    val yearly: Boolean,
    val cards: List<PlanCard>,
    /** A short message to show once, e.g. when a plan can't be bought right now. */
    val notice: String? = null
)

@HiltViewModel
class PlansViewModel @Inject constructor(
    private val entitlements: Entitlements,
    private val limitsSource: PlanLimitsSource
) : ViewModel() {

    private val yearly = MutableStateFlow(false)
    private val offers = MutableStateFlow<List<PlanOffer>>(emptyList())
    private val notice = MutableStateFlow<String?>(null)

    val uiState: StateFlow<PlansUiState> =
        combine(entitlements.plan, yearly, offers, notice) { current, isYearly, available, message ->
            PlansUiState(
                current = current,
                yearly = isYearly,
                cards = Plan.entries.map { card(it, current, isYearly, available) },
                notice = message
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            PlansUiState(entitlements.plan.value, false, emptyList())
        )

    init {
        viewModelScope.launch { offers.value = entitlements.products() }
        viewModelScope.launch { entitlements.purchaseMessages.collect { notice.value = it } }
    }

    fun setYearly(value: Boolean) { yearly.value = value }

    fun noticeShown() { notice.value = null }

    /** Starts Play's purchase sheet for [plan] at the chosen billing period, or says it can't be bought now. */
    fun buy(plan: Plan, activity: () -> Activity?) {
        val offer = offers.value.firstOrNull { it.plan == plan && it.yearly == yearly.value }
        val host = activity()
        if (offer == null || host == null) {
            notice.value = UNAVAILABLE
            return
        }
        viewModelScope.launch {
            if (entitlements.launchPurchase(host, offer) == PurchaseLaunch.FAILED) notice.value = LAUNCH_FAILED
        }
    }

    private fun card(plan: Plan, current: Plan, isYearly: Boolean, available: List<PlanOffer>): PlanCard {
        val offer = available.firstOrNull { it.plan == plan && it.yearly == isYearly }
        val action = when {
            plan == Plan.FREE -> CardAction.NONE
            plan != current -> CardAction.CHOOSE
            // Play doesn't say which period a plan is billed at; unknown offers the switch.
            entitlements.billedYearly == isYearly -> CardAction.NONE
            else -> CardAction.SWITCH_PERIOD
        }
        return PlanCard(
            plan = plan,
            price = price(plan, isYearly, offer),
            rows = rows(plan, limitsSource.limits(plan)),
            isCurrent = plan == current,
            action = action
        )
    }

    private fun price(plan: Plan, isYearly: Boolean, offer: PlanOffer?): String {
        if (plan == Plan.FREE) return "₹0"
        val period = if (isYearly) "year" else "month"
        val amount = offer?.formattedPrice ?: FALLBACK_PRICES.getValue(plan).let { if (isYearly) it.second else it.first }
        return "$amount / $period"
    }

    /** The spec's "what the user sees" table. Remote tuning shows through the limits; nothing here names a model. */
    private fun rows(plan: Plan, limits: PlanLimits): List<String> {
        val webAnswers = when {
            limits.webAnswersPerDay <= 0 -> NONE
            plan == Plan.MAX -> "unlimited (fair use)"
            else -> "${limits.webAnswersPerDay}/day"
        }
        val cabinMembers = when {
            limits.cabinMembers == Int.MAX_VALUE -> "unlimited"
            limits.cabinMembers <= 1 -> "driver only"
            else -> "${limits.cabinMembers}"
        }
        val memory = if (limits.fullMemory) "full" else "name + ${limits.savedPlaces} places"
        val paid = plan != Plan.FREE
        return listOf(
            "Conversations with EMO / day (fair use): ${limits.dailyTurns}",
            "Sleepiness watch + safety shortcuts: $YES",
            "On-device commands after the daily cap (play/pause, navigate home/work): $YES",
            "Music, navigation, photos: ${if (paid) YES else "basic"}",
            "Nearby places, trip estimates: ${if (paid) YES else NONE}",
            "Web answers (Google search): $webAnswers",
            "Calls, messages, reminders, alarms, calendar: ${if (paid) YES else NONE}",
            "Games, photo/clip capture, drive personas: ${if (paid) YES else NONE}",
            "Memory (preferences, saved places): $memory",
            "Cabin members recognised: $cabinMembers",
            // Not built yet (ruling R11): never sold as present.
            "Shift report (sleepiness alerts, drive time, stops): ${if (plan >= Plan.PRO) "$YES $COMING_SOON" else NONE}",
            "Priority when EMO is busy: ${if (limits.priority) YES else NONE}",
            "Early access to new features: ${if (plan == Plan.MAX) "$YES $COMING_SOON" else NONE}"
        )
    }

    private companion object {
        const val UNAVAILABLE = "Not available right now. Try again later."
        const val LAUNCH_FAILED = "Couldn't open the purchase. Try again later."
        const val COMING_SOON = "(coming soon)"
        const val YES = "✓"
        const val NONE = "—"
        val FALLBACK_PRICES = mapOf(
            Plan.PLUS to ("₹299" to "₹2,499"),
            Plan.PRO to ("₹999" to "₹7,999"),
            Plan.MAX to ("₹3,999" to "₹31,999")
        )
    }
}
