package com.amit.emopal.data.billing

import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.domain.billing.Plan
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Debug-only plan override in SharedPreferences `debug_plan`. `null` means no override: Play decides. */
@Singleton
class DebugPlanOverride(private val prefs: SharedPreferences) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    )

    private val _override = MutableStateFlow(
        prefs.getString(KEY, null)?.let { name -> Plan.values().firstOrNull { it.name == name } }
    )
    val override: StateFlow<Plan?> = _override

    fun set(plan: Plan?) {
        prefs.edit().putString(KEY, plan?.name).apply() // null removes the key
        _override.value = plan
    }

    private companion object {
        const val PREFS = "debug_plan"
        const val KEY = "plan"
    }
}
