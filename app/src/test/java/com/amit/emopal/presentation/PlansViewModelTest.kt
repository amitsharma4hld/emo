package com.amit.emopal.presentation

import android.app.Activity
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.PlanOffer
import com.amit.emopal.domain.ports.PurchaseLaunch
import com.amit.emopal.presentation.plans.CardAction
import com.amit.emopal.presentation.plans.PlansViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlansViewModelTest {
    private class FakeEntitlements(
        start: Plan,
        private val offers: List<PlanOffer>,
        override val billedYearly: Boolean? = null,
        private val launch: PurchaseLaunch = PurchaseLaunch.OPENED
    ) : Entitlements {
        val current = MutableStateFlow(start)
        val launched = mutableListOf<PlanOffer>()
        override val plan: StateFlow<Plan> = current
        override suspend fun refresh() = Unit
        override suspend fun products() = offers
        override suspend fun launchPurchase(activity: Activity, offer: PlanOffer): PurchaseLaunch {
            launched += offer
            return launch
        }
    }

    private val activity = Activity()

    private class FakeLimits(private val override: Map<Plan, PlanLimits> = emptyMap()) : PlanLimitsSource {
        override fun limits(plan: Plan) = override[plan] ?: PlanDefaults.of(plan)
        override suspend fun refresh() = Unit
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(
        plan: Plan = Plan.FREE,
        offers: List<PlanOffer> = emptyList(),
        limits: PlanLimitsSource = FakeLimits()
    ) = PlansViewModel(FakeEntitlements(plan, offers), limits)

    private fun vm(entitlements: FakeEntitlements) = PlansViewModel(entitlements, FakeLimits())

    @Test
    fun `cards come in order free plus pro max`() {
        assertEquals(listOf(Plan.FREE, Plan.PLUS, Plan.PRO, Plan.MAX), vm().uiState.value.cards.map { it.plan })
    }

    @Test
    fun `price falls back to the spec prices when Play has no offers`() {
        val prices = vm().uiState.value.cards.map { it.price }
        assertEquals(listOf("₹0", "₹299 / month", "₹999 / month", "₹3,999 / month"), prices)
        val model = vm()
        model.setYearly(true)
        assertEquals(listOf("₹0", "₹2,499 / year", "₹7,999 / year", "₹31,999 / year"), model.uiState.value.cards.map { it.price })
    }

    @Test
    fun `price uses Play's formatted price and toggling yearly switches offers`() {
        val offers = listOf(
            PlanOffer(Plan.PLUS, false, "₹305.00", "t1"),
            PlanOffer(Plan.PLUS, true, "₹2,550.00", "t2")
        )
        val model = vm(offers = offers)
        assertEquals("₹305.00 / month", model.uiState.value.cards[1].price)
        model.setYearly(true)
        assertTrue(model.uiState.value.yearly)
        assertEquals("₹2,550.00 / year", model.uiState.value.cards[1].price)
        assertEquals("₹7,999 / year", model.uiState.value.cards[2].price)
    }

    @Test
    fun `only the current plan's card is marked current`() {
        val cards = vm(plan = Plan.PRO).uiState.value.cards
        assertEquals(listOf(Plan.PRO), cards.filter { it.isCurrent }.map { it.plan })
    }

    @Test
    fun `conversations per day reads from the limits source`() {
        val tuned = PlanDefaults.of(Plan.PLUS).copy(dailyTurns = 55)
        val plus = vm(limits = FakeLimits(mapOf(Plan.PLUS to tuned))).uiState.value.cards[1]
        assertEquals("Conversations with EMO / day (fair use): 55", plus.rows.first())
    }

    @Test
    fun `rows follow the spec table`() {
        val free = vm().uiState.value.cards[0].rows
        assertTrue("Web answers (Google search): —" in free)
        assertTrue("Memory (preferences, saved places): name + 2 places" in free)
        assertTrue("Cabin members recognised: driver only" in free)
        assertTrue("Music, navigation, photos: basic" in free)
        val max = vm().uiState.value.cards[3].rows
        assertTrue("Web answers (Google search): unlimited (fair use)" in max)
        assertTrue("Cabin members recognised: unlimited" in max)
        assertTrue("Early access to new features: ✓ (coming soon)" in max)
        assertTrue("Shift report (sleepiness alerts, drive time, stops): ✓ (coming soon)" in max)
        val plus = vm().uiState.value.cards[1].rows
        assertTrue("Web answers (Google search): 5/day" in plus)
        assertTrue("Shift report (sleepiness alerts, drive time, stops): —" in plus)
    }

    @Test
    fun `no card text names a model or engine`() {
        val state = vm(offers = listOf(PlanOffer(Plan.PLUS, false, "₹299.00", "t"))).uiState.value
        val text = state.cards.flatMap { listOf(it.price) + it.rows }.joinToString("\n")
        for (word in listOf("Live", "lite", "Gemini", "model")) {
            assertFalse("card text contains $word", text.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun `buying a plan with no offer shows the unavailable notice`() {
        val model = vm()
        model.buy(Plan.PLUS) { null }
        assertEquals("Not available right now. Try again later.", model.uiState.value.notice)
        model.noticeShown()
        assertNull(model.uiState.value.notice)
    }

    @Test
    fun `other paid plans can be chosen, and the current one switched to the other billing period`() {
        val model = vm(FakeEntitlements(Plan.PRO, emptyList(), billedYearly = false))
        val actions = { model.uiState.value.cards.map { it.action } }
        assertEquals(listOf(CardAction.NONE, CardAction.CHOOSE, CardAction.NONE, CardAction.CHOOSE), actions())
        model.setYearly(true)
        assertEquals(listOf(CardAction.NONE, CardAction.CHOOSE, CardAction.SWITCH_PERIOD, CardAction.CHOOSE), actions())
    }

    @Test
    fun `the current plan offers a switch when its billing period isn't known`() {
        val pro = vm(FakeEntitlements(Plan.PRO, emptyList())).uiState.value.cards[2]
        assertEquals(CardAction.SWITCH_PERIOD, pro.action)
    }

    @Test
    fun `a purchase sheet that fails to open says so`() {
        val offer = PlanOffer(Plan.PLUS, false, "₹299.00", "t")
        val entitlements = FakeEntitlements(Plan.FREE, listOf(offer), launch = PurchaseLaunch.FAILED)
        val model = vm(entitlements)
        model.buy(Plan.PLUS) { activity }
        assertEquals(listOf(offer), entitlements.launched)
        assertEquals("Couldn't open the purchase. Try again later.", model.uiState.value.notice)
    }

    @Test
    fun `a purchase the driver cancels shows no notice`() {
        val offer = PlanOffer(Plan.PLUS, false, "₹299.00", "t")
        val model = vm(FakeEntitlements(Plan.FREE, listOf(offer), launch = PurchaseLaunch.CANCELLED))
        model.buy(Plan.PLUS) { activity }
        assertNull(model.uiState.value.notice)
    }
}
