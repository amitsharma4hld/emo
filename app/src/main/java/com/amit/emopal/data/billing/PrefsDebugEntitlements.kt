package com.amit.emopal.data.billing

import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.ports.Entitlements
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** [Entitlements] from SharedPreferences `debug_plan` (default FREE): the debug override for the plan. */
@Singleton
class PrefsDebugEntitlements(private val prefs: SharedPreferences) : Entitlements {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    )

    private val _plan = MutableStateFlow(
        prefs.getString(KEY, null)?.let { name -> Plan.values().firstOrNull { it.name == name } } ?: Plan.FREE
    )
    override val plan: StateFlow<Plan> = _plan

    fun set(plan: Plan) {
        prefs.edit().putString(KEY, plan.name).apply()
        _plan.value = plan
    }

    private companion object {
        const val PREFS = "debug_plan"
        const val KEY = "plan"
    }
}
