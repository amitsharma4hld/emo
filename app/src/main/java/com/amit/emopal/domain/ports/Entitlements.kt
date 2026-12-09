package com.amit.emopal.domain.ports

import com.amit.emopal.domain.billing.Plan
import kotlinx.coroutines.flow.StateFlow

/** The plan the user is on right now. */
interface Entitlements {
    val plan: StateFlow<Plan>
}
