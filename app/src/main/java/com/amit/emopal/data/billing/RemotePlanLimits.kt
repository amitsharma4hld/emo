package com.amit.emopal.data.billing

import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.core.Clock
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.data.ai.GeminiClient
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.billing.PlanLimitsSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * [PlanLimitsSource]: [PlanDefaults] with the proxy's partial per-plan overrides merged on top,
 * field by field. The last good response is kept in SharedPreferences `plan_limits`, so limits
 * survive restarts offline. A malformed or failed response never replaces it.
 *
 * Wire shape: `{"PLUS":{"liveTurnsPerDay":3}}`; keys are [Plan] names, fields are [PlanLimits] names.
 */
@Singleton
class RemotePlanLimits(
    private val prefs: SharedPreferences,
    private val clock: Clock,
    /** The signed-in account's plan and its server-sent limits (flat [PlanLimits] fields); null when not Active. */
    private val accountLimits: () -> Pair<Plan, JsonObject>? = { null },
    private val fetch: suspend () -> String?
) : PlanLimitsSource {

    @Inject
    constructor(
        @ApplicationContext context: Context, clock: Clock, gemini: GeminiClient, account: AccountRepository
    ) : this(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), clock,
        { (account.state.value as? AccountState.Active)?.let { Plan.fromServer(it.me.plan) to it.me.limits } },
        gemini::fetchPlanLimits
    )

    @Volatile
    private var overrides: JsonObject = prefs.getString(KEY_JSON, null)?.let(::parseOrNull) ?: JsonObject(emptyMap())

    override fun limits(plan: Plan): PlanLimits {
        val base = PlanDefaults.of(plan)
        val mine = accountLimits()?.takeIf { it.first == plan && it.second.isNotEmpty() }?.second
        val o = mine ?: overrides[plan.name] as? JsonObject ?: return base
        return PlanLimits(
            dailyTurns = o.int("dailyTurns") ?: base.dailyTurns,
            liveTurnsPerDay = o.int("liveTurnsPerDay") ?: base.liveTurnsPerDay,
            monthlyBudgetInr = (o["monthlyBudgetInr"] as? JsonPrimitive)?.doubleOrNull?.coerceAtLeast(0.0) ?: base.monthlyBudgetInr,
            webAnswersPerDay = o.int("webAnswersPerDay") ?: base.webAnswersPerDay,
            cabinMembers = o.int("cabinMembers") ?: base.cabinMembers,
            savedPlaces = o.int("savedPlaces") ?: base.savedPlaces,
            fullMemory = o.bool("fullMemory") ?: base.fullMemory,
            priority = o.bool("priority") ?: base.priority,
            allTools = o.bool("allTools") ?: base.allTools
        )
    }

    override suspend fun refresh() {
        // The account's own limits came with /v1/me; the public table is for signed-out / bypass builds.
        if (accountLimits()?.second?.isNotEmpty() == true) return
        val now = clock.now()
        val last = prefs.getString(KEY_FETCHED_AT, null)?.toLongOrNull() ?: 0L
        if (now - last in 0 until REFRESH_INTERVAL_MS) return
        val body = runCatching { fetch() }.getOrNull() ?: return
        val parsed = parseOrNull(body) ?: return
        overrides = parsed
        prefs.edit().putString(KEY_JSON, body).putString(KEY_FETCHED_AT, now.toString()).apply()
    }

    private fun parseOrNull(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    /** A whole number beyond Int range means "unlimited" and clamps to [Int.MAX_VALUE]. */
    private fun JsonObject.int(name: String) =
        (this[name] as? JsonPrimitive)?.longOrNull?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt()
    private fun JsonObject.bool(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull

    private companion object {
        const val PREFS = "plan_limits"
        const val KEY_JSON = "json"
        const val KEY_FETCHED_AT = "fetched_at"
        const val REFRESH_INTERVAL_MS = 6 * 60 * 60 * 1000L
    }
}
